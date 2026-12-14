package com.jaworski.shipsim.generate;

import com.jaworski.shipsim.codec.Frame;
import com.jaworski.shipsim.Durations;
import com.jaworski.shipsim.codec.FrameEncoder;
import com.jaworski.shipsim.motion.ShipMotion;
import com.jaworski.shipsim.scenario.FaultKind;
import com.jaworski.shipsim.scenario.FaultSpec;
import com.jaworski.shipsim.scenario.MotionParams;
import com.jaworski.shipsim.scenario.Scenario;
import com.jaworski.shipsim.scenario.ShipSpec;
import com.jaworski.shipsim.scenario.TimelineEntry;
import com.jaworski.shipsim.sink.TaggedFrame;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Turns a scenario into ticks. Each tick, every ship that is due first takes the timeline entries
 * that are due, then produces its frame, has any due fault applied to it, and finally moves on by
 * its own frame interval. By default that is the scenario rate for every ship, so all ships are
 * due together and nothing is random: the same scenario always yields the same bytes. With
 * {@code jitter}, each ship draws its own interval for every frame, uniformly between 1 s and 2 s
 * (both excluded), so a tick holds the frames of the ships due at that instant, usually one, and
 * the scenario rate is ignored.
 *
 * <p>Rules beyond the fault table: a fault due while its ship is silent stays queued and fires
 * on the first frame after the silence (a held {@code glue-next} frame waits the same way); a
 * {@code glue-next} on a ship's last frame of a run has nothing to glue to, so the frame goes out
 * as it is; several faults due on one frame all apply, and the message is tagged with their names
 * joined by {@code +}; a {@code glue-next} that arrives while a frame is already held adds to
 * what is held, so three frames can arrive as one message.</p>
 */
public final class ScenarioRunner implements Iterator<ScenarioRunner.Tick> {

    /**
     * The frames of the ships due at one instant, in scenario order: every ship by default, usually
     * a single ship with jitter.
     */
    public record Tick(Duration at, List<TaggedFrame> frames) {
    }

    static final double CRLF_HEADING = 333.8;
    static final String UNKNOWN_PREFIX = "x9";
    static final String FAULT_SEPARATOR = "+";
    private static final int DELIMITER_LENGTH = 2;
    static final Duration MIN_GAP = Duration.ofSeconds(1);
    static final Duration MAX_GAP = Duration.ofSeconds(2);

    private final Scenario scenario;
    private final List<ShipRun> ships = new ArrayList<>();
    private final FrameEncoder encoder = new FrameEncoder();
    private final boolean jitter;

    public ScenarioRunner(Scenario scenario) {
        this(scenario, false);
    }

    public ScenarioRunner(Scenario scenario, boolean jitter) {
        this.scenario = scenario;
        this.jitter = jitter;
        Map<String, ShipRun> byPrefix = new LinkedHashMap<>();
        for (ShipSpec spec : scenario.ships()) {
            if (spec.model() == null) {
                throw new IllegalArgumentException("ship " + spec.prefix() + " has no motion parameters");
            }
            ShipRun run = new ShipRun(spec, spec.model(), jitter ? randomGap() : Duration.ZERO);
            ships.add(run);
            byPrefix.put(spec.prefix(), run);
        }
        for (FaultSpec fault : scenario.faults()) {
            ShipRun run = byPrefix.get(fault.ship());
            if (run == null) {
                throw new IllegalArgumentException("fault at " + fault.at() + " names ship " + fault.ship()
                        + ", which is not in the scenario");
            }
            run.faults.add(fault);
        }
    }

    @Override
    public boolean hasNext() {
        return scenario.duration() == null || nextTickAt().compareTo(scenario.duration()) < 0;
    }

    /** The earliest instant at which a ship is due. */
    private Duration nextTickAt() {
        return ships.stream().map(s -> s.nextAt).min(Duration::compareTo).orElse(Duration.ZERO);
    }

    /** Uniform over ({@link #MIN_GAP}, {@link #MAX_GAP}), both ends excluded. */
    private static Duration randomGap() {
        long min = MIN_GAP.toNanos();
        return Duration.ofNanos(min + 1 + ThreadLocalRandom.current().nextLong(MAX_GAP.toNanos() - min - 1));
    }

