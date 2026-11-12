# Train Nudge

Tiny personal Android app. When you leave home (100 m geofence), it fetches the next
Perth-bound trains from Mosman Park via a Cloudflare Worker and shows a notification.
Only fires in the days/times you choose in the app (default every day, 6:00 am to 10:00 pm Perth time).

## Install on your phone
1. Push this repo to GitHub. The "Build APK" action runs automatically (Actions tab).
2. Open the repo's **Releases** page on your phone, open "Train Nudge (latest build)", tap `train-nudge.apk`.
3. Allow "install unknown apps" for your browser when asked, then install.

## First run
1. Tap **1. Allow permissions**. Allow notifications and precise location, then choose **Allow all the time**
   on the settings screen Android opens. Also set the app's battery usage to Unrestricted.
2. Stand at home and tap **2. Set home here**. Or type an address (or coordinates like `-32.0123, 115.7654`)
   into the **Address or lat, lng** box and tap **Set home from address**.
3. Tap **3. Send test notification** to check the Worker URL works (this ignores the days/times window).
4. Under **Notify on these days/times (Perth time)**, tick the days you want and tap **From** / **To** to set the
   times. A window that ends before it starts (e.g. 22:00 to 02:00) runs overnight.

The Worker URL is `TRAINS_URL` in `app/src/main/java/com/greg/trainnudge/Geo.kt`.
Geofences are re-registered after a reboot or an app update.
