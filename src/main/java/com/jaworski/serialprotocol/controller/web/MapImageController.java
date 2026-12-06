package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.configuration.ChartMapProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.time.Instant;

/**
 * Serves the external chart map ({@code chart.map.file}); 404 when there is none, or when the file is gone or no longer
 * the one validated at start-up (a restart validates a replaced file).
 */
@Slf4j
@Controller
@RequiredArgsConstructor
public class MapImageController {

    private final ChartMapProperties chartMap;

    @GetMapping("/map-image")
    public ResponseEntity<Resource> mapImage() {
        if (chartMap.file().isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        var path = chartMap.file().get();
        if (!chartMap.isUnchangedSinceStartUp()) {
            log.warn("External chart map {} is gone or changed since start-up; restart the app to validate it. Answering 404", path);
            return ResponseEntity.notFound().build();
        }
        // Spring answers a GET with 304 itself when If-None-Match / If-Modified-Since match these validators
        return ResponseEntity.ok()
                .contentType(chartMap.mediaType())
                .lastModified(Instant.ofEpochMilli(chartMap.lastModifiedMillis()))
                .eTag("\"" + chartMap.size() + "-" + chartMap.lastModifiedMillis() + "\"")
                .cacheControl(CacheControl.noCache())
                .body(new FileSystemResource(path));
    }
}
