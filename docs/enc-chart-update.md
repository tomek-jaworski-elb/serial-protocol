# A new edition of the ENC chart

Follow this when the owner hands over a new S-57 file (`.000`) of the lake. A chart can load without a single error and
still lie in the wrong place, so the work is a **comparison**: the candidate against the current chart and against the map
image, before it replaces anything.

Keep the candidate, its JSON and every picture of it outside the repository (it is public and the chart is not ours to
publish). `config/` is git-ignored, so the installed file is safe there.

Elsewhere: settings, errors and thresholds in [`chart-map-view.md`](chart-map-view.md) § ENC chart; decisions and
measurements in [`enc-map-plan.md`](enc-map-plan.md); servers in [`../deploy/README.md`](../deploy/README.md) § Troubleshooting.

## How a file becomes a map

```
chart.000 --S57Reader--> objects in WGS84 --EncChart.toLake()--> lake metres --GET /enc-chart--> enc-chart.js --getScaledPoints()--> pixels
                                             ships report their position in the same lake metres ----------------^
```

Everything up to the JSON happens once, at start-up. There is no conversion tool and no generated file to commit.

## How it is positioned

The lake metres (east, north) are the coordinate system of the ships' telemetry. Two steps lead to the screen:

1. `EncChart.toLake()`: WGS84 to lake metres. Its constants were computed once from two points known in both systems, SBM
   and FPSO. Two points give a shift, a scale (1.001, so a metre is a metre) and a rotation (11.85 degrees: the lake's
   "north" is not true north).
2. `getScaledPoints()` in `ship-geometry.js`: lake metres to pixels of the map image (2.407 px per metre). It dates from
   the map image and places ships, the image's reference points and the ENC chart alike.

**A new edition needs no new calibration.** The constants tie WGS84 to the telemetry, and neither changes when somebody
redraws the chart. SBM and FPSO are buoys: if one of them moved in the new edition, the buoy moved, and the constants stay.
Changing either step to make a chart fit would move the chart away from the ships.

## Steps

### 1. Load both charts beside each other

Run the app from the sources with the in-memory test database, on a spare port. It touches neither the running stack nor
its data. `JAVA_HOME` must point to a JDK 25.

```
.\mvnw.cmd spring-boot:test-run "-Dspring-boot.run.arguments=--server.port=18081 --udp.server.enabled=false --chart.map.file= --chart.enc.file=<absolute path to the candidate>"
curl -o <work dir>/new.json http://localhost:18081/enc-chart
```

Save the `ENC chart` lines of the log, stop the process that listens on 18081, and do the same with the current
`config/chart.000` to get `old.json`. On Windows, ending `mvnw` can leave its `java` child running.

Done when: you hold two JSON files and two sets of log lines, and the candidate's log says `<n> objects`, not
`is not used`. If it is not used, the same line says why; go to "Stop and ask".

### 2. Compare what is in them

From the two log lines, compare `object classes that are not drawn (code=count)` and look for the warning
`the pages have no drawing for these objects`.

Done when: every class code and every warning that the current chart does not have is on a list, with its S-57 name.

### 3. Measure the position

```
uv run docs/enc-chart-measure.py <work dir>/new.json --old <work dir>/old.json --overlay <work dir>/overlay.png
```

| Check | Passes when | What it tells |
|---|---|---|
| Quays against the map image | every region within 2 m | the position is right; this is the main proof |
| T1, T-2, T-3, HR against the map image | within 3 m | the same, away from the port (the image's symbols can be read to about 1 m) |
| Quays against the previous chart | every region within 2 m | the new edition did not move |
| SBM and FPSO | within 0.5 m | that the two buoys are still there; **nothing about the position**, they are zero by construction |
| Objects added, gone or moved; shoreline | read it | what the edition changed |

The result for the edition of 2026-12: quays 0.0-1.5 m, the four beacons 0.9-1.7 m.

Done when: the script ends with `All checks passed.`, or every `STOP` line is explained by the table in "Stop and ask"; and
you have opened `overlay.png` and seen the magenta quays on the black ones.

### 4. Look at the pages

With the candidate loaded as in step 1, open `http://localhost:18081/chart?points`, whole lake and zoomed into the port.
The markers are the image's reference points; `chart-map-view.md` § Reference points says how far off each one belongs.

Done when: both views show the chart without the red notice, and each marker is as far off as described there.

### 5. Install it

Report steps 2-4 to the owner first and get a yes. Then keep the current file as `config/chart.previous.000`, copy the
candidate to `config/chart.000` and restart. A server needs its own copy of the file: `deploy/README.md`. The way back is the
previous file and a restart.

Done when: the log of the restarted app shows the candidate's object count.

### 6. Bring the repository up to date

`S57ReaderTest` and `EncChartTest` each hold a test with object counts of the real chart. It runs only on request:

```
.\mvnw.cmd "-Dtest=S57ReaderTest,EncChartTest" "-Denc.file=<absolute path>" test
```

A new edition with other counts turns it red. Confirm the new counts with an independent reader, then change the numbers.
GDAL is one; it comes with the Python package `pyogrio` (`uv run --with pyogrio`), and needs
`OGR_S57_OPTIONS=SPLIT_MULTIPOINT=ON,ADD_SOUNDG_DEPTH=ON` to count each sounding, as the test does. Leave out its `DSID` layer.

Done when: that command passes, the result in step 3 names the new edition, and `git status` lists no chart file, JSON or picture.

## Stop and ask the owner

Leave the calibration and the installed chart as they are, and ask with the measured numbers in hand.

| What you see | What it probably means |
|---|---|
| All quay regions off by the same amount and direction | the file is in another datum than it claims, or was shifted on export |
| The shift grows with the distance from the port | the file is rotated or scaled |
| One region off, the others fine | that quay was rebuilt or redrawn; the owner knows which |
| `its coordinates are not WGS84` in the log | another datum, stated openly; ask for a WGS84 export |
| `it is an update file` | only the changes were delivered; ask for the base cell `.000` |
| `it does not cover the lake` | another area or another chart |
| SBM or FPSO gone or moved | the position is still proved by the quays, but the owner should confirm that the buoy changed |
| T1, T-2, T-3 or HR gone or moved, quays fine | a beacon was moved, or only renamed |
| A class or geometry the current chart did not have | it will not be drawn; the owner decides whether it matters (`EncClass` and the tables in `enc-chart.js` would need it) |

## Differences that are not errors

They are in the map image, not in the chart, and the current chart has them too.

- **Leading beacons 4-5 m off** (`nabieznik`, `port nabieznik`), while the quays next to them agree.
- **The far shore 12-40 m off**, worst on the east side and at the southern tip. The image is drawn roughly there;
  OpenStreetMap agrees with the ENC chart.
- **The islet's shoreline about 6 m off**, while its quays agree.

A new edition that *closes* one of these gaps deserves a question as well: it may have been drawn from the image.

## What this does not prove

Depths, names, colours and lights are not measured. The open eastern and southern parts have no quays, so there the only
evidence is the comparison with the previous chart.
