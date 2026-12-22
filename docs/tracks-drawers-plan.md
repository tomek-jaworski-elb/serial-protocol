# /tracks: the map under drawers (plan, 2026-12-18)

Status: **implemented on branch `tracks-drawers`, uncommitted** (stages 1-6; see "Review round 1" at the end, which
overrides the sections above where they differ). Left out: the browser pass (insets, toggling, focus, the state mix, the
sizes of the prototype) is not done on this machine; P and B toggles of a closed phone sheet and the 1200 px / touch
defaults are untested in a browser. Background and sources: [`tracks-panel-hiding-research.md`](tracks-panel-hiding-research.md).
Mockups: a prototype (`D:\tmp\tracks-drawers\mock.js`, outside the repo) injected into the running page, screenshots in
`D:\tmp\tracks-drawers\shots\` (D = desktop, T = tablet, M = phone). Builds on branch `tracks-wide-map` (the map fills the
width beside the panel, Print needs a print frame).

## Owner's decisions

| # | Decision |
|---|---|
| D1 | The map lies **under** the panels and takes the whole width. |
| D2 | Panels are **drawers** that the user opens and closes. |
| D3 | The settings drawer, when closed, leaves a **rail with actions** at the right edge: open/close, Refresh, Print frame, Print. F keeps working. |
| D4 | The replay bar lies **over the bottom of the map** and can be collapsed (Play and the clock stay). |
| D5 | The map reaches **the bottom of the screen**; the footer comes after a scroll. |
| D6 | Phones and portrait tablets: the settings are a **bottom sheet** like the ship list on `/chart`; **only the user closes it** (close button or a tap beside it). |
| D7 | Both drawers are **open on the first visit**, then the page remembers the last state. |

## Measured on the prototype

| Window | Whole-lake scale today | Drawers open | Both closed |
|---|---|---|---|
| 1920x1080 | 0.2007 | 0.2244 (+12 %) | 0.2441 (+22 %) |
| 1366x768 | 0.1371 | 0.1496 (+9 %) | not measured |

The gain comes from the height (D5, D4); the whole lake is bounded by height on landscape screens (research note, section 0).
Opening or closing a drawer does not resize the Konva stage: only the covered part of the view changes.

## Layout

**Side layout** (`wideLayout`, unchanged media query):
- `.map-pane` is the positioning box, `overflow: hidden` (a closed drawer is translated outside it). The canvas box is
  `calc(100svh - <header>)` high; the header height becomes a CSS variable instead of a measured value.
- Settings drawer: `position: absolute; top: 0; right: 0; bottom: 0`, a flex row `[rail 48 px | body 400 px]`. Closed =
  `transform: translateX(400px)`, so the rail stays. Transition 0.2 s on `transform`, none under `prefers-reduced-motion`.
- Rail: `role="toolbar"`, vertical, 40 px buttons: drawer toggle, separator, Refresh, Clear, separator, Print frame, Remove
  frame, Print (the Print group only for USER, as today). **The existing buttons move into the rail; no copies** (the reason
  `/chart` has one DOM copy of its ship list: `getElementById` finds only the first copy). Icon-only, with `aria-label` and
  `title` carrying the shortcut.
- Body: a sticky "Track settings" heading, then Ships, Time range, Silhouettes, gap, the hints and "Keyboard shortcuts".
  `overflow-y: auto; overflow-x: hidden`.
- Zoom buttons and the map notices move left by the right inset; the scale bar moves up by the bottom inset (in the
  prototype the collapsed bar covered it, `D3`).
- Replay bar: `position: absolute; left: 0; right: <right inset>; bottom: 0`, translucent white. Collapsed: only Play, the
  clock and the expand button; it shrinks to its content at the bottom left.

**Stacked layout** (phones, portrait tablets): the canvas box is `calc(100svh - <header> - <bottom nav>)` high, the replay bar
lies over its bottom as on desktop. A "Settings" pill at the top left (like `/chart`'s "Ships") opens the sheet: `position:
fixed`, bottom, `max-height: 70vh`, backdrop, closed only by its close button or a tap on the backdrop (D6). The same element
as the desktop drawer, restyled by the media query: the rail becomes a horizontal row at the top of the sheet with the close
button. The sheet's `.open` state is dropped when the layout switches (as `chart-script.js` does on `lgLayout` change).

## The covered part of the view ("insets")

`common/map-image.js` gains optional insets, `{right, bottom}` in pixels, default zero so `/chart` is unchanged:
- `wholeMapScale(stage, insets)`: fits the map into `width - right` by `height - bottom`.
- `clampToMap(stage, pos, scale, insets)`: centres and clamps against the uncovered box, so the edge of the lake can be
  pulled out from under an open drawer.

`tracks-script.js` keeps one `viewInsets()` (open drawer 448 px, closed 48 px, 0 in the stacked layout; the bar's
`offsetHeight` while expanded) and passes it everywhere the view is computed: `fitStageToContainer`, `setView`,
`refitOnResize`, the zoom buttons' centre (`viewportCentre`), `placeFrame` (the frame is centred in, and sized to, the
uncovered box; the prototype does this, `D4`). Toggling a drawer re-fits a whole-map view and leaves a zoomed view where it is.
The print export does not change: it works in map coordinates.

## Keyboard and accessibility

- Drawer toggle: `aria-expanded`, `aria-controls` = the body (APG disclosure). Closed body gets `inert`, so its fields leave
  the tab order and the accessibility tree (a translated element stays focusable otherwise). If focus is inside when it
  closes, it moves to the toggle.
- Shortcuts (free keys, single-key switch applies): **P** settings drawer, **B** replay bar. F, Refresh and Print work in
  both states because their buttons sit in the rail. In the stacked layout Esc closes an open sheet first, otherwise it
  resets the replay as today.
- Collapsed replay bar: Stop, Reset and the skip buttons are hidden, so `press()` would ignore S and Esc; their shortcuts call
  the replay functions directly instead of pressing the buttons.
- Phone sheet: like `/chart`'s ship list (non-modal sheet with a backdrop); focus goes to its first field on open and back to
  the "Settings" pill on close.

## Settings

`tracks.settings` in `localStorage` gains `drawerOpen` and `replayBarOpen` (missing = open, D7). The phone sheet always starts
closed (it would cover the map on every visit).

## Files

`templates/tracks.html` (rail, drawer body, sheet pill, bar toggle; the Print section keeps `sec:authorize`), `css/tracks.css`,
`js/tracks-script.js`, `js/common/map-image.js` (optional insets), `TracksPageTest` (and `ChartShipListTest` if `/chart` markup is
touched: it is not), `RoleRenderingTest` (operator: rail without the Print group), docs: `track-replay.md`,
`track-replay-plan.md`, `.claude/rules/web-chart.md`.

## Tests (regex style, no JS runner)

1. The first `@media` in `tracks.css` still equals `wideLayout` (existing).
2. The drawer toggle has `aria-expanded` and `aria-controls` pointing at the drawer body; the bar toggle likewise.
3. `refreshBtn`, `printFrameBtn`, `printBtn` sit inside the rail element and appear once in the page.
4. `wholeMapScale` and `clampToMap` take insets and `/chart` calls stay without them.
5. `tracks-script.js` sets `inert` on the closed body and stores `drawerOpen` / `replayBarOpen`.
6. `SHORTCUTS` has P and B; S and Esc do not go through `press(stopBtn)` / `press(resetBtn)`.
7. Operator page: no Print group in the rail (`RoleRenderingTest`).
8. `tracks.css` has the `prefers-reduced-motion` rule for the drawer transition.

## Stages (one branch, each stage shown before the next)

1. Map to the bottom of the screen, drawer and rail on desktop, insets in `map-image.js`, P.
2. Replay bar over the map, collapsible, B; scale bar and notices follow the insets.
3. Phone/portrait sheet with the pill and backdrop.
4. Docs, tests, browser check at the sizes of the prototype.

## Risks and open points for the reviewers

1. Icon-only rail: Refresh, Clear, Print frame, Remove and Print lose their visible text; tooltips only. Enough?
2. The rail's Clear and Remove were not in D3 (open, Refresh, Print frame, Print); moving all of Data and Print into the rail
   keeps one copy of each button but makes the rail longer (8 controls).
3. A translucent replay bar over the bottom of the map: tracks near the south end of the lake can sit under it until the user
   pans; the insets keep the whole-lake view clear of it.
4. The result message (`#tracksMessage`) sits above the map today and would push the map down; it should become a map notice.
5. flatpickr's calendar is appended to `body`; its z-index must stay above the drawer (1032 is the sheet level).
6. `#pdfForm` must stay near the top of `tracks.html` (CSRF token before the 8 KB buffer commits).
7. The map now fills the screen, so scrolling the page with the wheel over the map zooms instead; the footer is reachable by
   the scrollbar or the keyboard only on desktop.
