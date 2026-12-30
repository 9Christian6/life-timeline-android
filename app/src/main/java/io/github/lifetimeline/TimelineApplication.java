package io.github.lifetimeline;

import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import java.util.HashSet;
import java.util.Set;

public final class TimelineApplication extends Application {
    private static volatile boolean defaultUnmetered;
    private static volatile boolean wifiReady;
    static boolean allowUpload() { return wifiReady && defaultUnmetered; }
    private final Set<Network> joined = new HashSet<>();
    private final Set<Network> unmetered = new HashSet<>();

    static boolean unmeteredWifi(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        return wifiReady && manager != null && !manager.isActiveNetworkMetered();
    }

    @Override public void onCreate() {
        super.onCreate();
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        if (manager == null) return;
        // Observe physical Wi-Fi even when the default route is a VPN. This stays
        // registered when the tracker is running with the activity closed.
        NetworkRequest wifi = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
        manager.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                defaultUnmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            }
            @Override public void onLost(Network network) { defaultUnmetered = false; }
        });
        manager.registerNetworkCallback(wifi, new ConnectivityManager.NetworkCallback() {
            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) {
                    onLost(network);
                    return;
                }
                boolean first = joined.add(network);
                boolean allowed = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                boolean becameUnmetered = allowed && unmetered.add(network);
                if (!allowed) unmetered.remove(network);
                wifiReady = !unmetered.isEmpty();
                if (first || becameUnmetered) {
                    LifeTimelineSync.requestOnReconnect(TimelineApplication.this);
                    CalendarExport.schedule(TimelineApplication.this);
                }
            }

            @Override public void onLost(Network network) {
                boolean wasJoined = joined.remove(network);
                // Android retires a delivered PendingIntent. Arm it again
                // between networks so a later join can wake a cold process.
                if (wasJoined && joined.isEmpty()) WifiSyncReceiver.register(TimelineApplication.this);
                unmetered.remove(network);
                wifiReady = !unmetered.isEmpty();
            }
        });
    }
}
