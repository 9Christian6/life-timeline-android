package io.github.lifetimeline;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Objects;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String HOME = "https://" + HOST + "/";
    private static final String CSP = "default-src 'self'; img-src 'self' data: https://tile.openstreetmap.org; "
            + "frame-src 'none'; frame-ancestors 'none'; object-src 'none'; form-action 'none'; base-uri 'none'";
    private static final long IMPORT_LIMIT = 16L * 1024 * 1024;
    private static final int PHOTOS = 1, JOURNAL = 2, WALKS = 3, SAVE = 4;
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");
    private static final Map<String, String> ASSETS = Map.of(
            "/", "text/html", "/style.css", "text/css", "/app.js", "text/javascript",
            "/vendor/leaflet/leaflet.css", "text/css", "/vendor/leaflet/leaflet.js", "text/javascript");
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile TimelineLibrary library;
    private WebView web;
    private Path journal;
    private Path walks;
    private Path desktop;
    private FileTime desktopVersion;
    private final Handler updates = new Handler(Looper.getMainLooper());
    private final Runnable checkDesktop = new Runnable() {
        @Override public void run() {
            FileTime current = mirrorVersion();
            if (!Objects.equals(current, desktopVersion)) {
                desktopVersion = current;
                refresh();
            }
            updates.postDelayed(this, 3000);
        }
    };
    private Download pendingDownload;

    record Download(String name, String mime, Uri uri, TimelineLibrary.Walk walk) {}

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        journal = getFilesDir().toPath().resolve("journal.txt");
        walks = getFilesDir().toPath().resolve("routes");
        var external = getExternalFilesDir(null);
        desktop = external == null ? null : external.toPath().resolve("desktop-library.zip");
        desktopVersion = mirrorVersion();
        web = new WebView(this);
        web.setBackgroundColor(0xfffcfaf6);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.addJavascriptInterface(new TimelineBridge(), "AndroidTimeline");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (own(uri)) {
                    try {
                        return local(request);
                    } catch (IOException | RuntimeException error) {
                        return reply(404, "Not Found", "text/plain", Map.of(), null);
                    }
                }
                if ("https".equals(uri.getScheme()) && "tile.openstreetmap.org".equals(uri.getHost())) return null;
                return reply(403, "Forbidden", "text/plain", Map.of(), null);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (own(uri)) return false;
                if (request.isForMainFrame() && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (ActivityNotFoundException ignored) {
                        toast("No browser is available.");
                    }
                }
                return true;
            }
        });
        setContentView(web);
        refresh();
        web.loadUrl(HOME);
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("""
                (() => {
                  const panel = document.querySelector('dialog[open]');
                  if (panel) { panel.close(); return true; }
                  return false;
                })()
                """, handled -> {
            if (!"true".equals(handled)) {
                if (web.canGoBack()) web.goBack();
                else super.onBackPressed();
            }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        updates.post(checkDesktop);
    }

    @Override protected void onPause() {
        updates.removeCallbacks(checkDesktop);
        super.onPause();
    }

    private FileTime mirrorVersion() {
        if (desktop == null) return null;
        try {
            return Files.getLastModifiedTime(desktop);
        } catch (IOException error) {
            return null;
        }
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        web.removeJavascriptInterface("AndroidTimeline");
        web.destroy();
        super.onDestroy();
    }

    private static boolean own(Uri uri) {
        return "https".equals(uri.getScheme()) && HOST.equals(uri.getHost()) && uri.getPort() == -1;
    }

    private void refresh() {
        worker.execute(this::scan);
    }

    private void scan() {
        library = TimelineLibrary.scan(this, journal, walks, desktop);
        runOnUiThread(() -> {
            if (!isDestroyed()) web.evaluateJavascript("window.refreshTimeline?.()", null);
        });
    }

    public final class TimelineBridge {
        @JavascriptInterface public void sources() {
            runOnUiThread(MainActivity.this::sources);
        }

        @JavascriptInterface public void playVideo(String id) {
            runOnUiThread(() -> {
                TimelineLibrary snapshot = library;
                var media = snapshot == null ? null : snapshot.media.get(id);
                if (media == null || !media.video()) return;
                startActivity(new Intent(MainActivity.this, VideoPlayerActivity.class)
                        .setDataAndType(media.uri(), media.mime())
                        .putExtra(Intent.EXTRA_TITLE, media.name()));
            });
        }

        @JavascriptInterface public void download(String url) {
            runOnUiThread(() -> prepareDownload(Uri.parse(url)));
        }

        @JavascriptInterface public void theme(String background, boolean dark) {
            runOnUiThread(() -> {
                if (!background.matches("#[0-9a-fA-F]{6}")) return;
                int color = android.graphics.Color.parseColor(background);
                getWindow().setStatusBarColor(color);
                getWindow().setNavigationBarColor(color);
                int bars = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                var controller = getWindow().getInsetsController();
                if (controller != null) controller.setSystemBarsAppearance(dark ? 0 : bars, bars);
            });
        }
    }

    private void sources() {
        String[] actions = {"Choose photo access", "Import journal", "Import walk files", "Refresh library"};
        new AlertDialog.Builder(this).setTitle("Library sources").setItems(actions, (dialog, selected) -> {
            switch (selected) {
                case 0 -> requestPhotos();
                case 1 -> choose(JOURNAL, "text/plain", false);
                case 2 -> choose(WALKS, "*/*", true);
                case 3 -> refresh();
            }
        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void requestPhotos() {
        var permissions = new ArrayList<String>();
        if (Build.VERSION.SDK_INT >= 33) {
            permissions.add(Manifest.permission.READ_MEDIA_IMAGES);
            permissions.add(Manifest.permission.READ_MEDIA_VIDEO);
            if (Build.VERSION.SDK_INT >= 34) permissions.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        } else {
            permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        requestPermissions(permissions.toArray(String[]::new), PHOTOS);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == PHOTOS) refresh();
    }

    private void choose(int code, String mime, boolean multiple) {
        var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(mime)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        startActivityForResult(intent, code);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == SAVE) {
            Download download = pendingDownload;
            pendingDownload = null;
            if (download != null && result == RESULT_OK && data != null && data.getData() != null) {
                worker.execute(() -> save(download, data.getData()));
            }
            return;
        }
        if (result != RESULT_OK || data == null || (code != JOURNAL && code != WALKS)) return;
        ArrayList<Uri> selected = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                selected.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            selected.add(data.getData());
        }
        worker.execute(() -> importFiles(code, selected));
    }

    private void importFiles(int code, ArrayList<Uri> selected) {
        int imported = 0;
        for (Uri uri : selected) {
            try {
                if (code == JOURNAL) {
                    copyImport(uri, journal);
                } else {
                    String name = displayName(uri);
                    if (name == null || name.contains("/") || name.contains("\\") || !TrackFiles.supported(name)) continue;
                    Files.createDirectories(walks);
                    copyImport(uri, walks.resolve(name));
                }
                imported++;
            } catch (IOException | RuntimeException ignored) {
                // A failed copy leaves the previous import intact.
            }
        }
        toast(imported == 0 ? "No files were imported." : imported + (imported == 1 ? " file imported." : " files imported."));
        if (imported != 0) scan();
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() ? cursor.getString(0) : null;
        }
    }

    private void copyImport(Uri uri, Path destination) throws IOException {
        Path staging = Files.createTempFile(destination.getParent(), ".import-", ".tmp");
        try (InputStream source = getContentResolver().openInputStream(uri);
             var output = Files.newOutputStream(staging)) {
            if (source == null) throw new FileNotFoundException();
            byte[] buffer = new byte[16384];
            long total = 0;
            for (int size; (size = source.read(buffer)) != -1; ) {
                total += size;
                if (total > IMPORT_LIMIT) throw new IOException("Import too large");
                output.write(buffer, 0, size);
            }
        } catch (IOException | RuntimeException error) {
            Files.deleteIfExists(staging);
            throw error;
        }
        try {
            Files.move(staging, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private void prepareDownload(Uri url) {
        if (!own(url) || library == null) return;
        String path = url.getPath();
        if (path == null) return;
        Download file = null;
        if (path.startsWith("/media/")) {
            var media = library.media.get(url.getLastPathSegment());
            if (media != null) file = new Download(media.name(), media.mime(), media.uri(), null);
        } else if (path.startsWith("/route-file/")) {
            var route = library.walks.get(url.getLastPathSegment());
            if (route != null) file = new Download(route.filename(),
                    "application/octet-stream", null, route);
        }
        if (file == null) return;
        pendingDownload = file;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType(file.mime()).addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, file.name()), SAVE);
    }

    private void save(Download file, Uri destination) {
        try (var source = file.walk() == null ? getContentResolver().openInputStream(file.uri()) : file.walk().open();
             var target = getContentResolver().openOutputStream(destination)) {
            if (source == null || target == null) throw new FileNotFoundException();
            source.transferTo(target);
            toast("File saved.");
        } catch (IOException | RuntimeException error) {
            toast("Could not save the file.");
        }
    }

    private void toast(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show());
    }

    private WebResourceResponse local(WebResourceRequest request) throws IOException {
        String path = request.getUrl().getPath();
        if (path == null) return missing();
        String type = ASSETS.get(path);
        if (type != null) {
            String name = path.equals("/") ? "index.html" : path.substring(1);
            return reply(200, "OK", type, Map.of(), getAssets().open("web/" + name));
        }

        TimelineLibrary snapshot = library;
        if (snapshot == null) {
            return path.equals("/api/summary") ? json(TimelineLibrary.object("loading", true)) : missing();
        }
        String id = request.getUrl().getLastPathSegment();
        if (path.equals("/api/summary")) return json(snapshot.summary());
        if (path.startsWith("/api/day/")) return json(snapshot.day(id));
        if (path.startsWith("/api/route/")) {
            var route = snapshot.walks.get(id);
            return route == null ? missing() : json(route.json());
        }
        if (path.startsWith("/route-file/")) {
            var route = snapshot.walks.get(id);
            return route == null ? missing() : reply(200, "OK", "application/octet-stream", Map.of(), route.open());
        }

        var media = snapshot.media.get(id);
        if (media == null) return missing();
        if (path.startsWith("/media/")) return media(request, media);
        if (path.startsWith("/thumb/") || path.startsWith("/preview/")) {
            int size = path.startsWith("/thumb/") ? 440 : 1600;
            byte[] bytes = TimelineLibrary.thumbnail(getContentResolver(), media, size);
            return reply(200, "OK", "image/jpeg", Map.of(), new ByteArrayInputStream(bytes));
        }
        return missing();
    }

    private WebResourceResponse media(WebResourceRequest request, TimelineLibrary.Media media) throws IOException {
        String range = request.getRequestHeaders().entrySet().stream()
                .filter(header -> header.getKey().equalsIgnoreCase("range"))
                .map(Map.Entry::getValue).findFirst().orElse("");
        boolean partial = !range.isEmpty() && media.length() > 0;
        long start = 0, end = media.length() - 1;
        Map<String, String> headers = new HashMap<>();
        if (media.length() > 0) headers.put("Accept-Ranges", "bytes");
        if (partial) {
            var parts = RANGE.matcher(range);
            if (!parts.matches() || (parts.group(1).isEmpty() && parts.group(2).isEmpty())) {
                return unsatisfiable(media.length());
            }
            if (parts.group(1).isEmpty()) {
                start = Math.max(0, media.length() - Long.parseLong(parts.group(2)));
            } else {
                start = Long.parseLong(parts.group(1));
                if (!parts.group(2).isEmpty()) end = Math.min(end, Long.parseLong(parts.group(2)));
            }
            if (start > end) return unsatisfiable(media.length());
            headers.put("Content-Range", "bytes " + start + "-" + end + "/" + media.length());
        }
        if (media.length() > 0) headers.put("Content-Length", Long.toString(end - start + 1));
        String mime = media.converted() ? "application/octet-stream" : media.mime();
        if (request.getMethod().equals("HEAD")) return reply(partial ? 206 : 200,
                partial ? "Partial Content" : "OK", mime, headers, null);
        InputStream input = getContentResolver().openInputStream(media.uri());
        if (input == null) throw new FileNotFoundException();
        try {
            for (long remaining = start; remaining > 0; ) {
                long skipped = input.skip(remaining);
                if (skipped > 0) remaining -= skipped;
                else if (input.read() == -1) throw new IOException("Invalid media offset");
                else remaining--;
            }
        } catch (IOException error) {
            input.close();
            throw error;
        }
        return reply(partial ? 206 : 200, partial ? "Partial Content" : "OK", mime, headers,
                partial ? new LimitedStream(input, end - start + 1) : input);
    }

    private static WebResourceResponse unsatisfiable(long length) {
        return reply(416, "Range Not Satisfiable", "text/plain", Map.of("Content-Range", "bytes */" + length), null);
    }

    private static final class LimitedStream extends FilterInputStream {
        private long remaining;

        LimitedStream(InputStream input, long remaining) {
            super(input);
            this.remaining = remaining;
        }

        @Override public int read() throws IOException {
            if (remaining == 0) return -1;
            int value = super.read();
            if (value != -1) remaining--;
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining == 0) return -1;
            int count = super.read(buffer, offset, (int) Math.min(length, remaining));
            if (count > 0) remaining -= count;
            return count;
        }
    }

    private static WebResourceResponse json(org.json.JSONObject json) {
        if (json == null) return missing();
        return reply(200, "OK", "application/json", Map.of(),
                new ByteArrayInputStream(json.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static WebResourceResponse missing() {
        return reply(404, "Not Found", "text/plain", Map.of(), null);
    }

    private static WebResourceResponse reply(int code, String reason, String mime, Map<String, String> extra, InputStream body) {
        Map<String, String> headers = new HashMap<>(extra);
        headers.put("Content-Security-Policy", CSP);
        headers.put("Cache-Control", "no-store");
        headers.put("Referrer-Policy", "no-referrer");
        headers.put("X-Content-Type-Options", "nosniff");
        String charset = mime.startsWith("text/") || mime.equals("application/json") ? "UTF-8" : null;
        return new WebResourceResponse(mime, charset, code, reason, headers,
                body == null ? new ByteArrayInputStream(new byte[0]) : body);
    }
}
