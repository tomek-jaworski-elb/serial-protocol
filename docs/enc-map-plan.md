# ENC chart background (`/chart`, `/tracks`) — implementation plan

> Status: 2026-12-16, all decisions taken (Q1-Q14). All four stages are done on branch `enc-chart`, except the check on a real phone.

Primary goal: an operator puts an S-57 ENC file of the lake on the server, restarts the application, and both
`/chart` and `/tracks` show that chart, sharp at every zoom, with ships in the right place.

## 1. Owner decisions

| # | Topic | Decision |
|---|---|---|
| Q1 | Form | Vector drawing in the browser, not a pre-rendered raster. |
| Q2 | Who updates the chart | The operator, on the server; the application reads the `.000` file itself. |
| Q3 | No ENC file configured | The current map stays (since Q14 this means a blank setting). The ENC file is not published in this (public) repository. |
| Q4 | Amount of detail | Appears with the zoom, no switch. Driven by the chart's own `SCAMIN`, coefficient 0.5. |
| Q5 | Thresholds | In a configuration file: one general value plus optional values per group. |
| Q6 | PDF print | Detail is chosen from the size of the printed area, not from the screen zoom. |
| Q7 | Unreadable ENC file | The application starts with the current map, shows a red notice on both pages and logs the reason. |
| Q8 | Access | Same as today: `/chart` is public, so the chart data is too. |
| Q9 | Marks in print | Buoys and beacons are always printed, also on a whole-lake page; lights, names and soundings follow Q6. |
| Q10 | Small objects | Drawn in addition to the prototype: obstructions (`OBSTRN`), mooring posts (`MORFAC`), the workshop (`BUISGL`), bridge pylons (`PYLONS`). Not drawn: roads (`ROADWY`), the shore reinforcement line (`FORSTC`), top marks (`TOPMAR`). |
| Q11 | Keeping the chart out of Git | `.gitignore` covers `/docs/ENC_*.zip`, `*.000` and `/config/` (done 2026-12-16). |
| Q12 | Permission | The owner confirms that the chart's authors agreed to its use in the application (2026-12-16). Publishing the file itself is not covered, so Q3 and Q11 stand. |
| Q13 | Underwater obstructions | `OBSTRN` belongs to the `marks` group and uses the buoys' threshold (1999) instead of its own `SCAMIN` (499), so the four obstructions appear together with the buoys and are always printed. |
| Q14 | Default (2026-12-17, changes Q3) | The configuration uses the ENC chart: `config/chart.000` unless `CHART_ENC_FILE` says otherwise. A missing file is handled like a bad one (Q7); blank gives the map image. The file itself stays out of the repository. |

Assumptions stated to the owner, to be confirmed with this plan:

1. The file lives in `./config` and is named by `chart.enc.file` (env `CHART_ENC_FILE`); a change needs a restart.
2. Both delivered charts work. The one without depths has no `DEPARE`, so the water gets one colour.
3. `chart.map.file` stays. When it is set, it is the map shown if the ENC file fails.
4. The map area grows so that the whole lake fits. Position calibration and `ANGLE_CORRECTION` do not change.
5. Labels stay horizontal while the chart rotates in follow mode.
6. Colours and symbols follow the approved prototype (simplified, not S-52). Names are shown as written in the file.
7. Automated tests use a small synthetic chart.

## 2. Verified facts

Measured on 2026-12-16 with throwaway scripts outside the repository.

| Fact | Result |
|---|---|
| Format | S-57 ed. 3.1 in ISO 8211, WGS84, coordinate factor 10^7, sounding factor 10. |
| Reading without a library | A standard-library-only reader of about 60 lines matches GDAL 3.12.4 exactly on both files: 2209 of 2209 objects with depths, 515 of 515 without. |
| Volume | 2209 objects, 11 810 vertices; about 86 kB gzipped as plain GeoJSON. |
| Fit to the app's coordinates | From the SBM and FPSO points in `chart-script.js`: scale 1.001. HR, T-2 and T-3 agree within about 2 m, the islet within about 6 m. |
| Moored ships (recording of 2024) | 0.6–2.3 m from the nearest pontoon edge on the ENC. |
| Heading correction | The same ships give 7.5–10.3 degrees against the pontoons, about 9 on average: `ANGLE_CORRECTION = 9` is right. |
| Shoreline against OpenStreetMap (lake Silm, 65 rows per side) | Median distance: ENC 4.4 m east and 4.0 m west; current map 16.3 m east and 5.1 m west. Where the two maps differ on the eastern shore, the ENC is the better one. |
| Extent | The ENC shore spans y from -10 to 4095 map px; today's map space is 0..4000. |
| `SCAMIN` | Filled for every buoy, beacon, light and sounding. Depth areas, shoreline and pontoons have none and are always drawn. |

