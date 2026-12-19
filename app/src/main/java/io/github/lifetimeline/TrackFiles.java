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
    record Route(String name, Set<LocalDate> dates, List<List<double[]>> segments) {}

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
            var start = Instant.ofEpochMilli(Long.parseLong(nativeName.group(1))).atZone(ZoneId.systemDefault());
            String name = "Walk at " + start.format(DateTimeFormatter.ofPattern("HH:mm"));
            return new Route(name, Set.of(start.toLocalDate()), List.of(nativePoints(bytes, filename.toLowerCase(java.util.Locale.ROOT).endsWith(".walk2"))));
        }

        XmlPullParser xml = Xml.newPullParser();
        xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        xml.setInput(new ByteArrayInputStream(bytes), null);
        List<List<double[]>> segments = new ArrayList<>();
        List<double[]> segment = null;
        int segmentDepth = -1;
        Set<LocalDate> dates = new TreeSet<>();
        LocalDate metadataDate = null;
        String parent = "";
        for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next()) {
            String name = xml.getName();
            if (event == XmlPullParser.END_TAG && xml.getDepth() == segmentDepth) {
                if (!segment.isEmpty()) segments.add(segment);
                segment = null;
                segmentDepth = -1;
            }
            if (event != XmlPullParser.START_TAG) continue;
            if (name.equals("trkseg") || name.equals("rte") || name.equals("LineString") || name.equals("Track")) {
                segment = new ArrayList<>();
                segmentDepth = xml.getDepth();
            } else if (segment != null && (name.equals("trkpt") || name.equals("rtept"))) {
                point(segment, xml.getAttributeValue(null, "lon"), xml.getAttributeValue(null, "lat"));
            } else if (segment != null && name.equals("coordinates")) {
                for (String value : xml.nextText().strip().split("\\s+")) {
                    String[] parts = value.split(",");
                    if (parts.length >= 2) point(segment, parts[0], parts[1]);
                }
            } else if (segment != null && name.equals("coord")) {
                String[] parts = xml.nextText().strip().split("\\s+");
                if (parts.length >= 2) point(segment, parts[0], parts[1]);
            } else if (name.equals("when") || (name.equals("time") && segment != null)) {
                LocalDate date = routeDate(xml.nextText().strip());
                if (date != null) dates.add(date);
            } else if (name.equals("time") && parent.equals("metadata")) {
                metadataDate = routeDate(xml.nextText().strip());
            }
            parent = name;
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
        return new Route(filename.substring(0, filename.lastIndexOf('.')), dates, segments);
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

    private static void point(List<double[]> segment, String lon, String lat) {
        if (lon == null || lat == null) return;
        try {
            double x = Double.parseDouble(lon);
            double y = Double.parseDouble(lat);
            if (x >= -180 && x <= 180 && y >= -90 && y <= 90) segment.add(new double[]{x, y});
        } catch (NumberFormatException ignored) {
            // A malformed point does not erase the neighboring valid points.
        }
    }

    private static List<double[]> nativePoints(byte[] bytes, boolean timed) throws IOException {
        var input = new ByteArrayInputStream(bytes);
        List<double[]> points = new ArrayList<>();
        int lat = 0, lon = 0;
        while (input.available() != 0) {
            try {
                lat = Math.addExact(lat, delta(input));
                lon = Math.addExact(lon, delta(input));
                if (timed && !points.isEmpty() && delta(input) < 0) throw new IOException("Negative time delta");
                if (lat < -9_000_000 || lat > 9_000_000 || lon < -18_000_000 || lon > 18_000_000) {
                    throw new IOException("Coordinate outside range");
                }
                points.add(new double[]{lon / 100_000.0, lat / 100_000.0});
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
