// /tracks: form, validation, the map, the print frame and the Refresh/Clear flow; tracks-draw.js draws what comes back.
// Dates are wall-clock values in the server's display zone, held in local Date objects only so that
// Flatpickr can show them; the browser's own zone never enters a calculation.

const form = document.getElementById('tracksForm');
const container = document.querySelector('.canvas-container');
const SCALE_BY = 1.1;      // wheel step, as on /chart
const BUTTON_ZOOM = 1.3;   // +/- button step, as on /chart
const MAX_SCALE = 4;
const A4_RATIO = 297 / 210; // height / width of the portrait page
const SCALE_BAR_MAX_PX = 120;
const wideLayout = window.matchMedia('(min-width: 992px) and (orientation: landscape), (min-width: 992px) and (pointer: fine)'); // tracks.css: the side drawer over the map, not the bottom sheet

// ---------------------------------------------------------------- time range

// "2026-11-11T14:03:05" (server clock, display zone) as a wall-clock Date.
function parseWallClock(text) {
    const [y, mo, d, h, mi, s] = text.split(/\D/).map(Number);
    return new Date(y, mo - 1, d, h, mi, s);
}

// The server's clock stays authoritative: only the time elapsed in this tab is added to it.
const wallClockOffsetMs = parseWallClock(form.dataset.now).getTime() - Date.now();
function wallClockNow() {
    return new Date(Date.now() + wallClockOffsetMs);
}

function dayKey(date) {
    return date.getFullYear() + '-' + two(date.getMonth() + 1) + '-' + two(date.getDate());
}

// "2026-11-11T14:03:05": the picker's wall clock as the server reads it, never converted through UTC.
function isoLocal(date) {
    return dayKey(date) + 'T' + two(date.getHours()) + ':' + two(date.getMinutes()) + ':' + two(date.getSeconds());
}

// a picker's wall clock in the units of tracks-draw.js
function pickerWallMs(date) {
    return Date.UTC(date.getFullYear(), date.getMonth(), date.getDate(), date.getHours(), date.getMinutes(), date.getSeconds());
}

const fromInput = document.getElementById('fromInput');
const toInput = document.getElementById('toInput');
const rangeError = document.getElementById('rangeError');
const refreshBtn = document.getElementById('refreshBtn');             // in the rail, icon only
const refreshDrawerBtn = document.getElementById('refreshDrawerBtn'); // in the open drawer, labelled; the same handler
const refreshButtons = [refreshBtn, refreshDrawerBtn];
const replayBar = document.querySelector('.replay-bar');
let loading = false;
let fromPicker = null;
let toPicker = null;

// First problem with the chosen range, or '' when it can be queried.
function rangeProblem() {
    const from = fromPicker.selectedDates[0];
    const to = toPicker.selectedDates[0];
    if (!from || !to) return 'Choose both From and To.';
    if (from >= to) return 'From must be earlier than To.';
    if (to - from > DAY_MS) return 'The range cannot be longer than 24 hours.';
    if (from > wallClockNow()) return 'The range lies entirely in the future.';
    return '';
}

function validateRange() {
    const problem = rangeProblem();
    rangeError.textContent = problem;
    fromInput.classList.toggle('is-invalid', problem !== '');
    toInput.classList.toggle('is-invalid', problem !== '');
    for (const btn of refreshButtons) btn.disabled = loading || problem !== '';
    refreshBtn.title = problem || 'Refresh'; // #rangeError sits in a drawer that may be closed
}

// The header makes Spring answer an expired session with a bare 401 instead of a Basic-auth popup.
// Reloading /tracks then bounces to the login form, which comes back here after sign-in.
async function fetchApi(url) {
    const response = await fetch(url, {headers: {'X-Requested-With': 'XMLHttpRequest'}});
    if (response.status === 401) {
        window.location.assign('/tracks');
        throw new Error('Signed out, reloading the page to sign in again');
    }
    return response;
}

async function initPickers() {
    let days = [];
    try {
        const response = await fetchApi('/tracks/api/days');
        days = (await response.json()).days;
    } catch (e) {
        console.error('Recorded days unavailable:', e);
    }
    const now = wallClockNow();
    const defaultFrom = new Date(now.getTime() - 3600 * 1000);
    // the default range stays selectable even before its day has a log (just after midnight)
    const recordedDays = new Set([...days, dayKey(now), dayKey(defaultFrom)]);
    const config = {
        enableTime: true,
        enableSeconds: true,
        time_24hr: true,
        dateFormat: 'd/m/Y H:i:S',
        allowInput: true,
        locale: {firstDayOfWeek: 1},
        enable: [(date) => recordedDays.has(dayKey(date))],
        onChange: validateRange
    };
    fromPicker = flatpickr(fromInput, {...config, defaultDate: defaultFrom});
    toPicker = flatpickr(toInput, {...config, defaultDate: now});
    validateRange();
}

// ---------------------------------------------------------------- map

const SCALE_BAR_STEPS = [1, 2, 5];
let konvaStage = null;
let minScale = 0.1; // recomputed on resize: the whole map fits

function clampScale(scale) {
    return Math.max(minScale, Math.min(MAX_SCALE, scale));
}

// scale bar in full-scale nautical miles (as the chart's own bar): a round length (1/2/5 x 10^n Nm) at most SCALE_BAR_MAX_PX wide
function updateScaleBar() {
    const nmPerPixel = MODEL_SCALE / (mapa_x * konvaStage.scaleX() * NM_METRES);
    const limit = SCALE_BAR_MAX_PX * nmPerPixel;
    const decade = Math.pow(10, Math.floor(Math.log10(limit)));
    const nm = Number((decade * SCALE_BAR_STEPS.findLast((step) => step * decade <= limit)).toPrecision(1));
    document.getElementById('scaleBarLine').style.width = (nm / nmPerPixel) + 'px';
    document.getElementById('scaleBarLabel').textContent = nm + ' Nm';
}

