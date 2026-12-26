package io.github.lifetimeline;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import io.github.lifetimeline.Movement.Fix;
import io.github.lifetimeline.Movement.Part;
import io.github.lifetimeline.Movement.Place;
import io.github.lifetimeline.Movement.Suggestions;
import io.github.lifetimeline.TrackStore.Point;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

final class MovementHistory {
    private static final String[] ACTIVITIES = {"Bouldering", "Home", "Work", "University",
            "Shopping", "Sightseeing", "Visit", "Walking", "Driving", "Cycling", "Incidental walking", "Stationary"};
    private final Activity activity;
    private final ExecutorService disk;
    private final Consumer<JSONArray> focus;
    private final Runnable refresh;
    private final PlaceRules rules;
    private final DayLog log;
    private boolean loadingPlaces;

    MovementHistory(Activity activity, ExecutorService disk, Consumer<JSONArray> focus, Runnable refresh) {
        this.activity = activity;
        this.disk = disk;
        this.focus = focus;
        this.refresh = refresh;
        rules = new PlaceRules(activity);
        log = new DayLog(activity.getFilesDir());
    }

    JSONObject dates(TimelineLibrary library) {
        var dates = new TreeSet<String>(Comparator.reverseOrder());
        dates.addAll(Arrays.asList(log.dates()));
        if (library != null) library.walkDates().forEach(date -> dates.add(date.toString()));
        return TimelineLibrary.object("dates", new JSONArray(dates),
                "hasUndated", library != null && !library.undatedWalks().isEmpty());
    }

    private List<Part> day(String date) throws IOException {
        return Movement.interpret(log.read(date), rules.places(), rules.changes(date));
    }

    JSONObject data(String date, TimelineLibrary library) throws IOException {
        LocalDate day = date.equals("undated") ? null : LocalDate.parse(date);
        List<DayEntry> entries = new ArrayList<>();
        List<RecordedInterval> savedIntervals = new ArrayList<>();
        if (library != null) {
            var walks = day == null ? library.undatedWalks() : library.walksOn(day);
            for (var walk : walks) addSavedWalk(entries, walk, day, savedIntervals);
        }
        for (var item : day == null ? List.<Movement.OverviewEntry>of() : Movement.overview(day(date))) {
            Part part = item.part();
            if (item.arrival() == null) {
                if (savedIntervals.stream().anyMatch(interval -> interval.covers(part))) continue;
                entries.add(new DayEntry(part.first().time(), TimelineLibrary.object(
                        "title", title(part), "segments", new JSONArray().put(path(part)),
                        "timestamps", new JSONArray().put(times(part)),
                        "start", part.first().time(), "end", part.last().time())));
            } else {
                boolean drove = item.arrival() == Movement.Arrival.BY_CAR;
                Point point = part.place() != null ? part.place().center()
                        : part.visit() ? part.center() : part.last().point();
                entries.add(new DayEntry(part.first().time(), TimelineLibrary.object(
                        "title", title(part) + (drove ? " · Arrived by car" : " · Arrived on foot"),
                        "color", drove ? "#235fbb" : "#823aa3", "stop", coordinates(point),
                        "start", part.first().time(), "end", part.last().time())));
            }
        }
        JSONArray parts = new JSONArray();
        entries.stream().sorted(Comparator.comparingLong(DayEntry::start)).map(DayEntry::json).forEach(parts::put);
        return TimelineLibrary.object("parts", parts);
    }

    private record DayEntry(long start, JSONObject json) {}

    private record RecordedInterval(long start, long end) {
        boolean covers(Part part) {
            // The walk recorder and the daily log can start or stop one sample apart.
            return start - 15_000 <= part.first().time() && part.last().time() <= end + 15_000;
        }
    }

    private static void addSavedWalk(List<DayEntry> entries, TimelineLibrary.Walk walk, LocalDate day,
                                     List<RecordedInterval> savedIntervals) {
        ZoneId zone = ZoneId.systemDefault();
        long startOfDay = day == null ? Long.MIN_VALUE : day.atStartOfDay(zone).toInstant().toEpochMilli();
        long nextDay = day == null ? Long.MAX_VALUE : day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        long first = Long.MAX_VALUE;
        JSONArray segments = new JSONArray();
        JSONArray timestamps = new JSONArray();
        for (var recording : walk.isOuting() ? walk.parts() : List.of(walk)) {
            var route = recording.route();
            if (day != null && !route.dates().contains(day)) continue;
            long start = route.first() == null ? (day == null ? Long.MAX_VALUE : startOfDay)
                    : Math.max(route.first(), startOfDay);
            long end = route.last() == null ? start : Math.min(route.last(), nextDay);

            long sortStart = route.first() == null && recording.filename() != null && TrackStore.validName(recording.filename())
                    ? Long.parseLong(recording.filename().substring(0, recording.filename().indexOf('-'))) : start;
            for (var segment : route.segments()) {
                JSONArray points = new JSONArray();
                JSONArray times = new JSONArray();
                for (var point : segment) {
                    Long time = point.time();
                    if (time == null || (time >= startOfDay && time < nextDay)) {
                        points.put(new JSONArray().put((Object) point.lat()).put((Object) point.lon()));
                        times.put(time == null ? JSONObject.NULL : time);
                    } else if (points.length() > 0) {
                        segments.put(points);
                        timestamps.put(times);
                        points = new JSONArray();
                        times = new JSONArray();
                    }
                }
                if (points.length() > 0) {
                    segments.put(points);
                    timestamps.put(times);
                }
            }
            if (route.first() != null && end >= start) savedIntervals.add(new RecordedInterval(start, end));
            first = Math.min(first, sortStart);
        }
        if (segments.length() > 0) {
            entries.add(new DayEntry(first, TimelineLibrary.object("title", walk.route().name(),
                    "segments", segments, "timestamps", timestamps, "routeId", walk.id())));
        }
    }

