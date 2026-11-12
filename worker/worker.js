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

// ---------- v3: generic boards for any train station or bus stop ----------
// GET /?mode=train&station=Mosman%20Park%20Stn  -> all departures at that station (app filters by dest)
// GET /?mode=bus&stop=10144                     -> all departures at that bus stop (app filters by route)
// Departure: {due, scheduled, status, delayMin, cancelled, platform, dest, route, realtime}

const perthNow = () => new Date(Date.now() + 8 * 3600 * 1000); // UTC fields == Perth wall clock
const pad2 = (x) => String(x).padStart(2, "0");

async function trainBoard(station) {
  const { trips, updated } = await loadTrips(station);
  const now = Date.now();
  const departures = trips
    .map((t) => {
      const due = isoFromFeed(t.actual);
      return {
        due,
        scheduled: isoFromFeed(t.scheduled),
        status: t.cancelled ? "Cancelled" : t.delayMin > 0 ? "Delayed" : "On time",
        delayMin: t.delayMin,
        cancelled: t.cancelled,
        platform: t.platform || null,
        dest: t.dest,
        route: null,
        realtime: true,
      };
    })
    .filter((d) => d.due && msFromIso(d.due) > now - 60_000)
    .sort((a, b) => msFromIso(a.due) - msFromIso(b.due))
    .slice(0, 12);
  return { stop: station.replace(/ Stn$/, ""), mode: "train", updated: updated ? updated + "+08:00" : null, departures, alert: null };
}

// Transperth website session (cookies + page-scoped token), reused across requests in this isolate.
let session = null; // {cookie, token, at}
const UA = "Mozilla/5.0 (Linux; Android 15) TrainNudge/3.0";

function collectCookies(res) {
  const list = typeof res.headers.getSetCookie === "function" ? res.headers.getSetCookie() : [res.headers.get("set-cookie") || ""];
  return list.map((c) => c.split(";")[0].trim()).filter((c) => c.includes("=")).join("; ");
}

async function getSession(stopNumber, force) {
  if (!force && session && Date.now() - session.at < 20 * 60_000) return session;
  const res = await fetch(
    "https://www.transperth.wa.gov.au/Journey-Planner/Stops-Near-You?locationtype=stop&location=" + encodeURIComponent(stopNumber),
    { headers: { "User-Agent": UA }, redirect: "manual" }
  );
  const html = await res.text();
  const m = html.match(/name="__RequestVerificationToken" type="hidden" value="([^"]+)"/);
  const cookie = collectCookies(res);
  if (!m || !cookie) throw new Error("Couldn't start Transperth session (HTTP " + res.status + ")");
  session = { cookie, token: m[1], at: Date.now() };
  return session;
}

async function busTimetable(stopNumber, retry = true) {
  const s = await getSession(stopNumber, false);
  const n = perthNow();
  const body = new URLSearchParams({
    StopNumber: stopNumber,
    SearchDate: `${n.getUTCFullYear()}-${pad2(n.getUTCMonth() + 1)}-${pad2(n.getUTCDate())}`,
    SearchTime: `${pad2(n.getUTCHours())}:${pad2(n.getUTCMinutes())}`,
    IsRealTimeChecked: "true",
    ReturnNoteCodes: "DV",
    MaxTripCount: "8",
  });
  const res = await fetch("https://www.transperth.wa.gov.au/API/SilverRailRestService/SilverRailService/GetStopTimetableAsync", {
    method: "POST",
    headers: {
      "User-Agent": UA,
      "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
      RequestVerificationToken: s.token,
      ModuleId: "5310",
      TabId: "141",
      "X-Requested-With": "XMLHttpRequest",
      Cookie: s.cookie,
    },
    body,
  });
  if ((res.status === 401 || res.status === 403) && retry) {
    session = null;
    await getSession(stopNumber, true);
    return busTimetable(stopNumber, false);
  }
  if (res.status === 429) throw new Error("Transperth is rate-limiting, try again in a minute");
  if (!res.ok) throw new Error("Transperth bus API HTTP " + res.status);
  return res.json();
}

