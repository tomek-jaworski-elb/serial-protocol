package com.jaworski.serialprotocol.service.db.sync;

import com.jaworski.serialprotocol.service.db.sync.SyncTables.SyncTable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.JacksonException;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Reads a sync or backup file into {@link SyncFile}: the manifest, the rows of every table
 * and the blob ids. Rows are small and all held in memory; blob bytes stay in the ZIP.
 *
 * <p>Refuses, with a message for the user, anything that is not a sync file of a format this
 * version understands. Older formats stay readable (docs/sync-spec.md); there is only one so far.
 * Every size is bounded by {@link SyncLimits} while it is read.</p>
 */
public final class SyncReader {

  private static final Logger LOG = LoggerFactory.getLogger(SyncReader.class);
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  public static SyncFile read(Path path) {
    return read(path, SyncLimits.DEFAULT);
  }

  static SyncFile read(Path path, SyncLimits limits) {
    try (ZipFile zip = new ZipFile(path.toFile(), StandardCharsets.UTF_8)) {
      if (zip.size() > limits.entries()) {
        throw new SyncRefusedException("The file has more than " + limits.entries()
            + " entries; it is not a sync file this program can read.");
      }
      SyncByteBudget budget = new SyncByteBudget(limits.tableBytes(),
          "The file holds more than " + limits.tableBytes() / SyncLimits.MB
              + " MB of table data once unpacked; it is not a sync file this program can read.");
      long[] rowsLeft = {limits.rows()};
      ZipEntry manifestEntry = zip.getEntry(SyncTables.MANIFEST_ENTRY);
      if (manifestEntry == null) {
        throw new SyncRefusedException("This is not a sync file: it has no manifest.json.");
      }
      SyncManifest manifest;
      try (var in = budget.wrap(zip.getInputStream(manifestEntry))) {
        manifest = MAPPER.readValue(in, SyncManifest.class);
      } catch (JacksonException e) {
        throw new SyncRefusedException("This is not a sync file: the manifest cannot be read.", e);
      }
      if (manifest.format() > SyncManifest.CURRENT_FORMAT || manifest.format() < 1) {
        throw new SyncRefusedException("The file was written in format " + manifest.format()
            + " by a newer version of the program; this version reads format " + SyncManifest.CURRENT_FORMAT + ".");
      }
      if (manifest.node() == null || manifest.node().id() == null) {
        throw new SyncRefusedException("This is not a sync file: the manifest names no node.");
      }
      Map<String, List<SyncRow>> tables = new LinkedHashMap<>();
      Set<String> missing = new LinkedHashSet<>();
      for (SyncTable table : SyncTables.TABLES) {
        if (zip.getEntry(SyncTables.tableEntry(table.name())) == null) {
          missing.add(table.name());
        }
        tables.put(table.name(), readRows(zip, table, budget, rowsLeft, limits));
      }
      Set<String> blobs = new LinkedHashSet<>();
      Set<String> thumbs = new LinkedHashSet<>();
      for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements(); ) {
        ZipEntry entry = entries.nextElement();
        String name = entry.getName();
        if (entry.getSize() > limits.blobBytes() && (name.startsWith(SyncTables.BLOBS_DIR) || name.startsWith(SyncTables.THUMBS_DIR))) {
          throw new SyncRefusedException("The photo " + name + " is larger than " + limits.blobBytes() / SyncLimits.MB
              + " MB; it is not a sync file this program can read.");
        }
        if (name.startsWith(SyncTables.BLOBS_DIR) && name.endsWith(".bin")) {
          blobs.add(name.substring(SyncTables.BLOBS_DIR.length(), name.length() - 4));
        } else if (name.startsWith(SyncTables.THUMBS_DIR) && name.endsWith(".bin")) {
          thumbs.add(name.substring(SyncTables.THUMBS_DIR.length(), name.length() - 4));
        }
      }
      return new SyncFile(manifest, tables, blobs, thumbs, missing);
    } catch (ZipException e) {
      throw new SyncRefusedException("This is not a sync file: it is not a ZIP archive.", e);
    } catch (IOException e) {
      LOG.warn("A sync file could not be read", e);
      throw new SyncRefusedException("The file cannot be read; see the server log.", e);
    }
  }

  private static List<SyncRow> readRows(ZipFile zip, SyncTable table, SyncByteBudget budget, long[] rowsLeft,
      SyncLimits limits) throws IOException {
    ZipEntry entry = zip.getEntry(SyncTables.tableEntry(table.name()));
    List<SyncRow> rows = new ArrayList<>();
    if (entry == null) {
      return rows;
    }
    String entryName = SyncTables.tableEntry(table.name());
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(
        new LineLimit(budget.wrap(zip.getInputStream(entry)), limits.lineBytes(), entryName), StandardCharsets.UTF_8))) {
      String line;
      int number = 0;
      while ((line = reader.readLine()) != null) {
        number++;
        if (line.isBlank()) {
          continue;
        }
        if (--rowsLeft[0] < 0) {
          throw new SyncRefusedException("The file has more than " + limits.rows()
              + " rows; it is not a sync file this program can read.");
        }
        try {
          Map<String, Object> values = MAPPER.readValue(line, new tools.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() { });
          rows.add(new SyncRow(values));
        } catch (JacksonException e) {
          throw new SyncRefusedException("Line " + number + " of " + SyncTables.tableEntry(table.name())
              + " is not a JSON row.", e);
        }
      }
    }
    return rows;
  }

  /**
   * Refuses a line longer than {@code max} bytes as it passes, so {@code readLine} never has to
   * build a String the size of the whole entry (an entry of one line is a few KB zipped).
   * Counting bytes on the way to the reader is simpler than a hand-written line reader.
   */
  private static final class LineLimit extends FilterInputStream {

    private final int max;
    private final String entry;
    private int run;

    LineLimit(InputStream in, int max, String entry) {
      super(in);
      this.max = max;
      this.entry = entry;
    }

    @Override
    public int read() throws IOException {
      int b = super.read();
      if (b >= 0) {
        count(b);
      }
      return b;
    }

    @Override
    public int read(byte[] buffer, int off, int len) throws IOException {
      int n = super.read(buffer, off, len);
      for (int i = 0; i < n; i++) {
        count(buffer[off + i]);
      }
      return n;
    }

    private void count(int b) {
      run = b == 0x0A ? 0 : run + 1;
      if (run > max) {
        throw new SyncRefusedException("A row in " + entry + " is longer than " + max / 1024
            + " KB; it is not a sync file this program can read.");
      }
    }
  }

  private SyncReader() {
  }
}
