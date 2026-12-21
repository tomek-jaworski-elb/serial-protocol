# Plan: NMEA / AIS output for chart programs

Status: implemented 2026-12-17. Research and reasons: [`nmea-output-research.md`](nmea-output-research.md). Still to do: Task 8, the check with the chart programs.

## Summary

The application listens on six TCP ports, one per ship, and sends every valid frame as NMEA 0183 and AIS. OpenCPN, qtVlm
or SEAiq Pilot connected to a port shows that ship as its own and the other five as AIS targets on the ENC chart. No new
library, no database change, no page change.

The code and the documentation texts are in the repository and no longer copied here. How they were tested:
[What was already checked](#what-was-already-checked).

## User Story

As a pilot training on lake Silm,
I want my PPU program to receive the model I steer as a normal ship's signal,
so that I can use the same program and the same habits as on a real ship.

## Problem → Solution

Positions are visible only on `/chart`, in a private format and in lake metres → every ship is also a standard
NMEA 0183 / AIS source in WGS84 that a chart program connects to by address and port.

## Metadata

- **Complexity**: Medium
- **Source PRD**: N/A
- **PRD Phase**: N/A
- **Estimated Files**: 8 new, 15 changed (6 of them documentation)

### Owner decisions (2026-12-17)

| # | Question | Decision |
|---|---|---|
| D1 | Speed | A setting. Default: the model's real speed. Switch: full-scale knots as on `/chart` |
| D2 | Own ship | One TCP port per ship, by default 10111 (Warta) to 10116 (Lady Marie); since 2026-12-17 each can be changed with its own variable, `NMEA_OUTPUT_PORT_WARTA` and so on |
| D3 | Heading | As `/chart`: reported heading + 9 - 11.85 |
| D4 | Enabled? | **On by default**, `NMEA_OUTPUT_ENABLED=true`; `false` turns it off |
| D5 | Hull sizes | `length` and `width` in `ship-hulls.yml` are the real sizes of the models in metres |
| D6 | Simulator | **Not changed.** Speed and course are tested only on the recording of 2024-05-27 |
| D7 | SEAiq Pilot | No device yet, so its support stays unconfirmed |
| D8 | Who is connected? | Every connection and every end of one is logged on the console and in a file of its own, `logs/nmea.log`, with all that is known about the device |

The owner asked for D8 on "the UDP port (NMEA)". The NMEA output uses **TCP**. That is what makes D8 possible: UDP has no
connections, so nobody could tell when a device joined or left.

---

## UX Design

### Before
```
ships ──RS-232/UDP──> application ──WebSocket──> /chart in a browser (lake metres, own format)
                                                 OpenCPN, qtVlm, SEAiq: nothing to connect to
```

### After
```
ships ──RS-232/UDP──> application ──WebSocket──> /chart (unchanged)
                          │
                          ├─ TCP :10111 ──> Warta is the own ship,     five AIS targets
                          ├─ TCP :10112 ──> Blue Lady is the own ship, five AIS targets
                          └─ ...  :10116 ──> Lady Marie is the own ship, five AIS targets
```

### Interaction Changes

| Touchpoint | Before | After | Notes |
|---|---|---|---|
| Chart program | - | New network connection: TCP, server address, the port of the own ship | 10111-10116 by default |
| Web pages | - | No change | |
| `.env` on the server | - | `NMEA_OUTPUT_ENABLED`, `NMEA_OUTPUT_FULL_SCALE_SPEED`, `NMEA_OUTPUT_PORT_<SHIP>` | All optional |
| `logs/nmea.log` | - | New file | See "What is logged about a device" |
| Speed shown | Full-scale knots on `/chart` | Model knots in the PPU (11 kn becomes 2.2 kn) | D1; tell the crew |

### What a client receives

| When | On the ship's own port | On the other five ports |
|---|---|---|
| Every valid frame of a ship | `RMC`, `HDT`, `VDO` message 1, in this order | `VDM` message 1 |
| With the first frame and then at most every 30 s | also `VDO` message 5 | also `VDM` message 5 |
| Ship is silent | nothing | nothing |
| Position more than 10 km from the origin of the lake grid | nothing | nothing |

A program that connects later gets the names and hull sizes within 30 s. Nothing is sent on connection; this is simpler than the
"on connection, then every 60 s" of the first research draft and gives a similar result.

### What is logged about a device

Real lines from the container test (addresses are those of test containers):

```
17-12-2026 12:39:35.659 INFO  - NMEA client #2 connected: 172.20.0.4:59520 on port 10111 (Warta), 1 connected to this port
17-12-2026 12:39:35.666 INFO  - NMEA client #2 is called nmea-busy.nmeaplancheck_default
17-12-2026 12:41:44.348 INFO  - NMEA client #2 disconnected after 0:02:08, it does not take the data, 64 messages are waiting: 172.20.0.4:59520 on port 10111 (Warta) (nmea-busy.nmeaplancheck_default), sent 425 sentences (20210 bytes), received 0 bytes
```

| Information | Where it comes from | Limits |
|---|---|---|
| Number of the connection | counter since the start | starts at 1 after a restart |
| Time of connection, of the end, duration | server clock | |
| IP address and port of the device | TCP | Programs on the Docker host itself appear as the Docker gateway, e.g. `172.20.0.1` |
| Ship chosen | port the device connected to | |
| How many are connected to this port | list of clients | |
| Name of the device | reverse DNS of the local network | Only when the network has such names; a separate line, because the answer can take seconds. A hint, not a proof |
| Sentences and bytes sent | counted at the socket | Handed to the operating system, not confirmed by the device |
| Bytes received and the first text | what the program sends, e.g. `$ECRMB` from a chart program | Not used otherwise; 82 characters, printable only, so nobody can forge log lines |
| Reason of the end | see below | |

**Not available from TCP:** name and version of the program, type of the device, user, MAC address. A login would be needed for that.

| Reason in the log | Meaning | Logged after |
|---|---|---|
| `closed by the program` | Connection switched off, or the program was closed | at once |
| `the connection broke (...)` | Device crashed, or left the network while no ship was sending | at once, or 59 s measured |
| `it does not take the data, 64 messages are waiting` | Program hangs, or the device left the network while ships were sending | 85 s measured with one ship sending |
| `the application stops` | Restart or deploy | at once |

A refused connection (more than 16 on a port), a port that cannot be opened and the start of every port go to the same file.

---

## Mandatory Reading

| Priority | File | Lines | Why |
|---|---|---|---|
| P0 | `src/main/java/com/jaworski/serialprotocol/service/ingest/FrameIngestService.java` | 16-60 | The only hook; order and error handling are deliberate |
| P0 | `src/main/java/com/jaworski/serialprotocol/udp/server/UdpServer.java` | 22-128 | Lifecycle pattern of a socket server |
| P0 | `src/main/java/com/jaworski/serialprotocol/service/enc/EncChart.java` | 44-48, 207-222 | Where the constants go; `toLake`, whose inverse is needed |
| P1 | `src/main/java/com/jaworski/serialprotocol/configuration/ShipHullProperties.java` | 22-60 | Hull sizes; every ship of `Models` is guaranteed |
| P1 | `src/main/java/com/jaworski/serialprotocol/dto/Models.java` | 11-37 | Ids and names; `Kołobrzeg` is not ASCII |
| P1 | `src/main/resources/ship-hulls.yml` | 1-24 | Meaning and sign of `shift` |
| P1 | `src/main/resources/logback-spring.xml` | 32-57 | A package or class with a log file of its own |
| P2 | `src/main/java/com/jaworski/serialprotocol/configuration/TracksProperties.java` | 21-28 | Properties as a validated record |
| P2 | `docs/nmea-output-research.md` | sections 4, 5, 8 | Every field and where it comes from |

## External Documentation

| Topic | Source | Key Takeaway |
|---|---|---|
| NMEA 0183 sentences | [gpsd, NMEA Revealed](https://gpsd.gitlab.io/gpsd/NMEA.html) (secondary, the standard is paid) | XOR checksum, CR LF, 82 characters at most |
| AIS bits | [gpsd, AIVDM](https://gpsd.gitlab.io/gpsd/AIVDM.html), ITU-R M.1371 | Layout of messages 1 and 5, 6-bit armouring |
| OpenCPN input | its source, commit `759a6c5` | `RMC` mode `S` is rejected, so mode `A` is sent; own ship `VDO` only with talker `AI`; empty course is accepted; it reconnects by itself after about 6 s; the purpose of a chart is read from the third letter of its file name (`s57chart.cpp:2542`) |

No library is added, so no version had to be checked.

---

## Patterns to Mirror

### NAMING_CONVENTION, properties
```java
// SOURCE: src/main/java/com/jaworski/serialprotocol/configuration/TracksProperties.java:21-27
@ConfigurationProperties(prefix = "tracks")
@Validated
public record TracksProperties(
        ZoneId logZone,
        @DefaultValue("Europe/Warsaw") ZoneId displayZone,
        @DefaultValue("10") @Min(1) @Max(600) int gapSeconds,
        @DefaultValue("2") @Min(1) int maxConcurrentQueries) {
```

### SERVICE_PATTERN, a socket server with a lifecycle
```java
// SOURCE: src/main/java/com/jaworski/serialprotocol/udp/server/UdpServer.java:22-25, 50-56
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(prefix = "udp.server", name = "enabled", havingValue = true, matchIfMissing = false)
public class UdpServer implements SmartLifecycle {
    ...
            running = true;

            serverThread = Thread.ofVirtual()
                    .name("udp-server-main")
                    .start(this::receiveLoop);

            LOG.info("UDP server started on :{}", props.getPort());
```
**Two deliberate differences.** (1) No `@ConditionalOnBooleanProperty`: `FrameIngestService` needs the bean, so it always exists
and `isAutoStartup()` returns `props.enabled()`; a stopped output ignores `publish`. (2) A port in use is logged, not
thrown: the output is on by default and must not stop the application.

### ERROR_HANDLING
```java
// SOURCE: src/main/java/com/jaworski/serialprotocol/service/ingest/FrameIngestService.java:51-58
            webSocketPublisher.publishForAllClients(jsonMapperService.toJsonString(dto), SessionType.JSON);
        } catch (IllegalArgumentException e) {
            LOG.warn("Failed to translate message from {}: {}", origin, e.getMessage());
        } catch (JacksonException e) {
            LOG.error("Failed to serialize message from {}: {}", origin, raw, e);
        } catch (RuntimeException e) {
            LOG.error("Failed to process message from {}: {}", origin, raw, e);
        }
```

### LOGGING_PATTERN
```java
// SOURCE: src/main/java/com/jaworski/serialprotocol/udp/server/UdpServer.java:28, 90-92
    private static final Logger LOG = LoggerFactory.getLogger(UdpServer.class);
            } catch (IOException e) {
                if (running) LOG.error("Receive error: {}", e.getMessage());
            }
```

```xml
<!-- SOURCE: src/main/resources/logback-spring.xml:54-56 -->
    <logger name="com.jaworski.serialprotocol.service.utils.MessageTranslator" additivity="false" level="info">
        <appender-ref ref="SAVE-TRANSMISSION-FILE"/>
    </logger>
```
**Deliberate difference:** the logger of the NMEA package has no `additivity="false"`, so its lines also reach the console and `log.log` (D8).

### REPOSITORY_PATTERN
Not applicable: nothing is stored.

### TEST_STRUCTURE
```java
// SOURCE: src/test/java/com/jaworski/serialprotocol/service/enc/EncChartTest.java:42-47
    @Test
    void theShipsAndTheChartShareOneCoordinateSystem() {
        // SBM and FPSO: position in the ENC file, then in lake metres in chart-script.js (east, north)
        assertThat(EncChart.toLake(new double[]{19.5092385, 53.6077478}, 2)).containsExactly(new double[]{77.07, -97.25}, within(0.2));
```

---

## Files to Change

| File | Action | Justification |
|---|---|---|
| `src/main/java/com/jaworski/serialprotocol/nmea/NmeaSentences.java` | CREATE | Text of the sentences, no state |
| `src/main/java/com/jaworski/serialprotocol/nmea/ShipTrack.java` | CREATE | Course and rate of turn from the last seconds |
| `src/main/java/com/jaworski/serialprotocol/nmea/NmeaOutput.java` | CREATE | Ports, conversion of a frame |
| `src/main/java/com/jaworski/serialprotocol/nmea/NmeaClient.java` | CREATE | One connection: queue, threads, log of its start and end |
| `src/main/java/com/jaworski/serialprotocol/nmea/NmeaOutputProperties.java` | CREATE | Settings |
| `src/test/java/com/jaworski/serialprotocol/nmea/` `NmeaSentencesTest`, `ShipTrackTest`, `NmeaOutputTest` | CREATE | Tests |
| `service/enc/EncChart.java` + `EncChartTest.java` | UPDATE | `toWgs84` beside `toLake`, shared constants, round trip |
| `service/ingest/FrameIngestService.java` + `FrameIngestServiceTest.java` | UPDATE | The hook and its tests |
| `service/tracks/IngestDuringTrackQueryTest.java` | UPDATE | Calls the changed constructor |
| `SerialProtocolApplication.java` | UPDATE | Registers the properties |
| `src/main/resources/application.properties` | UPDATE | Settings, on by default |
| `src/main/resources/logback-spring.xml` | UPDATE | `logs/nmea.log` |
| `docker-compose.yml` | UPDATE | Publishes the ports, passes the variables |
| `README.md`, `deploy/README.md` | UPDATE | Operator instructions |
| `.claude/rules/ingest-pipeline.md`, `.claude/rules/deploy.md`, `CLAUDE.md` | UPDATE | Guidance for later changes |
| `docs/nmea-output-research.md` | UPDATE | Status line, results of Task 8 |

## NOT Building

- Any change in `simulator/` (D6).
- `GGA`, `GLL`, `VTG`, `ZDA`, `DTM`, `ROT`, `RSA`, `RPM`; UDP, serial output, IEC 61162-450, NMEA 2000. Add one when a program proves to need it.
- Rudder and engine: their bytes look wrongly decoded today (research 5.6).
- A heading correction or an antenna position per ship.
- A login, an address filter, or a web page with the connected programs; the log is the only place (D8).
- A log of UDP senders on port 2222: that is the input of frames, and `log.log` already names the sender of every one.

---

## Step-by-Step Tasks

Work on a branch from `master`, for example `nmea-output`. Commit only when the owner asks.

### Task 1: lake metres back to WGS84
- **ACTION**: Change `EncChart.java`, extend `EncChartTest.java`.
- **IMPLEMENT**: `EncChart.toWgs84` and the named constants.
- **MIRROR**: TEST_STRUCTURE.
- **IMPORTS**: none.
- **GOTCHA**: `toWgs84(east, north)` takes east first and returns longitude first, as `toLake` does. `toLake` must give the same numbers as before.
- **VALIDATE**: `.\mvnw.cmd -Dtest=EncChartTest test`

### Task 2: course and rate of turn
- **ACTION**: Create `ShipTrack.java` and `ShipTrackTest.java`.
- **IMPLEMENT**: Course over at least 3 s, turn over at least 5 s, nothing below 0.05 m/s (0.1 kn), memory 10 s.
- **MIRROR**: package-private final class; no Spring.
- **IMPORTS**: JDK only.
- **GOTCHA**: The result is a course in the lake grid; `NmeaOutput` subtracts 11.85. The class is not thread-safe on purpose, `publish` is synchronized.
- **VALIDATE**: `.\mvnw.cmd -Dtest=ShipTrackTest test`: 4 tests pass.

### Task 3: sentences
- **ACTION**: Create `NmeaSentences.java`. Its test comes in Task 4, because it also uses `NmeaOutput.aisName`.
- **IMPLEMENT**: `RMC`, `HDT`, AIS messages 1 and 5 with their checksums.
- **MIRROR**: as Task 2, static methods.
- **IMPORTS**: JDK only.
- **GOTCHA**: Always `Locale.ROOT`: a Polish JVM prints `2,25` and breaks the sentence. Round before splitting degrees and minutes. Unknown course is empty in `RMC` and 3600 in AIS; unknown turn is -128.
- **VALIDATE**: `.\mvnw.cmd compile`: BUILD SUCCESS.

### Task 4: the output and its log
- **ACTION**: Create `NmeaOutputProperties.java`, `NmeaClient.java`, `NmeaOutput.java`, `NmeaSentencesTest.java`, `NmeaOutputTest.java`; register the properties in `SerialProtocolApplication.java`; add the file to `logback-spring.xml`.
- **IMPLEMENT**: One port per ship, at most 16 programs on each; see "What a client receives" and "What is logged about a device".
- **MIRROR**: SERVICE_PATTERN with its two differences, NAMING_CONVENTION, LOGGING_PATTERN.
- **IMPORTS**: in the listings. `Clock` is the bean of `AppConfiguration.clock()`.
- **GOTCHA**:
  - `positionX` is **north**, `positionY` is **east**.
  - UDP frames arrive on parallel threads, hence `synchronized publish`. It only fills queues and never writes to a socket.
  - A connection ends for several reasons at once (the writer and the reader both fail). `NmeaClient.end` takes the first one and logs once.
  - Without the small send buffer and keep-alive, Linux notices a device that left the Wi-Fi only after about 15 minutes.
  - The name of the package is plain text in `logback-spring.xml`; a test fails when the two differ.
  - Tests use `logback-test.xml`, so the file itself appears only in a real start.
  - `ł` has no Unicode decomposition, so `Normalizer` does not help; `aisName` replaces it.
- **VALIDATE**: `.\mvnw.cmd "-Dtest=Nmea*Test,ShipTrackTest" test`: 23 tests pass.

### Task 5: hook into the ingest
- **ACTION**: Change `FrameIngestService.java`, `FrameIngestServiceTest.java`, `IngestDuringTrackQueryTest.java`.
- **IMPLEMENT**: `nmeaOutput.publish(dto)` after the publication on `/json`.
- **MIRROR**: ERROR_HANDLING; the existing `catch` covers the new call.
- **IMPORTS**: `com.jaworski.serialprotocol.nmea.NmeaOutput`.
- **GOTCHA**: Never before the `isCRCValid` gate. Do not touch the log strings: `/tracks` and the simulator parse them.
- **VALIDATE**: `.\mvnw.cmd "-Dtest=FrameIngestServiceTest,IngestDuringTrackQueryTest" test`

### Task 6: settings and Docker
- **ACTION**: Change `application.properties` and `docker-compose.yml`.
- **IMPLEMENT**: `nmea.output.*`, its variables and the ports 10111-10116.
- **MIRROR**: `udp.server.*` at `application.properties:134-136`; `${NAME:-default}` at `docker-compose.yml:27-29`.
- **IMPORTS**: none.
- **GOTCHA**: `src/test/resources/application.properties` replaces the main file in tests and stays unchanged, so the output is off there (`@DefaultValue("false")`). `docker-compose.ci.yml` needs nothing: the ports open inside the container and are not published. Keep the YAML indentation of 12 spaces.
- **VALIDATE**: `docker compose config` (in WSL) shows six published ports and the `NMEA_OUTPUT_*` variables.

### Task 7: documentation
- **ACTION**: Change the documentation files listed above.
- **IMPLEMENT**: `README.md`, `deploy/README.md`, `.claude/rules/deploy.md`, `.claude/rules/ingest-pipeline.md`, `CLAUDE.md`.
- **MIRROR**: the neighbouring entries.
- **GOTCHA**: The repository is public: no addresses of the server, no names of people.
- **VALIDATE**: Read once; the links work. `AGENTS.md` gets the same edit as the mirrored invariants line of `CLAUDE.md` ("Ship ids live in five places").

### Task 8: check with real programs
- **ACTION**: The manual validation below, steps M1-M14. The implementer does M1-M4 and M12-M13; the owner starts the desktop programs (M5-M11) and checks on the station (M14).
- **IMPLEMENT**: Write each result (program, version, passed or what was seen) into section 12 of the research document.
- **MIRROR**: n/a.
- **GOTCHA**: When a program shows nothing, look at its raw NMEA window first, then at `logs/nmea.log`: no "connected" line means network or firewall, not the format. When it rejects a sentence, stop and report which one; do not add sentences on a guess.
- **VALIDATE**: M1-M10, M12 and M13 pass. M11 and M14 may wait for a device and for the station; the change can be merged before them.

---

## Testing Strategy

### Unit Tests

| Test | Input | Expected Output | Edge Case? |
|---|---|---|---|
| `NmeaSentencesTest.aShipUnderWay` | Real frame of Warta | The four sentences made by an independent encoder | |
| `...courseAndTurnAreLeftOutWhenUnknown` | Ship at rest | Empty course, AIS codes 3600 and -128 | Yes |
| `...roundingCarriesIntoTheNextDegreeAndPastNorth` | 53.99999999°, 359.97° | `5400.00000`, `0.0` | Yes |
| `...nameAndHullGoOutInTwoSentences` | Warta, Kołobrzeg | Two sentences each, 82 characters at most | |
| `...everyShipNameFitsAisText` | All `Models` | Capital ASCII letters, 20 at most | A future ship |
| `ShipTrackTest` (4) | Turn through north, one frame, silence, ship at rest, clock set back | Right value or unknown | Yes |
| `NmeaOutputTest` (14) | Real sockets on 19111-19116 | Own ship and targets, hull with `shift`, speed setting, busy port, unknown ship | Yes |
| of these, for the log (D8) | Program connects, leaves, hangs; the application stops | One "connected" and one "disconnected" line with address, ship, counters and reason; a forged line stays inside one line; `logback-spring.xml` names the package | Yes |
| `EncChartTest.lakeMetresConvertBackToTheirPosition` | Buoy SBM | The same position within 2e-7° | |
| `FrameIngestServiceTest` (2 extended) | Valid frame, bad checksum | Published, not published | |

### Edge Cases Checklist
- [x] Empty input: a fragment never reaches the output (`FrameIngestServiceTest`)
- [x] Maximum size input: queue and number of clients are bounded
- [x] Invalid types: unknown ship id
- [x] Concurrent access: `publish` is synchronized; clients are concurrent sets
- [x] Network failure: program that stops reading, program that disappears
- [x] Permission denied: port in use

---

## Validation Commands

### Static Analysis
No lint plugin is configured. The compiler is the check:
```
.\mvnw.cmd clean test-compile
```
EXPECT: BUILD SUCCESS

### Unit Tests
```
.\mvnw.cmd "-Dtest=Nmea*Test,ShipTrackTest,EncChartTest,FrameIngestServiceTest,IngestDuringTrackQueryTest" test
```
EXPECT: 45 tests, one skipped (it needs the real chart file)

### Full Test Suite
```
.\mvnw.cmd clean test
```
EXPECT: no failure; 1353 tests and 5 skipped without Docker on commit `7aad135` plus this change

### Database Validation
Not applicable.

### Browser Validation
No page changes. Open `/chart` once and see that the ships still move.

### Manual Validation

- [x] **M1** Make a copy of the recording that the simulator can read. The log of May 2024 uses an older wording (PowerShell; change the target folder as you like):
  ```powershell
  (Get-Content 'docs\docs\LGX95Z~8\log.log' | Select-String '27-05-2024 09:4[23]:').Line `
      -replace 'Received the following delimited message', 'Received delimited message' | Set-Content $env:TEMP\warta-run.log
  ```
- [x] **M2** Start the application (`.\mvnw.cmd spring-boot:run`, it needs the local MariaDB). The log shows six lines `NMEA output for ... started on :1011n`.
- [x] **M3** Feed it, in a second window: `.\run-sim.bat replay --from $env:TEMP\warta-run.log --original-timing --loop`
- [x] **M4** `logs\nmea.log` exists and has the same six lines. `/chart` still moves.
- [x] **M5** OpenCPN, chart: unpack the ENC archive and add its folder with the **original file name** (`XX6ILAWA.000`). Do not use our copy `chart.000`: OpenCPN reads the purpose of a chart from the file name.
- [x] **M6** OpenCPN, connection: Options → Connections → Network, TCP, `localhost`, port 10111, input only.
- [x] **M7** Warta lies where `/chart` shows her, sails at about 2.2 kn during her run and the hull points along the track. Ignore the jump at every loop of the recording.
- [x] **M8** Blue Lady and Dorchester Lady are AIS targets with names within 30 s. The recording has only these three ships.
- [x] **M9** Stop the simulator: OpenCPN drops the own ship after about 10 s. AIS targets stay for minutes; that is its default.
- [ ] **M10** qtVlm: a TCP client connection to the same address and port, then M7-M9 again. Its raw-data window marks rejected sentences.
- [ ] **M11** SEAiq Pilot, when a device is available: Host, port 10111, TCP. First as it is; if the own ship is missing, report it (the next experiments are in the research, section 10, test plan point 6).
- [x] **M12** D8: switch the connection off in the program. `logs\nmea.log` and the console show one "connected" and one "disconnected ... closed by the program" line with the address and the counters.
- [x] **M13** (checked in the container on 2026-12-17 with `NMEA_OUTPUT_ENABLED=false`, not with these Windows commands: see What was already checked) Start once with `$env:NMEA_OUTPUT_ENABLED='false'`: no `NMEA output for` line, and `Test-NetConnection localhost -Port 10111` fails.
- [ ] **M14** On the station with the real ships: all six ports, the same places as on `/chart`, a connection from another computer. `nmea.log` shows the address of that computer; if every device has the same address, Docker hides it on that machine.

Do **not** judge speed or course with `simulator generate`: it moves ships 4.9 times too fast and about 9° off their heading (D6).

---

## Acceptance Criteria

| # | Criterion | Proved by |
|---|---|---|
| A1 | All tasks done, the full test suite passes | Validation Commands |
| A2 | OpenCPN and qtVlm show the own ship and the targets on the ENC | M5-M10 |
| A3 | Every connection and its end are on the console and in `logs/nmea.log` | `NmeaOutputTest`, M12 |
| A4 | `NMEA_OUTPUT_ENABLED=false` opens no port | M13 |
| A5 | A program that hangs does not delay `/chart` | `NmeaOutputTest.aProgramThatNeverReadsIsDisconnectedAndTheNextOneIsServed` |
| A6 | Documentation as in Task 7 | Read once |

## Completion Checklist
- [ ] Code follows the patterns above
- [ ] Log strings "Translated message" and "Received delimited message" unchanged
- [ ] Documentation updated
- [ ] No additions beyond this plan

## Risks

| # | Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | On by default without a login: anybody who reaches the server reads the positions | Medium | Low, `/chart` shows the same | Do not forward the ports on the router. A port published by Docker can bypass a host firewall such as ufw, so test from outside: `nc -vz <server> 10111` must fail. If the server is public, set `NMEA_OUTPUT_ENABLED=false`. `nmea.log` shows who was there |
| R2 | A port of 10111-10116 is taken on the server: Docker does not start the container, the deploy rolls back to the previous version and compose file by itself | Low | Medium, some downtime | Check before the first deploy: `ss -Hltn 'sport >= :10111 and sport <= :10116'` |
| R3 | qtVlm or SEAiq needs something its manual does not say | Medium | Medium | Task 8 before any polishing; add one sentence if needed |
| R4 | The crew is confused by 2 kn instead of 11 kn | Medium | Low | D1 and the setting |
| R5 | Heading off by up to 4° (research 5.3) | High | Low | Known and accepted, same as `/chart` |
| R6 | Simulated frames look real in the PPU (a simulation mark is rejected by OpenCPN) | Low | Medium | Do not run the simulator during training |
| R7 | The signal reaches a public AIS network | Low | High | Do not forward these ports to AIS sharing services; the MMSIs are invented |
| R9 | `nmea.log` holds addresses and names of devices | High | Low | Kept 12 months and 50 MB at most, only on the server, like the access log |
| R8 | Windows asks about the firewall at the first local start | Medium | Low | Allow on the private network or turn the output off |

### Going back
Turn the output off with `NMEA_OUTPUT_ENABLED=false` (`deploy/README.md`). The ships, `/chart` and `/tracks` do not depend on it. A
`--rollback` to an older image works too: the database did not change and the extra published ports lead nowhere.

## Notes

### Open points, none blocks the implementation

| # | Point | Until it is known |
|---|---|---|
| O1 | Is the server reachable from the internet, and do PPU devices reach it? | R1; check before the first deploy |
| O2 | Where is the GPS antenna on each model? | Middle of the hull as `/chart` draws it, `shift` included (owner, 2026-12-21) |
| O3 | Is Lady Marie's `gpsQuality` of about 1.5 in metres? | Treated as metres; only the AIS accuracy bit depends on it |
| O4 | SEAiq Pilot | Unconfirmed (D7) |

### What was already checked

On a copy of commit `7aad135` with the first version of the code (2026-12-17):

- Full suite on Windows: 1348 tests, 0 failures, 5 skipped (Docker and the real chart file). The new and changed test classes except
  `IngestDuringTrackQueryTest` also ran three times on Linux, where CI runs.
- End to end, twice: the simulator replayed the recording over UDP, a client read port 10111; once with H2, once in a read-only container
  with MariaDB 11.8 and the ports published by Docker.
  Independent decoders (`pynmea2` 1.19.0, `pyais` 3.3.1) accepted the sentences. The longest has 82 characters.
- Speed and course sent agree with the movement of the sent positions (10 s legs of Warta): 2.11 / 2.17 / 2.20 / 2.23 kn from
  positions against 2.11 / 2.17 / 2.20 / 2.22 sent; course 81.1 / 80.2 / 82.4 / 82.6 against 79.7 / 80.8 / 83.3 / 81.6.
- Log of connections in that container: `nmea.log`, console and `log.log` had the same lines; a device cut off from the network was
  logged after 59 s (no ship sending) and 85 s (ships sending).
- `NMEA_OUTPUT_ENABLED=false` in the container: healthy, no port open.
- `docker compose config` of the changed `docker-compose.yml`: six ports, both variables, also with `false`.
- After the code review (2026-12-17): positions far from the lake are dropped, a lasting accept error no longer floods the log, and five
  tests were added (course, turn, the 30 s rule, 16 programs, the setting, a restart). Full suite on Windows: 1353 tests, 0 failures, 5 skipped.

- OpenCPN 5.14.2 on Windows with the ENC chart, by the owner (2026-12-17, M5-M9 and M12). The positions of two ships measured on
  screenshots agree with `/chart` and the recorded track within 1 m. OpenCPN logged 2.16 kn and course 79.4 for Warta, listed both
  targets with name and MMSI, and its bearings and ranges agree with ours within 1 degree and 0.01 NM. Without data the own ship turned
  grey. One connection lasted 32 minutes and its end was logged.
- One port per ship (2026-12-17), in a read-only container: Warta moved to 10211 was published and sent data, 10111 was closed; Warta on
  the port of Blue Lady stopped the start-up and the log named the port. Full suite on Windows: 1365 tests, 0 failures, 5 skipped.

Not checked: qtVlm (M10), SEAiq Pilot (M11), a connection from another computer, a deploy to the server, the real ships (M14), a taken port on the server (R2 is read from `deploy-remote.sh`).

### First start of OpenCPN

Its setup wizard tries five ports on every address in the ARP table of Windows. In a large network that takes hours, looks like a port
scan, and cannot be cancelled. It also never finds our ports. The wizard starts only when `C:\ProgramData\opencpn\opencpn.ini` is missing,
so leave the network (VPN, Wi-Fi) before the first start and add the connection by hand afterwards.

### Size of AIS units

AIS holds hull sizes in whole metres and speed in 0.1 kn. Warta (12.21 x 2 m) becomes 12 x 2 m. `RMC` carries 0.01 kn and about
2 cm of position, so the own ship is more precise than the targets.
