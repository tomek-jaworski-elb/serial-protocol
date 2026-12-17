// The ENC chart (chart.enc.file, served by /enc-chart) drawn as vectors into one Konva shape. Plain globals, loaded after
// ship-geometry.js and map-image.js. The look is simplified on purpose, it is not S-52: docs/enc-map-plan.md.

// Scale denominator of the chart at stage scale 1, about 1570: metres per map unit / metres per CSS pixel.
const ENC_DENOMINATOR = 1 / mapa_x / 0.000264583;
const ENC_LAND = '#f4e8bf';
// S-57 COLOUR codes
const ENC_COLOURS = {1: '#fff', 2: '#000', 3: '#d8232a', 4: '#1d9a44', 5: '#2b6cd4', 6: '#e8c400', 7: '#8a8a8a', 11: '#f08020'};
// iOS draws nothing on a canvas of more than 16 777 216 pixels.
const ENC_MAX_PICTURE_PIXELS = 16e6;

// Areas and lines from bottom to top; line widths and dashes in screen pixels.
const ENC_SHAPES = [
    ['UNSARE', {fill: '#bfe0f2'}],
    ['DEPARE', {fill: (o) => o.depth >= 3 ? '#e3f3fb' : o.depth >= 2 ? '#bfe0f2' : '#8cc6e6'}],
    ['DEPCNT', {stroke: '#6f9fbf', width: 0.7}],
    ['LNDARE', {fill: ENC_LAND, stroke: '#444', width: 0.7}],
    ['COALNE', {stroke: '#222', width: 1.4}],
    ['SLCONS', {stroke: '#222', width: 1.3}],
    ['PONTON', {fill: '#c9a36b', stroke: '#333', width: 0.7}],
    ['LOKBSN', {fill: '#a9cfe3', stroke: '#333', width: 0.7}],
    ['BUISGL', {fill: '#b9a58c', stroke: '#333', width: 0.7}],
    ['BRIDGE', {fill: '#999', stroke: '#333', width: 0.7}],
    ['PYLONS', {fill: '#777', stroke: '#222', width: 0.7}],
    ['GATCON', {fill: '#666', stroke: '#222', width: 0.7}],
    ['FAIRWY', {stroke: '#a33aa3', width: 1, dash: [6, 4]}],
    ['CANALS', {stroke: '#a33aa3', width: 1, dash: [6, 4]}],
    ['RECTRC', {stroke: '#a33aa3', width: 1}],
    ['NAVLNE', {stroke: '#555', width: 1, dash: [7, 4]}],
    ['RESARE', {stroke: '#a33aa3', width: 1, dash: [2, 3]}],
    ['ACHARE', {stroke: '#a33aa3', width: 1, dash: [10, 5]}]
];
// Point symbols from bottom to top, drawn in screen pixels around 0,0 and scaled by encSymbolSize(). They are never skipped for overlapping.
const ENC_SYMBOLS = [
    ['LIGHTS', encLight], ['MORFAC', encPost], ['OBSTRN', encObstruction],
    ['BOYLAT', encBuoy], ['BOYSPP', encBuoy], ['BOYSAW', encBuoy], ['BOYCAR', encBuoy], ['BOYISD', encBuoy],
    ['BCNLAT', encBeacon], ['BCNSPP', encBeacon], ['BCNSAW', encBeacon], ['BCNCAR', encBeacon], ['BCNISD', encBeacon]
];
// Whose name wins when two would overlap.
const ENC_NAME_ORDER = ['SEAARE', 'LOKBSN', 'FAIRWY', 'LNDARE', 'PONTON', 'BOYSPP', 'BOYSAW', 'BCNSPP', 'BOYLAT', 'BCNLAT',
    'BCNSAW', 'BOYCAR', 'BCNCAR', 'BOYISD', 'BCNISD', 'RESARE', 'ACHARE', 'SLCONS', 'GATCON', 'BRIDGE', 'BUISGL', 'MORFAC',
    'RECTRC', 'LIGHTS'];

function encBuoy(g, o) {
    g.beginPath();
    g.arc(0, 0, 4, 0, 2 * Math.PI);
    encPaint(g, ENC_COLOURS[o.colour] || '#777', '#000', 0.8);
}

function encBeacon(g, o) {
    g.beginPath();
    g.moveTo(0, -4.8);
    g.lineTo(4, 3.2);
    g.lineTo(-4, 3.2);
    g.closePath();
    encPaint(g, ENC_COLOURS[o.colour] || '#777', '#000', 0.8);
}

