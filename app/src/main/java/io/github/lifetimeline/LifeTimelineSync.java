package io.github.lifetimeline;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class LifeTimelineSync {
    static final int CATALOG = 8401;
    static final int ORIGINALS = 8402;
    static final int NOW = 8403;
    private static final int CATALOG_NOW = 8404;
    private static final int ORIGINALS_NOW = 8405;
    private static final int RECORDS = 8407;
    private static final int RECORDS_NOW = 8408;
    private static final ReentrantLock recordsLock = new ReentrantLock();
    private static final int CHUNK = 1024 * 1024;
    private static final long MIRROR_LIMIT = 256L * CHUNK;
    private static final MediaType JSON = MediaType.get("application/json");
    private static final MediaType BINARY = MediaType.get("application/octet-stream");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).callTimeout(50, TimeUnit.SECONDS).build();
    private static final ReentrantLock catalogLock = new ReentrantLock();
    private static final ReentrantLock originalsLock = new ReentrantLock();

    private record Settings(HttpUrl url, String token, String pairing, HttpUrl away) {}
    private record Source(String key, String kind, String name, String album, long size, long captured, Opener open) {}
    private interface Opener { InputStream open() throws IOException; }

    private static final class Rejected extends IOException {
        final int status;
        Rejected(int status) { super("Server returned HTTP " + status); this.status = status; }
    }

    private LifeTimelineSync() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("pi_sync", Context.MODE_PRIVATE);
    }

    static boolean configured(Context context) { return prefs(context).contains("pairing"); }

    private static HttpUrl origin(String value) {
        HttpUrl url = HttpUrl.parse(value);
        return url != null && url.isHttps() && url.username().isEmpty() && url.password().isEmpty()
                && url.encodedPath().equals("/") && url.query() == null && url.fragment() == null ? url : null;
    }

    private static Settings settings(Context context) throws GeneralSecurityException, IOException {
        var preferences = prefs(context);
        String pairing = preferences.getString("pairing", null);
        HttpUrl url = origin(preferences.getString("url", ""));
        if (pairing == null || url == null) return null;
        return new Settings(url, CalendarPassword.decrypt(preferences.getString("token", "")),
                pairing, origin(preferences.getString("away", "")));
    }

    static boolean pair(Context context, String server, String away, String token) {
        HttpUrl url = origin(server);
        if (url == null || (!away.isEmpty() && origin(away) == null)
                || !token.matches("[A-Za-z0-9_-]{32,128}")) return false;
        try {
            String encrypted = CalendarPassword.encrypt(token);
            if (!prefs(context).edit().clear().putString("url", url.toString()).putString("away", away)
                    .putString("token", encrypted).putString("pairing", java.util.UUID.randomUUID().toString()).commit()) return false;
        } catch (IOException | GeneralSecurityException unavailable) {
            return false;
        }
        cancel(context);
        schedule(context);
        requestOnReconnect(context);
        return true;
    }

    static String summary(Context context) {
        if (!configured(context)) return "Not paired";
        var state = prefs(context);
        return "Calendar: " + status(context.getSharedPreferences("wifi-sync", Context.MODE_PRIVATE),
                "calendar", "No snapshot verified yet") + "\n\nWalks, journal and dates: " + status(state, "catalog", "Waiting for a connection")
                + "\n\nActivity and imports: " + status(state, "records", "Waiting for a connection")
                + "\n\nPhotos and videos: " + status(state, "originals", "Waiting for unmetered Wi-Fi");
    }

    static void schedule(Context context) {
        if (!configured(context)) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        for (int id : new int[]{CATALOG, ORIGINALS, RECORDS}) {
            if (scheduler.getPendingJob(id) == null) {
                scheduler.schedule(builder(context, id).setPeriodic(TimeUnit.MINUTES.toMillis(15)).build());
            }
        }
    }

    static void requestCatalog(Context context) {
        if (!configured(context)) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null && scheduler.getPendingJob(CATALOG_NOW) == null) {
            scheduler.schedule(builder(context, CATALOG_NOW).setMinimumLatency(1000).setOverrideDeadline(8000).build());
        }
    }

    static void requestRecords(Context context) {
        if (!configured(context) || recordsLock.isLocked()) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null) scheduler.schedule(builder(context, RECORDS_NOW).setMinimumLatency(1500).setOverrideDeadline(12000).build());
    }

    static void requestOnReconnect(Context context) {
        if (!configured(context)) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        requestRecords(context);
        // A job waiting in backoff on another network should retry on this one.
        if (!catalogLock.isLocked()) {
            scheduler.schedule(builder(context, CATALOG_NOW).setMinimumLatency(1000).setOverrideDeadline(8000).build());
        }
        if (TimelineApplication.network(context) == SyncNetwork.VPN) {
            scheduler.cancel(ORIGINALS_NOW);
            prefs(context).edit().putString("originals-status", "Paused on VPN. Waiting for direct unmetered Wi-Fi").apply();
        } else if (TimelineApplication.unmeteredWifi(context) && !originalsLock.isLocked()) {
            scheduler.schedule(builder(context, ORIGINALS_NOW).setMinimumLatency(1000).setOverrideDeadline(8000).build());
        }
    }

    private static JobInfo.Builder builder(Context context, int id) {
        return new JobInfo.Builder(id, new ComponentName(context, LifeTimelineSyncJob.class))
                .setRequiredNetworkType(isOriginalsJob(id) ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(id != NOW);
    }

    private static boolean isOriginalsJob(int id) {
        return id == ORIGINALS || id == ORIGINALS_NOW;
    }

    private static void cancel(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null) for (int id : new int[]{CATALOG, ORIGINALS, NOW, CATALOG_NOW, ORIGINALS_NOW, RECORDS, RECORDS_NOW}) scheduler.cancel(id);
    }

    static void show(Activity activity) {
        if (!configured(activity)) {
            configure(activity);
            return;
        }
        new AlertDialog.Builder(activity).setTitle("Library sync")
                .setMessage(summary(activity) + "\n\nSync includes daily location logs, saved places, corrections and imported files. Camera photos and videos wait for direct unmetered Wi-Fi. Media transfers pause on VPN.")
                .setPositiveButton("Sync now", (dialog, button) -> confirmUpload(activity, () -> {}))
                .setNeutralButton("Change server", (dialog, button) -> configure(activity))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    static void confirmUpload(Activity activity, Runnable onConfirmed) {
        if (TimelineApplication.network(activity) == SyncNetwork.VPN) {
            requestOnReconnect(activity);
            onConfirmed.run();
            Toast.makeText(activity, "VPN sync requested without photos or videos", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle("Sync on the current connection?")
                .setMessage("This also uploads pending DCIM/Camera originals. Videos can use significant mobile data.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Sync", (confirm, which) -> {
                    JobScheduler scheduler = activity.getSystemService(JobScheduler.class);
                    if (scheduler != null && (scheduler.getPendingJob(NOW) != null
                            || scheduler.schedule(builder(activity, NOW).build()) == JobScheduler.RESULT_SUCCESS)) {
                        prefs(activity).edit().putString("originals-status", "Queued for the next connection").apply();
                        Toast.makeText(activity, "Library sync queued", Toast.LENGTH_SHORT).show();
                    } else Toast.makeText(activity, "Could not queue library sync", Toast.LENGTH_SHORT).show();
                    requestRecords(activity);
                    onConfirmed.run();
                }).show();
    }

    private static String status(SharedPreferences preferences, String key, String fallback) {
        String state = preferences.getString(key + "-status", fallback);
        long last = preferences.getLong(key + "-verified", 0);
        return last == 0 ? state : state + "\nLast verified: "
                + android.text.format.DateFormat.format("dd.MM.yyyy HH:mm", last);
    }

    private static void configure(Activity activity) {
        LinearLayout fields = new LinearLayout(activity);
        fields.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * activity.getResources().getDisplayMetrics().density);
        fields.setPadding(padding, 0, padding, 0);
        EditText url = new EditText(activity);
        url.setHint("https://your-pi.example.ts.net");
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        url.setText(prefs(activity).getString("url", ""));
        EditText away = new EditText(activity);
        away.setHint("Optional VPN HTTPS address");
        away.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        away.setText(prefs(activity).getString("away", ""));
        EditText token = new EditText(activity);
        token.setHint("Library sync token");
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        fields.addView(url);
        fields.addView(away);
        fields.addView(token);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Set up library sync")
                .setView(fields).setPositiveButton("Save", null).setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton("Disconnect", (whichDialog, button) -> {
                    prefs(activity).edit().clear().apply();
                    cancel(activity);
                }).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            HttpUrl endpoint = origin(url.getText().toString().strip());
            String value = token.getText().toString().strip();
            if (endpoint == null) { url.setError("Enter the HTTPS address of the sync service"); return; }
            if (!value.matches("[A-Za-z0-9_-]{32,128}")) { token.setError("Enter the Library sync token"); return; }
            String vpn = away.getText().toString().strip();
            if (!vpn.isEmpty() && origin(vpn) == null) { away.setError("Enter an HTTPS origin or leave blank"); return; }
            if (pair(activity, endpoint.toString(), vpn, value)) dialog.dismiss();
            else token.setError("Could not save this pairing");
        }));
        dialog.show();
    }

    static boolean run(Context context, int job, BooleanSupplier stopped) {
        boolean includeOriginals = isOriginalsJob(job) || job == NOW;
        boolean records = job == RECORDS || job == RECORDS_NOW;
        ReentrantLock lock = records ? recordsLock : includeOriginals ? originalsLock : catalogLock;
        SyncNetwork network = TimelineApplication.network(context);
        if (includeOriginals && !network.allowsOriginals(job == NOW)) {
            if (job == NOW) requestOnReconnect(context);
            prefs(context).edit().putString("originals-status", network == SyncNetwork.VPN
                    ? "Paused on VPN. Waiting for direct unmetered Wi-Fi" : "Waiting for unmetered Wi-Fi").apply();
            return false;
        }
        if (!lock.tryLock()) return job == NOW;
        String statusKey = records ? "records" : includeOriginals ? "originals" : "catalog";
        SharedPreferences state = prefs(context);
        String pairing = state.getString("pairing", null);
        BooleanSupplier cancelled = () -> stopped.getAsBoolean()
                || (includeOriginals && !TimelineApplication.allowUpload(job == NOW))
                || !java.util.Objects.equals(pairing, state.getString("pairing", null));
        long deadline = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(7);
        try {
            Settings settings = settings(context);
            if (settings == null || cancelled.getAsBoolean()) return false;
            state.edit().putString(statusKey + "-status", "Syncing").apply();
            JSONObject identity;
            String endpoint = includeOriginals ? "server?camera=1" : "server";
            try {
                identity = request(settings, "GET", endpoint, null);
            } catch (IOException unavailable) {
                if (settings.away() == null || unavailable instanceof Rejected || cancelled.getAsBoolean()) throw unavailable;
                settings = new Settings(settings.away(), settings.token(), settings.pairing(), null);
                identity = request(settings, "GET", endpoint, null);
            }
            String server = identity.getString("instance");
            // A pairing represents one library regardless of transport.
            synchronized (LifeTimelineSync.class) {
                if (cancelled.getAsBoolean()) return false;
                String pairedServer = state.getString("instance", null);
                if (pairedServer == null) {
                    if (!state.edit().putString("instance", server).commit()) throw new IOException("Cannot save library identity");
                } else if (!pairedServer.equals(server)) {
                    state.edit().putString(statusKey + "-status", "Unexpected desktop identity. Check pairing before syncing.").apply();
                    return false;
                }
            }
            try (SQLiteDatabase cache = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("pi-uploads.db"), null)) {
                cache.execSQL("CREATE TABLE IF NOT EXISTS verified (server TEXT, source TEXT, PRIMARY KEY(server, source))");
                cache.execSQL("CREATE TABLE IF NOT EXISTS pending_hash (source TEXT PRIMARY KEY, digest TEXT NOT NULL)");
                var conflicts = new ArrayList<String>();
                if (records) {
                    if (identity.optInt("records") < 1) {
                        state.edit().putString("records-status", "Update the desktop receiver to include activity and imports").apply();
                        return false;
                    }
                    if (!syncRecords(context, settings, server, cache, cancelled, deadline)) {
                        state.edit().putString("records-status", "More activity records queued").apply();
                        return true;
                    }
                } else if (!includeOriginals || job == NOW) {
                    boolean ownCatalog = !includeOriginals || catalogLock.tryLock();
                    if (ownCatalog) {
                        try {
                            if (!syncCatalog(context, settings, server, cache, cancelled, deadline, conflicts, identity.optBoolean("visits"))) return true;
                            if (!cancelled.getAsBoolean()) {
                                if (conflicts.isEmpty()) {
                                    state.edit().putString("catalog-status", "Up to date")
                                            .putLong("catalog-verified", System.currentTimeMillis()).apply();
                                } else {
                                    reportConflicts(state, "catalog", conflicts);
                                    conflicts.clear();
                                }
                            }
                            if (!includeOriginals) return false;
                        } finally {
                            if (includeOriginals) catalogLock.unlock();
                        }
                    }
                }
                if (includeOriginals) {
                    if (!TimelineLibrary.hasPhotoAccess(context)) {
                        state.edit().putString("originals-status", "Grant photo and video access in Library sources").apply();
                        return false;
                    }
                    var media = TimelineLibrary.syncMedia(context).media.values().stream()
                            .sorted(Comparator.comparingLong(TimelineLibrary.Media::timestamp).reversed())
                            .collect(java.util.stream.Collectors.toList());
                    JSONObject receipts = identity.optJSONObject("camera");
                    int checked = 0;
                    boolean skipped = false;
                    for (var item : media) {
                        if (cancelled.getAsBoolean()) return false;
                        if (++checked == 1 || checked % 50 == 0) {
                            state.edit().putString("originals-status", "Checking " + checked + " of " + media.size()).apply();
                        }
                        if (item.length() <= 0 || !supported(item.name())) { skipped = true; continue; }
                        Source source = new Source("media/" + item.id() + "/" + item.length(), "media",
                                item.name(), item.folder(), item.length(), item.timestamp(),
                                () -> context.getContentResolver().openInputStream(item.uri()));
                        if (verified(cache, server, source.key())) continue;
                        // The owner verified these exact file versions over USB. MediaStore
                        // can mask GPS bytes, making a second hash differ from the original.
                        JSONArray receipt = receipts == null ? null : receipts.optJSONArray(item.name());
                        if (receipt != null && receipt.optLong(0) == item.length()
                                && item.id().endsWith("-" + receipt.optLong(1))) {
                            cache.execSQL("INSERT OR REPLACE INTO verified VALUES (?, ?)", new Object[]{server, source.key()});
                            continue;
                        }
                        if (!uploadOrPreserve(settings, server, cache, source, cancelled, deadline, conflicts)) {
                            if (!cancelled.getAsBoolean()) state.edit().putString("originals-status", "More files queued").apply();
                            return true;
                        }
                    }
                    if (!conflicts.isEmpty()) {
                        reportConflicts(state, "originals", conflicts);
                        return false;
                    }
                    if (skipped) {
                        state.edit().putString("originals-status", "Finished available originals; some files have unknown size or unsupported formats")
                                .putLong("originals-verified", System.currentTimeMillis()).apply();
                        return false;
                    }
                }
            }
            if (!cancelled.getAsBoolean()) state.edit().putLong(statusKey + "-verified", System.currentTimeMillis())
                    .putString(statusKey + "-status", "Up to date").apply();
            return false;
        } catch (Rejected error) {
            if (!cancelled.getAsBoolean()) state.edit().putString(statusKey + "-status",
                    error.status == 503 ? "Desktop source unavailable; retrying" :
                    error.status == 401 ? "Pairing token rejected" : error.status == 409 ? "A server file conflicts with this recording"
                            : "Server returned HTTP " + error.status).apply();
            return error.status != 401 && error.status != 409 && !cancelled.getAsBoolean();
        } catch (IOException | JSONException | GeneralSecurityException | RuntimeException error) {
            if (!cancelled.getAsBoolean()) state.edit().putString(statusKey + "-status", "Sync interrupted; retrying").apply();
            return !cancelled.getAsBoolean();
        } finally {
            lock.unlock();
        }
    }

    private static void reportConflicts(SharedPreferences state, String key, ArrayList<String> conflicts) {
        state.edit().putString(key + "-status", conflicts.size() + " file(s) with different contents on desktop. "
                + "Both copies kept. Check " + conflicts.get(0)).apply();
    }

    private static boolean uploadOrPreserve(Settings settings, String server, SQLiteDatabase cache, Source source,
                                             BooleanSupplier cancelled, long deadline, ArrayList<String> conflicts)
            throws IOException, JSONException, GeneralSecurityException {
        try {
            return upload(settings, server, cache, source, cancelled, deadline);
        } catch (Rejected error) {
            if (error.status != 409) throw error;
            conflicts.add(source.name());
            return true;
        }
    }

    private static boolean supported(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 && name.substring(dot).toLowerCase(Locale.ROOT)
                .matches("\\.(jpg|jpeg|png|gif|webp|avif|heic|heif|dng|tif|tiff|mp4|mov|webm|m4v)");
    }

    private static boolean verified(SQLiteDatabase cache, String server, String source) {
        try (var row = cache.rawQuery("SELECT 1 FROM verified WHERE server=? AND source=?", new String[]{server, source})) {
            return row.moveToFirst();
        }
    }

    private static boolean syncCatalog(Context context, Settings settings, String server, SQLiteDatabase cache,
                                       BooleanSupplier cancelled, long deadline, ArrayList<String> conflicts, boolean supportsVisits)
            throws IOException, JSONException, GeneralSecurityException {
        TrackStore tracks = new TrackStore(context.getFilesDir());
        var walks = new ArrayList<>(tracks.list());
        for (var walk : walks) {
            String name = walk.file().getName();
            Source source = new Source("walk/" + name + "/" + walk.modifiedMillis() + "/" + walk.bytes(),
                    "walk", name, "", walk.bytes(), walk.startMillis(), () -> Files.newInputStream(walk.file().toPath()));
            if (!verified(cache, server, source.key()) && !uploadOrPreserve(settings, server, cache, source, cancelled, deadline, conflicts)) return false;
            File visits = new File(walk.file().getParentFile(), name + SessionFiles.SUFFIX);
            if (supportsVisits && !conflicts.contains(name) && visits.isFile()) {
                Source extra = new Source("visits/" + name + "/" + visits.lastModified() + "/" + visits.length(),
                        "visits", visits.getName(), "", visits.length(), 0, () -> Files.newInputStream(visits.toPath()));
                if (!verified(cache, server, extra.key())
                        && !uploadOrPreserve(settings, server, cache, extra, cancelled, deadline, conflicts)) return false;
            }
        }
        JSONArray outings = new JSONArray();
        for (var outing : tracks.history(walks, new HashMap<>(), TimelineLibrary.manualWalkGroups(context))) {
            if (outing.parts().size() < 2 || outing.parts().stream().anyMatch(walk -> conflicts.contains(walk.file().getName()))) continue;
            JSONArray parts = new JSONArray();
            outing.parts().stream().sorted(Comparator.comparingLong(TrackStore.Walk::startMillis))
                    .forEach(walk -> parts.put(walk.file().getName()));
            outings.put(parts);
        }
        JSONObject catalog = new JSONObject().put("outings", outings);
        if (TimelineApplication.unmeteredWifi(context) && TimelineLibrary.hasPhotoAccess(context)) {
            var days = new TreeSet<String>();
            for (var item : TimelineLibrary.syncMedia(context).media.values()) {
                if (item.countsForPhotoStreak()) days.add(Instant.ofEpochMilli(item.timestamp())
                        .atZone(ZoneId.systemDefault()).toLocalDate().toString());
            }
            catalog.put("days", new JSONArray(days));
        }
        if (cancelled.getAsBoolean()) return false;
        request(settings, "PUT", "catalog", json(catalog));
        File directory = context.getExternalFilesDir(null);
        if (directory == null) throw new IOException("Phone storage unavailable");
        if (!cancelled.getAsBoolean()) {
            downloadMirror(settings, context, directory.toPath(), cancelled);
            if (TimelineApplication.unmeteredWifi(context)) {
                JSONObject days = request(settings, "GET", "photo-days", null);
                if (days.optJSONArray("days") == null) throw new IOException("Missing desktop dates");
                Path copy = directory.toPath().resolve("desktop-photo-days.json");
                byte[] contents = days.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (!Files.isRegularFile(copy) || Files.size(copy) != contents.length
                        || !Arrays.equals(contents, Files.readAllBytes(copy))) {
                    store(copy, new ByteArrayInputStream(contents), CHUNK, null, cancelled);
                }
            }
        }
        return !cancelled.getAsBoolean();
    }

    // Send only named library sources, never credentials, app databases or
    // the downloaded desktop mirror. Snapshot mutable files before hashing so
    // the recorder can continue appending while a transfer is in progress.
    private static boolean syncRecords(Context context, Settings settings, String server, SQLiteDatabase cache,
                                       BooleanSupplier cancelled, long deadline)
            throws IOException, JSONException, GeneralSecurityException {
        var rules = new JSONObject();
        for (var entry : context.getSharedPreferences("movement_rules", Context.MODE_PRIVATE).getAll().entrySet()) {
            String key = entry.getKey();
            if (key.equals("places") || key.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                rules.put(key, new JSONArray((String) entry.getValue()));
            }
        }
        byte[] metadata = new JSONObject().put("rules", rules)
                .put("walkGroups", new JSONObject(TimelineLibrary.manualWalkGroups(context)))
                .toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (!sendRecord(settings, server, cache, "movement.json", metadata, cancelled, deadline)) return false;

        File root = context.getFilesDir();
        var files = new ArrayList<File>();
        files.add(new File(root, "journal.txt"));
        files.add(new File(root, "transport-starts"));
        File routes = new File(root, "routes");
        if (routes.isDirectory()) {
            File[] imports = routes.listFiles(file -> file.isFile() && TrackFiles.supported(file.getName()));
            if (imports == null) throw new IOException("Cannot list imported walks");
            files.addAll(Arrays.asList(imports));
        }
        for (String date : new DayLog(root).dates()) files.add(new File(root, "location-days/" + date + ".csv"));
        for (File file : files) {
            if (cancelled.getAsBoolean() || android.os.SystemClock.elapsedRealtime() >= deadline) return false;
            if (!file.isFile() || file.length() == 0) continue;
            long modified = file.lastModified();
            String version = "file/" + file.getParentFile().getName() + "/" + file.getName()
                    + "/" + file.length() + "/" + modified;
            if (verified(cache, server, version)) continue;
            byte[] data = Files.readAllBytes(file.toPath());
            if (!sendRecord(settings, server, cache, file.getName(), data, cancelled, deadline)) return false;
            if (data.length == file.length() && modified == file.lastModified()) {
                cache.execSQL("INSERT OR REPLACE INTO verified VALUES (?, ?)", new Object[]{server, version});
            }
        }
        return true;
    }

    private static boolean sendRecord(Settings settings, String server, SQLiteDatabase cache,
                                      String name, byte[] data, BooleanSupplier cancelled, long deadline)
            throws IOException, JSONException, GeneralSecurityException {
        if (data.length == 0) return true;
        String key = "record/" + name + "/" + hex(MessageDigest.getInstance("SHA-256").digest(data));
        Source source = new Source(key, "record", name, "", data.length, 0, () -> new ByteArrayInputStream(data));
        return verified(cache, server, key) || upload(settings, server, cache, source, cancelled, deadline);
    }

    private static boolean upload(Settings settings, String server, SQLiteDatabase cache, Source source,
                                  BooleanSupplier cancelled, long deadline)
            throws IOException, JSONException, GeneralSecurityException {
        if (cancelled.getAsBoolean() || android.os.SystemClock.elapsedRealtime() >= deadline) return false;
        String digest;
        try (var row = cache.rawQuery("SELECT digest FROM pending_hash WHERE source=?", new String[]{source.key()})) {
            digest = row.moveToFirst() ? row.getString(0) : null;
        }
        if (digest == null) {
            MessageDigest checksum = MessageDigest.getInstance("SHA-256");
            long count = 0;
            try (InputStream input = open(source)) {
                byte[] data = new byte[128 * 1024];
                for (int n; (n = input.read(data)) != -1;) {
                    if (cancelled.getAsBoolean()) return false;
                    checksum.update(data, 0, n);
                    count += n;
                }
            }
            if (count != source.size()) throw new IOException("Source changed during hashing");
            digest = hex(checksum.digest());
            cache.execSQL("INSERT OR REPLACE INTO pending_hash VALUES (?, ?)", new Object[]{source.key(), digest});
        }
        String resource = "blobs/" + digest;
        JSONObject metadata = new JSONObject().put("name", source.name()).put("kind", source.kind())
                .put("album", source.album()).put("size", source.size()).put("captured", source.captured());
        JSONObject progress;
        try {
            progress = request(settings, "POST", resource, json(metadata));
        } catch (Rejected error) {
            if (error.status == 422) cache.delete("pending_hash", "source=?", new String[]{source.key()});
            throw error;
        }
        if (!progress.getBoolean("complete")) {
            long offset = progress.getLong("offset");
            if (offset < 0 || offset >= source.size()) throw new IOException("Invalid upload offset");
            try (InputStream input = open(source)) {
                skip(input, offset);
                byte[] buffer = new byte[CHUNK];
                while (offset < source.size()) {
                    if (cancelled.getAsBoolean() || android.os.SystemClock.elapsedRealtime() >= deadline) return false;
                    int length = (int) Math.min(CHUNK, source.size() - offset);
                    if (read(input, buffer, length) != length) throw new IOException("Source changed during upload");
                    if (cancelled.getAsBoolean()) return false;
                    byte[] data = length == CHUNK ? buffer : Arrays.copyOf(buffer, length);
                    try {
                        progress = request(settings, "PUT", resource + "?offset=" + offset, RequestBody.create(data, BINARY));
                    } catch (Rejected error) {
                        if (error.status == 422) cache.delete("pending_hash", "source=?", new String[]{source.key()});
                        throw error;
                    }
                    long committed = progress.getLong("offset");
                    if (committed != offset + length) return false;
                    offset = committed;
                }
            }
        }
        if (!progress.getBoolean("complete") || progress.getLong("offset") != source.size()) return false;
        cache.execSQL("INSERT OR REPLACE INTO verified VALUES (?, ?)", new Object[]{server, source.key()});
        cache.delete("pending_hash", "source=?", new String[]{source.key()});
        return true;
    }

    private static int read(InputStream input, byte[] buffer, int limit) throws IOException {
        int position = 0;
        while (position < limit) {
            int length = input.read(buffer, position, limit - position);
            if (length < 0) break;
            position += length;
        }
        return position;
    }

    private static void skip(InputStream input, long bytes) throws IOException {
        while (bytes > 0) {
            long length = input.skip(bytes);
            if (length == 0) {
                if (input.read() < 0) throw new IOException("Source ended before the saved upload offset");
                length = 1;
            }
            bytes -= length;
        }
    }

    private static InputStream open(Source source) throws IOException {
        InputStream input = source.open().open();
        if (input == null) throw new IOException("Source unavailable");
        return input;
    }

    private static RequestBody json(JSONObject object) { return RequestBody.create(object.toString(), JSON); }

    private static Request.Builder requestBuilder(Settings settings, String path) {
        HttpUrl url = settings.url().resolve("v1/" + path);
        if (url == null) throw new IllegalArgumentException("Invalid sync path");
        return new Request.Builder().url(url).header("Authorization", "Bearer " + settings.token());
    }

    private static JSONObject request(Settings settings, String method, String path, RequestBody body)
            throws IOException, JSONException {
        try (Response response = HTTP.newCall(requestBuilder(settings, path).method(method, body).build()).execute()) {
            if (!response.isSuccessful()) throw new Rejected(response.code());
            var input = response.body();
            if (input == null) throw new IOException("Empty server response");
            if (input.source().request(CHUNK + 1L)) throw new IOException("Server response too large");
            return new JSONObject(input.source().readUtf8());
        }
    }

    private static void downloadMirror(Settings settings, Context context, Path directory, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        var state = prefs(context);
        Path path = directory.resolve("desktop-library.zip");
        Request.Builder request = requestBuilder(settings, "mirror");
        String previous = state.getString("mirror-etag", "");
        if (Files.isRegularFile(path) && !previous.isEmpty()
                && Files.getLastModifiedTime(path).toMillis() == state.getLong("mirror-time", -1)) request.header("If-None-Match", previous);
        try (Response response = HTTP.newCall(request.build()).execute()) {
            if (response.code() == 304) return;
            if (!response.isSuccessful()) throw new Rejected(response.code());
            String etag = response.header("ETag", "");
            var body = response.body();
            if (!etag.matches("\"[a-f0-9]{64}\"") || body == null) throw new IOException("Invalid mirror checksum");
            store(path, body.byteStream(), MIRROR_LIMIT, etag.substring(1, etag.length() - 1), cancelled);
            if (!cancelled.getAsBoolean()) state.edit().putString("mirror-etag", etag)
                    .putLong("mirror-time", Files.getLastModifiedTime(path).toMillis()).apply();
        }
    }

    private static void store(Path path, InputStream input, long limit, String expected, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        Path staging = Files.createTempFile(path.getParent(), ".pi-sync-", ".part");
        try (InputStream source = input) {
            MessageDigest checksum = MessageDigest.getInstance("SHA-256");
            long count = 0;
            try (var target = Files.newOutputStream(staging)) {
                byte[] bytes = new byte[128 * 1024];
                for (int n; (n = source.read(bytes)) != -1;) {
                    if (cancelled.getAsBoolean()) return;
                    count += n;
                    if (count > limit) throw new IOException("Server response too large");
                    checksum.update(bytes, 0, n);
                    target.write(bytes, 0, n);
                }
            }
            if (expected != null && !expected.equals(hex(checksum.digest()))) throw new IOException("Mirror checksum mismatch");
            WalkMigration.makeUsbReadable(staging);
            if (!cancelled.getAsBoolean()) Files.move(staging, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(staging); }
    }

    private static String hex(byte[] value) {
        final char[] chars = "0123456789abcdef".toCharArray();
        char[] result = new char[value.length * 2];
        for (int i = 0; i < value.length; i++) {
            result[i * 2] = chars[(value[i] & 255) >>> 4];
            result[i * 2 + 1] = chars[value[i] & 15];
        }
        return new String(result);
    }
}
