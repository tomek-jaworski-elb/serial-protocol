# Hiding the settings panel on /tracks: research note

> Status: research only, nothing implemented (2026-12-18). Claims carry a source URL or `path:line`. `[unverified]` marks what was not checked against a primary source or in a browser.

## 0. Finding that changes the question

The whole-lake view is **height-bound, not width-bound**. `wholeMapScale()` is `Math.min(stage.width() / mapBounds.width, stage.height() / mapBounds.height)` (`src/main/resources/static/js/common/map-image.js:10-12`), the map is portrait (2666 x 4000, `CLAUDE.md`), and the side layout fixes the stage height at `calc(85svh - var(--replay-bar-h))` (`src/main/resources/static/css/tracks.css:21-25`). On a typical landscape desktop the pane is far wider than 2/3 of its height, so freeing the 400 px panel column does not make the whole-lake view any bigger: `refitOnResize()` keeps a whole view whole (`tracks-script.js:145-157`), which only re-centres it in a wider white box. Illustrative numbers, `[unverified]` in a browser: 1080p, about 950 px of viewport height, canvas about 730 px high, whole map about 487 px wide in a pane about 1500 px wide.

What hiding the panel really buys:

- more visible area **when zoomed in** (the usual state when inspecting a track),
- room for the print frame and wide zoomed views,
- on narrow desktops (992-1300 px) a visibly larger pane.