function encLight(g, o) {
    g.beginPath();
    g.moveTo(0, 0);
    g.lineTo(9, 13);
    g.lineTo(13, 9);
    g.closePath();
    encPaint(g, ENC_COLOURS[o.colour] || '#a0a', '#333', 0.4);
}

function encPost(g) {
    g.beginPath();
    g.rect(-2, -2, 4, 4);
    encPaint(g, '#333', '#000', 0.4);
}

function encObstruction(g) {
    g.beginPath();
    g.arc(0, 0, 5, 0, 2 * Math.PI);
    g.setLineDash([1.5, 1.5]);
    encPaint(g, '#8cc6e6', '#000', 1);
    g.setLineDash([]);
    g.beginPath();
    g.moveTo(-3, 0);
    g.lineTo(3, 0);
    g.moveTo(0, -3);
    g.lineTo(0, 3);
    g.stroke();
}

function encPaint(g, fill, stroke, width) {
    g.fillStyle = fill;
    g.fill();
    g.strokeStyle = stroke;
    g.lineWidth = width;
    g.stroke();
}

// Fills the page's map layer: the ENC chart when the server has one (refit() is called once it has enlarged mapBounds),
// otherwise, or when it cannot be loaded, the map image.
function showMap(layer, maxScale, refit) {
    if (!ENC_CHART) {
        showMapImage(layer);
        return;
    }
    loadEncChart()
        .then((chart) => {
            mapBounds = chart.bounds;
            addEncChart(layer, chart, maxScale);
            refit();
        })
        .catch((err) => {
            console.error('ENC chart loading failed, showing the map image:', err);
            document.getElementById('encChartError').hidden = false;
            showMapImage(layer);
        });
}

function showMapImage(layer) {
    loadMapImage(MAP_IMAGE_SOURCES)
        .then((image) => {
            layer.add(new Konva.Image({image, x: 0, y: 0, width: MAP_WIDTH, height: MAP_HEIGHT, listening: false}));
            layer.batchDraw();
        })
        .catch(reportMapLoadError);
}

// Rejects when the chart cannot be fetched or read; the page then shows the map image.
async function loadEncChart() {
    const response = await fetch('/enc-chart');
    if (!response.ok) throw new Error('/enc-chart answered ' + response.status);
    return prepareEncChart(await response.json());
}

// Lake metres to map coordinates, plus everything that does not depend on the view.
function prepareEncChart(json) {
    const objects = {};
    for (const [name, layer] of Object.entries(json)) {
        objects[name] = layer.objects.map((o) => ({...prepareEncObject(o), mark: layer.group === 'marks'}));
    }
    // Whole lake: the map image's area, grown to whatever lies in the water. Land runs on past it.
    let [left, top, right, bottom] = [0, 0, MAP_WIDTH, MAP_HEIGHT];
    for (const [name, list] of Object.entries(objects)) {
        if (name === 'LNDARE') continue;
        for (const {box} of list) {
            left = Math.min(left, box[0] - 30);
            top = Math.min(top, box[1] - 30);
            right = Math.max(right, box[2] + 30);
            bottom = Math.max(bottom, box[3] + 30);
        }
    }
    // Land that leaves the area ends at the edge of the chart sheet, which is not a shore: no outline.
    for (const o of objects.LNDARE || []) {
        o.cutBySheet = o.box[0] < left || o.box[1] < top || o.box[2] > right || o.box[3] > bottom;
    }
    return {
        objects,
        labels: encLabels(objects),
        bounds: {x: left, y: top, width: right - left, height: bottom - top}
    };
}

// box = [left, top, right, bottom] in map coordinates; path = the line or the rings of an area.
function prepareEncObject(o) {
    const stride = o.type === 'P' ? o.parts[0].length : 2;
    const box = [Infinity, Infinity, -Infinity, -Infinity];
    const parts = o.parts.map((part) => {
        const out = part.slice();
        for (let i = 0; i < out.length; i += stride) {
            const {x, y} = getScaledPoints(part[i + 1], part[i]);
            out[i] = x;
            out[i + 1] = y;
            box[0] = Math.min(box[0], x);
            box[1] = Math.min(box[1], y);
            box[2] = Math.max(box[2], x);
            box[3] = Math.max(box[3], y);
        }
        return out;
    });
    const prepared = {...o, parts, box, colour: parseInt(o.colour, 10)};
    if (o.type !== 'P') {
        prepared.path = new Path2D();
        for (const part of parts) {
            prepared.path.moveTo(part[0], part[1]);
            for (let i = 2; i < part.length; i += 2) prepared.path.lineTo(part[i], part[i + 1]);
            if (o.type === 'A') prepared.path.closePath();
        }
    }
    return prepared;
}

