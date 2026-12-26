package io.github.lifetimeline;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WalkDetailActivity extends Activity {
    static final String EXTRA_WALK = "walk";
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private final Runnable changes = this::refresh;
    private TrackStore store;
    private String[] filenames;
    private List<TrackStore.Walk> requested;
    private int generation;
    private TrackStore.Track track;
    private TextView title;
    private TextView distance;
    private TextView duration;
    private TextView averageSpeed;
    private TextView note;
    private TextView empty;
    private Button calendar;
    private long eventStartMillis;
    private long eventEndMillis;
    private WebView map;
    private boolean ready;
    private boolean drawn;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        filenames = getIntent().getStringArrayExtra(EXTRA_WALK);
        store = new TrackStore(getFilesDir());
        getWindow().setStatusBarColor(Color.rgb(20, 43, 35));
        getWindow().setNavigationBarColor(Color.rgb(20, 43, 35));
        setContentView(createScreen());
    }

    private View createScreen() {
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(Color.rgb(243, 246, 239));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(20), dp(10), dp(20), dp(14));
        Button back = new Button(this);
        back.setText(R.string.back_to_walks);
        back.setOnClickListener(view -> finish());
        controls.addView(back, new LinearLayout.LayoutParams(-2, -2));

        title = new TextView(this);
        title.setText(R.string.walk_detail);
        title.setTextSize(24);
        title.setTextColor(Color.rgb(20, 43, 35));
        title.setAccessibilityHeading(true);
        controls.addView(title);

        LinearLayout stats = new LinearLayout(this);
        stats.setPadding(0, dp(12), 0, 0);
        distance = addStat(stats, R.string.distance_label);
        duration = addStat(stats, R.string.duration_label);
        averageSpeed = addStat(stats, R.string.average_speed_label);
        controls.addView(stats);

        note = new TextView(this);
        note.setText(R.string.estimated_walk_stats_note);
        note.setVisibility(View.GONE);
        controls.addView(note);

        calendar = new Button(this);
        calendar.setText(R.string.add_to_calendar);
        calendar.setEnabled(false);
        calendar.setOnClickListener(view -> addToCalendar());
        controls.addView(calendar, new LinearLayout.LayoutParams(-2, -2));
        screen.addView(controls);

        FrameLayout mapArea = new FrameLayout(this);
        map = createMap();
        mapArea.addView(map, new FrameLayout.LayoutParams(-1, -1));
        empty = new TextView(this);
        empty.setText(R.string.loading_walk);
        empty.setGravity(Gravity.CENTER);
        empty.setBackgroundColor(Color.rgb(232, 237, 228));
        mapArea.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        screen.addView(mapArea, new LinearLayout.LayoutParams(-1, 0, 1));
        return screen;
    }

    private TextView addStat(LinearLayout stats, int label) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        TextView caption = new TextView(this);
        caption.setText(label);
        column.addView(caption);
        TextView value = new TextView(this);
        value.setTextSize(22);
        value.setTextColor(Color.rgb(20, 43, 35));
        value.setId(View.generateViewId());
        caption.setLabelFor(value.getId());
        column.addView(value);
        stats.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        return value;
    }

    @Override protected void onStart() {
        super.onStart();
        WalkService.observers.add(changes);
        map.onResume();
        refresh();
    }

    @Override protected void onStop() {
        WalkService.observers.remove(changes);
        generation++;
        requested = null;
        map.onPause();
        super.onStop();
    }

    @Override protected void onDestroy() {
        disk.shutdownNow();
        ((FrameLayout) map.getParent()).removeView(map);
        map.destroy();
        super.onDestroy();
    }

    private void refresh() {
        List<TrackStore.Walk> parts = new ArrayList<>();
        if (filenames != null) {
            for (String filename : filenames) {
                TrackStore.Walk part = store.find(filename);
                if (part != null) parts.add(part);
            }
        }
        if (parts.isEmpty() || parts.size() != filenames.length) {
            generation++;
            requested = null;
            show(null, 0);
            return;
        }
        if (parts.equals(requested)) return;
        requested = parts;
        long first = parts.get(0).startMillis();
        long last = parts.get(parts.size() - 1).startMillis();
        title.setText(WalkStatsText.outing(this, first, last));
        int request = ++generation;
        disk.execute(() -> {
            TrackStore.Track result;
            try {
                result = store.read(parts);
            } catch (IOException error) {
                result = null;
            }
            TrackStore.Track loaded = result;
            runOnUiThread(() -> {
                if (request == generation) show(loaded, first);
            });
        });
    }

    private void show(TrackStore.Track loaded, long startMillis) {
        track = loaded;
        eventStartMillis = startMillis;
        long seconds = loaded == null ? 0 : loaded.stats().durationSeconds();
        eventEndMillis = seconds > 0 && seconds <= (Long.MAX_VALUE - startMillis) / 1000
                ? startMillis + seconds * 1000 : startMillis;
        calendar.setEnabled(eventEndMillis > eventStartMillis);
        if (loaded == null) {
            empty.setText(R.string.load_error);
            empty.setVisibility(View.VISIBLE);
            note.setVisibility(View.GONE);
            distance.setText(R.string.stat_unavailable);
            duration.setText(R.string.stat_unavailable);
            averageSpeed.setText(R.string.stat_unavailable);
        } else {
            distance.setText(WalkStatsText.distance(this, loaded.stats()));
            duration.setText(WalkStatsText.duration(this, loaded.stats()));
            averageSpeed.setText(WalkStatsText.averageSpeed(this, loaded.stats()));
            note.setVisibility(loaded.stats().estimatedDuration() ? View.VISIBLE : View.GONE);
            drawRoute();
        }
    }

    private void addToCalendar() {
        Intent event = new Intent(Intent.ACTION_INSERT)
                .setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, getString(R.string.walk_calendar_title))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, eventStartMillis)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, eventEndMillis);
        try {
            startActivity(event);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, R.string.no_calendar_editor, Toast.LENGTH_LONG).show();
        }
    }

    private void drawRoute() {
        if (!ready || track == null) return;
        empty.setVisibility(View.GONE);
        JSONArray segments = new JSONArray();
        double previousLongitude = Double.NaN;
        for (List<TrackStore.Sample> segment : track.segments()) {
            JSONArray coordinates = new JSONArray();
            for (TrackStore.Sample sample : segment) {
                TrackStore.Point point = sample.point();
                double longitude = point.longitude();
                // Keep routes around the date line together on the same map world.
                if (Double.isFinite(previousLongitude)) {
                    longitude += 360 * Math.round((previousLongitude - longitude) / 360);
                }
                coordinates.put(new JSONArray(List.of(point.latitude(), longitude, sample.elapsedSeconds())));
                previousLongitude = longitude;
            }
            segments.put(coordinates);
        }
        map.evaluateJavascript("showWalk(" + segments + "," + !drawn + ")", null);
        drawn = true;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @SuppressWarnings("SetJavaScriptEnabled")
    private WebView createMap() {
        return MapPage.create(this, MapPage.WALK, () -> {
            ready = true;
            drawRoute();
        });
    }
}
