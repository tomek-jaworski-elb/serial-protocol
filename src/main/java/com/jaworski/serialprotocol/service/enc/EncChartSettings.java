package com.jaworski.serialprotocol.service.enc;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;

/**
 * Thresholds of {@code enc-chart.yml}. Not read through {@code spring.config.import}, which stops the start-up on
 * broken YAML: here a mistake costs only the value it is in.
 *
 * @param detail coefficient of everything without a value in {@code groups}
 */
@Slf4j
record EncChartSettings(double detail, Map<EncGroup, Double> groups) {

    private static final int MAX = 10;
    private static final String DETAIL = "detail";
    private static final String GROUPS = "groups";

    /** The shipped values, overridden one by one by {@code override} when that file exists. */
    static EncChartSettings load(Path override) {
        // the shipped file is the only place that states the default, so there is nothing to fall back to
        EncChartSettings shipped = parse(new ClassPathResource("enc-chart.yml"), "enc-chart.yml",
                new EncChartSettings(Double.NaN, Map.of()));
        if (!Files.exists(override)) {
            return shipped;
        }
        String file = override.toAbsolutePath().normalize().toString();
        try {
            EncChartSettings settings = parse(new FileSystemResource(override), file, shipped);
            log.info("ENC chart thresholds {}: {}", file, settings);
            return settings;
        } catch (RuntimeException e) {
            log.error("ENC chart thresholds {} are ignored, the shipped ones are used: {}", file, e.getMessage());
            return shipped;
        }
    }

    double coefficient(EncGroup group) {
        return group == null ? detail : groups.getOrDefault(group, detail);
    }

    private static EncChartSettings parse(Resource yaml, String file, EncChartSettings fallback) {
        var factory = new YamlPropertiesFactoryBean();
        factory.setResources(yaml);
        Properties properties = factory.getObject();

        double detail = fallback.detail;
        Map<EncGroup, Double> groups = new EnumMap<>(EncGroup.class);
        groups.putAll(fallback.groups);
        // not stringPropertyNames(): YAML numbers are kept as numbers and it would skip them
        for (Map.Entry<Object, Object> entry : properties.entrySet()) {
            String name = entry.getKey().toString();
            String text = entry.getValue().toString();
            EncGroup group = group(name);
            if (group == null && !name.equals(DETAIL)) {
                // "groups:" with every line below it commented out is fine
                if (!name.equals(GROUPS) || !text.isEmpty()) {
                    log.error("ENC chart thresholds {}: '{}' is not a known setting and is ignored", file, name);
                }
                continue;
            }
            double value = number(text);
            // NaN fails every comparison
            if (!(value > 0 && value <= MAX)) {
                log.error("ENC chart thresholds {}: {} must be a number above 0 and up to {} (with a dot), was '{}'; it is ignored",
                        file, name, MAX, text);
            } else if (group == null) {
                detail = value;
            } else {
                groups.put(group, value);
            }
        }
        return new EncChartSettings(detail, groups);
    }

    private static EncGroup group(String name) {
        for (EncGroup g : EncGroup.values()) {
            if (name.equals(GROUPS + "." + g.key())) {
                return g;
            }
        }
        return null;
    }

    private static double number(String text) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }
}
