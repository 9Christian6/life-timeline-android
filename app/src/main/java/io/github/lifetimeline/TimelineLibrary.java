package io.github.lifetimeline;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Size;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

final class TimelineLibrary {
    private static final long SOURCE_LIMIT = 16L * 1024 * 1024;
    private static final Pattern WHATSAPP_NAME = Pattern.compile("(?i)(?:^|[_-])WA\\d{3,}(?:[.~_-]|$)");
    private static final Set<String> EXIF_IMAGES = Set.of(
            "image/jpeg", "image/heic", "image/heif", "image/tiff", "image/x-adobe-dng", "image/webp");
    private static final String[][] EXIF_DATES = {
            {"DateTimeOriginal", "OffsetTimeOriginal"},
            {"DateTimeDigitized", "OffsetTimeDigitized"},
            {"DateTime", "OffsetTime"},
    };

    record Media(String id, String name, Uri uri, String mime, boolean video, boolean converted,
                 long timestamp, long indexedTime, long length, String phonePath, String folder, boolean whatsapp) {
        boolean cameraOriginal() {
            return "Phone/DCIM/Camera".equals(folder)
                    && phonePath != null && phonePath.equals("/storage/emulated/0/DCIM/Camera/" + name);
        }

        boolean countsForPhotoStreak() {
            if (whatsapp) return false;
            String lowerName = name.toLowerCase(java.util.Locale.ROOT);
            if (lowerName.startsWith("screenshot") || lowerName.startsWith("screen shot")
                    || lowerName.startsWith("screen_shot")) return false;
            for (String part : folder.toLowerCase(java.util.Locale.ROOT).split("/")) {
                if (part.equals("screenshots") || part.equals("screen shots") || part.equals("screen_shots")) return false;
            }
            return true;
        }

        JSONObject json() {
            return object("id", id, "name", name, "video", video, "converted", converted,
                    "folder", folder, "whatsapp", whatsapp);
        }
    }

    record Walk(String id, String filename, Path file, String member, TrackFiles.Route route, List<Walk> parts) {
        boolean isOuting() {
            return !parts.isEmpty();
        }

        boolean recordedLocally(Path appFiles) {
            if (isOuting()) return parts.stream().allMatch(part -> part.recordedLocally(appFiles));
            return member == null && file != null && appFiles.resolve("walks").equals(file.getParent())
                    && TrackStore.validName(filename);
        }

