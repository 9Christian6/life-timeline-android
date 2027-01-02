package io.github.lifetimeline;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

public final class WifiSyncReceiver extends BroadcastReceiver {
    static void register(Context context) {
        registerWifi(context);
        registerVpn(context);
    }

    static void registerWifi(Context context) {
        var manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) return;
        // PendingIntent registration can outlive the UI and the tracker process.
        var request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED).build();
        var intent = PendingIntent.getBroadcast(context, 0,
                new Intent(context, WifiSyncReceiver.class).setAction("wifi-ready"),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.registerNetworkCallback(request, intent);
    }

    static NetworkRequest vpnRequest() {
        // The default request excludes VPNs. Register a separate wake-up
        // for an already connected phone when the VPN comes up later.
        return new NetworkRequest.Builder()
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
    }

    static void registerVpn(Context context) {
        var manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) return;
        var vpnIntent = PendingIntent.getBroadcast(context, 1,
                new Intent(context, WifiSyncReceiver.class).setAction("vpn-ready"),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.registerNetworkCallback(vpnRequest(), vpnIntent);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (!"wifi-ready".equals(intent.getAction()) && !"vpn-ready".equals(intent.getAction())) {
            register(context);
            LifeTimelineSync.schedule(context);
            return;
        }
        LifeTimelineSync.requestOnReconnect(context);
        CalendarExport.schedule(context);
        CalendarWifiJob.request(context);
    }
}
