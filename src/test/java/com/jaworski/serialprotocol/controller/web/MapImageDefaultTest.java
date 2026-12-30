package com.jaworski.serialprotocol.controller.web;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** No chart.map.file: the bundled map, /map-image is 404. */
// pinned: an exported CHART_MAP_FILE would otherwise bind through relaxed binding
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "chart.map.file=")
@AutoConfigureMockMvc
class MapImageDefaultTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void mapImageIs404() throws Exception {
        mockMvc.perform(get("/map-image")).andExpect(status().isNotFound());
    }

    @Test
    void pagesKeepTheBundledMap() throws Exception {
        for (RequestBuilder req : new RequestBuilder[]{get("/chart"), get("/about"), get("/tracks").with(httpBasic("user", "user"))}) {
            String html = mockMvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(html).contains("type=\"image/avif\"")
                    .containsPattern("const MAP_IMAGE_URL = null").doesNotContain("/map-image?v=")
                    .containsPattern("id=\"mapLoadError\"[^>]*hidden");
        }
    }
}
