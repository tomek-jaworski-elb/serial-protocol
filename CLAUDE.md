# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

**This file is the single source of truth for agent guidance.** The other agent files are pointers to it:

- `AGENTS.md` (Codex, Cursor, Copilot, Windsurf, Zed, Jules, Aider) mirrors exactly three blocks of this file, verbatim: **commands**, **invariants** and **conventions**. Each is fenced here by `<!-- mirror:begin NAME -->` / `<!-- mirror:end NAME -->` and by the same markers in `AGENTS.md`. Nothing else is copied.
- `.github/copilot-instructions.md` is a pointer with no content of its own.
- `GEMINI.md` imports this file (`@./CLAUDE.md`) and the five rule files, so Gemini sees everything unconditionally.

When you edit a mirrored block, make the same edit inside the markers in `AGENTS.md` in the same change. Put every other piece of new guidance in the matching path-scoped rule under `.claude/rules/` (see "Where the rest lives"), or here if it must hold in every session.

## Stack

Java 25, Spring Boot 4.1.3 (`jakarta.*`), Maven wrapper, MariaDB 11.8 / H2 (tests), Thymeleaf 3 + Bootstrap 5.3, Konva 10 (chart), jSerialComm, OpenPDF + PDFBox, Lombok.

## Build & Test Commands

<!-- mirror:begin commands -->
```
.\mvnw.cmd clean test                                          # full test suite
.\mvnw.cmd -Dtest=MapControllerTest test                       # single test class
.\mvnw.cmd -Dtest=MapControllerTest#test_IndexEndpoint test    # single test method
.\mvnw.cmd clean package                                       # build JAR with tests
.\mvnw.cmd clean package -Dmaven.test.skip=true               # build JAR skip tests
.\mvnw.cmd spring-boot:run                                     # run from Maven
java -jar .\target\serial-protocol-3.1.jar                     # run packaged JAR (3.1 = <version> in pom.xml and ARG VERSION in Dockerfile)
docker compose up --build                                      # app + MariaDB
./start_docker.sh -d    |    ./stop_docker.sh                  # build, then start detached / stop (bash; local, not on a deploy server)
.\mvnw.cmd -f simulator/pom.xml verify                        # build + test the data simulator (simulator/target/ship-sim.jar)
run-sim.bat replay --from docs\LogTerminal.txt --loop          # feed the running app over UDP (localhost:2222) from the recording
deploy/deploy.sh   |   deploy\deploy.ps1                     # deploy to the Linux server over ssh (--help; deploy/README.md)
```

No lint plugin (Checkstyle/PMD/SpotBugs) is configured in `pom.xml` — do not invent a lint command. A local run listens on 443 (`https://localhost/`); Docker maps host 8081 to container 443 (`https://localhost:8081/`).
<!-- mirror:end commands -->

## Invariants that break silently

