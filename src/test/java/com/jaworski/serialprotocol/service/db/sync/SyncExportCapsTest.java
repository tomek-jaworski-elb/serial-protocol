package com.jaworski.serialprotocol.service.db.sync;

import com.jaworski.serialprotocol.configuration.SyncProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** An export never produces a file this program's reader would refuse: it fails first and names the limit. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"sync.backup-dir=target/sync-caps-test", "sync.work-dir=target/sync-caps-work"})
class SyncExportCapsTest {

  /** tableBytes, entries, rows, lineBytes, blobBytes, blobTotalBytes: the fixture fits all of these. */
  private static final SyncLimits FITS = new SyncLimits(64 * 1024, 100, 100, 4096, 1024, 4096);

  @Autowired
  private DataSource dataSource;
  @Autowired
  private SyncExporter exporter;

  @BeforeEach
  void seed() {
    SyncFixture.seed(new JdbcTemplate(dataSource));
  }

  private void assertRefused(SyncLimits limits, String... mentions) {
    assertThatThrownBy(() -> exporter.export(new ByteArrayOutputStream(), false, limits))
        .isInstanceOf(SyncRefusedException.class).hasMessageContainingAll(mentions);
  }

  @Test
  void anExportWithinTheCapsIsReadBackUnderTheSameCaps(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    exporter.export(out, false, FITS);
    Path file = Files.write(dir.resolve("f.sync"), out.toByteArray());
    assertThat(SyncReader.read(file, FITS).rows("participants")).hasSize(1);
  }

  @Test
  void tooManyRowsAreRefused() {
    assertRefused(new SyncLimits(64 * 1024, 100, 5, 4096, 1024, 4096), "more than 5 rows");
  }

  @Test
  void aRowOverTheLineCapIsRefusedWithItsTable() {
    assertRefused(new SyncLimits(64 * 1024, 100, 100, 40, 1024, 4096), "row", "-byte row limit");
  }

  @Test
  void tableDataOverTheByteCapIsRefusedWithItsTable() {
    assertRefused(new SyncLimits(600, 100, 100, 4096, 1024, 4096), "table data");
  }

  @Test
  void tooManyEntriesAreRefused() {
    assertRefused(new SyncLimits(64 * 1024, 3, 100, 4096, 1024, 4096), "more than 3 entries");
  }

  @Test
  void aPhotoOverTheCapIsRefusedWithItsName() {
    assertRefused(new SyncLimits(64 * 1024, 100, 100, 4096, 4, 4096), "blobs/", "larger than 4 bytes");
  }

  @Test
  void photosOverTheTotalCapAreRefused() {
    assertRefused(new SyncLimits(64 * 1024, 100, 100, 4096, 1024, 6), "photos add up");
  }

  @Test
  void aFileLargerThanTheImportAcceptsIsRefused() {
    assertThatThrownBy(() -> exporter.export(new ByteArrayOutputStream(), false, FITS, 200))
        .isInstanceOf(SyncRefusedException.class).hasMessageContaining("sync.max-file-size");
  }

  @Test
  void theDefaultBlobTotalNeverExceedsTheDefaultImportFileSize() {
    assertThat(SyncLimits.DEFAULT.blobTotalBytes()).isLessThanOrEqualTo(new SyncProperties().getMaxFileSize().toBytes());
  }
}
