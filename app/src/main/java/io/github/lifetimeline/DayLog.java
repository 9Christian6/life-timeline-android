package io.github.lifetimeline;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

final class DayLog {
    enum Mode { Walking, Driving, Cycling, Moving, Stationary, Unknown }
    private final File directory;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    DayLog(File files) {
        directory = new File(files, "location-days");
    }

    // Detect a visit from displacement relative to a fixed place, so GPS jitter
    // and walking around inside the venue don't keep extending the route.
    static final class Visit {
        private TrackStore.Point anchor;
        private long since;

        boolean staying(long elapsed, TrackStore.Point point) {
            if (anchor == null || TrackStore.distanceMeters(anchor, point) > 50) {
                anchor = point;
                since = elapsed;
            }
            return elapsed - since >= 180_000;
        }

        void reset() { anchor = null; }
    }

    static Mode classify(boolean car, boolean bike, boolean walking, double speed, boolean moved) {
        if (car) return Mode.Driving;
        if (bike) return Mode.Cycling;
        if (speed >= 8) return Mode.Driving;
        if (speed > 3.2) return Mode.Moving;
        if (walking && moved) return Mode.Walking;
        if (moved && speed >= 0.4) return Mode.Walking;
        return moved ? Mode.Moving : Mode.Stationary;
    }

    synchronized void append(long time, TrackStore.Point point, float accuracy, Mode mode) throws IOException {
        if (!directory.mkdirs() && !directory.isDirectory()) throw new IOException("Cannot create day log");
        ZonedDateTime local = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault());
        File file = new File(directory, local.toLocalDate() + ".csv");
        String row = time + "," + CLOCK.format(local) + "," + mode + "," + point.latitudeE5()
                + "," + point.longitudeE5() + "," + accuracy + "\n";
        try (FileOutputStream stream = new FileOutputStream(file, true)) {
            stream.write(row.getBytes(StandardCharsets.UTF_8));
        }
    }

    String[] dates() {
        String[] names = directory.list((dir, name) -> name.matches("\\d{4}-\\d{2}-\\d{2}\\.csv"));
        if (names == null) return new String[0];
        Arrays.sort(names, Comparator.reverseOrder());
        for (int i = 0; i < names.length; i++) names[i] = names[i].substring(0, 10);
        return names;
    }

    List<Movement.Fix> read(String date) throws IOException {
        List<Movement.Fix> fixes = new ArrayList<>();
        File file = new File(directory, LocalDate.parse(date) + ".csv");
        if (!file.exists()) return fixes;
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] row = line.split(",");
                if (row.length != 6) continue;
                try {
                    TrackStore.Point point = new TrackStore.Point(Integer.parseInt(row[3]), Integer.parseInt(row[4]));
                    fixes.add(new Movement.Fix(Long.parseLong(row[0]), row[1], point,
                            Float.parseFloat(row[5]), Mode.valueOf(row[2])));
                } catch (IllegalArgumentException ignored) {
                    // Ignore incomplete or damaged observations.
                }
            }
        }
        return fixes;
    }

    String summary(String date) throws IOException {
        StringBuilder text = new StringBuilder();
        for (var part : Movement.interpret(read(date), List.of(), List.of())) {
            text.append(part.first().clock()).append("–").append(part.last().clock())
                    .append("  ").append(part.label()).append('\n');
        }
        return text.toString();
    }
}
