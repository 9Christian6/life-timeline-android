package io.github.lifetimeline;

import android.app.*;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.webkit.WebView;
import android.widget.*;
import org.json.JSONArray;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import io.github.lifetimeline.Movement.*;
import io.github.lifetimeline.TrackStore.Point;

public final class MovementActivity extends Activity {
    private static final String[] ACTIVITIES = {"Bouldering", "Home", "Work", "University",
            "Shopping", "Sightseeing", "Visit", "Walking", "Driving", "Cycling", "Incidental walking", "Stationary"};
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private WebView map;
    private ListView history;
    private PlaceRules rules;
    private DayLog log;
    private String date;
    private List<Part> parts = List.of();
    private boolean ready;
    private Button places;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        date = getIntent().getStringExtra("date");
        log = new DayLog(getFilesDir());
        rules = new PlaceRules(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout toolbar = new LinearLayout(this);
        Button back = new Button(this);
        back.setText("‹  " + date);
        back.setOnClickListener(v -> finish());
        toolbar.addView(back, new LinearLayout.LayoutParams(0,-2,1));
        places = new Button(this);
        places.setText("Places");
        places.setOnClickListener(v -> showPlaces());
        toolbar.addView(places);
        page.addView(toolbar);
        map = MapPage.create(this, MapPage.MAP_ORIGIN + "/map/daily.html", () -> {
            ready = true;
            draw();
        });
        page.addView(map, new LinearLayout.LayoutParams(-1,0,1));
        TextView hint = new TextView(this);
        hint.setText("Tap an activity to zoom, correct it or save a place.");
        hint.setPadding(24,16,24,16);
        page.addView(hint);
        history = new ListView(this);
        history.setOnItemClickListener((parent, view, index, id) -> options(parts.get(index)));
        page.addView(history, new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
        refresh();
    }

    private void refresh() {
        disk.execute(() -> {
            try {
                var day = Movement.interpret(log.read(date), rules.places(), rules.changes(date));
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    parts = day;
                    List<String> titles = new ArrayList<>();
                    for (Part part : parts) titles.add("●  " + title(part));
                    var adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, titles) {
                        @Override public android.view.View getView(int i, android.view.View old, android.view.ViewGroup parent) {
                            TextView row = (TextView) super.getView(i, old, parent);
                            Part part = day.get(i);
                            row.setTextColor(Color.parseColor(color(part)));
                            return row;
                        }
                    };
                    history.setAdapter(adapter);
                    draw();
                });
            } catch (IOException error) { message("Could not read the day log"); }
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

    private void draw() {
        if (!ready || parts.isEmpty()) return;
        JSONArray data = new JSONArray();
        for (Part p : parts) {
            data.put(new JSONArray().put(title(p)).put(color(p)).put(path(p))
                    .put(p.visit() ? coordinates(p.center()) : org.json.JSONObject.NULL));
        }
        map.evaluateJavascript("drawDay(" + data + ")", null);
    }

    private void options(Part p) {
        String[] actions = {"Zoom on map", "Correct this activity", p.place() == null
                ? "Save place here" : "Edit place for all visits", "Reset correction"};
        new AlertDialog.Builder(this).setTitle(title(p)).setItems(Arrays.copyOf(actions,
                p.correction() == null ? 3 : 4), (d, i) -> {
            switch (i) {
                case 0 -> map.evaluateJavascript("focusPart(" + path(p) + ")", null);
                case 1 -> new AlertDialog.Builder(this).setTitle("Only this time interval")
                        .setItems(ACTIVITIES, (dialog, k) -> {
                            rules.correct(date, p, ACTIVITIES[k]);
                            refresh();
                        }).show();
                case 2 -> edit(p.place(), p.visit() ? p.center() : p.last().point());
                case 3 -> { rules.correct(date, p, null); refresh(); }
            }
        }).show();
    }

    private void showPlaces() {
        places.setEnabled(false);
        places.setText("Finding places…");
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
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                places.setEnabled(true);
                places.setText("Places");
                AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("Places and suggestions");
                if (rows.isEmpty()) builder.setMessage("Tap an activity to save a place. Repeat visits of 10 minutes on two days appear here.");
                else builder.setItems(rows.toArray(new String[0]), (d,i) -> {
                    Place old = i < saved.size() ? saved.get(i) : null;
                    Point center = old == null ? suggestions.get(i - saved.size()) : old.center();
                    map.evaluateJavascript("focusPart([" + coordinates(center) + "])", null);
                    edit(old, center);
                });
                builder.setPositiveButton("Close", null).show();
            });
        });
    }

    private void edit(Place old, Point center) {
        if (old != null) center = old.center();
        final Point location = center;
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(40,12,40,0);
        EditText name = new EditText(this);
        name.setHint("Place name");
        name.setSingleLine();
        if (old != null) name.setText(old.name());
        fields.addView(name);
        Spinner activity = new Spinner(this);
        activity.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                Arrays.copyOf(ACTIVITIES,7)));
        activity.setSelection(old == null ? 6 : Arrays.asList(ACTIVITIES).indexOf(old.activity()));
        fields.addView(activity);
        TextView help = new TextView(this);
        help.setText("Radius in meters (20–500). Sightseeing keeps walks together. Other places end a walk after 3 minutes.");
        fields.addView(help);
        EditText radius = new EditText(this);
        radius.setInputType(InputType.TYPE_CLASS_NUMBER);
        radius.setText(Integer.toString(old == null ? 75 : old.radius()));
        fields.addView(radius);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("Rule for all visits")
                .setView(fields).setPositiveButton("Save", null).setNegativeButton("Cancel", null);
        if (old != null) builder.setNeutralButton("Forget", (d,i) -> { rules.update(old, null); refresh(); });
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("Enter a name"); return; }
            int meters = 0;
            try { meters = Integer.parseInt(radius.getText().toString()); }
            catch (NumberFormatException ignored) {}
            if (meters < 20 || meters > 500) { radius.setError("Use 20–500 meters"); return; }
            rules.update(old, new Place(title, activity.getSelectedItem().toString(), location, meters));
            dialog.dismiss();
            refresh();
        });
    }

    private void message(String text) {
        runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_LONG).show());
    }

    @Override public void onDestroy() {
        disk.shutdownNow();
        map.destroy();
        super.onDestroy();
    }
}
