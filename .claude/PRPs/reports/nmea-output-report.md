# Implementation Report: NMEA / AIS output

Plan: [`docs/nmea-output-plan.md`](../../../docs/nmea-output-plan.md), branch `nmea-output`, 2026-12-17, not committed.

| Metric | Plan | Actual |
|---|---|---|
| Complexity | Medium | Medium |
| Files | 8 new, 15 changed | the same, plus this report |

| # | Task | Status |
|---|---|---|
| 1-7 | Code, settings, documentation | Done |
| 8 | Check with real programs | Partly: M1-M3, M12 (test client), M13 passed. Open: M4 in a browser, M5-M11, M14 (owner) |

| Level | Result |
|---|---|
| Compiler | Pass (no lint plugin in the project) |
| Tests | 1353, 0 failures, 5 skipped (Docker, real chart file); 24 new |
| Build | `target/serial-protocol-3.1.jar` |
| Integration | JAR in a container with MariaDB: recording replayed over UDP, read on port 10111 from Windows and decoded; `nmea.log` has the connection and its end |

## Deviations
The plan stays in `docs/` instead of moving to `completed/`: README, CLAUDE.md and the rules link to it. The copies of the code and of the texts were removed from the plan. After the code review: range check of the position, accept loop, five tests, documentation.
