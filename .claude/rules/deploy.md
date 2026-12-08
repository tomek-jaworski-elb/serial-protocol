---
paths:
  - "deploy/**"
  - "docker-compose.yml"
  - "Dockerfile"
  - "start_docker.sh"
  - "stop_docker.sh"
  - "src/main/resources/db/migration/**"
  - "docs/deploy-plan.md"
---

# Server deploy

Loaded when you touch the deploy scripts, the compose file, the `Dockerfile`, the local Docker scripts or the Flyway migrations. Usage and recovery are in `deploy/README.md`; the design record is `docs/deploy-plan.md` (the script wins where they differ).

## How it works

`deploy/deploy.sh` (bash) and `deploy/deploy.ps1` (Windows PowerShell 5.1 / 7) build the jar and stream one tar.gz over one password-only ssh connection into `DIR/.incoming-TAG`. Everything else is `deploy/deploy-remote.sh` (POSIX `sh`, shipped in every upload and copied into `DIR` for `--rollback`), which runs detached from the ssh session: lock, prechecks, adopt the compose project, compare the compose file, build the image while the old version serves, install the files, start `mariadb`, dump the database if a migration is pending, swap the app container (the only downtime), wait for health, roll back automatically unless the Flyway history changed, prune images.

## What the deploy reads from the rest of the repo

A change to any of these either needs a matching change in `deploy-remote.sh` or passes a deploy without doing what you expect. Most fail silently.

