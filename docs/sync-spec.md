# Offline synchronisation — Specification

Specification for moving the certificates database between installations that share no network,
agreed 2026-10-24 and to be implemented over the seven stages listed at the end. It builds on the
database repair (Flyway, `Auditable`, tombstones, `IdAllocator`, `ImageBlob`) described in
`.claude/rules/domain-persistence.md`. The operator's view (what to click, what a collision
means) is [`sync-howto.md`](sync-howto.md); the code map is the "USB-stick synchronisation"
section of `.claude/rules/domain-persistence.md`; the invariants are in `CLAUDE.md`, mirrored
in `AGENTS.md`.

## Decisions this rests on

| Question | Decision (user, 2026-10-24) |
|---|---|
| Who writes? | **Any installation.** Edits on both computers are a normal, supported workflow; every record changed on this computer that differs in the file is asked about (U4 "always ask"). Nothing is passed around as a "current writer" state. |
| How does the data travel? | A file on a USB stick, between **any** two installations. No LAN, no Internet. |
| What is in the file? | **The whole database**, not a delta: every row of every synchronised table, tombstones included, the `id_sequence` rows and the image blobs. |
| An edit on a read-only installation? | **Not blocked.** The next import detects it, reports the exact place (table, record, field), explains the problem and offers a resolution. |
| Mode of an installation | **Active by default**, set by the `sync.mode` property at every start (user, 2026-10-24). A computer that is not meant to be edited is configured as `READ_ONLY`; nothing in a sync file changes a node's mode. |
| Safety net on import? | Before any import the application writes a backup of the current state (`.bak`, same format) to a directory set by a property; the newest 20 are kept (property). |
| Business numbers across installations? | Unchanged: one continuous sequence, carried in the file. Two computers can hand out the same number between exchanges; that is detected on import (C4) and resolved by renumbering, so per-node ranges are not used. |
| Application version | The same on every installation; a file from a different schema version is refused. |
| Who operates it? | **Every logged-in user** (role `USER`) exports, imports and backs up on their own computer; only an admin restores a backup or issues a new node id (user, 2026-10-24). |
| Resolving "edited on both" (C2) | **Whole record**: the report shows both versions field by field and the operator keeps one side. No per-field merge in the first version (user, 2026-10-24). |
| Size | The production database with photos is **under 200 MB** today (user, 2026-10-24), so the file fits in memory; the exporter still streams because it is no harder, the importer may read the ZIP from the work directory entry by entry. |

The rejected alternatives, for the record: SymmetricDS (AGPL since Sep 2026, built for concurrent
writers we do not have), a delta file (needs every node to remember what it sent to whom, which a
stick travelling between arbitrary machines breaks), and wipe-and-load as the sync mechanism
(loses whatever the receiver typed; it survives only as the explicit *restore* of a backup).

## Vocabulary

- **Node**: one installation with its own database. Identified by a UUID generated on first
  start and a human name (`sync.node-name`, default: host name).
- **Active** / **read-only**: the node's *mode*, read from `sync.mode` at start-up (default
  `ACTIVE`). It is a property of the installation, nothing in the data; which active node is the
  one editing at the moment is an agreement between the operators, which is why the import must
  detect violations.
- **Sync file**: `<node-name>-<yyyyMMdd-HHmm>.sync`, a ZIP, full snapshot. A **backup** is the same
  format with the `.bak` extension, written by the application itself.
- **Origin**: the node that made the last change to a row (`origin_node` column).
- **Collision**: a row (or a unique value) whose local and file versions cannot both be kept
  without a human decision.

## File format (a contract: `SyncFormatTest` pins it)

```
manifest.json
tables/participants.jsonl        one JSON object per row, every column, column names as in SQL
tables/courses.jsonl
tables/...                       all tables listed below, including empty ones
blobs/<image uuid>.bin           image_blob.image_data
thumbs/<image uuid>.bin          image_blob.image_thumb_data (absent when the thumb is null)
```

`manifest.json`:

