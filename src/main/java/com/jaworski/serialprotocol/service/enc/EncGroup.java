package com.jaworski.serialprotocol.service.enc;

import java.util.Locale;

/** Groups of chart details that can have their own threshold in {@code enc-chart.yml}. */
enum EncGroup {
    MARKS, LIGHTS, LINES, SOUNDINGS, NAMES;

    /** Name in the configuration file and in the JSON. */
    String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
