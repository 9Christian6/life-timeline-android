package io.github.lifetimeline;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class WalkCandidate {
    private static final long MIN_DURATION_MS = 3 * 60_000L;
    private static final double MIN_DISTANCE_METERS = 200;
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
        return returned() ? OutingBoundary.SHORT_PAUSE_MS : OutingBoundary.MAX_PAUSE_MS;
    }

    boolean canContinue(long elapsedMillis, TrackStore.Point next, boolean reconnecting) {
        long gap = elapsedMillis - lastElapsedMillis;
        if (gap <= 0 || gap > waitForResumeMillis()) return false;
        if (!reconnecting) return true;
        double distanceBetween = TrackStore.distanceMeters(lastPoint(), next);
        return OutingBoundary.continues(gap, distanceBetween, returned());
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
                && distance >= MIN_DISTANCE_METERS && furthestFromStart >= MIN_EXCURSION_METERS;
    }

    boolean returned() {
        return qualifies() && distanceFromStart(lastPoint()) <= RETURN_RADIUS_METERS;
    }

    void write(DataOutput out) throws IOException {
        out.writeLong(startMillis);
        out.writeLong(lastElapsedMillis);
        out.writeLong(activeMillis);
        out.writeInt(samples.size());
        for (var sample : samples) {
            out.writeInt(sample.point().latitudeE5());
            out.writeInt(sample.point().longitudeE5());
            out.writeLong(sample.elapsedSeconds());
        }
    }

    static WalkCandidate read(DataInput in) throws IOException {
        long start = in.readLong(), last = in.readLong(), active = in.readLong();
        int count = in.readInt();
        if (count < 2 || count > 1_000_000) throw new IOException("Invalid sample count");
        WalkCandidate result = null;
        for (int i = 0; i < count; i++) {
            var point = new TrackStore.Point(in.readInt(), in.readInt());
            long seconds = in.readLong();
            if (i == 0) result = new WalkCandidate(start, start, point);
            else result.add(start + seconds * 1000, point, 0);
        }
        result.lastElapsedMillis = last;
        result.activeMillis = active;
        return result;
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
