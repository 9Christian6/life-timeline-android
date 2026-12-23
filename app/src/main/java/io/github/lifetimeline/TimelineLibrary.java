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
                 long timestamp, long length, String phonePath, String folder, boolean whatsapp) {
        JSONObject json() {
            return object("id", id, "name", name, "video", video, "converted", converted,
                    "folder", folder, "whatsapp", whatsapp);
        }
    }

    record Walk(String id, String filename, Path file, String member, TrackFiles.Route route) {
        InputStream open() throws IOException {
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
            return object("id", id, "name", route.name(), "filename", filename,
                    "segments", segments, "timestamps", timestamps);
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
    private final TreeMap<LocalDate, Day> days = new TreeMap<>(Comparator.reverseOrder());
    private final List<Walk> undated = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private Day day(LocalDate date) {
        return days.computeIfAbsent(date, ignored -> new Day());
    }

    JSONObject summary() {
        JSONArray rows = new JSONArray();
        days.forEach((date, day) -> rows.put(object("date", date.toString(),
                "photos", day.photos.size(), "photo_folders", day.photoFolders(),
                "journal", day.journal.size(), "routes", day.routes.size())));
        return object("days", rows, "media", media.size(), "routes", walks.size(),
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

    static TimelineLibrary scan(Context context, Path journal, Path routes, Path desktop) {
        TimelineLibrary result = new TimelineLibrary();
        if (hasPhotoAccess(context)) {
            try {
                result.readMedia(context.getContentResolver(), MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false);
                result.readMedia(context.getContentResolver(), MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
            } catch (RuntimeException error) {
                result.warnings.add("Some photos or videos could not be read.");
            }
            if (Build.VERSION.SDK_INT >= 34
                    && context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                        == PackageManager.PERMISSION_GRANTED
                    && (context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                        != PackageManager.PERMISSION_GRANTED
                        || context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                        != PackageManager.PERMISSION_GRANTED)) {
                result.warnings.add("Photo or video access is limited to selected items. Use Library sources to change access.");
            }
        } else {
            result.warnings.add("Use Library sources to allow access to photos and videos.");
        }

        if (desktop != null && Files.isRegularFile(desktop)) {
            try {
                result.loadDesktop(desktop);
                try {
                    result.writeMediaIndex(desktop.getParent());
                } catch (IOException | RuntimeException error) {
                    result.warnings.add("Could not prepare the photo index for desktop USB import.");
                }
                return result;
            } catch (IOException error) {
                result.warnings.add("The desktop copy could not be read. Reconnect USB to sync it again.");
            }
        }

        if (Files.isRegularFile(journal)) {
            try (InputStream input = Files.newInputStream(journal)) {
                result.addJournal(readSource(input));
            } catch (IOException error) {
                result.warnings.add("The imported journal could not be read.");
            }
        }

        if (Files.isDirectory(routes)) {
            try (var files = Files.list(routes)) {
                files.filter(Files::isRegularFile).filter(file -> TrackFiles.supported(file.getFileName().toString()))
                        .sorted().forEach(result::addRoute);
            } catch (IOException error) {
                result.warnings.add("The imported walks could not be read.");
            }
        }
        return result;
    }

    static boolean hasPhotoAccess(Context context) {
        if (Build.VERSION.SDK_INT <= 32) {
            return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }
        return context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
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
                boolean converted = !video && !List.of("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif").contains(mime);
                String id = (video ? "v" : "p") + volume + "-" + row + "-" + modified;
                String relative = cursor.getString(8);
                String root = volume.equals(MediaStore.VOLUME_EXTERNAL_PRIMARY) ? "Phone" : volume;
                String folder = relative == null || relative.isEmpty() ? root : root + "/" + relative.replaceFirst("/+$", "");
                boolean whatsapp = whatsappFolder(folder) || WHATSAPP_NAME.matcher(name).find();
                Media item = new Media(id, name, uri, mime, video, converted, timestamp, length,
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
            if (item.phonePath() != null && item.length() > 0) {
                rows.put(object("path", item.phonePath(), "date", Instant.ofEpochMilli(item.timestamp())
                        .atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                        "captured", item.timestamp(), "length", item.length()));
            }
        }
        Path staging = Files.createTempFile(directory, ".media-index-", ".tmp");
        try {
            Files.write(staging, rows.toString().getBytes(StandardCharsets.UTF_8));
            Files.setPosixFilePermissions(staging, Set.of(PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_READ));
            Files.move(staging, directory.resolve("media-index.json"), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static long embeddedDate(ContentResolver resolver, Uri uri, ZoneId zone) {
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) return 0;
            ExifInterface exif = new ExifInterface(input);
            for (String[] tags : EXIF_DATES) {
                long timestamp = MediaDates.exif(exif.getAttribute(tags[0]), exif.getAttribute(tags[1]), zone);
                if (timestamp != 0) return timestamp;
            }
        } catch (IOException | RuntimeException unreadable) {
            // A missing or unreadable EXIF block leaves the file modification date available.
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
            var route = TrackFiles.route(filename, contents);
            String key = member == null ? filename : member;
            String id = Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
            Walk walk = new Walk(id, filename, file, member, route);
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
        byte[] bytes = input.readNBytes((int) SOURCE_LIMIT + 1);
        if (bytes.length > SOURCE_LIMIT) throw new IOException("Source exceeds the import limit");
        return bytes;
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
