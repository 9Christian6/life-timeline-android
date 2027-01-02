# Life Timeline for Android

Life Timeline brings the desktop [Life Timeline with Calendar](https://github.com/9Christian6/life-timeline-calendar) interface to Android. The five tabs share the same light and dark themes. Open **Appearance** to customize each theme’s page background, panel background, text, accent and font.

## Your library

**Photostreak** counts consecutive local dates with at least one photo or video in the indexed library. The streak stays active until the end of today if your last qualifying photo or video was yesterday. WhatsApp media and recognizable screenshots do not count. Gallery filters leave the count unchanged. With desktop USB sync enabled, the streak combines photo dates from both libraries, including photos waiting for FolderSync and older photos kept only on desktop.

- **Timeline** groups photos, videos, journal entries and walks by date. Expand a day’s sections to see additional media, read full entries or open its walk map. Sort by date, jump to a month or drag the month scrollbar while it is visible.
- **Photos** shows the media library. Swipe between photos and videos from the same day. **Original** saves a copy of the source file. Videos play in the device’s native player.
- **Journal** shows full entries alongside thumbnails from the same day.
- **Walks** opens on **Daily activity** with walking routes and destinations reached on foot or by car. Saved and imported walks appear on their recorded dates alongside walks from the daily log. Scroll the day cards from newest to oldest, or drag the scrollbar on the right to jump between months. When the history spans one month, the scrollbar jumps between recorded days. Undated recordings appear in their own card at the end. The Walks tab also contains tracking, merging, and automatic calendar export controls. Walks recorded on the phone appear in Timeline and are copied to the desktop by the existing USB sync. While enabled, the foreground service requests locations every 12 seconds during movement and every 45 seconds when idle. Android may delay or omit fixes. This can increase battery use. Daily CSV files in app-private storage retain timestamp, local time, estimated activity, coordinates in hundred-thousandths of a degree and accuracy in meters until app data is cleared. Paired activity backup includes these logs. Calendar exports exclude them. Stop tracking from Walks or the notification.

A walk needs three minutes of movement, 200 meters of travel and a point at least 100 meters from the start. One-way walks count. A pause keeps the walk open. Walking again after a break continues the same recording once movement is confirmed. The default inactivity limits are 90 minutes at a saved destination or back near the start, two hours elsewhere and up to four hours without reliable evidence of a stop. Confirmed transport ends the session. See [walk sessions and visits](docs/walk-sessions.md) for tuning and recovery. Existing recordings are grouped on read, preserving originals and manual merges.

Tap **Pan and zoom map** to enable gestures and **Done moving map** to resume scrolling through the day. The selected walk shows distance, recorded duration, and average speed above the map. Tap a route or its legend entry to focus it and update the metrics. Distance is available for untimed routes. **Details** opens the walk and its original recordings. Previously recorded parts that belong to one outing appear together in Timeline and Walks, including manual merges from recording history.

Use **Photo folders** to control which albums appear throughout the app. WhatsApp media is hidden by default. **Library sources** grants access to photos and videos, imports a dated plain-text journal or imports Location Tracker `.walk` and `.walk2`, GPX and KML routes. To import an export from the former standalone Location Tracker app, select its recording files here.

Walk maps place photos with available GPS metadata within 50 meters of the route, when their capture time agrees with the walk if both are known. With a known capture time and no GPS, they can estimate a position between timed route samples no more than two minutes apart. Allow access to photo location through **Library sources** for GPS markers. OpenStreetMap provides map tiles when online. Route lines and thumbnails are drawn locally.

## Automatic Wi-Fi and VPN sync

For this desktop, the calendar uses its Tailscale HTTPS address first. If name resolution or connection establishment fails, the app tries the same RustiCal instance on the home network over HTTPS on port 8443. The fallback is restricted to the configured desktop hostname and checks the private calendar CA public key in addition to normal HTTPS verification. Keep both endpoints and the CA pin in `CalendarConnection.java` in sync when changing servers. The original account address still identifies saved events and pending changes.

**Retry connection** shows connection progress, reports success as event sync starts, and displays the reason for a failed connection above the button.

Open **Library sources → Library sync** to see the last calendar snapshot, walk and journal sync, and original upload progress. **Sync all** requests a fresh sync. The app asks before a manual transfer of originals on a metered network.

When Wi-Fi or a VPN becomes available the phone requests a calendar refresh, enabled walk exports and a library sync. Android may defer jobs. The library jobs also run periodically, with a requested interval of 15 minutes. A paired desktop receives walks, grouping information and photo dates. Its journal, walks and photo dates come back to the phone. The calendar uses the saved RustiCal account independently of library pairing. Offline edits retain their normal conflict checks.

Automatic uploads of supported original photos and videos require unmetered Wi-Fi. Only files directly in the primary **DCIM/Camera** folder are included in Wi-Fi uploads, USB imports and outgoing photo dates. Browsing on the phone still shows all permitted albums. Verified USB camera receipts avoid uploading media again when Android masks GPS metadata. The desktop skips matching SHA-256 content in its inventory. Interrupted transfers resume. Phone deletions do not delete the archive. Keep the desktop awake and signed in. Away from home, enable the FRITZ!Box WireGuard profile with a route to the desktop subnet, or use the paired Tailscale endpoint. A VPN connection triggers calendar, journal, walk and activity sync, including when a split tunnel leaves cellular as the default. While the VPN is active, camera photos, videos and photo dates are excluded, including from Sync all. Automatic media transfers resume on direct unmetered Wi-Fi. Other records and calendar updates still use data.

For a new desktop pairing over authorized USB, run `python3 calendar-usb-setup.py --server https://HOME_ADDRESS:8444 --library-fallback https://TAILSCALE_ADDRESS:8444 --token-file ~/.config/life-timeline/pi-sync-token` with the actual paired addresses. The public TLS certificate in `app/src/main/res/raw/library_desktop.pem` and the domain entries in `network_security_config.xml` must match the desktop. Renew this certificate and update the phone before 3 April 2029 or when addresses change. The private key and pairing token stay out of Git. A single trusted HTTPS endpoint, such as a future Pi, can also be paired directly from Library sync.

Without pairing, **Sync all** can still open the configured FolderSync photo pair. The existing desktop USB process also remains available for journal and walk transfers.

## Calendar

The first time you connect Calendar, open the **Calendar menu**, tap **Sign in**, and enter your RustiCal server’s HTTPS origin, username and app token. The address must be reachable from the phone. For a LAN RustiCal setup with a private CA, install that server’s CA certificate through Android’s certificate settings. The desktop Timeline launcher serves a loopback address, so use the RustiCal address exposed to your phone. Life Timeline saves the sign-in using Android Keystore and connects automatically when reopened. To remove the saved sign-in, choose **Calendar menu → Sign out**. To provision the account from your computer, connect an authorized USB device, choose **Sign in → Use USB setup**, and run `python3 calendar-usb-setup.py --server HTTPS_ORIGIN --username USER --token-file TOKEN_FILE`. The app token is encrypted for that setup session before it is sent over USB.

The Walk dropdown also appears on Timeline maps and in Details. In Details it switches between walks sharing a date, or between undated routes.

The Calendar tab opens in Week view on phones. The calendar uses the full screen. Use the Calendar menu to switch tabs or Android Back to return to the last tab.

**Merge events** in the Calendar menu sends pending edits and refreshes events from the same RustiCal account used on desktop. It combines independent edits to simple events, such as a title change and a time change. After a merge, undo restores the desktop version. Competing changes, conflicting deletions, meetings with attendees and conflicting recurring series need review.

Calendar supports the desktop calendar’s day, week and month views, search, shared CalDAV calendars, event and recurrence editing, local undo and redo, iCalendar exports and OneCalendar colors. On phones, swipe left or right across the grid to move one day, week, or month in the current view. Tap **Today** to jump to the current day, week, or month without changing views. Swipe in the month picker to browse months. Tap the date in the toolbar to open the picker, or tap a date number in Month view or a day heading in Week view to open that day. The **Calendar menu** contains the view switcher, search, history controls, and settings. Tap outside the Calendar menu to dismiss it without opening an event. Scroll directly over events, including selected ones. Hold an event or its resize handle for half a second before dragging to change its time. Drag a timed event to move it in half-hour increments, then release to place it at the previewed time. Tap an empty time slot to create a one-hour event, or tap an empty date in Month view to create an all-day event. You can also use **＋** or press and hold a time or date. The desktop timer uses the connected server’s timer endpoint.

When offline event changes conflict, tap **Resolve conflicts** above the calendar. Pick an event, compare **Phone** and **Server**, then select one and confirm. This applies to the whole event, including any recurring series. Close the dialog to leave changes pending. The app checks the server again before saving. If the event changed or connectivity dropped, reconnect and tap **Reload**.

Open Calendar while connected to RustiCal to save a copy of your calendars on the phone. You can browse and search the saved events offline, including recurring events. The Calendar tab shows when the copy was last synced. You can create, edit, move, resize and delete events offline, including undoing and redoing changes. You can also create or rename a calendar and export a saved calendar while offline. The desktop timer requires a connection to the desktop. Life Timeline saves changes on the phone and uploads them when it reconnects to RustiCal. It also refreshes the full calendar copy, including changes made on the desktop. If the same event changed on the server in the meantime, the phone keeps your change for review. Use the event menu to copy your edit to a separate event or discard the offline change and review the server version. Signing out removes the downloaded copy. Pending events are retained for the same account.

## Build

Open the project in Android Studio with a full JDK 17 or newer and Android SDK 34. Run `./gradlew :app:assembleDebug` to build the APK.

The Calendar assets are bundled with the app, with source and license in `calendar/`. After changing that frontend, use Node.js 22 and run:

```sh
npm --prefix calendar ci
npm --prefix calendar run build
node --test calendar/test/*.test.js
```

For the locally signed update APK, use `./package-release.sh` with Android SDK Build Tools 36. It uses the signing key in `~/.local/share/life-timeline/android-signing/` and writes `app/build/outputs/apk/release/LifeTimeline.apk`. Keep that key to sign updates to the installed app.

## Daily movement and places

Open **Walks → Daily activity** and choose a day.
Colored lines show individual walks. Use the **Walk** dropdown to choose a route and the slider beside the map to move along it. Blue pins show places reached by car and purple pins show places reached on foot.
Tap an activity to zoom, change its label for that interval, or save its location.
A saved place uses the center of the stop or the last point of a movement.
Choose a name, activity and radius (20–500 m). For example, save your climbing gym
as Bouldering. This label is an inference from your visit, not an exercise measurement.
In a recorded walk, open **Details → Visited places** for stops of at least three
minutes. A saved place supplies its name and activity. Sightseeing uses the longer
ordinary pause allowance away from the starting point. Short approaches beside a drive or bike ride
are labeled incidental. Location gaps over two minutes break map lines.

**Places** lists saved rules and suggests locations visited for at least ten minutes on
two distinct days. Review the coordinates before naming a place. Edit or forget a rule
there. Paired activity backups include rules and corrections. Daily history
is recalculated when opened using the original CSV observations. Corrections take
priority over place labels and can be reset. Existing exported walks, calendar events
and previously recorded walk boundaries are left intact. Map tiles come from
OpenStreetMap, which receives requests for the viewed area.

Run the standalone movement regression checks with JDK 17 from the project root.

```sh
classes=$(mktemp -d)
javac -d "$classes" app/src/main/java/io/github/lifetimeline/{DayLog,Movement,OutingBoundary,TrackStore,WalkCandidate,VisitTracker,WalkSession,TransportEvidence,SessionFiles}.java tests/{WalkRegression,WalkSessionRegression}.java
java -ea -cp "$classes" io.github.lifetimeline.WalkRegression
java -ea -cp "$classes" io.github.lifetimeline.WalkSessionRegression
```

### Library data and recovery

Use the same desktop receiver for the home HTTPS address and the optional VPN HTTPS address under **Library sources → Library sync → Change server**. Both must identify the same library. After the first successful connection an unexpected receiver identity stops the transfer until the server settings are reviewed and paired again. Connect Tailscale on the phone and desktop for remote use. No public port forwarding is required. Calendar still uses its own CalDAV connection.

The desktop receiver must support phone records. Older receivers continue to handle the original library transfer and show an upgrade message for the new records. Activity and imports have a separate sync status and retry independently of the desktop journal download. These transfers include sensitive daily location observations, user-defined places, movement corrections, walk grouping and transport boundaries. Only use a trusted private desktop. The service keeps versions of changed phone records. Changes to desktop files do not silently replace phone imports. Activity records are archived for recovery, with no automatic restore over phone data. Account secrets and pending calendar edits stay local until the relevant account can synchronize.
