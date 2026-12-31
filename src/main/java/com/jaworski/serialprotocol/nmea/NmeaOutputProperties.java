package com.jaworski.serialprotocol.nmea;

import com.jaworski.serialprotocol.dto.Models;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.HashMap;
import java.util.Map;

/**
 * Settings of the NMEA/AIS output. When it is enabled, a wrong port stops the start-up: with two ships on one port a
 * pilot would see the wrong ship as the own ship.
 *
 * @param enabled        whether the ports are opened; off here so that tests open none, application.properties turns it on
 * @param ports          the TCP port of every ship, by the id of {@link Models}
 * @param fullScaleSpeed send the speed of the full-scale ship, as the frame and {@code /chart} have it, instead of
 *                       the model's real speed; vectors are then 4.9 (1:24) or 4 (1:16) times too long for the model's positions
 */
@ConfigurationProperties(prefix = "nmea.output")
public record NmeaOutputProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue Map<Integer, Integer> ports,
        @DefaultValue("false") boolean fullScaleSpeed) {

    public NmeaOutputProperties {
        if (enabled) {
            Map<Integer, Models> owners = new HashMap<>();
            for (Models ship : Models.values()) {
                Integer port = ports.get(ship.getId());
                if (port == null || port < 1024 || port > 65535) {
                    throw new IllegalArgumentException(key(ship) + " must be a port from 1024 to 65535, was " + port);
                }
                Models other = owners.put(port, ship);
                if (other != null) {
                    throw new IllegalArgumentException(key(other) + " and " + key(ship) + " have the same port " + port);
                }
            }
            if (ports.size() != owners.size()) {
                throw new IllegalArgumentException("nmea.output.ports has an id that is not in Models: " + ports.keySet());
            }
        }
    }

    private static String key(Models ship) {
        return "nmea.output.ports." + ship.getId() + " (" + ship.getName() + ")";
    }
}
