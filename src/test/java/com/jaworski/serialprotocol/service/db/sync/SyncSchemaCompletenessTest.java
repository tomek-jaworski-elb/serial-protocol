package com.jaworski.serialprotocol.service.db.sync;

import com.jaworski.serialprotocol.entity.custom.Auditable;
import com.jaworski.serialprotocol.service.db.sync.SyncAnalyzer.JoinTable;
import com.jaworski.serialprotocol.service.db.sync.SyncTables.SyncTable;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Table;
import jakarta.persistence.metamodel.EntityType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A new audited table or foreign key that the sync does not know about would be exported
 * without being analysed (or not at all). This test turns that into a red build: the mappings
 * and the real schema are compared with {@link SyncTables} and the analyzer's hand-kept maps.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SyncSchemaCompletenessTest {

  @Autowired
  private EntityManagerFactory entityManagerFactory;
  @Autowired
  private DataSource dataSource;

  private static Set<String> synced() {
    Set<String> names = new TreeSet<>();
    SyncTables.TABLES.stream().map(SyncTable::name).forEach(names::add);
    return names;
  }

  @Test
  void everyAuditedEntityIsSyncedOrExplicitlyExcluded() {
    Set<String> audited = new TreeSet<>();
    for (EntityType<?> entity : entityManagerFactory.getMetamodel().getEntities()) {
      if (Auditable.class.isAssignableFrom(entity.getJavaType())) {
        audited.add(entity.getJavaType().getAnnotation(Table.class).name());
      }
    }
    assertThat(audited).as("audited entities found").contains("participants", "app_user");
    Set<String> missing = new TreeSet<>(audited);
    missing.removeAll(synced());
    missing.removeAll(SyncTables.AUDITED_NOT_SYNCED);
    assertThat(missing).as("audited tables neither in SyncTables.TABLES nor in AUDITED_NOT_SYNCED").isEmpty();
    assertThat(synced()).as("an excluded table must not also be synced").doesNotContainAnyElementsOf(SyncTables.AUDITED_NOT_SYNCED);
  }

  @Test
  void theAnalyzersHandKeptMapsCoverTheSyncedTablesAndNothingElse() {
    Set<String> synced = synced();
    assertThat(SyncAnalyzer.TABLE_LABELS.keySet()).as("TABLE_LABELS").isEqualTo(synced);
    assertThat(synced).as("NUMBER_COLUMNS").containsAll(SyncAnalyzer.NUMBER_COLUMNS.keySet());
    assertThat(SyncApplyService.SEQUENCES.keySet()).as("SEQUENCES: one per numbered table")
        .isEqualTo(SyncAnalyzer.NUMBER_COLUMNS.keySet());
    assertThat(SyncApplyService.UNIQUE_COLUMNS.keySet()).as("UNIQUE_COLUMNS").containsAll(SyncAnalyzer.NUMBER_COLUMNS.keySet());
    assertThat(synced).containsAll(SyncApplyService.UNIQUE_COLUMNS.keySet());
    assertThat(synced).as("REFERENCES owners").containsAll(SyncAnalyzer.REFERENCES.keySet());
    SyncAnalyzer.REFERENCES.values().forEach(refs -> assertThat(synced).as("REFERENCES targets").containsAll(refs.values()));
    assertThat(synced).as("JOIN_TABLES").containsAll(SyncAnalyzer.JOIN_TABLES.keySet());
    SyncAnalyzer.JOIN_TABLES.values().forEach(join -> assertThat(synced)
        .as("JOIN_TABLES owner and member tables").contains(join.ownerTable(), join.memberTable()));
    assertThat(SyncAnalyzer.REFERENCES.keySet()).as("a table is row-by-row or a join table, not both")
        .doesNotContainAnyElementsOf(SyncAnalyzer.JOIN_TABLES.keySet());
  }

  @Test
  void everyForeignKeyOfASyncedTableIsKnownToTheAnalyzer() throws Exception {
    Set<String> found = new TreeSet<>();
    Set<String> known = new TreeSet<>();
    try (Connection connection = dataSource.getConnection()) {
      for (String table : synced()) {
        // H2 reports upper-case names unless the mapping quoted them.
        try (ResultSet keys = connection.getMetaData().getImportedKeys(null, null, table.toUpperCase(Locale.ROOT))) {
          while (keys.next()) {
            found.add(table + "." + keys.getString("FKCOLUMN_NAME").toLowerCase(Locale.ROOT) + " -> "
                + keys.getString("PKTABLE_NAME").toLowerCase(Locale.ROOT));
          }
        }
      }
    }
    SyncAnalyzer.REFERENCES.forEach((table, refs) -> refs.forEach((column, target) -> known.add(table + "." + column + " -> " + target)));
    for (var join : SyncAnalyzer.JOIN_TABLES.entrySet()) {
      JoinTable j = join.getValue();
      known.add(join.getKey() + "." + j.ownerColumn() + " -> " + j.ownerTable());
      known.add(join.getKey() + "." + j.memberColumn() + " -> " + j.memberTable());
    }
    assertThat(found).as("foreign keys found in the schema").isNotEmpty();
    Set<String> unknown = new HashSet<>(found);
    unknown.removeAll(known);
    assertThat(unknown).as("foreign keys of synced tables missing from REFERENCES / JOIN_TABLES").isEmpty();
    // The converse is not asserted: the primary-image columns are references the analyzer checks without a database FK.
  }

  @Test
  void everyTableOfTheSchemaIsSyncedExcludedOrKnownToBeLocalOnly() throws Exception {
    Set<String> audited = new TreeSet<>();
    for (EntityType<?> entity : entityManagerFactory.getMetamodel().getEntities()) {
      if (Auditable.class.isAssignableFrom(entity.getJavaType())) {
        audited.add(entity.getJavaType().getAnnotation(Table.class).name());
      }
    }
    assertThat(audited).as("every exclusion names a real audited table").containsAll(SyncTables.AUDITED_NOT_SYNCED);
    Set<String> tables = new TreeSet<>();
    try (Connection connection = dataSource.getConnection();
        ResultSet rs = connection.getMetaData().getTables(null, "PUBLIC", "%", new String[] {"TABLE"})) {
      while (rs.next()) {
        tables.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
      }
    }
    assertThat(tables).as("every synced table exists").containsAll(synced());
    Set<String> unaccounted = new TreeSet<>(tables);
    unaccounted.removeAll(synced());
    unaccounted.removeAll(SyncTables.AUDITED_NOT_SYNCED);
    // image_blob travels as blobs/ and thumbs/, sync_node is this installation's own identity.
    unaccounted.removeAll(Set.of(SyncTables.BLOB_TABLE, "sync_node"));
    assertThat(unaccounted).as("a table the sync neither carries nor deliberately leaves out").isEmpty();
  }
}
