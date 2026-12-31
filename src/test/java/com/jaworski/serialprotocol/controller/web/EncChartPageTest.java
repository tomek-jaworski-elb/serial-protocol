package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.service.enc.EncChart;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What {@code /chart}, {@code /tracks} and {@code /about} tell the browser about the ENC chart: drawn, unusable, or none. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "chart.map.file=")
@AutoConfigureMockMvc
class EncChartPageTest {

    private static final String HIDDEN_NOTICE = "id=\"encChartError\"[^>]*hidden";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EncChart encChart;

    @ParameterizedTest
    @ValueSource(strings = {"/chart", "/tracks", "/about"})
    void aUsableChartIsDrawnAndTheImageIsNotPreloaded(String url) throws Exception {
        chart(Optional.of(new byte[0]), Optional.empty());
        assertThat(page(url)).contains("const ENC_CHART = true").containsPattern(HIDDEN_NOTICE).doesNotContain("rel=\"preload\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/chart", "/tracks", "/about"})
    void anUnusableChartShowsTheImageAndTheNoticeWithoutTheReason(String url) throws Exception {
        chart(Optional.empty(), Optional.of("it is not a readable regular file"));
        assertThat(page(url)).contains("const ENC_CHART = false", "id=\"encChartError\"", "rel=\"preload\"")
                .doesNotContainPattern(HIDDEN_NOTICE).doesNotContain("not a readable regular file");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/chart", "/tracks", "/about"})
    void withoutAChartThePageIsAsBefore(String url) throws Exception {
        chart(Optional.empty(), Optional.empty());
        assertThat(page(url)).contains("const ENC_CHART = false", "rel=\"preload\"").containsPattern(HIDDEN_NOTICE);
    }

    private void chart(Optional<byte[]> json, Optional<String> failure) {
        when(encChart.json()).thenReturn(json);
        when(encChart.failure()).thenReturn(failure);
    }

    private String page(String url) throws Exception {
        return mockMvc.perform(get(url).with(httpBasic("user", "user"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
