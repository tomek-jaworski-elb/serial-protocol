package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.dto.Models;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What {@code /about} offers to a visitor and to each role, and that its script knows every ship. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "web.ui.extended=true")
@AutoConfigureMockMvc
class AboutPageTest {

    @Autowired
    private MockMvc mockMvc;

    /** The course office is gated like its menu entries. */
    @Nested
    @TestPropertySource(properties = "web.ui.extended=false")
    class WithoutTheExtendedUi {

        @Test
        void theCourseOfficeIsNotShown() throws Exception {
            assertThat(page(user("bob").roles("USER")))
                    .contains(link("/tracks", "Open track replay"))
                    .doesNotContain("course office", "/courses-service");
        }
    }

    @Test
    void aVisitorIsOfferedTheChartAndTheLogin() throws Exception {
        assertThat(page(anonymous()))
                .contains("href=\"/chart\">Open the live chart</a>", "href=\"/login\">Log in</a>",
                        link("/tracks", "Log in to open track replay"), link("/courses-service", "Log in to open certificates"))
                .doesNotContain("Open track replay", "Open certificates", "Course records need a user account.");
    }

    @Test
    void anOperatorCanOpenTheReplayButNotTheCertificates() throws Exception {
        assertThat(page(user("op").roles("OPERATOR")))
                .contains(link("/tracks", "Open track replay"), "Course records need a user account.")
                .doesNotContain(">Log in</a>", "Log in to open", "Open certificates");
    }

    @ParameterizedTest
    @ValueSource(strings = {"USER", "ADMIN"})
    void aUserAndAnAdminCanOpenBoth(String role) throws Exception {
        assertThat(page(user("bob").roles(role)))
                .contains(link("/tracks", "Open track replay"), link("/courses-service", "Open certificates"))
                .doesNotContain("Log in to open", "Course records need a user account.");
    }

    @Test
    void theMapSaysThatItIsNotLive() throws Exception {
        assertThat(page(anonymous())).contains("Illustration, not live data");
    }

    /** The script skips a ship without a route, so a new one would silently be missing from the map. */
    @Test
    void everyShipIsListedAndHasARouteInTheScript() throws Exception {
        String html = page(anonymous());
        String script = script();
        for (Models ship : Models.values()) {
            assertThat(html).contains("data-ship=\"" + ship.getId() + "\"", "data-color=\"" + ship.getColor() + "\"");
            assertThat(script).containsPattern("(?m)^ +" + ship.getId() + ": \\{path: '");
        }
    }

    /** The ships are drawn in the scale of the map, from the same sizes as on the live chart. */
    @Test
    void theHullsAreThoseOfTheLiveChart() throws Exception {
        Pattern hulls = Pattern.compile("const SHIP_HULLS = .*");
        String about = hulls.matcher(page(anonymous())).results().findFirst().orElseThrow().group();
        assertThat(about).contains("shipParams");
        assertThat(mockMvc.perform(get("/chart")).andReturn().getResponse().getContentAsString()).contains(about);
        assertThat(script()).contains("SHIP_HULLS[id]", "computeShipVerticesForKonva(0, 0, scale,");
    }

    /** The script looks a chapter up by its data-view; an unknown one would stop the map there. */
    @Test
    void everyChapterHasAViewAndAStatusInTheScript() throws Exception {
        String script = script();
        List<String> chapters = Pattern.compile("data-view=\"(\\w+)\"").matcher(page(anonymous())).results().map(m -> m.group(1)).toList();
        assertThat(chapters).hasSize(5).allSatisfy(chapter -> assertThat(script)
                .containsPattern("(?m)^ +" + chapter + ": \\{at: ").containsPattern("(?m)^ +" + chapter + ": \\(\\) => "));
    }

    private static String link(String href, String text) {
        return "href=\"" + href + "\"><span>" + text + "</span></a>";
    }

    private static String script() throws IOException {
        return new ClassPathResource("static/js/about-script.js").getContentAsString(StandardCharsets.UTF_8);
    }

    private String page(RequestPostProcessor visitor) throws Exception {
        return mockMvc.perform(get("/about").with(visitor)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
