# Deploying to the Linux server

`deploy.sh` (Linux) and `deploy.ps1` (Windows 11) deploy the app to a Linux server that runs Docker.
`deploy-remote.sh` is the server side and goes up with every deploy. The design and its decisions are in
[`docs/deploy-plan.md`](../docs/deploy-plan.md).

```
deploy/deploy.sh                                            # Linux
powershell -ExecutionPolicy Bypass -File deploy\deploy.ps1  # Windows 11
deploy/deploy.sh --help   |   deploy\deploy.ps1 -Help       # options
```

The script asks for the server, ssh port, user and folder, unless given as options. Pressing Enter takes the default from `deploy/deploy.conf`; copy
`deploy.conf.example` to start one (the copy is gitignored). Then it builds the jar and asks for confirmation.
**ssh asks for the password once.** The script never reads, passes or stores it, and public-key login is switched off.

## What happens

1. The client builds `target/serial-protocol-<version>.jar` (`--skip-build` uses the existing one). It packs
   the jar, `Dockerfile`, `docker-compose.yml`, `cert/server.p12`, the migration file names and `deploy-remote.sh`,
   and streams the archive over one ssh connection into `DIR/.incoming-<tag>`. The uploaded `Dockerfile` carries
   the commit the jar was built from (`-dirty` = with uncommitted changes); it becomes the image label
   `org.opencontainers.image.revision`, the same value as in the page footer.
2. The server runs the rest **detached from the ssh session**. A dropped connection does not stop it, and
   `--attach` shows its log again. The steps:
   - It refuses a non-empty folder that no deploy created. Then it takes a lock (`DIR/.lock`) and runs the prechecks:
     - Docker and Compose v2 are usable;
     - at least 2 GB is free in `DIR` and in Docker's data root;
     - every `/dev/...` device in the compose file exists;
     - Linux 4.11+ and Docker Engine 20.10+, which let the non-root app bind ports 443 and 80 (deploy only, not `--rollback`).
   - It adopts the compose project of the running containers.
   - It builds the image `serial-protocol:<version>-<timestamp>` while the old version keeps serving.
   - If the server's `docker-compose.yml` differs from the uploaded one, it shows the diff and stops before any change,
     unless `--update-compose` was given.
   - It starts `mariadb` if it is not running. The database container is never recreated.
   - If the jar has a migration the database has not applied (or with `--backup`), it dumps the database to
     `DIR/backups/db-<tag>.sql.gz` (the last 5 are kept).
   - It replaces the `serial-ports-server` container and waits for it to become healthy. **This is the only downtime,
     about 15–35 s.** Users are logged out, and serial frames sent during the swap are lost.
   - If the new container does not become healthy, it switches back to the previous image automatically, unless
     a migration has already run (see below).
   - It keeps the 3 newest images plus the previous one.

> **Warning: do not run `start_docker.sh` (or `docker compose up --build`) in `DIR`.** The folder holds no
> `Dockerfile` and no jar, so a rebuild cannot work. The old `start_docker.sh` stopped the stack *before* building
> and left the server without the app; the current one refuses to run in a deploy-managed folder. On the server use
> `deploy.sh --status` or `--rollback`. To start or stop the stack by hand, run compose in `DIR` with the adopted
> project name: `docker compose -p "$(cat .project)" up -d` (the override pins the deployed image) or `... stop`.
> A plain `docker compose` takes the folder name as the project; when the stack was first started from another
> folder that name differs, and `up` fails (the containers already belong to the adopted project) while `down` stops nothing.
> `docker compose -p "$(cat .project)" down` is safe: it never removes the `db-data` volume. Never add `-v`.
> After a reboot both containers come back on their own (`restart: unless-stopped`).

Server layout (`DIR`): `docker-compose.yml`, `docker-compose.override.yml` (pins the image tag, so a manual `up`
runs the deployed version), `cert/`, `current-tag`, `previous-tag`, `.project` (the compose project name),
`deploy-remote.sh`, `deploy-logs/`, `backups/`. Volumes `db-data`, `server-logs`, `server-sync-backups` and `server-sync-work` are never touched.

## First deploy to a server that already runs the stack

Choose a **new, empty folder**, e.g. `/opt/serial-protocol`. The deploy refuses a non-empty folder that no deploy
created, so the folder the stack was started from by hand (with its own `Dockerfile`, jar and `start_docker.sh`) is
not accepted. That folder stays untouched as a fallback.

