// The chart map raster, shared by /chart, /tracks and /about. Plain globals, loaded before the page script.

// Map coordinates: positions, hulls and tracks all live in this 2666 x 4000 space.
const MAP_WIDTH = 2666;
const MAP_HEIGHT = 4000;
// The area zoom and pan keep on the screen. An ENC chart (enc-chart.js) is larger than the image.
let mapBounds = {x: 0, y: 0, width: MAP_WIDTH, height: MAP_HEIGHT};

// Stage pixels covered by page chrome (right: a drawer, bottom: a bar). Only /tracks sets it; a global because the
// stage's dragBoundFunc reaches clampToMap too.
let mapInsets = {right: 0, bottom: 0};

// The smallest zoom: the whole map fits the uncovered part of the stage.
function wholeMapScale(stage) {
    return Math.min((stage.width() - mapInsets.right) / mapBounds.width, (stage.height() - mapInsets.bottom) / mapBounds.height);
}

// The nearest stage position that keeps the map covering the uncovered viewport; centred in it when the map is smaller.
function clampToMap(stage, pos, scale) {
    const along = (viewport, start, length, wanted) => {
        const free = viewport - length * scale;
        const edge = free >= 0 ? free / 2 : Math.min(0, Math.max(free, wanted + start * scale));
        return edge - start * scale;
    };
    return {
        x: along(stage.width() - mapInsets.right, mapBounds.x, mapBounds.width, pos.x),
        y: along(stage.height() - mapInsets.bottom, mapBounds.y, mapBounds.height, pos.y)
    };
}
// MAP_IMAGE_URL (set by the page) is the external map from chart.map.file; no fallback to the bundled one then.
// Bundled: modern formats first, JPG as last-resort fallback
const MAP_IMAGE_SOURCES = MAP_IMAGE_URL ? [MAP_IMAGE_URL] : [
    '/img/MapaSilm_2666x4000.avif',
    '/img/MapaSilm_2666x4000.webp',
    '/img/MapaSilm_2666x4000.jpg'
];

// a failed load: reveal the page's #mapLoadError notice; the reason goes to the console
function reportMapLoadError(err) {
    console.error('Map image loading failed:', err);
    const notice = document.getElementById('mapLoadError');
    if (notice) {
        notice.hidden = false;
    }
}

// try each source in order, resolve with the first that loads
function loadMapImage(sources) {
    return new Promise((resolve, reject) => {
        const tryNext = (index) => {
            if (index >= sources.length) {
                reject(new Error('Unable to load map image: ' + sources.join(', ')));
                return;
            }
            const img = new Image();
            img.onload = () => resolve(img);
            img.onerror = () => tryNext(index + 1);
            img.src = sources[index];
        };
        tryNext(0);
    });
}
