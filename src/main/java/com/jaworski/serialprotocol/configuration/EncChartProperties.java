package com.jaworski.serialprotocol.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Optional ENC chart ({@code chart.enc.file}, env {@code CHART_ENC_FILE}), checked and read by
 * {@link com.jaworski.serialprotocol.service.enc.EncChart}.
 *
 * @param file S-57 base cell ({@code .000}); null or blank = none
 */
@ConfigurationProperties(prefix = "chart.enc")
public record EncChartProperties(String file) {
}
