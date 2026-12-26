package io.github.lifetimeline;

final class OutingBoundary {
    static final long SHORT_PAUSE_MS = 2 * 60_000;
    static final long MAX_PAUSE_MS = 120 * 60_000;

    private OutingBoundary() {}

    static boolean continues(long gapMillis, double gapMeters, boolean completedLoop) {
        if (gapMillis < 0 || gapMillis > MAX_PAUSE_MS
                || (completedLoop && gapMillis >= SHORT_PAUSE_MS)) return false;

        // Allow missed walking samples for short gaps. A visit must resume at the same place.
        double seconds = gapMillis / 1000.0;
        double radius = seconds <= 300 ? Math.min(200, 45 + 1.6 * seconds)
                : Math.max(75, 200 - (seconds - 300) * 0.7);
        return gapMeters <= radius;
    }

    static boolean completedLoop(double distanceWalked, double distanceFromStart) {
        return distanceWalked >= 300 && distanceFromStart <= 40;
    }
}
