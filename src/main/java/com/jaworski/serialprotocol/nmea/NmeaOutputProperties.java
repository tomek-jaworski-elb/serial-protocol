package com.jaworski.serialprotocol.nmea;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the NMEA/AIS output.
 *
 * @param enabled        whether the ports are opened; off here so that tests open none, application.properties turns it on
 * @param basePort       the port of a ship is this plus its id
 * @param fullScaleSpeed send the speed of the full-scale ship, as the frame and {@code /chart} have it, instead of
 *                       the model's real speed; vectors are then 4.9 times too long for the model's positions
 */
@ConfigurationProperties(prefix = "nmea.output")
@Validated
public record NmeaOutputProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("10110") @Min(1024) @Max(65529) int basePort,
        @DefaultValue("false") boolean fullScaleSpeed) {
}
