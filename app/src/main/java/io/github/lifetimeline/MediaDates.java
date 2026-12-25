package io.github.lifetimeline;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

final class MediaDates {
    private static final Pattern FILE_DATE = Pattern.compile(
            "(?<!\\d)((?:19|20)\\d{2})[-_.]?(\\d{2})[-_.]?(\\d{2})(?!\\d)"
                    + "(?:[T _-](\\d{2})[.:_-]?(\\d{2})[.:_-]?(\\d{2}))?");

    private static final DateTimeFormatter EXIF_DATE = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);

    private MediaDates() {}

    static long captured(long indexed, String filename, long modifiedMillis, ZoneId localZone, LongSupplier embedded) {
        return date(indexed, filename, localZone, embedded, modifiedMillis, false);
    }

    static long captureTime(long indexed, String filename, ZoneId localZone, LongSupplier embedded) {
        return date(indexed, filename, localZone, embedded, 0, true);
    }

    private static long date(long indexed, String filename, ZoneId localZone, LongSupplier embedded,
                             long fallback, boolean requireTime) {
        if (indexed > 0) return indexed;
        var match = FILE_DATE.matcher(filename);
        while (match.find()) {
            try {
                LocalDate date = LocalDate.of(number(match, 1), number(match, 2), number(match, 3));
                if (match.group(4) == null) {
                    if (requireTime) continue;
                    return date.atStartOfDay(localZone).toInstant().toEpochMilli();
                }
                ZoneId zone = filename.regionMatches(true, 0, "PXL_", 0, 4) ? ZoneOffset.UTC : localZone;
                return date.atTime(number(match, 4), number(match, 5), number(match, 6))
                        .atZone(zone).toInstant().toEpochMilli();
            } catch (DateTimeException ignored) {
                // Invalid date-like text in a filename does not override the filesystem date.
            }
        }
        long exif = embedded.getAsLong();
        return exif != 0 ? exif : fallback;
    }

    static long exif(String date, String offset, ZoneId localZone) {
        if (date == null) return 0;
        try {
            LocalDateTime time = LocalDateTime.parse(date.strip(), EXIF_DATE);
            ZoneId zone = offset == null || offset.isBlank() ? localZone : ZoneOffset.of(offset.strip());
            return time.atZone(zone).toInstant().toEpochMilli();
        } catch (DateTimeException invalid) {
            return 0;
        }
    }

    private static int number(java.util.regex.Matcher match, int group) {
        return Integer.parseInt(match.group(group));
    }
}