The deploy adopts the running stack: its compose project, the `mariadb` container and the `db-data`/`server-logs`
volumes. Only the app container is replaced. The old folder's `docker-compose.yml` is not compared with the
uploaded one, so check that the repo's compose file carries this server's settings before the first run
(`rs.comports`, `ip.db-client`, the `/dev` devices).

## Hardening: read-only server container

The `server` container runs with a read-only root filesystem, `no-new-privileges`, and a 128 MB `/tmp` tmpfs
(`exec`: jSerialComm loads a native library from it). Staged sync uploads go to the new volume `server-sync-work`
(`/app/sync-work`), the Tomcat access log to `/app/logs` (30 days). `mariadb` now publishes `127.0.0.1:3306` only.

What this does not cover: `read_only` and `no-new-privileges` only bind the app process, which runs as `aisuser`.
`privileged: true` and `/dev:/dev` are unchanged, so a root process in the container can remount `/` read-write or
reach host block devices, and the entrypoint runs the app as root (with a WARN) when `aisuser` cannot open a serial
device. `/tmp` is `exec`, so a file dropped there can run. Dropping `privileged` and narrowing `/dev` is a separate
step that needs the real serial hardware.

Steps on each server, once:

1. Deploy with `--update-compose` (the compose file changed). The deploy builds the new image, creates
   `server-sync-work` and swaps the app container. It does not touch `mariadb`.
2. Recreate `mariadb` by hand so the loopback-only port applies. From `DIR`:
   `docker compose -p "$(cat .project)" up -d --force-recreate --no-deps mariadb`
   Data stays on the `db-data` volume; the database is unavailable for a few seconds and the app reconnects.
   Until then `3306` stays open on all interfaces. Never add `-v`.
3. Check: `docker inspect -f '{{.HostConfig.ReadonlyRootfs}}' serial-ports-server` prints `true`;
   `docker logs serial-ports-server | grep 'Found ports'` shows the port enumeration ran (with a `noexec` `/tmp`
   the app does not start and the deploy rolls back); `ss -ltn | grep 3306` shows `127.0.0.1:3306`.

## Server prerequisites

- Linux 4.11+ with Docker Engine 20.10+ and the Compose v2 plugin, and internet access to Docker Hub
  (the image is built on the server).
- The ssh user can run `docker` without sudo (member of the `docker` group, which is root-equivalent).
  Its login shell must be POSIX (`bash`, `sh`, `dash` or `zsh`).
- The ssh user can create `DIR` (e.g. `sudo install -d -o <user> /opt/serial-protocol` once).
- Password login is enabled in `sshd` (`PasswordAuthentication yes` or keyboard-interactive).

The client needs JDK 25 (for the Maven build), plus `ssh` and `tar`; Windows 11 has both built in. `deploy.sh` also needs `unzip`: without it the commit label is `unknown`.

The first connection stores the server's host key in `deploy/.known_hosts` (gitignored). A changed key aborts the run.

## Rollback

`--rollback` switches the app back to `previous-tag`. It swaps only the image; `docker-compose.yml` stays as
deployed. After a deploy that ran a migration, the old version no longer starts on the database. Restore the dump
the deploy printed first. The database is dropped and created empty before the load, because the dump only replaces
the tables it contains, and a table made by the failed migration would survive and break the next deploy:

```
docker stop serial-ports-server
docker exec mariadb sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" exec mariadb -uroot -e "DROP DATABASE $MARIADB_DATABASE; CREATE DATABASE $MARIADB_DATABASE"'
gunzip -c DIR/backups/db-<tag>.sql.gz | docker exec -i mariadb sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" exec mariadb -uroot "$MARIADB_DATABASE"'
sh DIR/deploy-remote.sh rollback DIR
```

The restore returns the database to the moment of the dump: anything written after it is lost.

If the rollback itself fails and the image that ran before still exists, the script switches back to it and says so.
Running `--rollback` again switches back to the newer image, because each rollback swaps `current-tag` and
`previous-tag`.

## Limitations

- Every deploy has a gap of about 15–35 s. Users are logged out, and serial frames sent during the swap are lost.
  A new version that never becomes healthy keeps the app down for up to about 5 minutes (up to 30 s stop,
  180 s health wait, then the rollback swap).
  True zero downtime needs app changes (see §9 of the plan).
- After a deploy that ran a migration there is no automatic rollback. Recovery is the manual restore above.
- The `mariadb` container is never recreated or upgraded by a deploy. Its passwords stay as they are in
  `docker-compose.yml`; the loopback-only `3306` needs the manual recreate described under Hardening.
