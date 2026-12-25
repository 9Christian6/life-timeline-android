package io.github.lifetimeline;

import java.util.ArrayList;
import java.util.List;

final class WalkCandidate {
    private static final long LOCAL_STOP_MS = 3 * 60_000L;
    private static final double LOCAL_STOP_RADIUS_METERS = 40;
    private static final long MIN_DURATION_MS = 5 * 60_000L;
    private static final double MIN_DISTANCE_METERS = 300;
    private static final double MIN_EXCURSION_METERS = 100;
    private static final double RETURN_RADIUS_METERS = 60;

    private final long startMillis;
    private final long startElapsedMillis;
    private final List<TrackStore.Sample> samples = new ArrayList<>();
    private long lastElapsedMillis;
    private long activeMillis;
    private double distance;
    private double furthestFromStart;

    WalkCandidate(long startMillis, long elapsedMillis, TrackStore.Point start) {
        this.startMillis = startMillis;
        startElapsedMillis = elapsedMillis;
        lastElapsedMillis = elapsedMillis;
        samples.add(new TrackStore.Sample(start, 0));
    }

    long waitForResumeMillis() {
        return qualifies() ? OutingBoundary.SHORT_PAUSE_MS : OutingBoundary.MAX_PAUSE_MS;
    }

    boolean canContinue(long elapsedMillis, TrackStore.Point next, boolean reconnecting) {
        long gap = elapsedMillis - lastElapsedMillis;
        if (gap <= 0 || gap > waitForResumeMillis()) return false;
        if (!reconnecting) return true;
        double distanceBetween = TrackStore.distanceMeters(lastPoint(), next);
        if (gap > LOCAL_STOP_MS && distanceBetween > LOCAL_STOP_RADIUS_METERS) return false;
        return OutingBoundary.continues(gap, distanceBetween, qualifies());
    }

    void add(long elapsedMillis, TrackStore.Point point, long breakMillis) {
        long gap = elapsedMillis - lastElapsedMillis;
        activeMillis += Math.max(0, gap - breakMillis);
        distance += TrackStore.distanceMeters(lastPoint(), point);
        furthestFromStart = Math.max(furthestFromStart, distanceFromStart(point));
        lastElapsedMillis = elapsedMillis;
        samples.add(new TrackStore.Sample(point, (elapsedMillis - startElapsedMillis) / 1000));
    }

    boolean qualifies() {
        return activeMillis >= MIN_DURATION_MS
                && distance >= MIN_DISTANCE_METERS && furthestFromStart >= MIN_EXCURSION_METERS
                && distanceFromStart(lastPoint()) <= RETURN_RADIUS_METERS;
    }

    long startMillis() {
        return startMillis;
    }

    List<TrackStore.Sample> samples() {
        return samples;
    }

    private TrackStore.Point lastPoint() {
        return samples.get(samples.size() - 1).point();
    }

    private double distanceFromStart(TrackStore.Point point) {
        return TrackStore.distanceMeters(samples.get(0).point(), point);
    }
}
