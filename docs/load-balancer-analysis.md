# Does this application need a load balancer?

Status: analysis, 2026-12-30, based on `master` (c2c6d68). Only the defect in §3 is fixed (2026-12-30); nothing else is implemented. Owner questions in §8.

## 1. Answer

**No. Do not add a load balancer now.**

- **No load problem is known.** The docs, the git history and the tracked logs hold no capacity complaint, no
  out-of-memory error and no viewer count. That is absence of evidence, not proof of capacity (§7 says what to measure).
- **A balancer cannot spread the live part.** Frames enter one process through its serial ports and are sent only to
  the browsers connected to that process. A second instance would show a chart without ships.
- **It would not remove the real single points of failure:** one host, one set of serial cables, one MariaDB.
- **The one capacity defect found was inside a single instance**, and a second instance would have had it too: one
  stalled browser could stop live data for everybody (§3). It is now fixed.

If the goal is surviving a hardware failure, the answer is a standby server (scenario E), not a balancer. If the goal is
certificates, login rate limiting or a maintenance page, it is a plain reverse proxy (scenario B).

### Scenarios at a glance

| Scenario | What it gives | Application code | Recommendation |
|---|---|---|---|
| **A** Status quo plus small fixes | Removes the known weak points (slow client done, §3) | Small | **Do this** |
| **B** Reverse proxy, one instance | TLS handling, rate limiting, maintenance page | None with an HTTPS upstream | Only for one of those needs |
| **C** Blue/green on one host | Shorter deploy gap, not zero | Medium to large | No; the gap is already accepted |
| **D** One ingest instance, N web replicas | More capacity for forms and PDFs only | Large | No; little is left to offload |
| **E** Second host, manual switch | Survives a server failure | None for a cold standby | Only if an outage has a real cost |

## 2. What one instance holds today

"Two live instances" below means two copies of the application sharing one MariaDB.

### Breaks with two live instances

| State | Why | Evidence |
|---|---|---|
| Live data on `/rs`, `/json` | Published only to the WebSocket connections of this JVM; no broker | `FrameIngestService.java:44-54`, `WSSessionManager.java:23` |
| NMEA output | Six TCP ports, fed only by this JVM; a replica would accept chart programs and send nothing | `NmeaOutput.java:70-105` |
| Serial ports | Local devices of one machine. The application only logs a failed open and carries on | `SerialController.java:42-47` |
| Track history | `/tracks` reads the local `tracking.log`; there is no track table | `TrackLogSource.java:58-64` |
| Log files | Two JVMs rolling the same files is not coordinated (effect not measured) | `logback-spring.xml:14-67` |
| Ending a user's sessions | `SessionRegistryImpl` is per JVM. After an admin disables or demotes a user, their session on the other instance keeps its old rights. **Sticky sessions do not fix this** | `SecurityConfig.java:115-118`, `UserAccountService.java:173-185` |

### Can be handled by routing or configuration

| State | Remedy |
|---|---|
| Login sessions, CSRF token | Sticky sessions. A failover still logs the user out, as every restart does today |
| `SyncLock`, staged uploads, backup pruning | Send `/sync/**` **and** `/admin/sync/**` to one instance (restore and node-id renewal are under `/admin/sync/`) |
| Cached sync node id | Restart the other instance after a renewal; set `SYNC_NODE_NAME` |
| Live map viewer count | Counted per instance; correct if all live pages go to one instance |
| Serial, UDP and NMEA on a replica | `rs.comports=NONE` (**never blank: blank matches every port**), `UDP_SERVER_ENABLED=false`, `NMEA_OUTPUT_ENABLED=false` |

### Already safe

Business numbers (`IdAllocator` locks the `id_sequence` row), the last-admin guard (`SELECT ... FOR UPDATE`),
lost-update protection (`@Version`), `MustChangePasswordFilter` (reads the database on each request), and the scheduled
jobs (they act only on local connections and ports). The database layer is ready for several instances; the live layer is not.

## 3. The slow-client defect (fixed)

