// The chart map raster, shared by /chart and /tracks. Plain globals, loaded before the page script.

// Map coordinates: positions, hulls and tracks all live in this 2666 x 4000 space.
const MAP_WIDTH = 2666;
const MAP_HEIGHT = 4000;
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
