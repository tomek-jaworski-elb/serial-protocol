package com.jaworski.serialprotocol.service.db.sync;

import com.jaworski.serialprotocol.service.db.sync.SyncTables.SyncTable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The JDBC side shared by the import apply and the restore: binds a file row to a statement
 * with the column types the database reports, and streams a photo's bytes from the ZIP into
 * {@code image_blob}. Not a bean: each run makes one over its own transaction's
 * {@link JdbcTemplate} and the column metadata is cached per table for that run.
 */
final class SyncJdbcWriter {

  /** The JDBC type of one column, as {@code select * from t where 1 = 0} reports it. */
  record Column(int type, String typeName) {
  }

  /** One bound value. */
  record Bind(String column, Object value) {
  }

  private final JdbcTemplate jdbc;
  private final Map<String, Map<String, Column>> columns = new HashMap<>();

  private final SyncLimits limits;
  private final SyncByteBudget blobBudget;

  SyncJdbcWriter(JdbcTemplate jdbc) {
    this(jdbc, SyncLimits.DEFAULT);
  }

  SyncJdbcWriter(JdbcTemplate jdbc, SyncLimits limits) {
    this.jdbc = jdbc;
    this.limits = limits;
    this.blobBudget = new SyncByteBudget(limits.blobTotalBytes(),
        "The photos in the file add up to more than " + limits.blobTotalBytes() / SyncLimits.MB + " MB.");
  }

  /** The row's values that match a column of the table, in the row's order. */
  List<Bind> binds(SyncTable table, SyncRow row) {
    Map<String, Column> cols = columns(table.name());
    List<Bind> binds = new ArrayList<>();
    for (Map.Entry<String, Object> value : row.values().entrySet()) {
      if (cols.containsKey(value.getKey())) {
        binds.add(new Bind(value.getKey(), value.getValue()));
      }
    }
    return binds;
  }

  void insert(SyncTable table, SyncRow row) {
    insert(table, binds(table, row));
  }

  void insert(SyncTable table, List<Bind> binds) {
    StringBuilder names = new StringBuilder();
    StringBuilder marks = new StringBuilder();
    for (Bind bind : binds) {
      names.append(names.isEmpty() ? "" : ", ").append(bind.column());
      marks.append(marks.isEmpty() ? "" : ", ").append('?');
    }
    execute(table.name(), "insert into " + table.name() + " (" + names + ") values (" + marks + ")", binds);
  }

  /** Loads {@code blobs/<id>.bin} and, when the file has one, {@code thumbs/<id>.bin} into a new blob row. */
  void insertBlob(ZipFile zip, String id, boolean hasThumb) {
    try {
      byte[] data = readBlob(zip, SyncTables.BLOBS_DIR + id + ".bin");
      byte[] thumb = hasThumb ? readBlob(zip, SyncTables.THUMBS_DIR + id + ".bin") : null;
      jdbc.update("insert into " + SyncTables.BLOB_TABLE + " (image_uuid, image_data, image_thumb_data)"
          + " values (?, ?, ?)", ps -> {
        ps.setObject(1, UUID.fromString(id));
        ps.setBytes(2, data);
        if (thumb == null) {
          ps.setNull(3, Types.LONGVARBINARY);
        } else {
          ps.setBytes(3, thumb);
        }
      });
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The entry's real bytes, refusing a photo over the per-photo cap or past the run's total. */
  private byte[] readBlob(ZipFile zip, String name) throws IOException {
    ZipEntry entry = zip.getEntry(name);
    try (InputStream in = zip.getInputStream(entry)) {
      return readBounded(in, name, limits.blobBytes(), blobBudget);
    }
  }

  static byte[] readBounded(InputStream in, String name, long cap, SyncByteBudget total) {
    try {
      return readBoundedChecked(in, name, cap, total);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static byte[] readBoundedChecked(InputStream in, String name, long cap, SyncByteBudget total) throws IOException {
    byte[] bytes = in.readNBytes((int) cap + 1);
    if (bytes.length > cap) {
      throw new SyncRefusedException("The photo " + name + " is larger than " + cap / SyncLimits.MB
          + " MB; it is not a sync file this program can read.");
    }
    total.consume(bytes.length);
    return bytes;
  }

  int execute(String table, String sql, List<Bind> binds) {
    Map<String, Column> cols = columns(table);
    return jdbc.update(sql, ps -> {
      for (int i = 0; i < binds.size(); i++) {
        Bind bind = binds.get(i);
        Column column = cols.get(bind.column());
        if (column == null) {
          throw new SQLException("Unknown column " + table + "." + bind.column());
        }
        SyncValues.bind(ps, i + 1, bind.value(), column.type(), column.typeName());
      }
    });
  }

  Map<String, Column> columns(String table) {
    return columns.computeIfAbsent(table, t -> jdbc.query("select * from " + t + " where 1 = 0",
        (ResultSetExtractor<Map<String, Column>>) rs -> {
          ResultSetMetaData meta = rs.getMetaData();
          Map<String, Column> result = new LinkedHashMap<>();
          for (int c = 1; c <= meta.getColumnCount(); c++) {
            result.put(SyncValues.columnName(meta, c), new Column(meta.getColumnType(c), meta.getColumnTypeName(c)));
          }
          return result;
        }));
  }
}
