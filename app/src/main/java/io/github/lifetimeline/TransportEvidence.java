package io.github.lifetimeline;

import static io.github.lifetimeline.TrackStore.distanceMeters;

/** Confirm a change of travel mode with both elapsed time and net displacement. */
final class TransportEvidence {
    private WalkSession.Fix start;
    private long previous;
    private boolean hinted;

    boolean confirmed(WalkSession.Fix fix, boolean activity, double speed, WalkSession.Policy policy) {
        if (fix.accuracy() > policy.accuracy() || (!activity && speed < 8)) {
            start = null;
            return false;
        }
        if (start == null || activity != hinted || fix.time() - previous > policy.maxObservationGap()) {
            start = fix;
            hinted = activity;
        }
        previous = fix.time();
        long elapsed = fix.time() - start.time();
        double net = distanceMeters(start.point(), fix.point()) - start.accuracy() - fix.accuracy();
        if (activity) return elapsed >= 30_000 && net > 40;
        // A single jump and the subsequent return can each look like a fast leg.
        return elapsed >= 20_000 && net > policy.speedLimit() * elapsed / 1000;
    }
}
