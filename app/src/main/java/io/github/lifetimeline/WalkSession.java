package io.github.lifetimeline;

import java.io.*;
import java.util.concurrent.ThreadLocalRandom;
import io.github.lifetimeline.TrackStore.Point;
import static io.github.lifetimeline.TrackStore.distanceMeters;

/** Uses a monotonic timeline anchored to wall time so checkpoints also survive reboot. */
final class WalkSession {
    enum State { IDLE, WALKING, PAUSED, RESUMING, FINALIZING }
    record Policy(long pause, long dwell, long grace, long destinationGrace, long signalGrace,
                  long maxObservationGap, double stopRadius, double exitMargin,
                  double movement, float accuracy, double speedLimit, long activeInterval, long idleInterval) {
        static final Policy DEFAULT = new Policy(90_000, 180_000, 120 * 60_000L, 90 * 60_000L,
                240 * 60_000L, 150_000, 20, 12, 9, 30, 3.2, 12_000, 45_000);

        Policy withGrace(long duration) {
            if (duration < dwell) throw new IllegalArgumentException("Grace shorter than visit threshold");
            return new Policy(pause, dwell, duration, duration, Math.max(duration, signalGrace),
                    maxObservationGap, stopRadius, exitMargin, movement, accuracy, speedLimit, activeInterval, idleInterval);
        }
    }

    record Fix(long time, Point point, float accuracy) {
        void write(DataOutput out) throws IOException {
            out.writeLong(time);
            out.writeInt(point.latitudeE5());
            out.writeInt(point.longitudeE5());
            out.writeFloat(accuracy);
        }
        static Fix read(DataInput in) throws IOException {
            return new Fix(in.readLong(), new Point(in.readInt(), in.readInt()), in.readFloat());
        }
    }

    private final Policy policy;
    private State state = State.IDLE;
    private WalkCandidate candidate;
    private String id;
    private Fix anchor, pending;
    private long observed, moved;
    private boolean destination;
    private final VisitTracker stops = new VisitTracker();

    WalkSession(Policy policy) { this.policy = policy; }
    State state() { return state; }
    String id() { return id; }
    WalkCandidate candidate() { return candidate; }
    java.util.List<VisitTracker.Visit> visits() { return stops.visits(); }
    boolean active() { return candidate != null; }
    long lastMovement() { return moved; }

    long nextCheck() {
        long next = state == State.WALKING ? moved + policy.pause : deadline();
        if (pending != null) next = Math.min(next, pending.time + policy.maxObservationGap);
        return next;
    }

    long interval(boolean probing) {
        return probing || state == State.WALKING || pending != null
                ? policy.activeInterval : policy.idleInterval;
    }

    void pause() {
        if (state == State.FINALIZING) return;
        pending = null;
        if (active()) state = State.PAUSED;
        else anchor = null;
    }

    long deadline() {
        if (!active()) return Long.MAX_VALUE;
        long grace = destination ? policy.destinationGrace : policy.grace;
        // An outage alone provides weaker evidence than observed inactivity.
        if (!stops.staying()) {
            grace = Math.max(grace, policy.signalGrace);
        }
        return moved + grace;
    }

    void tick(long now) {
        if (state == State.FINALIZING) return;
        if (pending != null && now - pending.time >= policy.maxObservationGap) pause();
        if (!active()) return;
        if (now >= deadline()) state = State.FINALIZING;
        else if (state == State.WALKING && now - moved >= policy.pause) pause();
    }

    void finish() {
        if (active()) state = State.FINALIZING;
    }

    private double threshold(Fix a, Fix b) {
        return Math.max(policy.movement, 1.25 * Math.max(a.accuracy, b.accuracy));
    }

    void accept(Fix fix, boolean walkingHint, Movement.Place site) {
        if (state == State.FINALIZING || (anchor != null && fix.time <= observed) || !Float.isFinite(fix.accuracy)
                || fix.accuracy < 0 || fix.accuracy > policy.accuracy) return;
        tick(fix.time);
        if (state == State.FINALIZING) return;
        if (!active() && fix.time - observed > policy.maxObservationGap) {
            anchor = null;
            pending = null;
        }
        observed = fix.time;
        if (anchor == null) {
            anchor = fix;
            return;
        }
        double distance = distanceMeters(anchor.point, fix.point);
        long gap = fix.time - anchor.time;
        if (distance > policy.speedLimit * gap / 1000.0 + anchor.accuracy + fix.accuracy) return;
        if (active()) {
            stops.observe(fix, site, policy);
            if (stops.staying()) {
                destination = (site != null && site.destination()) || candidate.returned();
                pause();
                return;
            }
        }
        if (distance < threshold(anchor, fix)) {
            if (pending != null) pause();
            if (!active() && gap >= policy.pause) anchor = fix;
            return;
        }
        if (!active() || state != State.WALKING) {
            // Require progress beyond a second independent fix after a stop.
            if (pending == null) {
                pending = fix;
                if (active()) state = State.RESUMING;
                return;
            }
            double step = distanceMeters(pending.point, fix.point);
            if (step < threshold(pending, fix) || fix.time - pending.time < 5_000) return;
            // After a signal gap the user may already be walking back toward
            // the last recorded point. Nearby jitter still needs outward progress.
            boolean reacquired = active() && gap > policy.maxObservationGap && distance > policy.stopRadius * 3;
            boolean progressing = distance >= distanceMeters(anchor.point, pending.point) + policy.movement / 2;
            if (step > policy.speedLimit * (fix.time - pending.time) / 1000.0 + pending.accuracy + fix.accuracy
                    || (!progressing && !reacquired)) {
                pending = fix;
                return;
            }
            if (!active()) {
                double speed = distance * 1000 / gap;
                if (!walkingHint && speed < 0.18) {
                    anchor = pending;
                    pending = fix;
                    return;
                }
                id = anchor.time + "-" + ThreadLocalRandom.current().nextLong(Long.MAX_VALUE) + ".walk2";
                candidate = new WalkCandidate(anchor.time, anchor.time, anchor.point);
                stops.observe(pending, null, policy);
                stops.observe(fix, site, policy);
            }
            candidate.add(pending.time, pending.point, moved != 0 ? pending.time - moved : 0);
            pending = null;
        }
        candidate.add(fix.time, fix.point, 0);
        moved = fix.time;
        anchor = fix;
        destination = false;
        state = State.WALKING;
    }

    void write(DataOutput out) throws IOException {
        out.writeUTF(id);
        out.writeUTF(state.name());
        out.writeLong(observed);
        out.writeLong(moved);
        out.writeBoolean(destination);
        anchor.write(out);
        out.writeBoolean(pending != null);
        if (pending != null) pending.write(out);
        candidate.write(out);
        stops.write(out);
    }

    static WalkSession read(DataInput in, Policy policy) throws IOException {
        WalkSession s = new WalkSession(policy);
        s.id = in.readUTF();
        if (!TrackStore.validName(s.id)) throw new IOException("Invalid session ID");
        s.state = State.valueOf(in.readUTF());
        s.observed = in.readLong();
        s.moved = in.readLong();
        s.destination = in.readBoolean();
        s.anchor = Fix.read(in);
        if (in.readBoolean()) s.pending = Fix.read(in);
        s.candidate = WalkCandidate.read(in);
        s.stops.read(in);
        return s;
    }
}