### How real chart applications do it

Read in source on 2026-12-16: OpenCPN `759a6c5`, Pelorus Nav `ae645c2`, Njord `ac4affd`; and IHO S-52 ed. 6.1.1.

| Behaviour | Where | This plan |
|---|---|---|
| An object disappears when the map scale passes its `SCAMIN`; without `SCAMIN` it is always drawn | OpenCPN `ObjectRenderCheckCat`; Njord `MINZ`; Pelorus `scamin.py` | Same |
| Details can be made to appear earlier than `SCAMIN` says | OpenCPN detail slider (factor 0.2 to 8); Njord zoom x 0.92 | `detail: 0.5` is a factor of 2 |
| Symbols and text keep their size when zooming out | S-52 ed. 6.1.1, PDF page 38 | Text the same; symbols shrink a little |
| Overlapping text is skipped, buoy and light symbols are not | Pelorus `points.ts`; OpenCPN option, off by default | Same |
| Shallower soundings win a collision | Njord `soundg.rs` | Added |
| Underwater dangers are not left to late zooms | Pelorus: obstructions from the same zoom as buoys (z10) | Same (Q13) |
| Base / Standard / All switch | S-52 2.3.3; OpenCPN; Pelorus | Not taken: Q4 says no switch |
| Symbols shrink to half size just before they disappear | OpenCPN only, when the slider is above 0 | Not taken |

## 3. Design

### Position

The server converts WGS84 to the lake metres that ships already use; the browser then calls the existing
`getScaledPoints(north, east)`. Chart and ships share one calibration.

```
east  (positionY) =  64853.775 * (lon - 19.511) +  22880.728 * (lat - 53.607) + 174.188
north (positionX) = -13607.825 * (lon - 19.511) + 109047.664 * (lat - 53.607) - 202.775
```

The linear form is within 0.13 m of the projected one over the whole sheet. The constants belong to the lake's
coordinate system, not to a chart edition, so a new edition needs no new calibration.

### Server

| Part | Responsibility |
|---|---|
| `S57Reader` (package `service/enc`) | ISO 8211 records, vector and feature records, geometry assembly. Bounded: file size 10 MB, 1 000 000 positions; every offset checked, and fewer records than the file itself states is a failure. Base cell only. |
| `EncChart` (bean) | Reads the file once at start-up. On any failure keeps the reason and logs an ERROR with the path; never stops the start-up. A file whose objects do not cover the lake is a failure too. |
| `GET /enc-chart` | The chart as compact JSON with ETag; 404 when there is none. Served from memory, so replacing the file while running changes nothing until a restart. |
| Model attributes in `MapController` and `TracksController` | `encChart` (there is a chart to draw) and `encChartFailed`, next to `mapImageUrl`. The thresholds are not among them: the server divides every `SCAMIN` itself and `/enc-chart` carries the resulting limit per object (`max`, and `nameMax` for its name). |

### Thresholds

Defaults are in the jar (`enc-chart.yml`); `./config/enc-chart.yml` overrides them per value.

```yaml
detail: 0.5          # general: smaller = details appear earlier
groups:              # optional, each falls back to detail
  # marks: 0.3       # buoys, beacons and underwater obstructions
  # lights: 0.5
  # lines: 0.5       # leading lines, tracks, fairways, canals, turning and anchorage areas
  # soundings: 0.8
  # names: 0.5
```

- An object is drawn when `map scale denominator <= SCAMIN / coefficient`. On screen the denominator is
  `1570 / stage scale`; in print it follows from the millimetres per map unit on paper, except that the `marks` group
  is always printed (Q9, Q13). `OBSTRN` is the one class whose own `SCAMIN` is changed: raised to 1999
  when it is lower (Q13).
- At the maximum zoom of a page everything is drawn, whatever the coefficient. Without this rule a `detail` above 0.57
  would hide the bollards (`SCAMIN` 299) on `/chart` for good, because the zoom there can stop at scale 3.
- A value that is not a number in (0, 10], or broken YAML, gives the defaults and an ERROR in the log (Q7).
  `spring.config.import`, which `ship-hulls.yml` uses, would stop the start-up on broken YAML, so this file is read separately.

### Browser

One shared script, `static/js/common/enc-chart.js`, for both pages:

