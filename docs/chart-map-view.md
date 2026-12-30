# Chart Map View — Implementation Notes

Documentation of the interactive lake map (`/chart`) implementation: rendering
architecture, image formats, zoom/pan controls, and ship position calibration.

Files involved:

| File | Role |
|---|---|
| `src/main/resources/templates/chart.html` | View template, Konva container, zoom control buttons |
| `src/main/resources/static/js/chart-script.js` | Konva stage, layers, WebSocket handling, zoom/pan, calls `bindStagePinch()` |
| `src/main/resources/static/js/common/stage-pinch.js` | `bindStagePinch()`, two-finger pinch (shared with `/tracks`) |
| `src/main/resources/static/js/common/map-image.js` | `MAP_WIDTH` / `MAP_HEIGHT`, `loadMapImage()`, `mapBounds` and the zoom/pan limits (shared with `/tracks` and `/about`) |
| `src/main/resources/static/js/common/enc-chart.js` | `showMap()`: the ENC chart, or the map image when there is none (shared with `/tracks` and `/about`) |
| `src/main/resources/static/css/chart.css` | Container sizing, zoom controls overlay |
| `src/main/resources/static/img/MapaSilm_2666x4000.{avif,webp,jpg}` | Lake chart raster in three formats |

## Rendering architecture

The whole view is a single Konva stage sized to the viewport
(`.canvas-container`, 100% × 85vh), with the map image drawn as the bottom
layer. Layer order (bottom to top):

1. `konvaMapLayer` — `Konva.Image` with the lake chart, or the ENC chart as one `Konva.Shape`, `listening: false`
2. `konvaTrackLayer` — ship track polylines, `listening: false`
3. `konvaShipLayer` — ship silhouette polygons (clickable)
4. `tooltipLayer` — ship info tooltip

Ships, tracks, and calibration triangles live in **map coordinates**
(2666 × 4000 px, constants `MAP_WIDTH` / `MAP_HEIGHT` in `common/map-image.js`). Zooming and panning
transform the whole stage, so ship positions and proportions relative to the
map never change.

Important: Konva clears the content of its container element on stage
creation — that is why the zoom buttons are siblings of `#konvaContainer`
inside `.map-wrapper`, not children of it.

## Map image formats

The map is loaded by `loadMapImage()` (`common/map-image.js`) with a fallback chain:

1. `MapaSilm_2666x4000.avif` (~109 KB) — all modern browsers (Safari ≥ 16.4)
2. `MapaSilm_2666x4000.webp` (~143 KB) — Safari ≥ 14, legacy Android
3. `MapaSilm_2666x4000.jpg` (~1 MB) — last-resort fallback

All three variants have identical pixel dimensions (2666 × 4000), so the
coordinate calibration is format-independent. `chart.html` additionally
declares `<link rel="preload" as="image" type="image/avif">` — browsers
without AVIF support skip the preload based on the `type` attribute.

To regenerate the variants after updating the source JPG (requires Python
with Pillow ≥ 11):

```python
from PIL import Image
img = Image.open('MapaSilm_2666x4000.jpg')
img.save('MapaSilm_2666x4000.avif', quality=60, speed=4)
img.save('MapaSilm_2666x4000.webp', quality=75, method=6)
```

## External map

The bundled map can be replaced without a rebuild by an external file.

- Property `chart.map.file`; env `CHART_MAP_FILE`; command line `--chart.map.file=D:\maps\lake.jpg`. In `cmd` quote a path with spaces
  as a whole argument: `run.bat "--chart.map.file=D:\my maps\lake.jpg"` (it forwards its arguments) or `java -jar target\serial-protocol-3.1.jar "--chart.map.file=D:\my maps\lake.jpg"`.
  Unset or blank means the bundled map. A relative path is resolved against the working directory the app was started in
  (`/app` in Docker); the start-up message prints the resolved absolute path.
- JPEG or PNG only, detected by content (the extension is ignored); GIF, BMP, TIFF, WebP, AVIF and anything else are rejected.
- Size exactly 2666x4000 (`MAP_WIDTH`/`MAP_HEIGHT` in `map-image.js`): ship calibration lives in that space.
  The file must also cover the same lake extent as the bundled map; that cannot be checked.
