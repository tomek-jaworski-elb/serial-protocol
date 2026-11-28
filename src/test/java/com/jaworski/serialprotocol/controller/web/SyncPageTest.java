package com.jaworski.serialprotocol.controller.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.FileSystemUtils;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Base64;
import java.io.ByteArrayInputStream;
import java.util.zip.ZipInputStream;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import com.jaworski.serialprotocol.service.db.sync.SyncBackupService;
import com.jaworski.serialprotocol.service.db.sync.SyncLock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.test.context.TestPropertySource;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The {@code /sync} page: every logged-in user may see it, nobody else; ACTIVE shows no bar. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"sync.backup-dir=target/sync-page-test", "sync.work-dir=target/sync-work-test"})
class SyncPageTest {

  @Autowired
  private MockMvc mockMvc;
  @Autowired
  private SyncBackupService backups;
  @Autowired
  private SyncLock lock;
  @Value("${sync.work-dir}")
  private Path workDir;

  /** A successful import or restore prunes, so the directories must not carry over the previous runs' files. */
  @BeforeEach
  void cleanDirectories() throws IOException {
    FileSystemUtils.deleteRecursively(backups.directory());
    FileSystemUtils.deleteRecursively(workDir);
    Files.createDirectories(workDir);
  }

  private static String auth() {
    return "Basic " + Base64.getEncoder().encodeToString("user:user".getBytes());
  }

  private static String adminAuth() {
    return "Basic " + Base64.getEncoder().encodeToString("admin:admin".getBytes());
  }

