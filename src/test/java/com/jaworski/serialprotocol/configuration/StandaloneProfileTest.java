package com.jaworski.serialprotocol.configuration;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The standalone profile on top of main's {@code application.properties}, as a real start reads them.
 * The test {@code application.properties} replaces main's on the test classpath, so the configuration is
 * read from the source tree instead ({@code spring.config.location}, relative to the module directory
 * Surefire runs in); {@link #readsMainsPropertiesFile()} fails if that ever stops working. The other
 * properties keep the test off real ports and off the developer's own files; none of them is about storage.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.config.location=file:src/main/resources/",
    "server.ssl.enabled=false",
    "server.http.redirect.enabled=false",
    "udp.server.enabled=false",
    "nmea.output.enabled=false",
    "custom.security.bcrypt-strength=4",
    "server.tomcat.accesslog.enabled=false",
    "chart.enc.file=",
    "chart.map.file=",
    "sync.backup-dir=target/standalone-test/sync-backups",
    "sync.work-dir=target/standalone-test/sync-work",
    "images.thumbnail.backfill-on-start=false"})
@AutoConfigureMockMvc
@ActiveProfiles("standalone")
@ExtendWith(OutputCaptureExtension.class)
class StandaloneProfileTest {

  @Autowired
  private MockMvc mockMvc;
  @Autowired
  private DataSource dataSource;
  @Autowired
  private ObjectProvider<Flyway> flyway;
  @Autowired
  private Environment environment;
  @Autowired
  private JdbcTemplate jdbcTemplate;
  @Autowired
  private StandaloneModeNotice notice;

  @Test
  void startsOnH2WithoutFlyway() {
    assertThat(dataSource).isInstanceOf(HikariDataSource.class);
    assertThat(((HikariDataSource) dataSource).getJdbcUrl()).startsWith("jdbc:h2:mem:standalone");
    assertThat(flyway.getIfAvailable()).isNull();
  }

  @Test
  void readsMainsPropertiesFile() {
    // Set only in src/main/resources/application.properties: without it the test would silently run on test properties.
    assertThat(environment.getProperty("spring.flyway.baseline-version")).isEqualTo("1");
  }

  @Test
  void chartOpensWithoutLogin() throws Exception {
    mockMvc.perform(get("/chart")).andExpect(status().isOk());
  }

  @Test
  void seededUserOpensTracksWithoutAForcedChange() throws Exception {
    mockMvc.perform(get("/tracks").with(httpBasic("user", "user"))).andExpect(status().isOk());
  }

  @Test
  void customDomainMenuIsHidden() throws Exception {
    String html = page("/name-service", "user");
    assertThat(html).contains("href=\"/name-service\"").doesNotContain("href=\"/courses-service\"");
  }

  @Test
  void syncAndUsersMenuIsHidden() throws Exception {
    String html = page("/name-service", "admin");
    assertThat(html).contains("href=\"/name-service\"").doesNotContain("href=\"/sync\"", "href=\"/admin/users\"");
  }

  @Test
  void hiddenPagesStillAnswerByUrl() throws Exception {
    // D4, D8: only the menu entries are hidden, the pages stay reachable for their roles.
    mockMvc.perform(get("/sync").with(httpBasic("admin", "admin"))).andExpect(status().isOk());
    mockMvc.perform(get("/admin/users").with(httpBasic("admin", "admin"))).andExpect(status().isOk());
    mockMvc.perform(get("/courses-service").with(httpBasic("user", "user"))).andExpect(status().isOk());
  }

  @Test
  void startUpSaysTheDataIsLostOnStop(CapturedOutput output) {
    int before = output.getOut().length();
    notice.announce();
    assertThat(output.getOut().substring(before)).contains("Standalone mode: in-memory H2, all data and password changes are lost");
  }

  @Test
  void connectionsArePinnedToUtc() {
    // The init SQL is the real check: on a JVM already in UTC the offset below is +00:00 without it.
    assertThat(((HikariDataSource) dataSource).getConnectionInitSql()).isEqualTo("SET TIME ZONE '+00:00'");
    OffsetDateTime now = jdbcTemplate.queryForObject("SELECT CURRENT_TIMESTAMP(6)", OffsetDateTime.class);
    assertThat(now).isNotNull();
    assertThat(now.getOffset()).isEqualTo(ZoneOffset.UTC);
  }

  private String page(String url, String who) throws Exception {
    return mockMvc.perform(get(url).with(httpBasic(who, who)))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
  }
}