- The check reads the image header only (no decode) and runs once at start-up. A set but bad file stops the start-up
  with a message naming the path and the reason (fail-fast, like `ship-hulls.yml`).
  Because only the header is read, a truncated or corrupt body is not caught. Use an ordinary RGB JPEG or 8-bit PNG
  (CMYK JPEG and 16-bit PNG pass the check but may render wrongly).
- Only the validated file is served: `/map-image` compares the file's mtime and size with the ones seen at start-up, and a
  file replaced while the app runs (possibly another size or format) is answered with 404 until a restart validates it.
- Docker: put the file in `./config` (mounted at `/app/config`) and set `CHART_MAP_FILE=/app/config/map.jpg`.
- If the file disappears or changes after start-up, `GET /map-image` answers 404 and logs a WARN; the map area stays
  empty (ships still draw), `/chart` and `/tracks` show a red "The map image could not be loaded" notice over the map
  (`#mapLoadError`, revealed by `reportMapLoadError()` in `map-image.js`; it shows for the bundled map too) and the reason
  goes to the browser console. There is no fallback to the bundled map.
- The external file is served as is, so it is typically much larger than the bundled avif (~109 KB).

## ENC chart

An electronic navigational chart (S-57 base cell, `.000`) can be drawn instead of the map image on `/chart`, `/tracks`
and in the `/tracks` PDF. Decisions and measurements: [`enc-map-plan.md`](enc-map-plan.md).

- Property `chart.enc.file`; env `CHART_ENC_FILE`; command line `--chart.enc.file=D:\maps\chart.000`. The default is
  `config/chart.000` in the working directory (`/app/config/chart.000` in Docker); blank means the map image. Docker: [`deploy/README.md`](../deploy/README.md) § Troubleshooting.
- **The chart file is not in this public repository** and must not be added: it is not ours to publish. `.gitignore` covers
  `*.000`, `docs/ENC_*.zip` and `config/`. Automated tests build a small synthetic chart (`S57TestFile`); the tests against
  the real one run only with `-Denc.file=<path>`.
- The file is read once, at start-up (10 MB at most), and kept in memory; replacing it needs a restart. `GET /enc-chart`
  serves it as JSON to everyone who may open `/chart`.
- **A missing or bad file never stops the start-up**, unlike `chart.map.file`. The map image (bundled or external) is shown with the red
  notice `#encChartError`; the reason is only in the log (`ENC chart ... is not used`). The notice also appears when the page
  cannot load `/enc-chart`. A chart that does not cover the lake counts as bad.
- A chart without depth areas works too: the water then has one colour.
- Colours and symbols are simplified, not S-52. Not for navigation of real ships.

### Position

`EncChart.toLake()` converts WGS84 to the lake metres the ships report, so both go through the same calibration
(`getScaledPoints()`). The constants belong to the lake's coordinate system, not to a chart edition: a new edition needs no
change. The chart's area is larger than 2666 × 4000; `mapBounds` grows to it and limits zoom and pan.

### Which details are visible

Each object carries its own scale limit (`SCAMIN`) and is drawn while `map scale denominator <= SCAMIN / coefficient`.
On screen the denominator is `1570 / stage scale`. The coefficients are in `enc-chart.yml` (`detail`, default 0.5, and
optionally per group: `marks`, `lights`, `lines`, `soundings`, `names`), overridden by `config/enc-chart.yml` in the working
directory. A wrong value falls back to the built-in one with an ERROR in the log; broken YAML drops the whole file. At the maximum zoom everything is drawn.

Text that would overlap other text is skipped, names before soundings; symbols are never skipped.

In print the scale follows from the printed area, not from the screen zoom, and the `marks` group is always printed. On a
whole-lake page the marks in the port therefore stand close together and partly overlap.

### Reference points