  @Test
  void onlyAnAdminSeesTheRestoreAndNewNodeIdControls() throws Exception {
    backups.writeBackup("manual");
    String asUser = mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertThat(asUser).doesNotContain("/admin/sync/").doesNotContain("syncNewNodeIdBtn");

    String asAdmin = mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, adminAuth()))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertThat(asAdmin).contains("action=\"/admin/sync/restore/").contains("id=\"syncNewNodeIdBtn\"")
        .contains("action=\"/admin/sync/node-id\"");
  }

  @Test
  void restoreIsRefusedForAUserAndRunsForAnAdmin() throws Exception {
    Path backup = backups.writeBackup("manual");
    String name = backup.getFileName().toString();

    mockMvc.perform(post("/admin/sync/restore/" + name).with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isForbidden());

    mockMvc.perform(post("/admin/sync/restore/" + name).with(csrf()).header(HttpHeaders.AUTHORIZATION, adminAuth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("successMessage", org.hamcrest.Matchers.allOf(
            org.hamcrest.Matchers.startsWith("Restored " + name + ":"),
            org.hamcrest.Matchers.containsString("before-restore"))));
    assertThat(backups.list().getFirst().name()).contains("before-restore");

    mockMvc.perform(post("/admin/sync/restore/missing.bak").with(csrf()).header(HttpHeaders.AUTHORIZATION, adminAuth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attributeExists("errorMessage"));
  }

  @Test
  void aNewNodeIdIsAnAdminActionThatKeepsTheName() throws Exception {
    mockMvc.perform(post("/admin/sync/node-id").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isForbidden());

    String before = mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, auth()))
        .andReturn().getResponse().getContentAsString();
    String oldId = between(before, "id=\"syncNodeId\">", "<");
    String oldName = between(before, "id=\"syncNodeName\">", "<");

    mockMvc.perform(post("/admin/sync/node-id").with(csrf()).header(HttpHeaders.AUTHORIZATION, adminAuth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("successMessage", org.hamcrest.Matchers.startsWith("This installation now has node id ")));

    String after = mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, auth()))
        .andReturn().getResponse().getContentAsString();
    assertThat(between(after, "id=\"syncNodeId\">", "<")).isNotEqualTo(oldId).hasSize(36);
    assertThat(between(after, "id=\"syncNodeName\">", "<")).isEqualTo(oldName);
  }

  private static String between(String html, String start, String end) {
    int from = html.indexOf(start) + start.length();
    return html.substring(from, html.indexOf(end, from));
  }

  @Test
  void aLoggedInUserSeesTheStatusPageWithoutTheReadOnlyBar() throws Exception {
    String html = mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();

    assertThat(html).contains("id=\"syncNodeId\"").contains(">ACTIVE<");
    assertThat(html).doesNotContain("syncReadOnlyBar");
    assertThat(html).contains("href=\"/sync\"");
  }

  @Test
  void theSyncLinkIsHiddenFromAnOperatorWhoMayNotOpenThePage() throws Exception {
    String asOperator = mockMvc.perform(get("/tracks").with(user("op").roles("OPERATOR")))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertThat(asOperator).doesNotContain("href=\"/sync\"");
    mockMvc.perform(get("/sync").with(user("op").roles("OPERATOR"))).andExpect(status().isForbidden());

    String asUser = mockMvc.perform(get("/trainer-service").header(HttpHeaders.AUTHORIZATION, auth()))
        .andReturn().getResponse().getContentAsString();
    assertThat(asUser).contains("href=\"/sync\"");
    String asAdmin = mockMvc.perform(get("/trainer-service").header(HttpHeaders.AUTHORIZATION, adminAuth()))
        .andReturn().getResponse().getContentAsString();
    assertThat(asAdmin).contains("href=\"/sync\"");
  }

  @Test
  void theUploadNeedsTheCsrfTokenAndLeavesNothingBehindWithout() throws Exception {
    mockMvc.perform(post("/sync/import").header(HttpHeaders.AUTHORIZATION, auth())
            .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Sync-File-Name", "x.sync").content(new byte[100]))
        .andExpect(status().isForbidden());
    try (var dirs = Files.list(workDir)) {
      assertThat(dirs).isEmpty();
    }
    mockMvc.perform(post("/sync/import").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth())
            .contentType(MediaType.APPLICATION_OCTET_STREAM))
        .andExpect(status().isBadRequest());
  }

  @Test
  void aBackupIsRefusedWithAMessageWhileAnotherOperationRuns() throws Exception {
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService other = Executors.newSingleThreadExecutor();
    other.submit(() -> {
      try (SyncLock.Held ignored = lock.acquire()) {
        held.countDown();
        release.await();
      }
      return null;
    });
    assertThat(held.await(5, java.util.concurrent.TimeUnit.SECONDS)).as("holder got the lock").isTrue();
    try {
      mockMvc.perform(post("/sync/backup").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
          .andExpect(redirectedUrl("/sync"))
          .andExpect(flash().attribute("errorMessage",
              org.hamcrest.Matchers.containsString("Another synchronisation operation")));
      assertThat(backups.list()).isEmpty();
    } finally {
      release.countDown();
      other.shutdown();
      assertThat(other.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void anExportIsRefusedWithAMessageWhileAnotherOperationRuns() throws Exception {
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService other = Executors.newSingleThreadExecutor();
    other.submit(() -> {
      try (SyncLock.Held ignored = lock.acquire()) {
        held.countDown();
        release.await();
      }
      return null;
    });
    assertThat(held.await(5, java.util.concurrent.TimeUnit.SECONDS)).as("holder got the lock").isTrue();
    try {
      var result = mockMvc.perform(post("/sync/export").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
          .andExpect(redirectedUrl("/sync")).andReturn();
      assertThat(String.valueOf(result.getFlashMap().get("errorMessage")))
          .contains("Another synchronisation operation");
    } finally {
      release.countDown();
      other.shutdown();
      assertThat(other.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void anUploadCannotBeReadOrAppliedOrDiscardedByAnotherUser() throws Exception {
    String location = stageUpload("mine.sync", new byte[100]);
    String token = location.substring(location.lastIndexOf('/') + 1);

    mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, adminAuth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.containsString("no longer available")));
    mockMvc.perform(post(location + "/apply").with(csrf()).header(HttpHeaders.AUTHORIZATION, adminAuth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.containsString("no longer available")));
    mockMvc.perform(post(location + "/discard").with(csrf()).header(HttpHeaders.AUTHORIZATION, adminAuth()));

    try (var dirs = Files.list(workDir)) {
      assertThat(dirs.map(d -> d.getFileName().toString())).contains(token);
    }
  }

  @Test
  void aFileNameHeaderThatCannotBeDecodedIsRefusedWithoutAnOrphanDirectory() throws Exception {
    mockMvc.perform(post("/sync/import").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth())
            .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Sync-File-Name", "%ZZ.sync").content(new byte[10]))
        .andExpect(status().isBadRequest());
    try (var dirs = Files.list(workDir)) {
      assertThat(dirs).isEmpty();
    }
  }

  @Test
  void anAnonymousVisitorIsRefused() throws Exception {
    mockMvc.perform(get("/sync")).andExpect(status().isUnauthorized());
  }

  @Test
  void anOrdinaryPageCarriesNoBarInActiveMode() throws Exception {
    String html = mockMvc.perform(get("/trainer-service").header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    assertThat(html).doesNotContain("syncReadOnlyBar");
  }

  @Test
  void exportDownloadsASyncFileAndRecordsTheExport() throws Exception {
    // A spool left behind by a crash (older than the work TTL) is purged when the next scratch file is made.
    Path stale = workDir.resolve("export-stale.part");
    Files.writeString(stale, "half an export");
    Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(Duration.ofHours(3))));

    var response = mockMvc.perform(post("/sync/export").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andReturn().getResponse();

    assertThat(response.getContentType()).isEqualTo("application/zip");
    assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).contains("attachment").contains(".sync");
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(response.getContentAsByteArray()))) {
      assertThat(zip.getNextEntry().getName()).isEqualTo("manifest.json");
    }
    // Spooled through a scratch file so the snapshot transaction ends before the download starts;
    // the browser gets the size up front and the scratch file is gone once the response is out.
    assertThat(response.getContentLengthLong()).isEqualTo(response.getContentAsByteArray().length);
    try (var files = Files.list(workDir)) {
      assertThat(files.filter(Files::isRegularFile)).isEmpty();
    }
    assertThat(stale).doesNotExist();
    String html = mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, auth()))
        .andReturn().getResponse().getContentAsString();
    assertThat(html).doesNotContain("<dd class=\"col-sm-9\">never</dd>\n                <dt class=\"col-sm-3\">Last import");
  }

  @Test
  void aFileWithADamagedRowIsRefusedAndTheUploadIsDiscarded() throws Exception {
    Map<String, byte[]> entries = unzip(fileFromAnotherNode());
    // The page test's database may hold no participant, so the damaged row is appended rather than edited.
    String damaged = "{\"participants_uuid\":\"" + UUID.randomUUID() + "\",\"participants_id\":9999,"
        + "\"participants_name\":\"Damaged\",\"participants_surname\":\"Row\",\"image_uuid\":null,"
        + "\"version\":0,\"created_at\":\"2026-01-01T00:00:00.000000Z\","
        + "\"updated_at\":\"2026-01-01T00:00:00.000000Z\",\"deleted_at\":null,\"origin_node\":\"not-a-uuid\"}\n";
    byte[] rows = entries.getOrDefault("tables/participants.jsonl", new byte[0]);
    entries.put("tables/participants.jsonl",
        (new String(rows, StandardCharsets.UTF_8) + damaged).getBytes(StandardCharsets.UTF_8));
    
    String location = stageUpload("damaged.sync", zip(entries));
    mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("errorMessage",
            org.hamcrest.Matchers.startsWith("The file has a damaged row and cannot be imported")));

    try (var dirs = Files.list(workDir)) {
      assertThat(dirs.filter(Files::isDirectory)).isEmpty();
    }
    mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("errorMessage", "The uploaded file is no longer available; upload it again."));
  }

  @Test
  void backUpNowWritesAFileAndListsItForDownload() throws Exception {
    mockMvc.perform(post("/sync/backup").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().is3xxRedirection());

    var files = backups.list();
    assertThat(files).isNotEmpty();
    String name = files.get(0).name();
    String html = mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, auth()))
        .andReturn().getResponse().getContentAsString();
    assertThat(html).contains("id=\"syncBackupTable\"").contains(name);

    byte[] bytes = mockMvc.perform(get("/sync/backup/" + name).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsByteArray();
    Path path = backups.directory().resolve(name);
    assertThat(bytes).isEqualTo(Files.readAllBytes(path));
    mockMvc.perform(get("/sync/backup/nothing.bak").header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isNotFound());
  }

  /** Our own export, re-labelled as another node's, so the two-step import can be walked end to end. */
  private byte[] fileFromAnotherNode() throws Exception {
    byte[] export = mockMvc.perform(post("/sync/export").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andReturn().getResponse().getContentAsByteArray();
    Map<String, byte[]> entries = unzip(export);
    String manifest = new String(entries.get("manifest.json"), StandardCharsets.UTF_8)
        .replaceAll("\"id\" : \"[0-9a-f-]+\"", "\"id\" : \"" + UUID.randomUUID() + "\"")
        .replace("\"name\" : \"", "\"name\" : \"Laptop-");
    entries.put("manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
    return zip(entries);
  }

  /** The import upload: the file as the request body; returns the report location from the JSON answer. */
  private String stageUpload(String name, byte[] bytes) throws Exception {
    String json = mockMvc.perform(post("/sync/import").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth())
            .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Sync-File-Name", name).content(bytes))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    String location = between(json, "\"location\":\"", "\"");
    assertThat(location).startsWith("/sync/import/");
    return location;
  }

  private static Map<String, byte[]> unzip(byte[] bytes) throws Exception {
    Map<String, byte[]> entries = new LinkedHashMap<>();
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
      for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
        entries.put(entry.getName(), zip.readAllBytes());
      }
    }
    return entries;
  }

  private static byte[] zip(Map<String, byte[]> entries) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      for (var entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    }
    return out.toByteArray();
  }

  @Test
  void importStagesTheFileAndShowsTheReportWithoutChangingAnything() throws Exception {
    
    String location = stageUpload("laptop.sync", fileFromAnotherNode());

    String html = mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    assertThat(html).contains("id=\"syncReportFile\"").contains("laptop.sync").contains("Laptop-");
    assertThat(html).contains("<strong id=\"syncReportCollisions\">0</strong>");
    assertThat(html).contains("id=\"syncApplyBtn\" type=\"submit\" class=\"btn btn-primary\"").doesNotContain("syncApplyBtn\" type=\"submit\" class=\"btn btn-primary\" disabled");
    assertThat(html).doesNotContain("syncCollision\"");

    mockMvc.perform(post(location + "/discard").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"));
    mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attributeExists("errorMessage"));
  }

  @Test
  void applyingTheReportLoadsTheFileWritesABackupAndDiscardsTheUpload() throws Exception {
        String location = stageUpload("laptop.sync", fileFromAnotherNode());
    int backupsBefore = backups.list().size();

    mockMvc.perform(post(location + "/apply").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("successMessage", org.hamcrest.Matchers.allOf(
            org.hamcrest.Matchers.startsWith("Imported laptop.sync:"),
            org.hamcrest.Matchers.containsString("Backup: "))));

    assertThat(backups.list()).hasSize(backupsBefore + 1);
    Path backup = backups.directory().resolve(backups.list().getFirst().name());
    assertThat(backup.getFileName().toString()).contains("before-import");
    assertThat(SyncBackupService.reportFor(backup)).exists();
    mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attributeExists("errorMessage"));
    mockMvc.perform(post(location + "/apply").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attributeExists("errorMessage"));
  }

  @Test
  void ourOwnExportIsRefusedWithAMessage() throws Exception {
    byte[] export = mockMvc.perform(post("/sync/export").with(csrf()).header(HttpHeaders.AUTHORIZATION, auth()))
        .andReturn().getResponse().getContentAsByteArray();
    
    String location = stageUpload("own.sync", export);
    mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.containsString("our own export")));
    try (var dirs = Files.list(workDir)) {
      assertThat(dirs.filter(Files::isDirectory)).isEmpty();
    }
  }

  @Test
  void somethingThatIsNotASyncFileIsRefused() throws Exception {
    
    String location = stageUpload("notes.txt", "hello".getBytes());
    mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"))
        .andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.containsString("not a sync file")));
    try (var dirs = Files.list(workDir)) {
      assertThat(dirs.filter(Files::isDirectory)).isEmpty();
    }
    mockMvc.perform(get("/sync/import/not-a-token").header(HttpHeaders.AUTHORIZATION, auth()))
        .andExpect(redirectedUrl("/sync"));
  }

  @Test
  void theStatusPageOffersTheImportForm() throws Exception {
    String html = mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, auth()))
        .andReturn().getResponse().getContentAsString();
    assertThat(html).contains("id=\"syncImportForm\"").doesNotContain("multipart/form-data")
        .contains("X-Sync-File-Name");
  }
}
