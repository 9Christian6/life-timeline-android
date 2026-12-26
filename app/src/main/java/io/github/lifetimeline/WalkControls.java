package io.github.lifetimeline;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;
import android.provider.Settings;
import android.provider.CalendarContract;
import android.widget.Toast;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

import static android.content.Context.MODE_PRIVATE;

final class WalkControls {
    private static final int REQUEST_LOCATION = 11;
    private static final int REQUEST_OPTIONAL = 12;
    private static final int REQUEST_CALENDAR = 13;
    private final Activity activity;
    private final ExecutorService disk;
    private final Runnable refreshStatus;
    private final Runnable refreshLibrary;
    private final TrackStore store;
    private final Map<TrackStore.Walk, TrackStore.Summary> index = new HashMap<>();
    private boolean resumed;
    private boolean starting;
    private boolean permissionPending;

    WalkControls(Activity activity, ExecutorService disk, Runnable refreshStatus, Runnable refreshLibrary) {
        this.activity = activity;
        this.disk = disk;
        this.refreshStatus = refreshStatus;
        this.refreshLibrary = refreshLibrary;
        store = new TrackStore(activity.getFilesDir());
    }

    void resume() {
        resumed = true;
        startIfReady(false);
    }

    void pause() { resumed = false; }

    void serviceChanged() {
        starting = false;
        refreshStatus.run();
    }

    void toggle() {
        if (starting || permissionPending) return;
        boolean enable = !WalkService.enabled;
        WalkService.setDetectionRequested(activity, enable);
        if (enable) startIfReady(true);
        else activity.stopService(new Intent(activity, WalkService.class));
        refreshStatus.run();
    }

    JSONObject status() {
        String text = WalkService.status;
        if (starting) text = activity.getString(R.string.starting);
        else if (!WalkService.enabled && WalkService.isDetectionRequested(activity)) {
            if (!hasPreciseLocation()) text = activity.getString(R.string.precise_location_needed);
            else if (!locationEnabled()) text = activity.getString(R.string.enable_location);
        }
        return TimelineLibrary.object("enabled", WalkService.enabled, "busy", starting || permissionPending,
                "status", text);
    }

