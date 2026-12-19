package io.github.lifetimeline;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Size;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class TimelineLibrary {
    private static final long SOURCE_LIMIT = 16L * 1024 * 1024;

    record Media(String id, String name, Uri uri, String mime, boolean video, boolean converted,
                 long timestamp, long length) {
        JSONObject json() {
            return object("id", id, "name", name, "video", video, "converted", converted);
        }
    }

    record Walk(String id, Path file, TrackFiles.Route route) {
        JSONObject link() {
            return object("id", id, "name", route.name());
        }

        JSONObject json() {
            JSONArray segments = new JSONArray();
            for (var segment : route.segments()) {
                JSONArray points = new JSONArray();
                for (double[] point : segment) points.put(new JSONArray(List.of(point[0], point[1])));
                segments.put(points);
            }
            return object("id", id, "name", route.name(), "filename", file.getFileName().toString(),
                    "segments", segments);
        }
    }

    private static final class Day {
        final List<Media> photos = new ArrayList<>();
        final List<String> journal = new ArrayList<>();
        final List<Walk> routes = new ArrayList<>();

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
                "photos", day.photos.size(), "journal", day.journal.size(), "routes", day.routes.size())));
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

    static TimelineLibrary scan(Context context, Path journal, Path routes) {
        TimelineLibrary result = new TimelineLibrary();
        if (hasPhotoAccess(context)) {
            try {
                result.readMedia(context.getContentResolver(), MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false);
                result.readMedia(context.getContentResolver(), MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
            } catch (RuntimeException error) {
                result.warnings.add("Some camera media could not be read.");
            }
        } else {
            result.warnings.add("Use Library sources to allow access to camera photos and videos.");
        }

        if (Files.isRegularFile(journal)) {
            try {
                String text = new String(readSource(journal), StandardCharsets.UTF_8);
                for (var entry : TrackFiles.journal(text)) result.day(entry.date()).journal.add(entry.text());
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
        String[] columns = {"_id", "_display_name", "mime_type", "datetaken", "date_modified", "_size"};
        String filter = "relative_path LIKE ? AND is_pending = 0 AND is_trashed = 0";
        try (var cursor = resolver.query(collection, columns, filter, new String[]{"DCIM/Camera/%"},
                "datetaken DESC, date_modified DESC, _id DESC")) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                long row = cursor.getLong(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                if (name == null || mime == null) continue;
                long timestamp = cursor.getLong(3);
                if (timestamp <= 0) timestamp = cursor.getLong(4) * 1000;
                if (timestamp <= 0) continue;
                long length = cursor.getLong(5);
                boolean converted = !video && !List.of("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif").contains(mime);
                String id = (video ? "v" : "p") + row + "-" + cursor.getLong(4);
                Media item = new Media(id, name, ContentUris.withAppendedId(collection, row), mime, video, converted,
                        timestamp, length);
                media.put(id, item);
                day(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDate()).photos.add(item);
            }
        }
        for (Day day : days.values()) {
            day.photos.sort(Comparator.comparingLong(Media::timestamp).reversed().thenComparing(Media::id));
        }
    }

    private void addRoute(Path file) {
        try {
            var route = TrackFiles.route(file.getFileName().toString(), readSource(file));
            String id = Integer.toString(walks.size() + 1);
            Walk walk = new Walk(id, file, route);
            walks.put(id, walk);
            if (route.dates().isEmpty()) undated.add(walk);
            for (LocalDate date : route.dates()) day(date).routes.add(walk);
        } catch (IOException | org.xmlpull.v1.XmlPullParserException | RuntimeException error) {
            // Keep the remaining routes available when a single source is invalid.
            if (!warnings.contains("Some imported walks could not be read.")) {
                warnings.add("Some imported walks could not be read.");
            }
        }
    }

    static byte[] readSource(Path file) throws IOException {
        if (Files.size(file) > SOURCE_LIMIT) throw new IOException("Source exceeds the import limit");
        return Files.readAllBytes(file);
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