// What the drawer and the replay bar cover, from state and the sizes in tracks.css (never from a rect mid-transition).
// Right: the stacked layout covers nothing, the settings sit under the map. Bottom: the expanded bar's height, so the whole
// map stays clear of it; the collapsed bar is a small corner of the pane (beside the narrow lake), which the view may
// lie under, so it counts for nothing (the scale bar still clears it through --replay-bar-h).
function viewInsets() {
    const css = getComputedStyle(container.closest('.tracks-wrapper'));
    const px = (name) => parseFloat(css.getPropertyValue(name));
    const right = wideLayout.matches ? px('--rail-w') + (drawerOpen ? px('--drawer-w') : 0) : 0;
    return {right, bottom: replayBarOpen ? replayBar.offsetHeight : 0};
}

// --inset-right moves the zoom buttons, the notices and the bar; --replay-bar-h lifts the scale bar over the bar
function setInsets() {
    mapInsets = viewInsets();
    const root = document.documentElement.style;
    root.setProperty('--inset-right', mapInsets.right + 'px');
    root.setProperty('--replay-bar-h', replayBar.offsetHeight + 'px');
}

// The part of the stage the user sees, and its centre in stage pixels.
function uncoveredBox() {
    return {width: konvaStage.width() - mapInsets.right, height: konvaStage.height() - mapInsets.bottom};
}

function viewCentre() {
    const box = uncoveredBox();
    return {x: box.width / 2, y: box.height / 2};
}

// A toggle does not resize the stage, so refitOnResize cannot see it: re-fit a whole view, re-clamp a zoomed one.
function applyInsets() {
    const wasWhole = Math.abs(konvaStage.scaleX() - minScale) < 1e-6;
    konvaStage.stopDrag(); // a drag in flight would keep the old bounds
    setInsets();
    minScale = wholeMapScale(konvaStage);
    setView(wasWhole ? minScale : clampScale(konvaStage.scaleX()), konvaStage.position());
}

function setView(scale, pos) {
    konvaStage.scale({x: scale, y: scale});
    konvaStage.position(clampToMap(konvaStage, pos, scale));
    updateScaleBar();
}

// resize to the container; resetView fits the whole map
function fitStageToContainer(resetView) {
    const w = container.clientWidth;
    const h = container.clientHeight;
    if (!w || !h) return; // hidden or collapsed: keep the last good size
    konvaStage.width(w);
    konvaStage.height(h);
    minScale = wholeMapScale(konvaStage);
    setView(resetView ? minScale : clampScale(konvaStage.scaleX()), konvaStage.position());
}

// container resized: keep the whole map whole, otherwise keep the map point under the viewport centre
function refitOnResize() {
    const w = container.clientWidth;
    const h = container.clientHeight;
    if (!w || !h || (w === konvaStage.width() && h === konvaStage.height())) return;
    const scale = konvaStage.scaleX();
    const wasWhole = Math.abs(scale - minScale) < 1e-6;
    const old = viewCentre();
    const centre = {x: (old.x - konvaStage.x()) / scale, y: (old.y - konvaStage.y()) / scale};
    konvaStage.stopDrag(); // a drag in flight would keep the old bounds
    fitStageToContainer(wasWhole);
    if (wasWhole) return;
    const s = clampScale(scale);
    const now = viewCentre();
    setView(s, {x: now.x - centre.x * s, y: now.y - centre.y * s});
}

// zoom keeping the given viewport point fixed
function zoomAt(pointer, newScaleRaw) {
    const oldScale = konvaStage.scaleX();
    const newScale = clampScale(newScaleRaw);
    const mapPoint = {x: (pointer.x - konvaStage.x()) / oldScale, y: (pointer.y - konvaStage.y()) / oldScale};
    setView(newScale, {x: pointer.x - mapPoint.x * newScale, y: pointer.y - mapPoint.y * newScale});
}

function bindMapControls() {
    document.getElementById('zoomInBtn').addEventListener('click', () => zoomAt(viewCentre(), konvaStage.scaleX() * BUTTON_ZOOM));
    document.getElementById('zoomOutBtn').addEventListener('click', () => zoomAt(viewCentre(), konvaStage.scaleX() / BUTTON_ZOOM));
    document.getElementById('zoomResetBtn').addEventListener('click', () => fitStageToContainer(true));
    konvaStage.on('wheel', (e) => {
        e.evt.preventDefault();
        zoomAt(konvaStage.getPointerPosition(), e.evt.deltaY > 0 ? konvaStage.scaleX() / SCALE_BY : konvaStage.scaleX() * SCALE_BY);
    });
}

// ---------------------------------------------------------------- print frame

let printLayer = null;
let printFrame = null;       // Konva.Rect in map coordinates, or null
let frameTransformer = null;
const FRAME_VIEW_SHARE = 0.8; // of the view, so the handles stay in reach
// The Print section is rendered only for USER and up: these three are null for an operator.
const printBtn = document.getElementById('printBtn');
const printFrameBtn = document.getElementById('printFrameBtn');
const removeFrameBtn = document.getElementById('removeFrameBtn');
let exporting = false; // the ~0.4 s print export: placing a frame meanwhile must not re-enable Print

// Only a print frame is printed: the map on the page has no paper format.
function updatePrintButtons() {
    if (!printBtn) return;
    printBtn.disabled = loading || !drawn || !printFrame || exporting;
    removeFrameBtn.disabled = !printFrame;
}

function removeFrame() {
    printFrame?.destroy();
    frameTransformer.nodes([]);
    printFrame = null;
    updatePrintButtons();
}

