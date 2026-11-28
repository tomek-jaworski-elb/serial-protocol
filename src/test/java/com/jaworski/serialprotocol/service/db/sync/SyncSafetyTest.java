package com.jaworski.serialprotocol.service.db.sync;

import com.jaworski.serialprotocol.service.db.custom.ThumbnailBackfill;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.FileSystemUtils;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.BDDMockito.willThrow;

/**
 * Staged uploads are capped and belong to their uploader, a backup is written only for an
 * import that can still run and goes away when the apply fails for any reason, a crashed backup
 * write leaves nothing behind, and every entry point refuses while another operation holds the lock.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"sync.backup-dir=target/sync-safety-backups", "sync.work-dir=target/sync-safety-work",
    "sync.max-staged=2", "sync.max-staged-total=1MB"})
class SyncSafetyTest {

  @Autowired
  private DataSource dataSource;
  @Autowired
  private SyncExporter exporter;
  @Autowired
  private SyncImportService imports;
  @Autowired
  private SyncRestoreService restores;
  @Autowired
  private SyncLock lock;
  @Autowired
  private SyncBackupService backups;
  @MockitoSpyBean
  private SyncApplyService applyService;
  @MockitoBean
  private ThumbnailBackfill thumbnails;

  @BeforeEach
  void clean() throws IOException {
    FileSystemUtils.deleteRecursively(backups.directory());
    FileSystemUtils.deleteRecursively(Path.of("target/sync-safety-work"));
  }

  private SyncStaging.Staged stage(byte[] bytes, String name, String owner) throws IOException {
    return imports.staging().stage(new ByteArrayInputStream(bytes), name, owner);
  }

  private static long entriesIn(Path dir) throws IOException {
    try (Stream<Path> entries = Files.list(dir)) {
      return entries.count();
    }
  }

  @Test
  void aThirdUploadIsRefusedUntilOneIsDiscarded() throws IOException {
    SyncStaging.Staged first = stage(new byte[10], "a.sync", "tester");
    stage(new byte[10], "b.sync", "tester");

    assertThatThrownBy(() -> stage(new byte[10], "c.sync", "tester"))
        .isInstanceOf(SyncRefusedException.class).hasMessageContaining("Too many uploaded files");
    assertThat(entriesIn(Path.of("target/sync-safety-work"))).as("the refused upload leaves no directory").isEqualTo(2);

    imports.staging().discard(first.token());
    assertThat(stage(new byte[10], "c.sync", "tester")).isNotNull();
  }

  @Test
  void theWaitingUploadsTogetherAreBoundedByTheTotalCap() throws IOException {
    stage(new byte[700 * 1024], "a.sync", "tester");

    assertThatThrownBy(() -> stage(new byte[400 * 1024], "b.sync", "tester"))
        .isInstanceOf(SyncRefusedException.class).hasMessageMatching(".*larger than the allowed 32[34] KB.*");
    assertThat(entriesIn(Path.of("target/sync-safety-work"))).isEqualTo(1);
  }

  @Test
  void aTokenOnlyWorksForTheUserWhoUploaded() throws IOException {
    SyncStaging.Staged staged = stage(new byte[10], "mine.sync", "alice");

    assertThat(imports.staging().find(staged.token(), "alice")).isPresent();
    assertThat(imports.staging().find(staged.token(), "bob")).isEmpty();
  }

  @Test
  void anAwkwardFileNameIsMadeSafeAndLeavesNoOrphanDirectory() throws IOException {
    for (String name : new String[] {null, "", "..", "../../evil.sync", "C:\\x\\y\\z.sync", "a\u0000b.sync", "x".repeat(500)}) {
      FileSystemUtils.deleteRecursively(Path.of("target/sync-safety-work"));
      SyncStaging.Staged staged = stage(new byte[10], name, "tester");
      assertThat(staged.file().getParent().getParent()).isEqualTo(Path.of("target/sync-safety-work"));
      assertThat(staged.originalName()).matches("[A-Za-z0-9._-]{1,100}").doesNotStartWith(".");
      assertThat(entriesIn(Path.of("target/sync-safety-work"))).isEqualTo(1);
    }
  }

  @Test
  void anApplyThatFailsForAnyReasonDeletesItsBackupAndKeepsTheUpload() throws Exception {
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    SyncFixture.seed(jdbc);
    byte[] file = SyncFixture.fileFromOtherNode(exporter);
    SyncFixture.wipe(jdbc);
    SyncStaging.Staged staged = stage(file, "other.sync", "tester");
    willThrow(new IllegalStateException("disk full")).given(applyService)
        .apply(any(), any(), any(), anyMap(), anyMap(), any(), any(), any());

    assertThatThrownBy(() -> imports.apply(staged, Map.of())).isInstanceOf(IllegalStateException.class);

    assertThat(backups.list()).as("a failed apply leaves no useless backup").isEmpty();
    assertThat(imports.staging().find(staged.token(), "tester")).isPresent();
  }

  @Test
  void aBackupLeftHalfWrittenByACrashIsRemovedBeforeTheNextOne() throws IOException {
    Path dir = backups.directory();
    Files.createDirectories(dir);
    Path leftover = Files.writeString(dir.resolve("node-20260101-000000-manual.bak.part"), "half");

    Path written = backups.writeBackup("manual");

    assertThat(leftover).doesNotExist();
    assertThat(written).exists();
    assertThat(backups.list()).hasSize(1);
  }

  @Test
  void everyEntryPointRefusesWhileAnotherOperationHoldsTheLock() throws Exception {
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    SyncFixture.seed(jdbc);
    byte[] file = SyncFixture.fileFromOtherNode(exporter);
    SyncFixture.wipe(jdbc);
    SyncStaging.Staged staged = stage(file, "other.sync", "tester");
    Path backup = backups.writeBackup("manual");

    ExecutorService other = Executors.newSingleThreadExecutor();
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    other.submit(() -> {
      try (SyncLock.Held ignored = lock.acquire()) {
        held.countDown();
        release.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return null;
    });
    assertThat(held.await(5, java.util.concurrent.TimeUnit.SECONDS)).as("holder got the lock").isTrue();
    try {
      assertThatThrownBy(() -> imports.analyze(staged)).isInstanceOf(SyncBusyException.class);
      assertThatThrownBy(() -> imports.apply(staged, Map.of())).isInstanceOf(SyncBusyException.class);
      assertThatThrownBy(() -> exporter.export(new ByteArrayOutputStream(), false)).isInstanceOf(SyncBusyException.class);
      assertThatThrownBy(() -> restores.restore(backup)).isInstanceOf(SyncBusyException.class);
      assertThatThrownBy(() -> backups.writeBackup("manual")).isInstanceOf(SyncBusyException.class);
      assertThatThrownBy(() -> backups.writeAndPrune("manual")).isInstanceOf(SyncBusyException.class);
    } finally {
      release.countDown();
      other.shutdown();
      assertThat(other.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    }
    assertThat(imports.staging().find(staged.token(), "tester")).as("a busy lock does not discard the upload").isPresent();
    assertThat(imports.analyze(staged)).as("the report works again once the lock is free").isNotNull();
  }
}