    @Override
    public Tick next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        Duration at = nextTickAt();
        double seconds = Durations.seconds(at);
        List<TaggedFrame> frames = new ArrayList<>();
        for (ShipRun ship : ships) {
            if (ship.nextAt.compareTo(at) > 0) {
                continue;
            }
            Duration gap = jitter ? randomGap() : scenario.rate();
            boolean lastTick = scenario.duration() != null && at.plus(gap).compareTo(scenario.duration()) >= 0;
            ship.applyTimeline(at);
            emit(ship, at, seconds, lastTick, frames);
            ship.motion.step(Durations.seconds(gap));
            ship.nextAt = at.plus(gap);
        }
        return new Tick(at, frames);
    }

    private void emit(ShipRun ship, Duration at, double seconds, boolean lastTick, List<TaggedFrame> out) {
        if (ship.isSilentAt(at)) {
            return;
        }
        List<FaultSpec> due = ship.takeDueFaults(at);
        int silence = indexOf(due, FaultKind.SILENCE);
        if (silence >= 0) {
            ship.silentUntil = at.plus(due.get(silence).silence());
            due.remove(silence);
            ship.requeue(due);
            return;
        }

        Frame frame = ship.motion.frame();
        Set<String> applied = new LinkedHashSet<>();
        int copies = 1;
        boolean hold = false;
        boolean badCrc = false;
        for (FaultSpec f : due) {
            switch (f.kind()) {
                case CRLF_IN_PAYLOAD -> frame = frame.withHeading(CRLF_HEADING);
                case UNKNOWN_PREFIX -> frame = frame.withPrefix(UNKNOWN_PREFIX);
                case BURST -> copies = f.count();
                case BAD_CRC -> badCrc = true;
                case GLUE_NEXT -> hold = !lastTick;
                case SILENCE -> {
                    // Handled above: a silence never reaches this loop.
                }
            }
            if (f.kind() != FaultKind.GLUE_NEXT || hold) {
                applied.add(f.kind().yamlName());
            }
        }

        byte[] bytes = encoder.encode(frame);
        if (badCrc) {
            bytes[bytes.length - DELIMITER_LENGTH - 1]++;
        }
        if (hold) {
            // The delimiter is lost: this frame waits, without its CR LF, for the ship's next one.
            ship.hold(Arrays.copyOf(bytes, bytes.length - DELIMITER_LENGTH), applied);
            return;
        }
        if (ship.held != null) {
            bytes = concat(ship.held, bytes);
            Set<String> all = new LinkedHashSet<>(ship.heldFaults);
            all.addAll(applied);
            applied = all;
            ship.held = null;
            ship.heldFaults.clear();
        }
        String fault = applied.isEmpty() ? null : String.join(FAULT_SEPARATOR, applied);
        for (int i = 0; i < copies; i++) {
            out.add(new TaggedFrame(bytes, ship.spec.prefix(), fault, seconds));
        }
    }

    private static byte[] concat(byte[] head, byte[] tail) {
        byte[] joined = Arrays.copyOf(head, head.length + tail.length);
        System.arraycopy(tail, 0, joined, head.length, tail.length);
        return joined;
    }

    private static int indexOf(List<FaultSpec> faults, FaultKind kind) {
        for (int i = 0; i < faults.size(); i++) {
            if (faults.get(i).kind() == kind) {
                return i;
            }
        }
        return -1;
    }

    private static final class ShipRun {
        final ShipSpec spec;
        final ShipMotion motion;
        final Deque<FaultSpec> faults = new ArrayDeque<>();
        final Set<String> heldFaults = new LinkedHashSet<>();
        int nextTimelineEntry;
        Duration silentUntil;
        Duration nextAt;
        byte[] held;

        ShipRun(ShipSpec spec, MotionParams params, Duration firstAt) {
            this.spec = spec;
            this.motion = new ShipMotion(spec, params);
            this.nextAt = firstAt;
        }

        void applyTimeline(Duration at) {
            List<TimelineEntry> timeline = spec.timeline();
            while (nextTimelineEntry < timeline.size() && timeline.get(nextTimelineEntry).at().compareTo(at) <= 0) {
                motion.set(timeline.get(nextTimelineEntry).set());
                nextTimelineEntry++;
            }
        }

        List<FaultSpec> takeDueFaults(Duration at) {
            List<FaultSpec> due = new ArrayList<>();
            while (!faults.isEmpty() && faults.peekFirst().at().compareTo(at) <= 0) {
                due.add(faults.pollFirst());
            }
            return due;
        }

        /** Puts faults back at the head of the queue, in their original order. */
        void requeue(List<FaultSpec> due) {
            for (int i = due.size() - 1; i >= 0; i--) {
                faults.addFirst(due.get(i));
            }
        }

        boolean isSilentAt(Duration at) {
            return silentUntil != null && at.compareTo(silentUntil) < 0;
        }

        /** Keeps a frame (without its delimiter) for the next emission; a second one is added, not substituted. */
        void hold(byte[] frameWithoutDelimiter, Set<String> faultsApplied) {
            held = held == null ? frameWithoutDelimiter : concat(held, frameWithoutDelimiter);
            heldFaults.addAll(faultsApplied);
        }
    }
}