// An A4-portrait frame in the middle of the current view, replacing an earlier one; the user then moves and resizes it.
function placeFrame() {
    removeFrame();
    const scale = konvaStage.scaleX();
    const box = uncoveredBox();
    const centre = viewCentre();
    const height = FRAME_VIEW_SHARE * Math.min(box.height, box.width * A4_RATIO) / scale;
    const width = height / A4_RATIO;
    printFrame = new Konva.Rect({
        x: (centre.x - konvaStage.x()) / scale - width / 2,
        y: (centre.y - konvaStage.y()) / scale - height / 2,
        width, height,
        fill: 'rgba(47, 125, 224, 0.08)', stroke: '#2f7de0', strokeWidth: 2, strokeScaleEnabled: false, draggable: true
    });
    // Transformer scales the rect; fold that back into width/height so the rect stays plain
    printFrame.on('transformend', () => {
        printFrame.setAttrs({
            width: printFrame.width() * printFrame.scaleX(),
            height: printFrame.height() * printFrame.scaleY(),
            scaleX: 1, scaleY: 1
        });
    });
    printLayer.add(printFrame);
    printFrame.moveToBottom(); // the Transformer's handles must stay on top of it
    frameTransformer.nodes([printFrame]);
    updatePrintButtons();
}

function bindPrintFrame() {
    printFrameBtn?.addEventListener('click', placeFrame);
    removeFrameBtn?.addEventListener('click', removeFrame);
}

// ---------------------------------------------------------------- settings

const periodSlider = document.getElementById('periodSlider');
let chosenPeriod = Number(periodSlider.value); // the user's own choice; the range may raise the slider above it
const periodValue = document.getElementById('periodValue');
const showSilhouettes = document.getElementById('showSilhouettes');
const timeLabels = document.getElementById('timeLabels');
const gapInput = document.getElementById('gapInput');
const clearBtn = document.getElementById('clearBtn');
const drawHint = document.getElementById('drawHint');
const speedSlider = document.getElementById('speedSlider');
const shipBoxes = [...form.querySelectorAll('input[name="ship"]')];
const SETTINGS_KEY = 'tracks.settings';
const DRAWER_OPEN_MIN_WIDTH = 1200; // narrower touch screens (landscape tablets) start with the drawer closed; a mouse never does
let drawerOpen = true;
let drawerChosen = false; // the first-visit default depends on the device, so it is stored only once the user toggles
let replayBarOpen = true;
const coarsePointer = window.matchMedia('(pointer: coarse)'); // a touch screen starts with the replay bar collapsed
const MIN_TIME_LABEL_PERIOD = 10; // below this the labels would overlap

// The range, frame and view always start fresh; only these are remembered.
function loadSettings() {
    try {
        return JSON.parse(localStorage.getItem(SETTINGS_KEY)) ?? {};
    } catch (e) {
        return {};
    }
}

function saveSettings() {
    try {
        localStorage.setItem(SETTINGS_KEY, JSON.stringify({
            ships: shipBoxes.filter((box) => box.checked).map((box) => Number(box.value)),
            period: chosenPeriod, showSilhouettes: showSilhouettes.checked, timeLabels: timeLabels.checked, gap: gapInput.value,
            speed: Number(speedSlider.value), drawerOpen: drawerChosen ? drawerOpen : undefined, replayBarOpen
        }));
    } catch (e) {
        // storage blocked: the page works with its defaults
    }
}

function restoreSettings() {
    const saved = loadSettings();
    if (Array.isArray(saved.ships)) shipBoxes.forEach((box) => box.checked = saved.ships.includes(Number(box.value)));
    if (Number.isInteger(saved.period) && saved.period >= 0 && saved.period <= MAX_PERIOD_S) periodSlider.value = saved.period;
    chosenPeriod = Number(periodSlider.value);
    if (typeof saved.showSilhouettes === 'boolean') showSilhouettes.checked = saved.showSilhouettes;
    if (typeof saved.timeLabels === 'boolean') timeLabels.checked = saved.timeLabels;
    if (Number.isInteger(+saved.gap) && saved.gap >= 1 && saved.gap <= 600) gapInput.value = saved.gap;
    if (saved.speed >= 1 && saved.speed <= 10) speedSlider.value = saved.speed;
    drawerChosen = typeof saved.drawerOpen === 'boolean';
    drawerOpen = drawerChosen ? saved.drawerOpen
        : !(coarsePointer.matches && window.innerWidth < DRAWER_OPEN_MIN_WIDTH);
    replayBarOpen = typeof saved.replayBarOpen === 'boolean' ? saved.replayBarOpen : !coarsePointer.matches;
}

// ---------------------------------------------------------------- settings drawer

const drawerToggle = document.getElementById('drawerToggle');
const drawerBody = document.getElementById('tracksDrawerBody');
const drawer = drawerBody.closest('.tracks-drawer');

const settingsPill = document.getElementById('settingsPill');
const sheetCloseBtn = document.getElementById('sheetCloseBtn');
const sheetBackdrop = document.getElementById('tracksBackdrop');
const mapBox = container.closest('.map-box');
const pageHeader = document.querySelector('body > header');
let sheetOpen = false; // stacked layout: the drawer as a bottom sheet; never stored, a visit starts with it closed

// One function of (layout, drawerOpen, sheetOpen) for inert, aria-expanded, the dialog attributes, the closed look and
// the insets; the stage is not there yet on the first call (the saved state is applied before initStage()).
function syncDrawer() {
    const wide = wideLayout.matches;
    if (wide) sheetOpen = false; // the sheet's open state does not outlive the layout
    const shown = wide ? drawerOpen : sheetOpen; // the sheet is out of the page flow, closed or open
    const holder = wide ? drawerBody : drawer; // a closed sheet takes its rail with it
    if (!shown && holder.contains(document.activeElement)) (wide ? drawerToggle : settingsPill).focus();
    drawerBody.inert = !shown;
    drawer.inert = !wide && !sheetOpen; // F or Refresh must not press a button nobody sees
    drawerToggle.setAttribute('aria-expanded', shown);
    settingsPill.setAttribute('aria-expanded', sheetOpen);
    drawer.classList.toggle('closed', !shown);
    sheetBackdrop.classList.toggle('open', sheetOpen);
    // modal while open: the page behind it is inert
    mapBox.inert = sheetOpen;
    pageHeader.inert = sheetOpen;
    if (sheetOpen) {
        drawer.setAttribute('role', 'dialog');
        drawer.setAttribute('aria-modal', 'true');
        drawer.setAttribute('aria-labelledby', 'tracksTitle');
    } else {
        drawer.removeAttribute('role');
        drawer.removeAttribute('aria-modal');
        drawer.removeAttribute('aria-labelledby');
    }
    if (konvaStage) applyInsets();
}

