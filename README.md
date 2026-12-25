# Life Timeline for Android

Life Timeline brings the desktop [Life Timeline with Calendar](https://github.com/9Christian6/life-timeline-calendar) interface to Android. The five tabs share the same light and dark themes. Open **Appearance** to customize each theme’s page background, panel background, text, accent and font.

## Your library

**Photostreak** counts consecutive local dates with at least one photo or video in the indexed library. The streak stays active until the end of today if your last qualifying photo or video was yesterday. WhatsApp media and recognizable screenshots do not count. Gallery filters leave the count unchanged. With desktop USB sync enabled, the streak combines photo dates from both libraries, including photos waiting for FolderSync and older photos kept only on desktop.

- **Timeline** groups photos, videos, journal entries and walks by date. Expand a day’s sections to see additional media, read full entries or open its walk map. Sort by date, jump to a month or drag the month scrollbar while it is visible.
- **Photos** shows the media library. Swipe between photos and videos from the same day. **Original** saves a copy of the source file. Videos play in the device’s native player.
- **Journal** shows full entries alongside thumbnails from the same day.
- **Walks** shows a map for each day, plus any undated walks. The same tab can enable or stop automatic walk detection and open **Manage recordings** for recording history, merged outings, and calendar export settings. Walks recorded on the phone appear in Timeline and are copied to the desktop by the existing USB sync. Automatic detection keeps candidates in memory. It saves routes that last at least five minutes, cover at least 300 meters, get at least 100 meters away, and finish within 60 meters of their starting point. A likely break can keep an unfinished walk open for up to eight minutes when walking resumes near the pause point. Longer stops, distant restarts, and transitions into cycling or driving end the candidate. One-way walks can still be imported. Tap **Pan and zoom map** to enable gestures and **Done moving map** to resume scrolling through the day. The selected walk shows distance, recorded duration, and average speed above the map. Tap a route or its legend entry to focus it and update the metrics. Distance is available for untimed routes. **Details** opens the walk and its original recordings. Previously recorded parts that belong to one outing appear together in Timeline and Walks, including manual merges from recording history.

Use **Photo folders** to control which albums appear throughout the app. WhatsApp media is hidden by default. **Library sources** grants access to photos and videos, imports a dated plain-text journal or imports Location Tracker `.walk` and `.walk2`, GPX and KML routes. To import an export from the former standalone Location Tracker app, select its recording files here.

Walk maps place photos with available GPS metadata within 50 meters of the route, when their capture time agrees with the walk if both are known. With a known capture time and no GPS, they can estimate a position between timed route samples no more than two minutes apart. Allow access to photo location through **Library sources** for GPS markers. OpenStreetMap provides map tiles when online. Route lines and thumbnails are drawn locally.

The desktop USB mirror continues to supply the journal and walks offline and updates in the background when the desktop replaces it. The Android app also prepares the media index for the desktop’s optional USB archive import. **Sync photos** opens the configured FolderSync photo-pair action directly on the phone. Enable deep links in FolderSync, then paste the pair’s Sync link under **Library sources → Set up FolderSync**.

## Calendar

The first time you connect Calendar, open the **Calendar menu**, tap **Sign in**, and enter your RustiCal server’s HTTPS origin, username and app token. The address must be reachable from the phone. For a LAN RustiCal setup with a private CA, install that server’s CA certificate through Android’s certificate settings. The desktop Timeline launcher serves a loopback address, so use the RustiCal address exposed to your phone. Life Timeline saves the sign-in using Android Keystore and connects automatically when reopened. To remove the saved sign-in, choose **Calendar menu → Sign out**. To provision the account from your computer, connect an authorized USB device, choose **Sign in → Use USB setup**, and run `python3 calendar-usb-setup.py --server HTTPS_ORIGIN --username USER --token-file TOKEN_FILE`. The app token is encrypted for that setup session before it is sent over USB.

The Calendar tab opens in Week view on phones. It supports the desktop calendar’s day, week and month views, search, shared CalDAV calendars, event and recurrence editing, local undo and redo, iCalendar exports and OneCalendar colors. On phones, swipe left or right across the grid to move one day, week, or month in the current view. Swipe in the month picker to browse months. Tap the date in the toolbar to open the picker, or tap a date number in Month view or a day heading in Week view to open that day. The **Calendar menu** contains the view switcher, search, history controls, and settings. Hold and drag a timed event to move it in half-hour increments, then release to place it at the previewed time. Tap an empty time slot to create a one-hour event, or tap an empty date in Month view to create an all-day event. You can also use **＋** or press and hold a time or date. The desktop timer uses the connected server’s timer endpoint.

## Build

Open the project in Android Studio with a full JDK 17 or newer and Android SDK 34. Run `./gradlew :app:assembleDebug` to build the APK.

The Calendar assets are bundled with the app, with source and license in `calendar/`. After changing that frontend, use Node.js 22 and run:

```sh
npm --prefix calendar ci
npm --prefix calendar run build
node --test calendar/test/*.test.js
```

For the locally signed update APK, use `./package-release.sh` with Android SDK Build Tools 36. It uses the signing key in `~/.local/share/life-timeline/android-signing/` and writes `app/build/outputs/apk/release/LifeTimeline.apk`. Keep that key to sign updates to the installed app.