```json
{
  "format": 1,
  "schemaVersion": "10",            // highest applied Flyway version
  "appVersion": "3.0",
  "node": {"id": "…uuid…", "name": "biuro-1"},
  "exportedAt": "2026-10-24T15:32:10Z",
  "mode": "ACTIVE",                 // the exporter's mode at export time, informational
  "backup": false,                  // true in a .bak
  "rows": {"participants": 412, "courses": 1203, "...": 0},
  "blobs": 388
}
```

Synchronised tables, in foreign-key order (import inserts in this order, deletes in reverse):
`course_type`, `image`, `image_blob` (as files, see above), `participants`, `course_counter`,
`trainer`, `lecturer`, `technician`, `trainer_image`, `lecturer_image`, `technician_image`,
`courses`, `courses_trainers`, `courses_lecturers`, `courses_technicians`, `student`, `instructor`,
`id_sequence`. Not synchronised: `flyway_schema_history`, `sync_node`.

Rows are exported and imported **through JDBC, never through Hibernate**: the file carries
`version`, `created_at`, `updated_at`, `deleted_at` and `origin_node` verbatim, and an entity save
would overwrite all of them. Values are written as JSON strings for UUID, timestamps (ISO-8601
UTC with six fraction digits, `2026-01-02T03:04:05.123456Z`) and dates, Base64 strings for the
in-row binary columns of the legacy tables (`student_photo`, `instructor_photo1..4`), numbers
for the rest, `null` for NULL. The encoding follows the JDBC column type, not the Java class the
driver returns, so H2 and MariaDB write the same text; a UUID column is told apart by its type
name because H2 reports it as BINARY(16). Join-table rows have no audit
columns; they belong to their owning row (a course's crew, a person's photo set) and are replaced
together with it.

Streaming on both sides: the exporter writes the ZIP entry by entry into the backup file or, for
a download, into a scratch file under `sync.work-dir` that is copied to the HTTP response once the
snapshot transaction has ended; the importer reads the staged file entry by entry. Nothing holds
all blobs in memory.

## Schema changes (`V12__sync.sql`)

```
sync_node        node_id uuid PK, node_name varchar(100),
                 last_export_at, last_import_at, last_import_file varchar(255), last_sync_at
<every synchronised row table>   origin_node uuid NULL      (10 tables: 8 custom, student, instructor)
```

- The migration inserts the single `sync_node` row with a random id (MariaDB `UUID()`).
  `SyncNodeService` also creates the row on `ApplicationReadyEvent` when it is missing, as
  `IdAllocator.ensureSequences` does, because the H2 test profile runs without Flyway. The mode
  is not stored: it comes from `sync.mode` on every start.
- **Never clone a database volume to set up a second computer**: the copy carries the same
  `node_id`, and two nodes with one id cannot tell their changes apart. A new installation starts
  empty and receives its data by importing a sync file. `/sync` offers "new node id" (admin) for the
  case where it happened anyway.
- Stamping needs the node id inside an entity callback. The listener is a Spring bean
  (`@EntityListeners(OriginStamper.class)` on `Auditable`); Boot registers Hibernate's
  `SpringBeanContainer`, so the listener is constructor-injected with `NodeIdentity`.
- `origin_node` is stamped by `Auditable` (`@PrePersist` / `@PreUpdate`) from a `NodeIdentity`
  bean. A soft delete goes through `@SQLDelete` and therefore keeps the previous origin; the
  analysis reads `deleted_at` itself and counts any local tombstone as a local change. Rows
  written before V12 keep `NULL` and are treated as "origin unknown, not changed here" until they
  are next edited or deleted; two live rows that are NULL on both sides and differ are a C2
  (neither side can be told to be newer).
- `last_sync_at` is the time of the last import or restore, for display only.

## Modes

| | Active (`sync.mode=ACTIVE`, the default) | Read-only (`sync.mode=READ_ONLY`) |
|---|---|---|
| Forms | as today | work, but the page shows a persistent warning bar ("This computer is configured read-only; changes made here will be reported as collisions on the next import") and every successful save adds a warning toast |
| Export | allowed | allowed, with a warning on the page: it is the only way edits made there reach the other computer, where they surface as collisions; the manifest carries `mode=READ_ONLY` and the report on the other side says so |
| Import | allowed | allowed |

