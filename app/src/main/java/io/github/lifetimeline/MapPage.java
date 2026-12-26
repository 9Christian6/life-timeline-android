package io.github.lifetimeline;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.webkit.*;
import android.widget.Toast;
import java.io.IOException;

final class MapPage {
    static final String MAP_ORIGIN = "https://appassets.androidplatform.net";
    private static final String MAP_PATH = "/map/";
    static final String WALK = MAP_ORIGIN + MAP_PATH + "index.html";

    static WebView create(Activity activity, String page, Runnable loaded) {
        WebView view = new WebView(activity);
        view.getSettings().setJavaScriptEnabled(true);
        view.getSettings().setAllowFileAccess(false);
        view.getSettings().setAllowContentAccess(false);
        view.getSettings().setUserAgentString(
                view.getSettings().getUserAgentString() + " LifeTimeline/1.6 (io.github.lifetimeline)");
        view.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView webView, WebResourceRequest request) {
                Uri url = request.getUrl();
                String path = url.getPath();
                if (!"https".equals(url.getScheme()) || !"appassets.androidplatform.net".equals(url.getHost())
                        || path == null || !path.startsWith(MAP_PATH)) return null;

                String name = path.substring(MAP_PATH.length());
                String type = switch (name) {
                    case "index.html", "daily.html" -> "text/html";
                    case "leaflet.js", "walk-map.js", "daily.js" -> "text/javascript";
                    case "leaflet.css" -> "text/css";
                    default -> null;
                };
                if (type != null) {
                    try {
                        return new WebResourceResponse(type, "UTF-8", activity.getAssets().open(name.startsWith("leaflet.") ? "web/vendor/leaflet/" + name : "map/" + name));
                    } catch (IOException ignored) {
                        // Return an HTTP-style error for missing bundled assets.
                    }
                }
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                        java.util.Map.of(), null);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView webView, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (request.hasGesture() && "https".equals(url.getScheme())
                        && "www.openstreetmap.org".equals(url.getHost())) {
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW, url));
                    } catch (android.content.ActivityNotFoundException ignored) {
                        Toast.makeText(activity, activity.getString(R.string.no_browser), Toast.LENGTH_SHORT).show();
                    }
                }
                return true;
            }

            @Override public void onPageFinished(WebView webView, String url) {
                if (!page.equals(url)) return;
                loaded.run();
            }
        });
        view.loadUrl(page);
        return view;
    }

}