function toggleDrawer() {
    drawerOpen = !drawerOpen;
    drawerChosen = true;
    saveSettings();
    syncDrawer();
}

function setSheetOpen(open) {
    sheetOpen = open;
    syncDrawer();
    if (open) drawerBody.querySelector('input, button')?.focus(); // the first field
    else settingsPill.focus();
}

// Esc closes the topmost overlay: the calendar and the shortcuts dialog handle their own Esc, then the sheet, and only
// then it resets the replay (the capture phase sees the calendar before it closes itself).
function onSheetEscape(e) {
    if (e.key !== 'Escape' || !sheetOpen || shortcutsDialog.open || document.querySelector('.flatpickr-calendar.open')) return;
    e.preventDefault();
    setSheetOpen(false);
}

// ---------------------------------------------------------------- replay bar toggle

const replayBarToggle = document.getElementById('replayBarToggle');
const replayBody = document.getElementById('replayBarBody');
let replayBarHeight = 0; // the last height the observer saw

// One function of replayBarOpen for hidden, aria-expanded, the collapsed look and the insets (the stage may not be there yet).
function syncReplayBar() {
    if (!replayBarOpen && replayBody.contains(document.activeElement)) replayBarToggle.focus();
    replayBody.hidden = !replayBarOpen;
    replayBarToggle.setAttribute('aria-expanded', replayBarOpen);
    replayBar.classList.toggle('collapsed', !replayBarOpen);
    if (konvaStage) applyInsets();
}

function toggleReplayBar() {
    replayBarOpen = !replayBarOpen;
    saveSettings();
    syncReplayBar();
}

// The bar wraps to 2 or 3 rows with the width of the map: its height is the bottom inset while expanded.
function observeReplayBar() {
    new ResizeObserver(() => {
        if (replayBar.offsetHeight === replayBarHeight) return;
        replayBarHeight = replayBar.offsetHeight;
        if (konvaStage) applyInsets();
    }).observe(replayBar);
}

// A ticked ship shows its captain field; the field keeps what was typed while hidden.
function showCaptainFields() {
    for (const box of shipBoxes) {
        document.getElementById('captain-' + box.value).hidden = !box.checked;
        box.setAttribute('aria-expanded', box.checked);
    }
}

// the controls are the source of truth; drawSettings is what tracks-draw.js reads
function readSettings() {
    const period = Number(periodSlider.value);
    periodValue.textContent = period;
    timeLabels.disabled = period < MIN_TIME_LABEL_PERIOD;
    drawSettings.period = period;
    drawSettings.showSilhouettes = showSilhouettes.checked;
    drawSettings.timeLabels = timeLabels.checked && !timeLabels.disabled;
}

// ---------------------------------------------------------------- messages

const messageBox = document.getElementById('tracksMessage');
const sheetStatus = document.getElementById('sheetStatus');
let resultMessage = '';   // what the last Refresh found, or why it failed
let resultKind = 'info';
let periodNote = '';      // silhouette cap, about the drawing on the map

function renderMessage() {
    const text = [resultMessage, periodNote].filter(Boolean).join('\n');
    // Role first, text second: a role change in the same tick as the text is announced unreliably.
    messageBox.setAttribute('role', resultKind === 'danger' ? 'alert' : 'status');
    messageBox.textContent = text;
    for (const kind of ['info', 'warning', 'danger']) messageBox.classList.toggle('alert-' + kind, kind === resultKind);
    // the open sheet makes the map, and so #tracksMessage, inert: a region inside the sheet carries the result to a screen reader
    sheetStatus.textContent = sheetOpen ? text : '';
}

function setResultMessage(text, kind = 'info') {
    resultMessage = text;
    resultKind = kind;
    renderMessage();
}

function setShipNotes(missingIds) {
    document.querySelectorAll('[data-ship-note]').forEach((note) => {
        note.textContent = missingIds.has(Number(note.dataset.shipNote)) ? 'no data' : '';
    });
}

// "No ... for this range" texts from the server's coverage
function emptyMessage(coverage, from, to) {
    if (coverage.logsFound) {
        const withDate = dayKey(from) !== dayKey(to);
        const text = (date) => formatWall(pickerWallMs(date), withDate);
        return `No positions for the selected ships between ${text(from)} and ${text(to)}. Logs for this period exist.`;
    }
    if (!coverage.historyFrom) return 'No logs have been recorded yet.';
    const day = (iso) => iso.split('-').reverse().join('/');
    return `No logs for this period. Recorded history: ${day(coverage.historyFrom)} – ${day(coverage.historyTo)}.`;
}

// "Data found ..." when the points cover only part of the range (more than a gap short at either end)
function partialMessage(coverage, from, to) {
    const first = wallMs(coverage.firstPoint);
    const last = wallMs(coverage.lastPoint);
    if (first - pickerWallMs(from) <= drawSettings.gapMs && pickerWallMs(to) - last <= drawSettings.gapMs) return '';
    const withDate = dayKey(from) !== dayKey(to);
    return `Data found ${formatWall(first, withDate)} – ${formatWall(last, withDate)}`;
}

