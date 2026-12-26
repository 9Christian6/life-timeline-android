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
    private static final long WALK_INTERVAL_MS = 12_000;
    private static final long IDLE_INTERVAL_MS = 45_000;
    private static final long MAX_GAP_MS = 120_000;
    private static final long FALLBACK_PAUSE_MS = 75_000;
    private static final float MAX_WALK_SPEED = 3.2f;
    private static final float MIN_MOVEMENT_METERS = 10f;

    // Activity, receiver and service run in the same process, on the main thread.
    static final List<Runnable> observers = new ArrayList<>();
    static volatile boolean enabled;
    static long savedWalkRevision;
    static volatile String status = "Detection is off";
    private static WalkService active;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable finishAfterPause = this::onWalkingPause;
    private LocationManager locationManager;
    private NotificationManager notifications;
    private TrackStore store;
    private DayLog dayLog;
    private PlaceRules rules;
    private Movement.Place nearby;
    private long enteredAt;
    private boolean atDestination;
    private final DayLog.Visit visit = new DayLog.Visit();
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
    private boolean fallback;
    private boolean classifiedWalking;
    private boolean inVehicle;
    private boolean onBicycle;
    private boolean fallbackMoving;
    private boolean reconnecting;
    private boolean stopped;
    private long armedAtNanos;
    private long walkingSinceNanos;
    private long lastTransitionNanos;
    private long locationInterval;

    private Location previousFix;
    private Location candidateStart;
    private Location candidateMiddle;
    private Location lastPoint;
    private Location resumingAt;
    private WalkCandidate candidate;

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
        walkingSinceNanos = armedAtNanos = SystemClock.elapsedRealtimeNanos();
        startFallback();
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
                    .addOnFailureListener(error -> {
                        Log.w("LocationTracker", "Activity recognition unavailable", error);
                        if (!stopped) startFallback();
                    });
        } catch (SecurityException error) {
            Log.w("LocationTracker", "Activity recognition unavailable", error);
            startFallback();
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

        fallback = !classifiedWalking && !usingTransport();
        walkingSinceNanos = capturedAt;
        if (usingTransport()) {
            classifiedWalking = false;
            markTransport(System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - capturedAt) / 1_000_000);
            if (stopped) return;
            finishCandidate();
            pauseTrack();
            setStatus(inVehicle ? "Driving" : "Cycling");
            requestLocations(WALK_INTERVAL_MS);
        } else {
            drivingUntil = 0;
            transportRecorded = false;
            pauseTrack();
            setStatus(classifiedWalking ? WAITING_FOR_LOCATION : "Recording daily locations");
            requestLocations(classifiedWalking ? WALK_INTERVAL_MS : IDLE_INTERVAL_MS);
        }
    }

    private boolean usingTransport() {
        return inVehicle || onBicycle;
    }

    private void startFallback() {
        if (fallback || stopped || classifiedWalking || usingTransport()) return;
        fallback = true;
        setStatus("Recording daily locations");
        requestLocations(IDLE_INTERVAL_MS);
    }

    private void requestLocations(long interval) {
        if (interval == locationInterval || stopped) return;
        locationManager.removeUpdates(this);
        locationInterval = interval;
        if (interval == 0) return;

        String provider = locationManager.hasProvider(LocationManager.FUSED_PROVIDER)
                ? LocationManager.FUSED_PROVIDER : LocationManager.GPS_PROVIDER;
        if (!locationManager.hasProvider(provider)) {
            fail("This device has no precise location provider", null);
            return;
        }

        LocationRequest request = new LocationRequest.Builder(interval)
                .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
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
        pauseTrack();
        setStatus("Turn on Android location to resume");
    }

    @Override public void onProviderEnabled(String provider) {
        if (stopped) return;
        if (usingTransport()) {
            setStatus(inVehicle ? "Driving" : "Cycling");
        } else if (fallback) {
            requestLocations(IDLE_INTERVAL_MS);
            setStatus("Recording daily locations");
        } else if (classifiedWalking) {
            setStatus(WAITING_FOR_LOCATION);
        }
    }

    @Override public void onLocationChanged(Location fix) {
        if (stopped) return;
        long ageMs = (SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos()) / 1_000_000;
        if (ageMs > 30_000 || fix.getElapsedRealtimeNanos() < armedAtNanos
                || !fix.hasAccuracy() || fix.getAccuracy() > 100
                || !Double.isFinite(fix.getLatitude()) || !Double.isFinite(fix.getLongitude())) {
            Location movingAnchor = fallbackMoving ? lastPoint : candidateMiddle;
            if (fallback && movingAnchor != null
                    && (SystemClock.elapsedRealtimeNanos() - movingAnchor.getElapsedRealtimeNanos())
                            / 1_000_000 > FALLBACK_PAUSE_MS) {
                idleFallback();
            }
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
            if (speed < 0.4) speed = Math.min(MAX_WALK_SPEED, meters / seconds);
        }
        DayLog.Mode mode = DayLog.classify(inVehicle, onBicycle, classifiedWalking, speed, moved);
        if (!usingTransport() && mode == DayLog.Mode.Driving) drivingUntil = elapsedMillis(fix) + 60_000;
        if (!usingTransport() && elapsedMillis(fix) < drivingUntil) mode = DayLog.Mode.Driving;
        if (prior == null && !usingTransport() && mode == DayLog.Mode.Stationary) mode = DayLog.Mode.Unknown;
        DayLog.Mode observation = mode;
        Movement.Place site = usingTransport() || mode == DayLog.Mode.Driving || fix.getAccuracy() > 50
                ? null : Movement.nearest(rules.places(), point(fix));
        if (prior == null || !java.util.Objects.equals(nearby, site)) {
            enteredAt = elapsedMillis(fix);
            nearby = site;
            atDestination = false;
        }
        boolean knownVisit = site != null && elapsedMillis(fix) - enteredAt >= Movement.DWELL;
        if (knownVisit && site.destination() && !atDestination) {
            finishCandidate();
            // Keep walks to and from a destination separate when history is regrouped.
            try {
                store.recordBoundary(fix.getTime());
            } catch (IOException error) {
                fail("Could not save visit boundary", error);
                return;
            }
            atDestination = true;
        }
        boolean visiting = false;
        if (prior == null || usingTransport() || mode == DayLog.Mode.Driving) visit.reset();
        else if (knownVisit || (fix.getAccuracy() <= 30 && visit.staying(elapsedMillis(fix), point(fix)))) {
            visiting = true;
            mode = DayLog.Mode.Stationary;
            pauseTrack();
            requestLocations(IDLE_INTERVAL_MS);
            setStatus(knownVisit ? "Visiting · " + site.activity() : "Recording daily locations · stopped here");
        }
        try {
            dayLog.append(fix.getTime(), point(fix), fix.getAccuracy(), observation);
        } catch (IOException error) {
            fail("Could not save daily locations. Check device storage", error);
            return;
        }
        if (usingTransport() || mode == DayLog.Mode.Driving) {
            markTransport(fix.getTime());
            if (stopped) return;
            finishCandidate();
            pauseTrack();
            setStatus(onBicycle ? "Cycling" : "Driving");
            requestLocations(WALK_INTERVAL_MS);
            return;
        }
        transportRecorded = false;
        if (drivingUntil != 0) {
            drivingUntil = 0;
            setStatus("Recording daily locations");
            requestLocations(classifiedWalking ? WALK_INTERVAL_MS : IDLE_INTERVAL_MS);
        }
        if (fix.getAccuracy() > 30 || fix.getElapsedRealtimeNanos() < walkingSinceNanos) return;
        if (visiting) return;
        if (classifiedWalking) requestLocations(WALK_INTERVAL_MS);
        Location previous = previousFix;
        if (previous != null && elapsedMillis(previous, fix) < 5_000) return;
        if (previous != null && elapsedMillis(previous, fix) > MAX_GAP_MS) {
            if (fallback) {
                idleFallback();
            } else {
                pauseTrack();
                setStatus(WAITING_FOR_LOCATION);
            }
            previous = null;
        }
        previousFix = fix;

        if (tooFast(previous, fix)) {
            if (fallback) {
                idleFallback();
            } else {
                pauseTrack();
                setStatus("Walk detected · waiting for walking pace");
            }
            return;
        }
        if (fallback) recordFallback(previous, fix);
        else recordClassified(fix);
    }

    private void recordClassified(Location fix) {
        if (stopped) return;
        long elapsed = elapsedMillis(fix);
        TrackStore.Point next = point(fix);
        if (lastPoint != null && elapsedMillis(lastPoint, fix) <= 0) return;
        if (candidate != null) {
            boolean paused = reconnecting || elapsedMillis(lastPoint, fix) > OutingBoundary.SHORT_PAUSE_MS;
            if (elapsedMillis(lastPoint, fix) > candidate.waitForResumeMillis()
                    || resumingAt == null && !candidate.canContinue(elapsed, next, paused)) {
                finishCandidate();
            } else if (resumingAt == null && paused) {
                resumingAt = fix;
            }
        }
        reconnecting = false;
        if (lastPoint == null) {
            lastPoint = fix;
            return;
        }
        if (!separated(lastPoint, fix)) return;
        if (candidate == null) {
            candidate = new WalkCandidate(lastPoint.getTime(), elapsedMillis(lastPoint), point(lastPoint));
        }
        long breakMillis = resumingAt == null ? 0 : elapsedMillis(resumingAt) - elapsedMillis(lastPoint);
        candidate.add(elapsed, next, breakMillis);
        resumingAt = null;
        lastPoint = fix;
        handler.removeCallbacks(finishAfterPause);
        handler.postDelayed(finishAfterPause, candidate.waitForResumeMillis());
        setStatus(RECORDING);
    }

    private void recordFallback(Location previous, Location fix) {
        if (fallbackMoving && lastPoint != null) {
            if (elapsedMillis(lastPoint, fix) > FALLBACK_PAUSE_MS) {
                idleFallback();
                previousFix = fix;
            } else {
                recordClassified(fix);
            }
            return;
        }

        boolean moving = previous != null && separated(previous, fix)
                && previous.distanceTo(fix) * 1_000 / elapsedMillis(previous, fix) >= 0.4f;
        if (moving && candidateMiddle != null) {
            Location start = candidateStart;
            Location middle = candidateMiddle;
            candidateStart = null;
            candidateMiddle = null;
            recordClassified(start);
            recordClassified(middle);
            recordClassified(fix);
            fallbackMoving = lastPoint != null;
        } else if (moving) {
            candidateStart = previous;
            candidateMiddle = fix;
            setStatus("Checking for walking pace");
            requestLocations(WALK_INTERVAL_MS);
        } else if (candidateMiddle != null && elapsedMillis(candidateMiddle, fix) > 36_000) {
            idleFallback();
            previousFix = fix;
        }
    }

    private void idleFallback() {
        pauseTrack();
        setStatus("Recording daily locations");
        requestLocations(IDLE_INTERVAL_MS);
    }

    private static boolean tooFast(Location previous, Location fix) {
        if (fix.hasSpeed() && fix.getSpeed() - (fix.hasSpeedAccuracy() ? fix.getSpeedAccuracyMetersPerSecond() : 0)
                > MAX_WALK_SPEED) return true;
        return previous != null
                && (previous.distanceTo(fix) - previous.getAccuracy() - fix.getAccuracy()) * 1_000
                / elapsedMillis(previous, fix) > MAX_WALK_SPEED;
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

    private void onWalkingPause() {
        finishCandidate();
        if (stopped) return;
        if (fallback) idleFallback();
        else if (!usingTransport()) setStatus(classifiedWalking ? WAITING_FOR_LOCATION : "Recording daily locations");
    }

    private void finishCandidate() {
        handler.removeCallbacks(finishAfterPause);
        WalkCandidate finished = candidate;
        candidate = null;
        fallbackMoving = false;
        lastPoint = null;
        resumingAt = null;
        reconnecting = false;
        if (finished == null || !finished.qualifies()) return;
        try {
            store.save(finished);
            CalendarExport.recordingRevision++;
            CalendarExport.schedule(this);
            savedWalkRevision++;
            RecordedWalkExport.request(this);
            LifeTimelineSync.requestCatalog(this);
            signalChange();
        } catch (IOException error) {
            if (stopped) Log.w("LocationTracker", "Could not save the completed walk", error);
            else fail("Could not save the walk. Check device storage", error);
        }
    }

    private void pauseTrack() {
        reconnecting = candidate != null;
        resumingAt = null;
        if (!reconnecting) lastPoint = null;
        fallbackMoving = false;
        previousFix = null;
        candidateStart = null;
        candidateMiddle = null;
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
        finishCandidate();
        if (active == this) active = null;
        handler.removeCallbacksAndMessages(null);
        if (locationManager != null) locationManager.removeUpdates(this);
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
