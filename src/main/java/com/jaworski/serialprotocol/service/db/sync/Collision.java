package com.jaworski.serialprotocol.service.db.sync;

import java.util.List;
import java.util.Map;

/**
 * One blocking finding of the analysis (docs/sync-spec.md § The report), worded for the
 * person who has to decide, with the resolutions the apply understands.
 *
 * @param id          stable across re-analyses of the same file: {@code TYPE-table-key} (the type's name, e.g. {@code C2-participants-<uuid>}),
 *                    with {@code -via-referenced} appended for a C6; the form posts the
 *                    chosen resolution under this name
 * @param type        C1–C7
 * @param table       the table name
 * @param tableLabel  the table in the user's words
 * @param record      the record as a person would name it
 * @param explanation one sentence on what went wrong
 * @param fields      the columns that differ, when both sides have the row
 * @param local       this computer's side, {@code null} when it has no row
 * @param file        the file's side, {@code null} when it has no row
 * @param resolutions what the user may choose, in display order
 */
public record Collision(
    String id,
    Type type,
    String table,
    String tableLabel,
    String record,
    String explanation,
    List<FieldDiff> fields,
    Side local,
    Side file,
    List<Resolution> resolutions) {

  /**
   * The resolution the form chose for this collision.
   *
   * @param resolutions collision id to resolution code, as posted
   * @throws SyncRefusedException when the form carries no decision, or one this collision does not offer
   */
  public String chosen(Map<String, String> resolutions) {
    String code = resolutions.get(id);
    if (code == null || this.resolutions.stream().noneMatch(r -> r.code().equals(code))) {
      throw new SyncRefusedException("Choose what to do with every collision before applying the import ("
          + tableLabel + " " + record + ").");
    }
    return code;
  }

  public enum Type {
    C1("created on a read-only computer"),
    C2("edited on both computers"),
    C3("deleted on one, edited on the other"),
    C4("number used twice"),
    C5("course type code used twice"),
    C6("dangling reference"),
    C7("deleted record still in use here");

    private final String title;

    Type(String title) {
      this.title = title;
    }

    public String title() {
      return title;
    }
  }

  /**
   * One side of a collision: who last touched the row and when, in the words the page shows
   * ("changed on biuro-2 on 24/10/2026 15:02", "deleted on biuro-1 on ...").
   */
  public record Side(String nodeName, String at, boolean deleted) {
    public String describe() {
      return (deleted ? "deleted on " : "changed on ") + nodeName + (at == null ? "" : " on " + at);
    }
  }

  public record FieldDiff(String field, String localValue, String fileValue) {
  }

  /** @param code what the form posts; @param label what the radio button says */
  public record Resolution(String code, String label) {
  }
}
