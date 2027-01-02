package io.github.lifetimeline;

import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class TimelineApplication extends Application {
    private static final Set<Network> tunnels = ConcurrentHashMap.newKeySet();
    private static volatile boolean directWifi;

    static SyncNetwork network(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps = manager == null ? null : manager.getNetworkCapabilities(manager.getActiveNetwork());
        return classify(caps);
    }

    private static SyncNetwork classify(NetworkCapabilities caps) {
        if (!tunnels.isEmpty()) return SyncNetwork.VPN;
        if (caps == null) return SyncNetwork.OTHER;
        return SyncNetwork.classify(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
    }

    static boolean unmeteredWifi(Context context) {
        return network(context) == SyncNetwork.DIRECT_WIFI;
    }

    static boolean allowUpload(boolean manual) {
        return tunnels.isEmpty() && (manual || directWifi);
    }

    private void reconnect() {
        getMainExecutor().execute(() -> {
            LifeTimelineSync.requestOnReconnect(this);
            CalendarExport.schedule(this);
            CalendarWifiJob.request(this);
        });
    }

    @Override public void onCreate() {
        super.onCreate();
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        if (manager == null) return;
        // A split tunnel may appear without changing the physical default.
        manager.registerNetworkCallback(WifiSyncReceiver.vpnRequest(), new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                if (tunnels.add(network)) {
                    directWifi = false;
                    reconnect();
                }
            }

            @Override public void onLost(Network network) {
                if (tunnels.remove(network) && tunnels.isEmpty()) {
                    WifiSyncReceiver.registerVpn(TimelineApplication.this);
                    directWifi = unmeteredWifi(TimelineApplication.this);
                    if (directWifi) reconnect();
                }
            }
        });
        manager.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            private Network last;
            private boolean validatedWifi;

            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                boolean ready = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
                boolean allowed = classify(caps) == SyncNetwork.DIRECT_WIFI;
                boolean changed = ready && (!validatedWifi || !network.equals(last) || (allowed && !directWifi));
                last = network;
                validatedWifi = ready;
                directWifi = allowed;
                if (changed) reconnect();
            }

            @Override public void onLost(Network network) {
                if (!network.equals(last)) return;
                if (validatedWifi) WifiSyncReceiver.registerWifi(TimelineApplication.this);
                validatedWifi = false;
                directWifi = false;
            }
        });
    }
}
