package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.service.enc.EncChart;
import com.jaworski.serialprotocol.service.enc.S57TestFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EncChartControllerTest {

    @TempDir
    Path dir;

    private MockMvc mvc(String file) {
        return MockMvcBuilders.standaloneSetup(new EncChartController(new EncChart(file, dir.resolve("enc-chart.yml")))).build();
    }

    @Test
    void theChartIsServedAndRevalidated() throws Exception {
        Path file = Files.write(dir.resolve("lake.000"), S57TestFile.lake().build());
        MockMvc mvc = mvc(file.toString());

        String eTag = mvc.perform(get("/enc-chart")).andExpect(status().isOk())
                .andExpect(content().contentType("application/json"))
                .andExpect(header().string("Cache-Control", "no-cache"))
                .andExpect(jsonPath("$.BOYLAT.objects[0].type").value("P"))
                .andReturn().getResponse().getHeader("ETag");
        mvc.perform(get("/enc-chart").header("If-None-Match", eTag)).andExpect(status().isNotModified());
    }

    @Test
    void withoutAUsableChartItIs404() throws Exception {
        mvc("").perform(get("/enc-chart")).andExpect(status().isNotFound());
        mvc(badFile()).perform(get("/enc-chart")).andExpect(status().isNotFound());
    }

    private String badFile() throws IOException {
        return Files.writeString(dir.resolve("bad.000"), "not a chart").toString();
    }
}