`/chart?points` marks the ten points the telemetry was calibrated with in 2024 (`REFERENCE_POINTS` in `chart-script.js`), on
the map image and on an ENC chart alike. They were matched to the map image, so they fit it exactly. On the ENC chart the
quays agree, but two leading beacons are 4-5 m off and the far shore (`zatoka`, `Wiata END jeziora`) is 24-38 m off; there
OpenStreetMap agrees with the ENC chart. SBM and FPSO prove nothing on it: the ENC chart was placed by them.
`app.runs.test-enabled=true` shows the points too, together with its six test ships.

## Follow mode

Selecting a ship in the list switches the chart into a following view: the camera holds that ship,
the chart turns so its course (or heading) points up, and the zoom is set so the hull is a quarter
of the viewport height. Full reference: [`docs/follow-mode-spec.md`](follow-mode-spec.md).

Three things in this document change while that mode is on, so read them together:

- **`maxScale` is no longer a flat 3.** The follow optimum asks for 4.3× to 12.6× depending on the
  ship and the viewport, so the ceiling is computed rather than fixed — and because leaving the
  mode keeps your zoom, **the ordinary north-up view inherits that range too**. Above roughly 3×
  the raster is visibly soft; that is accepted, not a defect.
- **`clampStagePosition()` does not apply while following.** Its "the chart must cover the viewport"
  rule describes an axis-aligned chart, and the chart is rotated. The anchor limit takes its place.
- **Hull positions and headings are eased, not applied straight.** Messages arrive about once a
  second, so every silhouette slides to its newest reported position and turns to its newest
  heading by the same fraction, over `chart.ship.position-smoothing-ms` (default 300, `0` restores
  the original teleporting behaviour). The LOD arrow is placed from the same eased pose. The
  "Smooth movement" checkbox under the chart switches the easing for the open page only: it starts
  from the property on every load, is not stored, and uses 300 ms when the property is `0`. Every ship is eased, never just
  the followed one, so the distances between them stay truthful.

## Zoom, pan, and touch support

| Interaction | Implementation |
|---|---|
| Mouse wheel | `bindStageZoom()` — zoom towards the cursor position |
| Drag | stage `draggable: true` with `dragBoundFunc` clamping |
| Pinch (mobile) | `bindStagePinch()` in `common/stage-pinch.js` (shared with `/tracks`) — two-finger `touchmove` handling; every two-finger `touchstart` starts the pinch from a fresh distance, so a gesture interrupted by a rotation cannot jump the next one |
| Container resize / device rotation | a `ResizeObserver` on `.canvas-container` (debounced 100 ms) refits the stage to the container's own box, not `window` `resize`. With the window listener, a container that changed size without a window `resize` kept the stage at its old size (a dead strip or a clipped chart; reproduced in Chrome). That iOS Safari produces this on rotation, by reporting a stale size or none, is the suspected cause of the iPad report and is not yet confirmed on a device. Crossing the 992 px breakpoint also closes the ship list sheet, which otherwise reopened over the map after an iPad was rotated to landscape and back |
| Buttons `+` / `−` / reset | `bindMapControls()` — zoom to viewport center. Reset restores the initial view, except while following, where it restores the camera instead (optimal zoom, ship re-centred) |
| Double click / double tap | resets the view to the initial one; while following it leaves the mode first, then fits |

Rules enforced by `clampScale()` and `clampStagePosition()`:

- initial view (and reset) = map fitted to the full container width; on
  portrait screens this shows nearly the whole map, on landscape the top part
  with vertical panning available;
- minimum scale = "whole map fits in the viewport" (recomputed on resize). **While
  following, the floor is instead the zoom at which silhouettes stop degrading to LOD
  arrows** (`FOLLOW_MIN_SCALE`);
- maximum scale is **no longer a flat 3×**: it is computed from the most demanding ship's
  follow optimum (`updateMaxScale()`), which puts it between roughly 6× and 19× depending
  on the viewport. Leaving follow mode keeps your zoom, so the ordinary north-up view can
  reach that range too;
- the limits use `mapBounds` (`wholeMapScale()`, `clampToMap()` in `map-image.js`): the image's 2666 × 4000, or the larger ENC area;
- the map always covers the viewport when zoomed in, and is centered when
  zoomed out — **except while the chart is rotated**, where `clampStagePosition()` steps
  aside entirely (its arithmetic assumes an axis-aligned chart) and the follow mode's
  anchor limit takes over;
