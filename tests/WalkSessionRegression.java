package io.github.lifetimeline;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static io.github.lifetimeline.WalkSession.State.*;

public final class WalkSessionRegression {
    private static final long MINUTE = 60_000L;
    private static final WalkSession.Policy DEFAULT = WalkSession.Policy.DEFAULT;
    private static TrackStore.Point point(int m) { return TrackStore.Point.fromDegrees(m / 111195.0, 0); }

    private static final class Trace {
        long time = 1700000000000L;
        int position;
        WalkSession session;
        String id;
        Trace(WalkSession.Policy policy) {
            session = new WalkSession(policy);
            fix(0, 0, 5);
        }
        void fix(long delta, int m, int accuracy) {
            time += delta;
            position = m;
            Movement.Place site = Math.abs(m - 300) < 30 ? new Movement.Place("Shop", "Shopping", point(300), 30) : null;
            session.accept(new WalkSession.Fix(time, point(m), accuracy), false, site);
            if (session.active()) {
                if (id == null) id = session.id();
                assert id.equals(session.id());
                assert session.state() != FINALIZING : "unexpected split at " + time;
            }
        }
        void walk(int steps, int step) {
            for (int i = 0; i < steps; i++) fix(12000, position + step, 5);
        }
        void rest(int minutes) {
            int m = position;
            for (int i = 0; i < minutes * 2; i++) fix(30_000, m + (i % 3 - 1) * 2, 6);
            position = m;
        }
    }

    private static Trace leg() {
        Trace t = new Trace(DEFAULT);
        t.walk(20, 15);
        assert t.session.state() == WALKING && t.session.candidate().qualifies();
        return t;
    }

    private static void pauses() {
        for (int minutes : new int[]{1, 3, 10, 30, 60, 150}) {
            Trace t = new Trace(minutes == 150 ? DEFAULT.withGrace(180 * MINUTE) : DEFAULT);
            t.walk(20, 15);
            t.rest(minutes);
            if (minutes >= 3) {
                assert t.session.state() == PAUSED;
                assert t.session.interval(false) == DEFAULT.idleInterval();
            }
            t.walk(8, 15);
            assert t.session.state() == WALKING;
            assert t.session.visits().size() == (minutes < 3 ? 0 : 1);
            if (minutes >= 3) {
                var visit = t.session.visits().get(0);
                assert visit.name().equals("Shop");
                assert Math.abs(visit.departure() - visit.arrival() - minutes * MINUTE) < MINUTE;
            }
        }
        Trace early = new Trace(DEFAULT);
        early.walk(4, 15);
        early.rest(30);
        early.walk(20, 15);
        assert early.session.candidate().qualifies() && early.session.visits().size() == 1;
        Trace loop = leg();
        loop.walk(20, -15);
        loop.rest(30);
        loop.walk(12, 15);
        assert loop.session.state() == WALKING;
        Trace t = leg();
        t.rest(10);
        t.walk(20, 15);
        t.rest(30);
        t.walk(20, -15);
        t.rest(6);
        t.walk(10, -15);
        var visits = t.session.visits();
        assert visits.size() == 3 : visits;
        assert visits.get(0).name().equals(visits.get(2).name());
        assert visits.get(0).departure() < visits.get(1).arrival();
        assert visits.get(1).departure() < visits.get(2).arrival();
    }

    private static void movement() {
        Trace t = leg();
        assert t.session.visits().isEmpty();
        t.session.tick(t.time + DEFAULT.pause());
        assert t.session.state() == PAUSED;
        t.fix(10 * MINUTE, 900, 90);
        t.fix(10 * MINUTE, 1200, 6);
        assert t.session.state() == RESUMING;
        t.walk(5, 15);
        assert t.session.state() == WALKING && t.session.visits().isEmpty();
        t.session.tick(t.time + DEFAULT.signalGrace());
        assert t.session.state() == FINALIZING;
        Trace slow = new Trace(DEFAULT);
        slow.walk(120, 3);
        assert slow.session.candidate().qualifies() && slow.session.visits().isEmpty();
        Trace drift = new Trace(DEFAULT);
        for (int i = 0; i < 80; i++) drift.fix(45000, i % 2 == 0 ? 8 : -8, 12);
        assert !drift.session.active() && drift.session.interval(false) == DEFAULT.idleInterval();
        Trace idle = new Trace(DEFAULT);
        idle.fix(45000, 25, 5);
        assert idle.session.interval(false) == DEFAULT.activeInterval();
        idle.session.tick(idle.session.nextCheck());
        assert idle.session.interval(false) == DEFAULT.idleInterval();
        Trace end = leg();
        end.rest(35);
        assert end.session.visits().size() == 1;
        end.session.tick(end.session.lastMovement() + DEFAULT.destinationGrace());
        assert end.session.state() == FINALIZING;
        Trace transport = leg();
        transport.session.finish();
        assert transport.session.state() == FINALIZING;
    }