    private void toast(String message) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }

    private SharedPreferences mergePreferences() {
        return activity.getSharedPreferences("walk_merges", MODE_PRIVATE);
    }

    private Map<String, String> manualGroups() {
        return TimelineLibrary.manualWalkGroups(activity);
    }

    void selectWalksToMerge() {
        disk.execute(() -> {
            List<TrackStore.HistoryWalk> history = store.history(index, manualGroups());
            activity.runOnUiThread(() -> { if (!activity.isDestroyed()) showMerge(history); });
        });
    }

    private void showMerge(List<TrackStore.HistoryWalk> walks) {
        List<TrackStore.HistoryWalk> choices = new ArrayList<>();
        for (TrackStore.HistoryWalk walk : walks) {
            if (walk.stats() != null) choices.add(walk);
        }
        if (choices.size() < 2) {
            toast("Record at least two walks to merge them.");
            return;
        }
        String[] labels = choices.stream()
                .map(walk -> WalkStatsText.outing(activity, walk.startMillis(), walk.lastStartMillis()))
                .toArray(String[]::new);
        Set<Integer> selected = new HashSet<>();
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.merge_walks)
                .setMultiChoiceItems(labels, null, (screen, which, checked) -> {
                    if (checked) selected.add(which);
                    else selected.remove(which);
                    ((AlertDialog) screen).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(selected.size() >= 2);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.merge_action, (screen, which) -> mergeWalks(choices, selected))
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }

    private void mergeWalks(List<TrackStore.HistoryWalk> choices, Set<Integer> selected) {
        Set<String> files = new HashSet<>();
        for (int position : selected) {
            for (TrackStore.Walk part : choices.get(position).parts()) files.add(part.file().getName());
        }
        Map<String, String> existing = manualGroups();
        Set<String> groups = new HashSet<>();
        for (String file : files) {
            String group = existing.get(file);
            if (group != null) groups.add(group);
        }
        existing.forEach((file, group) -> {
            if (groups.contains(group)) files.add(file);
        });
        String id = java.util.UUID.randomUUID().toString();
        SharedPreferences.Editor change = mergePreferences().edit();
        for (String file : files) change.putString(file, id);
        // Keep the merge durable even if the app closes immediately after confirmation.
        if (change.commit()) {
            WalkService.savedWalkRevision++;
            LifeTimelineSync.requestCatalog(activity);
            refreshLibrary.run();
        } else {
            Toast.makeText(activity, R.string.merge_failed, Toast.LENGTH_LONG).show();
        }
    }

    void showCalendarOptions() {
        CalendarExport.Setting setting = CalendarExport.setting(activity);
        if (setting == null) {
            chooseCalendarDestination();
            return;
        }

        int message = setting.caldav() == null ? R.string.auto_calendar_enabled
                : CalendarExport.calDavNeedsAttention(activity) ? R.string.caldav_needs_attention
                : R.string.caldav_enabled;
        new AlertDialog.Builder(activity)
                .setTitle(R.string.automatic_calendar_events)
                .setMessage(message)
                .setPositiveButton(R.string.calendar_change, (dialog, which) -> chooseCalendarDestination())
                .setNegativeButton(R.string.calendar_turn_off, (dialog, which) -> {
                    if (CalendarExport.disable(activity)) {
                        Toast.makeText(activity, R.string.auto_calendar_disabled, Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(activity, R.string.calendar_settings_failed, Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton(android.R.string.cancel, null)
                .show();
    }

    void addToCalendar(TimelineLibrary.Walk route) {
        if (route == null || !route.recordedLocally(activity.getFilesDir().toPath())) return;
        disk.execute(() -> {
            try {
                List<TrackStore.Walk> parts = recordedParts(route);
                long start = parts.get(0).startMillis();
                long seconds = store.read(parts).stats().durationSeconds();
                if (seconds <= 0 || seconds > (Long.MAX_VALUE - start) / 1000) return;
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed()) return;
                    var event = new Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                            .putExtra(CalendarContract.Events.TITLE, activity.getString(R.string.walk_calendar_title))
                            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + seconds * 1000);
                    try { activity.startActivity(event); }
                    catch (ActivityNotFoundException error) { toast(activity.getString(R.string.no_calendar_editor)); }
                });
            } catch (IOException error) {
                activity.runOnUiThread(() -> toast(activity.getString(R.string.load_error)));
            }
        });
    }

    JSONObject recordingStats(TimelineLibrary.Walk route) throws IOException {
        TrackStore.Stats stats = store.read(recordedParts(route)).stats();
        return TimelineLibrary.object("distance", WalkStatsText.distance(activity, stats),
                "duration", WalkStatsText.duration(activity, stats),
                "speed", WalkStatsText.averageSpeed(activity, stats),
                "estimated", stats.estimatedDuration(), "canAddToCalendar", stats.durationSeconds() > 0);
    }

    private List<TrackStore.Walk> recordedParts(TimelineLibrary.Walk route) throws IOException {
        List<TimelineLibrary.Walk> recordings = route.isOuting() ? route.parts() : List.of(route);
        List<TrackStore.Walk> parts = new ArrayList<>();
        for (var recording : recordings) {
            var part = store.find(recording.filename());
            if (part == null) throw new IOException("Walk was removed");
            parts.add(part);
        }
        return parts;
    }

    private void chooseCalendarDestination() {
        String[] destinations = {activity.getString(R.string.calendar_android), activity.getString(R.string.caldav_direct)};
        new AlertDialog.Builder(activity)
                .setTitle(R.string.automatic_calendar_events)
                .setItems(destinations, (dialog, which) -> {
                    if (which == 0) chooseCalendar();
                    else new CalDavSetupDialog(activity, disk).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void chooseCalendar() {
        if (!CalendarExport.hasPermission(activity)) {
            activity.requestPermissions(new String[]{Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR},
                    REQUEST_CALENDAR);
            return;
        }
        disk.execute(() -> {
            List<CalendarExport.Target> targets;
            try {
                targets = CalendarExport.writableCalendars(activity);
            } catch (RuntimeException error) {
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed()) Toast.makeText(activity, R.string.calendar_settings_failed, Toast.LENGTH_LONG).show();
                });
                return;
            }
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed()) return;
                if (targets.isEmpty()) {
                    Toast.makeText(activity, R.string.no_writable_calendars, Toast.LENGTH_LONG).show();
                    return;
                }
                String[] labels = targets.stream().map(target -> target.account().isEmpty()
                        ? target.label() : activity.getString(R.string.calendar_account_label, target.label(), target.account()))
                        .toArray(String[]::new);
                new AlertDialog.Builder(activity)
                        .setTitle(R.string.calendar_picker)
                        .setItems(labels, (dialog, which) -> {
                            int message = CalendarExport.enable(activity, targets.get(which))
                                    ? R.string.auto_calendar_saved : R.string.calendar_settings_failed;
                            Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            });
        });
    }

    private boolean hasPreciseLocation() {
        return activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean locationEnabled() {
        return activity.getSystemService(LocationManager.class).isLocationEnabled();
    }

    void startIfReady(boolean userRequested) {
        if (!resumed || starting || permissionPending || WalkService.enabled
                || !WalkService.isDetectionRequested(activity)) return;

        if (!hasPreciseLocation()) {
            if (userRequested) {
                askPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACCESS_FINE_LOCATION}, REQUEST_LOCATION);
            }
            return;
        }

        if (!locationEnabled()) {
            if (userRequested) activity.startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            refreshStatus.run();
            return;
        }

        List<String> optional = new ArrayList<>();
        if (!activity.getSharedPreferences("WalkTrackingActivity", MODE_PRIVATE).getBoolean("askedOptional", false)) {
            if (activity.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                optional.add(Manifest.permission.ACTIVITY_RECOGNITION);
            }
            if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                optional.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            activity.getSharedPreferences("WalkTrackingActivity", MODE_PRIVATE).edit().putBoolean("askedOptional", true).apply();
        }
        if (!optional.isEmpty()) {
            askPermissions(optional.toArray(new String[0]), REQUEST_OPTIONAL);
            return;
        }

        try {
            starting = true;
            activity.startForegroundService(new Intent(activity, WalkService.class));
            refreshStatus.run();
        } catch (SecurityException | IllegalStateException error) {
            starting = false;
            refreshStatus.run();
            Toast.makeText(activity, activity.getString(R.string.start_error), Toast.LENGTH_LONG).show();
        }
    }

    private void askPermissions(String[] permissions, int request) {
        permissionPending = true;
        refreshStatus.run();
        activity.requestPermissions(permissions, request);
    }

    void permissionResult(int requestCode) {
        if (requestCode == REQUEST_CALENDAR) {
            if (CalendarExport.hasPermission(activity)) chooseCalendar();
            else Toast.makeText(activity, R.string.calendar_permission_needed, Toast.LENGTH_LONG).show();
            return;
        }
        if (requestCode != REQUEST_LOCATION && requestCode != REQUEST_OPTIONAL) return;

        permissionPending = false;
        refreshStatus.run();
        if (requestCode == REQUEST_LOCATION && !hasPreciseLocation()) {
            Toast.makeText(activity, activity.getString(R.string.precise_location), Toast.LENGTH_LONG).show();
        } else {
            startIfReady(false);
        }
    }

}