<!-- mirror:begin invariants -->
- **Log strings are an API.** `MessageTranslator` logs `"Translated message: ModelTrackDTO(...)"` and `/tracks` replays tracks by parsing it back out of the tracking log; there is no track table. Rewording the log breaks replay. (.claude/rules/ingest-pipeline.md § Track replay)
- **Count live map viewers with `WebSocketPublisher.liveMapViewerCount()`** (visible `/chart` tabs only), never by counting `WSSessionManager`: only `/chart` reports `watching`/`hidden` on its `/session` connection, and the count is the connections whose last report was `watching`. (.claude/rules/websocket-sessions.md § WebSocket channels)
- **A page's liveness comes from messages the page sends** (`lastHeardFrom`, `ws.session.silence-limit`), never from server writes. The open/close broadcast on `/session` is required and stays, but any server write also resets the container idle timeout for pages that are already gone, so never add a server-side keep-alive. (.claude/rules/websocket-sessions.md § "Session" means four different things here)
- **`SessionType` is a Java-to-JS contract.** Channel names must stay aligned with `static/js/`.
- **Ship ids live in four places that must agree:** `Models`, `MessageTranslator.MODEL_MAP`, `ModelsOfShips` in `static/js/chart-script.js`, and the hull sizes in `src/main/resources/ship-hulls.yml` (`ShipHullProperties` checks at start-up that its ids equal `Models`; the pages get it as `SHIP_HULLS`). `/tracks` takes its colours from `Models.getColor()` via the template; `/chart` still reads the JS copy. (.claude/rules/ingest-pipeline.md § Ship model registry)
- **Hull geometry must never depend on the live zoom.** `ChartShipListTest#theHullIsSizedFromTheChartAndNotFromTheZoom` fails if it does. (.claude/rules/web-chart.md § Chart map)
- **The ENC chart file never enters this public repository.** It is not ours to publish: `.gitignore` covers `*.000`, `docs/ENC_*.zip` and `config/`, so never force-add one or paste its data into a test; tests build their own chart with `S57TestFile`. A bad `chart.enc.file` never stops the start-up (a bad `chart.map.file` does): the map image and a red notice appear on both pages and only the log says why. (.claude/rules/web-chart.md § ENC chart)
- **List pages never load an `ImageBlob`.** A photo's bytes live in `image_blob` (`ImageBlob`, same uuid as `Image`, no association); `Image` is metadata only. Field-level laziness is inactive (no enhancement plugin), so only `ImageService` reads the blob table, person mappers take image ids from `ImageLink` projections, the to-one associations to `Image`, `Participant` and `CourseCounter` are LAZY, and `ListPagesLoadNoImageBlobsTest` fails if a list page loads a blob row. (.claude/rules/domain-persistence.md § Images and avatars)
- **Serving an image never writes, and an upload commits with its owner.** Thumbnails are made in `ImageService.saveImage` at upload; `getThumbnail` is read-only and scales a stale row for the response without storing it, `ThumbnailBackfill` rebuilds stale rows once after start-up. Controllers hand `UploadedImage` bytes to the services, which store them in the same transaction as the record, so a failed save leaves no orphan and needs no compensating delete. (.claude/rules/domain-persistence.md § Images and avatars)
- **Business numbers come from `IdAllocator`, never from `MAX(id)+1` at render time.** `participants_id`, `courses_id` and `course_counter_counter` are reserved from a row of `id_sequence` locked inside the saving transaction (`next`), consulted together with the highest value in use; the add forms only show `peek` as a placeholder and submit nothing. A course keeps the number it was created with (`CoursesService.update` ignores the request's `id`). Every table is UUID-keyed; `course_type` was the last `AUTO_INCREMENT` and moved in `V6__course_type_uuid.sql`. (.claude/rules/domain-persistence.md § Custom domain module)
- **Every custom-domain and legacy row is versioned, timestamped and soft-deleted.** Entities (including `Student` and `Instructor`) extend `entity.custom.Auditable` (`@Version version`, `created_at`, `updated_at`, `deleted_at`) and declare `@SQLRestriction("deleted_at is null")` plus an `@SQLDelete` UPDATE, so a delete is an UPDATE and Hibernate hides the row from every JPQL, derived and collection query. Not Hibernate's `@SoftDelete`: it forbids LAZY to-ones towards the entity and tombstones join-table rows, so re-adding a removed photo or trainer collided with its own tombstone. Uniqueness pre-checks and `MAX()` queries are therefore **native** (they must see tombstones: a deleted row's number or code is still taken). Update forms post `version` back and the services call `OptimisticLock.check` before copying the request onto the loaded entity; a null version is applied unchecked. (.claude/rules/domain-persistence.md § Custom domain module)
- **Dates are `dd/MM/yyyy`.** Forms use Flatpickr on `type="text"`, never `type="date"`.
- **Primary-image ordering is lexicographic** (`UUID::toString`), never `UUID.compareTo`, which compares both halves as signed longs. Go through `dto.custom.PrimaryImage`.
- **`CustomDBController`'s `@InitBinder` is an anonymous `PropertyEditorSupport`**, not `StringTrimmerEditor`. It turns blank strings into `null`, which optional-field validation depends on.
- **Users live in `app_user`, and `custom.server.credentials.*` only seed it.** `UserSeeder` creates `user` and `admin` once, when the table has never held a row (native count, tombstones included); later changes to `SERVER_*` do nothing. Keep exactly one `UserDetailsService` and one `PasswordEncoder` bean, or Spring Security silently stops wiring the login. Stored passwords carry their `{bcrypt}` prefix; never put a `passwordEncoder(...)` on the `User` builder in `DbUserDetailsService`. (.claude/rules/domain-persistence.md § Security)
- **A flagged account is held on the change page by `MustChangePasswordFilter`, which reads `must_change_password` from the database on every request.** Wire it with `addFilterBefore` in `SecurityConfig`, never as a `@Component` (Boot would also run it as a plain servlet filter before authentication), and never move the flag onto the principal, which is a stale snapshot and misses HTTP Basic. (.claude/rules/domain-persistence.md § Security)
- **Every change to a user's password, roles or `enabled` flag goes through `UserAccountService`.** One role is stored per account (`OPERATOR`, `USER` or `ADMIN`) and the `RoleHierarchy` bean in `SecurityConfig` makes ADMIN include USER include OPERATOR, so never store a role list. `setRole` and `setEnabled` take the `lockEnabledAdmins()` lock first; the controller then calls `expireSessions` on the `SessionRegistry` after the service returns. Method security is not enabled: access is decided only by the URL rules in `SecurityConfig` (`GET /tracks` and `/tracks/api/**` need OPERATOR and must stay above the USER catch-all `/tracks/**`; `POST /tracks/pdf` needs USER; `/admin/**` needs ADMIN) and the service's own actor checks. Passwords travel as `@RequestParam`, never in a DTO, flash attribute, `data-*` attribute or log line. (.claude/rules/domain-persistence.md § Security)
- **Tests run on H2 with `server.port=8081`** and auth `user:user`, with `spring.flyway.enabled=false` and the schema generated from the mappings. Nothing activates a `test` profile, so `@Profile("!test")` beans still load in full-context tests. The MariaDB migrations run only in `SchemaMigrationTest` (Testcontainers, skipped without Docker). Tests seed `must_change_password=false` through `custom.server.credentials.must-change-password`, or every httpBasic test would be sent to the change page.
- **The schema belongs to Flyway.** `src/main/resources/db/migration` is the only thing that changes a production database; `ddl-auto=validate` refuses to start on drift. A mapping change ships with a `V<n>__*.sql` in the same commit, and `SchemaMigrationTest` turns red when the two disagree. (.claude/rules/domain-persistence.md § Persistence)
- **Every frame enters through `FrameIngress`.** `SerialPortListenerImpl` and `UdpPacketHandlerImpl` are adapters and never publish `/rs` or `/json` themselves; `FrameIngestService` publishes the raw bytes first and a DTO only when its checksum verifies. (.claude/rules/ingest-pipeline.md § Ingest pipeline)
- **`src/test/resources/golden/frames.jsonl` is a contract with `simulator/`.** The application's `GoldenFramesTest` and the simulator's `FrameEncoderTest` both read it; a frame-format change edits the file first and turns both red. Regenerate it only with `GoldenFramesWriter` (`-Dgolden.write=true`). Both adapters log `"Received delimited message: [...]"` and the simulator's replay parses it, so that text is an API too. (.claude/rules/ingest-pipeline.md § Data simulator)
- **The server deploy reads `docker-compose.yml`, the `Dockerfile` and the migration file names.** `deploy/deploy-remote.sh` starts only `mariadb` and `server`, finds them by `container_name`, treats a missing healthcheck as healthy, builds from the jar and `cert/server.p12` alone, and dumps the database first only when the jar has a top-level `V<n>__*.sql` the database has not applied. A new service, a removed healthcheck, or a migration in a subfolder or as `R__` deploys without a start, a health check or a dump. (.claude/rules/deploy.md)
- **Sync and backup files go through JDBC, never through entities.** `SyncExporter`, `SyncApplyService` and `SyncRestoreService` read and write `version`, the audit columns and `origin_node` verbatim; an entity save would rewrite them all. Timestamps are read and bound through a UTC calendar on MariaDB, which is how Hibernate stores an `Instant` there. (.claude/rules/domain-persistence.md § USB-stick synchronisation)
- **The sync file format is a contract pinned by `SyncFormatTest`** against `src/test/resources/golden/sync/`. A format change edits the golden files first, bumps `format` in the manifest and keeps `SyncReader` reading the previous one; regenerate them only with `SyncGoldenWriter` (`-Dgolden.write=true`). `sync_node` and `flyway_schema_history` are never exported. (.claude/rules/domain-persistence.md § USB-stick synchronisation)
- **An import never writes before the report was shown and every collision has a resolution.** `SyncImportService.apply` re-analyses the staged file, refuses on a missing or stale decision, writes the `before-import` backup and only then lets `SyncApplyService` load everything in one transaction. The collision id (`TYPE-table-key[-via-referenced]`) is the radio name in `sync-report.html` and what the apply parses back. Restore is the only wipe-and-load and never runs the analysis. (.claude/rules/domain-persistence.md § USB-stick synchronisation)
- **Sync runs one operation at a time, its input is bounded, and its table lists are checked.** `SyncLock` (`tryLock`, refuses with a message, never queues) guards the import report and apply, export, restore and every backup write. `SyncReader` caps the unpacked table bytes, the entries, the rows and the length of one row and `SyncJdbcWriter` each photo and the photos' total (`SyncLimits`, counted on the bytes really read, never on ZIP headers, sized for `-Xmx512m`). The import upload is a raw `application/octet-stream` request body bounded by `sync.max-file-size`, **not** multipart: the container's multipart limit stays at 10 MB for photos, so never raise `spring.servlet.multipart.*` for sync; staged uploads are capped in count and bytes and only their uploader can use the token. `SyncBackupService.prune(justWritten)` never deletes the backup just written, and an apply that fails for any reason deletes its own `before-import` backup. A new audited entity, foreign key or numbered table must be added to `SyncTables` / `SyncAnalyzer` / `SyncApplyService` maps, or `SyncSchemaCompletenessTest` fails; `app_user` is the one audited table that is deliberately not synced (`SyncTables.AUDITED_NOT_SYNCED`). (.claude/rules/domain-persistence.md § USB-stick synchronisation)
- **Every MariaDB connection runs in UTC.** Hibernate writes `Instant` columns as UTC wall time, but `@SQLDelete` fills `deleted_at` with `CURRENT_TIMESTAMP(6)` in the session time zone, so `spring.datasource.hikari.connection-init-sql` pins the session to `+00:00` (`SchemaMigrationTest` checks it). The sync's collision rule is "always ask": a row is a collision whenever it was changed on this machine (`origin_node` is this node, or a local tombstone) and the file's version differs, so no timestamp decides what was already delivered and an export, import or restore never makes a local edit stop counting. (.claude/rules/domain-persistence.md § USB-stick synchronisation)
<!-- mirror:end invariants -->

