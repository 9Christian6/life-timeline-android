package io.github.lifetimeline;

import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

// Run with java -ea after compiling alongside the platform-independent tracking classes.
public final class WalkRegression {
    private static TrackStore.Point point(int meters) {
        return TrackStore.Point.fromDegrees(meters / 111_195.0, 0);
    }

    private static WalkCandidate leg(long start, int offset) {
        WalkCandidate walk = new WalkCandidate(start, 0, point(offset));
        for (int i = 1; i <= 20; i++) walk.add(i * 12_000L, point(offset + i * 15), 0);
        return walk;
    }

    private static void trace(java.util.List<Movement.Fix> fixes, int start, int step,
                              int count, DayLog.Mode mode) {
        for (int i = 0; i < count; i++) {
            fixes.add(new Movement.Fix(fixes.size() * 15_000L, "", point(start + i * step), 5, mode));
        }
    }

    private static void testDays() {
        var gym = new Movement.Place("Gym", "Bouldering", point(500), 75);
        var data = new java.util.ArrayList<Movement.Fix>();
        trace(data, 0, 100, 4, DayLog.Mode.Driving);
        trace(data, 340, 15, 11, DayLog.Mode.Walking);
        trace(data, 500, 0, 60, DayLog.Mode.Stationary);
        trace(data, 500, -15, 11, DayLog.Mode.Walking);
        trace(data, 300, -100, 4, DayLog.Mode.Driving);
        var day = Movement.interpret(data, java.util.List.of(gym), java.util.List.of());
        assert day.size() == 5;
        assert day.get(1).label().equals("Incidental walking");
        assert day.get(2).label().equals("Bouldering");
        assert day.get(3).label().equals("Incidental walking");
        var drivingOverview = Movement.overview(day);
        assert drivingOverview.size() == 1;
        assert drivingOverview.get(0).part().place().equals(gym);
        assert drivingOverview.get(0).arrival() == Movement.Arrival.BY_CAR;
        var stop = day.get(2);
        var change = new Movement.Correction(stop.first().time(), stop.last().time(), "Shopping");
        assert Movement.interpret(data, java.util.List.of(gym), java.util.List.of(change))
                .get(2).label().equals("Shopping");
        assert data.get(20).mode() == DayLog.Mode.Stationary;
        var suggestions = new Movement.Suggestions();
        var unknown = Movement.interpret(data, java.util.List.of(), java.util.List.of());
        suggestions.add("Monday", unknown);
        suggestions.add("Monday", unknown);
        assert suggestions.frequent().isEmpty();
        suggestions.add("Tuesday", unknown);
        assert suggestions.frequent().size() == 1;
        data.clear();
        trace(data, 0, 100, 3, DayLog.Mode.Driving);
        trace(data, 200, 15, 21, DayLog.Mode.Walking);
        trace(data, 500, 0, 90, DayLog.Mode.Stationary);
        trace(data, 500, -15, 30, DayLog.Mode.Walking);
        var hike = Movement.interpret(data, java.util.List.of(), java.util.List.of());
        assert hike.get(1).label().equals("Walking");
        assert hike.get(2).label().equals("Walk stop");
        assert hike.get(3).label().equals("Walking");
        var walkingOverview = Movement.overview(hike);
        assert walkingOverview.size() == 2;
        assert walkingOverview.stream().allMatch(entry -> entry.part().label().equals("Walking"));
        var destination = Movement.interpret(data, java.util.List.of(gym), java.util.List.of());
        assert destination.get(1).label().equals("Walking");
        assert destination.get(2).label().equals("Bouldering");
        assert Movement.overview(destination).stream().anyMatch(entry ->
                Movement.Arrival.ON_FOOT.equals(entry.arrival()) && gym.equals(entry.part().place()));
        data.clear();
        trace(data, 0, 100, 4, DayLog.Mode.Cycling);
        trace(data, 340, 15, 11, DayLog.Mode.Walking);
        trace(data, 500, 0, 60, DayLog.Mode.Stationary);
        assert Movement.overview(Movement.interpret(data, java.util.List.of(gym), java.util.List.of())).isEmpty();
        data.clear();
        trace(data, 0, 0, 1, DayLog.Mode.Driving);
        data.add(new Movement.Fix(600_000, "", point(500), 5, DayLog.Mode.Driving));
        assert Movement.interpret(data, java.util.List.of(), java.util.List.of()).size() == 2;
    }

    public static void main(String[] args) throws Exception {
        if (!WalkRegression.class.desiredAssertionStatus()) throw new IllegalStateException("Use -ea");
        testDays();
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
        tracks.recordBoundary(600_000);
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
