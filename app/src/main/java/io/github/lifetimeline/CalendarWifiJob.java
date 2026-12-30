package io.github.lifetimeline;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;
import java.io.IOException;

// Use the same origin, IndexedDB and conflict handling as the interactive calendar.
// The activity takes ownership before opening its own WebView.
public final class CalendarWifiJob extends JobService {
    private static final int ID = 8406;
    private static CalendarWifiJob running;
    private static MainActivity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CalendarConnection connection = new CalendarConnection();
    private WebView web;
    private JobParameters job;

    static void record(Context context, boolean success) {
        var state = context.getSharedPreferences("wifi-sync", MODE_PRIVATE).edit();
        if (success) state.putLong("calendar-verified", System.currentTimeMillis());
        state.putString("calendar-status", success ? "Saved" : "Sync incomplete").apply();
    }

    static void opened(MainActivity owner) {
        activity = owner;
        if (running != null) running.finish(false);
    }

    static void closed(MainActivity owner) {
        if (activity == owner) activity = null;
    }

    static void request(Context context) {
        if (activity != null) {
            activity.reconnectCalendar();
            return;
        }
        var scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null && running == null) {
            scheduler.schedule(new JobInfo.Builder(ID, new ComponentName(context, CalendarWifiJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(1500).setOverrideDeadline(8000).build());
        }
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        if (activity != null) {
            activity.reconnectCalendar();
            return false;
        }
        var account = new CalendarAccountStore(this).load();
        if (account == null) return false;
        job = parameters;
        running = this;
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (MainActivity.own(request.getUrl())) {
                    try {
                        var response = MainActivity.calendarAsset(CalendarWifiJob.this, request.getUrl().getPath());
                        if (response != null) return response;
                    } catch (IOException ignored) { }
                }
                return MainActivity.missing();
            }
        });
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface public String savedCalendarAccount() {
                return account.publicDetails().toString();
            }

            @JavascriptInterface public boolean forgetCalendarAccount() { return false; }

            @JavascriptInterface public void calendarRequest(String id, String server, String path,
                    String method, String headers, String body) {
                connection.request(server, path, method, headers, body, account, result -> main.post(() -> {
                    if (job == parameters) web.evaluateJavascript("window.completeCalendarRequest?.("
                            + JSONObject.quote(id) + "," + result + ")", null);
                }));
            }

            @JavascriptInterface public void snapshotFinished(boolean success) {
                main.post(() -> {
                    if (job != parameters) return;
                    record(CalendarWifiJob.this, success);
                    finish(!success);
                });
            }
        }, "AndroidTimeline");
        main.postDelayed(() -> finish(true), 110_000);
        web.loadUrl(MainActivity.HOME + "calendar/?wifi-sync");
        return true;
    }

    private void finish(boolean retry) {
        var active = job;
        release();
        if (active != null) jobFinished(active, retry);
    }

    private void release() {
        job = null;
        if (running == this) running = null;
        main.removeCallbacksAndMessages(null);
        connection.cancel();
        if (web != null) {
            web.removeJavascriptInterface("AndroidTimeline");
            web.destroy();
            web = null;
        }
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        release();
        return true;
    }

    @Override public void onDestroy() {
        release();
        super.onDestroy();
    }
}