// Every text of the chart, most important first: an overlapping later one is skipped. Soundings go from the shallowest,
// so a skipped number never hides a shallower spot behind a deeper one.
function encLabels(objects) {
    const names = [];
    for (const name of ENC_NAME_ORDER) {
        const ofClass = (objects[name] || []).filter((o) => o.name).map((o) => {
            const size = o.type === 'A' ? Math.sqrt((o.box[2] - o.box[0]) * (o.box[3] - o.box[1])) : 0;
            const part = o.parts[0];
            const middle = Math.floor(part.length / 4) * 2;
            const [x, y] = o.type === 'A' ? encInsidePoint(o) : o.type === 'L' ? [part[middle], part[middle + 1]] : part;
            return {
                text: o.name, x, y, dy: o.type === 'P' ? -11 : 0, max: o.nameMax, size,
                // an area too small on the screen to carry its name
                minScale: o.type === 'A' && name !== 'PONTON' ? 40 / size : 0,
                font: name === 'SEAARE' ? '13px system-ui' : '11px system-ui', colour: '#12304a'
            };
        });
        names.push(...ofClass.sort((a, b) => b.size - a.size));
    }
    const depth = (part, value, max, dy) => ({
        text: value.toFixed(1), x: part[0], y: part[1], dy, max, minScale: 0, depth: value, font: '11px system-ui', colour: '#3a5570'
    });
    const obstructions = (objects.OBSTRN || []).filter((o) => o.type === 'P' && o.depth !== undefined)
        .map((o) => depth(o.parts[0], o.depth, o.max, -12));
    const soundings = (objects.SOUNDG || []).flatMap((o) => o.parts.map((part) => depth(part, part[2], o.max, 0)));
    return [...names, ...obstructions, ...soundings.sort((a, b) => a.depth - b.depth)];
}

// A point inside an area: the middle of the widest stretch of it along its horizontal middle line.
function encInsidePoint({parts, box}) {
    const y = (box[1] + box[3]) / 2;
    const crossings = [];
    for (const ring of parts) {
        for (let i = 0; i < ring.length; i += 2) {
            const j = (i + 2) % ring.length;
            if ((ring[i + 1] > y) !== (ring[j + 1] > y)) {
                crossings.push(ring[i] + (y - ring[i + 1]) * (ring[j] - ring[i]) / (ring[j + 1] - ring[i + 1]));
            }
        }
    }
    crossings.sort((a, b) => a - b);
    let best = [box[0], box[2]];
    for (let i = 0; i + 1 < crossings.length; i += 2) {
        if (i === 0 || crossings[i + 1] - crossings[i] > best[1] - best[0]) best = [crossings[i], crossings[i + 1]];
    }
    return [(best[0] + best[1]) / 2, y];
}

// Set while the page is drawn for printing: the paper is then a screen of this many dots per inch, so its own scale
// decides which details appear and sizes become millimetres. Null = the screen.
let encPaperDpi = null;

// Marks (buoys, beacons, obstructions) are on every print, whatever its scale.
function encShown(o, denominator) {
    return !(o.max < denominator) || (encPaperDpi !== null && o.mark);
}