// Track lines the server could not parse: without this note a changed log format just looks like missing data.
function unreadableNote(coverage) {
    const n = coverage.unreadableLines;
    return n ? `${n.toLocaleString('en')} log line${n === 1 ? '' : 's'} in this range could not be read — the log format may have changed.` : '';
}

const lines = (...texts) => texts.filter(Boolean).join('\n');

// ---------------------------------------------------------------- drawing

let drawn = false; // at least one point is on the map

function updateButtons() {
    validateRange();
    clearBtn.disabled = loading || (!drawn && resultMessage === '');
    updatePrintButtons();
    drawHint.hidden = drawn;
    for (const control of [playBtn, stopBtn, resetBtn, scrubber]) control.disabled = !drawn;
}

function setLoading(on) {
    loading = on;
    for (const btn of refreshButtons) btn.querySelector('.spinner-border').classList.toggle('d-none', !on);
    updateButtons();
}

// Raise the slider's minimum when the period would give more than the silhouette cap.
function applyPeriodLimit() {
    const {min, fits} = periodLimit();
    periodSlider.min = min;
    periodNote = '';
    if (!fits) {
        periodSlider.value = MAX_PERIOD_S;
        periodNote = `Silhouettes shown every ${MAX_PERIOD_S} s: the range is too long for a shorter period`;
    } else {
        periodSlider.value = Math.max(chosenPeriod, min);
        if (chosenPeriod < min) periodNote = `Period raised to ${min} s: too many silhouettes for this range`;
    }
    readSettings();
    renderMessage();
}

function clearDrawing() {
    setTracks([], null);
    applyPeriodLimit();
    scheduleRedraw(REBUILD_TRACKS);
    drawn = false;
    resetReplay();
    setShipNotes(new Set());
}

function showResult(result, requestedIds, from, to) {
    const withPoints = result.ships.filter((ship) => ship.points.length);
    if (withPoints.length === 0) {
        clearDrawing();
        setShipNotes(new Set(requestedIds));
        setResultMessage(lines(emptyMessage(result.coverage, from, to), unreadableNote(result.coverage)), 'warning');
        return false;
    }
    const colorOf = (id) => shipBoxes.find((box) => Number(box.value) === id).dataset.color;
    setTracks(withPoints, colorOf);
    applyPeriodLimit();
    scheduleRedraw(REBUILD_TRACKS);
    drawn = true;
    drawnFrom = from;
    drawnTo = to;
    [replayStart, replayEnd] = trackSpan();
    resetReplay();
    setShipNotes(new Set(requestedIds.filter((id) => !withPoints.some((ship) => ship.id === id))));
    const note = unreadableNote(result.coverage);
    setResultMessage(lines(partialMessage(result.coverage, from, to), note), note ? 'warning' : 'info');
    return true;
}

// Below the wide layout the page scrolls: after a plain result bring the bottom of the map, where the replay
// bar lies, up to just above the bottom nav (scroll-margin-bottom in tracks.css), otherwise the message that says what went wrong.
// drewNow: this Refresh drew tracks (D12); `drawn` may still hold an earlier drawing.
function revealResult(drewNow) {
    if (wideLayout.matches) return;
    if (sheetOpen && drewNow) setSheetOpen(false); // the sheet would hide the tracks (owner, 2026-12-22)
    if (drawn && resultKind === 'info') document.querySelector('.replay-bar').scrollIntoView({block: 'end'});
    else messageBox.parentElement.scrollIntoView();
}

async function refresh() {
    const ids = shipBoxes.filter((box) => box.checked).map((box) => Number(box.value));
    if (ids.length === 0) {
        setResultMessage('Choose at least one ship.', 'warning');
        revealResult(false);
        updateButtons();
        return;
    }
    const from = fromPicker.selectedDates[0];
    const to = toPicker.selectedDates[0];
    setLoading(true);
    let drewNow = false;
    try {
        const response = await fetchApi(`/tracks/api/points?from=${isoLocal(from)}&to=${isoLocal(to)}&models=${ids.join(',')}`);
        if (response.ok) {
            drewNow = showResult(await response.json(), ids, from, to);
        } else if (response.status === 503) {
            setResultMessage('The server is busy with another track query, try again in a moment.', 'danger');
        } else {
            const body = await response.json().catch(() => ({}));
            setResultMessage(body.message || 'The track query failed.', 'danger');
        }
    } catch (e) {
        console.error('Track query failed:', e);
        setResultMessage('The track query failed.', 'danger');
    } finally {
        setLoading(false);
        revealResult(drewNow);
    }
}

function clear() {
    clearDrawing();
    setResultMessage('');
    updateButtons();
}

// ---------------------------------------------------------------- replay

const SKIP_MS = 10000; // the J / L keys
const MAX_STEP_MS = 250; // a frame step is capped, so a tab coming back from the background does not jump
const playBtn = document.getElementById('playBtn');
const stopBtn = document.getElementById('stopBtn');
const resetBtn = document.getElementById('resetBtn');
const scrubber = document.getElementById('replayScrubber');
let replayStart = 0; // epoch ms: first and last point of the drawn tracks
let replayEnd = 0;
let clockT = 0;      // the replay clock (epoch ms), also while no replay is shown
let playing = false;
let wasPlaying = false; // playing when a scrubber drag began: resumed when the pointer is released
let lastFrameAt = 0;
let animation = 0;

function formatDuration(ms) {
    const seconds = Math.round(ms / 1000);
    if (seconds < 60) return seconds + ' s';
    const minutes = Math.round(seconds / 60);
    return minutes < 60 ? minutes + ' min' : Math.floor(minutes / 60) + ' h ' + minutes % 60 + ' min';
}