Fixed on 2026-12-30. The measurements below describe the code before the fix.

`WebSocketPublisherImpl` submitted one blocking send per browser per message to a shared pool of 2 core threads, a queue
of 100 and `CallerRunsPolicy` (`ThreadPoolExecutorConfig.java`, `threads.*`; both removed). A browser that stopped reading
(a suspended tablet, lost Wi-Fi) held a thread, and later messages for it held more. When the queue was full, the send
ran on the thread that delivered the frame, so ingest stopped too.

**Checked on 2026-12-30** with the real publisher class from the 3.1 jar, simulated sessions, about 6 messages/s, five
healthy clients and one whose send blocks for 20 s (Tomcat's default blocking send timeout) and then fails:

| Before the fix | No stalled client | One stalled client |
|---|---|---|
| Delivered to healthy clients after 2 s | 60 of 65 | **5 of 70** |
| Longest time the publishing thread was blocked | 9 ms | **15.7 s** |
| Recovery | not needed | about 20 s, when the send times out |

Limits of this check: the sessions were simulated. On a real network the stall starts only once the client's TCP buffers
are full, and that time was not measured. It has not been reported from production.

**Done:** each connection has its own outbox in `WebSocketPublisherImpl`, with at most one virtual thread writing it.

- A publishing thread only enqueues, so it never waits for a client, and a stalled client holds only its own thread.
- At most 256 messages wait per connection. A client that is behind loses its oldest ones (one warning in the log) and
  is not disconnected, because only `/chart` reconnects by itself. Tomcat's 20 s write timeout removes a dead one.
  `NmeaClient` disconnects instead; that was deliberately not copied.
- One writer per connection keeps the message order, and the viewer count is evaluated just before the write, so the
  last count written is the latest one.
- The sweep of silent pages closes each page on its own thread, because a close waits for a stuck write.

**Rejected:** Spring's `ConcurrentWebSocketSessionDecorator`. Whoever wins its flush lock does the blocking send, so
several stalled clients still exhaust a pool, and it takes a finished message rather than a `Supplier`. In the earlier
simulation (one stalled client, 25 s) it delivered 43 of 125 messages after 4 s when added alone (same as without it),
and 120 of 125 with the publisher's lock removed.

**After the fix**, on a real embedded Tomcat with the application's own handlers. The stalled clients completed the
handshake and never read; 16 KB messages went out every 20 ms for 45 s (three runs at the same time on one machine):

| After the fix | 1 stalled | 15 stalled | 1 stalled, over TLS |
|---|---|---|---|
| Delivered to the healthy client, in order | 2139 of 2139 | 2135 of 2135 | 2121 of 2121 |
| Longest publish call | 12 ms | 51 ms | 14 ms |

Tomcat closed every stalled connection after its write timeout, and no writer thread was left. `WebSocketPublisherImplTest`
covers the behaviour with simulated sessions. A real suspended tablet or lost Wi-Fi was not tried.

## 4. Scenarios

### A. Status quo plus small fixes (recommended)

1. The slow-client fix from §3 (done, 2026-12-30).
2. `-XX:+ExitOnOutOfMemoryError` in the `CMD` of the `Dockerfile`, where the JVM flags live. The healthcheck only opens TCP 443 and
   Docker does not restart an `unhealthy` container, so a JVM that ran out of heap could stay up but broken.
   This does not cover a hang.
3. Measure (§7).

If more capacity is ever needed, the cheaper levers come first: `-Xmx` (512 MB now), the Hikari pool (5),
`tracks.max-concurrent-queries` (2). Static files, the map image and the ENC chart are already cached or revalidated by
the browser, so a caching proxy adds little.

### B. Reverse proxy in front of one instance

This is a proxy, not load balancing.

**Worth it when** the application is reachable from outside a trusted LAN (no login throttling was found in the code, and
HTTP Basic is on), a certificate must be rotated without rebuilding the image (`cert/server.p12` is copied into it), or
several services must share one address. A maintenance page for a gap of about half a minute is not enough on its own.

**What it needs** (nginx as the example):

| Topic | Setting |
|---|---|
| Upstream | Keep HTTPS to the application on 443. Ending TLS at the proxy also means changing `server.ssl.enabled`, the redirect connector, the forwarded headers, HSTS and the healthcheck |
| WebSocket | Pass `Upgrade` and `Connection`; before nginx 1.29.7 also `proxy_http_version 1.1` |
| `Host` | Pass it with the port (`$http_host`), or the same-origin check on `/session` refuses the handshake |
| Read timeout | Longer than the longest time the server stays silent on a channel. nginx counts only data from the server and cuts after 60 s by default. On `/session` the server writes only when a viewer count is broadcast, so a quiet site can be silent for hours: use a timeout of many hours there. Whether the page's 30 s keep-alive also resets the nginx timer was not tested. Do not solve this with a server-side keep-alive (`CLAUDE.md`) |
| Uploads | `/sync/`: 2 GB body, request and response buffering off. Photos: 10 MB. The nginx default is 1 MB |
| NMEA ports | Stay published by `server`; they are not HTTP |

**New risks:**

- One more component whose failure takes the site down.
- `deploy-remote.sh` starts and checks only `mariadb` and `server`, so the proxy is outside the deploy, its health check
  and its rollback.
- The deploy replaces the application container, so a proxy that remembers its old address may answer 502 (not tested).
- `/terminal` does not reconnect after a cut. `/heartbeat` and `/session` reconnect only when the tab is hidden and shown
  again. Only `/chart` reconnects by itself. The same happens at every restart today; a proxy adds more occasions.

### C. Blue/green on the same host

`docs/deploy-plan.md` §9 describes this design, and its Q1 (2026-11-12) accepted the 15–35 s gap. Nothing found here
is a reason to reopen that decision.

A proxy alone does not deliver it:

- The new version gets the serial and NMEA ports only after the old one lets go. The plan estimates about 1 s.
- Separate log folders, needed to avoid two writers, split the `/tracks` history at every switch.
- The old version keeps running on a migrated schema, so migrations must be written in two steps (expand, then contract).
- Users are still logged out unless sessions move to the database.

**Reconsider when** the measured gap is not acceptable, for example because deploys must happen during exercises. Every
deploy already prints it (`healthy after Ns of downtime`). Deploying outside exercises is cheaper.

### D. One ingest instance and N web replicas

This is the only scenario that is really load balancing, and the weakest one here.

- `/chart`, `/terminal`, `/tracks`, `/sync` and `/admin/sync` must all go to the ingest instance. The replicas are left
  with the course and participant forms and the PDF reports, which are not known to be a problem.
- Serving live pages from replicas needs new code: a relay or broker that carries frames between instances.
- Ending sessions across instances needs Spring Session JDBC. That is more than a dependency:
  `SpringSessionBackedSessionRegistry` does not support `getAllPrincipals()`, which `expireSessions` uses.
- MariaDB remains a single point of failure.

**Reconsider when** measurements show one JVM saturated after scenario A and the cheaper levers. Even then, start with a
bigger heap or a faster machine.

### E. Second physical host

The only scenario that survives a hardware failure. The switch is a manual procedure or a floating IP (keepalived), not
request balancing.

| Part | Cold standby, manual switch | Automatic failover |
|---|---|---|
| Serial feed | Move the cables | Feed both hosts, for example serial-to-UDP. The UDP input exists, but has no authentication and is not published |
| Database | Restore a regular dump | Replication with automatic promotion. Galera needs a third voting machine |
| Track history | Copy the logs regularly | Copy the logs; database replication does not carry them |
| User accounts | In a full database dump. **Not** in the USB sync file | Replicated with the database |
| Split brain | Low risk: a person switches | Real risk: two writers can issue the same business number, and `READ_ONLY` only warns |

**Worth it when** losing the live view during an exercise has a real cost. Start with the cold standby: a prepared
machine, a scheduled full database dump, a copy of the logs, and a written and rehearsed procedure. Everything since the
last copy is lost. The deploy makes a dump only before a migration or with `--backup`, so a scheduled one would be new.

## 5. If a balancer is ever needed: which one

| Product | Fits | Watch out |
|---|---|---|
| nginx (open source) | Scenario B; HTTP, WebSocket, and TCP/UDP with the stream module | Only passive health checks. Cookie stickiness only since 1.29.6 (March 2026). The older `ip_hash` uses the first three octets, so a whole /24 LAN lands on one backend |
| HAProxy | Scenario D; active health checks and cookie stickiness | No UDP |
| Caddy | Scenario B or D; active checks and cookie stickiness | By default closes WebSockets when its configuration is reloaded |
| Traefik | Scenario D; active checks and a sticky cookie | WebSocket behaviour not checked here |

There is no actuator in the application. `GET /login` is public and can serve as an HTTP health probe.

## 6. When the answer changes

| Trigger | Go to |
|---|---|
| Access from outside the trusted LAN, or certificate rotation without a rebuild | B |
| The printed deploy gap is longer than users accept, and deploys cannot be moved to a quiet time | C |
| CPU or heap stays saturated after scenario A and the cheaper levers | D |
| An outage of the server during an exercise is not acceptable | E |

## 7. What to measure first

No code change is needed:

- **Connections:** the highest `Session count: N` in `log.log`. It counts connections, and one page holds one to three.
- **Slow clients:** `is too slow, dropping its oldest messages` and `Error sending message to client` in `log.log`.
  Closed tabs cause the `Error sending` line too.
- **Deploy gap:** `healthy after Ns of downtime` in `DIR/deploy-logs/`. The 15–35 s in the plan is an estimate.
- **Memory and CPU:** `docker stats serial-ports-server` during an exercise and during two parallel 24-hour `/tracks`
  queries. At one frame per second from six ships, one such query is up to 518,400 points held in a 512 MB heap.

## 8. Questions for the owner

| # | Question | Assumed here |
|---|---|---|
| 1 | What prompted this: load, outages, deploy gaps or security? | General interest; no known incident |
| 2 | How many people watch `/chart` at the same time? | A small group on one LAN |
| 3 | Is the server reachable from outside the LAN? | No |
| 4 | What does an hour without the application cost during an exercise? | An inconvenience, not a safety matter |
| 5 | Is a spare machine with serial ports available? | Unknown |

If the answer to 3 is "yes", B becomes sensible. If the cost in 4 is high, E does.

## 9. How this was checked

- Five readers went through the code and the official documentation. Two more then argued the opposite sides: one for a
  balancer, one trying to disprove every blocker. Blockers that turned out to be a matter of configuration are listed so in §2.
- **Run:** only the slow-client checks in §3, before and after the fix.
- **Not run:** a proxy, a second instance, two processes on one serial port, two writers on one log, any failover, any
  load test. Those statements come from reading code and documentation.

Sources: [nginx WebSocket](https://nginx.org/en/docs/http/websocket.html),
[nginx proxy module](https://nginx.org/en/docs/http/ngx_http_proxy_module.html),
[nginx upstream module](https://nginx.org/en/docs/http/ngx_http_upstream_module.html),
[nginx changes](https://nginx.org/en/CHANGES),
[HAProxy 3.2](https://docs.haproxy.org/3.2/intro.html),
[Caddy reverse_proxy](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy),
[Traefik services](https://doc.traefik.io/traefik/reference/routing-configuration/http/load-balancing/service/),
[Spring Session registry](https://docs.spring.io/spring-session/reference/api/java/org/springframework/session/security/SpringSessionBackedSessionRegistry.html),
[Spring Boot behind a proxy](https://docs.spring.io/spring-boot/4.1/how-to/webserver.html),
[Galera quorum](https://mariadb.com/docs/galera-cluster/high-availability/understanding-quorum-monitoring-and-recovery),
[keepalived](https://github.com/acassen/keepalived).
