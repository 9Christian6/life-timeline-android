# Life Timeline for Android

The Android app uses the Life Timeline layout for camera photos and videos, journal entries and walking routes. It works without the desktop service. Open **Library sources** to grant camera-media access, import a dated plain-text journal, or import Location Tracker `.walk` and `.walk2`, GPX or KML files. Imports are copied into private app storage. Reimport a file to refresh it.

Walk previews load OpenStreetMap tiles when available. Photos, journal text and the route overlay are read or drawn locally. Android blocks access to Location Tracker's private directory, so select route files previously copied from it. The desktop Life Timeline importer can copy those files from a USB-connected phone running a debuggable Location Tracker build.

Open this directory in Android Studio with JDK 17 or newer and Android SDK 34. The standard debug build is `./gradlew :app:assembleDebug`. Install only an APK signed by a key you trust.

For the local release build, run `./package-release.sh` with a full JDK and Android SDK build-tools 36 installed. It keeps the release signing key outside the project in `~/.local/share/life-timeline/android-signing/` and writes the signed APK to `app/build/outputs/apk/release/LifeTimeline.apk`. Keep that key to sign updates to the installed app.
