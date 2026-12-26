package io.github.lifetimeline;

import java.util.*;
import static io.github.lifetimeline.TrackStore.distanceMeters;
import io.github.lifetimeline.TrackStore.Point;

final class Movement {
    static final long GAP = 120_000;
    static final long DWELL = 180_000;
    record Fix(long time, String clock, Point point, float accuracy, DayLog.Mode mode) {}
    record Place(String name, String activity, Point center, int radius) {
        boolean destination() { return !activity.equals("Sightseeing"); }
    }
    record Correction(long start, long end, String label) {}
    record Part(List<Fix> fixes, String label, Place place, boolean visit, Correction correction) {
        Fix first() { return fixes.get(0); }
        Fix last() { return fixes.get(fixes.size()-1); }
        Point center() {
            long x = 0, y = 0;
            for (Fix f : fixes) {
                x += f.point.latitudeE5();
                y += f.point.longitudeE5();
            }
            return new Point((int)(x/fixes.size()), (int)(y/fixes.size()));
        }
    }

    enum Arrival { ON_FOOT, BY_CAR }

    record OverviewEntry(Part part, Arrival arrival) {}

    static List<OverviewEntry> overview(List<Part> parts) {
        List<OverviewEntry> entries = new ArrayList<>();
        Arrival arrival = null;
        Part previous = null;
        for (int i = 0; i < parts.size(); i++) {
            Part part = parts.get(i);
            if (previous != null && !connected(previous.last(), part.first())) arrival = null;
            previous = part;
            switch (part.label()) {
                case "Walking", "Short walk" -> {
                    entries.add(new OverviewEntry(part, null));
                    arrival = Arrival.ON_FOOT;
                }
                case "Driving" -> arrival = Arrival.BY_CAR;
                case "Cycling" -> arrival = null;
                case "Incidental walking", "Stationary", "Moving" -> { }
                case "Walk stop" -> {
                    // A pause within an outing is distinct from its final stop.
                    if (arrival != null && (i + 1 == parts.size()
                            || !connected(part.last(), parts.get(i + 1).first()))) {
                        entries.add(new OverviewEntry(part, arrival));
                        arrival = null;
                    }
                }
                default -> {
                    if (arrival != null && (part.visit() || part.correction() != null)) {
                        entries.add(new OverviewEntry(part, arrival));
                        arrival = null;
                    }
                }
            }
        }
        return entries;
    }

    static Place nearest(List<Place> places, Point point) {
        Place best = null;
        double distance = Double.MAX_VALUE;
        for (Place place : places) {
            double d = distanceMeters(point, place.center);
            if (d <= place.radius && d < distance) {
                distance = d;
                best = place;
            }
        }
        return best;
    }

    static boolean transport(Fix f) {
        return f.mode == DayLog.Mode.Driving || f.mode == DayLog.Mode.Cycling;
    }

    static boolean connected(Fix a, Fix b) {
        long dt = b.time - a.time;
        return dt > 0 && dt <= GAP;
    }

    // Rebuild from immutable observations every time a place or correction changes.
    static List<Part> interpret(List<Fix> fixes, List<Place> places, List<Correction> changes) {
        List<Part> result = new ArrayList<>();
        for (int i = 0; i < fixes.size();) {
            int end = i + 1;
            while (end < fixes.size() && connected(fixes.get(end-1), fixes.get(end))) end++;
            classify(fixes.subList(i, end), places, changes, result);
            i = end;
        }
        return result;
    }

    private static void classify(List<Fix> data, List<Place> places, List<Correction> changes,
                                 List<Part> result) {
        int n = data.size();
        String[] labels = new String[n];
        Place[] sites = new Place[n];
        boolean[] visits = new boolean[n];
        Correction[] edits = new Correction[n];
        for (int i = 0; i < n;) {
            Fix first = data.get(i);
            if (transport(first)) {
                labels[i++] = first.mode.name();
                continue;
            }
            Place site = nearest(places, first.point);
            int j = i + 1;
            while (j < n && !transport(data.get(j))) {
                Point point = data.get(j).point;
                if (site == null ? distanceMeters(first.point, point) > 50
                        : distanceMeters(site.center, point) > site.radius) break;
                j++;
            }
            if (data.get(j-1).time - first.time < DWELL) {
                i++;
                continue;
            }
            for (; i < j; i++) {
                visits[i] = true;
                sites[i] = site;
                labels[i] = site == null ? "Visit" : site.activity;
            }
        }
        // Short approaches between parking and a destination stay out of walk totals.
        for (int i = 0; i < n;) {
            if (labels[i] != null) { i++; continue; }
            int j = i;
            double distance = 0, excursion = 0;
            boolean walking = false;
            while (j < n && labels[j] == null) {
                Fix fix = data.get(j);
                walking |= fix.mode == DayLog.Mode.Walking;
                if (j > i) distance += distanceMeters(data.get(j-1).point, fix.point);
                excursion = Math.max(excursion, distanceMeters(data.get(i).point, fix.point));
                j++;
            }
            boolean car = (i > 0 && transport(data.get(i-1))) || (j < n && transport(data.get(j)));
            boolean substantial = excursion >= 100 && distance >= 200
                    && data.get(j-1).time - data.get(i).time >= DWELL;
            String label = walking ? (substantial ? "Walking" : car ? "Incidental walking" : "Short walk")
                    : distance < 30 ? "Stationary" : "Moving";
            Arrays.fill(labels, i, j, label);
            i = j;
        }
        for (int i = 0; i < n;) {
            if (!visits[i]) { i++; continue; }
            int j = i + 1;
            while (j < n && visits[j] && sites[j] == sites[i]) j++;
            if (sites[i] == null && i > 0 && labels[i-1].equals("Walking")
                    && data.get(j-1).time - data.get(i).time <= OutingBoundary.MAX_PAUSE_MS
                    && (j == n || labels[j].equals("Walking") || labels[j].equals("Short walk"))) {
                Arrays.fill(labels, i, j, "Walk stop");
            }
            i = j;
        }
        for (Correction edit : changes) {
            for (int i = 0; i < n; i++) {
                long time = data.get(i).time;
                if (time >= edit.start && time <= edit.end) {
                    labels[i] = edit.label;
                    edits[i] = edit;
                }
            }
        }
        for (int i = 0; i < n;) {
            int j = i+1;
            while (j < n && labels[i].equals(labels[j]) && sites[i] == sites[j]
                    && visits[i] == visits[j] && edits[i] == edits[j]) j++;
            result.add(new Part(data.subList(i,j), labels[i], sites[i], visits[i], edits[i]));
            i = j;
        }
    }

    static final class Suggestions {
        final Map<Point, Set<String>> days = new LinkedHashMap<>();
        void add(String day, List<Part> parts) {
            for (Part part : parts) {
                if (!part.visit || part.place != null || part.last().time - part.first().time < 600_000) continue;
                Point center = part.center();
                Point key = center;
                for (Point known : days.keySet()) {
                    if (distanceMeters(known, center) <= 75) { key = known; break; }
                }
                days.computeIfAbsent(key, k -> new HashSet<>()).add(day);
            }
        }
        List<Point> frequent() {
            List<Point> result = new ArrayList<>();
            days.forEach((point, dates) -> { if (dates.size() >= 2) result.add(point); });
            result.sort(Comparator.comparingInt(p -> -days.get(p).size()));
            return result;
        }
    }
}