    private static void outagesAndNoise() {
        Trace t = leg();
        t.session.pause();
        t.fix(12 * MINUTE, 900, 5);
        assert t.session.state() == RESUMING;
        t.fix(12000, 885, 5);
        assert t.session.state() == WALKING;
        t.session.pause();
        t.fix(5 * MINUTE, 1100, 5);
        t.session.tick(t.session.nextCheck());
        assert t.session.state() == PAUSED && t.session.interval(false) == DEFAULT.idleInterval();

        Trace longGap = leg();
        longGap.fix(125 * MINUTE, 300, 5);
        longGap.walk(5, 15);
        assert longGap.session.state() == WALKING;
        assert longGap.session.visits().isEmpty();

        Trace noise = leg();
        noise.rest(5);
        int count = noise.session.candidate().samples().size();
        noise.fix(45_000, 360, 10);
        noise.fix(45_000, 301, 5);
        noise.fix(45_000, 303, 10);
        assert noise.session.visits().size() == 1;
        assert noise.session.candidate().samples().size() == count;
        noise.walk(10, 15);
        assert noise.session.state() == WALKING;
        noise.rest(15);
        noise.session.tick(noise.session.lastMovement() + DEFAULT.grace());
        assert noise.session.state() == FINALIZING;

        TransportEvidence e = new TransportEvidence();
        assert !e.confirmed(new WalkSession.Fix(0, point(0), 5), false, 0, DEFAULT);
        assert !e.confirmed(new WalkSession.Fix(12000, point(240), 5), false, 19, DEFAULT);
        assert !e.confirmed(new WalkSession.Fix(24000, point(1), 5), false, 19, DEFAULT);
        assert !e.confirmed(new WalkSession.Fix(36000, point(2), 5), false, 0, DEFAULT);
        for (int i = 0; i < 3; i++) {
            boolean driving = e.confirmed(new WalkSession.Fix(48000 + i * 12000, point(120*i), 5), false, 10, DEFAULT);
            assert driving == (i == 2);
        }
        assert !e.confirmed(new WalkSession.Fix(90000, point(240), 5), true, 0, DEFAULT);
        assert !e.confirmed(new WalkSession.Fix(125000, point(245), 5), true, 0, DEFAULT);
        assert e.confirmed(new WalkSession.Fix(140000, point(340), 5), true, 5, DEFAULT);
    }

    private static void persistence() throws Exception {
        File root = Files.createTempDirectory("walk-session-test").toFile();
        var disk = new SessionFiles(root);
        var store = new TrackStore(root);
        var t = leg();
        disk.save(t.session);
        t.session = disk.restore(DEFAULT);
        assert t.session.state() == WALKING;
        t.rest(10);
        disk.save(t.session);
        t.session = disk.restore(DEFAULT);
        assert t.session.state() == PAUSED;
        t.walk(10, 15);
        t.rest(10);
        t.walk(10, 15);
        t.session.finish();
        disk.save(t.session);
        for (int i = 0; i < 2; i++) {
            // Crash after publication but before checkpoint removal.
            WalkSession recovered = disk.restore(DEFAULT);
            assert recovered.state() == FINALIZING && recovered.id().equals(t.id);
            store.save(recovered.candidate(), recovered.id(), recovered.visits());
        }
        assert store.list().size() == 1;
        assert store.read(store.list()).segments().get(0).equals(t.session.candidate().samples());
        store.recordBoundary(t.time);
        store.recordBoundary(t.time);
        assert new File(root, "transport-starts").length() == Long.BYTES;
        var path = store.list().get(0).file().toPath();
        byte[] route = Files.readAllBytes(path);
        byte[] data = Files.readAllBytes(path.resolveSibling(t.id + SessionFiles.SUFFIX));
        assert SessionFiles.visits(t.id, route, data).equals(t.session.visits());
        assert t.session.visits().size() == 2;
        try {
            SessionFiles.publish(path, new byte[]{1}, List.of());
            throw new AssertionError("Replaced a historical walk");
        } catch (IOException expected) { assert Arrays.equals(route, Files.readAllBytes(path)); }
        try {
            SessionFiles.visits(t.id, new byte[]{1}, data);
            throw new AssertionError("Wrong route accepted");
        } catch (IOException expected) { }
        // Recreate the mirrored archive in a different directory and read
        // the attachment using only the two backed-up files.
        Path backup = root.toPath().resolve("desktop-library.zip");
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(backup))) {
            for (String suffix : List.of("", SessionFiles.SUFFIX)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("routes/" + t.id + suffix));
                Files.copy(path.resolveSibling(t.id + suffix), zip);
                zip.closeEntry();
            }
        }
        try (var zip = new java.util.zip.ZipFile(backup.toFile())) {
            var name = "routes/" + t.id;
            assert SessionFiles.visits(t.id, zip.getInputStream(zip.getEntry(name)).readAllBytes(),
                    zip.getInputStream(zip.getEntry(name + SessionFiles.SUFFIX)).readAllBytes()).equals(t.session.visits());
        }
        data[8] ^= 1;
        try {
            SessionFiles.visits(t.id, route, data);
            throw new AssertionError("Damaged visits accepted");
        } catch (IOException expected) { }
        disk.clear();
        assert !disk.restore(DEFAULT).active();
    }

    public static void main(String[] args) throws Exception {
        if (!WalkSessionRegression.class.desiredAssertionStatus()) throw new IllegalStateException("Use -ea");
        pauses();
        movement();
        outagesAndNoise();
        persistence();
        System.out.println("Walk sessions, visits and recovery passed");
    }
}