- areas, lines and symbols in the map layer, which rotates in follow mode like today;
- everything is one Konva shape in the map layer. The geometry is drawn into an off-screen picture a bit larger than the
  screen and only copied while the chart moves or turns; it is drawn again when the zoom changes or the view leaves it
  (measured, see section 6). While the zoom is changing the picture is stretched, and it becomes sharp 250 ms after;
  zooming out also draws it again each time the view outgrows it;
- labels are drawn on top of it with the rotation taken out, so they stay upright; each text is drawn once into a small
  picture and then copied. Those pictures are drawn by the CPU (`willReadFrequently`): on the GPU Chrome lost parts of
  letters in 20 to 51 of 120 texts;
- a label that would overlap another is skipped, names before soundings, so text thins out by itself; symbols are
  never skipped for overlapping;
- soundings are placed from the shallowest to the deepest, so a skipped number never hides a shallower spot under a
  deeper one;
- lines and text keep a constant on-screen size; symbols grow a little with the zoom (0.7 to 1.6 times,
  `encSymbolSize()`). While exporting, `encPaperDpi` makes the paper a 300 dpi screen: its own scale chooses the details and the sizes become millimetres; the chart is then drawn straight onto the export;
- `MAP_WIDTH` x `MAP_HEIGHT` as the limit of zoom and pan becomes a bounds rectangle: today's 0,0,2666,4000 for a
  raster, larger for the ENC (`mapBounds`, `wholeMapScale()` and `clampToMap()` in `map-image.js`, used by both pages);
- if `/enc-chart` fails to load, the raster map is shown together with the notice.

## 4. Stages

Each stage ends with something to look at and a green `.\mvnw.cmd clean test`.

### Stage 1: reading the file (done 2026-12-16)
- Reader, conversion to lake metres, thresholds, `/enc-chart`, fallback and log messages.
- Tests: a synthetic chart built in the test (point, line, area with a hole, soundings, missing `SCAMIN`); truncated,
  empty, non-S-57 and wrong-area files; SBM and FPSO land on their known positions; threshold fallback.
- An opt-in test against the real file (`-Denc.file=...`), skipped when the property is absent: 2209 and 515 objects.
- **Shown:** start-up with a good, a bad and no file.

### Stage 2: `/chart` (done 2026-12-16, real phone still to be checked)
- `enc-chart.js`, bounds, labels, follow mode, notice. `EncClassTest` fails when a served class is not drawn by the script.
- Measure the frame time in follow mode with six ships on a desktop and on the owner's phone **before** polishing.
  The map layer is redrawn on every animation frame there. The labels are the part still to be made cheaper if it is
  not smooth.
- Extend `ChartShipListTest` only where needed: hull geometry must still not depend on the zoom.
- **Shown:** the live map with the simulator (`whole-lake.yaml`).

### Stage 3: `/tracks` and PDF (done 2026-12-17)
- The same script on the replay page; detail from the printed area.
- **Shown:** a PDF of the whole lake and one of a small part of the port.

### Stage 4: documentation and deploy (done 2026-12-17)
- `CHART_ENC_FILE` in `docker-compose.yml` (the first deploy needs `--update-compose`).
- Operator instructions in `deploy/README.md`: replacing the chart, going back, changing thresholds.
- `docs/chart-map-view.md`, `.claude/rules/web-chart.md`, and the new invariants in `CLAUDE.md`, mirrored in `AGENTS.md`.
- Checked in a separate container stack made from `docker-compose.yml`: chart on, thresholds changed, damaged chart, chart off.

## 5. Out of scope

Clicking on chart objects, switching layers by hand, a night palette, uploading the chart through the web page,
ENC update files (`.001` and later), encrypted charts (S-63), full S-52 symbology.

## 6. Risks and open points

| Risk | Handling |
|---|---|
| Follow mode may not be smooth on phones; only simulated so far | To be checked on the owner's phone. |

Load measured on 2026-12-16 (throwaway benchmark with the real chart, headless Chrome with GPU, chart moving and turning
on every frame; laptop i7-13800H, 1500x900, harbour and close views; Chrome's CPU figures vary by tens of percent):

| | Today's image | Vectors on every frame | Off-screen picture (chosen) |
|---|---|---|---|
| CPU, percent of one core | 39-86 | 102-158 | 30-115 |
| Memory of all Chrome processes | 307-314 MB | 560-566 MB | 319 MB |
| Frames per second, laptop | 59-60 | 56-60 | 60 |
| Frames per second, phone simulated by a 4x slower page script | 54-60 | 29-36 | 27-48 |

Server: reading the file takes 0.8 s of one core once at start-up and 0.2 MB stay in memory.
