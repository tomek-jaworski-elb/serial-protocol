package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.dto.Models;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;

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

    @Test
    void aVisitorIsOfferedTheChartAndTheLogin() throws Exception {
        assertThat(page(anonymous()))
                .contains("Open the live chart", ">Log in</a>", "Log in to open track replay", "Log in to open certificates")
                .doesNotContain("Open track replay", "Open certificates", "Course records need a user account.");
    }

    @Test
    void anOperatorCanOpenTheReplayButNotTheCertificates() throws Exception {
        assertThat(page(user("op").roles("OPERATOR")))
                .contains("Open track replay", "Course records need a user account.")
                .doesNotContain(">Log in</a>", "Log in to open", "Open certificates");
    }

    @Test
    void aUserCanOpenBoth() throws Exception {
        assertThat(page(user("bob").roles("USER")))
                .contains("Open track replay", "Open certificates")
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
        String script = new ClassPathResource("static/js/about-script.js").getContentAsString(StandardCharsets.UTF_8);
        for (Models ship : Models.values()) {
            assertThat(html).contains("data-ship=\"" + ship.getId() + "\"").contains(ship.getColor());
            assertThat(script).containsPattern("(?m)^ +" + ship.getId() + ": \\{path: '");
        }
    }

    private String page(RequestPostProcessor visitor) throws Exception {
        return mockMvc.perform(get("/about").with(visitor)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
