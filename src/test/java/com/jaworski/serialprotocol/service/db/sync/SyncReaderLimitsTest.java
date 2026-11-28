package com.jaworski.serialprotocol.service.db.sync;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A crafted file cannot exhaust memory or disk: the caps count real bytes, rows and entries. */
class SyncReaderLimitsTest {

  private static final String MANIFEST = """
      {"format":1,"schemaVersion":null,"appVersion":"t","node":{"id":"5821085e-c933-4888-a2cb-8ea7a9b54910","name":"n"},
       "exportedAt":"2026-10-24T17:32:17.308861Z","mode":"ACTIVE","backup":false,"rows":{},"blobs":0}""";
  private static final SyncLimits SMALL = new SyncLimits(64 * 1024, 40, 100, 256, 1024, 4096);

  @TempDir
  Path dir;

  private Path write(Map<String, byte[]> entries) throws IOException {
    Path file = dir.resolve("f.sync");
    try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry(SyncTables.MANIFEST_ENTRY));
      zip.write(MANIFEST.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      for (var entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    }
    return file;
  }

  private static byte[] rows(int count) {
    return "{\"a\":1}\n".repeat(count).getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void aSmallFileWithinTheCapsIsRead() throws IOException {
    Path file = write(Map.of(SyncTables.tableEntry("participants"), rows(10)));
    assertThat(SyncReader.read(file, SMALL).rows("participants")).hasSize(10);
  }

  @Test
  void aTableThatInflatesPastTheSharedBudgetIsRefused() throws IOException {
    // 16 KB of ZIP header claims nothing; the bytes are counted as they come out of the inflater.
    Map<String, byte[]> entries = new LinkedHashMap<>();
    for (String table : new String[] {"participants", "courses"}) {
      entries.put(SyncTables.tableEntry(table), rows(5000)); // 40 KB each, 80 KB together over 64 KB
    }
    Path file = write(entries);
    assertThat(Files.size(file)).isLessThan(8 * 1024);
    assertThatThrownBy(() -> SyncReader.read(file, new SyncLimits(64 * 1024, 40, 100_000, 256, 1024, 4096)))
        .isInstanceOf(SyncRefusedException.class).hasMessageContaining("once unpacked");
  }

  @Test
  void aSingleHugeLineIsRefusedWhileItIsRead() throws IOException {
    byte[] bomb = ("{\"a\":\"" + "x".repeat(60_000) + "\"}").getBytes(StandardCharsets.UTF_8);
    Path file = write(Map.of(SyncTables.tableEntry("participants"), bomb));
    assertThatThrownBy(() -> SyncReader.read(file, SMALL))
        .isInstanceOf(SyncRefusedException.class).hasMessageContaining("longer than");
  }

  @Test
  void theProductionCapsAreSizedForAHalfGigabyteHeap() {
    // 16 MB of JSON at about 10x heap is the largest copy of the file's rows an import holds under -Xmx512m.
    assertThat(SyncLimits.DEFAULT.tableBytes() * 10).isLessThanOrEqualTo(200 * SyncLimits.MB);
    assertThat(SyncLimits.DEFAULT.lineBytes()).isLessThanOrEqualTo(1024 * 1024);
  }

  @Test
  void tooManyRowsAreRefused() throws IOException {
    Path file = write(Map.of(SyncTables.tableEntry("participants"), rows(101)));
    assertThatThrownBy(() -> SyncReader.read(file, SMALL))
        .isInstanceOf(SyncRefusedException.class).hasMessageContaining("rows");
  }

  @Test
  void tooManyEntriesAreRefused() throws IOException {
    Map<String, byte[]> entries = new LinkedHashMap<>();
    for (int i = 0; i < 50; i++) {
      entries.put(SyncTables.BLOBS_DIR + "00000000-0000-0000-0000-" + String.format("%012d", i) + ".bin", new byte[1]);
    }
    Path file = write(entries);
    assertThatThrownBy(() -> SyncReader.read(file, SMALL))
        .isInstanceOf(SyncRefusedException.class).hasMessageContaining("entries");
  }

  @Test
  void aPhotoPastTheCapIsRefusedByTheBoundedCopyNoMatterWhatTheHeaderSays() {
    SyncByteBudget total = new SyncByteBudget(10_000, "total");
    assertThat(SyncJdbcWriter.readBounded(new ByteArrayInputStream(new byte[1024]), "ok", 1024, total)).hasSize(1024);
    assertThatThrownBy(() -> SyncJdbcWriter.readBounded(new ByteArrayInputStream(new byte[1025]), "big", 1024, total))
        .isInstanceOf(SyncRefusedException.class).hasMessageContaining("larger than");
  }

  @Test
  void photosAddingUpPastTheRunTotalAreRefused() {
    SyncByteBudget total = new SyncByteBudget(2048, "The photos add up to too much.");
    SyncJdbcWriter.readBounded(new ByteArrayInputStream(new byte[1024]), "a", 1024, total);
    SyncJdbcWriter.readBounded(new ByteArrayInputStream(new byte[1024]), "b", 1024, total);
    assertThatThrownBy(() -> SyncJdbcWriter.readBounded(new ByteArrayInputStream(new byte[1]), "c", 1024, total))
        .isInstanceOf(SyncRefusedException.class).hasMessage("The photos add up to too much.");
  }

  @Test
  void anOversizedBlobEntryIsRefusedAtReadTime() throws IOException {
    Path file = write(Map.of(SyncTables.BLOBS_DIR + "00000000-0000-0000-0000-000000000001.bin", new byte[2048]));
    assertThatThrownBy(() -> SyncReader.read(file, SMALL))
        .isInstanceOf(SyncRefusedException.class).hasMessageContaining("larger than");
  }
}
