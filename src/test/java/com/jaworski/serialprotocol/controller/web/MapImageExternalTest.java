package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.configuration.ChartMapProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The app started with chart.map.file set to a generated 2666x4000 PNG. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class MapImageExternalTest {

    private static final Path MAP;

    static {
        try {
            MAP = Files.createTempFile("chart-map", ".png");
            MAP.toFile().deleteOnExit();
            ImageIO.write(new BufferedImage(ChartMapProperties.MAP_WIDTH, ChartMapProperties.MAP_HEIGHT,
                    BufferedImage.TYPE_BYTE_GRAY), "png", MAP.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void map(DynamicPropertyRegistry registry) {
        registry.add("chart.map.file", MAP::toString);
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void servesTheFileAnonymouslyAndAnswers304() throws Exception {
        var result = mockMvc.perform(get("/map-image"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"))
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andExpect(header().exists(HttpHeaders.LAST_MODIFIED))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"))
                .andReturn();
        String etag = result.getResponse().getHeader(HttpHeaders.ETAG);
        mockMvc.perform(get("/map-image").header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified());
    }

    @Test
    void pagesPointAtTheExternalMap() throws Exception {
        for (RequestBuilder req : new RequestBuilder[]{get("/chart"), get("/about"), get("/tracks").with(httpBasic("user", "user"))}) {
            String html = mockMvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(html).contains("/map-image?v=").doesNotContain("MapaSilm_2666x4000.avif");
        }
    }

    @Test
    void aVanishedFileIs404WithAWarning(CapturedOutput output) throws Exception {
        Path moved = MAP.resolveSibling(MAP.getFileName() + ".moved");
        Files.move(MAP, moved);
        try {
            mockMvc.perform(get("/map-image")).andExpect(status().isNotFound());
            assertThat(output).contains("is gone or changed since start-up");
        } finally {
            Files.move(moved, MAP);
        }
    }

    @Test
    void aFileReplacedAfterStartUpIsNotServedUnchecked(CapturedOutput output) throws Exception {
        byte[] original = Files.readAllBytes(MAP);
        FileTime originalTime = Files.getLastModifiedTime(MAP);
        // a wrong-size image dropped over the validated one while the app runs
        ImageIO.write(new BufferedImage(100, 50, BufferedImage.TYPE_BYTE_GRAY), "png", MAP.toFile());
        try {
            mockMvc.perform(get("/map-image")).andExpect(status().isNotFound());
            assertThat(output).contains("is gone or changed since start-up");
        } finally {
            Files.write(MAP, original);
            Files.setLastModifiedTime(MAP, originalTime);
        }
        mockMvc.perform(get("/map-image")).andExpect(status().isOk());
    }
}
