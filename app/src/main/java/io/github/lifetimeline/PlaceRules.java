package io.github.lifetimeline;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.util.*;
import io.github.lifetimeline.Movement.*;

final class PlaceRules {
    private final SharedPreferences prefs;
    PlaceRules(Context context) {
        prefs = context.getSharedPreferences("movement_rules", Context.MODE_PRIVATE);
    }

    private String cachedRules;
    private List<Place> cachedPlaces;

    Place nearest(TrackStore.Point point) {
        String encoded = prefs.getString("places", "[]");
        if (!encoded.equals(cachedRules)) {
            cachedPlaces = places();
            cachedRules = encoded;
        }
        return Movement.nearest(cachedPlaces, point);
    }

    List<Place> places() {
        List<Place> result = new ArrayList<>();
        try {
            JSONArray rows = new JSONArray(prefs.getString("places", "[]"));
            for (int i = 0; i < rows.length(); i++) {
                JSONArray r = rows.getJSONArray(i);
                result.add(new Place(r.getString(0), r.getString(1),
                        new TrackStore.Point(r.getInt(2), r.getInt(3)), r.getInt(4)));
            }
        } catch (JSONException ignored) {}
        return result;
    }

    void update(Place previous, Place next) {
        List<Place> list = places();
        list.remove(previous);
        if (next != null) list.add(next);
        JSONArray rows = new JSONArray();
        for (Place p : list) rows.put(new JSONArray().put(p.name()).put(p.activity())
                .put(p.center().latitudeE5()).put(p.center().longitudeE5()).put(p.radius()));
        prefs.edit().putString("places", rows.toString()).apply();
    }

    List<Correction> changes(String date) {
        List<Correction> result = new ArrayList<>();
        try {
            JSONArray rows = new JSONArray(prefs.getString(date, "[]"));
            for (int i = 0; i < rows.length(); i++) {
                JSONArray r = rows.getJSONArray(i);
                result.add(new Correction(r.getLong(0), r.getLong(1), r.getString(2)));
            }
        } catch (JSONException ignored) {}
        return result;
    }

    void correct(String date, Part part, String label) {
        List<Correction> edits = changes(date);
        edits.remove(part.correction());
        if (label != null) edits.add(new Correction(part.first().time(), part.last().time(), label));
        JSONArray rows = new JSONArray();
        for (Correction c : edits) rows.put(new JSONArray().put(c.start()).put(c.end()).put(c.label()));
        prefs.edit().putString(date, rows.toString()).apply();
    }
}
