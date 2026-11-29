package com.jaworski.serialprotocol.configuration;

import com.jaworski.serialprotocol.dto.Models;
import org.springframework.boot.context.properties.ConfigurationProperties;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Hull silhouette sizes from {@code ship-hulls.yml}, one entry per ship id of {@link Models}.
 * The rendering formula is documented in that file; a bad file stops the start-up.
 *
 * @param hulls hull per ship id
 */
@ConfigurationProperties(prefix = "ship", ignoreUnknownFields = false)
public record ShipHullProperties(Map<Integer, Hull> hulls) {

    /** All four fields are required; {@code shift} is in tenths of the hull length (see ship-hulls.yml). */
    public record Hull(Double length, Double width, Double shift, Double scale) {
        public Hull {
            check("length", length, 0, 100, false);
            check("width", width, 0, 20, false);
            check("shift", shift, -10, 10, true);
            check("scale", scale, 0, 20, false);
        }

        private static void check(String name, Double value, double min, double max, boolean minInclusive) {
            // NaN fails every comparison, so it is rejected by the same test as a range violation
            boolean ok = value != null && (minInclusive ? value >= min : value > min) && value <= max;
            if (!ok) {
                throw new IllegalArgumentException("ship hull " + name + " must be a number in "
                        + (minInclusive ? "[" : "(") + min + ", " + max + "], was " + value);
            }
        }
    }

    public ShipHullProperties {
        hulls = hulls == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(hulls));
        hulls.forEach((id, hull) -> {
            if (hull == null) {
                throw new IllegalArgumentException("ship " + id + " in ship-hulls.yml has no fields");
            }
        });
        Set<Integer> expected = Arrays.stream(Models.values()).map(Models::getId).collect(Collectors.toCollection(TreeSet::new));
        Set<Integer> missing = new TreeSet<>(expected);
        missing.removeAll(hulls.keySet());
        Set<Integer> extra = new TreeSet<>(hulls.keySet());
        extra.removeAll(expected);
        if (!missing.isEmpty() || !extra.isEmpty()) {
            throw new IllegalArgumentException("ship-hulls.yml must define exactly the ships of Models: missing ids "
                    + missing + ", unknown ids " + extra);
        }
    }

    /** What the page scripts read as {@code SHIP_HULLS[id]}: the arguments of {@code computeShipVerticesForKonva}. */
    record BrowserHull(double scale, List<Double> shipParams) {
    }

    /** {@code SHIP_HULLS} as JSON, keyed by ship id. */
    public String browserJson() {
        Map<Integer, BrowserHull> shape = new TreeMap<>();
        hulls.forEach((id, h) -> shape.put(id, new BrowserHull(h.scale(), List.of(h.length(), h.width(), h.shift()))));
        return JsonMapper.shared().writeValueAsString(shape);
    }
}