## Working conventions

<!-- mirror:begin conventions -->
- Code, comments, commit messages and documentation in English.
- Never commit or push unless explicitly asked. Make new commits; never `--amend`.
- Do not start an IDE or any desktop application.
- Check current documentation for library and API versions before relying on them.
<!-- mirror:end conventions -->

## Where the rest lives

Architecture notes are path-scoped rules in `.claude/rules/`. Claude Code loads each one automatically when a matching file is read or edited; read it yourself when you need the area's context before touching its files.

| Rule | Covers | Loads for |
|---|---|---|
| `ingest-pipeline.md` | Boot flow, serial/UDP ingest, track replay, ship model registry, UDP server, data simulator | `serial/`, `udp/`, `service/ingest`, `service/tracks`, `configuration/TracksProperties`, `service/utils`, `dto/Models.java`, `logback-spring.xml`, `simulator/`, golden/frames fixtures |
| `websocket-sessions.md` | WebSocket channels, the four meanings of "session", page liveness | WebSocket config and handlers, `WSSessionManager`, `WebSocketPublisher*`, `SessionType`, `static/js/ws-*.js`, `templates/fragment.html` |
| `web-chart.md` | MVC controllers, shared layout, chart map, ENC chart, follow mode | `controller/web/`, `resources/`, `service/enc/`, `enc-chart.yml`, `templates/`, `static/js`, `static/css` |
| `domain-persistence.md` | MariaDB/H2 profiles, Flyway, legacy and custom domain, images and avatars, REST API, security, PDF reports, USB-stick synchronisation | `entity/`, `repository/`, `dto/`, `mappers/`, `rest/`, `authorization/`, `service/db`, `service/pdf`, `db/migration`, `templates/custom`, `application*.properties` |
| `deploy.md` | Server deploy over ssh: what `deploy-remote.sh` reads from compose, `Dockerfile` and migrations | `deploy/`, `docker-compose.yml`, `Dockerfile`, `start_docker.sh`, `stop_docker.sh`, `db/migration`, `docs/deploy-plan.md` |

Long-form references stay in `docs/`: [`chart-map-view.md`](docs/chart-map-view.md), [`follow-mode-spec.md`](docs/follow-mode-spec.md), [`track-replay.md`](docs/track-replay.md), [`enc-map-plan.md`](docs/enc-map-plan.md), [`custom-domain-analysis.md`](docs/custom-domain-analysis.md), [`pdf-report-plan.md`](docs/pdf-report-plan.md), [`e2e-simulator-plan.md`](docs/e2e-simulator-plan.md), [`deploy-plan.md`](docs/deploy-plan.md) (remote deploy; usage in [`deploy/README.md`](deploy/README.md)), [`sync-spec.md`](docs/sync-spec.md) with the operator's [`sync-howto.md`](docs/sync-howto.md), [`Opis RS232.txt`](docs/Opis%20RS232.txt).
