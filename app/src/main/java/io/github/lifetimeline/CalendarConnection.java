package io.github.lifetimeline;

import okhttp3.Call;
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

    private final OkHttpClient client = new OkHttpClient.Builder()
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
                    complete.accept(TimelineLibrary.object("unavailable", !call.isCanceled(),
                            "error", "Could not reach RustiCal. Check the HTTPS address and connection."));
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
