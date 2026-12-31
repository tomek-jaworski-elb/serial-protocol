---
paths:
  - "src/main/java/**/controller/web/**"
  - "src/main/java/**/resources/**"
  - "src/main/resources/templates/**"
  - "src/main/resources/static/js/**"
  - "src/main/resources/static/css/**"
  - "src/main/java/**/service/enc/**"
  - "src/main/resources/enc-chart.yml"
  - "src/test/java/**/controller/**"
  - "src/test/java/**/service/enc/**"
  - "docs/chart-map-view.md"
  - "docs/follow-mode-spec.md"
  - "docs/enc-map-plan.md"
  - "docs/enc-chart-update.md"
  - "docs/enc-chart-measure.py"
---

# Web surface, chart map and follow mode

Loaded when you touch the MVC controllers, Thymeleaf templates or the static JS/CSS. Invariant: hull geometry never depends on the live zoom (`CLAUDE.md`).

## Web surface
Two MVC controller families under `controller/web`:

- `MapController` — serial/realtime pages: `/` (`index`), `/terminal`, `/chart`, `/about`, `/greeting`, plus `/login`, `/logout`, `/name-service`, `/instructor-service`.
- `UserAdminController` (`/admin/users`) and `AccountController` (`/account/password`) — `templates/admin/` and `templates/account/` follow the CRUD pattern; model `name` is `admin-users` / `account-password`; the Users entry is in `moreMenuItems`, Change password in the user menu.
- `/about` (`templates/about.html`, `static/css/about.css`, `static/js/about-script.js`) explains the application. Its map is an illustration: invented routes per ship id (`ROUTES`, `AboutPageTest` fails when a ship has none) drawn as SVG over the same map as `/chart` (`showMap()`, `mapBounds`, the ENC chart included). Ships look as on `/chart`: the hull of `SHIP_HULLS` in the scale of the map, a constant-size arrow where it is too small to see. Names and colours come from `Models`. What the page says about access and features is text: change it together with the rule or the feature.
- `TracksController` — `/tracks` and its API, see "Track replay page" below.
- `CustomDBController` — all custom-domain CRUD; `ImageController` and `PdfReportController` round it out. `MyErrorController` + `WebExceptionHandler` handle errors.

