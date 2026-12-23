package io.github.lifetimeline;

import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

final class TrackFiles {
    private static final DateTimeFormatter JOURNAL_DATE =
            DateTimeFormatter.ofPattern("d.M.uuuu").withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern DIVIDER = Pattern.compile("-{3,}");
    private static final Pattern NATIVE_NAME = Pattern.compile("(\\d{1,18})-\\d+\\.walk2?");
    private static final Pattern EXPORT_DATE = Pattern.compile("(\\d{4})[-_.]?(\\d{2})[-_.]?(\\d{2})");

    record Entry(LocalDate date, String text) {}
    record Point(double lon, double lat, Long time) {
        Point at(Long timestamp) { return new Point(lon, lat, timestamp); }
    }

    record Route(String name, Set<LocalDate> dates, List<List<Point>> segments, Long first, Long last) {}

    static List<Entry> journal(String text) {
        List<Entry> entries = new ArrayList<>();
        String[] lines = text.split("\\R", -1);
        LocalDate current = null;
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i + 2 < lines.length && divider(lines[i]) && divider(lines[i + 2])) {
                LocalDate date = journalDate(lines[i + 1].strip());
                if (date != null) {
                    append(entries, current, body);
                    current = date;
                    body.setLength(0);
                    i += 2;
                    continue;
                }
            }
            if (current != null) body.append(lines[i]).append('\n');
        }
        append(entries, current, body);
        return entries;
    }

    private static boolean divider(String line) {
        return DIVIDER.matcher(line.strip()).matches();
    }

    private static LocalDate journalDate(String text) {
        try {
            return LocalDate.parse(text, JOURNAL_DATE);
        } catch (java.time.DateTimeException ignored) {
            return null;
        }
    }

    private static void append(List<Entry> entries, LocalDate date, StringBuilder body) {
        String text = body.toString().strip();
        if (date != null && !text.isEmpty()) entries.add(new Entry(date, text));
    }

    static boolean supported(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".gpx") || lower.endsWith(".kml") || NATIVE_NAME.matcher(lower).matches();
    }

    static Route route(String filename, byte[] bytes) throws IOException, XmlPullParserException {
        var nativeName = NATIVE_NAME.matcher(filename.toLowerCase(java.util.Locale.ROOT));
        if (nativeName.matches()) {
            long millis = Long.parseLong(nativeName.group(1));
            var start = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault());
            String name = "Walk at " + start.format(DateTimeFormatter.ofPattern("HH:mm"));
            boolean timed = filename.toLowerCase(java.util.Locale.ROOT).endsWith(".walk2");
            return finish(name, List.of(nativePoints(bytes, timed, millis)), Set.of(start.toLocalDate()));
        }

        XmlPullParser xml = Xml.newPullParser();
        xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        xml.setInput(new ByteArrayInputStream(bytes), null);
        List<List<Point>> segments = new ArrayList<>();
        List<Point> segment = null;
        List<Long> trackTimes = new ArrayList<>();
        int segmentDepth = -1;
        int metadataDepth = -1;
        boolean kmlTrack = false;
        int gpxPointDepth = -1;
        Point gpxPoint = null;
        Set<LocalDate> dates = new TreeSet<>();
        LocalDate metadataDate = null;
        for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next()) {
            String name = xml.getName();
            int depth = xml.getDepth();
            if (event == XmlPullParser.END_TAG) {
                if (depth == metadataDepth) metadataDepth = -1;
                if (depth == gpxPointDepth) {
                    if (gpxPoint != null) segment.add(gpxPoint);
                    gpxPoint = null;
                    gpxPointDepth = -1;
                }
                if (depth == segmentDepth) {
                    if (kmlTrack) {
                        for (int i = 0; i < Math.min(segment.size(), trackTimes.size()); i++) {
                            Point point = segment.get(i);
                            if (point != null) segment.set(i, point.at(trackTimes.get(i)));
                        }
                        segment.removeIf(java.util.Objects::isNull);
                    }
                    if (!segment.isEmpty()) segments.add(segment);
                    segment = null;
                    segmentDepth = -1;
                }
            }
            if (event != XmlPullParser.START_TAG) continue;
            if (segment == null && (name.equals("trkseg") || name.equals("rte")
                    || name.equals("LineString") || name.equals("Track"))) {
                segment = new ArrayList<>();
                segmentDepth = depth;
                kmlTrack = name.equals("Track");
                trackTimes.clear();
            } else if (segment != null && (name.equals("trkpt") || name.equals("rtept"))) {
                gpxPoint = point(xml.getAttributeValue(null, "lon"), xml.getAttributeValue(null, "lat"));
                gpxPointDepth = depth;
            } else if (segment != null && name.equals("coordinates")) {
                for (String value : xml.nextText().strip().split("\\s+")) {
                    String[] parts = value.split(",");
                    Point point = parts.length >= 2 ? point(parts[0], parts[1]) : null;
                    if (point != null) segment.add(point);
                }
            } else if (kmlTrack && segment != null && name.equals("coord")) {
                String[] parts = xml.nextText().strip().split("\\s+");
                segment.add(parts.length >= 2 ? point(parts[0], parts[1]) : null);
            } else if (kmlTrack && segment != null && name.equals("when")) {
                String value = xml.nextText().strip();
                trackTimes.add(trackTime(value));
                LocalDate date = routeDate(value);
                if (date != null) dates.add(date);
            } else if (name.equals("time") && gpxPointDepth >= 0 && depth == gpxPointDepth + 1) {
                String value = xml.nextText().strip();
                if (gpxPoint != null) gpxPoint = gpxPoint.at(trackTime(value));
                LocalDate date = routeDate(value);
                if (date != null) dates.add(date);
            } else if (name.equals("metadata")) {
                metadataDepth = depth;
            } else if (name.equals("time") && metadataDepth >= 0 && depth == metadataDepth + 1) {
                metadataDate = routeDate(xml.nextText().strip());
            }
        }
        if (segments.isEmpty()) throw new IOException("Route has no coordinates");
        if (dates.isEmpty() && metadataDate != null) dates.add(metadataDate);
        if (dates.isEmpty()) {
            var match = EXPORT_DATE.matcher(filename);
            if (match.find()) {
                LocalDate date = routeDate(match.group(1) + "-" + match.group(2) + "-" + match.group(3));
                if (date != null) dates.add(date);
            }
        }
        return finish(filename.substring(0, filename.lastIndexOf('.')), segments, dates);
    }

    private static Route finish(String name, List<List<Point>> segments, Set<LocalDate> fallback) {
        Long first = null, last = null;
        Set<LocalDate> dates = new TreeSet<>(fallback);
        ZoneId zone = ZoneId.systemDefault();
        for (var segment : segments) {
            for (Point point : segment) {
                if (point.time() == null) continue;
                long time = point.time();
                if (first == null || time < first) first = time;
                if (last == null || time > last) last = time;
                dates.add(Instant.ofEpochMilli(time).atZone(zone).toLocalDate());
            }
        }
        return new Route(name, dates, segments, first, last);
    }

    private static Long trackTime(String text) {
        try {
            return OffsetDateTime.parse(text).toInstant().toEpochMilli();
        } catch (java.time.DateTimeException ignored) {
            return null;
        }
    }

    private static LocalDate routeDate(String text) {
        try {
            return OffsetDateTime.parse(text).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate();
        } catch (java.time.DateTimeException ignored) {
            try {
                return LocalDate.parse(text);
            } catch (java.time.DateTimeException invalid) {
                return null;
            }
        }
    }

    private static Point point(String lon, String lat) {
        if (lon == null || lat == null) return null;
        try {
            double x = Double.parseDouble(lon);
            double y = Double.parseDouble(lat);
            if (x >= -180 && x <= 180 && y >= -90 && y <= 90) return new Point(x, y, null);
        } catch (NumberFormatException ignored) {
            // A malformed point does not erase the neighboring valid points.
        }
        return null;
    }

    private static List<Point> nativePoints(byte[] bytes, boolean timed, long start) throws IOException {
        var input = new ByteArrayInputStream(bytes);
        List<Point> points = new ArrayList<>();
        int lat = 0, lon = 0;
        long time = start;
        while (input.available() != 0) {
            try {
                lat = Math.addExact(lat, delta(input));
                lon = Math.addExact(lon, delta(input));
                if (timed && !points.isEmpty()) {
                    int seconds = delta(input);
                    if (seconds < 0) throw new IOException("Negative time delta");
                    time = Math.addExact(time, seconds * 1000L);
                }
                if (lat < -9_000_000 || lat > 9_000_000 || lon < -18_000_000 || lon > 18_000_000) {
                    throw new IOException("Coordinate outside range");
                }
                points.add(new Point(lon / 100_000.0, lat / 100_000.0, timed ? time : null));
            } catch (EOFException ignored) {
                break;
            }
        }
        if (points.size() < 2) throw new IOException("Incomplete walk");
        return points;
    }

    private static int delta(ByteArrayInputStream input) throws IOException {
        int value = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int next = input.read();
            if (next < 0) throw new EOFException();
            if (shift == 28 && next > 15) break;
            value |= (next & 127) << shift;
            if ((next & 128) == 0) return (value >>> 1) ^ -(value & 1);
        }
        throw new IOException("Invalid walk delta");
    }
}