// the clock, scrubber, speed readout and Play/Pause look
function showReplayState() {
    const speed = Number(speedSlider.value);
    document.getElementById('speedValue').textContent = 'x' + speed + (drawn ? ' · ' + formatDuration((replayEnd - replayStart) / speed) : '');
    const clock = drawn ? formatWall(wallMs(clockT), true) : '';
    document.getElementById('replayClock').textContent = clock;
    scrubber.value = Math.round((clockT - replayStart) / 1000);
    scrubber.setAttribute('aria-valuetext', clock);
    playBtn.setAttribute('aria-pressed', playing);
    playBtn.querySelector('use').setAttribute('href', playing ? '#i-pause-fill' : '#i-play-fill');
}

function seek(time) {
    clockT = time;
    setPlayT(time);
    showReplayState();
}

function pause() {
    playing = false;
    wasPlaying = false; // Stop/Reset/end of replay during a drag must not resume afterwards
    cancelAnimationFrame(animation);
    showReplayState();
}

function tick() {
    const now = performance.now();
    // speed is read every frame, so changing it while playing does not jump
    seek(Math.min(clockT + Math.min(now - lastFrameAt, MAX_STEP_MS) * Number(speedSlider.value), replayEnd));
    lastFrameAt = now;
    if (clockT >= replayEnd) pause(); else animation = requestAnimationFrame(tick);
}

function play() {
    playing = true;
    lastFrameAt = performance.now();
    seek(clockT >= replayEnd ? replayStart : clockT);
    animation = requestAnimationFrame(tick);
}

function stop() {
    pause();
    seek(replayStart);
}

// ends the replay and shows the static view again
function resetReplay() {
    pause();
    clockT = replayStart;
    scrubber.max = Math.ceil((replayEnd - replayStart) / 1000);
    setPlayT(Infinity);
    showReplayState();
}

function bindReplay() {
    playBtn.addEventListener('click', () => playing ? pause() : play());
    stopBtn.addEventListener('click', stop);
    resetBtn.addEventListener('click', resetReplay);
    let scrubPointer = null; // only the finger that grabbed the scrubber ends the drag, not a second one lifting
    scrubber.addEventListener('pointerdown', (e) => {
        if (scrubPointer !== null) return; // a second finger must not take over the drag or drop the pending resume
        const was = playing;
        pause();
        wasPlaying = was;
        scrubPointer = e.pointerId;
    });
    const endScrub = (e) => {
        if (e.pointerId !== scrubPointer) return;
        scrubPointer = null;
        if (wasPlaying && clockT < replayEnd) play(); // released at the end: stay there, play() would restart from the start
        wasPlaying = false;
    };
    window.addEventListener('pointerup', endScrub, true);
    window.addEventListener('pointercancel', endScrub, true);
    scrubber.addEventListener('input', () => seek(Math.min(replayStart + Number(scrubber.value) * 1000, replayEnd)));
    // APG slider: Page Up/Down move a minute
    scrubber.addEventListener('keydown', (e) => {
        if (e.key !== 'PageUp' && e.key !== 'PageDown') return;
        e.preventDefault();
        scrubber.value = Number(scrubber.value) + (e.key === 'PageUp' ? 60 : -60);
        scrubber.dispatchEvent(new Event('input'));
    });
    speedSlider.addEventListener('input', () => {
        saveSettings();
        showReplayState();
    });
}

// ---------------------------------------------------------------- print

const PRINT_DPI = 300;
const JPEG_QUALITY = 0.92; // keeps a full A4 image at 2-3 MB, under the 10 MB upload limit
// On paper, in millimetres
const PRINT_MM = {line: 0.3, dotRadius: 0.4, outline: 0.3, labelFont: 2, labelGap: 0.75};
let drawnFrom = null; // the range of the drawing on the map, which is what gets printed
let drawnTo = null;

// Renders the print area at PRINT_DPI into a new canvas, fitted into the PDF's image box (the server
// owns that size, the page gets it from the form). The stage is drawn once at scale 1 and the canvas
// scaled by pixelRatio, so the map units are the units of the sizes; the stage is put back before
// anything can repaint, and the layers on the page are not touched.
function renderPrintArea(area) {
    const boxWidthMm = Number(form.dataset.boxWidthMm);
    const boxHeightMm = Number(form.dataset.boxHeightMm);
    const mmPerUnit = Math.min(boxWidthMm / area.width, boxHeightMm / area.height);
    const mapUnits = Object.fromEntries(Object.entries(PRINT_MM).map(([name, mm]) => [name, mm / mmPerUnit]));
    const scale = konvaStage.scale();
    const position = konvaStage.position();
    const replayTime = playT; // the print is always the static view
    setPlayT(Infinity);
    printLayer.visible(false);
    konvaStage.scale({x: 1, y: 1});
    konvaStage.position({x: 0, y: 0});
    encPaperDpi = PRINT_DPI;
    try {
        const canvas = drawWithSizes(mapUnits, () => konvaStage.toCanvas({...area, pixelRatio: mmPerUnit * PRINT_DPI / 25.4}));
        // JPEG has no transparency: where the area reaches past the map it would turn black
        const context = canvas.getContext('2d');
        context.setTransform(1, 0, 0, 1, 0, 0); // Konva leaves its export offset on the context
        context.globalCompositeOperation = 'destination-over';
        context.fillStyle = '#fff';
        context.fillRect(0, 0, canvas.width, canvas.height);
        return canvas;
    } finally {
        encPaperDpi = null;
        konvaStage.scale(scale);
        konvaStage.position(position);
        printLayer.visible(true);
        if (replayTime !== Infinity) setPlayT(replayTime);
    }
}