- The commit label was not yet deployed to a real server, and its `deploy.ps1` part has never run (CI only parses it).
- Hardening is exercised only by the CI smoke test (read-only root, writable volumes, exec `/tmp`, jSerialComm
  loaded, access log location). Not tested on a real server or with real serial hardware: a read-only root with
  `privileged` and `/dev:/dev`, the `no-new-privileges` entrypoint (root `setpriv` to `aisuser`), a 2 GB sync
  import onto `server-sync-work`, thumbnails and PDF reports under read-only, the `/tmp` size, and the manual
  `mariadb` recreate. `--rollback` keeps the current compose file, so an older image also runs read-only: it still
  works (it writes only to the volumes and `/tmp`, and `server-sync-work` keeps the owner the new image gave it), but
  its Tomcat access log goes to `/tmp`, RAM, until the next deploy. A root-owned `server-sync-work` (a volume first
  created by an older image, or upload directories left by a run as root) is handed back to `aisuser` by the
  entrypoint of the new image on its next start.
- The first deploy into a new `DIR` over a stack started from another folder does not compare that folder's
  compose file. The uploaded one becomes the server's copy.
- The device precheck reads `- /dev/x:...` list entries, quoted or not. The long `devices:` syntax is not checked.
- The Linux 4.11 / Docker Engine 20.10 precheck has not run against a real server yet.
- Folder names allow only letters, digits and `. _ -`. Jar versions allow the same, so `3.1-SNAPSHOT` is fine.
- Password login only. The host key is trusted on first use: check the fingerprint ssh shows on the first connection.
- Windows: checked on Windows 11 with Windows PowerShell 5.1 against an Ubuntu server, from a checkout path
  with a space: the password prompt works while the archive goes through stdin, and deploy, update,
  `-Status` and `-Rollback` ran end to end. The archive (jar hash compared) was also checked with an ssh stub
  under PS 5.1 at code pages 65001 and 852 and under PowerShell 7. `-Attach` was not run on Windows.
- Linux client: `deploy.sh` has run only with a stubbed ssh. Every run against the real server used `deploy.ps1`.
- Not yet exercised on a real server: the automatic rollback after a failed start, the pre-migration dump and the
  restore procedure, the compose-diff abort, image pruning beyond 3 tags, and `--attach` / `-Attach` (on any client).
  The database drop before a restore and the return to the running image after a failed `--rollback` were
  checked only against stub `docker` and `mariadb` commands. The live rollback test used two tags of the same image, so it proved the mechanics only.
- The deploy user is in the `docker` group, which is root-equivalent on the server.

## Troubleshooting

- `another deploy is running`: a live deploy holds the lock. A lock left by a killed deploy is cleared automatically.
- `device /dev/... does not exist`: the compose file maps a serial device this host does not have.
  Edit `docker-compose.yml` in the repo and deploy with `--update-compose`.
- Per-server settings (`SYNC_NODE_NAME`, `SYNC_MODE`, `SYNC_BACKUP_KEEP`, `CHART_MAP_FILE`, `CHART_ENC_FILE`, `NMEA_OUTPUT_ENABLED`, `NMEA_OUTPUT_FULL_SCALE_SPEED`, `NMEA_OUTPUT_PORT_<SHIP>`) go in `DIR/.env`, not in
  `docker-compose.yml`; compose reads it from the project directory and a deploy leaves it alone.