// Adds the chart to a layer as one shape. maxScale() is the page's largest zoom: everything is drawn there.
// Drawing the geometry on every frame of follow mode costs twice the CPU and 250 MB more than copying a picture of it,
// so it is kept in an off-screen canvas until the zoom changes or the view leaves it. While the zoom is changing the
// picture is stretched, and it is drawn sharp once the zoom rests.
function addEncChart(layer, chart, maxScale) {
    const picture = document.createElement('canvas');
    let drawn = null; // {x, y, width, height} of the picture in map coordinates, its scale, ratio, density, denominator
    let resting = false;
    let restTimer = null;
    let lastScale = 0;

    layer.add(new Konva.Shape({
        listening: false,
        sceneFunc: (context) => {
            const g = context._context;
            // an exception in here would stop Konva from ever drawing the layer again, and an empty picture cannot be copied
            if (!g.canvas.width || !g.canvas.height) return;
            const ratio = encPaperDpi === null ? context.canvas.getPixelRatio() : encPaperDpi / 96;
            const m = g.getTransform(); // map coordinates to canvas pixels, rotation included
            const scale = Math.hypot(m.a, m.b) / ratio;
            const denominator = scale >= maxScale() * (1 - 1e-6) ? 0 : ENC_DENOMINATOR / scale;
            const rotated = Math.abs(m.b) > 1e-9;
            const view = encView(m, g.canvas);

            if (encPaperDpi !== null) {
                // straight onto the print: sharp, and the screen's picture stays as it is
                const area = {x: view[0], y: view[1], width: view[2] - view[0], height: view[3] - view[1]};
                g.save();
                drawEncGeometry(g, chart, area, scale, ratio, denominator);
                drawEncLabels(g, chart, m, ratio, scale, denominator);
                g.restore();
                return;
            }

            const usable = drawn && drawn.ratio === ratio && scale < drawn.scale * 2
                && view[0] >= drawn.x && view[1] >= drawn.y
                && view[2] <= drawn.x + drawn.width && view[3] <= drawn.y + drawn.height;
            // a rotation leaves the scale with a rounding error, hence no exact comparison
            let sharp = usable && Math.abs(drawn.scale / scale - 1) < 1e-6 && (drawn.denominator === 0) === (denominator === 0);
            if (!usable || (!sharp && resting)) {
                drawn = drawEncPicture(picture, chart, view, scale, ratio, denominator, rotated, g.canvas);
                sharp = true;
            }
            if (sharp) {
                // also after zooming back to the picture's own scale: nothing is left to sharpen
                resting = false;
                clearTimeout(restTimer);
                restTimer = null;
            } else if (restTimer === null || Math.abs(lastScale / scale - 1) > 1e-6) {
                // only a zoom puts the sharp picture off: following a ship moves the chart all the time
                clearTimeout(restTimer);
                restTimer = setTimeout(() => {
                    resting = true;
                    layer.batchDraw();
                }, 250);
            }
            lastScale = scale;
            g.save();
            if (rotated || !sharp) {
                g.drawImage(picture, drawn.x, drawn.y, drawn.width, drawn.height);
            } else {
                // whole pixels, or the copy would be blurred
                g.setTransform(1, 0, 0, 1, Math.round(m.a * drawn.x + m.e), Math.round(m.d * drawn.y + m.f));
                g.drawImage(picture, 0, 0, picture.width / drawn.density * ratio, picture.height / drawn.density * ratio);
            }
            g.setTransform(ratio, 0, 0, ratio, 0, 0);
            drawEncLabels(g, chart, m, ratio, scale, denominator);
            g.restore();
        }
    }));
}

// Map coordinates of the canvas: the box around its four corners.
function encView(m, canvas) {
    const inverse = m.inverse();
    const corners = [[0, 0], [canvas.width, 0], [0, canvas.height], [canvas.width, canvas.height]]
        .map(([x, y]) => inverse.transformPoint({x, y}));
    const xs = corners.map((p) => p.x);
    const ys = corners.map((p) => p.y);
    return [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)];
}

// Draws the geometry around the view with some room to move. A turning chart needs the diagonal in both directions.
function drawEncPicture(picture, chart, view, scale, ratio, denominator, rotated, canvas) {
    const diagonal = Math.hypot(canvas.width, canvas.height);
    const width = rotated ? diagonal : canvas.width;
    const height = rotated ? diagonal : canvas.height;
    const fit = Math.sqrt(ENC_MAX_PICTURE_PIXELS / (width * height));
    const margin = Math.max(1.05, Math.min(1.25, fit));
    const density = ratio * Math.min(1, fit / margin); // picture pixels per CSS pixel, less than ratio when the limit is hit
    const pixelWidth = Math.ceil(width * margin * density / ratio);
    const pixelHeight = Math.ceil(height * margin * density / ratio);
    // setting a canvas size allocates it again, even when it is the same
    if (picture.width !== pixelWidth || picture.height !== pixelHeight) {
        picture.width = pixelWidth;
        picture.height = pixelHeight;
    }
    const k = scale * density;
    const drawn = {width: pixelWidth / k, height: pixelHeight / k, scale, ratio, density, denominator};
    drawn.x = (view[0] + view[2] - drawn.width) / 2;
    drawn.y = (view[1] + view[3] - drawn.height) / 2;

    drawEncGeometry(picture.getContext('2d', {alpha: false}), chart, drawn, scale, density, denominator);
    return drawn;
}