    void openActivity(String date, long start, long end) {
        disk.execute(() -> {
            try {
                Part part = day(date).stream()
                        .filter(item -> item.first().time() == start && item.last().time() == end)
                        .findFirst().orElse(null);
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed()) return;
                    if (part != null) options(date, part);
                    else refresh.run();
                });
            } catch (IOException | IllegalArgumentException error) {
                message("Could not read the day log");
            }
        });
    }

    private static String title(Part p) {
        return p.first().clock() + "–" + p.last().clock() + "   " + p.label()
                + (p.place() == null ? "" : " · " + p.place().name())
                + (p.correction() == null ? "" : "  ✓");
    }

    private static JSONArray coordinates(Point p) {
        return new JSONArray().put((Object)p.latitude()).put((Object)p.longitude());
    }

    private static JSONArray path(Part p) {
        JSONArray points = new JSONArray();
        for (Fix f : p.fixes()) points.put(coordinates(f.point()));
        return points;
    }

    private static JSONArray times(Part p) {
        JSONArray times = new JSONArray();
        for (Fix fix : p.fixes()) times.put(fix.time());
        return times;
    }

    private void options(String date, Part p) {
        String[] actions = {"Zoom on map", "Correct this activity", p.place() == null
                ? "Save place here" : "Edit place for all visits", "Reset correction"};
        new AlertDialog.Builder(activity).setTitle(title(p)).setItems(Arrays.copyOf(actions,
                p.correction() == null ? 3 : 4), (d, i) -> {
            switch (i) {
                case 0 -> focus.accept(path(p));
                case 1 -> new AlertDialog.Builder(activity).setTitle("Only this time interval")
                        .setItems(ACTIVITIES, (dialog, k) -> {
                            rules.correct(date, p, ACTIVITIES[k]);
                            refresh.run();
                        }).show();
                case 2 -> edit(p.place(), p.visit() ? p.center() : p.last().point());
                case 3 -> { rules.correct(date, p, null); refresh.run(); }
            }
        }).show();
    }

    void showPlaces() {
        if (loadingPlaces) return;
        loadingPlaces = true;
        disk.execute(() -> {
            List<Place> saved = rules.places();
            Suggestions found = new Suggestions();
            for (String day : log.dates()) {
                if (Thread.currentThread().isInterrupted()) return;
                try { found.add(day, Movement.interpret(log.read(day), saved, rules.changes(day))); }
                catch (IOException ignored) { message("Could not read " + day); }
            }
            List<Point> suggestions = found.frequent();
            List<String> rows = new ArrayList<>();
            for (Place p : saved) rows.add(p.name() + " · " + p.activity() + " · " + p.radius() + " m");
            for (Point point : suggestions) rows.add("Frequent place · " + found.days.get(point).size()
                    + " days\n" + point.latitude() + ", " + point.longitude());
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed()) return;
                loadingPlaces = false;
                AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("Places and suggestions");
                if (rows.isEmpty()) builder.setMessage("Tap an activity to save a place. Repeat visits of 10 minutes on two days appear here.");
                else builder.setItems(rows.toArray(new String[0]), (d,i) -> {
                    Place old = i < saved.size() ? saved.get(i) : null;
                    Point center = old == null ? suggestions.get(i - saved.size()) : old.center();
                    focus.accept(new JSONArray().put(coordinates(center)));
                    edit(old, center);
                });
                builder.setPositiveButton("Close", null).show();
            });
        });
    }

    private void edit(Place old, Point center) {
        if (old != null) center = old.center();
        final Point location = center;
        LinearLayout fields = new LinearLayout(activity);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(40,12,40,0);
        EditText name = new EditText(activity);
        name.setHint("Place name");
        name.setSingleLine();
        if (old != null) name.setText(old.name());
        fields.addView(name);
        Spinner activityType = new Spinner(activity);
        activityType.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item,
                Arrays.copyOf(ACTIVITIES,7)));
        activityType.setSelection(old == null ? 6 : Arrays.asList(ACTIVITIES).indexOf(old.activity()));
        fields.addView(activityType);
        TextView help = new TextView(activity);
        help.setText("Radius in meters (20–500). Sightseeing keeps walks together. Other places end a walk after 3 minutes.");
        fields.addView(help);
        EditText radius = new EditText(activity);
        radius.setInputType(InputType.TYPE_CLASS_NUMBER);
        radius.setText(Integer.toString(old == null ? 75 : old.radius()));
        fields.addView(radius);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("Rule for all visits")
                .setView(fields).setPositiveButton("Save", null).setNegativeButton("Cancel", null);
        if (old != null) builder.setNeutralButton("Forget", (d,i) -> { rules.update(old, null); refresh.run(); });
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("Enter a name"); return; }
            int meters = 0;
            try { meters = Integer.parseInt(radius.getText().toString()); }
            catch (NumberFormatException ignored) {}
            if (meters < 20 || meters > 500) { radius.setError("Use 20–500 meters"); return; }
            rules.update(old, new Place(title, activityType.getSelectedItem().toString(), location, meters));
            dialog.dismiss();
            refresh.run();
        });
    }

    private void message(String text) {
        activity.runOnUiThread(() -> Toast.makeText(activity, text, Toast.LENGTH_LONG).show());
    }

}