async function printTracks() {
    // Opened in the click itself: the JPEG below is made asynchronously, and Safari and Firefox
    // treat a window opened after that as an unrequested popup.
    const pdfWindow = window.open('', document.getElementById('pdfForm').target);
    if (!pdfWindow) {
        setResultMessage('The browser blocked the PDF window. Allow pop-ups for this site and press Print again.', 'warning');
        return;
    }
    const area = {x: printFrame.x(), y: printFrame.y(), width: printFrame.width(), height: printFrame.height()};
    exporting = true;
    updatePrintButtons();
    try {
        // An expired session would get a bare 403 in the new tab (stale CSRF token); this sends it through the login instead.
        await fetchApi('/tracks/api/days');
        const blob = await new Promise((resolve) => renderPrintArea(area).toBlob(resolve, 'image/jpeg', JPEG_QUALITY));
        const pdfForm = document.getElementById('pdfForm');
        const file = new DataTransfer();
        file.items.add(new File([blob], 'tracks.jpg', {type: 'image/jpeg'}));
        pdfForm.elements.image.files = file.files;
        pdfForm.elements.from.value = isoLocal(drawnFrom);
        pdfForm.elements.to.value = isoLocal(drawnTo);
        pdfForm.elements.silhouettes.value = drawSettings.showSilhouettes ? drawSettings.period : -1;
        pdfForm.elements.ships.value = tracks.map((track) => track.id).join(',');
        // Posted only here, never saved: a reload clears the names.
        const captains = {};
        for (const track of tracks) {
            const name = document.getElementById('captain-' + track.id).value.trim();
            if (name) captains[track.id] = name;
        }
        pdfForm.elements.captains.value = JSON.stringify(captains);
        pdfForm.elements.widthNm.value = area.width / mapa_x * MODEL_SCALE / NM_METRES;
        pdfForm.submit();
    } catch (e) {
        pdfWindow.close();
        throw e;
    } finally {
        exporting = false;
        updateButtons();
    }
}

function bindControls() {
    for (const btn of refreshButtons) btn.addEventListener('click', refresh);
    clearBtn.addEventListener('click', clear);
    drawerToggle.addEventListener('click', toggleDrawer);
    settingsPill.addEventListener('click', () => setSheetOpen(true));
    sheetCloseBtn.addEventListener('click', () => setSheetOpen(false));
    sheetBackdrop.addEventListener('click', () => setSheetOpen(false));
    document.addEventListener('keydown', onSheetEscape, true);
    replayBarToggle.addEventListener('click', toggleReplayBar);
    wideLayout.addEventListener('change', syncDrawer);
    printBtn?.addEventListener('click', printTracks);
    shipBoxes.forEach((box) => box.addEventListener('change', () => {
        showCaptainFields();
        saveSettings();
    }));
    periodSlider.addEventListener('input', () => {
        chosenPeriod = Number(periodSlider.value);
        readSettings();
        saveSettings();
        scheduleRedraw(REBUILD_SILHOUETTES);
    });
    for (const toggle of [showSilhouettes, timeLabels]) {
        toggle.addEventListener('change', () => {
            readSettings();
            saveSettings();
            scheduleRedraw(REPAINT);
        });
    }
    // 'change', not 'input': re-segmenting a 24 h track per keystroke would stutter
    gapInput.addEventListener('change', () => {
        const gap = Math.min(600, Math.max(1, Math.round(Number(gapInput.value)) || 1));
        gapInput.value = gap;
        setGap(gap);
        applyPeriodLimit();
        saveSettings();
        scheduleRedraw(REBUILD_TRACKS);
    });
}

// ---------------------------------------------------------------- keyboard shortcuts

const SHORTCUTS_KEY = 'tracks.shortcuts';
const shortcutsDialog = document.getElementById('shortcutsDialog');
const shortcutsOn = document.getElementById('shortcutsOn');
let shortcutsEnabled = true;

const press = (btn) => !btn.disabled && btn.getClientRects().length > 0 && !btn.closest('[inert]') && (btn.click(), true); // a hidden button (Print frame on touch) must not act
const goTo = (time) => !scrubber.disabled && (seek(Math.min(Math.max(time, replayStart), replayEnd)), true);
// S and Esc act on the replay itself: with the bar collapsed their buttons are hidden, which press() would refuse.
const stopReplay = () => drawn && (stop(), true);
const replayStatus = document.getElementById('replayStatus');
function resetByKey() {
    if (!drawn) return false;
    resetReplay();
    if (!replayBarOpen) {
        replayStatus.textContent = 'Replay reset';
        setTimeout(() => replayStatus.textContent = '', 3000);
    }
    return true;
}
const nudgeSpeed = (step) => (speedSlider[step](), speedSlider.dispatchEvent(new Event('input')), true);

// The one table behind both the key handler and the help dialog. char: a single-character key, which the user can switch off (WCAG 2.1.4).
const SHORTCUTS = [
    {keys: [' ', 'k', 'K'], label: 'Space, K', what: 'Play / pause', char: true, run: () => press(playBtn)},
    {keys: ['s', 'S'], label: 'S', what: 'Stop', char: true, run: stopReplay},
    {keys: ['j', 'J'], label: 'J', what: 'Back 10 s', char: true, repeat: true, run: () => goTo(clockT - SKIP_MS)},
    {keys: ['l', 'L'], label: 'L', what: 'Forward 10 s', char: true, repeat: true, run: () => goTo(clockT + SKIP_MS)},
    {keys: ['Home'], label: 'Home', what: 'Start', run: () => goTo(replayStart)},
    {keys: ['End'], label: 'End', what: 'End', run: () => goTo(replayEnd)},
    {label: 'Arrows, PgUp, PgDn', what: 'On the focused time slider: 1 s, 1 min'},
    {keys: ['<'], label: '<', what: 'Slower', char: true, repeat: true, run: () => nudgeSpeed('stepDown')},
    {keys: ['>'], label: '>', what: 'Faster', char: true, repeat: true, run: () => nudgeSpeed('stepUp')},
    {keys: ['+', '='], label: '+', what: 'Zoom in', char: true, repeat: true, run: () => press(document.getElementById('zoomInBtn'))},
    {keys: ['-'], label: '-', what: 'Zoom out', char: true, repeat: true, run: () => press(document.getElementById('zoomOutBtn'))},
    {keys: ['0'], label: '0', what: 'Whole map', char: true, run: () => press(document.getElementById('zoomResetBtn'))},
    {keys: ['p', 'P'], label: 'P', what: 'Settings drawer', char: true, run: () => wideLayout.matches ? press(drawerToggle) : (setSheetOpen(true), true)},
    {keys: ['b', 'B'], label: 'B', what: 'Replay bar', char: true, run: () => press(replayBarToggle)},
    {keys: ['f', 'F'], label: 'F', what: 'Place the print frame in the middle of the view', char: true, run: () => press(printFrameBtn)},
    {keys: ['Escape'], label: 'Esc', what: 'Reset the replay', run: resetByKey},
    {keys: ['?'], label: '?', what: 'This help', char: true, run: () => (shortcutsDialog.showModal(), true)}
].filter((s) => printFrameBtn || s.label !== 'F'); // no Print frame shortcut without the button

