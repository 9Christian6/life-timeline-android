package io.github.lifetimeline;

import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

// Run with java -ea after compiling alongside the four platform-independent tracking classes.
public final class WalkRegression {
    private static TrackStore.Point point(int meters) {
        return TrackStore.Point.fromDegrees(meters / 111_195.0, 0);
    }

    private static WalkCandidate leg(long start, int offset) {
        WalkCandidate walk = new WalkCandidate(start, 0, point(offset));
        for (int i = 1; i <= 20; i++) walk.add(i * 12_000L, point(offset + i * 15), 0);
        return walk;
    }

    public static void main(String[] args) throws Exception {
        assert WalkRegression.class.desiredAssertionStatus();
        assert DayLog.classify(true, false, false, 0, false) == DayLog.Mode.Driving;
        assert DayLog.classify(false, false, false, 12, true) == DayLog.Mode.Driving;
        assert DayLog.classify(false, true, false, 12, true) == DayLog.Mode.Cycling;
        assert DayLog.classify(false, false, false, 0, false) == DayLog.Mode.Stationary;
        DayLog.Visit visit = new DayLog.Visit();
        assert !visit.staying(0, point(0));
        assert visit.staying(180_000, point(30));
        assert !visit.staying(210_000, point(60));
        WalkCandidate gym = new WalkCandidate(0, 0, point(0));
        for (int i = 1; i <= 60; i++) gym.add(i * 12_000L, point(i % 2 * 20), 0);
        assert !gym.qualifies();

        WalkCandidate sight = leg(1000, 0);
        assert sight.qualifies();
        assert sight.canContinue(3_840_000, point(330), true);
        assert !sight.canContinue(3_840_000, point(800), true);
        assert !sight.canContinue(8_000_000, point(300), true);
        assert OutingBoundary.continues(125_000, 148, false);
        assert !OutingBoundary.continues(125_000, 10, true);

        var root = Files.createTempDirectory("walk-test").toFile();
        TrackStore tracks = new TrackStore(root);
        tracks.save(sight);
        tracks.save(leg(3_841_000, 330));
        assert tracks.history(new HashMap<>(), Map.of()).size() == 1;
        tracks.transportStarted(600_000);
        assert tracks.history(new HashMap<>(), Map.of()).size() == 2;
        var links = new HashMap<String, String>();
        for (var walk : tracks.list()) links.put(walk.file().getName(), "manual");
        assert tracks.history(new HashMap<>(), links).size() == 1;

        DayLog log = new DayLog(root);
        long midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        log.append(midnight - 1000, point(0), 10, DayLog.Mode.Walking);
        log.append(midnight, point(10), 10, DayLog.Mode.Driving);
        assert log.dates().length == 2;
        assert log.summary(log.dates()[0]).contains("Driving");
        assert tracks.list().size() == 2;
    }
}
