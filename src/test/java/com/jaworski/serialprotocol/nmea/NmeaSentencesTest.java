package com.jaworski.serialprotocol.nmea;

import com.jaworski.serialprotocol.dto.Models;
import com.jaworski.serialprotocol.nmea.NmeaSentences.Fix;
import com.jaworski.serialprotocol.nmea.NmeaSentences.Hull;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A real frame of Warta (2024-05-27) against sentences made by an independent encoder and read back with pynmea2 1.19
 * and pyais 3.3 (docs/nmea-output-plan.md).
 */
class NmeaSentencesTest {

    private static final Instant TIME = Instant.parse("2024-05-27T07:43:06.870Z");
    private static final double LAT = 53.6070716;
    private static final double LON = 19.5113766;
    private static final Fix UNDER_WAY = new Fix(1, TIME, LAT, LON, 2.245, 82.0, 82.85, -20.4, true);
    private static final Fix STANDING = new Fix(1, TIME, LAT, LON, 0, Double.NaN, 82.85, Double.NaN, true);

    @Test
    void aShipUnderWay() {
        assertThat(NmeaSentences.rmc(UNDER_WAY)).startsWith("$GPRMC,074306.87,A,5336.4243").endsWith("A*5D\r\n");
        assertThat(NmeaSentences.hdt(UNDER_WAY)).isEqualTo("$GPHDT,82.9,T*06\r\n");
        assertThat(NmeaSentences.position("VDO", UNDER_WAY)).isEqualTo("!AIVDO,1,1,,A,12vg20@rhFQID>DNc9Tk=2V<0000,0*40\r\n");
        assertThat(NmeaSentences.position("VDM", UNDER_WAY)).isEqualTo("!AIVDM,1,1,,A,12vg20@rhFQID>DNc9Tk=2V<0000,0*42\r\n");
    }

    @Test
    void courseAndTurnAreLeftOutWhenUnknown() {
        assertThat(NmeaSentences.rmc(STANDING)).isEqualTo("$GPRMC,074306.87,A,5336.42430,N,01930.68260,E,0.00,,270524,,,A*4C\r\n");
        assertThat(NmeaSentences.position("VDO", STANDING)).isEqualTo("!AIVDO,1,1,,A,12vg20@P00QID>DNc9Tv42V<0000,0*58\r\n");
    }

    @Test
    void roundingCarriesIntoTheNextDegreeAndPastNorth() {
        Fix fix = new Fix(1, TIME, 53.99999999, 19.99999999, 1, 359.97, 359.97, 0, true);

        assertThat(NmeaSentences.rmc(fix)).contains(",5400.00000,N,02000.00000,E,1.00,0.0,");
        assertThat(NmeaSentences.hdt(fix)).startsWith("$GPHDT,0.0,T*");
    }

    @Test
    void nameAndHullGoOutInTwoSentences() {
        assertThat(NmeaSentences.shipData("VDO", 1, NmeaOutput.aisName(Models.WARTA), new Hull(6, 6, 1, 1))).isEqualTo(
                "!AIVDO,2,1,1,A,52vg20H000000000001L59@4000000000000001S0h61140Ht00000000000,0*7B\r\n"
                        + "!AIVDO,2,2,1,A,00000000008,2*2F\r\n");
        assertThat(NmeaSentences.shipData("VDM", 5, NmeaOutput.aisName(Models.KOLOBRZEG), new Hull(4, 7, 1, 1))).isEqualTo(
                "!AIVDM,2,1,5,A,52vg21H000000000000dtht99`DL00000000001S0P71140Ht00000000000,0*14\r\n"
                        + "!AIVDM,2,2,5,A,00000000008,2*29\r\n");
    }

    @Test
    void everyShipNameFitsAisText() {
        assertThat(Models.values()).allSatisfy(ship -> assertThat(NmeaOutput.aisName(ship)).matches("[A-Z ]{1,20}"));
    }
}
