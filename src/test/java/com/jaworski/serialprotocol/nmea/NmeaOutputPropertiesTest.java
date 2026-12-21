package com.jaworski.serialprotocol.nmea;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.support.ResourcePropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Reads the shipped application.properties by path: the one in src/test/resources hides it on the class path. */
class NmeaOutputPropertiesTest {

    private static final String SHIPPED = "src/main/resources/application.properties";
    private static final Map<Integer, Integer> DEFAULTS = Map.of(1, 10111, 2, 10112, 3, 10113, 4, 10114, 5, 10115, 6, 10116);

    @Configuration
    @EnableConfigurationProperties(NmeaOutputProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class)
            .withInitializer(context -> {
                try {
                    context.getEnvironment().getPropertySources().addLast(new ResourcePropertySource("file:" + SHIPPED));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });

    @Test
    void everyShipHasItsDefaultPort() {
        runner.run(context -> assertThat(context.getBean(NmeaOutputProperties.class))
                .isEqualTo(new NmeaOutputProperties(true, DEFAULTS, false)));
    }

    @Test
    void oneVariableMovesOneShip() {
        Map<Integer, Integer> moved = new HashMap<>(DEFAULTS);
        moved.put(1, 10211);
        runner.withSystemProperties("NMEA_OUTPUT_PORT_WARTA=10211").run(context ->
                assertThat(context.getBean(NmeaOutputProperties.class).ports()).isEqualTo(moved));
    }

    @ParameterizedTest
    @ValueSource(strings = {"10112", "1023", "65536", "abc"})
    void aWrongPortStopsTheStartUp(String port) {
        runner.withSystemProperties("NMEA_OUTPUT_PORT_WARTA=" + port).run(context -> assertThat(context).hasFailed());
    }

    /** The test runner clears a blank system property, so the blank value is set on the key itself. */
    @Test
    void aBlankPortStopsTheStartUp() {
        runner.withPropertyValues("nmea.output.ports.1=").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theMessageNamesTheShip() {
        runner.withSystemProperties("NMEA_OUTPUT_PORT_WARTA=80").run(context -> assertThat(context.getStartupFailure())
                .rootCause().hasMessageContaining("nmea.output.ports.1 (Warta)").hasMessageContaining("was 80"));
    }

    @Test
    void theMessageNamesBothShipsOnOnePort() {
        runner.withSystemProperties("NMEA_OUTPUT_PORT_WARTA=10112").run(context -> assertThat(context.getStartupFailure())
                .rootCause().hasMessage("nmea.output.ports.1 (Warta) and nmea.output.ports.2 (Blue Lady) have the same port 10112"));
    }

    @Test
    void everyShipAndNoOtherNeedsAPort() {
        Map<Integer, Integer> missing = new HashMap<>(DEFAULTS);
        missing.remove(6);
        assertThatThrownBy(() -> new NmeaOutputProperties(true, missing, false)).hasMessageContaining("Lady Marie");
        Map<Integer, Integer> extra = new HashMap<>(DEFAULTS);
        extra.put(7, 10117);
        assertThatThrownBy(() -> new NmeaOutputProperties(true, extra, false)).hasMessageContaining("not in Models");
    }

    @Test
    void aDisabledOutputNeedsNoPorts() {
        new ApplicationContextRunner().withUserConfiguration(Config.class).run(context ->
                assertThat(context.getBean(NmeaOutputProperties.class)).isEqualTo(new NmeaOutputProperties(false, Map.of(), false)));
    }

    /** Otherwise the application would open a port that Docker does not publish. */
    @Test
    void dockerComposeHasTheSameVariablesAndDefaults() throws IOException {
        List<String> compose = Files.readAllLines(Path.of("docker-compose.yml")).stream().map(String::strip).toList();
        List<String[]> shipped = Pattern.compile("nmea\\.output\\.ports\\.\\d=\\$\\{(\\w+):(\\d+)}")
                .matcher(Files.readString(Path.of(SHIPPED))).results().map(m -> new String[]{m.group(1), m.group(2)}).toList();
        assertThat(shipped).hasSize(6).allSatisfy(variable -> {
            String value = "${" + variable[0] + ":-" + variable[1] + "}";
            assertThat(compose).contains("- " + variable[0] + "=" + value, "- \"" + value + ":" + value + "\"");
        });
    }
}