8. Landscape tablets (`T1`) get the desktop drawer with touch: 40 px rail buttons are below the 44 px touch target used on
   the replay bar.

## Review round 1 (2026-12-18)

Three read-only reviews (UX on the mockups, accessibility against WCAG 2.2 / APG, feasibility against the code). All three:
not ready as written, the approach is sound. Verified in the code before adopting: the stage's `dragBoundFunc` also calls
`clampToMap` (`tracks-script.js:770`); `.print-section` sets `display: block` on any fine pointer (`tracks.css:144-148`).

### Adopted (they override the sections above)

1. **Insets as one global**, `mapInsets = {right, bottom}` next to `mapBounds` in `common/map-image.js`, read by
   `wholeMapScale` and `clampToMap`; `/chart` never sets it. A parameter would miss the `dragBoundFunc` call, so the first
   drag of a whole view would jump by half the inset.
2. Every centre of the view uses the uncovered box: `viewportCentre`, `refitOnResize`, `placeFrame`.
3. A drawer or bar toggle does not resize the stage, so `refitOnResize` (which returns on an unchanged size) cannot handle it:
   a separate `applyInsets()` reads "was it the whole map" first, recomputes the minimum zoom, re-fits a whole view or
   re-clamps a zoomed one, and stops a drag. The insets come from state (never from a rect in the middle of a transition) and
   are also written as CSS variables `--inset-right` / `--inset-bottom` for the zoom buttons, notices, scale bar and bar.
   A `ResizeObserver` on the bar catches its own height changes (2 or 3 rows, wrapping).
