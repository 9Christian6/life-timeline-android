package io.github.lifetimeline;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

// Only the authorized Android shell/system can invoke this receiver (DUMP).
// Neither the token nor event contents are passed in broadcast extras.
public final class LibraryUsbSetup extends BroadcastReceiver {
    private static CalendarUsbSetup session;

    @Override public void onReceive(Context context, Intent intent) {
        var directory = context.getExternalFilesDir(null);
        String result = "unavailable";
        if ("status".equals(intent.getAction())) {
            result = LifeTimelineSync.summary(context) + "\nUnmetered Wi-Fi: "
                    + TimelineApplication.unmeteredWifi(context);
        } else if (directory != null && !LifeTimelineSync.configured(context)) {
            if ("begin".equals(intent.getAction())) {
                session = new CalendarUsbSetup(directory.toPath(), "library");
                result = session.begin() ? "ready" : "failed";
            } else if ("finish".equals(intent.getAction()) && session != null) {
                result = session.pollAccount(account -> LifeTimelineSync.pair(context, account.server(),
                        new String(Base64.getUrlDecoder().decode(account.username()), StandardCharsets.UTF_8),
                        account.token()));
            }
        }
        setResultData(result);
    }
}
