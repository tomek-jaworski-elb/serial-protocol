# Plan: standalone mode without an external database

## Summary

Add a Spring profile `standalone` that starts the application on an in-memory H2 database instead of MariaDB,
so `/chart` and `/tracks` (with login) work on a machine with no database server. Activated at start-up with
`--spring.profiles.active=standalone`; the default start (MariaDB, Flyway, `ddl-auto=validate`) is unchanged.
Variant A of the research below (embedded H2) was chosen; variant B (no DataSource at all) is recorded as the
rejected alternative.

## User Story

As an operator running the program on a laptop without Docker or MariaDB,
I want to start it with one extra argument and still sign in, watch the live chart and replay tracks,
so that I can demonstrate or use the maps without setting up a database server.

## Problem → Solution

Today the application refuses to start without a reachable MariaDB (`spring.datasource.url=jdbc:mariadb://…`,
Flyway, `ddl-auto=validate`), although `/chart` and `/tracks` read nothing from it except the login.
→ A `standalone` profile points the same JPA layer at `jdbc:h2:mem:…`, lets Hibernate create the schema
(Flyway off), seeds the two accounts on every start and hides the custom-domain, Sync and Users menu entries.

## Metadata

- **Complexity**: Small (one log line in `UserSeeder`; otherwise configuration, a template, tests and docs)
- **Source PRD**: N/A
- **PRD Phase**: N/A
- **Estimated Files**: 12 (`pom.xml`, `application-standalone.properties`, `templates/fragment.html`, `UserSeeder.java`,
  `StandaloneProfileTest.java`, `UserSeederTest.java`, `RoleRenderingTest.java`, `CLAUDE.md`, `AGENTS.md`,
  `.claude/rules/domain-persistence.md`, `.claude/rules/web-chart.md`, this plan)
- **Review**: independent seven-lens review with adversarial verification on 2026-12-22 (Spring Boot
  configuration, security, tests, invariants and docs, runtime on H2, requirements coverage, packaging and
  operations). No blocker; reviewers' failure risk 8–18 % (about 10 % overall). Its confirmed findings are folded into
  this version; see "Review outcome" at the end.

## Decisions (owner, 2026-12-22)

| # | Decision | Chosen |
|---|---|---|
| D1 | Variant | **A: embedded H2**, same JPA layer, schema from the mappings |
| D2 | Switch | **Spring profile** `standalone` (`--spring.profiles.active=standalone` / `SPRING_PROFILES_ACTIVE=standalone`) |
| D3 | H2 storage | **In memory**: every start is a fresh, empty database |
| D4 | Database-backed UI | **Hide custom/\*** via the existing `web.ui.extended=false`; Names, Instructors and PDF stay as they are |
| D5 | Forced password change | **Off in the profile** (`must-change-password=false`); passwords come from `SERVER_*` at every start |
| D6 | Docker | **JAR only**; `docker-compose.yml`, `Dockerfile` and `deploy/` unchanged; the `docker run` route is only described |
| D7 | Output of this research | This file, no code changes |
| D8 | Sync and Users menu entries | **Hidden** in standalone (menu only; the URLs stay reachable for their roles) |
| D9 | Landing page after login | **Unchanged**: USER/ADMIN → `/name-service`, OPERATOR → `/tracks`; no Java change |
| D10 | Default passwords and network exposure | **Warning only**: profile comment + a start-up log line when a seeded account's password is blank or equals its name (password never logged); the server keeps listening on all interfaces |
| D11 | In-memory data in the 512 MB heap | **Accepted as risk R8**: documented, no limit changes |

---

## Research findings

### What `/chart` and `/tracks` depend on

| Area | Database? | Evidence |
|---|---|---|
| `/chart` page | No data read, but **`MapController` injects `StudentService` and `InstructorService`** for `/name-service` and `/instructor-service` | `controller/web/MapController.java:34-35` |
| `/tracks` page and `/tracks/api/**` | No: reads the tracking log files | `TracksController.java:51-59` (`TrackQueryService`, `TrackLogSource`, `TrackPdfService`) |
| `POST /tracks/pdf` | No | `service/pdf/TrackPdfService.java:69-71` (properties + fonts only) |
| WebSockets (`/rs`, `/json`, `/session`, heartbeat) | No | `configuration/*WebSocketHandler`, `WSSessionManager`, `WebSocketPublisherImpl` inject no repository |
| ENC chart, map image, ship hulls | No | `EncChart`, `ChartMapProperties`, `ShipHullProperties` |
| Serial/UDP ingest, NMEA output | No | no repository in `serial/`, `udp/`, `nmea/`, `service/ingest` |
| Login | **Yes**: `DbUserDetailsService` reads `app_user` | `authorization/DbUserDetailsService.java:21-33` |
| Every authenticated request | **Yes**: `MustChangePasswordFilter` reads `must_change_password` | `SecurityConfig.java:38,69`, `MustChangePasswordFilter.java:43,62-63` |
| `/tracks` access rule | Role OPERATOR (ADMIN ⊃ USER ⊃ OPERATOR) | `SecurityConfig.java:61-62`, `roleHierarchy()` |
| Landing page after login | USER/ADMIN → `/name-service` (DB page), OPERATOR → `/tracks` | `LandingPage.urlFor` |

### Start-up beans that touch the database

| Bean | Hook | On an empty H2 |
|---|---|---|
| `UserSeeder.seed` | `ApplicationReadyEvent` | Inserts `user` (USER) and `admin` (ADMIN) from `custom.server.credentials.*` when `app_user` has never held a row: on an in-memory DB, **every start** |
| `IdAllocator` (`ensureSequences`) | `ApplicationReadyEvent` | Creates missing `id_sequence` rows; javadoc names "the H2 profile" explicitly (`IdAllocator.java:22,39`) |
| `SyncNodeService.ensureNode` | `ApplicationReadyEvent` | Creates the `sync_node` row ("the H2 profile runs without Flyway", `SyncNodeService.java:45-59`) — a **new node id on every start** |
| `ThumbnailBackfill.onApplicationReady` | `ApplicationReadyEvent`, daemon thread | No images, returns 0 |
| `SyncExporter.schemaVersion` | on export | `null` without a Flyway bean (`SyncExporter.java:268-276`) |
| `SyncHousekeeping.afterCommit` | not a bean: a static helper called only after an import or a restore commits | Never runs at start; with Sync hidden (D8) it runs only if a USER types `/sync` and imports |