4. Saved drawer and bar state is applied **before** `initStage()`, together with `inert` and `aria-expanded`, so the first
   fit and the first screen-reader announcement are right.
5. `wideLayout` `change`: drop the sheet's `.open`, recompute insets, `inert` and `aria-expanded` from one function of
   (layout, drawerOpen, sheetOpen).
6. **No `role="toolbar"`** on the rail (it promises arrow keys and one tab stop): a `<nav aria-label="Track actions">` of
   plain buttons. The toggle's name is static ("Settings"); the state is `aria-expanded`.
7. **The phone sheet is a modal dialog** while open: `role="dialog"`, `aria-modal="true"`, `aria-labelledby` the heading,
   `inert` on the map pane, header and replay bar; closed by its close button ("Close settings"), a backdrop tap or Esc (all
   user actions, D6 holds); focus back to the "Settings" pill. A closed sheet is `inert` as a whole, rail included, so F or
   Refresh cannot press a button nobody sees.
8. **Esc closes the topmost overlay first** (sheet, calendar, dialog), otherwise resets the replay as today.
9. The rail's Print group keeps `.print-section` (it hides Print on touch and `press()` relies on it); the rail layout sits on
   an inner element.
10. Refresh keeps its spinner in the icon-only button; while the range is invalid its `title` carries the reason, because
    `#rangeError` is in a closed drawer.
11. `#tracksMessage` moves into the map notices (same id, a persistent `role="status"` region; errors `role="alert"`).
12. The header height comes from JS (`--header-h` from `header.offsetHeight`, observed): the top bar wraps to two rows between
    992 and about 1100 px.
13. Rail buttons are 44 px under `pointer: coarse`; the 448/48 constants come from CSS variables that `viewInsets()` reads.
14. Collapsed replay bar: S and Esc call `stop()` / `resetReplay()` directly (guarded by `drawn`); the clock keeps
    `aria-live="off"`; a reset made while the bar is collapsed is announced in the status region.
15. Reduced motion covers the drawer, the sheet, the backdrop and the bar; the test asserts `transition: none`.
16. Tests: rewrite `theMapFillsTheWidthBesideThePanel`; keep the wide `@media` first in `tracks.css` and the wide
    `matchMedia` first in the script; insets, toggling, focus and the state mix are a browser check, said so in the plan.
17. Stage order (each stage leaves a working page and green tests): (1) `mapInsets` with zero insets and the init order;
    (2) map to the bottom, `--header-h`, the message as a notice; (3) desktop drawer and rail, with a minimal stacked fallback;
    (4) replay bar over the map; (5) phone sheet; (6) docs and a browser pass.

### Rejected

- UX #4 "captain fields take the space": they show only for ticked ships (`showCaptainFields`); the mockup ticked all six.

### Owner's decisions after the review (2026-12-18)

| # | Decision |
|---|---|
| D8 | Rail: **4 icons** (Settings, Refresh, Print frame, Print). The open drawer has a labelled Refresh and the labelled Clear and Remove frame (a second Refresh button with its own id, same handler). Replaces item 9's "all buttons in the rail" and the rail described under Layout. |
| D9 | Touch screens: the replay bar **starts collapsed** (Play and the clock) and has **2 rows** when expanded; the -10 s / +10 s buttons go (J / L remain on keyboards). Overrides D7 for the bar on touch. |
| D10 | Landscape tablets keep the side drawer, but it **starts closed below about 1200 px** wide; 44 px rail buttons. Overrides D7 there. |
| D11 | Phones keep a **strip of about 3rem under the map** for scrolling the page with a finger; the map is that much lower. |
| D12 | (2026-12-22, after the build) Phones: a Refresh that draws tracks **closes the sheet**; an empty or failed one leaves it open. Amends D6. |
| D13 | (2026-12-22) The drawer starts closed below about 1200 px **only on touch screens**; a mouse window always starts with it open. Narrows D10. |
| D14 | (2026-12-22) The collapsed replay bar counts as **no bottom inset** (it covers only the bottom-left corner beside the lake). |
