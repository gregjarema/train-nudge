// Cloudflare Worker for Train Nudge. Reads Transperth's live times feed.
//
// GET /?stop=mosman-park&towards=perth      -> JSON board (used by app v2)
// GET /?stop=city-west&towards=fremantle    -> JSON board (towards home)
// GET /                                     -> plain text, Mosman Park -> Perth (app v1)
// GET /?json=1                              -> old JSON list (app v1 era)
//
// JSON board shape:
// {"stop","towards","updated","departures":[{"due","scheduled","status","delayMin","cancelled","platform"}],"alert"}
// Times are ISO 8601 with +08:00 (Perth, no daylight saving).

const URL_BASE = "http://livetimes.transperth.wa.gov.au/LiveTimes.asmx/GetSercoTimesForStation?stationname=";

const STOPS = {
  "mosman-park": { feed: "Mosman Park Stn", name: "Mosman Park" },
  "city-west": { feed: "City West Stn", name: "City West" },
};

// Which trains count as going "towards" a place from a given stop.
// From City West only Fremantle-bound trains reach Mosman Park (Claremont/Airport line trains don't).
const TOWARDS = {
  perth: { name: "Perth", keep: (dest) => dest === "Perth" },
  fremantle: { name: "Fremantle", keep: (dest) => dest === "Fremantle" },
};

const tag = (b, n) => (b.match(new RegExp(`<${n}>([\\s\\S]*?)</${n}>`)) || [, ""])[1].trim();

// "12/11/2026 12:42:06" (Perth local) -> "2026-11-12T12:42:06+08:00"
function isoFromFeed(s) {
  const m = s.match(/^(\d{1,2})\/(\d{1,2})\/(\d{4}) (\d{1,2}):(\d{2}):(\d{2})$/);
  if (!m) return null;
  const p = (x) => String(x).padStart(2, "0");
  return `${m[3]}-${p(m[2])}-${p(m[1])}T${p(m[4])}:${m[5]}:${m[6]}+08:00`;
}
const msFromIso = (iso) => (iso ? Date.parse(iso) : NaN);

async function loadTrips(feedName) {
  const res = await fetch(URL_BASE + encodeURIComponent(feedName), { cf: { cacheTtl: 20 } });
  if (!res.ok) throw new Error("Transperth feed HTTP " + res.status);
  const xml = await res.text();
  const trips = (xml.match(/<SercoTrip>[\s\S]*?<\/SercoTrip>/g) || []).map((t) => ({
    dest: tag(t, "Destination"),
    cancelled: tag(t, "Cancelled") === "True",
    actual: tag(t, "Actual"),
    scheduled: tag(t, "TripStopSchedule"),
    delayMin: parseInt(tag(t, "MinutesDelayTime"), 10) || 0,
    display: tag(t, "DisplayDelayTime"),
    time12: tag(t, "actualDisplayTime12"),
    platform: tag(t, "Platform").replace(/^\D+/, ""),
  }));
  return { trips, updated: tag(xml, "LastUpdate") };
}

async function board(stopKey, towardsKey) {
  const stop = STOPS[stopKey];
  const towards = TOWARDS[towardsKey];
  if (!stop || !towards) return null;
  const { trips, updated } = await loadTrips(stop.feed);
  const now = Date.now();
  const departures = trips
    .filter((t) => towards.keep(t.dest))
    .map((t) => {
      const due = isoFromFeed(t.actual);
      const scheduled = isoFromFeed(t.scheduled);
      const status = t.cancelled ? "Cancelled" : t.delayMin > 0 ? "Delayed" : "On time";
      return { due, scheduled, status, delayMin: t.delayMin, cancelled: t.cancelled, platform: t.platform || null };
    })
    .filter((d) => d.due && msFromIso(d.due) > now - 60_000)
    .sort((a, b) => msFromIso(a.due) - msFromIso(b.due))
    .slice(0, 6);
  return {
    stop: stop.name,
    towards: towards.name,
    updated: updated ? updated + "+08:00" : null,
    departures,
    alert: null,
  };
}

// Original v1 behaviour, kept so older installs still work.
async function legacy(request) {
  const { trips } = await loadTrips("Mosman Park Stn");
  const nowPerth = Date.now() + 8 * 3600 * 1000;
  const out = [];
  for (const t of trips) {
    if (t.dest === "Fremantle" || t.cancelled) continue;
    const [d, mo, y, h, mi, s] = t.actual.split(/[\/ :]/).map(Number);
    const mins = Math.floor((Date.UTC(y, mo - 1, d, h, mi, s) - nowPerth) / 60000);
    if (mins < 0) continue;
    out.push({ time: t.time12, mins, dest: t.dest, status: t.display });
  }
  out.sort((a, b) => a.mins - b.mins);
  const top = out.slice(0, 3);
  if (new URL(request.url).searchParams.has("json")) return Response.json(top);
  const text = top.length
    ? "Next trains to Perth from Mosman Park: " + top.map((t) => `${t.time} in ${t.mins} min ${t.status}`).join("; ")
    : "No Perth-bound trains listed at Mosman Park right now.";
  return new Response(text);
}

export default {
  async fetch(request) {
    const params = new URL(request.url).searchParams;
    try {
      if (params.has("stop")) {
        const b = await board(params.get("stop"), params.get("towards") || "");
        if (!b) return Response.json({ error: "Unknown stop or towards" }, { status: 400 });
        return Response.json(b, { headers: { "cache-control": "no-store" } });
      }
      return await legacy(request);
    } catch (e) {
      if (params.has("stop")) return Response.json({ error: String(e && e.message || e) }, { status: 502 });
      return new Response("Couldn't get train times");
    }
  },
};