The mode is a `SyncProperties` value, exposed to every template by a `@ControllerAdvice` model
attribute so `fragment.html` can render the bar, and shown on `/sync`. Changing it means
changing the property (or the environment variable) and restarting; there is no switch in the UI.

## Export

`GET /sync` shows node id, name, mode, last export, last import and the backup list.
`POST /sync/export` writes the file to a scratch file under `sync.work-dir` inside one
`REPEATABLE READ` transaction, so the file is a consistent snapshot even if someone saves
meanwhile, then sends it as a download with a known length and sets `last_export_at`
**after** the download completed without error (an export settles nothing: see Analysis). The transaction and its connection
end before the download starts, so a slow client never holds a snapshot open; the scratch file is
deleted whatever happens.

## Import

Two steps, so nothing is written before a human has seen the report.

1. `POST /sync/import` takes the file as the **raw request body** (`application/octet-stream`,
   the name in `X-Sync-File-Name`, the CSRF token in `X-CSRF-TOKEN`; `sync.html` sends it with
   `fetch`). It is copied to `sync.work-dir` under a random token, counted against
   `sync.max-file-size` as the bytes arrive (413 and nothing left behind beyond it), and the JSON
   answer carries the `location` `/sync/import/{token}` that the page opens. At most
   `sync.max-staged` (3) uploads wait at once and together take at most `sync.max-staged-total`
   (4 GB): a further upload is refused until one is applied or discarded. A token works only for
   the user who uploaded the file (another user gets the same "no longer available" as for an
   unknown token), and the file name header is reduced to a safe name or refused (400) before
   anything is created. A disk or I/O fault is logged and shown as a generic message, never as
   the exception text. The upload is not
   multipart: the container's multipart limit is global and stays at 10 MB for photos, and
   Spring Security's CSRF filter would parse a multipart body before the user is known. The report
   page runs the **analysis** and shows the manifest, counts, and
   the collision report. A file that cannot be imported (not a sync file, our own export, another
   schema version, a row whose timestamps or origin cannot be parsed) is refused there and the
   upload is discarded at once; a server fault during the analysis keeps it, so a refresh can
   succeed. Staged files and export scratch files older than `sync.work-ttl` (default 2 h) are
   removed before an upload is staged or an export scratch file is made.
2. The report page lists every collision with a resolution to choose; `POST
   /sync/import/{token}/apply` refuses while any blocking collision has no resolution, then
   writes the backup, applies everything in one transaction, updates `sync_node` and shows a
   summary.

### Analysis