function onKeydown(e) {
    if (e.defaultPrevented || e.isComposing || e.keyCode === 229 || e.ctrlKey || e.altKey || e.metaKey) return; // AltGr is Ctrl+Alt
    if (sheetOpen) return; // a modal dialog: the page's keys wait (Esc was handled in the capture phase)
    const target = e.target;
    if (target.closest('input:not([type=checkbox], [type=range]), textarea, select, [contenteditable]:not([contenteditable=false]), .flatpickr-calendar, dialog')) return;
    const shortcut = SHORTCUTS.find((s) => s.keys?.includes(e.key));
    if (!shortcut || (shortcut.char && !shortcutsEnabled) || (e.repeat && !shortcut.repeat)) return;
    if (e.key === ' ' && target.closest('button, a[href], input[type=checkbox]')) return;
    if ((e.key === 'Home' || e.key === 'End') && target.matches('input[type=range]')) return; // a slider keeps Home/End
    if (shortcut.run()) e.preventDefault();
}

function setShortcutsEnabled(on) {
    shortcutsEnabled = on;
    shortcutsOn.checked = on;
    for (const btn of document.querySelectorAll('[data-keys]')) {
        if (on) btn.setAttribute('aria-keyshortcuts', btn.dataset.keys); else btn.removeAttribute('aria-keyshortcuts');
    }
}

function bindShortcuts() {
    const list = document.getElementById('shortcutsList');
    for (const s of SHORTCUTS) {
        const row = list.insertRow();
        row.insertCell().appendChild(document.createElement('kbd')).textContent = s.label;
        row.insertCell().textContent = s.what;
    }
    try {
        setShortcutsEnabled(localStorage.getItem(SHORTCUTS_KEY) !== '0');
    } catch (ignored) {
        setShortcutsEnabled(true);
    }
    shortcutsOn.addEventListener('change', () => {
        setShortcutsEnabled(shortcutsOn.checked);
        try {
            localStorage.setItem(SHORTCUTS_KEY, shortcutsOn.checked ? '1' : '0');
        } catch (ignored) { /* private mode: the choice lasts for this page only */ }
    });
    document.getElementById('shortcutsBtn').addEventListener('click', () => shortcutsDialog.showModal());
    document.addEventListener('keydown', onKeydown);
}

// ---------------------------------------------------------------- init

function initStage() {
    // small mouse jitter on a click must not start a pan
    Konva.dragDistance = 3;
    konvaStage = new Konva.Stage({container: 'konvaContainer', width: container.clientWidth, height: container.clientHeight, draggable: true});
    konvaStage.dragBoundFunc((pos) => clampToMap(konvaStage, pos, konvaStage.scaleX()));

    // layers, bottom to top; all but the map and print layers are filled by tracks-draw.js
    const mapLayer = new Konva.Layer({listening: false});
    trackLayer = new Konva.Layer({listening: false});
    silhouetteLayer = new Konva.Layer({listening: false});
    replayLayer = new Konva.Layer({listening: false, visible: false});
    printLayer = new Konva.Layer();
    konvaStage.add(mapLayer, trackLayer, silhouetteLayer, replayLayer, printLayer);

    frameTransformer = new Konva.Transformer({
        keepRatio: true,
        rotateEnabled: false,
        enabledAnchors: ['top-left', 'top-right', 'bottom-left', 'bottom-right'],
        // box is in screen pixels: refuse to shrink the frame to nothing
        boundBoxFunc: (oldBox, newBox) => newBox.width < 30 ? oldBox : newBox
    });
    printLayer.add(frameTransformer);

    showMap(mapLayer, () => MAX_SCALE, () => fitStageToContainer(true));

    setInsets();
    fitStageToContainer(true);
    bindMapControls();
    bindStagePinch(konvaStage, container, zoomAt);
    bindPrintFrame();
}

// The map's height in tracks.css is calc(100svh - --header-h); the top bar wraps to two rows between 992 and ~1100 px.
function setHeaderHeight() {
    document.documentElement.style.setProperty('--header-h', pageHeader.offsetHeight + 'px');
}
setHeaderHeight();
new ResizeObserver(setHeaderHeight).observe(pageHeader);

// Stored page settings first: the drawer and bar state must be known before the first fit.
restoreSettings();
showCaptainFields();
readSettings();
syncDrawer();
syncReplayBar();
initStage();
initPickers();
setGap(Number(gapInput.value));
bindControls();
bindReplay();
bindShortcuts();
showReplayState();
observeReplayBar();

// The container's own box, not window 'resize', as on /chart: iOS Safari may report a stale size,
// or none, on rotation. No loop: the box size comes from CSS, never from the canvas inside it.
let resizeTimeout = null;
new ResizeObserver(() => {
    clearTimeout(resizeTimeout);
    resizeTimeout = setTimeout(refitOnResize, 100);
}).observe(container);
