package com.jaworski.serialprotocol.nmea;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * The text of the NMEA 0183 and AIS sentences, each with its checksum and CR LF. The fields and their sources:
 * docs/nmea-output-research.md, sections 4 and 8.
 */
final class NmeaSentences {

    /** Made-up MMSIs 200000001 to 200000006: country code 200 is assigned to nobody. */
    private static final int MMSI_BASE = 200_000_000;
    private static final String END = "\r\n";
    /** Characters of AIS data in the first of two sentences; keeps a sentence within the 82 allowed. */
    private static final int FIRST_PART_LENGTH = 60;

    private NmeaSentences() {
    }

    /** One ship at one moment. Angles are true degrees; course and turn (degrees per minute) are NaN when unknown. */
    record Fix(int shipId, Instant time, double lat, double lon, double knots, double course, double heading, double turn,
               boolean accurate) {
    }

    /** Distances in whole metres from the reported position to the bow, the stern and the sides. */
    record Hull(int bow, int stern, int port, int starboard) {
    }

    static String rmc(Fix f) {
        ZonedDateTime utc = f.time().atZone(ZoneOffset.UTC);
        return sentence('$', String.format(Locale.ROOT, "GPRMC,%02d%02d%02d.%02d,A,%s,%s,%.2f,%s,%02d%02d%02d,,,A",
                utc.getHour(), utc.getMinute(), utc.getSecond(), utc.getNano() / 10_000_000,
                angle(f.lat(), 2, 'N', 'S'), angle(f.lon(), 3, 'E', 'W'), f.knots(),
                Double.isNaN(f.course()) ? "" : tenths(f.course()),
                utc.getDayOfMonth(), utc.getMonthValue(), utc.getYear() % 100));
    }

    static String hdt(Fix f) {
        return sentence('$', "GPHDT," + tenths(f.heading()) + ",T");
    }

    /** AIS message 1. {@code formatter} is VDO for the own ship of the connection, VDM for another ship. */
    static String position(String formatter, Fix f) {
        Bits bits = new Bits()
                .add(1, 6).add(0, 2).add(MMSI_BASE + f.shipId(), 30).add(0, 4)
                .add(turnCode(f.turn()), 8)
                .add(Math.round(f.knots() * 10), 10)
                .add(f.accurate() ? 1 : 0, 1)
                .add(Math.round(f.lon() * 600_000), 28)
                .add(Math.round(f.lat() * 600_000), 27)
                .add(Double.isNaN(f.course()) ? 3600 : Math.round(f.course() * 10) % 3600, 12)
                .add(Math.round(f.heading()) % 360, 9)
                .add(f.time().atZone(ZoneOffset.UTC).getSecond(), 6)
                .add(0, 2 + 3 + 1 + 19); // manoeuvre, spare, RAIM, radio status
        return sentence('!', "AI" + formatter + ",1,1,,A," + bits.payload() + ",0");
    }

    /** AIS message 5, always two sentences. The ship id is the sequence id, so two ships never share one. */
    static String shipData(String formatter, int shipId, String name, Hull hull) {
        String payload = new Bits()
                .add(5, 6).add(0, 2).add(MMSI_BASE + shipId, 30).add(2, 2).add(0, 30) // AIS version, no IMO number
                .text("", 7).text(name, 20).add(99, 8) // no call sign, type "other"
                .add(hull.bow(), 9).add(hull.stern(), 9).add(hull.port(), 6).add(hull.starboard(), 6)
                .add(1, 4).add(0, 4).add(0, 5).add(24, 5).add(60, 6).add(0, 8) // GPS, no arrival time, no draught
                .text("", 20).add(1, 1).add(0, 1)
                .payload();
        String head = "AI" + formatter + ",2,";
        return sentence('!', head + "1," + shipId + ",A," + payload.substring(0, FIRST_PART_LENGTH) + ",0")
                + sentence('!', head + "2," + shipId + ",A," + payload.substring(FIRST_PART_LENGTH) + ",2");
    }

    /** The AIS code of a rate of turn; -128 = unknown. */
    private static long turnCode(double degreesPerMinute) {
        if (Double.isNaN(degreesPerMinute)) {
            return -128;
        }
        long code = Math.min(Math.round(4.733 * Math.sqrt(Math.abs(degreesPerMinute))), 126);
        return degreesPerMinute < 0 ? -code : code;
    }

    private static String tenths(double degrees) {
        return String.format(Locale.ROOT, "%.1f", Math.round(degrees * 10) % 3600 / 10.0);
    }

    /** ddmm.mmmmm,N: rounded before it is split, so 59.999999 minutes never print as 60. */
    private static String angle(double degrees, int width, char positive, char negative) {
        long units = Math.round(Math.abs(degrees) * 60 * 100_000);
        return String.format(Locale.ROOT, "%0" + width + "d%08.5f,%c", units / 6_000_000, units % 6_000_000 / 100_000.0,
                degrees < 0 ? negative : positive);
    }

    private static String sentence(char start, String body) {
        int sum = 0;
        for (int i = 0; i < body.length(); i++) {
            sum ^= body.charAt(i);
        }
        return String.format(Locale.ROOT, "%c%s*%02X%s", start, body, sum, END);
    }

    /** The bits of an AIS message, packed six to a character. */
    private static final class Bits {

        private final StringBuilder bits = new StringBuilder(426);

        Bits add(long value, int width) {
            for (int i = width - 1; i >= 0; i--) {
                bits.append((value >> i & 1) == 1 ? '1' : '0');
            }
            return this;
        }

        /** AIS text knows only the characters 32 to 95; '@' (0) fills the rest. */
        Bits text(String text, int length) {
            for (int i = 0; i < length; i++) {
                add(i < text.length() ? text.charAt(i) % 64 : 0, 6);
            }
            return this;
        }

        String payload() {
            while (bits.length() % 6 != 0) {
                bits.append('0');
            }
            StringBuilder out = new StringBuilder(bits.length() / 6);
            for (int i = 0; i < bits.length(); i += 6) {
                int value = Integer.parseInt(bits, i, i + 6, 2);
                out.append((char) (value + (value < 40 ? 48 : 56)));
            }
            return out.toString();
        }
    }
}
