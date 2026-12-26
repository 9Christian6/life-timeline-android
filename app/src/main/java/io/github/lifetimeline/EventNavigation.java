package io.github.lifetimeline;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Collator;
import java.util.LinkedHashMap;
import java.util.Map;

final class EventNavigation {
    private static final String PREFERENCE = "event-navigation-app";
    private static final String ASK = "ask";
    private static final String GOOGLE_MAPS = "com.google.android.apps.maps";
    private static final String WAZE = "com.waze";
    private final Activity activity;

    EventNavigation(Activity activity) {
        this.activity = activity;
    }

    JSONObject settings() {
        var choices = new JSONArray();
        choices.put(TimelineLibrary.object("id", ASK, "label", "Ask every time"));
        apps().forEach((id, label) -> choices.put(TimelineLibrary.object("id", id, "label", label)));
        return TimelineLibrary.object("selected", preferredApp(), "apps", choices);
    }

    boolean select(String id) {
        if (!ASK.equals(id) && !apps().containsKey(id)) return false;
        activity.getPreferences(Context.MODE_PRIVATE).edit().putString(PREFERENCE, id).apply();
        return true;
    }

    void open(String location) {
        if (location == null || location.isBlank()) return;
        String destination = location.strip();
        if (googleDirections(destination).toString().length() > 2048) {
            toast("Use a shorter location for directions.");
            return;
        }
        String preferred = preferredApp();
        if (ASK.equals(preferred)) {
            showPicker(destination);
        } else if (!launch(preferred, destination)) {
            toast("The selected navigation app is unavailable.");
            showPicker(destination);
        }
    }

    private String preferredApp() {
        return activity.getPreferences(Context.MODE_PRIVATE).getString(PREFERENCE, GOOGLE_MAPS);
    }

    private Map<String, String> apps() {
        var manager = activity.getPackageManager();
        var installed = new LinkedHashMap<String, String>();
        for (var entry : manager.queryIntentActivities(mapIntent(geoQuery("")), PackageManager.MATCH_DEFAULT_ONLY)) {
            String id = entry.activityInfo.packageName;
            if (!id.equals(activity.getPackageName())) {
                installed.putIfAbsent(id, entry.activityInfo.applicationInfo.loadLabel(manager).toString());
            }
        }
        if (manager.resolveActivity(mapIntent(wazeDirections("")).setPackage(WAZE), PackageManager.MATCH_DEFAULT_ONLY) != null) {
            installed.putIfAbsent(WAZE, "Waze");
        }
        var choices = new LinkedHashMap<String, String>();
        choices.put(GOOGLE_MAPS, "Google Maps");
        installed.entrySet().stream().sorted(Map.Entry.comparingByValue(Collator.getInstance()))
                .forEach(entry -> choices.putIfAbsent(entry.getKey(), entry.getValue()));
        return choices;
    }

    private void showPicker(String destination) {
        var choices = apps();
        String[] ids = choices.keySet().toArray(String[]::new);
        new AlertDialog.Builder(activity).setTitle("Choose a navigation app")
                .setItems(choices.values().toArray(String[]::new), (dialog, index) -> {
                    if (!launch(ids[index], destination)) toast("Could not open the selected navigation app.");
                })
                .setNegativeButton("Cancel", null).show();
    }

    private boolean launch(String id, String destination) {
        Uri uri = switch (id) {
            case GOOGLE_MAPS -> googleDirections(destination);
            case WAZE -> wazeDirections(destination);
            default -> geoQuery(destination);
        };
        return start(mapIntent(uri).setPackage(id)) || (GOOGLE_MAPS.equals(id) && start(mapIntent(uri)));
    }

    private boolean start(Intent intent) {
        try {
            activity.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException ignored) {
            return false;
        }
    }

    private static Intent mapIntent(Uri uri) {
        return new Intent(Intent.ACTION_VIEW, uri);
    }

    private static Uri geoQuery(String destination) {
        return Uri.parse("geo:0,0?q=" + Uri.encode(destination));
    }

    private static Uri googleDirections(String destination) {
        return Uri.parse("https://www.google.com/maps/dir/").buildUpon()
                .appendQueryParameter("api", "1")
                .appendQueryParameter("destination", destination)
                .appendQueryParameter("dir_action", "navigate")
                .build();
    }

    private static Uri wazeDirections(String destination) {
        return Uri.parse("waze://").buildUpon()
                .appendQueryParameter("q", destination)
                .appendQueryParameter("navigate", "yes")
                .build();
    }

    private void toast(String message) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }
}