- Hull sizes without a rebuild: the deploy creates `DIR/config` (755) when it is missing; the first deploy of this change needs `--update-compose` for the new bind mount. Then create `DIR/config/ship-hulls.yml` (`chmod 644`, the app runs as `aisuser`) with only the ships and fields to change, e.g. `ship: {hulls: {5: {shift: 3}}}`, and `docker restart serial-ports-server`. The file format is described in `src/main/resources/ship-hulls.yml`. Put only `ship-hulls.yml` there: Spring Boot also reads `application.*` from that directory. A bad file stops the start-up (the log names the problem), so the server crash-loops after a `docker restart`: fix or delete `DIR/config/ship-hulls.yml` and restart. `--rollback` helps only while the previous image predates this feature (an image that reads the file crash-loops the same way), and every later deploy of a version that reads the file fails its health check until the file is fixed.
- External chart map: the first deploy of this change needs `--update-compose` (it adds `CHART_MAP_FILE` to `docker-compose.yml`). Put a JPEG or PNG of exactly 2666x4000 in `DIR/config/map.jpg` (`chmod 644`) and set `CHART_MAP_FILE=/app/config/map.jpg` in `DIR/.env`, then recreate the container from `DIR` with `docker compose -p "$(cat .project)" up -d server` (or deploy): `docker restart` keeps the old environment and does not read `.env`. Replacing only the file needs just `docker restart serial-ports-server`; until that restart validates it, the pages show a map error instead of the new file. A bad file stops the start-up, so the server crash-loops: fix the file and restart, or clear `CHART_MAP_FILE` and run the same `up -d server`.
- ENC chart (`/chart`, `/tracks` and the PDF draw it instead of the map image): the first deploy of this change needs `--update-compose` (it adds `CHART_ENC_FILE` to `docker-compose.yml`). It is on by default, but the chart is not in the repository and no deploy ships it: copy it to each server by hand, best before that deploy. Without the file the pages show the map image with a notice.
  - Put the S-57 file (`.000`) in `DIR/config/chart.000` (`chmod 644`), then deploy, or `docker restart serial-ports-server` when this version already runs. Another name or place: `CHART_ENC_FILE` in `DIR/.env`.
  - Check it: `docker logs serial-ports-server 2>&1 | grep "ENC chart"` shows the number of objects read, or why the file is not used. A warning lists objects the pages have no drawing for.
  - Replace it: overwrite the file and `docker restart serial-ports-server`. Until the restart the old chart stays. Open pages keep theirs until they are reloaded.
  - Go back to the map image: put the line `CHART_ENC_FILE=` (blank) in `DIR/.env` and run `docker compose -p "$(cat .project)" up -d server` in `DIR` (`docker restart` does not read `.env`). Removing the line turns the chart on again.
  - Show details earlier or later while zooming: create `DIR/config/enc-chart.yml` (`chmod 644`) with only the lines to change, e.g. `detail: 0.4`, and `docker restart serial-ports-server`. The format is described in `src/main/resources/enc-chart.yml`.
  - A mistake never stops the start-up, unlike `ship-hulls.yml` and `CHART_MAP_FILE`: a bad chart leaves the map image with a notice on every page with the map, a bad threshold leaves the built-in value, and a YAML syntax error drops the whole `enc-chart.yml`. So the deploy reports success; look at the pages or the log.
- NMEA/AIS output for chart programs: the first deploy of this change needs `--update-compose` (it publishes the ports 10111-10116 and adds the `NMEA_OUTPUT_*` variables).
  - Before it: `ss -Hltn 'sport >= :10111 and sport <= :10116'` on the server must print nothing. A taken port makes the new container fail and the deploy roll back, also with the output turned off, because Docker publishes the ports anyway. Free the port, or give that ship another one (next point).
  - Another port for a ship: `NMEA_OUTPUT_PORT_WARTA=10211` in `DIR/.env` (the other names are in `docker-compose.yml`; 1024-65535), then `docker compose -p "$(cat .project)" up -d server` in `DIR`. Check first that `ss -Hltn 'sport = :10211'` prints nothing. Two ships on one port, or a port below 1024, stop the start-up: the server crash-loops and the log names the ships. Compose itself refuses a port above 65535 or a text (`invalid containerPort`), and the running server stays as it is. In both cases fix `.env` and run the same `up -d server`. Nothing detects a misspelt name (the ship keeps its default port) or two ships with swapped ports (a pilot sees the wrong own ship), so read the ports in the log (the check below).
  - The ports have no login. They must not be reachable from outside the closed network; a port published by Docker can bypass ufw, so test from a computer outside that network: `nc -vz <server> 10111` must fail, and so must every port set with `NMEA_OUTPUT_PORT_<SHIP>`. If one connects, stop forwarding the ports on the router or turn the output off (below).
  - Check: `docker logs serial-ports-server 2>&1 | grep "NMEA output"` shows the six ships with their ports. No line at all means that the output is turned off or that the application did not start; then `docker logs serial-ports-server` ends with `APPLICATION FAILED TO START` and the reason.
  - Who was connected, when and why it ended: `docker exec serial-ports-server cat /app/logs/nmea.log` (kept on the `server-logs` volume).
  - Turn it off: `NMEA_OUTPUT_ENABLED=false` in `DIR/.env` (a blank value leaves it on, unlike `CHART_ENC_FILE=`), then `docker compose -p "$(cat .project)" up -d server` in `DIR` (`docker restart` does not read `.env`). Full-scale speed: `NMEA_OUTPUT_FULL_SCALE_SPEED=true`.
- Logs of every run are in `DIR/deploy-logs/`, and `--status` shows what runs now.