The code already treats "H2 without Flyway" as a supported configuration: the whole test suite runs that way
(`src/test/resources/application.properties`: `jdbc:h2:mem:testdb`, `ddl-auto=create`, `spring.flyway.enabled=false`).

### Flyway migrations on H2 (verified 2026-12-22)

Each `V<n>__*.sql` was run in order with `org.h2.tools.RunScript` (H2 2.4.240, the version in `~/.m2`) against
`jdbc:h2:file:…;MODE=MariaDB;DATABASE_TO_LOWER=TRUE`:

| Script | Result |
|---|---|
| V1, V2, V3, V5, V10, V11, V12 | OK |
| V4 `unique_courses_id` | **Fails**: `UPDATE … JOIN … SET` |
| V6 `course_type_uuid` | **Fails**: `UPDATE … JOIN … SET` |
| V7 `audit_columns` | **Fails**: several `ADD COLUMN` in one `ALTER TABLE` |
| V8 `image_blob_table` | **Fails**: `Column "drop" not found` |
| V9 `legacy_audit_columns` | **Fails**: several `ADD COLUMN` in one `ALTER TABLE` |

So Flyway cannot own an H2 schema without a second, H2-only migration set (rejected: it would duplicate
the schema and need its own drift test). The profile uses `ddl-auto=create`, as the tests do.

### `connection-init-sql` on H2 (verified 2026-12-22)

Main `application.properties:59` sets `spring.datasource.hikari.connection-init-sql=SET time_zone = '+00:00'`.
H2 2.4.240 rejects it (`Syntax error in SQL statement "SET [*]time_zone = '+00:00'"`); H2's own form
`SET TIME ZONE '+00:00'` runs and `CURRENT_TIMESTAMP(6)` then returns `…+00`. The profile must override the
key with the H2 form (keeps the "every connection runs in UTC" invariant). Whether an empty value would
disable it in Hikari is `[unverified]`, so do not use an empty value.

### Spring Boot 4.1.3 auto-configuration names (from the jars in `~/.m2`, `AutoConfiguration.imports`)

Needed only for variant B, kept here for reference:

- `org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration` (+ `DataSourceTransactionManagerAutoConfiguration`, `JdbcTemplateAutoConfiguration`, `JdbcClientAutoConfiguration`, `DataSourceInitializationAutoConfiguration`)
- `org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration`
- `org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration`
- `org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration`
- `org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration`

Exclusion is done with `spring.autoconfigure.exclude` or `@SpringBootApplication(excludeName=…)`
(Spring Boot reference, "Disabling Specific Auto-configuration Classes"). Profile files
`application-{profile}.properties` inside the jar override `application.properties` (reference,
"Profile Specific Files").

### Variant B (rejected): no DataSource, JPA or Flyway

What it would take, for the record:

1. Exclude the auto-configurations above in a profile file.
2. Put a condition (`@Profile("!standalone")` or a property condition) on every bean that needs a repository,
   `JdbcTemplate` or `@Transactional`: `StudentService`, `InstructorService`, `UserAccountService`,
   the seven `service/db/custom` services, `IdAllocator`, `ImageService`, `ThumbnailBackfill`, every
   `service/db/sync` `@Service`/`@Component` (`SyncNodeService`, `SyncExporter`, `SyncApplyService`,
   `SyncJdbcWriter`, `SyncLocalReader`, `SyncRestoreService`, `SyncBackupService`, `SyncImportService`, …),
   `PdfReportService`, and the controllers `CustomDBController`, `ImageController`, `PdfReportController`,
   `SyncController`, `SyncAdminController`, `UserAdminController`, `AccountController`, `RestStudent`.
3. Split `MapController`: `/chart` lives with `/name-service` and `/instructor-service` in one class.
4. Replace the login: an `InMemoryUserDetailsManager` in the profile, `DbUserDetailsService` and `UserSeeder`
   off, `SecurityConfig` no longer injecting `UserAccountRepository` and adding `MustChangePasswordFilter`
   only when the database exists. The invariant "exactly one `UserDetailsService`" must hold in both modes.
5. Hide every database-backed menu entry (Names, Instructors, Sync, Users, Change password) and fix
   `LandingPage.urlFor`, which sends USER/ADMIN to `/name-service`.

About 40 classes touched, two security configurations to keep in step, and new failure modes (a missing
condition fails the start). Rejected in favour of A, which reaches the same goal with configuration and one log line.

---

## UX Design

### Before
```
run.bat  →  start fails: no MariaDB at mariadb:3306  →  nothing to open
```

### After
```
run.bat --spring.profiles.active=standalone
  → log: "Created the initial accounts 'user' and 'admin'; change their passwords"
  → https://localhost/chart          (no login, live ships over UDP/serial)
  → https://localhost/login → /tracks (any account; OPERATOR or higher)
  → menu: Names, Instructors visible as before (empty data);
          Certificates/Trainer/… (custom/*), Sync and Users hidden
  → restart: everything stored is gone, accounts re-created from SERVER_*
```

### Interaction Changes

