package io.github.lifetimeline;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LifeTimelineSyncJob extends JobService {
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConcurrentHashMap<Integer, JobParameters> active = new ConcurrentHashMap<>();

    @Override public boolean onStartJob(JobParameters parameters) {
        int id = parameters.getJobId();
        active.put(id, parameters);
        // Keep calendar updates running during a long-lived VPN connection.
        if (id == LifeTimelineSync.CATALOG && TimelineApplication.network(this) == SyncNetwork.VPN) {
            CalendarWifiJob.request(this);
        }
        workers.execute(() -> {
            boolean retry = LifeTimelineSync.run(this, id, () -> active.get(id) != parameters);
            main.post(() -> {
                if (active.remove(id, parameters)) jobFinished(parameters, retry);
            });
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        active.remove(parameters.getJobId(), parameters);
        return LifeTimelineSync.configured(this);
    }

    @Override public void onDestroy() {
        active.clear();
        workers.shutdownNow();
        super.onDestroy();
    }
}