- **Services.** Only `mariadb` (`up -d --no-recreate`) and `server` (`up -d --no-deps --no-build`) are ever started. A new compose service is not started by a deploy.
- **Names.** The script finds containers by `container_name` `serial-ports-server` and `mariadb`, writes `services.server.image` into `docker-compose.override.yml`, tags images as `serial-protocol:<version>-<yyyyMMddHHmmss>`, and refuses to run when the `db-data` / `server-logs` volumes or the `backend` network carry another compose project label. Renaming any of them needs the constants at the top of `deploy-remote.sh` and `project()` changed too.
- **Health.** Success is the compose healthcheck of `server` reporting `healthy` within 180 s. A container without a healthcheck counts as healthy at once, so removing the healthcheck removes the check that triggers the automatic rollback.
- **Migrations.** The client lists `BOOT-INF/classes/db/migration/*` from the jar into `MIGRATIONS`; the server compares the top-level `V<n>__*.sql` names with `flyway_schema_history` (`success = 1`) and dumps the database only when one is missing. A migration in a subfolder or an `R__` script runs without a dump. The automatic rollback is skipped when the row count of `flyway_schema_history` changed, because the old jar does not pass `ddl-auto=validate` on a migrated schema.
- **Build context.** The image is built on the server from `Dockerfile`, `target/serial-protocol-<version>.jar` and `cert/server.p12` only. A `COPY` of any other file fails the build (loudly: nothing is stopped). Exactly one `target/serial-protocol-*.jar` must exist, and its version may use only `0-9A-Za-z._-`.
- **Compose file.** Only `docker-compose.yml` goes up. A server copy that differs aborts the deploy unless `--update-compose` is given, so a compose change needs that flag once per server. Per-server values (`SYNC_NODE_NAME`, `SYNC_MODE`, `SYNC_BACKUP_KEEP`, `CHART_MAP_FILE`) are interpolated from `DIR/.env`, which compose reads because `dc()` passes `--project-directory "$DIR"`; the deploy never ships or touches that file, and there is no `env_file`.
- **Hull sizes.** `./config` (`DIR/config`) is bind-mounted read-only at `/app/config`; the app reads `/app/config/ship-hulls.yml` after the jar's `ship-hulls.yml`, per field. The deploy creates `DIR/config` (755, despite its `umask 077`, so `aisuser` can read it) only when it is missing, before any `compose up`, so Docker never makes it root-owned; it never touches an existing one or its files. A bad file stops the start-up, so the healthcheck fails and the deploy rolls back; a later start keeps failing until the file is fixed, and `--rollback` helps only while the previous image predates this feature (an image that reads the file fails the same way). The first deploy of this mount needs `--update-compose`.
- **External chart map.** `CHART_MAP_FILE` (from `DIR/.env`, e.g. `/app/config/map.jpg`, the file in `DIR/config`) selects a map instead of the bundled one; blank means the bundled map. The first deploy of the compose line that passes it needs `--update-compose`. A set but bad file (missing, not JPEG/PNG, not exactly 2666x4000) stops the start-up exactly like a bad `ship-hulls.yml`: the healthcheck fails, the deploy rolls back, and later starts keep failing until the file is fixed or the variable cleared. `.env` is read only when compose creates the container, so a change to it needs `compose up -d server`, not `docker restart`.
- **Volumes.** `server-sync-backups` (`/app/sync-backups`, `SYNC_BACKUP_DIR`) holds the `.bak` files of the USB-stick sync (docs/sync-spec.md). Compose creates it with the `server` service; the deploy neither dumps nor label-checks it, so never remove it (see the `down -v` rule) and keep the `mkdir`/`chown` for it in the `Dockerfile`.
- **Read-only root.** `server` runs `read_only: true` with `no-new-privileges`; it writes only to the volumes (`/app/logs`, `/app/sync-backups`, `/app/sync-work`) and to the `/tmp` tmpfs (`exec,nosuid,nodev,size=128m`). `exec` is required: jSerialComm extracts its native `.so` under `java.io.tmpdir` and `dlopen`s it, and Docker's tmpfs default is `noexec`. Without `exec` (or without the tmpfs) jSerialComm cannot load its library and `SerialPortService`'s static `SerialPort.getCommPorts()` throws, so the app does not start, the healthcheck never turns healthy and the deploy rolls back. Silent failure: a new write outside the volumes and `/tmp` (a cache, a second log file) fails at run time only. `docker-compose.ci.yml` carries the same settings and the `docker-smoke-test` job asserts them (read-only root, volumes writable by `aisuser`, `/tmp` exec, `libjSerialComm` extracted, `Found ports:` logged, access log in `/app/logs`); keep the two compose files in step. Anything that must be big or long-lived (sync uploads, logs) goes on a volume, never in `/tmp`, which is RAM. This binds only the `aisuser` process: with `privileged: true` and `/dev:/dev` (unchanged) root in the container can remount `/` or reach host disks, and the entrypoint's root fallback bypasses it, so do not describe the container as locked down.
- **Sync work dir.** `server-sync-work` (`/app/sync-work`, `SYNC_WORK_DIR`) holds staged sync uploads (2 GB each, 4 GB total), so it is a disk volume, not tmpfs. Like `server-sync-backups` it needs its `mkdir`/`chown`/`chmod` in the `Dockerfile` so Docker seeds the empty volume owned by `aisuser`; the entrypoint chowns only `/app/logs`. Compose creates it with the `server` service; the deploy neither dumps nor label-checks it, and it is never removed (see the `down -v` rule). A volume that already exists keeps its old owner. If `SYNC_WORK_DIR` were dropped, the app would silently fall back to `/tmp` (RAM, 128 MB) and a large import would fail with no space left.
- **Access log.** `server.tomcat.accesslog.directory` is `${user.dir}/${logging.file.path}` (absolute on purpose: a relative one lands in the temp Tomcat base dir), `max-days=30`.
- **Published ports.** `mariadb` publishes `127.0.0.1:3306:3306` (loopback only). The deploy starts `mariadb` with `--no-recreate`, so a changed `ports:` takes effect only after a manual recreate (below); `--update-compose` alone does not do it.
- **Devices.** The precheck reads short-syntax `- /dev/x:...` entries with a `sed` that also lives in `start_docker.sh`; keep the two identical. A listed device missing on the host aborts the deploy before anything changes.

## Rules

- Never `down -v`, `volume prune` or a recreate of `mariadb` in any script: `db-data` holds all business data and `server-logs` holds `tracking.log`, the only source for `/tracks` replay.
- Recreating `mariadb` by hand is an operator step, never a script step: `docker compose -p "$(cat DIR/.project)" up -d --force-recreate --no-deps mariadb` (run in `DIR`). Data stays on `db-data`; the database is down for a few seconds and the app reconnects (`restart: unless-stopped`, otherwise `docker restart serial-ports-server`). Needed once per server for the loopback `3306`.
- Manual compose commands on the server need `-p "$(cat DIR/.project)"`; the folder name is not the project name when the stack was adopted.
- `deploy-remote.sh` must stay POSIX `sh` (the server's `sh` may be `dash`). CI runs only `sh -n`, `bash -n` and the PowerShell parser (`.github/workflows/ci.yml`, job `deploy-scripts`), which do not catch bashisms or logic errors.
- What has run against a real server and what has not is listed under Limitations in `deploy/README.md`. Update that list when you test or change a path.
