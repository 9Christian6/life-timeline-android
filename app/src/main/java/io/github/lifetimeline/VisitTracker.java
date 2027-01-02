package io.github.lifetimeline;

import java.io.*;
import java.util.ArrayList;
import java.util.List;
import static io.github.lifetimeline.TrackStore.distanceMeters;
import io.github.lifetimeline.TrackStore.Point;

// A fixed anchor prevents a slow stream of points from dragging a stop along a path.
final class VisitTracker {
    record Visit(long arrival, long departure, Point center, float accuracy, String name, String description) {
        void write(DataOutput out) throws IOException {
            out.writeLong(arrival);
            out.writeLong(departure);
            out.writeInt(center.latitudeE5());
            out.writeInt(center.longitudeE5());
            out.writeFloat(accuracy);
            out.writeUTF(name);
            out.writeUTF(description);
        }

        static Visit read(DataInput in) throws IOException {
            Visit v = new Visit(in.readLong(), in.readLong(), new Point(in.readInt(), in.readInt()),
                    in.readFloat(), in.readUTF(), in.readUTF());
            if (v.departure < v.arrival || !Float.isFinite(v.accuracy) || v.accuracy < 0
                    || Math.abs(v.center.latitude()) > 90 || Math.abs(v.center.longitude()) > 180)
                throw new IOException("Invalid stop");
            return v;
        }
    }

    private final List<Visit> completed = new ArrayList<>();
    private Point anchor;
    private Visit current;
    private int count;
    private boolean outside;
    private boolean confirmed;

    boolean staying() { return confirmed; }

    void observe(WalkSession.Fix fix, Movement.Place site, WalkSession.Policy policy) {
        if (current != null) {
            double distance = distanceMeters(anchor, fix.point());
            double radius = policy.stopRadius() + Math.min(10, fix.accuracy() / 2);
            long gap = fix.time() - current.departure;
            if (distance <= radius + (confirmed ? policy.exitMargin() : 0)) {
                outside = false;
                // Two isolated observations across an outage are not evidence of a stay.
                if (confirmed || gap <= policy.maxObservationGap()) {
                    boolean better = fix.accuracy() < current.accuracy;
                    current = new Visit(current.arrival, fix.time(), better ? fix.point() : current.center,
                            Math.min(current.accuracy, fix.accuracy()),
                            current.name.isEmpty() && site != null ? site.name() : current.name,
                            current.description.isEmpty() && site != null ? site.activity() : current.description);
                    count++;
                    if (count >= 3 && current.departure - current.arrival >= policy.dwell()) confirmed = true;
                    return;
                }
            } else if (confirmed && !outside) {
                outside = true; // Ignore one wandering fix before declaring departure.
                return;
            }
            if (confirmed) completed.add(current);
        }
        anchor = fix.point();
        current = new Visit(fix.time(), fix.time(), anchor, fix.accuracy(),
                site == null ? "" : site.name(), site == null ? "" : site.activity());
        count = 1;
        outside = false;
        confirmed = false;
    }

    List<Visit> visits() {
        var result = new ArrayList<>(completed);
        if (confirmed) result.add(current);
        return result;
    }

    void write(DataOutput out) throws IOException {
        out.writeInt(completed.size());
        for (Visit visit : completed) visit.write(out);
        out.writeInt(count);
        if (count > 0) {
            current.write(out);
            out.writeInt(anchor.latitudeE5());
            out.writeInt(anchor.longitudeE5());
            out.writeBoolean(outside);
            out.writeBoolean(confirmed);
        }
    }

    void read(DataInput in) throws IOException {
        for (int n = in.readInt(); n > 0; n--) completed.add(Visit.read(in));
        count = in.readInt();
        if (count > 0) {
            current = Visit.read(in);
            anchor = new Point(in.readInt(), in.readInt());
            outside = in.readBoolean();
            confirmed = in.readBoolean();
        }
    }
}