- `Konva.dragDistance = 3` so a small mouse jitter during a click is not
  interpreted as a drag (which would swallow ship clicks);
- `.canvas-container` has `touch-action: none` so the browser does not
  scroll/zoom the page while gesturing on the map.

## Ship silhouettes and calibration

Ship positions arrive over WebSocket (`/json`) in model coordinates and are
converted to map pixels by `getScaledPoints()` (`static/js/common/ship-geometry.js`) using the calibration constants
(`mapa_x = 2.407`, static shifts). **Do not change these constants** unless
the map raster itself changes — they map real-world positions to pixels on
the 2666 × 4000 chart. Positions are real lake metres; the chart's own "Nm" bar
is a 1:24 prototype mile (1852 / 24 = 77.17 m = 185.7 px), not a real one.

Silhouettes are drawn with a constant scale (`SHIP_HULLS[id].scale`, from `ship-hulls.yml`) in map
coordinates, so a ship keeps the same size relative to the chart at every zoom
level. **Do not add any zoom-dependent scaling here** — a ship that grows and
shrinks against the chart it sits on is the thing this rule exists to prevent,
and it is a functional requirement. `ChartShipListTest`
(`theHullIsSizedFromTheChartAndNotFromTheZoom`) parses this rule out of
`chart-script.js` and `ship-geometry.js` and fails if hull geometry is ever built from the live stage
scale — the temptation is real, because the LOD arrow four lines away is
deliberately given a constant on-screen size.

What this paragraph used to claim, and should not have: that the silhouette
reflects the ship's *real* size. It does not. Hulls are drawn at `cfg.scale`,
which is 2 px per metre, while positions are placed with `mapa_x = 2.407` px
per metre — so every silhouette is about **17% shorter and narrower** than the
chart's own scale would make it. The ratio is constant, which is what the rule
above is really about, but it is not 1:1 with the world. Left alone
deliberately: correcting it means touching calibration, and
`docs/follow-mode-spec.md` measures its "ship length = 25% of viewport height"
against what is actually drawn.

The tooltip is counter-scaled (`tooltipLayer.scale = 1/stageScale`), so it has
a constant on-screen size at any zoom level.

## HTTP transfer optimizations

Configured in `application.properties`:

```properties
# Static resources HTTP caching (img, js, css)
spring.web.resources.cache.cachecontrol.max-age=7d
spring.web.resources.cache.cachecontrol.cache-public=true

# HTTP response compression (text resources)
server.compression.enabled=true
server.compression.mime-types=text/html,text/css,text/plain,application/javascript,application/json,image/svg+xml
server.compression.min-response-size=1024
```

Compression reduces Bootstrap CSS + JS and Konva from ~660 KB to ~160 KB per
first visit; the 7-day cache eliminates repeat downloads.

## Library versions

| Library | Version | Location |
|---|---|---|
| Konva | 10.3.2 | `static/js/konva-10_3_2/konva.min.js` |
| Bootstrap | 5.3.8 | `static/bootstrap-5-3-8/` |

Only the minified Konva build is shipped. When upgrading, download from
`https://cdn.jsdelivr.net/npm/konva@<version>/konva.min.js` and
`https://cdn.jsdelivr.net/npm/bootstrap@<version>/dist/`, place in a new
versioned directory, and update the references in `chart.html`
(Konva) and `fragment.html` (Bootstrap).

## Browser support

- Desktop: Chrome, Edge, Firefox, Safari — wheel zoom + drag pan.
- Mobile: pinch zoom + drag pan; the stage canvas is viewport-sized, so iOS
  Safari canvas size limits are not an issue (the previous implementation
  created a full-map-sized 2666 × 4000 stage, which could exceed them).
- Samsung Internet is blocked by an explicit alert in `chart-script.js`
  (`isSamsungBrowser()`).

Verified with Playwright (Chromium desktop 1280×900 and Pixel 7 emulation):
initial fit, cursor zoom, zoom buttons, position clamping, ship silhouettes,
tracks, and calibration triangle positions.