For every synchronised table, rows are matched by primary key. `self` is the local node id.
There is **no time-based "delivered" bookkeeping**: an export, an import or a restore never makes
a local edit stop counting as changed here, so a row edited on both computers is always asked
about, however many files crossed in between (a row authored on B, imported here and edited here
collides with B's next file, which still carries the old copy). More collisions than strictly necessary are the
accepted price; a silent overwrite is not. Two facts drive the decision:

- **changed here** = the local row's `origin_node` is `self` (it was last edited here) or the
  local row is a tombstone. A soft delete is an `@SQLDelete` UPDATE that bypasses `OriginStamper`,
  so a row deleted here keeps the origin of its last edit, possibly `NULL` for a row written
  before V12; the tombstone itself is the local change, whatever the origin says, and a stale
  file row must never resurrect it. A live row with `origin_node = NULL` was never edited since
  V12 and counts as untouched;
- **changed there** = the file row's `origin_node` is not `self` and the file row differs from
  the local one. A file row whose origin *is* `self` is this node's own earlier state coming
  back (we exported it, nobody touched it, the stick returns), never a competing change --
  with one exception: a soft delete bypasses `OriginStamper`, so a tombstone keeps the origin
  of its last edit. A tombstone in the file whose `deleted_at` the local row does not have is
  therefore "changed there" whatever its origin says; this is how a deletion made on computer B
  of a row created on computer A reaches A.

`sync_node.last_sync_at` (last import or restore) is shown on the page; the analysis does not
read it.

`version` orders two states of one row; `updated_at` only breaks ties and is shown to people,
because the computers' clocks are not synchronised.

| Local | File | Outcome |
|---|---|---|
| absent | present | **insert** |
| present | absent | created locally after the file was made. On an active node: keep (notice "not in file"). On a read-only node: **collision C1 "created on a read-only computer"** |
| equal (same `version`, `updated_at`, `deleted_at`, `origin_node`) | — | nothing |
| not changed here, changed there | — | **update** (file wins; if the file's `version` is lower it is a stale stick: keep, notice "file is older than this computer for this row") |
| changed here, not changed there (file origin is `self`) | — | keep, no notice |
| changed here **and** changed there, live on both sides | — | **collision C2 "edited on both computers"** |
| changed here and there, deleted on one side, edited on the other | — | **collision C3 "deleted on one, edited on the other"** |
| deleted on both sides | — | nothing (keep the earlier `deleted_at`) |
| live rows with `origin_node = NULL` on **both** sides that differ (written before V12) | — | **collision C2** with its own wording (the first exchange may ask about many old records); identical rows are nothing |
| live row with `origin_node = NULL` (written before V12, never edited since), file row from another node | — | treated as "not changed here": the file wins; a NULL-origin tombstone is changed here (a stale live file row gives a C3, never a resurrection) |

Then, over the merged result, before anything is written:

| Check | Collision |
|---|---|
| two different records (local vs file) with the same `participants_id`, `courses_id` or `course_counter_counter` | **C4 "number used twice"** |
| two different `course_type` rows with the same `code` (case-insensitive) | **C5 "course type code used twice"** |
| a file row referencing a participant, course type, counter, trainer, lecturer, technician or image that exists on neither side, or only as a tombstone when the referencing row is live | **C6 "dangling reference"** |
| the file deletes (a planned tombstone) a record that is live here, and a live record kept here refers to it (a child row not replaced by the file, or a join row of a live course) | **C7 "deleted record still in use here"**, one per deleted record. The file's tombstone of a C3 is not looked at here (no second prompt for one record); see "Apply" |
| file `schemaVersion` ≠ local | refused before analysis (the local value is `Flyway.info().current()`, read through an `ObjectProvider<Flyway>` because the H2 profile has no Flyway bean; tests pass the version explicitly) |
| file made by this very node | refused ("this is our own export"; a backup is restored on the restore page, not imported) |
| `id_sequence` | no collision: import takes `MAX(file.next, local.next, highest number in use + 1)` per sequence |
| image blobs | no collision: a blob is written only when `image_blob` has no row for that id; bytes never change after upload |

C1–C7 are *blocking*; notices are listed but need no decision.

### The report

One entry per collision:

- **where**: table in the user's words ("Participant"), the record as a person would name it
  (name, surname and number; course by number, participant and type; type by code), the field(s)
  that differ;
- **both values**, each with its `updated_at` and origin node name ("changed on *biuro-2* on
  24/10/2026 15:02"); for C3 which side deleted and when;
- **what went wrong**, one sentence per type, e.g. C2: "This record was edited on this
  computer and is different in the file; choose which version to keep." C4: "Participant number 118
  was given to Anna Nowak on *biuro-1* and to Jan Kowalski on *biuro-2*; numbers are unique and are
  printed on certificates."
- **resolutions** (radio buttons): C1 keep local / discard local; C2 take file / keep local
  (whole record, no per-field merge); C3 keep deleted / keep edited; C4 keep
  file's number and renumber local to the next free / keep local's and renumber file's; C5 same
  with codes; C6 skip the referencing row / keep the referenced tombstone alive again; C7 only
  "keep this record, ignore the file's deletion" (`skip-row`; deleting it would leave live
  records pointing at a tombstone). The logic is `SyncDeletedParents`, not `SyncAnalyzer`.

Entries are grouped by table, blocking ones first. The same report is written as
`<backup>.report.json` next to the backup written for that import, for the record.

### Apply

In one JDBC transaction, in the table order above: inserts and updates of live rows, tombstone
updates, join-table rows replaced per owning row, blobs streamed in, sequences adjusted, and the
resolutions' renumberings last. After all resolutions, a last check makes sure no live row the import writes
points at a tombstone it writes: a planned deletion left with live users because a C6 "skip" kept a local child
is dropped like a C7 "keep" (listed in the changes), and a C3 "keep it deleted" that would leave live users is
refused with the record named, so the operator picks "keep the edited record". `version` is written as in the file, so later optimistic checks
on every node keep working. The transaction also updates `sync_node`
(`last_import_at`, `last_import_file`, `last_sync_at`). Any failure rolls everything back;
the backup written just before stays. The transaction starts by reading the local tables again
and refuses ("the … records changed while the backup was being written; read the file again")
when any audited row differs from the state the report was analysed against: the backup can
take a while and an edit made meanwhile must not be overwritten unseen. Thumbnails arrive with the file; `ThumbnailBackfill` is
triggered once afterwards for rows that came without one.

Details settled with the implementation (`SyncApplyService`):

- Resolutions are applied in two passes, every C1–C5 first and the C6s after, and a C6 "skip the
  row" or "bring back" whose referencing row is no longer written (its C2/C3 was decided in this
  computer's favour) does nothing. The analysis marks such a C6 as conditional in its wording.
- A C4/C5 "keep the file's number/code" whose local holder is itself replaced by the file's copy
  (a C2/C3 taken from the file) renumbers nothing: the file cannot hold one number twice. Rows
  are then written updates first, the holder of a number before the row that takes it, inserts
  last, because the unique index is checked row by row; two updates that swap their numbers
  park one of them on a fresh number first.

- The file is analysed again inside the apply, against the database as it is now; a decision
  whose collision is gone refuses the import with "read the file again". Inside the apply
  transaction the local tables are read once more with `SELECT ... FOR UPDATE`
  (`SyncLocalReader.readLocked`, which refuses to run outside a transaction, because
  `FOR UPDATE` locks nothing in autocommit): an audited row that differs from the analysed
  state refuses the import, and the lock keeps a page from editing a row between that check
  and the writes.
- Resolutions are applied in three passes: C1–C3 decide which file rows are written; C6 and
  then C7 skip or bring back among those (a C7 "keep" drops the file's tombstone and leaves the
  local record as it is) and the dependants of a skipped row go along; C4/C5
  last, because whether a number's local holder is replaced by the file's copy (nothing to
  renumber) or stays (and must move) is only known once the skips are final. A C4/C5 whose
  own file row was skipped meanwhile (a C6 "skip row" or a dependant of one) renumbers
  nothing either way: the number or code never reaches the database.
- A local row a resolution changes (a discarded C1 edit, a renumbered C4/C5 record, a C6
  record brought back) is written as an edit made here now: `version + 1`, `updated_at = now`,
  `origin_node = self`. It then travels with the next export, and the next analysis sees it
  as this computer's. Such local changes run before any file row is written.
- A row the file renumbers (C4 "keep local's number", C5 "keep local's code") is written with
  the new number and otherwise as in the file, so its `version` stays the file's.
- Renumbering takes from the sequence as it will be after the import: `max(file next, local
  next, highest number on either side + 1)`, then one up per renumbering. C5 renames to
  `CODE-2`, `CODE-3`, ... the first free case-insensitively on either side.
- The reference check covers the planned rows and the file side of every C2/C3 row, so a
  resolution that takes the file's version cannot bring a dangling reference in behind the
  report's back. The C6 id names the referenced record too
  (`C6-<table>-<key>-<column or join table>-<referenced key>`), so two dangling members of one
  owner get two decisions.
- A C6 "skip the row" also skips its join-table rows and, transitively, every file row that
  refers to the skipped one (a course of a skipped participant, the crew rows of a skipped
  course); each skip is listed in the report's changes. A C6 "bring back" clears `deleted_at`
  on the referenced record: when the file carries the same tombstone, the file's row is written
  live (`version + 1`, `updated_at = now`, `origin_node = self`) instead of the tombstone, so
  the revival is not overwritten by the file row written afterwards.
- A reference is satisfied by a row the import writes or by a local row; a skip only drops the
  file's row from the plan, the local row stays as it is and still answers for its dependants.
  A local tombstone satisfies only a reference from a deleted row, unless a C6 "bring back"
  revives it (the same rule as the analyzer's). A skipped row that is a tombstone here or
  absent therefore takes its live dependants from the file with it.
- The staged upload is discarded after a successful apply and kept after an apply refused for
  a missing resolution, so the report page can be opened again.
- Once the transaction has committed, nothing that follows (writing the report file,
  discarding the upload, pruning the backups, rebuilding stale thumbnails) can fail the import
  or the restore: a failure is logged and the result still reports what was written.
- A thumbnail rebuild (`ImageService.refreshThumbnail`, run by `ThumbnailBackfill`) writes the
  thumbnail columns with bulk statements and leaves `version`, `updated_at` and `origin_node`
  alone, so a generator bump on both computers does not turn every photo into a C2.

## Backups

- `SyncBackupService.writeBackup(reason)` runs the exporter into
  `${sync.backup-dir}/<node-name>-<yyyyMMdd-HHmmss>-<reason>.bak` (`reason` ∈ `before-import`,
  `before-restore`, `manual`). `prune(justWritten)` deletes the oldest files beyond `sync.backup-keep`, never `justWritten`,
  (`0` keeps every file) and is called by the import, the restore and the manual backup only
  after they succeeded; an import refused after its backup was written deletes that backup again, so a refused import keeps every older one, and restoring the oldest of
  `sync.backup-keep` files does not delete the file being restored under its own
  `before-restore` backup. The exporter writes to a `.part` name and renames when complete, so a
  crash never leaves a half file that looks restorable; a second backup within the same second
  gets a `-2`, `-3` suffix instead of overwriting. Only `.bak` files in the directory count.
- Called before every import apply and every restore; also from a "Back up now" button.
- `/sync` lists the backups with size and date and offers **download** to everyone and
  **restore** to admins.
- **Restore** (`POST /admin/sync/restore/{file}`, `ROLE_ADMIN`) is *replace* mode: its own `before-restore`
  backup, then every synchronised table is emptied in reverse order and loaded from the file
  inside one transaction. It never runs the collision analysis; it answers "the last import was a
  mistake". The node keeps its id.
- Details settled with the implementation (`SyncRestoreService`): only a file whose manifest says
  `backup=true` is restored (a `.sync` from another node is refused with a pointer to Import), a
  file whose ZIP lacks a `tables/<name>.jsonl` entry is refused as incomplete (the reload would
  empty that table), and
  the schema version must match as for an import. `image_blob` is emptied first and reloaded from
  `blobs/` and `thumbs/` in full. The restore is recorded as the node's last import (`last_import_file`
  is the backup's name) so the page shows it; no `.report.json` is written. `ThumbnailBackfill`
  runs once afterwards. The `before-restore` backup restores the state before the restore, so a
  restore is itself undoable.
- **New node id** (`POST /admin/sync/node-id`, `ROLE_ADMIN`, `SyncNodeService.renewId`) replaces the
  `sync_node` row with a fresh random id and the same name; the export/import history starts over. Rows last edited here
  move to the new id in the same transaction (`origin_node` remapped), so they still count as changed here.

## Properties

```
sync.mode=${SYNC_MODE:ACTIVE}                         # ACTIVE | READ_ONLY, read at start
sync.node-name=${SYNC_NODE_NAME:}                      # empty = InetAddress.getLocalHost().getHostName()
sync.backup-dir=${SYNC_BACKUP_DIR:./sync-backups}     # a volume in docker-compose
sync.backup-keep=${SYNC_BACKUP_KEEP:20}               # 0 = never delete
sync.work-dir=${SYNC_WORK_DIR:${java.io.tmpdir}/serial-protocol-sync}   # docker-compose: the server-sync-work volume on /app/sync-work (not tmpfs)
sync.work-ttl=2h
sync.max-staged=3                                      # uploads waiting between report and apply
sync.max-staged-total=4GB                              # their total size on disk
sync.max-file-size=2GB                                 # the import body only; multipart stays 10MB
```

`spring.servlet.multipart.*` stays at 10 MB (photos); the sync import does not use it.

### Limits on what a file may demand

A ZIP header's sizes are the sender's claim, so every limit counts the bytes really read
(`SyncByteBudget`, `SyncLimits`): the manifest and all table entries share one budget of
16 MB unpacked (rows are held in memory as maps, about ten times their JSON), at most 50 000
entries and 50 000 rows, one row (line) of at most 256 KB (checked while the line is read, so a
single-line entry cannot be buffered whole), a photo or thumbnail of at most 16 MB (photos are 10 MB
at most) and 8 GB of photos per import or restore. The numbers are sized for the container's
`-Xmx512m`: an import holds the file's rows once and the local tables twice, and the file's share
(16 MB of JSON, about 160 MB of heap at worst) is the part a crafted file controls; the fixed
constants and the arithmetic are in `SyncLimits`. Anything over is refused with a
`SyncRefusedException` and a message; the same limits apply to a restore. Only one operation runs
at a time (`SyncLock`, `tryLock`): the import report and apply, export, restore and every backup
write take it, and a second one is refused at once with "Another synchronisation operation ... is
running" (an upload whose report is refused that way is kept).

The export and every backup apply the same caps on the way out, counted while the file is
streamed: when the tables, rows, a row's length, a photo, the photo total or the entry count would
exceed what the reader accepts, the export fails with a message naming the limit and the partial
file is deleted, so no file or backup is produced that this program could not read back.
Uploads in flight reserve their whole allowance of `sync.max-staged-total` when they start and are
never purged by the TTL while being written.

## Security and UI

- `/sync/**` (status, export, import, apply, back up now, backup download) is open to every
  authenticated user, like the database pages. `/admin/sync/**` (restore, new node id) is
  `ROLE_ADMIN` through the existing `/admin/**` rule; the page renders those two controls inside
  `sec:authorize="hasRole('ADMIN')"`.
- One page, `templates/sync.html`, on the shared layout: status card, export form, import form,
  backup table. The report is `templates/sync-report.html`. A "Sync" entry joins the database
  dropdown in `fragment.html` for `USER` and `ADMIN`; an `OPERATOR` (tracks only) does not see it and gets 403 on `/sync`.
- The read-only bar is part of `fragment.html` and therefore on every page.

## Testing

- `SyncCollisionTest`: the analysis table above as unit tests on in-memory row pairs, one test per
  cell and per collision type.
- `SyncRoundTripTest` (H2): export → import into an empty database → identical rows, sequences
  and blobs; then edit both sides and import again → the expected report.
- `SyncSchemaCompletenessTest` (H2): every audited entity is in `SyncTables.TABLES` or in
  `AUDITED_NOT_SYNCED` (`app_user`), the analyzer's hand-kept maps cover the synced tables, and every
  foreign key of a synced table is in `REFERENCES` / `JOIN_TABLES`.
- `SyncReaderLimitsTest`, `SyncUploadLimitTest`, `SyncSingleFlightTest`: the limits above, the
  bounded upload and the single-flight refusal.
- `SyncFormatTest`: a golden `src/test/resources/golden/sync/` file is readable and the exporter
  reproduces its manifest and row shapes (the contract).
- `SyncMariaDbTest` (Testcontainers, skipped without Docker): the round trip on MariaDB, because
  UUID and timestamp types come back through JDBC differently from H2.
- Details settled with the implementation (stage 6): `SyncMariaDbTest` runs the Flyway schema on
  `mariadb:11.8`, seeds the fixture plus 120 photos of 64 KB, exports, imports into the emptied
  database, then damages rows and restores the backup; every row and every photo must come back
  byte for byte. Hibernate stores an `Instant` audit column as the **UTC wall-clock time** in
  `DATETIME(6)` on MariaDB (and as an offset value in H2's `TIMESTAMP WITH TIME ZONE`), so the
  exporter's read through a UTC calendar is the exact inverse on both databases and a file
  carries the same `...Z` text whichever database and JVM time zone wrote it. The fixture binds
  its seed instants the same way (`SyncFixture.update`); plain `setObject(OffsetDateTime)` through
  the MariaDB driver would store the *local* wall time and shift every audit column by the zone
  offset. Only `deleted_at` is set by the database itself (`CURRENT_TIMESTAMP(6)` in `@SQLDelete`),
  so it follows the session time zone, which is why every pooled connection is pinned to UTC
  (`spring.datasource.hikari.connection-init-sql=SET time_zone = '+00:00'`,
  `SchemaMigrationTest.everyConnectionRunsInUtc…`) whatever the server or the JVM runs in. The reader keeps
  table rows in memory and streams blobs through the work directory, which fits a database an
  order of magnitude larger than today's; `JAVA_TOOL_OPTIONS` in docker-compose stays at 512 MB.
  The backup directory in docker-compose is the named volume `server-sync-backups` mounted on
  `/app/sync-backups` (`SYNC_BACKUP_DIR`), created in the image so that it belongs to `aisuser`.
- `SyncPageTest`: the page as `user`, the mode bar, restore refused for `user` and allowed for
  `admin`, the two-step import.
- `ListPagesLoadNoImageBlobsTest` keeps guarding that none of this makes a list load blobs.

## Invariants (in `CLAUDE.md`, mirrored in `AGENTS.md`)

- Sync and backup files are written and read through JDBC, never through entities; audit columns
  travel verbatim.
- The sync file format is a contract pinned by `SyncFormatTest`; a change bumps `format` in the
  manifest and the importer keeps reading the previous one.
- `sync_node` and `flyway_schema_history` are never exported.
- Import never writes before the report was shown and every blocking collision has a resolution.

## Known limitations

- Restoring an older backup and then importing a file that holds this computer's own newer edit
  ignores that edit (its origin is this computer, so it is not seen as a change made elsewhere).
- A join row (for example a course's trainer) whose member is skipped is dropped from its owner;
  the report lists the drop.
- Versions rank two histories of one row only when the local row has an origin; a NULL-origin
  local row yields to a differing file row.

## Implementation plan

One commit per stage, as for the repair; a stage starts on request.

| Stage | Scope | Done when |
|---|---|---|
| 1 | This specification; `sync.*` properties with defaults (`sync.mode` default `ACTIVE`); `NodeIdentity` + `SyncNodeService`; `V12__sync.sql`; `origin_node` stamping in `Auditable`; mode from the property shown as the bar in `fragment.html`; `/sync` page with status; nav entry | `SchemaMigrationTest` green; a test pins that a save stamps `origin_node` and that the bar shows with `sync.mode=READ_ONLY` |
| 2 | Exporter (JDBC, streaming ZIP, manifest, blobs); download endpoint; `SyncBackupService` with retention; "Back up now"; golden file | `SyncFormatTest`, backup retention test |
| 3 | Reader + analysis (`SyncAnalyzer`, `Collision` types C1–C7, notices); staging of uploads; report page with resolutions; limits on what a file may demand (`SyncLimits`); the multipart limit is untouched (the import is a raw body) | `SyncCollisionTest` covers every row of the analysis table; report renders with the user-facing wording |
| 4 | Apply: one-transaction import with resolutions, renumbering, sequences, blobs, `sync_node` update, report JSON next to the backup | `SyncRoundTripTest` (H2) |
| 5 | Restore from a backup (replace mode), backup list with download | restore round trip on H2; the restore never runs analysis |
| 6 | `SyncMariaDbTest` on Testcontainers; large-file behaviour (streaming, memory); docker-compose volume for the backup dir; `.gitignore` | round trip on MariaDB 11.8 with a 3-digit number of blobs |
| 7 | Docs: this file cross-referenced, `.claude/rules/domain-persistence.md` and `CLAUDE.md` invariants, operator how-to (export, import, restore) in `docs/sync-howto.md` | mirrored blocks in `AGENTS.md` updated in the same commit |

Settled in stage 3:

- a tombstone that reappears live in the file (someone restored it elsewhere) is a C3 whenever
  the local row is a tombstone, whatever its origin (`SyncCollisionTest`);
- "changed here" is `origin_node == self` or a local tombstone: a *live* row with a NULL
  origin (written before V12) counts as untouched, a tombstone never does, so a stale file row
  cannot resurrect a row deleted here;
- the report page is `sync-report.html` under `/sync/import/{token}`; the upload is staged under
  `sync.work-dir` (`SyncStaging`, token in the URL, purged after `sync.work-ttl`) and analysed
  on every view of the report, never on the upload itself. The analysis is `SyncAnalyzer`, a pure class over `SyncRow` maps, so the
  decision table is tested without a database.