| Touchpoint | Before | After (standalone only) | Notes |
|---|---|---|---|
| Start-up | needs MariaDB | starts alone | default start unchanged |
| Login | accounts from `app_user` in MariaDB | accounts seeded from `SERVER_*` on every start | no forced password change (D5) |
| Menu | custom/* entries shown (`web.ui.extended=true`) | custom/* entries hidden | URLs still reachable for USER (D4: hide, not block) |
| Menu | Sync (USER) and Users (ADMIN) shown | both hidden (`web.ui.sync-and-users=false`) | URLs still reachable (D8: hide, not block) |
| Stored data | persistent | lost on restart | D3 |

---

## Mandatory Reading

| Priority | File | Lines | Why |
|---|---|---|---|
| P0 | `src/main/resources/application.properties` | 50-69, 95-102, 118, 173-186 | Every key the profile must override, and the ones it must not touch |
| P0 | `src/test/resources/application.properties` | 32-46 | The proven H2 configuration the profile copies |
| P0 | `pom.xml` | 140-144 | `h2` dependency, scope `test` today |
| P1 | `src/main/java/com/jaworski/serialprotocol/authorization/UserSeeder.java` | 32-52 | Seeding rule and `must-change-password` default |
| P1 | `src/main/java/com/jaworski/serialprotocol/authorization/SecurityConfig.java` | 46-69 | `/tracks` rule and the DB-reading filter |
| P1 | `src/main/resources/templates/fragment.html` | 166-212 | `moreMenuItems` (used by both the desktop and the phone menu, lines 46 and 121): what `web.ui.extended` hides (175-195), the Sync (204-206) and Users (208-210) entries |
| P1 | `src/test/java/com/jaworski/serialprotocol/controller/web/SyncReadOnlyModeTest.java` | all | Full-context MockMvc test with property overrides and Basic auth |
| P2 | `src/main/java/com/jaworski/serialprotocol/service/db/sync/SyncAnalyzer.java` | 126-134 | Why a standalone sync file is refused elsewhere |
| P2 | `.claude/rules/domain-persistence.md` | 21-23 | Profile documentation to extend |
| P2 | `CLAUDE.md` / `AGENTS.md` | commands block (`mirror:begin commands`) | New run command, mirrored verbatim |

## External Documentation

| Topic | Source | Key Takeaway |
|---|---|---|
| Profile-specific files | docs.spring.io/spring-boot/reference/features/external-config.html | `application-{profile}.properties` in the jar overrides `application.properties`; activated by `spring.profiles.active` (also `SPRING_PROFILES_ACTIVE`) |
| Excluding auto-configuration | docs.spring.io/spring-boot/reference/using/auto-configuration.html | `spring.autoconfigure.exclude` / `excludeName` (variant B only) |
| Boot 4.1.3 auto-configuration class names | `AutoConfiguration.imports` in `spring-boot-{jdbc,hibernate,data-jpa,flyway,transaction}-4.1.3.jar` | Modular packages, listed above |
| H2 2.4.240 behaviour | local runs of `org.h2.tools.RunScript` | MariaDB migrations V4/V6/V7/V8/V9 fail; `SET TIME ZONE '+00:00'` works, `SET time_zone = …` does not |

---

## Patterns to Mirror

### CONFIGURATION (the proven H2 setup)
```properties
# SOURCE: src/test/resources/application.properties:32-46
spring.jpa.open-in-view=false
spring.datasource.url=jdbc:h2:mem:testdb
spring.jpa.hibernate.ddl-auto=create
spring.flyway.enabled=false
custom.server.credentials.must-change-password=false
```

### PROPERTY COMMENT STYLE
```properties
# SOURCE: src/main/resources/application.properties:63-69
# The schema is owned by Flyway (src/main/resources/db/migration). Hibernate only checks that the
# mappings match it and refuses to start otherwise; it never alters a production database.
spring.jpa.hibernate.ddl-auto=validate
```

### MENU GATE (string comparison, see `.claude/rules/web-chart.md`)
```html
<!-- SOURCE: src/main/resources/templates/fragment.html:176 -->
<li sec:authorize="hasRole('USER')" th:if="${@environment.getProperty('web.ui.extended') == 'true'}">
```

### TEST_STRUCTURE
```java
// SOURCE: src/test/java/com/jaworski/serialprotocol/controller/web/SyncReadOnlyModeTest.java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"sync.mode=READ_ONLY", "sync.node-name=Branch office"})
class SyncReadOnlyModeTest {
  private static String auth() {
    return "Basic " + Base64.getEncoder().encodeToString("user:user".getBytes());
  }
  ...
  mockMvc.perform(get("/sync").header(HttpHeaders.AUTHORIZATION, auth())).andExpect(status().isOk())
```
`TracksControllerTest` uses `httpBasic("user", "user")` from `SecurityMockMvcRequestPostProcessors` instead.

---

## Files to Change

| File | Action | Justification |
|---|---|---|
| `pom.xml` | UPDATE | `h2` scope `test` → `runtime` (no version: the Boot parent manages it) |
| `src/main/resources/application-standalone.properties` | CREATE | The profile |
| `src/main/resources/templates/fragment.html` | UPDATE | Gate the Sync and Users entries of `moreMenuItems` on `web.ui.sync-and-users` (D8) |
| `src/main/java/com/jaworski/serialprotocol/authorization/UserSeeder.java` | UPDATE | Warn when a seeded password is blank or equals the account name (D10) |
| `src/test/java/com/jaworski/serialprotocol/configuration/StandaloneProfileTest.java` | CREATE | Starts main `application.properties` + the profile on H2, signs in, opens `/chart` and `/tracks`, checks the menu |
| `src/test/java/com/jaworski/serialprotocol/authorization/UserSeederTest.java` | UPDATE | The default-password warning appears, and never with the password |
| `src/test/java/com/jaworski/serialprotocol/authorization/RoleRenderingTest.java` | UPDATE | Line 74 checks the bare substring `/admin/users`; tighten to `href="/admin/users"` so the default-mode menu is pinned |
| `.claude/rules/domain-persistence.md` | UPDATE | Add a "Standalone profile" bullet next to Main/Test profile |
| `.claude/rules/web-chart.md` | UPDATE | Line 31 names `web.ui.extended` as the menu gate; add `web.ui.sync-and-users` and its opposite default |
| `CLAUDE.md` | UPDATE | One line in the commands block; the Stack line (15); the `app_user` invariant (55); a link to this plan in "Where the rest lives" |
| `AGENTS.md` | UPDATE | The same commands line and the same invariant edit, verbatim, inside its mirror blocks (the Stack line is not mirrored) |

## NOT Building

- Variant B (no DataSource) — see above.
- Persistent H2 (file) storage (D3).
- Blocking custom/\*, Sync, Users or PDF URLs in standalone; only menu entries are hidden (D4, D8).
- Hiding Names, Instructors or the "Change password" entry; changing the landing page after login (D9).
- A compose file or Docker changes (D6); `deploy/` is untouched.
- An H2-specific Flyway migration set.
- H2 web console: `spring-boot-h2console` is not a dependency (`mvnw dependency:list` shows only `com.h2database:h2`),
  and no H2 TCP/PG server is started, so no `spring.h2.console.*` key is added.
- Refusing default passwords at start-up, or binding to `127.0.0.1` (offered, not chosen in D5 and D10).
- Lower upload or sync limits in standalone (D11).

---

## Step-by-Step Tasks

### Task 1: Ship H2 in the jar
- **ACTION**: In `pom.xml:140-144` change `<scope>test</scope>` to `<scope>runtime</scope>` for `com.h2database:h2`.
- **IMPLEMENT**: Scope only; no `<version>`.
- **GOTCHA**: The default start still uses `spring.datasource.url` (MariaDB), so H2 on the classpath changes
  nothing there: Boot only falls back to an embedded database when no URL is set. The jar grows by ~2.6 MB
  (`h2-2.4.240.jar` is 2,685,418 bytes).
- **VALIDATE**: `.\mvnw.cmd dependency:tree -Dincludes=com.h2database` shows `h2:jar:2.4.240:runtime`.

### Task 2: Create the profile
- **ACTION**: Create `src/main/resources/application-standalone.properties`.
- **IMPLEMENT** (every key main sets that must differ; nothing else):
  ```properties
  # Standalone mode: --spring.profiles.active=standalone. An in-memory H2 replaces MariaDB, so the
  # program starts without a database server; everything stored is lost when it stops.
  # DB_CLOSE_DELAY=-1 keeps the database while the pool has no open connection.
  spring.datasource.url=jdbc:h2:mem:standalone;DB_CLOSE_DELAY=-1
  spring.datasource.username=sa
  spring.datasource.password=
  # H2 rejects MariaDB's SET time_zone; this is its form of the same UTC pin.
  spring.datasource.hikari.connection-init-sql=SET TIME ZONE '+00:00'
  # The MariaDB migrations do not run on H2 (V4, V6-V9), so the schema comes from the mappings,
  # as in the tests.
  spring.flyway.enabled=false
  spring.jpa.hibernate.ddl-auto=create
  # The accounts are created from SERVER_* on every start; a forced change would be lost at the next one.
  # Without SERVER_PASSWORD and SERVER_ADMIN_PASSWORD they are user/user and admin/admin: set both
  # whenever port 443 is reachable from another computer (the server listens on every interface).
  custom.server.credentials.must-change-password=false
  # Everything stored lives in the JVM heap (-Xmx512m in run.bat): photos uploaded through the hidden
  # custom/* pages count against it.
  # Environment variables (SPRING_DATASOURCE_*), system properties and ./config/application*.properties
  # still override this file; standalone assumes none of them sets a datasource key.
  # The custom domain (certificates, trainers, ...) is not offered here.
  web.ui.extended=false
  # Sync files from an in-memory database are refused elsewhere (no schema version) and account
  # changes vanish on restart, so the menu does not offer either.
  web.ui.sync-and-users=false
  ```
- **MIRROR**: CONFIGURATION, PROPERTY COMMENT STYLE.
- **GOTCHA**:
  - Keep the URL without `MODE=MariaDB`: plain H2 is the only configuration the test suite proves.
  - Do not leave `connection-init-sql` unset: main's MariaDB statement would be inherited and the pool fails.
  - `spring.datasource.password=` with nothing after `=` is an empty string, which H2 accepts.
  - Do not set `server.port`, SSL, UDP or NMEA here: standalone changes storage only.
- **VALIDATE**: Task 4 test and the manual check in Validation.

### Task 3: Gate the Sync and Users menu entries
- **ACTION**: In `src/main/resources/templates/fragment.html`, `moreMenuItems` (lines 204-210), add
  `th:unless="${@environment.getProperty('web.ui.sync-and-users') == 'false'}"` to the four `<li>`: the divider
  and item for Sync (`sec:authorize="hasRole('USER')"`, 204-206) and the divider and item for Users
  (`sec:authorize="hasRole('ADMIN')"`, 208-210).
- **IMPLEMENT**: Attribute only; keep each `sec:authorize`. Do **not** add the key to main `application.properties`.
- **MIRROR**: MENU GATE, inverted.
- **GOTCHA**:
  - Inverted on purpose: `web.ui.extended` shows its entries only when the key is `'true'`, so an absent key hides
    them (that is why the test suite, whose properties lack it, never sees custom/\* links). The new key hides only
    when it is exactly `'false'`, so the default start and every existing test keep both entries.
  - `@environment` works in `th:if`/`th:unless` but not in `th:attr` (project memory, Thymeleaf restricted mode).
  - The read-only bar's "Synchronisation" link (`fragment.html:149`) appears only with `sync.mode=READ_ONLY`; leave it.
  - `moreMenuItems` is included twice (lines 46 and 121), so one edit covers the desktop and the phone menu.
  - After hiding custom/\*, Sync and Users, the "More" dropdown keeps Terminal, the unconditional divider (197) and
    Names/Instructors for a USER, so it never shows only dividers; check it by eye on a wide and a phone-width window.
- **VALIDATE**: Task 4 test 6; existing `RoleRenderingTest`, `SyncPageTest` (line 143 already pins `href="/sync"` in the
  default mode), `SyncReadOnlyModeTest`, `UserAdminControllerTest` stay green.

### Task 3a: Warn about default passwords (D10)
- **ACTION**: In `UserSeeder.seed` (`UserSeeder.java:38-52`), after `saveAll`, log one WARN per seeded account whose raw
  password is blank or equals its username, e.g. `"Account '{}' was created with a default or empty password; set SERVER_PASSWORD / SERVER_ADMIN_PASSWORD"`.
- **IMPLEMENT**: Compare the raw values from `Resources` before encoding; never pass the password to the logger.
  Applies to every mode (also the first MariaDB start), which is intended.
- **MIRROR**: the existing `LOG.warn("Created the initial accounts ...")` in the same method.
- **GOTCHA**: `seed` returns early when `app_user` ever held a row; the warning belongs after the insert, not before the check.
- **VALIDATE**: `UserSeederTest` with `OutputCaptureExtension` (pattern: `MapImageExternalTest`, `EncChartTest`): the suite's
  `user:user` seed produces the warning; the captured output never contains the raw password of an account whose
  password differs from its name. Because the suite seeds in a
  shared context at start, call `seeder.seed()` on an emptied table or assert on a fresh capture as `UserSeederTest` already does
  for `mustChangePassword`.

### Task 4: Test the profile on top of main's properties
- **ACTION**: Create `src/test/java/com/jaworski/serialprotocol/configuration/StandaloneProfileTest.java`.
- **IMPLEMENT**:
  - `@SpringBootTest(webEnvironment = RANDOM_PORT, properties = {...})`, `@AutoConfigureMockMvc`, `@ActiveProfiles("standalone")`.
  - In `properties`: `spring.config.location=classpath:/application.properties,classpath:/application-standalone.properties`
    is **not** usable (test resources shadow `classpath:/application.properties`). Use
    `spring.config.location=file:src/main/resources/` so main's `application.properties` and the profile file are
    both read from the source tree, plus overrides unrelated to storage that keep the test off real ports and off the
    developer's files (main's file turns them on; the suite's own properties never had them):
    `server.ssl.enabled=false`, `server.http.redirect.enabled=false`, `udp.server.enabled=false`,
    `nmea.output.enabled=false`, `custom.security.bcrypt-strength=4`, `server.tomcat.accesslog.enabled=false`,
    `chart.enc.file=`, `chart.map.file=`, `sync.backup-dir=target/standalone-test/sync-backups`,
    `sync.work-dir=target/standalone-test/sync-work`, `images.thumbnail.backfill-on-start=false`.
  - Tests:
    1. `startsOnH2WithoutFlyway`: the `DataSource` URL starts with `jdbc:h2:mem:standalone`; no `Flyway` bean (`ObjectProvider<Flyway>.getIfAvailable() == null`).
    2. `readsMainsPropertiesFile`: `environment.getProperty("spring.flyway.baseline-version")` is `"1"` (set only in main's
       `application.properties:69`), so the test fails if main's file stops being read and the test degrades to test properties.
    3. `chartOpensWithoutLogin`: `GET /chart` → 200.
    4. `seededUserOpensTracksWithoutAForcedChange`: `GET /tracks` with Basic `user:user` → 200 (not a redirect to `/account/password`).
    5. `customDomainMenuIsHidden`: `GET /name-service` as `user:user` → HTML does not contain `href="/courses-service"`.
    6. `syncAndUsersMenuIsHidden`: `GET /name-service` as `admin:admin` → 200, HTML contains `href="/name-service"` but neither `href="/sync"` nor `href="/admin/users"`.
    7. `connectionsArePinnedToUtc`: `((HikariDataSource) dataSource).getConnectionInitSql()` equals `SET TIME ZONE '+00:00'`
       **and** `SELECT CURRENT_TIMESTAMP(6)` read as `OffsetDateTime` has offset `ZoneOffset.UTC`. The first assertion is the
       real one: on a JVM whose zone is UTC the second passes without any init SQL.
  - Default mode: `SyncPageTest:143` already pins `href="/sync"`; `RoleRenderingTest:74` checks only the substring
    `/admin/users`. Change that assertion to `href="/admin/users"` so the inverted gate cannot hide Users by default.
- **MIRROR**: TEST_STRUCTURE.
- **IMPORTS**: `org.springframework.test.context.ActiveProfiles`, `org.springframework.boot.test.context.SpringBootTest`,
  `org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc` (copy the exact import from `SyncReadOnlyModeTest`),
  `org.flywaydb.core.Flyway`, `org.springframework.beans.factory.ObjectProvider`, `javax.sql.DataSource`,
  `com.zaxxer.hikari.HikariDataSource`, `org.springframework.core.env.Environment`.
- **GOTCHA**:
  - `@ActiveProfiles` alone proves little: the test `application.properties` replaces main's, so a key the profile
    forgot to override would still pass. That is why the test points `spring.config.location` at `src/main/resources/`
    and test 2 proves main's file was read.
  - Why the `properties` route works (checked in `spring-boot-test-4.1.3-sources.jar`): `SpringBootContextLoader`
    registers a `PrepareEnvironmentListener` with `Ordered.HIGHEST_PRECEDENCE` on `ApplicationEnvironmentPreparedEvent`
    (lines 242, 502-519) that adds the inlined `@SpringBootTest(properties)` to the environment (line 275) before
    config data is loaded. Not yet run as a test; test 2 turns red if this reading is wrong. The same key passed as a
    JVM system property was run on 2026-12-22 (see the smoke below). Do not set it as a JVM system property in the suite:
    it would leak into every cached context.
  - `file:src/main/resources/` is relative to the working directory; Surefire runs in the module directory, so it
    resolves. Running the class from an IDE with another working directory breaks it.
  - A local `./config/ship-hulls.yml` (optional import in main's file, line 10) changes hull data in this test only;
    no assertion depends on hulls.
  - Main's file contains unfiltered Maven tokens (`@description@`, `@project.version@`) when read from the source
    tree; they are plain strings for Spring, but if a bean parses `application.version` the test must override it.
  - The profile's H2 database (`standalone`, `DB_CLOSE_DELAY=-1`) lives for the JVM. Only this class uses it; a second
    class with the profile and different properties would share the data (its own `ddl-auto=create` recreates the schema).
- **VALIDATE**: `.\mvnw.cmd -Dtest=StandaloneProfileTest test`.

### Task 5: Document
- **ACTION**:
  - `.claude/rules/domain-persistence.md`, after line 22 (Test profile), add: "**Standalone profile**
    (`application-standalone.properties`, `--spring.profiles.active=standalone`): in-memory H2, `ddl-auto=create`,
    Flyway off (the MariaDB migrations V4 and V6–V9 do not run on H2), `connection-init-sql` in H2's
    `SET TIME ZONE` form, accounts seeded from `SERVER_*` on every start without a forced change (without
    `SERVER_PASSWORD`/`SERVER_ADMIN_PASSWORD` they are `user/user` and `admin/admin`), `web.ui.extended=false`
    and `web.ui.sync-and-users=false` (menu only, the URLs still answer). Nothing survives a restart; a sync file
    from it has no schema version and is refused by a MariaDB installation (`SyncAnalyzer.checkAccepted`).
    Data lives in the JVM heap. The image should run it with `docker run -p 8081:443 -e SPRING_PROFILES_ACTIVE=standalone <image>`
    (the entrypoint passes the command through; not tried, and without compose's serial devices, volumes and read-only
    root) — `docker-compose.yml` cannot, its `server` waits for `mariadb`. `StandaloneProfileTest` starts it."
  - `.claude/rules/web-chart.md:31`, after the sentence on `web.ui.extended`, add: "The Sync and Users entries are
    hidden only when `web.ui.sync-and-users` is exactly `'false'` (the standalone profile); absent means shown."
  - `CLAUDE.md` commands block, after the `java -jar` line:
    `run.bat --spring.profiles.active=standalone                  # no database server: in-memory H2, data lost on stop`
  - `AGENTS.md`: the same line at the same place inside `mirror:begin commands` / `mirror:end commands`.
  - `CLAUDE.md:15` (Stack, not mirrored): `MariaDB 11.8 / H2 (tests)` → `MariaDB 11.8 / H2 (tests, standalone profile)`.
  - `CLAUDE.md:55` invariant "Users live in `app_user` …": after "later changes to `SERVER_*` do nothing" add
    "(the in-memory standalone profile starts empty, so it seeds on every start)". Make the identical edit in
    `AGENTS.md:49` inside `mirror:begin invariants`.
  - `CLAUDE.md` "Where the rest lives", long-form references: add `[`no-db-mode-plan.md`](docs/no-db-mode-plan.md)`
    (standalone profile without a database server).
  - Invariants checked and left as they are: "The schema belongs to Flyway" (the production database is still only
    changed by Flyway), "Tests run on H2 … Nothing activates a `test` profile", "Every MariaDB connection runs in UTC"
    (standalone pins H2 too).
- **GOTCHA**: The mirrored blocks must stay byte-identical between `CLAUDE.md` and `AGENTS.md`.
- **VALIDATE**: `git diff CLAUDE.md AGENTS.md` shows the same added command line and the same invariant clause in both.

---

## Testing Strategy

### Unit / context tests

| Test | Input | Expected Output | Edge Case? |
|---|---|---|---|
| `startsOnH2WithoutFlyway` | profile on main's properties | H2 URL, no Flyway bean | main keys leaking through |
| `chartOpensWithoutLogin` | `GET /chart` | 200 | `MapController` still gets `StudentService` |
| `seededUserOpensTracksWithoutAForcedChange` | Basic `user:user`, `GET /tracks` | 200 | `MustChangePasswordFilter` reads H2 |
| `readsMainsPropertiesFile` | `spring.flyway.baseline-version` | `"1"` | test silently degrading to test properties |
| `customDomainMenuIsHidden` | `GET /name-service` as USER | no custom/\* links | string comparison of `web.ui.extended` |
| `syncAndUsersMenuIsHidden` | `GET /name-service` as ADMIN | no `/sync`, no `/admin/users` link | inverted gate; ADMIN sees the most |
| `RoleRenderingTest` (tightened) + `SyncPageTest:143` (existing) | ADMIN / USER pages without the profile | `href="/admin/users"`, `href="/sync"` present | absent key must mean shown |
| `connectionsArePinnedToUtc` | Hikari init SQL + `SELECT CURRENT_TIMESTAMP(6)` | `SET TIME ZONE '+00:00'`, offset `+00:00` | JVM already in UTC |
| `UserSeederTest` (extended) | seed with `user:user` | WARN naming the account, no password in the output | password leaking to the log |

### Edge Cases Checklist
- [ ] `SERVER_PASSWORD` / `SERVER_ADMIN_PASSWORD` set at start: the seeded accounts use them
- [ ] Restart: accounts re-created, earlier password changes gone (expected, D3)
- [ ] Sync export works on H2 (`SyncRoundTripTest` already runs on H2); import of that file on MariaDB is refused (null schema version)
- [ ] Default profile still validates against MariaDB (`SchemaMigrationTest`, needs Docker)
- [ ] Blank `SERVER_PASSWORD`: the account is seeded with an empty password and the Task 3a warning names it
- [ ] Not covered by any test: a write and a soft delete (`@SQLDelete` with `CURRENT_TIMESTAMP(6)`) under the H2
      `SET TIME ZONE` init SQL; the suite runs those paths on H2 without the init SQL. Low risk (the menu hides them, R8)

---

## Validation Commands

### Unit Tests
```
.\mvnw.cmd -Dtest=StandaloneProfileTest test
```
EXPECT: 7 tests pass

```
.\mvnw.cmd "-Dtest=StandaloneProfileTest,UserSeederTest,RoleRenderingTest,SyncPageTest" test
```
EXPECT: green, including the new warning assertion and the tightened `href="/admin/users"`

### Full Test Suite
```
.\mvnw.cmd clean test
```
EXPECT: No regressions (H2 on the runtime classpath must not change any other test)

### Build
```
.\mvnw.cmd clean package -Dmaven.test.skip=true
```
EXPECT: `target/serial-protocol-3.1.jar` contains `BOOT-INF/lib/h2-2.4.240.jar`

### Pre-implementation smoke (done 2026-12-22, before any repository change)

The profile of Task 2 (without `web.ui.sync-and-users`, which needs Task 3) was put in `D:\tmp\standalone-check\`
and the app started from the source tree with main's properties:

```
.\mvnw.cmd -q spring-boot:run "-Dspring-boot.run.useTestClasspath=true" "-Dspring-boot.run.jvmArguments=-Dspring.config.location=file:src/main/resources/,file:D:/tmp/standalone-check/ -Dspring.profiles.active=standalone -Dserver.port=18443 -Dserver.http.redirect.enabled=false -Dudp.server.enabled=false -Dnmea.output.enabled=false -Dlogging.file.path=D:/tmp/standalone-check/logs -Dserver.tomcat.accesslog.enabled=false -Dsync.backup-dir=D:/tmp/standalone-check/sb -DDB_HOST_IP=127.0.0.1"
```

Result: `Database driver: H2 JDBC Driver`, `Started SerialProtocolApplication in 9.449 seconds`, the seeder's
`Created the initial accounts 'user' and 'admin'`, no ERROR or exception in the log; `GET /chart` 200;
`GET /tracks` anonymous 302 → `/login`; with Basic `user:user` 200 (no forced change); `/tracks/api/days` 200
(`{"days":[]}`); `GET /name-service` as `admin:admin` 200 with no `href="/courses-service"`. UTC of the session was
not queried (the pool accepted the init SQL, otherwise the start would have failed). Not covered: the packaged jar
(H2 was on the test classpath, not in `BOOT-INF/lib`), SSL, UDP/NMEA, a browser.

### Manual Validation (acceptance; until run, "starts from the packaged jar" is `[unverified]`)
- [x] Build first, so `run.bat` does not start a stale jar without H2: `.\mvnw.cmd clean package -Dmaven.test.skip=true`
- [x] With no MariaDB reachable: `run.bat --spring.profiles.active=standalone`. If 80/8080 are taken on this machine, add
      `--server.http.redirect.enabled=false`; if UDP 2222 is taken (another running instance), stop that instance first
- [x] Log shows `Created the initial accounts 'user' and 'admin'`, the default-password warning for both, and no Flyway or `SET time_zone` error
- [ ] `https://localhost/chart` shows the map; `run-sim.bat replay --from docs\LogTerminal.txt --loop` moves the ships
      (partial: `/chart` 200 and 10 replayed frames translated; the map and moving ships not looked at)
- [ ] Sign in as `user`/`user` → lands on `/name-service` (empty list), no password-change page
- [ ] `https://localhost/tracks` loads days from `logs/` and replays (partial: page and `/tracks/api/days` 200; replay not looked at)
- [ ] Menu has no Certificates/Trainer/…, Sync or Users entries (sign in as `admin` too), on a wide and a phone-width
      (partial: the links are absent from the HTML for `user` and `admin`; the look was not checked)
      window, and the "More" dropdown does not end in a stray divider
- [ ] Without the profile: `run.bat` behaves exactly as before (fails without MariaDB / starts with it), Sync and Users in the menu

---

## Acceptance Criteria
- [x] Tasks 1, 2, 3, 3a, 4 and 5 done
- [x] `StandaloneProfileTest` and the full suite pass
- [ ] Manual validation done on the packaged jar
- [ ] Default (MariaDB) start unchanged, except that the first seed of an empty `app_user` now also logs the Task 3a
      warnings (intended); checked only through the test suite, not by a start against MariaDB

## Completion Checklist
- [ ] Profile overrides every storage key main sets (url, username, password, init SQL, Flyway, ddl-auto)
- [ ] The only Java production change is the Task 3a warning in `UserSeeder`; the password never reaches a log line
- [ ] `CLAUDE.md` and `AGENTS.md` mirrored blocks identical (commands line and invariant clause)
- [ ] Mapping changes still need a `V<n>__*.sql`; standalone does not exempt them

## Risks

| # | Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | Default `user/user` and `admin/admin` with no forced change (D5) on a machine whose port 443 is reachable; hidden admin and sync URLs still answer | Medium | High | Set `SERVER_PASSWORD` and `SERVER_ADMIN_PASSWORD` at start; profile comment (Task 2), start-up warning (Task 3a), rule (Task 5). Binding to localhost was declined (D10) |
| R2 | A future main property breaks H2 (e.g. another MariaDB-only setting) | Low | Medium | `StandaloneProfileTest` reads main's file and test 2 proves it (Task 4) |
| R3 | `ddl-auto=create` schema differs from Flyway's (column widths, defaults) | Low | Low | Same as the test suite today; data is throwaway |
| R4 | Sync from standalone: new node id per start, null schema version, files refused by MariaDB installations | Certain | Low | Menu entry hidden (D8); `/sync` still answers a USER who types it |
| R5 | USER/ADMIN land on `/name-service`, a database page with nothing in it | Certain | Low | Accepted (D9) |
| R6 | All data (accounts, anything entered) lost on stop | Certain | Low | Chosen (D3) |
| R7 | The inverted gate (`!= 'false'` semantics) is misread later and flipped to the `== 'true'` style, hiding Sync and Users everywhere | Low | Medium | Default-mode assertions (`SyncPageTest:143`, tightened `RoleRenderingTest`) and the note in `web-chart.md` (Task 5) |
| R8 | In-memory data shares the `-Xmx512m` heap set by `run.bat`; photos (up to 10 MB each) uploaded through the hidden custom/\* URLs can exhaust it | Low | Medium | Accepted (D11); profile comment and rule say so |
| R9 | H2 is now in the production jar for every mode, so its CVEs become the product's | Low | Low | Not exploitable without a JDBC URL from outside and with no console/TCP server (NOT Building); the CVE status of 2.4.240 was not checked — include h2 in the usual dependency scan |
| R10 | An external override (`SPRING_DATASOURCE_*` env, system property, `./config/application*.properties`) beats the profile file | Low | Medium | Documented in the profile comment (Task 2) |

## Open Questions

None. Questions raised during research and review were answered by the owner as D1–D11.

## Notes

- Research was done on master at `07adbbc`. The H2 checks ran in `D:\tmp\h2mig` and the start-up smoke in
  `D:\tmp\standalone-check` (both outside the repository).
- The property name `web.ui.sync-and-users` is the planner's choice; rename freely before implementing.
- Implemented on 2026-12-22; see "Implementation status" below.

## Review outcome (2026-12-22)

Seven independent reviewers (one lens each), each followed by an adversarial verifier, then a consolidating
completeness critic. 27 findings, no blocker; 1 refuted, the rest confirmed or weakened, mostly to nits.

| Lens | Completeness | Failure risk |
|---|---|---|
| Spring Boot configuration | complete | 8 % |
| Security | minor gaps | 15 % |
| Tests and validation | minor gaps | 18 % |
| Invariants and docs | minor gaps | 12 % |
| Runtime on H2 | minor gaps | 8 % |
| Requirements coverage | minor gaps | 12 % |
| Packaging and operations | minor gaps | 12 % |

Folded into this version: test isolation from the developer's files and ports (Task 4 property list), proof that
main's file was read (test 2), a UTC test that does not pass vacuously (test 7), the Stack line and the `app_user`
invariant in `CLAUDE.md`/`AGENTS.md` plus a link to this plan (Task 5), risks R8–R10, the default-password warning
(D10, Task 3a), build-before-run and port notes in Manual Validation, the existing default-mode menu coverage
(`SyncPageTest:143`) and the `RoleRenderingTest` tightening, `SyncHousekeeping` in the start-up table, the H2 console
being absent, the precedence of external configuration, the `docker run` sentence (port, untried).

Still not verified at the time of the review (the implementation verified some of these, see below): the packaged jar with `BOOT-INF/lib/h2-2.4.240.jar`; a start on the real ports
(443, 80, 8080, UDP 2222, NMEA 10111-10116); the CVE status of H2 2.4.240; the menu's look after hiding; writes and
soft deletes under the H2 `SET TIME ZONE` init SQL; `StandaloneProfileTest` itself (the `properties` route was read in
the Boot source, not run).

## Implementation status (2026-12-22, branch `standalone-profile`, uncommitted)

Tasks 1, 2, 3, 3a, 4 and 5 are done as planned. Deviations:

- `CLAUDE.md` command line points at this plan: `# no database server: in-memory H2, data lost on stop (docs/no-db-mode-plan.md)`.
- `RoleRenderingTest` also checks `href="/sync"` for the admin, next to `href="/admin/users"`.
- `UserSeederTest` compares only the output written by its own `seed()` call: the context's start-up seed can land in
  the same capture, depending on test order (first run failed on exactly that).
- The validation command chaining classes with `+` was wrong (Surefire found no tests); it is a comma list now.
- The Task 3a warning names each account's own variable and the remedy:
  `Account 'user' was created with a default or empty password; set the SERVER_PASSWORD environment variable before start`
  (`SERVER_ADMIN_PASSWORD` for the admin), not the plan's combined `SERVER_PASSWORD / SERVER_ADMIN_PASSWORD`.

After the code review (owner's choices, 2026-12-22):

- `StandaloneModeNotice` (`configuration/`, `@Profile("standalone")`) logs one WARN at start-up: in-memory H2, all
  data and password changes are lost when the application stops. No UI notice.
- Start from IntelliJ (`SPRING_PROFILES_ACTIVE=standalone` in the run configuration, after a Maven reload put
  `h2-2.4.240.jar` on its classpath): H2 in memory, both default-password warnings and the standalone notice in the
  log, no error; the pages were not checked in that run.
- `StandaloneProfileTest` also checks that `/sync` and `/admin/users` (admin) and `/courses-service` (user) still
  answer in standalone (D4, D8), and that the notice is logged.
- `fragment.html` carries a comment on the inverted `web.ui.sync-and-users` gate.
- The list of failing migrations stays only in this plan ("Flyway migrations on H2"); the profile comment and the
  rule no longer repeat it, so the profile text in Task 2 and the rule text in Task 5 are no longer verbatim.
- `.claude/rules/domain-persistence.md`: "H2 never sees" the UTC init SQL now says the test suite's H2.
- Checked and not changed: the `UserSeederTest` non-disclosure assertion cannot see a leak from the warning itself,
  but that branch only fires for a blank password or one equal to the account name, so logging it would disclose
  nothing; its `null` check is reachable (`AbstractValidatingPasswordEncoder.encode(null)` returns `null` in Spring
  Security 7.1.3). Removing `web.ui.extended=false` from the profile turns `customDomainMenuIsHidden` red.

Verified:

- `StandaloneProfileTest` 7/7, `UserSeederTest` 3/3, `RoleRenderingTest` 7/7, `SyncPageTest` 20/20; the full suite
  `.\mvnw.cmd clean test`: 1382 tests, 0 failures, 5 skipped (Testcontainers without Docker).
- Mutation: removing `web.ui.sync-and-users=false` from the profile turns `syncAndUsersMenuIsHidden` red.
- `target/serial-protocol-3.1.jar` contains `BOOT-INF/lib/h2-2.4.240.jar` and `application-standalone.properties`.
- `run.bat --spring.profiles.active=standalone` on this machine, no MariaDB: H2 driver, Tomcat on 443/80/8080, started in
  9.3 s, both default-password warnings; `/chart` 200, `http://localhost/chart` 302 to HTTPS, `/tracks` anonymous 302 to
  `/login` and 200 as `user:user` (days read from `logs/`), `/name-service` as user and admin without custom/\*, Sync or
  Users links, `/sync` still answers an admin by URL; UDP 2222 and NMEA 10111-10116 listening; 10 s of
  `ship-sim.jar replay --from docs\LogTerminal.txt` gave 10 received and 10 translated frames.

Still not verified: the menu's look in a browser (wide and phone width), the default start without the profile after
this change (only the test suite ran it), writes and soft deletes under the H2 `SET TIME ZONE` init SQL, the CVE status
of H2 2.4.240, the `docker run` route.