// "2026-11-12T13:14" + "13:16:30" -> ISO with +08:00, rolling past midnight if needed.
function busIso(departTime, estimate) {
  if (!departTime) return null;
  const date = departTime.slice(0, 10);
  if (!estimate) return `${departTime.length === 16 ? departTime + ":00" : departTime}+08:00`;
  let iso = `${date}T${estimate.length === 5 ? estimate + ":00" : estimate}+08:00`;
  const sched = Date.parse(`${departTime.length === 16 ? departTime + ":00" : departTime}+08:00`);
  let t = Date.parse(iso);
  if (t - sched < -12 * 3600_000) t += 24 * 3600_000; // estimate is after midnight
  if (t - sched > 12 * 3600_000) t -= 24 * 3600_000;
  const d = new Date(t + 8 * 3600_000);
  return `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}T${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}:${pad2(d.getUTCSeconds())}+08:00`;
}

async function busBoard(stopNumber) {
  const cacheKey = new Request("https://cache.trainnudge/bus/" + stopNumber);
  const cache = caches.default;
  const hit = await cache.match(cacheKey);
  if (hit) return hit.json();
  const j = await busTimetable(stopNumber);
  if (j.result && j.result !== "success") throw new Error("Transperth bus API: " + j.result);
  const now = Date.now();
  const departures = (j.trips || [])
    .map((t) => {
      const rt = t.RealTimeInfo || null;
      const cancelled = !!(rt && rt.IsCancelled) || !!(t.Summary && t.Summary.RealTimeInfo && t.Summary.RealTimeInfo.IsCancelled);
      const statusText = t.RealTimeStopStatusDetail || "";
      const dm = statusText.match(/(\d+)\s*min/i);
      const late = /delay|late/i.test(statusText);
      const delayMin = late && dm ? parseInt(dm[1], 10) : 0;
      return {
        due: busIso(t.DepartTime, rt && rt.EstimatedDepartureTime),
        scheduled: busIso(t.DepartTime, null),
        status: cancelled ? "Cancelled" : delayMin > 0 ? "Delayed" : "On time",
        delayMin,
        cancelled,
        platform: null,
        dest: (t.Summary && t.Summary.Headsign) || (t.Destination && t.Destination.Name) || "",
        route: (t.Summary && (t.Summary.RouteCode || t.Summary.DisplayRouteCode)) || null,
        realtime: !!t.IsRealTime,
      };
    })
    .filter((d) => d.due && msFromIso(d.due) > now - 60_000)
    .sort((a, b) => msFromIso(a.due) - msFromIso(b.due));
  const out = {
    stop: (j.stop && j.stop.Description) || "Stop " + stopNumber,
    mode: "bus",
    updated: new Date().toISOString(),
    departures,
    alert: null,
  };
  // Cache 45s so several phones/widgets don't hammer Transperth (it rate-limits hard).
  await cache.put(cacheKey, new Response(JSON.stringify(out), { headers: { "cache-control": "max-age=45", "content-type": "application/json" } }));
  return out;
}

export default {
  async fetch(request) {
    const params = new URL(request.url).searchParams;
    try {
      const mode = params.get("mode");
      if (mode === "train" && params.get("station")) {
        return Response.json(await trainBoard(params.get("station")), { headers: { "cache-control": "no-store" } });
      }
      if (mode === "bus" && /^\d{4,6}$/.test(params.get("stop") || "")) {
        return Response.json(await busBoard(params.get("stop")), { headers: { "cache-control": "no-store" } });
      }
      if (mode) return Response.json({ error: "Bad request" }, { status: 400 });
      if (params.has("stop")) {
        const b = await board(params.get("stop"), params.get("towards") || "");
        if (!b) return Response.json({ error: "Unknown stop or towards" }, { status: 400 });
        return Response.json(b, { headers: { "cache-control": "no-store" } });
      }
      return await legacy(request);
    } catch (e) {
      if (params.has("stop") || params.has("mode")) return Response.json({ error: String(e && e.message || e) }, { status: 502 });
      return new Response("Couldn't get train times");
    }
  },
};

