package com.jaworski.serialprotocol.nmea;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/** The last seconds of one ship, from which course and rate of turn are derived: the frame carries neither. */
final class ShipTrack {

    private static final Duration COURSE_WINDOW = Duration.ofSeconds(3);
    private static final Duration TURN_WINDOW = Duration.ofSeconds(5);
    private static final Duration MEMORY = Duration.ofSeconds(10);
    private static final double STANDING_METRES_PER_SECOND = 0.05;

    private record Sample(Instant time, double north, double east, double heading) {
    }

    private final Deque<Sample> samples = new ArrayDeque<>();

    void add(Instant time, double north, double east, double heading) {
        // abs(): after the clock was set back the old samples must go too, or they would block new ones
        samples.removeIf(s -> Duration.between(s.time(), time).abs().compareTo(MEMORY) > 0);
        if (samples.isEmpty() || time.isAfter(samples.getLast().time())) {
            samples.addLast(new Sample(time, north, east, heading));
        }
    }

    /** Direction of travel in the lake grid, degrees; NaN while it is unknown or the ship stands still. */
    double gridCourse() {
        Sample from = sampleBefore(COURSE_WINDOW);
        if (from == null) {
            return Double.NaN;
        }
        Sample to = samples.getLast();
        double north = to.north() - from.north();
        double east = to.east() - from.east();
        if (Math.hypot(north, east) / seconds(from, to) < STANDING_METRES_PER_SECOND) {
            return Double.NaN;
        }
        return Math.toDegrees(Math.atan2(east, north));
    }

    /** Degrees per minute, clockwise positive; NaN while it is unknown. */
    double turn() {
        Sample from = sampleBefore(TURN_WINDOW);
        if (from == null) {
            return Double.NaN;
        }
        Sample to = samples.getLast();
        return Math.IEEEremainder(to.heading() - from.heading(), 360) / seconds(from, to) * 60;
    }

    /** The newest sample at least {@code window} older than the last one, or null. */
    private Sample sampleBefore(Duration window) {
        if (samples.isEmpty()) {
            return null;
        }
        Instant limit = samples.getLast().time().minus(window);
        for (Iterator<Sample> it = samples.descendingIterator(); it.hasNext(); ) {
            Sample s = it.next();
            if (!s.time().isAfter(limit)) {
                return s;
            }
        }
        return null;
    }

    private static double seconds(Sample from, Sample to) {
        return Duration.between(from.time(), to.time()).toMillis() / 1000.0;
    }
}