`templates/fragment.html` is the shared layout — `head`, `header`, `footer`, `pagination(...)`, `toastNotifications`, `imageEditor(...)` fragments. Every page pulls in the footer, which is what gives every page its `/session` connection (keep-alive and the footer's live-map-viewer number). Menu entries behind `web.ui.extended=true` are gated in the template by comparing the property **as a string** (`@environment.getProperty(...) == 'true'`). The Sync and Users entries of `moreMenuItems` use the opposite gate: they are hidden only when `web.ui.sync-and-users` is exactly `'false'` (the standalone profile), so an absent key means shown (`SyncPageTest`, `RoleRenderingTest` pin the default). `static/bootstrap-5-3-8` is the version actually referenced; `bootstrap-5-3-7` is a leftover.

## Chart map (`/chart`)
Full reference: [`docs/chart-map-view.md`](docs/chart-map-view.md)

A single Konva stage with four layers bottom-to-top: map (the image or the ENC chart) → tracks → ship polygons (clickable) → tooltip. Ships live in **map coordinates** (2666 × 4000, `MAP_WIDTH`/`MAP_HEIGHT`); zoom/pan transforms the whole stage, so calibration is resolution-independent. The map raster has three identically-sized variants loaded as a fallback chain (`.avif` ~109 KB → `.webp` ~143 KB → `.jpg` ~1 MB). Konva wipes its container on stage creation, so the zoom buttons must be siblings of `#konvaContainer`, never children.

An optional external map (`chart.map.file`, `ChartMapProperties`, served by `MapImageController` at `/map-image`) replaces the whole fallback chain: the pages set `MAP_IMAGE_URL` before `map-image.js`, and there is no fallback to the bundled map if it fails to load. The file must be a JPEG or PNG of exactly 2666 × 4000, checked once at start-up (a set but bad file stops it; blank means the bundled map), and `/map-image` serves it only while its mtime and size still match that check. `ChartMapProperties.MAP_WIDTH`/`MAP_HEIGHT` must equal `MAP_WIDTH`/`MAP_HEIGHT` in `map-image.js`; `ChartMapPropertiesTest` compares them. A failed load reveals `#mapLoadError` through `reportMapLoadError()`.

### ENC chart
Full reference: [`docs/chart-map-view.md`](docs/chart-map-view.md) § ENC chart; decisions and measurements: [`docs/enc-map-plan.md`](docs/enc-map-plan.md). A new edition of the chart, or a chart that looks misplaced: follow [`docs/enc-chart-update.md`](docs/enc-chart-update.md); the constants in `toLake()` stay as they are.

`chart.enc.file` defaults to `config/chart.000` (blank = the map image). `EncChart` reads the S-57 file once at start-up and `GET /enc-chart` serves it as JSON in lake metres; `common/enc-chart.js` draws it on `/chart`, `/tracks` and `/about` instead of the image. The pages call `showMap()` and never load a map themselves.

- **A missing or bad chart file never stops the start-up** (unlike `chart.map.file`): the map image stays, all three pages show `#encChartError`, and the reason goes only to the log.
- **Zoom and pan limits come from `mapBounds`** (`wholeMapScale()`, `clampToMap()` in `map-image.js`), never from `MAP_WIDTH`/`MAP_HEIGHT`: the ENC area is larger than the image and does not start at 0,0. Positions and calibration stay in the 2666 × 4000 space.
- **The chart is one Konva shape that reads the canvas transform**, so it needs nothing from the stage. Its geometry is an off-screen picture that is copied per frame, stretched while the zoom changes and redrawn 250 ms later; drawing it on every frame was measured as too slow for phones.
- **`willReadFrequently` on the label pictures is a fix, not a leftover**: without it Chrome's GPU lost parts of letters.
- **Printing sets `encPaperDpi`** around the export and must reset it in `finally`: the paper's own scale then picks the details, and the `marks` group (buoys, beacons, obstructions) is always printed.
- A new object class needs an entry in `EncClass` (with the geometry it is drawn for, `draws()`) and its row in `ENC_SHAPES` or `ENC_SYMBOLS` of `enc-chart.js`; `EncClassTest` fails when the second is missing. Objects of another geometry are only logged.

The stage size comes from a `ResizeObserver` on `.canvas-container`, never from `window` `resize`: a container change without a window `resize` left the stage stale, and iOS Safari is suspected (not yet confirmed on a device) of causing exactly that on rotation. Keep that box sized by CSS alone, or the observer feeds back into itself. Crossing the 992 px breakpoint closes the ship list sheet, and a two-finger `touchstart` resets the pinch distance (`bindStagePinch()` lives in `static/js/common/stage-pinch.js`, shared with `/tracks`).

Hull size is fixed in map coordinates (`SHIP_HULLS[id].scale`, defined by the page from `ship-hulls.yml`, copied into `modelsConfig`) and must never be derived from the live stage scale. The tooltip layer, by contrast, is counter-scaled to keep a constant on-screen size.

### Follow mode
Full reference: [`docs/follow-mode-spec.md`](docs/follow-mode-spec.md). Toggling a ship in the list makes the camera hold that ship, with the chart turned so its course (COG, default) or heading (HDG) points up.

- **State lives in JS** (`followedShipId` in `chart-script.js`); the DOM only reflects it. Never read the mode back out of the markup.
- **The camera rotates three layers, not the stage**: map, tracks and ships. The tooltip layer is not rotated, so its text stays upright, but its anchor must come from `konvaShipLayer.getAbsoluteTransform()`.
- **Every ship's position and heading are eased together** over `chart.ship.position-smoothing-ms` (default 300, `0` restores teleporting) in *both* views, because easing only the followed ship would misplace it against the others, and easing only the position would show the new heading at the old place. `renderShipAt` places the hull and the LOD arrow from `drawnPos`/`drawnAngle`; `lastAngle` is the reported heading. The "Smooth movement" checkbox (`#smoothingToggle`) switches the easing for the open page: it starts from the property on every load and is never stored. A track's last vertex is the position the hull is *drawn* at, not the last one reported.
- **COG is only trusted above `chart.ship.cog-min-speed-kn`** (default 1.0); below it the camera falls back to HDG.
- While following, `clampStagePosition()` does not apply (the chart is rotated) and the anchor limit replaces it. `maxScale` is computed (`updateMaxScale()`), not a flat 3, and the north-up view inherits that ceiling.
- The two settings reach the browser as the `shipPositionSmoothingMs` and `cogMinSpeedKn` model attributes, read once at page render by `MapController` through `Resources`. They have env overrides `SHIP_POSITION_SMOOTHING_MS` and `COG_MIN_SPEED_KN`, and **changing them needs a restart**.

## Track replay page (`/tracks`)
`templates/tracks.html`, `static/js/tracks-script.js` (page, fetch, print) and `tracks-draw.js` (drawing), `static/css/tracks.css`. A Konva stage that fills the screen under a settings drawer (a 4-icon rail, `<nav aria-label="Track actions">`, plus a body; a modal bottom sheet in the stacked layout) and a collapsible replay bar lying over the map, on the same map as `/chart` (the A4 ratio belongs to the print frame, and Print needs one). The covered part of the view is the one global `mapInsets = {right, bottom}` next to `mapBounds` in `map-image.js`, read by `wholeMapScale()` and `clampToMap()`; only `tracks-script.js` sets it (`applyInsets()`), `/chart` never does. The page uses the shared `common/ship-geometry.js` and `common/map-image.js`; the hull invariant applies (hull size from the chart, never the zoom). Lines, dots and time labels keep a constant on-screen size, and take print sizes (mm at ~300 dpi) while exporting; so does the ENC chart. The PDF is built by `TrackPdfService` from the exported image; Print opens the named window `tracksPdf` synchronously in the click (the form targets it), never after the async export, or Safari blocks it. Details: [`docs/track-replay.md`](docs/track-replay.md).
