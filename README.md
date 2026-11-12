# Train Nudge

A tiny personal Android app for two train trips in Perth:

- **Morning**: leaving **home** for **Mosman Park**, train towards **Perth**.
- **Evening**: leaving **work** for **City West**, train towards **Fremantle** (home).

When you walk out the door during that trip's time window, your phone shows a notification
like **"7:42 to Perth · on time — Leave now, 1 min spare · then 7:57"**, with a live countdown.
It keeps that notification up to date every couple of minutes for about 12 minutes, and buzzes
again if your train becomes delayed or cancelled.

## How it knows you've left

1. **Instant mode (fast)**: during each trip's time window the app quietly watches your Wi-Fi.
   When your phone drops off Wi-Fi and you're within about 300 m of home (or work), that counts
   as leaving. A small silent "Train Nudge" notification shows while it's watching, with the
   next trains, e.g. "Next to Perth: 6 min · 13 min". It switches itself off at the end of the window.
2. **Backup**: a 100 m "geofence" around home and work. It's slower (Android can take a minute
   or two to notice), but it always runs.

Either way you only get one notification per trip every 20 minutes, and only on the days/times you choose.

## Install on your phone

1. Push this repo to GitHub. The "Build APK" action runs automatically (Actions tab).
2. On your phone, open the repo's **Releases** page, open "Train Nudge (latest build)", tap `train-nudge.apk`.
3. Allow "install unknown apps" for your browser when asked, then install.
   Installing over version 1 keeps your saved home location and times (they move into the Morning trip).

## First-run setup

1. Open Train Nudge. If anything is missing, a **Finish setting up** card appears at the top.
   Tap **Fix** on each row until the card disappears:
   - **Notifications**: allow.
   - **Precise location**: allow, then choose **Allow all the time** on the screen Android opens next.
   - **Location all the time**: needed so it works with the app closed.
   - **Alarms & reminders** (Android 12 only): allow.
   - **Battery: unrestricted**: allow, so Android doesn't put the app to sleep.
2. In the **Morning · Home → Perth** card:
   - Stand at home and tap **Use current location**, or type your address (or coordinates like
     `-32.0123, 115.7654`) and tap **Set from address**.
   - Pick the **days** (M T W T F S S), the **From / To** times (Perth time), and how many minutes
     it takes you to **walk to the station** (trains you can't make in time are skipped).
   - Defaults: Monday to Friday, 6:00 to 10:00, 5 minute walk.
3. Do the same in the **Evening · Work → Home** card (stand at work for "Use current location").
   Defaults: Monday to Friday, 15:00 to 19:00, 5 minute walk.
4. Use the switch on each card to turn a trip on or off. Tap a card's title to open or close it.
5. Tap **Send test notification** at the bottom to check it all works (this ignores the time window).

The big card at the top shows the trip that matters right now: the next train in big numbers,
the one after, whether it's on time, and when it was last updated. Tap **Morning / Evening** to
switch, or the refresh button to check again. Opening the app always fetches fresh times.

## Home-screen widget

A small round widget, the same size and shape as an app icon. It shows just two numbers: minutes
until the next train you can catch (big) and the one after (small), e.g. **6m** over **13m**.
Delays are included automatically. It shows **–** when there are no times to show.
It follows whichever trip is active now (or coming up next).

To add it on a Pixel:
1. Touch and hold an empty spot on the home screen.
2. Tap **Widgets**.
3. Find **Train Nudge**, then touch and hold the widget and drag it where you want it.

Tap the widget to open the app and refresh the times. The widget updates every minute while the
screen is on, and fetches new times from the internet when you're near a trip's time window.

## Shortcuts

Touch and hold the Train Nudge app icon to see **Mosman Park → Perth** and **City West → Home**.
Each opens the app showing that trip. You can also say "Open Train Nudge" to Google Assistant.

## For developers: Worker JSON format

The app calls the Cloudflare Worker (`TRAINS_URL` in `app/src/main/java/com/greg/trainnudge/Geo.kt`):

```
GET {TRAINS_URL}?stop=mosman-park&towards=perth
GET {TRAINS_URL}?stop=city-west&towards=fremantle
```

Expected JSON:

```json
{"stop":"Mosman Park","towards":"Perth","updated":"2026-11-12T07:30:05+08:00",
 "departures":[{"due":"2026-11-12T07:42:00+08:00","scheduled":"2026-11-12T07:40:00+08:00",
   "status":"Delayed","delayMin":2,"cancelled":false,"platform":"1"}],
 "alert":null}
```

- `due` is the live/estimated departure time (ISO 8601 with offset); `scheduled` is the timetable time.
- `status` is free text ("On time", "Delayed", "Cancelled"); `cancelled: true` also marks a cancellation.
- `alert` is optional free text shown under the train details.

If the response isn't JSON (or has no departures) the app falls back to "text mode": it shows the
plain text as-is in the notification and app, and "–" on the widget. Timeouts are 8 seconds and the
last good answer for each trip is cached on the phone.
