package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.service.enc.EncChart;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** The ENC chart ({@code chart.enc.file}) the pages draw; 404 when there is none. Public, like {@code /chart}. */
@Controller
@RequiredArgsConstructor
public class EncChartController {

    private final EncChart encChart;

    @GetMapping("/enc-chart")
    public ResponseEntity<byte[]> encChart() {
        // Spring answers a GET with 304 itself when If-None-Match matches
        return encChart.json()
                .map(json -> ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .eTag(encChart.eTag())
                        .cacheControl(CacheControl.noCache())
                        .body(json))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
