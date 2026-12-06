package com.jaworski.serialprotocol.configuration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChartMapPropertiesTest {

    @TempDir
    Path dir;

    @Configuration
    @EnableConfigurationProperties(ChartMapProperties.class)
    static class Config {
    }

    private Path image(String name, String format, int w, int h) throws IOException {
        Path p = dir.resolve(name);
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), format, p.toFile());
        return p;
    }

    @Test
    void validJpegAndPngAreAccepted() throws IOException {
        var jpg = new ChartMapProperties(image("a.jpg", "jpg", ChartMapProperties.MAP_WIDTH, ChartMapProperties.MAP_HEIGHT).toString());
        var png = new ChartMapProperties(image("a.png", "png", ChartMapProperties.MAP_WIDTH, ChartMapProperties.MAP_HEIGHT).toString());
        assertThat(jpg.mediaType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(png.mediaType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(jpg.imageUrl()).startsWith("/map-image?v=");
    }

    @Test
    void contentDecidesNotTheExtension() throws IOException {
        Path p = image("really-png.jpg", "png", ChartMapProperties.MAP_WIDTH, ChartMapProperties.MAP_HEIGHT);
        assertThat(new ChartMapProperties(p.toString()).mediaType()).isEqualTo(MediaType.IMAGE_PNG);
    }

    @Test
    void wrongSizeIsRejectedWithTheActualSize() throws IOException {
        Path p = image("small.png", "png", 100, 50);
        assertThatThrownBy(() -> new ChartMapProperties(p.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("100x50").hasMessageContaining("2666x4000")
                .hasMessageContaining(p.toAbsolutePath().normalize().toString())
                .hasMessageContaining("CHART_MAP_FILE");
    }

    @Test
    void textGifMissingAndDirectoryAreRejected() throws IOException {
        Path text = dir.resolve("t.jpg");
        Files.writeString(text, "not an image");
        Path gif = image("g.gif", "gif", 10, 10);
        assertThatThrownBy(() -> new ChartMapProperties(text.toString())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("JPEG or PNG");
        assertThatThrownBy(() -> new ChartMapProperties(gif.toString())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("gif").hasMessageContaining("JPEG or PNG");
        assertThatThrownBy(() -> new ChartMapProperties(dir.resolve("missing.jpg").toString()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a readable regular file");
        assertThatThrownBy(() -> new ChartMapProperties(dir.toString()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a readable regular file");
    }

    @Test
    void anInvalidPathAndATruncatedImageAreRejectedWithTheRemedy() throws IOException {
        assertThatThrownBy(() -> new ChartMapProperties("a\0b.png")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a valid path").hasMessageContaining("CHART_MAP_FILE");
        Path whole = image("whole.png", "png", 10, 10);
        Path truncated = dir.resolve("truncated.png");
        Files.write(truncated, Arrays.copyOf(Files.readAllBytes(whole), 20));
        assertThatThrownBy(() -> new ChartMapProperties(truncated.toString())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot be read as an image").hasMessageContaining("CHART_MAP_FILE");
    }

    @Test
    void nullAndBlankMeanBundledMap() {
        for (String v : new String[]{null, "", "   "}) {
            var p = new ChartMapProperties(v);
            assertThat(p.file()).isEmpty();
            assertThat(p.imageUrl()).isNull();
        }
    }

    @Test
    void theBundledMapPasses() throws IOException {
        Path bundled = new ClassPathResource("static/img/MapaSilm_2666x4000.jpg").getFile().toPath();
        assertThat(new ChartMapProperties(bundled.toString()).mediaType()).isEqualTo(MediaType.IMAGE_JPEG);
    }

    @Test
    void javaAndJsSizeConstantsAgree() throws IOException {
        String js = new ClassPathResource("static/js/common/map-image.js").getContentAsString(StandardCharsets.UTF_8);
        assertThat(constant(js, "MAP_WIDTH")).isEqualTo(ChartMapProperties.MAP_WIDTH);
        assertThat(constant(js, "MAP_HEIGHT")).isEqualTo(ChartMapProperties.MAP_HEIGHT);
    }

    private static int constant(String js, String name) {
        Matcher m = Pattern.compile("const " + name + "\\s*=\\s*(\\d+);").matcher(js);
        assertThat(m.find()).as(name).isTrue();
        return Integer.parseInt(m.group(1));
    }

    @Test
    void aBadFileFailsBindingAndBlankBinds() throws IOException {
        Path bad = image("bad.png", "png", 10, 10);
        new ApplicationContextRunner().withUserConfiguration(Config.class)
                .withPropertyValues("chart.map.file=" + bad)
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure()).hasStackTraceContaining("10x10");
                });
        new ApplicationContextRunner().withUserConfiguration(Config.class)
                .withPropertyValues("chart.map.file=")
                .run(ctx -> assertThat(ctx.getBean(ChartMapProperties.class).file()).isEmpty());
    }
}