What buys more for the whole-lake view is **height**: hiding the replay bar (`--replay-bar-h` 5rem, `tracks.css:4`, about +11 % in the example) and, in a "map only" mode, letting the stage use more than 85svh. The owner should decide which gain they actually want (open question #1).

## 1. Options

### (a) Custom toggle: button with `aria-expanded` / `aria-controls` plus a class on the wrapper

How: a real `<button>` outside the panel (so it survives hiding) with `aria-expanded` and `aria-controls="tracksPanel"`; a class on `.tracks-wrapper` turns the panel `display: none`. The WAI-ARIA Authoring Practices disclosure pattern is exactly this: a button with role button, `aria-expanded` true when the content is visible and false when hidden, optional `aria-controls`, Enter and Space toggle ([APG disclosure](https://www.w3.org/WAI/ARIA/apg/patterns/disclosure/)).

- `display: none` (or `hidden`) already removes the panel from focus order and the accessibility tree: "If something is marked hidden, it is hidden from all presentations, including ... screen readers" ([MDN hidden](https://developer.mozilla.org/en-US/docs/Web/HTML/Reference/Global_attributes/hidden)). Author CSS `display` overrides `hidden` (same page), so if a rule ever sets `display` on `.tracks-panel`, `hidden` alone silently stops working. A wrapper class avoids that trap.
- `inert` is only needed when the panel stays rendered (off-screen or `visibility`-hidden, e.g. for an animation). It blocks click, focus, find-in-page and removes the subtree from the accessibility tree ([MDN inert](https://developer.mozilla.org/en-US/docs/Web/HTML/Reference/Global_attributes/inert), "widely available" since April 2023 per that page). It gives no visual cue by itself (same page).
- Pros: about 15 lines of JS and CSS, no new dependency, panel stays in the document (form values, flatpickr instances, `tracksForm` field reads keep working), full control of focus.
- Cons: state, focus and persistence are hand-written.
- Fit: best (see section 3).

### (b) Bootstrap collapse, horizontal

How: `.collapse.collapse-horizontal` on the panel, `data-bs-toggle="collapse"` on the button; "Add the `.collapse-horizontal` modifier class to transition the `width` instead of `height` and set a `width` on the immediate child element" ([Bootstrap 5.3 collapse](https://getbootstrap.com/docs/5.3/components/collapse/)). The plugin toggles `aria-expanded` on the control automatically; `aria-controls` is for you to add (same page). Animation "is dependent on the `prefers-reduced-motion` media query" (same page). Bootstrap's own note: it does not implement the optional keyboard interactions of the APG accordion pattern (same page).

- Bootstrap's JS is loaded on every page: `bootstrap.bundle.js` in `src/main/resources/templates/fragment.html:8` and `:21`.
- Cons for this code: the panel is `flex: 0 0 400px` (`tracks.css:27-30`), and a flex-basis beats the animated `width`, so the collapse would need the panel wrapped in a width-giving child and the stacked layout needs the class `show` always forced (the stacked panel must stay visible, `tracks.css:45-56`). The animation is a width transition, i.e. layout every frame (see 2.1). The stacked layout would need an opt-out. Net: more CSS fighting than (a) for a state that is only on/off.
- Verdict: viable, not worth it; it buys auto `aria-expanded` and a built-in transition and costs overrides.

### (c) Bootstrap offcanvas / `.offcanvas-lg` (panel as a drawer over the map)

How: `.offcanvas-lg` "hides content in an offcanvas below the `lg` breakpoint, but shows the content above the `lg` breakpoint" (since v5.2; [offcanvas, Responsive](https://getbootstrap.com/docs/5.3/components/offcanvas/)). That is the opposite of what is wanted on desktop: above `lg` it is the normal static panel and cannot be hidden by the component.

- Plain `.offcanvas` (all sizes) is a fixed overlay. It is "conceptually a modal dialog"; Bootstrap adds `role="dialog"` itself and wants `aria-labelledby`; Esc closes (`keyboard` option) (same page). Body scroll is locked unless `data-bs-scroll`; `backdrop` can be turned off (same page).
- From the 5.3.8 source: the focus trap is activated only `if (!this._config.scroll || this._config.backdrop)`, and `aria-modal="true"` plus `role="dialog"` are set on show regardless ([offcanvas.js v5.3.8](https://raw.githubusercontent.com/twbs/bootstrap/v5.3.8/js/src/offcanvas.js)). So a "keep working on the map while the drawer is open" configuration (`data-bs-scroll="true" data-bs-backdrop="false"`) has no focus trap but still announces itself as modal, which is a mismatch `[inferred from that source, not tested with a screen reader]`. The same file hides any open offcanvas whose computed `position` is not `fixed` on window resize.
- The `/chart` objection does not apply here: `chart.html:118-121` avoided offcanvas because the ship list would need two DOM copies (mobile and desktop) and `getElementById` finds only the first. `/tracks` has a single panel.
- Cons: a modal-style drawer over a map you want to keep interacting with (pan, zoom, print frame) is the wrong interaction model on desktop; the 400 px column of the panel would cover the map instead of freeing it.
- Verdict: reasonable only as the **stacked/phone** presentation if the owner wants the panel out of the page flow there (open question #5); not for the desktop side layout.

### (d) Overlay versus push

| | Push (panel leaves the flex row, map pane grows) | Overlay (panel floats over the map) |
|---|---|---|
| Map pixels | Stage is resized: `fitStageToContainer` -> `konvaStage.width()/height()` (`tracks-script.js:134-142`) | Stage unchanged, part of it is covered |
| Controls and print frame | Frame and scale bar keep their positions in a real viewport | Print frame, zoom buttons or the scale bar can sit under the panel |
| WCAG 2.4.11 Focus Not Obscured (Minimum, AA) | Passes by construction | Needs a dismiss path: "persistent user-opened content ... has the potential to fail"; passes if the user can reveal the focused item without returning to the panel, e.g. Esc; "panels that push or reflow existing content" are listed as passing designs ([Understanding 2.4.11](https://www.w3.org/WAI/WCAG22/Understanding/focus-not-obscured-minimum.html)) |
| Cost | A refit on every toggle | None, but a covered map is the thing the owner wants to avoid |

Push fits the stated goal ("the map takes the freed space") and the existing stage-follows-box design. Overlay is the right model only for a narrow-screen drawer (c).

### (e) Focus / map-only mode (panel + replay bar + header), optionally Fullscreen API

Prior art, documented:

- QGIS: "Toggle Panel Visibility" (Ctrl+Tab) "shows or hides enabled panels ... for maximum canvas visibility", and "Toggle Map Only" (Ctrl+Shift+Tab) "hides panels, toolbars, menus and status bar and only shows the map canvas" ([QGIS manual, GUI](https://docs.qgis.org/latest/en/docs/user_manual/introduction/qgis_gui.html)). That is two levels, panel only and map only, which maps cleanly onto this page.
- Google Maps: observed behaviour only, not documented by Google. Help-forum answers say the side panel hides with an arrow at its right edge, and that this also hides the search box; some users report a leftover arrow ([Google Maps Help thread](https://support.google.com/maps/thread/208650775/how-to-hide-left-sidebar?hl=en-AU), [Search Engine Roundtable](https://www.seroundtable.com/amp/google-maps-collapsable-search-box-21027.html)) `[secondary sources, not checked in the product]`.
- Leaflet sidebar-v2: its README shows "collapsed" and "extended" states but says nothing about map resizing or keyboard/ARIA ([sidebar-v2](https://github.com/Turbo87/sidebar-v2)). Its source was not read `[unverified]`.

Fullscreen API: `requestFullscreen()` puts "the specified element (and, by extension, its descendants)" into fullscreen and needs transient user activation, i.e. a click or keydown ([MDN Fullscreen API](https://developer.mozilla.org/en-US/docs/Web/API/Fullscreen_API)); `fullscreenchange` keeps the UI in sync (same page). Consequences here:

- Fullscreening `.tracks-wrapper` (or the pane) hides the site header and footer without hiding them by hand; anything outside the subtree is not shown. The `<dialog>` (`tracks.html:186`) is a top-layer element when opened with `showModal()` `[unverified in fullscreen]`, but the flatpickr calendar lives on `body` (`tracks.css:150-151`) and would not be visible `[inferred]`.
- The MDN page marks the API "Limited availability" and does not state the iPhone limitation; check the compatibility table before relying on it on phones. Print needs a desktop anyway (`tracks.css:137-148`).
- Verdict: a second step after the panel toggle, only if the owner wants it (open question #2). Do not start with it: the page already uses 85svh and the header is 3rem.

### (f) Other widely used patterns

- **Splitter / drag-resizable panel** (editors, QGIS docks). Not researched against a primary source `[unverified]`; adds pointer and keyboard handling for a page whose panel has a fixed 400 px design. Skip.
- **Persistent slim rail** (collapsed panel leaves a thin strip with the toggle). Mainly CSS: collapsed width 0 plus the toggle button attached to the map's edge. This is the Google Maps look (observed). Equivalent to (a) with the button always visible, which is what (a) does here anyway.
- **`<details>` / popover API / modeless `<dialog>.show()`**: not researched against primary sources for this note `[unverified]`. Reasoning only: `<details>` collapses vertically inside a flow, which suits per-section collapsing (e.g. fold "Silhouettes"), not removing a column; popover and modeless dialog are overlay models (see (d)).

## 2. Interactions specific to this page

### 2.1 Stage resize and animation

- The existing observer is debounced: `ResizeObserver` -> `setTimeout(refitOnResize, 100)`, restarting on each notification (`tracks-script.js:808-814`). The spec delivers resize notifications before paint, i.e. every frame while a width transition runs ([MDN ResizeObserver](https://developer.mozilla.org/en-US/docs/Web/API/ResizeObserver)), but the debounce means **one** refit about 100 ms after the last frame. So cost is not the issue; appearance is: during the transition the canvas keeps its old pixel size. Widening shows the white container (`tracks.css:11-13`), narrowing may clip `[overflow of .canvas-container not checked]`.
- `refitOnResize()` does only layout-safe work: it early-returns if the size is unchanged, keeps the whole view whole, otherwise keeps the viewport centre (`tracks-script.js:145-157`). `fitStageToContainer` ignores a 0-size box ("hidden or collapsed: keep the last good size", `:137`).
- Konva's own guidance: a canvas has a display size and a drawing size, a CSS resize only stretches pixels; set the stage size from the container, which is what the page does ([Konva, Responsive Canvas](https://konvajs.org/docs/sandbox/Responsive_Canvas.html), via Context7 `/konvajs/site`). Konva's performance page warns that a large stage and many layers cost memory; no tip targets resizing ([Konva performance tips](https://konvajs.org/docs/performance/All_Performance_Tips.html)). That `stage.width()` reallocates the canvases is not stated in the pages read `[unverified]`; the existing ENC chart note says drawing it every frame was too slow on phones (`.claude/rules/web-chart.md`, "The chart is one Konva shape...").
- Map libraries need the same explicit "the container changed" call: Leaflet `invalidateSize()` ("call it after you've changed the map size dynamically, also panning to keep the center by default", [Leaflet reference](https://leafletjs.com/reference.html#map-invalidatesize)), OpenLayers `updateSize()` ("Force a recalculation of the map viewport size", [OL Map API](https://openlayers.org/en/latest/apidoc/module-ol_Map-Map.html)). Here the ResizeObserver plays that role.
- **Recommendation: do not animate.** An instant toggle plus an immediate `refitOnResize()` call from the toggle handler (reading `clientWidth` forces layout, so the new size is already there; the observer's later notification then early-returns on equal size) shows the final state with no 100 ms stale frame. This also makes `prefers-reduced-motion` moot. If the owner wants animation: gate it with `@media (prefers-reduced-motion: no-preference)` or override under `reduce` ([MDN prefers-reduced-motion](https://developer.mozilla.org/en-US/docs/Web/CSS/Reference/At-rules/@media/prefers-reduced-motion)) and accept the stale-size frames or refit on `transitionend`.
- The comment in `chart.css:50-57` still holds: size the box by CSS alone, never from the canvas, or the observer loops. Collapsing by class satisfies it. (A loop would also surface as the "ResizeObserver loop completed with undelivered notifications" window error, MDN page above.)

### 2.2 Keeping the whole-lake view

Already handled by `refitOnResize` (whole stays whole, zoomed keeps its centre). Note section 0: widening leaves a whole view the same size. A zoomed view keeps the map point at the viewport centre, so the map under the cursor shifts by half the width change; that is the same behaviour as a window resize and needs no extra code. Hull geometry is untouched: hulls use `hull.scale`, never the stage scale (`CLAUDE.md` invariant, `.claude/rules/web-chart.md`).

### 2.3 Controls that live only in the panel

Panel-only today: ship ticks, From/To, period/gap, **Refresh**, **Clear**, **Print**, **Print frame** (key F) and **Remove frame** (`tracks.html:82-169`). Status text is **not** in the panel: `#tracksMessage` is above the map (`tracks.html:27`), so results and errors stay visible; `#rangeError` and `#drawHint` are in the panel, but Refresh is the only way to trigger them and it is in the panel too.

How products cope (documented for QGIS only): QGIS keeps menus and toolbars when only panels are hidden, and map-only hides them too, with a shortcut to return ([QGIS manual](https://docs.qgis.org/latest/en/docs/user_manual/introduction/qgis_gui.html)). Equivalent here: the toggle button is always visible (outside the panel), the shortcut is always active, and nothing that needs the panel is triggered by a key except F (Print frame), which `press()` already refuses on a hidden button (`getClientRects().length > 0`, `tracks-script.js:700`; `TracksPageTest#aHiddenButtonIsNotPressedAndTheResultIsRevealed`). Consequence to decide (open question #3): with the panel hidden, F silently does nothing, and so does any future Refresh key. Options: (i) accept, the panel button reopens it; (ii) F first reopens the panel; (iii) a small always-visible Refresh and Print-frame pair on the map. (i) is the smallest and keeps "every action keeps an on-screen button" (`docs/track-replay-plan.md:244`).

The replay bar is not in the panel and is the page's main control after a draw (Space, K, S, J, L, scrubber). Hiding it would turn those keys into no-ops via the same `press`/`goTo` guards `[goTo checks scrubber.disabled, not visibility]`: `goTo` (`:701`) does not check visibility, so J/L/Home/End would keep seeking with a hidden bar and no feedback. If the bar can ever hide, those handlers must be guarded the same way as `press`.

### 2.4 Stacked (phone/tablet) layout

The panel sits under the map and the page scrolls (`tracks.css:33-56`); the map height is `min(100vw * 297/210, 100svh - ...)`, independent of the panel. Hiding the panel therefore gives the map **nothing**; it only shortens the page. A toggle would be dead weight there. The side layout is defined by `wideLayout` (`tracks-script.js:12`, mirrored literally in `tracks.css:21` and checked by `TracksPageTest#theSideLayoutMediaQueryIsTheSameInScriptAndStylesheet`). Recommendation: the toggle exists and works only inside that media query (collapsed rules placed in the same `@media` block; the button is `display: none` outside it), and a saved "hidden" is ignored in the stacked layout. Replay-bar hiding on touch is also pointless: the bar is 9.85rem there (`tracks.css:98-101`) and the stacked height formula already accounts for it.

### 2.5 Remembering the state

`tracks.settings` in `localStorage` already holds ships, period, silhouettes, labels, gap, speed, "the range, frame and view always start fresh" (`tracks-script.js:249-268`). Add `panelHidden: boolean` the same way (try/catch, boolean type check in `restoreSettings`, `:270-279`). Layout preference fits "remembered" better than "fresh". `restoreSettings()` runs after `initStage()` (`:797-799`); apply the class before the first paint if a flash of the open panel matters, or accept the one refit.

### 2.6 Shortcut key

Used keys: Space, K, S, J, L, Home, End, `<`, `>`, `+`, `=`, `-`, `0`, F, Esc, `?` (`tracks-script.js:705-720`). Free letters: **P** (panel), **M** (map only), `[`/`]`. Rules the table already follows: single-character shortcuts carry `char: true` so the "Single-key shortcuts on" checkbox switches them off (WCAG 2.1.4, `docs/track-replay-plan.md:244`); the handler ignores text inputs, dialogs and the flatpickr calendar (`:726`); the `[data-keys]` attribute on the button becomes `aria-keyshortcuts` (`:737-739`). Do not use Esc: it is already "Reset the replay". Do not use Tab-based combos: QGIS's Ctrl+Tab is theirs. One entry in `SHORTCUTS` also adds the row to the help dialog for free.

Focus: if the panel hides while focus is inside it (shortcut pressed from a ship checkbox), focus falls to `body`. Move it to the toggle button explicitly. This is the generic result of removing a focused element; the APG disclosure page prescribes no focus move, since its button is outside the content `[APG silent; this is an inference]`.

### 2.7 Operator role (no Print section)

`sec:authorize="hasRole('USER')"` removes `#pdfForm` and `.print-section` for OPERATOR (`tracks.html:16`, `:154`); `printFrameBtn` is then null and the `F` shortcut is filtered out (`tracks-script.js:721`). The toggle does not depend on role. For an operator the panel's essential content is Ships, Time range, Refresh/Clear, so hiding it hides everything that draws; same answer as USER, no special case. Test with `@WithMockUser(roles = "OPERATOR")` that the toggle is present and `printBtn` is absent (existing tests already cover the absence, find them with `grep OPERATOR TracksPageTest.java`).

### 2.8 Other pitfalls

- flatpickr's calendar sits on `body`; hiding the panel with a calendar open leaves it floating. Close it on collapse (`fromPicker.close()` style; the pickers are created in `initPickers()`) `[not read]`.
- `.tracks-panel` is an `<aside aria-label="Track settings">` (`tracks.html:74`): `display: none` also removes the landmark, which is correct.
- WCAG 1.4.10 Reflow has an explicit exception for "parts of the content which require two-dimensional layout ... such as maps" ([Understanding 1.4.10](https://www.w3.org/WAI/WCAG22/Understanding/reflow.html)); the map is exempt, the panel is not, and the stacked layout already covers narrow widths.
- WCAG 2.5.8 Target Size (Minimum): 24 x 24 CSS px, or spacing ([Understanding 2.5.8](https://www.w3.org/WAI/WCAG22/Understanding/target-size-minimum.html)). The zoom buttons are Bootstrap `btn` size; give the toggle the same size.

## 3. Recommended design

**Option (a), push, no animation, side layout only, remembered, shortcut P.** Optional second step: map-only mode (open question #2).

### Files and changes

1. `templates/tracks.html`
   - Give the panel an id: `<aside class="tracks-panel" id="tracksPanel" aria-label="Track settings">`.
   - Add the toggle inside `.map-controls` or as a sibling of it in the `position-relative` block (outside `#konvaContainer`, which Konva clears; comment at `tracks.html:30`):
     `<button type="button" id="panelToggleBtn" class="btn btn-light border panel-toggle" aria-controls="tracksPanel" aria-expanded="true" aria-label="Settings panel" title="Hide or show the settings panel (P)" data-keys="P">...</button>` with an icon from the existing sprite style (add a `<symbol>` for a sidebar icon; Bootstrap Icons 1.11 is the source of the others, `tracks.html:174`). Keep the label static; the state is carried by `aria-expanded`.
2. `static/css/tracks.css`, **inside the existing first `@media (min-width: 992px) and (orientation: landscape), ...` block (line 21)**, after the existing `.tracks-panel` rule:
   ```css
   .tracks-wrapper.panel-hidden .tracks-panel { display: none; }
   ```
   and outside it `.panel-toggle { display: none; }` with `display: inline-flex` inside the block. No `.map-pane` selector in this file (a test forbids it, section 4), no new `@media` before the first one (a test reads the first).
3. `static/js/tracks-script.js`
   - `setPanelHidden(hidden)`: toggle class `panel-hidden` on `.tracks-wrapper`, set `aria-expanded`, if hiding and `panel.contains(document.activeElement)` focus the toggle, close any open flatpickr, call `refitOnResize()` directly, then `saveSettings()`.
   - `saveSettings`/`restoreSettings`: add `panelHidden` (`:258-279`).
   - Button `click` handler in `bindControls()` or a small `bindPanelToggle()` next to `bindShortcuts()`.
   - `SHORTCUTS`: `{keys: ['p', 'P'], label: 'P', what: 'Hide / show the settings panel', char: true, run: () => press(panelToggleBtn)}` (guarded by `press`, so it does nothing in the stacked layout where the button is `display: none`).
   - `wideLayout.addEventListener('change', ...)` is not needed: the CSS rule lives in the same media query, so leaving the side layout restores the panel with no JS; `aria-expanded` is the only thing that can go stale, so re-sync it from the same listener (it is a 3-line handler).
4. `docs/track-replay.md` and `docs/track-replay-plan.md`: one row in the decisions table and one in the shortcuts list; `.claude/rules/web-chart.md` "Track replay page": one sentence.

Nothing server-side changes. No Bootstrap JS call is needed.

### Tests (repo regex style, in `TracksPageTest`)

```java
/** Guard: the panel toggle is a real button wired to the panel, outside the Konva container, and a key switches it. */
@Test
void thePanelToggleIsAButtonControllingThePanel() throws Exception {
    String html = tracksHtml();
    assertThat(html).containsPattern("<aside[^>]*class=\"tracks-panel\"[^>]*id=\"tracksPanel\"|<aside[^>]*id=\"tracksPanel\"[^>]*class=\"tracks-panel\"")
            .containsPattern("<button[^>]*id=\"panelToggleBtn\"[^>]*aria-controls=\"tracksPanel\"[^>]*aria-expanded=\"true\"[^>]*data-keys=\"P\"");
    assertThat(html.indexOf("id=\"panelToggleBtn\"")).isLessThan(html.indexOf("<aside"));   // not inside the panel
    assertThat(html).doesNotContainPattern("<div[^>]*id=\"konvaContainer\"[^>]*>[^<]*<button[^>]*panelToggleBtn");
    assertThat(MarkupSupport.staticSource("js/tracks-script.js"))
            .containsPattern("keys:\\s*\\['p',\\s*'P'\\][^\\n]*char:\\s*true");
}

/** Guard: the hidden state is only styled in the side layout, never touches .map-pane here, and the panel keeps its 400 px rule. */
@Test
void theHiddenPanelRuleLivesInsideTheSideLayoutQuery() throws Exception {
    String css = MarkupSupport.staticSource("css/tracks.css");
    int side = css.indexOf("@media (min-width: 992px)");
    int rule = css.indexOf(".tracks-wrapper.panel-hidden .tracks-panel");
    assertThat(side).isNotNegative();
    assertThat(rule).isGreaterThan(side).isLessThan(css.indexOf("\n}", side));
    assertThat(css).doesNotContain(".map-pane").containsPattern("\\.tracks-panel\\s*\\{\\s*flex:\\s*0 0 400px");
}

/** Guard: the choice is remembered, the stage is refitted at once, and no transition runs on the stage box. */
@Test
void thePanelStateIsSavedAndTheStageRefittedAtOnce() throws Exception {
    String script = MarkupSupport.staticSource("js/tracks-script.js");
    int start = script.indexOf("function setPanelHidden");
    assertThat(start).as("setPanelHidden").isNotNegative();
    assertThat(script.substring(start, script.indexOf("\n}", start))).contains("refitOnResize()", "saveSettings()");
    assertThat(script).containsPattern("panelHidden:\\s*").containsPattern("typeof\\s+saved\\.panelHidden\\s*===\\s*'boolean'");
    assertThat(MarkupSupport.staticSource("css/tracks.css")).doesNotContainPattern("\\.canvas-container[^{]*\\{[^}]*transition");
}
```

Existing tests this design must keep green, read in this session: `theSideLayoutMediaQueryIsTheSameInScriptAndStylesheet` takes the **first** `@media` of `tracks.css` (`TracksPageTest.java:213-222`), `theMapFillsTheWidthBesideThePanel` forbids the substring `.map-pane` in `tracks.css` and expects `.tracks-panel { flex: 0 0 400px` (`:169-176`), `theStageFollowsItsBoxNotTheWindow` forbids a window `resize` listener (`:161-166`). The test snippets above are a sketch, not run.

Behaviour that no regex can prove and a browser check must cover (this machine cannot verify browsers, `memory`): focus lands on the toggle, a zoomed view keeps its centre, a whole view stays whole, the flatpickr calendar closes, reload restores the state, rotating a tablet across 992 px restores the panel.

## 4. Open questions for the owner

1. **What is the goal: more map width or a bigger whole-lake view?** Section 0: width alone does not enlarge the whole-lake view (height-bound). If the aim is a bigger whole map, hiding the replay bar and/or raising the stage height above 85svh matters more than the panel.
2. **One toggle (panel) or two levels (panel, then map only: panel + replay bar + header/footer, perhaps Fullscreen API)?** QGIS has both. Map-only needs a height change and an always-reachable way back (Esc is taken by "Reset the replay").
3. **Panel-only controls while hidden:** accept that F (Print frame) does nothing, make F reopen the panel, or add a minimal Refresh / Print-frame pair on the map? (Section 2.3.)
4. **Hide the replay bar at all?** Recommended no: it is the main control after a draw and J/L/Home/End do not check visibility today. If yes, which keys must stop and what feedback is shown?
5. **Phones and portrait tablets:** none (recommended, nothing to gain), or a drawer for the stacked panel (Bootstrap offcanvas is possible there, `/chart` uses its own bottom sheet)?
6. **Remember the choice across reloads** (recommended, in `tracks.settings`) or always start with the panel open, like the range, frame and view?
7. **Shortcut letter:** `P` (free; proposed), or another? Should it respect the existing "Single-key shortcuts on" switch (recommended: yes)?
8. **Animation:** none (recommended, no stale-size frames, no reduced-motion rule), or a short width transition with a refit on `transitionend`?
9. **Toggle placement and look:** inside the zoom button group, a tab on the pane's right edge (Google Maps-like), or in the panel header only? (Not in the panel only: it vanishes with it.)
10. **Auto-hide behaviour:** should Refresh collapse the panel after a successful draw, or never change it unasked? (Recommended: never.)

## 5. Not checked or only partly checked

- Nothing was run in a browser; pixel numbers in section 0 are illustrative arithmetic.
- `overflow` of `.canvas-container` while the panel column changes (narrowing clipping) was not checked.
- Konva's behaviour on `stage.width()` (canvas reallocation) not confirmed in the docs read; Context7 for Konva returned only the responsive-canvas pages.
- Google Maps behaviour is from help-forum posts and news items, not Google documentation.
- Leaflet sidebar-v2 source, drag splitters, `<details>`, popover and modeless `<dialog>` were not researched against primary sources.
- Offcanvas `aria-modal` mismatch with `scroll=true, backdrop=false` is read from source, not tested with a screen reader.
- Whether `<dialog>` stays visible in Fullscreen, and iOS Safari Fullscreen support, were not verified.
- APG toolbar/landmark patterns were not read; only the disclosure pattern.
- SonarQube was not consulted (no code was changed).
