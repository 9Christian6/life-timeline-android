package io.github.lifetimeline;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.RemoteViews;

import com.google.android.gms.location.ActivityRecognition;
import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionEvent;
import com.google.android.gms.location.ActivityTransitionRequest;
import com.google.android.gms.location.ActivityTransitionResult;
import com.google.android.gms.location.DetectedActivity;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class WalkService extends Service implements LocationListener {
    private static final String ACTION_STOP = "io.github.lifetimeline.STOP_WALK_DETECTION";
    private static final String CHANNEL = "walk_detection";
    private static final String DETECTION_REQUESTED = "detection_requested";
    private static final String RECORDING = "Checking whether this is a walk";
    private static final String WAITING_FOR_LOCATION = "Walk detected · waiting for a location";
    private static final int NOTIFICATION_ID = 1;
    private static final WalkSession.Policy POLICY = WalkSession.Policy.DEFAULT;
    private static final long MAX_GAP_MS = 120_000;
    private static final long PROBE_MS = 75_000;
    private static final float MIN_MOVEMENT_METERS = 10f;

    // Activity, receiver and service run in the same process, on the main thread.
    static final List<Runnable> observers = new ArrayList<>();
    static volatile boolean enabled;
    static long savedWalkRevision;
    static volatile String status = "Detection is off";
    private static WalkService active;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable finishAfterPause = this::onDeadline;
    private LocationManager locationManager;
    private NotificationManager notifications;
    private TrackStore store;
    private DayLog dayLog;
    private PlaceRules rules;
    private WalkSession session;
    private SessionFiles sessions;
    private long epoch;
    private long checkpointTime;
    private long probeUntil;
    private long lastProbe;
    private final TransportEvidence transport = new TransportEvidence();
    private Location journalPrevious;
    private long drivingUntil;
    private boolean transportRecorded;

    private void markTransport(long time) {
        if (transportRecorded) return;
        try {
            store.recordBoundary(time);
            transportRecorded = true;
        } catch (IOException error) {
            fail("Could not save transport history", error);
        }
    }
    private PendingIntent transitions;
    private boolean classifiedWalking;
    private boolean inVehicle;
    private boolean onBicycle;
    private boolean stopped;
    private long armedAtNanos;
    private long lastTransitionNanos;
    private long locationInterval;

    static boolean isDetectionRequested(Context context) {
        return context.getSharedPreferences("walk_settings", MODE_PRIVATE).getBoolean(DETECTION_REQUESTED, false);
    }

    static void setDetectionRequested(Context context, boolean requested) {
        // Save explicit choices before stopping the service or allowing the process to exit.
        if (!context.getSharedPreferences("walk_settings", MODE_PRIVATE).edit()
                .putBoolean(DETECTION_REQUESTED, requested).commit()) {
            Log.w("LocationTracker", "Could not save walk detection preference");
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            setDetectionRequested(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!isDetectionRequested(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (active == this) return START_STICKY;

        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Walk detection", NotificationManager.IMPORTANCE_LOW));
        locationManager = getSystemService(LocationManager.class);
        store = new TrackStore(getFilesDir());
        dayLog = new DayLog(getFilesDir());
        rules = new PlaceRules(this);
        try {
            startForeground(NOTIFICATION_ID, notification("Starting walk detection…"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } catch (IllegalStateException | SecurityException error) {
            fail("Open the app and allow precise location to start detection", error);
            return START_NOT_STICKY;
        }

        active = this;
        enabled = true;
        armedAtNanos = SystemClock.elapsedRealtimeNanos();
        epoch = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        sessions = new SessionFiles(getFilesDir());
        try {
            session = sessions.restore(POLICY);
        } catch (IOException | IllegalArgumentException error) {
            fail("Cannot recover the unfinished walk. Check device storage", error);
            return START_NOT_STICKY;
        }
        session.tick(now());
        if (session.state() == WalkSession.State.FINALIZING) finishCandidate();
        if (stopped) return START_NOT_STICKY;
        scheduleDeadline();
        setStatus(session.active() ? "Resuming walk detection" : "Recording daily locations");
        requestLocations(session.interval(false));
        if (!stopped && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION)
                == PackageManager.PERMISSION_GRANTED) registerTransitions();
        return START_STICKY;
    }

    private void registerTransitions() {
        Intent delivery = new Intent(this, MotionReceiver.class)
                .setData(Uri.parse("walk-tracker://motion/" + armedAtNanos));
        transitions = PendingIntent.getBroadcast(this, 0, delivery, PendingIntent.FLAG_MUTABLE);
        ActivityTransitionRequest request = new ActivityTransitionRequest(List.of(
                transition(DetectedActivity.WALKING, ActivityTransition.ACTIVITY_TRANSITION_ENTER),
                transition(DetectedActivity.WALKING, ActivityTransition.ACTIVITY_TRANSITION_EXIT),
                transition(DetectedActivity.IN_VEHICLE, ActivityTransition.ACTIVITY_TRANSITION_ENTER),
                transition(DetectedActivity.IN_VEHICLE, ActivityTransition.ACTIVITY_TRANSITION_EXIT),
                transition(DetectedActivity.ON_BICYCLE, ActivityTransition.ACTIVITY_TRANSITION_ENTER),
                transition(DetectedActivity.ON_BICYCLE, ActivityTransition.ACTIVITY_TRANSITION_EXIT)));
        try {
            ActivityRecognition.getClient(this).requestActivityTransitionUpdates(request, transitions)
                    .addOnFailureListener(error -> Log.w("LocationTracker", "Activity recognition unavailable", error));
        } catch (SecurityException error) {
            Log.w("LocationTracker", "Activity recognition unavailable", error);
        }
    }

    private static ActivityTransition transition(int activity, int change) {
        return new ActivityTransition.Builder()
                .setActivityType(activity)
                .setActivityTransition(change)
                .build();
    }

    public static final class MotionReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            WalkService service = active;
            if (service != null && !service.stopped && intent.getData() != null
                    && Long.toString(service.armedAtNanos).equals(intent.getData().getLastPathSegment())
                    && ActivityTransitionResult.hasResult(intent)) {
                ActivityTransitionResult result = ActivityTransitionResult.extractResult(intent);
                if (result != null) {
                    for (ActivityTransitionEvent event : result.getTransitionEvents()) {
                        service.onTransition(event);
                    }
                }
            }
        }
    }

    private void onTransition(ActivityTransitionEvent event) {
        long capturedAt = event.getElapsedRealTimeNanos();
        if (capturedAt < armedAtNanos || capturedAt < lastTransitionNanos) return;
        lastTransitionNanos = capturedAt;
        boolean entering = event.getTransitionType() == ActivityTransition.ACTIVITY_TRANSITION_ENTER;
        boolean wasWalking = classifiedWalking;
        boolean wasTransport = usingTransport();
        switch (event.getActivityType()) {
            case DetectedActivity.WALKING -> classifiedWalking = entering;
            case DetectedActivity.IN_VEHICLE -> inVehicle = entering;
            case DetectedActivity.ON_BICYCLE -> onBicycle = entering;
            default -> { return; }
        }
        if (classifiedWalking == wasWalking && usingTransport() == wasTransport) return;

        if (usingTransport()) {
            classifiedWalking = false;
            probeUntil = now() + PROBE_MS;
            session.pause();
            setStatus(inVehicle ? "Driving" : "Cycling");
        } else {
            if (wasTransport) {
                drivingUntil = 0;
                transportRecorded = false;
            }
            if (!classifiedWalking) session.pause();
            else probeUntil = now() + PROBE_MS;
            setStatus(classifiedWalking ? WAITING_FOR_LOCATION : "Recording daily locations");
        }
        checkpoint(true);
        scheduleDeadline();
        adjustSampling();
    }

    private boolean usingTransport() { return inVehicle || onBicycle; }

    private long now() { return epoch + SystemClock.elapsedRealtime(); }

    private void adjustSampling() {
        requestLocations(session.interval(now() < probeUntil));
    }

    // Balanced providers sometimes supply only cell-tower positions. Briefly
    // refine them when moving, or after losing usable fixes in a live walk.
    private void refineIfNeeded(long time, boolean displaced) {
        long cooldown = displaced ? 180_000 : 5 * 60_000;
        if ((displaced || session.active()) && time - lastProbe >= cooldown && now() >= probeUntil) {
            lastProbe = time;
            probeUntil = now() + PROBE_MS;
            scheduleDeadline();
        }
    }

    private void requestLocations(long interval) {
        if (interval == locationInterval || stopped) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            fail("Precise location is required to resume detection", null);
            return;
        }
        locationManager.removeUpdates(this);
        locationInterval = interval;
        if (interval == 0) return;

        String provider = locationManager.hasProvider(LocationManager.FUSED_PROVIDER)
                ? LocationManager.FUSED_PROVIDER : LocationManager.GPS_PROVIDER;
        if (!locationManager.hasProvider(provider)) {
            fail("This device has no precise location provider", null);
            return;
        }

        boolean idle = interval == POLICY.idleInterval();
        LocationRequest request = new LocationRequest.Builder(interval)
                .setQuality(idle ? LocationRequest.QUALITY_BALANCED_POWER_ACCURACY : LocationRequest.QUALITY_HIGH_ACCURACY)
                .setMaxUpdateDelayMillis(idle ? interval * 2 : 0)
                .setMinUpdateIntervalMillis(interval)
                .build();
        try {
            locationManager.requestLocationUpdates(provider, request, getMainExecutor(), this);
            if (!locationManager.isProviderEnabled(provider)) onProviderDisabled(provider);
        } catch (IllegalArgumentException | SecurityException error) {
            fail("Could not read location. Check Android location settings", error);
        }
    }

    @Override public void onProviderDisabled(String provider) {
        if (stopped) return;
        session.pause();
        probeUntil = 0;
        checkpoint(true);
        scheduleDeadline();
        setStatus("Turn on Android location to resume");
    }

    @Override public void onProviderEnabled(String provider) {
        if (stopped) return;
        probeUntil = now() + PROBE_MS;
        scheduleDeadline();
        adjustSampling();
        setStatus(session.active() ? WAITING_FOR_LOCATION : "Recording daily locations");
    }

    @Override public void onLocationChanged(Location fix) {
        if (stopped) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            fail("Precise location is required to resume detection", null);
            return;
        }
        long ageMs = (SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos()) / 1_000_000;
        if (ageMs > MAX_GAP_MS || ageMs < -1000 || fix.getElapsedRealtimeNanos() < armedAtNanos
                || !fix.hasAccuracy() || !Float.isFinite(fix.getAccuracy()) || fix.getAccuracy() > 100
                || !Double.isFinite(fix.getLatitude()) || !Double.isFinite(fix.getLongitude())) {
            if (ageMs >= 0 && ageMs <= MAX_GAP_MS && fix.hasAccuracy() && fix.getAccuracy() > 100)
                refineIfNeeded(now(), fix.hasSpeed() && fix.getSpeed() >= 0.5);
            adjustSampling();
            return;
        }

        Location prior = journalPrevious;
        if (prior != null && elapsedMillis(prior, fix) < 5_000) return;
        if (prior != null && elapsedMillis(prior, fix) > MAX_GAP_MS) prior = null;
        journalPrevious = fix;
        boolean moved = prior != null && separated(prior, fix);
        double speed = fix.hasSpeed() ? fix.getSpeed()
                - (fix.hasSpeedAccuracy() ? fix.getSpeedAccuracyMetersPerSecond() : 0) : 0;
        if (moved) {
            double meters = prior.distanceTo(fix);
            double seconds = elapsedMillis(prior, fix) / 1000.0;
            speed = Math.max(speed, (meters - prior.getAccuracy() - fix.getAccuracy()) / seconds);
            if (speed < 0.4) speed = Math.min(POLICY.speedLimit(), meters / seconds);
        }
        DayLog.Mode mode = DayLog.classify(inVehicle, onBicycle, classifiedWalking, speed, moved);
        long time = epoch + elapsedMillis(fix);
        // A single speed spike or transition is not enough to cut a route.
        var sample = new WalkSession.Fix(time, point(fix), fix.getAccuracy());
        boolean confirmed = transport.confirmed(sample, usingTransport(), speed, POLICY);
        if (!usingTransport() && confirmed) drivingUntil = time + 60_000;
        if (time < drivingUntil) mode = DayLog.Mode.Driving;
        if (prior == null && !usingTransport() && mode == DayLog.Mode.Stationary) mode = DayLog.Mode.Unknown;
        try {
            dayLog.append(fix.getTime(), point(fix), fix.getAccuracy(), mode);
        } catch (IOException error) {
            fail("Could not save daily locations. Check device storage", error);
            return;
        }

        if (usingTransport() || time < drivingUntil) {
            if (time < drivingUntil || confirmed) {
                markTransport(fix.getTime());
                if (stopped) return;
                if (session.active()) finishCandidate();
                else session.pause();
                if (stopped) return;
                // Keep the existing daily movement detail while actually moving.
                if (moved) probeUntil = time + PROBE_MS;
                scheduleDeadline();
                setStatus(onBicycle ? "Cycling" : "Driving");
            }
            adjustSampling();
            return;
        }
        transportRecorded = false;
        if (speed > POLICY.speedLimit() || fix.getAccuracy() > POLICY.accuracy()) {
            // Periodically refine displaced network fixes when recognition isn't available.
            if (fix.getAccuracy() > POLICY.accuracy()) refineIfNeeded(time, moved || speed >= 0.5);
            adjustSampling();
            return;
        }
        var before = session.state();
        Movement.Place site = rules.nearest(sample.point());
        session.accept(sample, classifiedWalking, site);
        if (session.state() == WalkSession.State.FINALIZING) {
            finishCandidate();
            if (stopped) return;
            session.accept(sample, classifiedWalking, site);
        }
        checkpoint(before != session.state() || session.lastMovement() == time);
        scheduleDeadline();
        adjustSampling();
        setStatus(switch (session.state()) {
            case WALKING -> RECORDING;
            case RESUMING -> "Checking for walking pace";
            case PAUSED -> "Walk paused · waiting for movement";
            default -> "Recording daily locations";
        });
    }

    private static long elapsedMillis(Location fix) {
        return fix.getElapsedRealtimeNanos() / 1_000_000;
    }

    private static long elapsedMillis(Location from, Location to) {
        return (to.getElapsedRealtimeNanos() - from.getElapsedRealtimeNanos()) / 1_000_000;
    }

    private static boolean separated(Location from, Location to) {
        return from.distanceTo(to) >= Math.max(MIN_MOVEMENT_METERS,
                Math.max(from.getAccuracy(), to.getAccuracy()));
    }

    private static TrackStore.Point point(Location location) {
        return TrackStore.Point.fromDegrees(location.getLatitude(), location.getLongitude());
    }

    private void checkpoint(boolean force) {
        if (!session.active() || (!force && now() - checkpointTime < 180_000)) return;
        try {
            sessions.save(session);
            checkpointTime = now();
        } catch (IOException error) {
            fail("Could not checkpoint the current walk", error);
        }
    }

    private void scheduleDeadline() {
        handler.removeCallbacks(finishAfterPause);
        if (stopped) return;
        long at = session.nextCheck();
        if (probeUntil > now()) at = Math.min(at, probeUntil);
        if (at == Long.MAX_VALUE) return;
        handler.postDelayed(finishAfterPause, Math.max(1, at - now()));
    }

    private void onDeadline() {
        if (stopped) return;
        session.tick(now());
        if (session.state() == WalkSession.State.FINALIZING) {
            finishCandidate();
            if (!stopped) setStatus("Recording daily locations");
        } else {
            if (session.state() == WalkSession.State.PAUSED) {
                checkpoint(true);
                setStatus("Walk paused · waiting for movement");
            }
            scheduleDeadline();
        }
        adjustSampling();
    }

    private void finishCandidate() {
        handler.removeCallbacks(finishAfterPause);
        probeUntil = 0;
        if (!session.active()) return;
        try {
            session.finish();
            sessions.save(session);
            boolean qualified = session.candidate().qualifies();
            if (qualified) {
                store.save(session.candidate(), session.id(), session.visits());
                store.recordBoundary(session.lastMovement() + 1);
            }
            sessions.clear();
            session = new WalkSession(POLICY);
            if (!qualified) return;
            CalendarExport.recordingRevision++;
            CalendarExport.schedule(this);
            savedWalkRevision++;
            RecordedWalkExport.request(this);
            LifeTimelineSync.requestCatalog(this);
            signalChange();
        } catch (IOException error) {
            fail("Could not save the walk. Check device storage", error);
        }
    }

    private Notification notification(String message) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).setAction(MainActivity.OPEN_WALKS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, WalkService.class)
                .setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_walk)
                .setContentTitle("Daily location tracking")
                .setContentText(message)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        if (RECORDING.equals(message)) {
            RemoteViews content = new RemoteViews(getPackageName(), R.layout.notification_recording_walk);
            content.setTextViewText(R.id.walk_notification_status, message);
            builder.setStyle(new Notification.DecoratedCustomViewStyle())
                    .setCustomContentView(content)
                    .setCustomBigContentView(content);
        }
        return builder.build();
    }

    private void setStatus(String message) {
        if (!message.equals(status)) {
            status = message;
            notifications.notify(NOTIFICATION_ID, notification(message));
            signalChange();
        }
    }

    private void signalChange() {
        for (Runnable observer : observers) observer.run();
    }

    private void fail(String message, Exception error) {
        if (error != null) Log.w("LocationTracker", message, error);
        enabled = false;
        status = message;
        stopped = true;
        signalChange();
        stopSelf();
    }

    @Override public void onDestroy() {
        if (!stopped) status = "Detection is off";
        stopped = true;
        enabled = false;
        if (session != null) {
            if (!isDetectionRequested(this)) finishCandidate();
            else checkpoint(true);
        }
        if (active == this) active = null;
        handler.removeCallbacksAndMessages(null);
        if (locationManager != null) {
            try {
                locationManager.removeUpdates(this);
            } catch (SecurityException revoked) {
                Log.w("LocationTracker", "Location permission revoked during shutdown", revoked);
            }
        }
        if (transitions != null) {
            try {
                ActivityRecognition.getClient(this).removeActivityTransitionUpdates(transitions);
            } catch (SecurityException error) {
                Log.w("LocationTracker", "Could not unregister activity recognition", error);
            } finally {
                transitions.cancel();
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        signalChange();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
