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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

    JSONObject dates() {
        return TimelineLibrary.object("dates", new JSONArray(Arrays.asList(log.dates())));
    }

    private List<Part> day(String date) throws IOException {
        return Movement.interpret(log.read(date), rules.places(), rules.changes(date));
    }

    JSONObject data(String date) throws IOException {
        JSONArray parts = new JSONArray();
        for (Part part : day(date)) {
            parts.put(TimelineLibrary.object("title", title(part), "color", color(part), "points", path(part),
                    "stop", part.visit() ? coordinates(part.center()) : JSONObject.NULL,
                    "start", part.first().time(), "end", part.last().time()));
        }
        return TimelineLibrary.object("parts", parts);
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

    private static String color(Part p) {
        return switch (p.label()) {
            case "Driving" -> "#235fbb";
            case "Cycling" -> "#ae4904";
            case "Walking", "Short walk", "Walk stop" -> "#087451";
            case "Incidental walking", "Moving", "Stationary" -> "#526271";
            default -> "#823aa3";
        };
    }

    private static JSONArray coordinates(Point p) {
        return new JSONArray().put((Object)p.latitude()).put((Object)p.longitude());
    }

    private static JSONArray path(Part p) {
        JSONArray points = new JSONArray();
        for (Fix f : p.fixes()) points.put(coordinates(f.point()));
        return points;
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
