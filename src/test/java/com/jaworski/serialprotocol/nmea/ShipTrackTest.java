package com.jaworski.serialprotocol.nmea;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class ShipTrackTest {

    private static final Instant START = Instant.parse("2024-05-27T07:43:00Z");

    private final ShipTrack track = new ShipTrack();

    @Test
    void courseComesFromThePositionsAndTurnIsCountedThroughNorth() {
        for (int i = 0; i <= 6; i++) {
            track.add(START.plusSeconds(i), 0, i, (358 + i) % 360);
        }

        assertThat(track.gridCourse()).isEqualTo(90, within(1e-9));
        assertThat(track.turn()).isEqualTo(60, within(1e-9));
    }

    @Test
    void nothingIsKnownFromOneFrameNorRightAfterASilence() {
        track.add(START, 0, 0, 0);
        assertThat(track.gridCourse()).isNaN();
        assertThat(track.turn()).isNaN();

        track.add(START.plusSeconds(60), 50, 50, 90);
        assertThat(track.gridCourse()).isNaN();
        assertThat(track.turn()).isNaN();
    }

    @Test
    void aShipAtRestHasNoCourse() {
        for (int i = 0; i <= 6; i++) {
            track.add(START.plusSeconds(i), i % 2 * 0.05, 0, 0);
        }

        assertThat(track.gridCourse()).isNaN();
        assertThat(track.turn()).isZero();
    }

    @Test
    void aClockSetBackStartsANewTrack() {
        for (int i = 0; i <= 6; i++) {
            track.add(START.plusSeconds(i), i, 0, 0);
        }
        for (int i = 0; i <= 6; i++) {
            track.add(START.minusSeconds(3600).plusSeconds(i), 0, i, 0);
        }

        assertThat(track.gridCourse()).isEqualTo(90, within(1e-9));
    }
}
