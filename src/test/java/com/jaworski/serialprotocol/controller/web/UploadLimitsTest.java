package com.jaworski.serialprotocol.controller.web;

import com.jaworski.serialprotocol.configuration.SyncProperties;
import com.jaworski.serialprotocol.repository.custom.TrainerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The sync import's 2 GB limit is its own raw-body property; the global multipart limit that
 * guards photo uploads stays at 10 MB. The test {@code application.properties} replaces main's,
 * so both values are read from the real {@code src/main} file and applied to a real server,
 * where an 11 MB photo must be refused and a small one stored.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UploadLimitsTest {

  private static final Properties MAIN = mainProperties();

  @LocalServerPort
  private int port;
  @Autowired
  private SyncProperties syncProperties;
  @Autowired
  private TrainerRepository trainers;

  private static Properties mainProperties() {
    try {
      for (Resource resource : new PathMatchingResourcePatternResolver().getResources("classpath*:application.properties")) {
        if (!resource.getURL().toString().contains("test-classes")) {
          Properties properties = new Properties();
          try (InputStream in = resource.getInputStream()) {
            properties.load(in);
          }
          return properties;
        }
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    throw new IllegalStateException("main application.properties not on the classpath");
  }

  @DynamicPropertySource
  static void multipartLimitsOfTheRealConfiguration(DynamicPropertyRegistry registry) {
    registry.add("spring.servlet.multipart.max-file-size", () -> MAIN.getProperty("spring.servlet.multipart.max-file-size"));
    registry.add("spring.servlet.multipart.max-request-size", () -> MAIN.getProperty("spring.servlet.multipart.max-request-size"));
  }

  @Test
  void theSyncImportLimitIsTwoGigabytesAndTheMultipartLimitsStayAtTenMegabytes() {
    assertThat(MAIN.getProperty("sync.max-file-size")).isEqualTo("2GB");
    assertThat(MAIN.getProperty("spring.servlet.multipart.max-file-size")).isEqualTo("10MB");
    assertThat(MAIN.getProperty("spring.servlet.multipart.max-request-size")).isEqualTo("10MB");
    assertThat(syncProperties.getMaxFileSize()).as("the default the class carries when nothing sets it")
        .isEqualTo(DataSize.ofGigabytes(2));
  }

  @Test
  void aPhotoOverTenMegabytesIsRefusedAndASmallOneIsStored() throws Exception {
    HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    String auth = "Basic " + Base64.getEncoder().encodeToString("user:user".getBytes(StandardCharsets.UTF_8));
    String page = client.send(HttpRequest.newBuilder(URI.create(url("/trainer-service")))
        .header("Authorization", auth).GET().build(), HttpResponse.BodyHandlers.ofString()).body();
    Matcher csrf = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"|value=\"([^\"]+)\"[^>]*name=\"_csrf\"").matcher(page);
    assertThat(csrf.find()).as("the page carries a CSRF token").isTrue();
    String token = csrf.group(1) != null ? csrf.group(1) : csrf.group(2);

    post(client, auth, token, "SmallPhoto", new byte[1024]);
    post(client, auth, token, "BigPhoto", new byte[11 * 1024 * 1024]);

    assertThat(trainers.findAll()).extracting("name").contains("SmallPhoto").doesNotContain("BigPhoto");
  }

  private void post(HttpClient client, String auth, String token, String name, byte[] photo) throws Exception {
    String boundary = "----limits" + System.nanoTime();
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    field(body, boundary, "name", name);
    field(body, boundary, "surname", "Tester");
    body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"imageFiles\"; filename=\"p.jpg\"\r\n"
        + "Content-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
    body.write(photo);
    body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    client.send(HttpRequest.newBuilder(URI.create(url("/trainer-service/add")))
        .header("Authorization", auth).header("X-CSRF-TOKEN", token)
        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
        .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(), HttpResponse.BodyHandlers.discarding());
  }

  private static void field(ByteArrayOutputStream body, String boundary, String name, String value) throws IOException {
    body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n")
        .getBytes(StandardCharsets.UTF_8));
  }

  private String url(String path) {
    return "http://localhost:" + port + path;
  }
}
