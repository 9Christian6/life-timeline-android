# Life Timeline for Android

The Android app uses the Life Timeline layout for on-device photos and videos, journal entries and walking routes. The optional Life Timeline desktop USB sync mirrors the desktop journal and walks into Android’s app-specific storage. While that copy exists, Journal and Walks use it and continue working offline. The phone automatically rereads it when the desktop replaces it. With desktop USB sync configured, the Android app also prepares a media index in its app-specific storage so the desktop can import a configured range of older photos and videos over USB.

In **Timeline**, the vertical scrollbar appears as you scroll or hover over its track and previews the active month. Drag it to jump to another month. More months load automatically. Use **Photo folders** to control which folders appear. WhatsApp media is hidden by default.

Use **Library sources** to grant photo and video access. The gallery reads all local albums Android allows it to see, including restored and downloaded media. It uses Android’s capture date when available, then a recognizable date in the filename or embedded photo metadata, then the file’s modification time. A phone without a desktop mirror can also import a dated plain-text journal, or import Location Tracker `.walk` and `.walk2`, GPX or KML files. Imports are copied into private app storage.

Walk previews load OpenStreetMap tiles when available. Photos, journal text and the route overlay are read or drawn locally. Android blocks access to Location Tracker's private directory, so select route files previously copied from it. The desktop Life Timeline importer can copy those files from a USB-connected phone running a debuggable Location Tracker build.

Open this directory in Android Studio with JDK 17 or newer and Android SDK 34. The standard debug build is `./gradlew :app:assembleDebug`. Install only an APK signed by a key you trust.

For the local release build, run `./package-release.sh` with a full JDK and Android SDK build-tools 36 installed. It keeps the release signing key outside the project in `~/.local/share/life-timeline/android-signing/` and writes the signed APK to `app/build/outputs/apk/release/LifeTimeline.apk`. Keep that key to sign updates to the installed app.

Walks recorded on the same day appear together on one map, with a different color for each walk. The legend opens individual routes.

A day with multiple walks opens a shared map with a separate color for each walk. Scroll over the map to zoom. Select a route on the map or in the legend to focus it, and use **Show all walks** to return to the overview. **Details** opens an individual walk and its download.

Videos open in the native Android player from their original on-device files. The gallery keeps its place when the player is closed.
