package io.github.lifetimeline;

import okhttp3.Call;
import okhttp3.CertificatePinner;
import okhttp3.Callback;
import okhttp3.Credentials;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class CalendarConnection {
    static final int EXPORT_LIMIT = 10 * 1024 * 1024;
    private static final Set<String> METHODS = Set.of(
            "GET", "PROPFIND", "REPORT", "PROPPATCH", "MKCALENDAR", "PUT", "DELETE");
    private static final Set<String> HEADERS = Set.of("depth", "if-match", "if-none-match");

    // Both endpoints proxy the same RustiCal instance. Keep the saved origin
    // stable so offline drafts and history stay attached to the same account.
    private static final String DESKTOP = "christiansdesktop.taila63aa6.ts.net";
    private static final String HOME = "192.168.178.59";
    private final OkHttpClient client = new OkHttpClient.Builder()
            // A different Wi-Fi network could reuse the same private address.
            .certificatePinner(new CertificatePinner.Builder()
                    .add(HOME, "sha256/V84X9DVVCVe6EowCiof2hfmEwYz2TM53zZ9WYHjAXIQ=")
                    .build())
            .addInterceptor(chain -> {
                Request request = chain.request();
                HttpUrl url = request.url();
                try {
                    return chain.proceed(request);
                } catch (java.net.UnknownHostException | java.net.ConnectException failure) {
                    // Only retry failures before sending the request. Never replay
                    // a write after an ambiguous response or a TLS failure.
                    if (!DESKTOP.equals(url.host()) || url.port() != 443 || chain.call().isCanceled()) {
                        throw failure;
                    }
                    HttpUrl local = url.newBuilder().host(HOME).port(8443).build();
                    return chain.withConnectTimeout(3, TimeUnit.SECONDS)
                            .proceed(request.newBuilder().url(local).build());
                }
            })
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(60, TimeUnit.SECONDS)
            .build();

    void request(String server, String path, String method, String headers, String body,
                 CalendarAccountStore.Account saved, Consumer<JSONObject> complete) {
        try {
            HttpUrl origin = HttpUrl.get(server);
            HttpUrl url = origin.resolve(path);
            if (!origin.isHttps() || !origin.encodedUsername().isEmpty() || !origin.encodedPassword().isEmpty()
                    || !origin.encodedPath().equals("/") || origin.query() != null || origin.fragment() != null
                    || url == null || !url.scheme().equals(origin.scheme()) || !url.host().equals(origin.host())
                    || url.port() != origin.port() || url.fragment() != null
                    || !allowed(url.encodedPath(), method)) {
                throw new IllegalArgumentException();
            }
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            if (data.length > EXPORT_LIMIT) {
                complete.accept(error("Calendar request is too large."));
                return;
            }
            JSONObject fields = new JSONObject(headers);
            String authorization = fields.optString("authorization");
            if (authorization.isEmpty()) {
                if (saved == null || !saved.server().equals(server)) {
                    complete.accept(error("Sign in to RustiCal to continue."));
                    return;
                }
                authorization = Credentials.basic(saved.username(), saved.token(), StandardCharsets.UTF_8);
            }
            Request.Builder request = new Request.Builder().url(url).header("Authorization", authorization);
            for (String name : HEADERS) {
                if (fields.has(name)) request.header(name, fields.getString(name));
            }
            MediaType contentType = MediaType.parse(fields.optString("content-type"));
            RequestBody payload = method.equals("GET") || method.equals("DELETE")
                    ? null : RequestBody.create(data, contentType);
            client.newCall(request.method(method, payload).build()).enqueue(new Callback() {
                @Override public void onFailure(Call call, IOException exception) {
                    String reason = exception instanceof javax.net.ssl.SSLException ? "HTTPS verification failed"
                            : exception instanceof java.net.UnknownHostException ? "Server name not found"
                            : exception instanceof java.io.InterruptedIOException ? "Connection timed out"
                            : "Connection failed";
                    complete.accept(TimelineLibrary.object("unavailable", !call.isCanceled(),
                            "error", reason + " for " + origin.host() + ":" + origin.port() + "."));
                }

                @Override public void onResponse(Call call, Response response) {
                    try (response) {
                        var source = response.body() == null ? null : response.body().source();
                        if (source != null && source.request(EXPORT_LIMIT + 1L)) {
                            complete.accept(error("Calendar response is too large. Try a smaller date range."));
                            return;
                        }
                        JSONObject headers = TimelineLibrary.object("etag", response.header("ETag"));
                        complete.accept(TimelineLibrary.object("status", response.code(), "headers", headers,
                                "body", source == null ? "" : source.readUtf8()));
                    } catch (IOException exception) {
                        complete.accept(TimelineLibrary.object("unavailable", !call.isCanceled(),
                                "error", "Could not read the calendar response."));
                    }
                }
            });
        } catch (IllegalArgumentException | JSONException invalid) {
            complete.accept(error("Invalid RustiCal address or request."));
        }
    }

    private static boolean allowed(String path, String method) {
        return path.startsWith("/caldav/") && METHODS.contains(method)
                || path.equals("/api/desktop-timer") && method.equals("POST");
    }

    void cancel() {
        client.dispatcher().cancelAll();
    }

    private static JSONObject error(String message) {
        return TimelineLibrary.object("error", message);
    }
}
