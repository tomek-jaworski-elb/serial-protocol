package com.jaworski.serialprotocol.service.db.sync;

import com.jaworski.serialprotocol.service.db.sync.Collision.Resolution;
import com.jaworski.serialprotocol.service.db.sync.Collision.Type;
import com.jaworski.serialprotocol.service.db.sync.SyncAnalysis.RowPlan;
import com.jaworski.serialprotocol.service.db.sync.SyncAnalyzer.JoinTable;
import com.jaworski.serialprotocol.service.db.sync.SyncTables.SyncTable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * C7 (docs/sync-spec.md § Analysis): the file deletes a record that a live record kept here
 * still refers to.
 *
 * <p>{@code SyncAnalyzer.checkReferences} looks only from a file row to what it points at, so
 * a file tombstone of a participant, photo, course type... would otherwise leave local children
 * pointing at it. One collision is raised per deleted parent record, offering the single
 * decision that keeps the database consistent: keep the record and ignore the file's deletion.
 * A child the same file deletes or replaces is not a reason: the planned rows are judged by
 * C6. Only planned deletions are looked at: the file's tombstone of a C3 collision is written
 * only when the user picks "keep it deleted", and {@code SyncApplyService} refuses that choice
 * when a live record would be left pointing at it, so the two never ask the same thing twice.</p>
 */
final class SyncDeletedParents {

  private SyncDeletedParents() {
  }

  /**
   * @param merged the local rows overlaid with the planned file rows
   * @param local  the local rows as read
   * @param plan   the planned inserts and updates
   */
  static List<Collision> find(SyncAnalyzer analyzer, Map<String, Map<String, SyncRow>> merged,
      Map<String, Map<String, SyncRow>> local, List<RowPlan> plan) {
    Set<String> planned = new HashSet<>();
    List<RowPlan> deletions = new ArrayList<>();
    for (RowPlan p : plan) {
      planned.add(p.table() + "|" + p.key());
      if (p.fileRow().isDeleted()) {
        deletions.add(p);
      }
    }
    List<Collision> result = new ArrayList<>();
    for (RowPlan deletion : deletions) {
      SyncRow here = local.get(deletion.table()).get(deletion.key());
      if (here == null || here.isDeleted()) {
        continue;
      }
      List<String> users = users(analyzer, merged, local, planned, deletion.table(), deletion.key());
      if (!users.isEmpty()) {
        result.add(collision(analyzer, deletion, here, users));
      }
    }
    return result;
  }

  /** The live records kept here, and not replaced by the file, that point at {@code table/key}. */
  private static List<String> users(SyncAnalyzer analyzer, Map<String, Map<String, SyncRow>> merged,
      Map<String, Map<String, SyncRow>> local, Set<String> planned, String table, String key) {
    List<String> users = new ArrayList<>();
    for (Map.Entry<String, Map<String, String>> refs : SyncAnalyzer.REFERENCES.entrySet()) {
      for (Map.Entry<String, String> ref : refs.getValue().entrySet()) {
        if (!ref.getValue().equals(table)) {
          continue;
        }
        for (Map.Entry<String, SyncRow> child : merged.get(refs.getKey()).entrySet()) {
          if (!child.getValue().isDeleted() && !planned.contains(refs.getKey() + "|" + child.getKey())
              && key.equals(child.getValue().text(ref.getKey()))) {
            users.add(SyncAnalyzer.label(SyncAnalyzer.table(refs.getKey())).toLowerCase(java.util.Locale.ROOT) + " "
                + analyzer.name(refs.getKey(), child.getValue()));
          }
        }
      }
    }
    for (Map.Entry<String, JoinTable> join : SyncAnalyzer.JOIN_TABLES.entrySet()) {
      JoinTable j = join.getValue();
      if (!j.memberTable().equals(table)) {
        continue;
      }
      for (SyncRow member : local.get(join.getKey()).values()) {
        SyncRow owner = merged.get(j.ownerTable()).get(member.text(j.ownerColumn()));
        if (key.equals(member.text(j.memberColumn())) && owner != null && !owner.isDeleted()
            && !planned.contains(j.ownerTable() + "|" + member.text(j.ownerColumn()))) {
          users.add(SyncAnalyzer.label(SyncAnalyzer.table(j.ownerTable())).toLowerCase(java.util.Locale.ROOT) + " "
              + analyzer.name(j.ownerTable(), owner));
        }
      }
    }
    return users;
  }

  private static Collision collision(SyncAnalyzer analyzer, RowPlan deletion, SyncRow here, List<String> users) {
    SyncTable table = SyncAnalyzer.table(deletion.table());
    String shown = users.size() > 3 ? String.join(", ", users.subList(0, 3)) + " and " + (users.size() - 3) + " more"
        : String.join(", ", users);
    return new Collision(Type.C7.name() + "-" + table.name() + "-" + deletion.key(), Type.C7, table.name(),
        SyncAnalyzer.label(table), analyzer.name(table.name(), here),
        "The file deletes this record, but records here still refer to it: " + shown + ".",
        List.of(), analyzer.side(here), analyzer.side(deletion.fileRow()),
        List.of(new Resolution("skip-row", "Keep this record, ignore the file's deletion")));
  }
}
