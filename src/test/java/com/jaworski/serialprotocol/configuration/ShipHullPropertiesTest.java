package com.jaworski.serialprotocol.configuration;

import com.jaworski.serialprotocol.dto.Models;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The shipped file must bind; the values themselves are deliberately not asserted, the file is meant to be edited. */
class ShipHullPropertiesTest {

    @Configuration
    @EnableConfigurationProperties(ShipHullProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    private static final String OK = "ship.hulls.%d.length=10,ship.hulls.%<d.width=2,ship.hulls.%<d.shift=0,ship.hulls.%<d.scale=2";

    /** Properties of a full, valid set (all Models ids) with one line replaced or added. */
    private ApplicationContextRunner withAll(String... extra) {
        String[] all = Arrays.stream(Models.values()).map(Models::getId)
                .flatMap(id -> Arrays.stream(OK.formatted(id).split(","))).toArray(String[]::new);
        return runner.withPropertyValues(all).withPropertyValues(extra);
    }

    @Test
    void theShippedFileBindsAndCoversEveryModel() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.config.import=classpath:ship-hulls.yml")
                .withUserConfiguration(Config.class)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    Set<Integer> ids = ctx.getBean(ShipHullProperties.class).hulls().keySet();
                    assertThat(ids).isEqualTo(Arrays.stream(Models.values()).map(Models::getId).collect(Collectors.toSet()));
                });
    }

    @Test
    void aFullSetBinds() {
        withAll().run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void aMissingShipFails() {
        runner.withPropertyValues("ship.hulls.1.length=10", "ship.hulls.1.width=2", "ship.hulls.1.shift=0", "ship.hulls.1.scale=2")
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasStackTraceContaining("missing ids"));
    }

    @Test
    void anExtraShipFailsAndIsNamed() {
        withAll("ship.hulls.7.length=10", "ship.hulls.7.width=2", "ship.hulls.7.shift=0", "ship.hulls.7.scale=2")
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasStackTraceContaining("unknown ids [7]"));
    }

    @ParameterizedTest
    @CsvSource({"length,0", "length,-1", "length,101", "length,NaN", "length,Infinity", "length,-Infinity",
            "width,0", "width,21", "width,NaN", "scale,0", "scale,21", "scale,NaN",
            "shift,11", "shift,-11", "shift,NaN"})
    void aBadValueFailsAndNamesTheField(String field, String value) {
        withAll("ship.hulls.1." + field + "=" + value)
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasStackTraceContaining("ship hull " + field + " must"));
    }

    @Test
    void aNonNumberFailsAndNamesTheField() {
        withAll("ship.hulls.1.length=abc").run(ctx -> assertThat(ctx).hasFailed().getFailure()
                .hasStackTraceContaining("ship.hulls.1.length").hasStackTraceContaining("abc"));
    }

    @ParameterizedTest
    @CsvSource({"length,100", "width,20", "scale,20", "shift,10", "shift,-10"})
    void theBoundariesAreAccepted(String field, String value) {
        withAll("ship.hulls.1." + field + "=" + value).run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void aTypoedFieldFails() {
        withAll("ship.hulls.1.shfit=1").run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void aMissingFieldFailsAndNamesTheField() {
        // withAll sets scale for ship 1; a ship defined without it must fail
        runner.withPropertyValues(Arrays.stream(Models.values()).map(Models::getId)
                        .flatMap(id -> Arrays.stream(OK.formatted(id).split(",")))
                        .filter(p -> !p.equals("ship.hulls.1.scale=2")).toArray(String[]::new))
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasStackTraceContaining("ship hull scale must"));
    }

    @Test
    void anEmptyEntryFails() {
        // ship 5 has no fields at all, only an empty value
        runner.withPropertyValues(Arrays.stream(Models.values()).map(Models::getId).filter(id -> id != 5)
                        .flatMap(id -> Arrays.stream(OK.formatted(id).split(","))).toArray(String[]::new))
                .withPropertyValues("ship.hulls.5=")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void aNullEntryIsRejectedAndNamed() {
        var hulls = new HashMap<Integer, ShipHullProperties.Hull>();
        Arrays.stream(Models.values()).forEach(m -> hulls.put(m.getId(), new ShipHullProperties.Hull(3.5, 1.0, -1.0, 2.0)));
        hulls.put(5, null);
        assertThatThrownBy(() -> new ShipHullProperties(hulls)).hasMessageContaining("ship 5");
    }

    @Test
    void theHullsAreUnmodifiable() {
        withAll().run(ctx -> assertThatThrownBy(() -> ctx.getBean(ShipHullProperties.class).hulls().clear())
                .isInstanceOf(UnsupportedOperationException.class));
    }

    /** Hulls bound the way production does: the jar's file, then an optional file from the given directory. */
    private Map<Integer, ShipHullProperties.Hull> bind(Path dir) {
        var bound = new AtomicReference<Map<Integer, ShipHullProperties.Hull>>();
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.config.import=classpath:ship-hulls.yml,optional:file:"
                        + dir.toString().replace('\\', '/') + "/ship-hulls.yml")
                .withUserConfiguration(Config.class)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    bound.set(ctx.getBean(ShipHullProperties.class).hulls());
                });
        return bound.get();
    }

    @Test
    void aMissingOverrideFileKeepsTheShippedValues(@TempDir Path dir) {
        var baseline = bind(dir);
        assertThat(baseline).hasSize(Models.values().length);
        assertThat(bind(dir.resolve("nowhere"))).isEqualTo(baseline);
    }

    @Test
    void aPartialOverrideChangesOnlyTheListedFields(@TempDir Path dir) throws Exception {
        var baseline = bind(dir);
        Files.writeString(dir.resolve("ship-hulls.yml"), """
                ship:
                  hulls:
                    5: { shift: 3 }
                    1: { length: 20 }
                """);
        var merged = bind(dir);

        var h1 = baseline.get(1);
        var h5 = baseline.get(5);
        assertThat(merged.get(1)).isEqualTo(new ShipHullProperties.Hull(20.0, h1.width(), h1.shift(), h1.scale()));
        assertThat(merged.get(5)).isEqualTo(new ShipHullProperties.Hull(h5.length(), h5.width(), 3.0, h5.scale()));
        baseline.keySet().stream().filter(id -> id != 1 && id != 5)
                .forEach(id -> assertThat(merged.get(id)).isEqualTo(baseline.get(id)));
    }

    @Test
    void browserJsonHasTheShapeThePageReads() {
        var hulls = new HashMap<Integer, ShipHullProperties.Hull>();
        Arrays.stream(Models.values()).forEach(m -> hulls.put(m.getId(), new ShipHullProperties.Hull(3.5, 1.0, -1.0, 2.0)));
        String json = new ShipHullProperties(hulls).browserJson();
        assertThat(json).startsWith("{\"1\":{\"scale\":2.0,\"shipParams\":[3.5,1.0,-1.0]},\"2\":").endsWith("}}");
    }
}
