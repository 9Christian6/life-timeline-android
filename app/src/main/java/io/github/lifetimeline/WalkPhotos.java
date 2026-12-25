package io.github.lifetimeline;

import java.util.List;

final class WalkPhotos {
    private static final double METERS_PER_DEGREE = Math.PI * 6_371_000 / 180;
    private static final double GPS_TOLERANCE_SQUARED = 50 * 50;
    private static final long MAX_SAMPLE_GAP = 120_000;

    static double[] place(double[] gps, long time, List<TimelineLibrary.Walk> walks) {
        if (gps != null) {
            for (var walk : walks) {
                var route = walk.route();
                if ((time == 0 || route.first() == null || time >= route.first() && time <= route.last())
                        && nearRoute(gps, route)) return gps;
            }
            return null;
        }
        if (time == 0) return null;

        long bestGap = MAX_SAMPLE_GAP + 1;
        double[] estimated = null;
        for (var walk : walks) {
            var route = walk.route();
            if (route.first() == null || time < route.first() || time > route.last()) continue;
            for (var segment : route.segments()) {
                TrackFiles.Point previous = null;
                for (var point : segment) {
                    if (point.time() != null && point.time() == time) return new double[]{point.lon(), point.lat()};
                    if (previous != null && previous.time() != null && point.time() != null
                            && previous.time() < time && time < point.time()) {
                        long gap = point.time() - previous.time();
                        if (gap < bestGap) {
                            double fraction = (double) (time - previous.time()) / gap;
                            estimated = new double[]{
                                    wrap(previous.lon() + fraction * wrap(point.lon() - previous.lon())),
                                    previous.lat() + fraction * (point.lat() - previous.lat())
                            };
                            bestGap = gap;
                        }
                    }
                    previous = point;
                }
            }
        }
        return estimated;
    }

    private static boolean nearRoute(double[] gps, TrackFiles.Route route) {
        double longitudeScale = METERS_PER_DEGREE * Math.cos(Math.toRadians(gps[1]));
        for (var segment : route.segments()) {
            TrackFiles.Point previous = null;
            for (var point : segment) {
                double x = wrap(point.lon() - gps[0]) * longitudeScale;
                double y = (point.lat() - gps[1]) * METERS_PER_DEGREE;
                if (x * x + y * y <= GPS_TOLERANCE_SQUARED) return true;
                if (previous != null) {
                    double dx = wrap(previous.lon() - point.lon()) * longitudeScale;
                    double dy = (previous.lat() - point.lat()) * METERS_PER_DEGREE;
                    double length = dx * dx + dy * dy;
                    if (length > 0) {
                        double fraction = Math.max(0, Math.min(1, -(x * dx + y * dy) / length));
                        double nearX = x + fraction * dx;
                        double nearY = y + fraction * dy;
                        if (nearX * nearX + nearY * nearY <= GPS_TOLERANCE_SQUARED) return true;
                    }
                }
                previous = point;
            }
        }
        return false;
    }

    private static double wrap(double degrees) {
        return ((degrees + 180) % 360 + 360) % 360 - 180;
    }
}