        InputStream open() throws IOException {
            if (isOuting()) throw new IOException("Download the individual source recordings");
            if (member == null) return Files.newInputStream(file);
            ZipFile archive = new ZipFile(file.toFile());
            try {
                var entry = archive.getEntry(member);
                if (entry == null) throw new IOException("Walk file is no longer available");
                return new FilterInputStream(archive.getInputStream(entry)) {
                    @Override public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            archive.close();
                        }
                    }
                };
            } catch (IOException | RuntimeException error) {
                archive.close();
                throw error;
            }
        }

        JSONObject link() {
            return object("id", id, "name", route.name());
        }

        JSONObject json() {
            JSONArray segments = new JSONArray();
            JSONArray timestamps = new JSONArray();
            for (var segment : route.segments()) {
                JSONArray points = new JSONArray();
                JSONArray times = new JSONArray();
                for (var point : segment) {
                    points.put(new JSONArray(List.of(point.lon(), point.lat())));
                    times.put(point.time() == null ? JSONObject.NULL : Instant.ofEpochMilli(point.time()).toString());
                }
                segments.put(points);
                timestamps.put(times);
            }
            JSONObject result = object("id", id, "name", route.name(), "filename", filename,
                    "segments", segments, "timestamps", timestamps);
            if (isOuting()) {
                JSONArray recordings = new JSONArray();
                for (Walk part : parts) {
                    recordings.put(object("id", part.id(), "name", part.route().name(), "filename", part.filename()));
                }
                try {
                    result.put("parts", recordings);
                } catch (JSONException invalid) {
                    throw new IllegalArgumentException(invalid);
                }
            }
            return result;
        }
    }

    private static final class Day {
        final List<Media> photos = new ArrayList<>();
        final List<String> journal = new ArrayList<>();
        final List<Walk> routes = new ArrayList<>();

        JSONArray photoFolders() {
            Map<String, int[]> folders = new TreeMap<>();
            for (Media item : photos) {
                int[] counts = folders.computeIfAbsent(item.folder(), ignored -> new int[2]);
                counts[0]++;
                if (item.whatsapp()) counts[1]++;
            }
            JSONArray result = new JSONArray();
            folders.forEach((folder, counts) -> result.put(object("folder", folder,
                    "count", counts[0], "whatsapp", counts[1])));
            return result;
        }

        JSONObject json() {
            return object("photos", new JSONArray(photos.stream().map(Media::json).collect(java.util.stream.Collectors.toList())),
                    "journal", new JSONArray(journal),
                    "routes", new JSONArray(routes.stream().map(Walk::link).collect(java.util.stream.Collectors.toList())));
        }
    }

    final Map<String, Media> media = new HashMap<>();
    final Map<String, Walk> walks = new HashMap<>();
    private final Map<String, Walk> outingsByPart = new HashMap<>();
    private final TreeMap<LocalDate, Day> days = new TreeMap<>(Comparator.reverseOrder());
    private final List<Walk> undated = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private Day day(LocalDate date) {
        return days.computeIfAbsent(date, ignored -> new Day());
    }

    int photoStreak(LocalDate today, Set<LocalDate> desktopPhotoDays) {
        LocalDate date = today;
        if (!hasStreakPhoto(date) && !desktopPhotoDays.contains(date)) date = date.minusDays(1);
        int count = 0;
        while (hasStreakPhoto(date) || desktopPhotoDays.contains(date)) {
            count++;
            date = date.minusDays(1);
        }
        return count;
    }

    private boolean hasStreakPhoto(LocalDate date) {
        Day day = days.get(date);
        return day != null && day.photos.stream().anyMatch(Media::countsForPhotoStreak);
    }

    private JSONObject photoDays() {
        JSONArray dates = new JSONArray();
        days.forEach((date, day) -> {
            if (day.photos.stream().anyMatch(item -> item.cameraOriginal() && item.countsForPhotoStreak())) {
                dates.put(date.toString());
            }
        });
        return object("days", dates);
    }

    static Set<LocalDate> readDesktopPhotoDays(Path directory) {
        if (directory == null) return Set.of();
        try (InputStream input = Files.newInputStream(directory.resolve("desktop-photo-days.json"))) {
            var data = new JSONObject(new String(readSource(input), StandardCharsets.UTF_8));
            JSONArray dates = data.getJSONArray("days");
            Set<LocalDate> result = new java.util.HashSet<>();
            for (int i = 0; i < dates.length(); i++) result.add(LocalDate.parse(dates.getString(i)));
            return result;
        } catch (IOException | JSONException | java.time.DateTimeException invalid) {
            return Set.of();
        }
    }

    private Path desktopMirror;

    private List<VisitTracker.Visit> visitsFor(Walk walk) throws IOException {
        String name = walk.filename();
        if (!TrackStore.validName(name)) return List.of();
        String extra = name + SessionFiles.SUFFIX;
        byte[] visits = null;
        if (walk.member() == null) {
            Path local = walk.file().resolveSibling(extra);
            if (Files.isRegularFile(local)) {
                try (var in = Files.newInputStream(local)) { visits = readSource(in); }
            }
        }
        if (visits == null && desktopMirror != null) {
            try (var zip = new ZipFile(desktopMirror.toFile())) {
                String member = walk.member() == null ? "routes/" + name : walk.member();
                var entry = zip.getEntry(member + SessionFiles.SUFFIX);
                if (entry != null) {
                    try (var in = zip.getInputStream(entry)) { visits = readSource(in); }
                }
            }
        }
        if (visits == null) return List.of();
        try (var in = walk.open()) {
            return SessionFiles.visits(name, readSource(in), visits);
        }
    }

    JSONObject walkDetail(Walk selected) {
        Map<String, Walk> choices = new LinkedHashMap<>();
        if (selected.route().dates().isEmpty()) {
            for (Walk walk : undated) choices.put(walk.id(), walk);
        }
        for (LocalDate date : selected.route().dates()) {
            for (Walk walk : walksOn(date)) choices.put(walk.id(), walk);
        }
        choices.putIfAbsent(selected.id(), selected);
        JSONObject detail = selected.json();
        try {
            var stops = new JSONArray();
            for (Walk part : selected.isOuting() ? selected.parts() : List.of(selected)) {
                try {
                    for (var visit : visitsFor(part)) {
                        stops.put(object("session", part.filename(), "arrival", visit.arrival(),
                                "departure", visit.departure(), "duration", visit.departure() - visit.arrival(),
                                "lat", visit.center().latitude(), "lon", visit.center().longitude(),
                                "accuracy", visit.accuracy(), "name", visit.name(), "description", visit.description()));
                    }
                } catch (IOException error) {
                    detail.put("visitWarning", "Some visit details could not be verified.");
                }
            }
            detail.put("visits", stops);
            detail.put("choices", new JSONArray(choices.values().stream().map(Walk::link).collect(java.util.stream.Collectors.toList())));
        } catch (JSONException invalid) {
            throw new IllegalArgumentException(invalid);
        }
        return detail;
    }

    JSONObject summary() {
        JSONArray rows = new JSONArray();
        days.forEach((date, day) -> rows.put(object("date", date.toString(),
                "photos", day.photos.size(), "photo_folders", day.photoFolders(),
                "journal", day.journal.size(), "routes", day.routes.size())));
        return object("days", rows, "media", media.size(), "routes", walks.size() - outingsByPart.size(),
                "journals", days.values().stream().mapToInt(day -> day.journal.size()).sum(),
                "undated", new JSONArray(undated.stream().map(Walk::link).collect(java.util.stream.Collectors.toList())),
                "warnings", new JSONArray(warnings));
    }

    JSONObject day(String key) {
        try {
            Day day = days.get(LocalDate.parse(key));
            return day == null ? null : day.json();
        } catch (java.time.DateTimeException invalid) {
            return null;
        }
    }

    List<LocalDate> walkDates() {
        return days.entrySet().stream().filter(entry -> !entry.getValue().routes.isEmpty())
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toList());
    }

    List<Walk> walksOn(LocalDate date) {
        Day day = days.get(date);
        return day == null ? List.of() : day.routes;
    }

    List<Walk> undatedWalks() {
        return undated;
    }

    JSONObject dayWalks(String key, ContentResolver resolver, boolean originalLocation) {
        Day day;
        try {
            day = days.get(LocalDate.parse(key));
        } catch (java.time.DateTimeException invalid) {
            return null;
        }
        if (day == null) return null;
        JSONArray routes = new JSONArray();
        for (Walk walk : day.routes) routes.put(walk.json());
        JSONArray photos = new JSONArray();
        ZoneId zone = ZoneId.systemDefault();
        if (!day.routes.isEmpty()) {
            for (Media item : day.photos) {
                if (item.video()) continue;
                ExifInterface exif = readPhotoMetadata(resolver, item, originalLocation);
                float[] location = new float[2];
                double[] gps = exif != null && exif.getLatLong(location)
                        ? new double[]{location[1], location[0]} : null;
                long time = MediaDates.captureTime(item.indexedTime(), item.name(), zone, () -> embeddedDate(exif, zone));
                double[] position = WalkPhotos.place(gps, time, day.routes);
                if (position != null) photos.put(object("id", item.id(), "estimated", gps == null,
                        "position", new JSONArray(List.of(position[0], position[1]))));
            }
        }
        return object("routes", routes, "photos", photos);
    }

    private static ExifInterface readPhotoMetadata(ContentResolver resolver, Media media, boolean originalLocation) {
        if (!EXIF_IMAGES.contains(media.mime())) return null;
        if (originalLocation) {
            try (InputStream input = resolver.openInputStream(MediaStore.setRequireOriginal(media.uri()))) {
                if (input != null) return new ExifInterface(input);
            } catch (IOException | RuntimeException ignored) {
                // Limited photo access can still expose capture timestamps.
            }
        }
        try (InputStream input = resolver.openInputStream(media.uri())) {
            return input == null ? null : new ExifInterface(input);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    static TimelineLibrary syncMedia(Context context) {
        TimelineLibrary result = new TimelineLibrary();
        result.scanMedia(context, null);
        result.media.values().removeIf(item -> !item.cameraOriginal());
        return result;
    }

    private void scanMedia(Context context, Path desktop) {
        if (hasPhotoAccess(context)) {
            try {
                if (hasMediaAccess(context, Manifest.permission.READ_MEDIA_IMAGES)) {
                    readMedia(context.getContentResolver(), MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false);
                }
                if (hasMediaAccess(context, Manifest.permission.READ_MEDIA_VIDEO)) {
                    readMedia(context.getContentResolver(), MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
                }
                if (desktop != null) {
                    try {
                        writeExport(desktop.getParent(), "phone-photo-days.json", photoDays().toString());
                    } catch (IOException | RuntimeException error) {
                        warnings.add("Could not prepare photo dates for desktop USB sync.");
                    }
                }
            } catch (RuntimeException error) {
                warnings.add("Some photos or videos could not be read.");
            }
            if (Build.VERSION.SDK_INT >= 34
                    && context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                        == PackageManager.PERMISSION_GRANTED
                    && (context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                        != PackageManager.PERMISSION_GRANTED
                        || context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                        != PackageManager.PERMISSION_GRANTED)) {
                warnings.add("Photo or video access is limited to selected items. Use Library sources to change access.");
            }
        } else {
            warnings.add("Use Library sources to allow access to photos and videos.");
        }
    }

    static TimelineLibrary scan(Context context, Path journal, Path routes, Path desktop) {
        TimelineLibrary result = new TimelineLibrary();
        result.scanMedia(context, desktop);

        result.readRoutes(context.getFilesDir().toPath().resolve("walks"));
        result.readRoutes(routes);
        result.groupRecordedWalks(new TrackStore(context.getFilesDir()), manualWalkGroups(context));
        if (desktop != null && Files.isRegularFile(desktop)) {
            try {
                result.loadDesktop(desktop);
                result.desktopMirror = desktop;
                try {
                    result.writeMediaIndex(desktop.getParent());
                } catch (IOException | RuntimeException error) {
                    result.warnings.add("Could not prepare the photo index for desktop USB import.");
                }
                // The local journal remains a separate source after desktop pairing.
            } catch (IOException error) {
                result.warnings.add("The desktop copy could not be read. Reconnect USB to sync it again.");
            }
        }

        if (Files.isRegularFile(journal)) {
            try (InputStream input = Files.newInputStream(journal)) {
                for (var entry : TrackFiles.journal(new String(readSource(input), StandardCharsets.UTF_8))) {
                    var entries = result.day(entry.date()).journal;
                    if (!entries.contains(entry.text())) entries.add(entry.text());
                }
            } catch (IOException error) {
                result.warnings.add("The imported journal could not be read.");
            }
        }

        result.replaceWalkParts();
        return result;
    }

    static Map<String, String> manualWalkGroups(Context context) {
        Map<String, String> groups = new HashMap<>();
        context.getSharedPreferences("walk_merges", Context.MODE_PRIVATE).getAll().forEach((filename, value) -> {
            if (value instanceof String group) groups.put(filename, group);
        });
        return groups;
    }

    private void groupRecordedWalks(TrackStore store, Map<String, String> manualGroups) {
        for (TrackStore.HistoryWalk outing : store.history(new HashMap<>(), manualGroups)) {
            if (outing.parts().size() < 2) continue;
            List<Walk> parts = new ArrayList<>();
            for (TrackStore.Walk part : outing.parts()) {
                Walk walk = walks.get(routeId("routes/" + part.file().getName()));
                if (walk != null) parts.add(walk);
            }
            if (parts.size() < 2) continue;

            Walk first = parts.get(0);
            Set<LocalDate> dates = new LinkedHashSet<>();
            List<List<TrackFiles.Point>> segments = new ArrayList<>();
            Long firstTime = null, lastTime = null;
            for (Walk part : parts) {
                TrackFiles.Route route = part.route();
                dates.addAll(route.dates());
                segments.addAll(route.segments());
                if (route.first() != null && (firstTime == null || route.first() < firstTime)) firstTime = route.first();
                if (route.last() != null && (lastTime == null || route.last() > lastTime)) lastTime = route.last();
            }
            String id = routeId("outing/" + first.filename());
            var route = new TrackFiles.Route(first.route().name(), dates, segments, firstTime, lastTime);
            Walk combined = new Walk(id, null, null, null, route, List.copyOf(parts));
            walks.put(id, combined);
            for (Walk part : parts) outingsByPart.put(part.id(), combined);
        }
    }

    private void replaceWalkParts() {
        if (outingsByPart.isEmpty()) return;
        for (Day day : days.values()) {
            Map<String, Walk> routes = new LinkedHashMap<>();
            for (Walk part : day.routes) {
                Walk outing = outingsByPart.getOrDefault(part.id(), part);
                routes.putIfAbsent(outing.id(), outing);
            }
            day.routes.clear();
            day.routes.addAll(routes.values());
        }
    }

    private static String routeId(String key) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
    }

    private void readRoutes(Path directory) {
        if (!Files.isDirectory(directory)) return;
        try (var files = Files.list(directory)) {
            files.filter(Files::isRegularFile).filter(file -> TrackFiles.supported(file.getFileName().toString()))
                    .sorted().forEach(this::addRoute);
        } catch (IOException error) {
            warnings.add("Some local walks could not be read.");
        }
    }

    static boolean hasPhotoAccess(Context context) {
        return hasMediaAccess(context, Manifest.permission.READ_MEDIA_IMAGES)
                || hasMediaAccess(context, Manifest.permission.READ_MEDIA_VIDEO);
    }

    private static boolean hasMediaAccess(Context context, String permission) {
        if (Build.VERSION.SDK_INT <= 32) {
            return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                || (Build.VERSION.SDK_INT >= 34 && context.checkSelfPermission(
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED);
    }

    private void readMedia(ContentResolver resolver, Uri collection, boolean video) {
        String[] columns = {"_id", "_display_name", "mime_type", "datetaken", "date_modified", "_size", "volume_name", "_data", "relative_path"};
        String filter = "is_pending = 0 AND is_trashed = 0";
        ZoneId zone = ZoneId.systemDefault();
        try (var cursor = resolver.query(collection, columns, filter, null,
                "datetaken DESC, date_modified DESC, _id DESC")) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                long row = cursor.getLong(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                if (name == null || mime == null) continue;
                long modified = cursor.getLong(4);
                long length = cursor.getLong(5);
                String volume = cursor.getString(6);
                if (volume == null) volume = MediaStore.VOLUME_EXTERNAL;
                Uri uri = video ? MediaStore.Video.Media.getContentUri(volume, row)
                        : MediaStore.Images.Media.getContentUri(volume, row);
                long timestamp = MediaDates.captured(cursor.getLong(3), name, modified * 1000, zone,
                        () -> EXIF_IMAGES.contains(mime) ? embeddedDate(resolver, uri, zone) : 0);
                if (timestamp == 0) continue;
                long indexedTime = cursor.getLong(3);
                boolean converted = !video && !List.of("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif").contains(mime);
                String id = (video ? "v" : "p") + volume + "-" + row + "-" + modified;
                String relative = cursor.getString(8);
                String root = volume.equals(MediaStore.VOLUME_EXTERNAL_PRIMARY) ? "Phone" : volume;
                String folder = relative == null || relative.isEmpty() ? root : root + "/" + relative.replaceFirst("/+$", "");
                boolean whatsapp = whatsappFolder(folder) || WHATSAPP_NAME.matcher(name).find();
                Media item = new Media(id, name, uri, mime, video, converted, timestamp, indexedTime, length,
                        cursor.getString(7), folder, whatsapp);
                media.put(id, item);
                day(Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()).photos.add(item);
            }
        }
        for (Day day : days.values()) {
            day.photos.sort(Comparator.comparingLong(Media::timestamp).reversed().thenComparing(Media::id));
        }
    }

    private static boolean whatsappFolder(String folder) {
        for (String part : folder.toLowerCase(java.util.Locale.ROOT).split("/")) {
            if (part.equals("whatsapp") || part.startsWith("whatsapp ") || part.startsWith("com.whatsapp")) return true;
        }
        return false;
    }

    private void loadDesktop(Path desktop) throws IOException {
        try (ZipFile archive = new ZipFile(desktop.toFile())) {
            var journal = archive.getEntry("journal.txt");
            if (journal == null) throw new IOException("No journal in the desktop copy");
            try (InputStream input = archive.getInputStream(journal)) {
                addJournal(readSource(input));
            }
            archive.stream().filter(entry -> !entry.isDirectory() && entry.getName().startsWith("routes/"))
                    .forEach(entry -> {
                        String member = entry.getName();
                        String filename = member.substring(member.lastIndexOf('/') + 1);
                        if (!TrackFiles.supported(filename)) return;
                        try (InputStream input = archive.getInputStream(entry)) {
                            addRoute(desktop, member, filename, readSource(input));
                        } catch (IOException error) {
                            skippedWalk();
                        }
                    });
        }
    }

    private void addJournal(byte[] contents) {
        for (var entry : TrackFiles.journal(new String(contents, StandardCharsets.UTF_8))) {
            day(entry.date()).journal.add(entry.text());
        }
    }

    private void writeMediaIndex(Path directory) throws IOException {
        JSONArray rows = new JSONArray();
        for (Media item : media.values()) {
            if (item.cameraOriginal() && item.length() > 0) {
                rows.put(object("path", item.phonePath(), "date", Instant.ofEpochMilli(item.timestamp())
                        .atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                        "captured", item.timestamp(), "length", item.length()));
            }
        }
        writeExport(directory, "media-index.json", rows.toString());
    }

    private static void writeExport(Path directory, String filename, String contents) throws IOException {
        Path staging = Files.createTempFile(directory, "." + filename + "-", ".tmp");
        try {
            Files.write(staging, contents.getBytes(StandardCharsets.UTF_8));
            Files.setPosixFilePermissions(staging, Set.of(PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_READ));
            Files.move(staging, directory.resolve(filename), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static long embeddedDate(ContentResolver resolver, Uri uri, ZoneId zone) {
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) return 0;
            return embeddedDate(new ExifInterface(input), zone);
        } catch (IOException | RuntimeException unreadable) {
            return 0;
        }
    }

    private static long embeddedDate(ExifInterface exif, ZoneId zone) {
        if (exif == null) return 0;
        for (String[] tags : EXIF_DATES) {
            long timestamp = MediaDates.exif(exif.getAttribute(tags[0]), exif.getAttribute(tags[1]), zone);
            if (timestamp != 0) return timestamp;
        }
        return 0;
    }

    private void addRoute(Path file) {
        try (InputStream input = Files.newInputStream(file)) {
            addRoute(file, null, file.getFileName().toString(), readSource(input));
        } catch (IOException error) {
            skippedWalk();
        }
    }

    private void addRoute(Path file, String member, String filename, byte[] contents) {
        try {
            if (member != null && member.startsWith("routes/Phone imports/")) {
                Walk local = walks.get(routeId(filename));
                if (local != null && local.member() == null) {
                    if (java.util.Arrays.equals(contents, Files.readAllBytes(local.file()))) return;
                }
            }
            String key = TrackStore.validName(filename) ? "routes/" + filename : member == null ? filename : member;
            String id = routeId(key);
            if (walks.containsKey(id)) return;
            var route = TrackFiles.route(filename, contents);
            Walk walk = new Walk(id, filename, file, member, route, List.of());
            walks.put(id, walk);
            if (route.dates().isEmpty()) undated.add(walk);
            for (LocalDate date : route.dates()) day(date).routes.add(walk);
        } catch (IOException | org.xmlpull.v1.XmlPullParserException | RuntimeException error) {
            skippedWalk();
        }
    }

    private void skippedWalk() {
        String warning = "Some walk files could not be read.";
        if (!warnings.contains(warning)) warnings.add(warning);
    }

    private static byte[] readSource(InputStream input) throws IOException {
        var output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int size; (size = input.read(buffer)) != -1; ) {
            if (output.size() + size > SOURCE_LIMIT) throw new IOException("Source exceeds the import limit");
            output.write(buffer, 0, size);
        }
        return output.toByteArray();
    }

    static byte[] thumbnail(ContentResolver resolver, Media media, int size) throws IOException {
        Bitmap bitmap = resolver.loadThumbnail(media.uri(), new Size(size, size), null);
        try {
            var output = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)) {
                throw new IOException("Unable to create preview");
            }
            return output.toByteArray();
        } finally {
            bitmap.recycle();
        }
    }

    static JSONObject object(Object... fields) {
        JSONObject json = new JSONObject();
        try {
            for (int i = 0; i < fields.length; i += 2) json.put((String) fields[i], fields[i + 1]);
        } catch (JSONException invalid) {
            throw new IllegalArgumentException(invalid);
        }
        return json;
    }
}