// Fills the canvas of g with the given area of the map; density = canvas pixels per CSS pixel.
function drawEncGeometry(g, chart, area, scale, density, denominator) {
    const k = scale * density;
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.fillStyle = ENC_LAND;
    g.fillRect(0, 0, g.canvas.width, g.canvas.height);
    const edge = 20 / scale; // a symbol reaches past its point
    const visible = (o) => encShown(o, denominator) && o.box[0] <= area.x + area.width + edge && o.box[2] >= area.x - edge
        && o.box[1] <= area.y + area.height + edge && o.box[3] >= area.y - edge;

    g.setTransform(k, 0, 0, k, -area.x * k, -area.y * k);
    for (const [name, style] of ENC_SHAPES) {
        for (const o of chart.objects[name] || []) {
            if (!o.path || !visible(o)) continue;
            if (style.fill && o.type === 'A') {
                g.fillStyle = typeof style.fill === 'function' ? style.fill(o) : style.fill;
                g.fill(o.path, 'evenodd');
            }
            if (style.stroke && !o.cutBySheet) {
                g.strokeStyle = style.stroke;
                g.lineWidth = style.width / scale;
                g.setLineDash((style.dash || []).map((length) => length / scale));
                g.stroke(o.path);
            }
        }
    }
    g.setLineDash([]);
    const size = density * encSymbolSize(scale);
    for (const [name, draw] of ENC_SYMBOLS) {
        for (const o of chart.objects[name] || []) {
            if (o.type !== 'P' || !visible(o)) continue;
            for (const part of o.parts) {
                g.setTransform(size, 0, 0, size, (part[0] - area.x) * k, (part[1] - area.y) * k);
                draw(g, o);
            }
        }
    }
}

function encSymbolSize(scale) {
    return Math.min(1.6, Math.max(0.7, 0.6 + scale * 0.35));
}

// Always upright and of constant size, in CSS pixels of the canvas. A text that would cover a symbol or another text
// is skipped, so they thin out by themselves.
function drawEncLabels(g, chart, m, ratio, scale, denominator) {
    const width = g.canvas.width / ratio;
    const height = g.canvas.height / ratio;
    const size = encSymbolSize(scale);
    const taken = [];
    // read once: every read of a DOMMatrix field is a call into the browser, and there are thousands of points
    const {a, b, c, d, e, f} = m;
    for (const [name] of ENC_SYMBOLS) {
        if (name === 'LIGHTS') continue;
        for (const o of chart.objects[name] || []) {
            if (o.type !== 'P' || !encShown(o, denominator)) continue;
            const [mapX, mapY] = o.parts[0];
            const x = (a * mapX + c * mapY + e) / ratio;
            const y = (b * mapX + d * mapY + f) / ratio;
            if (x > -20 && y > -20 && x < width + 20 && y < height + 20) taken.push([x, y, 4 * size, 4 * size]);
        }
    }
    g.setTransform(1, 0, 0, 1, 0, 0);
    for (const label of chart.labels) {
        if (label.max < denominator || scale < label.minScale) continue;
        const x = (a * label.x + c * label.y + e) / ratio;
        const y = (b * label.x + d * label.y + f) / ratio + label.dy * size;
        if (x < -80 || y < -20 || x > width + 80 || y > height + 20) continue;
        if (label.ratio !== ratio) {
            label.picture = encTextPicture(label, ratio);
            label.ratio = ratio;
        }
        const picture = label.picture;
        const half = picture.width / ratio / 2;
        if (taken.some((box) => Math.abs(box[0] - x) < box[2] + half && Math.abs(box[1] - y) < box[3] + 8)) continue;
        taken.push([x, y, half, 8]);
        g.drawImage(picture, Math.round(x * ratio - picture.width / 2), Math.round(y * ratio - picture.height / 2));
    }
}

// A text with its halo, drawn once and then copied: outlined text was the slowest part of a frame on a phone. The same
// few dozen depths make up most of the labels, so there are not many pictures.
const encTextPictures = new Map();

function encTextPicture({text, font, colour}, ratio) {
    const key = [text, font, colour, ratio].join('|');
    let picture = encTextPictures.get(key);
    if (!picture) {
        picture = document.createElement('canvas');
        // drawn by the CPU: on the GPU Chrome lost parts of letters in canvases this small
        const g = picture.getContext('2d', {willReadFrequently: true});
        g.font = font;
        picture.width = Math.ceil((g.measureText(text).width + 6) * ratio);
        picture.height = Math.ceil(20 * ratio);
        // the new size has reset the context
        g.setTransform(ratio, 0, 0, ratio, picture.width / 2, picture.height / 2);
        g.font = font;
        g.textAlign = 'center';
        g.textBaseline = 'middle';
        g.lineWidth = 2.5;
        g.lineJoin = 'round';
        g.strokeStyle = '#ffffffb0';
        g.strokeText(text, 0, 0);
        g.fillStyle = colour;
        g.fillText(text, 0, 0);
        encTextPictures.set(key, picture);
    }
    return picture;
}
