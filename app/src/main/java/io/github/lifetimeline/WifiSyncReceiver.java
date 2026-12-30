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

    @Override public void onReceive(Context context, Intent intent) {
        if (!"wifi-ready".equals(intent.getAction())) {
            register(context);
            LifeTimelineSync.schedule(context);
            return;
        }
        LifeTimelineSync.requestOnReconnect(context);
        CalendarExport.schedule(context);
        CalendarWifiJob.request(context);
    }
}
