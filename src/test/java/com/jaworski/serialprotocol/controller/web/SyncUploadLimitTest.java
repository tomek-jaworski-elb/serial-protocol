package com.jaworski.serialprotocol.controller.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.FileSystemUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The import upload is bounded by {@code sync.max-file-size} and leaves nothing in the work dir when refused. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"sync.backup-dir=target/sync-limit-backups", "sync.work-dir=target/sync-limit-work",
    "sync.max-file-size=1KB"})
class SyncUploadLimitTest {

  @Autowired
  private MockMvc mockMvc;
  @LocalServerPort
  private int port;
  @Value("${sync.work-dir}")
  private Path workDir;

  @BeforeEach
  void cleanWorkDir() throws IOException {
    FileSystemUtils.deleteRecursively(workDir);
    Files.createDirectories(workDir);
  }

  private static String auth() {
    return "Basic " + Base64.getEncoder().encodeToString("user:user".getBytes());
  }

  private void assertWorkDirEmpty() throws IOException {
    try (var entries = Files.list(workDir)) {
      assertThat(entries).isEmpty();
    }
  }

  @Test
  void aBodyThatAnnouncesTooMuchIsRefusedBeforeItIsRead() throws Exception {
    mockMvc.perform(post("/sync/import").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth())
            .contentType(MediaType.APPLICATION_OCTET_STREAM).content(new byte[2048]))
        .andExpect(status().isContentTooLarge())
        .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("larger than the allowed")));
    assertWorkDirEmpty();
  }

  /**
   * A real chunked request has no Content-Length, so the up-front check cannot refuse it and only
   * the bound on the bytes actually read does; MockMvc always derives a length from the content.
   */
  @Test
  void aChunkedBodyWithNoAnnouncedLengthIsStillCutOffAndRemoved() throws Exception {
    HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    String page = client.send(HttpRequest.newBuilder(URI.create(url("/trainer-service")))
        .header(HttpHeaders.AUTHORIZATION, auth()).GET().build(), HttpResponse.BodyHandlers.ofString()).body();
    Matcher csrf = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"|value=\"([^\"]+)\"[^>]*name=\"_csrf\"")
        .matcher(page);
    assertThat(csrf.find()).as("the page carries a CSRF token").isTrue();
    String token = csrf.group(1) != null ? csrf.group(1) : csrf.group(2);

    HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(url("/sync/import")))
        .header(HttpHeaders.AUTHORIZATION, auth()).header("X-CSRF-TOKEN", token)
        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE)
        .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(new byte[2048]))).build(),
        HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(413);
    assertThat(response.body()).contains("larger than the allowed");
    assertWorkDirEmpty();
  }

  private String url(String path) {
    return "http://localhost:" + port + path;
  }

  @Test
  void aBodyWithinTheLimitIsStaged() throws Exception {
    mockMvc.perform(post("/sync/import").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth())
            .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Sync-File-Name", "small.sync")
            .content(new byte[1024]))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.location").value(org.hamcrest.Matchers.startsWith("/sync/import/")));
  }
}
