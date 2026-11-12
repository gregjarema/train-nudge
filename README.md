# Train Nudge

A tiny personal Android app for getting to the train (or bus) in Perth on time.

You set up **routes**. A route is: where you leave from (home, work…), the train station or bus
stop you head to, which trains or buses count, how you get there (walk or bike), and the days and
times it applies. When you leave during a route's time window, your phone shows something like
**"7:42 to Perth · on time — Leave now, 3 min spare · then 7:57"** or
**"Bus 970 to Perth · 2 min late"**, with a live countdown. It keeps the notification up to date
every couple of minutes for about 12 minutes, and buzzes again if your service becomes delayed or
cancelled.

Version 3 starts you with three routes (your v2 settings carry over):

- **Morning**: home → Mosman Park, trains to Perth, walking.
- **Office bus**: work → Charles St bus stop 12594 (any bus), walking. Your normal way home.
- **Evening**: work → City West, trains to Fremantle, by bike.

When several routes start from the same place at the same time (Office bus and Evening both leave
from work), you get **one** notification that lists them all, e.g.

```
Bus 970 to Perth · on time
Leave now — 4 min spare
Bus 970 · 6 min (walk 2) — on time
Train City West · 14 min (bike 6) — on time
```

## How it knows you've left

Each route has **Leave detection**:

- **Wi-Fi + location backup** (default): leaving your Wi-Fi counts as leaving, and a 100 m
  "geofence" around the place backs it up.
- **Wi-Fi only**: just the Wi-Fi. Saves battery. It won't nudge you if your Wi-Fi was off or you
  weren't connected.
- **Location only**: just the geofence (slower: Android can take a minute or two to notice).

To use Wi-Fi, stand at the place, connect to its Wi-Fi, open the route and tap **Use the Wi-Fi I'm
connected to now**. You can add up to 3 networks per route (for example "Home-5G" and "Home-2.4G").
"Same Wi-Fi as Work" chips let you copy them from another route. When the phone drops off one of
those networks during the route's window and doesn't reconnect within 20 seconds, that counts as
leaving. If a route has no Wi-Fi names, the old way is used: Wi-Fi dropping while you're within
about 300 m of the place.

While a window is active a small silent "Train Nudge" notification shows (that's what keeps the
Wi-Fi watching alive), with the next times, e.g. "Next to Perth: 6 min · 13 min". It switches
itself off at the end of the window. You get at most one nudge per route every 20 minutes.

## Install on your phone

1. Push this repo to GitHub. The "Build APK" action runs automatically (Actions tab).
2. On your phone, open the repo's **Releases** page, open "Train Nudge (latest build)", tap `train-nudge.apk`.
3. Allow "install unknown apps" for your browser when asked, then install. Installing over
   version 2 keeps your places, days, times and on/off switches.

## First-run setup

1. Open Train Nudge. If anything is missing, a **Finish setting up** card appears.
   Tap **Fix** on each row until it disappears (notifications, precise location, location all the
   time, alarms on Android 12, battery unrestricted).
2. Tap a route card to edit it. Check its start place, stop and times, then **Save**.
3. Tap **+ Route** (bottom right) to add another route.
4. Use the switch on each card to turn a route on or off.
5. Tap **Send test notification** to check it all works (it ignores the time window).

## Editing a route

- **Name**: e.g. "Morning".
- **Train / Bus**.
- **Station or stop**: type part of the name (or the 5-digit stop number for buses), or tap
  **Nearby** to list the closest ones to the route's start place (or to you).
- **Only count**: after you pick a stop, the app checks the live times and shows the destinations
  (trains) or bus numbers there right now. Tap the ones you want. None ticked = all of them.
- **Start place**: **Use current location**, type an address (or `-32.0123, 115.7654`), or tap a
  place you already use in another route (Home, Work…). Give it a name like "Home".
- **Leave detection** and **Wi-Fi** (see above).
- **Getting to the stop**: Walk or Bike. The app works out the time over real paths and roads
  (bike adds a minute for locking up). Use **−** / **+** if you're faster or slower; the total is
  what's used. Services you can't make in time are skipped.
- **Days** and **From / To** times (Perth time).
- **Order**: up/down arrows. When two routes are active at once, the first one in the list is the
  one shown on the widget, and leads the combined notification.
- **Delete** removes the route.

The big card at the top shows the route that matters right now: the next service in big numbers,
the one after, and whether it's on time. Tap the route names at the top of the card to switch, or
the refresh button to check again. If times are more than 30 minutes old you'll see "–".

## Home-screen widget

A small round widget, the same size as an app icon, showing minutes to the next service you can
catch (big) and the one after (small), e.g. **6m** over **13m**. It follows the first route in your
list whose window is active now (or the next one coming up). It shows **–** when there's nothing
to show. Add it by touching and holding the home screen → **Widgets** → **Train Nudge**.

## Shortcuts

Touch and hold the app icon to see up to 4 of your routes. Each opens the app on that route.

## Data and credits

Transperth data available free of charge from www.transperth.wa.gov.au

The list of stations and stops is bundled in the app (`app/src/main/assets/stops.json`). To
rebuild it, download Transperth's GTFS feed
(`https://www.transperth.wa.gov.au/TimetablePDFs/GoogleTransit/Production/google_transit.zip`,
about 27 MB, don't commit it) and run:

```
python3 tools/make_stops.py path/to/google_transit.zip
```

Travel times come from the OpenStreetMap routing servers at routing.openstreetmap.de (FOSSGIS),
© OpenStreetMap contributors. If they can't be reached, the app estimates from the straight-line
distance.

## For developers: Worker JSON format

The app calls the Cloudflare Worker (`TRAINS_URL` in `app/src/main/java/com/greg/trainnudge/Geo.kt`,
source in `worker/worker.js`):

```
GET {TRAINS_URL}?mode=train&station=Mosman%20Park%20Stn
GET {TRAINS_URL}?mode=bus&stop=10144
```

Station names are the live feed's names (the same as `stations` in `stops.json`, e.g.
"City West Stn"). Both return:

```json
{"stop":"Mosman Park","mode":"train","updated":"2026-11-12T07:30:05+08:00",
 "departures":[{"due":"2026-11-12T07:42:00+08:00","scheduled":"2026-11-12T07:40:00+08:00",
   "status":"Delayed","delayMin":2,"cancelled":false,"platform":"1",
   "dest":"Perth","route":null,"realtime":true}],
 "alert":null}
```

- `due` is the live/estimated departure time (ISO 8601 with offset); `scheduled` is the timetable time.
- `dest` is the train destination or bus headsign; `route` is the bus number (null for trains).
  The app filters by these using each route's "Only count" list.
- Errors return `{"error":"..."}` with a 4xx/5xx status. The app then keeps showing the last good
  answer (cached per route) and shows "–" once it's over 30 minutes old.
- Rate limits: Transperth's bus API rate-limits hard, so the app never fetches the same stop more
  than once every 45 seconds, and background refreshes (widget, watching) fetch bus stops at most
  every 5 minutes. Timeouts are 8–10 seconds.
