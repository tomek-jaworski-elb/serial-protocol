// Ship geometry shared by /chart and /tracks, so both draw the same hulls and place
// positions with the same calibration. Plain globals, loaded before the page script.
// /about needs only the calibration, for enc-chart.js; it defines no SHIP_HULLS.

const mapa_x = 2.407; /// było 2.4   = kalibracja mapy

// The chart is a 1:24 model chart: its own "Nm" bar is a full-scale nautical mile (1852 m / 24 = 77.17 m on the lake = 185.7 px).
const MODEL_SCALE = 24;
const NM_METRES = 1852;

// SHIP_HULLS (hull size per ship id) is defined by the page from ship-hulls.yml, before this file loads.

// Telemetry position (metres) to map pixels.
function getScaledPoints(oldX, oldY) {
    const staticShift_y = 506;
    const staticShift_x = 64;
    const scaleX = mapa_x;
    const scaleY = mapa_x;
    const y = (-oldX + staticShift_y) * scaleY;
    const x = (oldY + staticShift_x ) * scaleX;
    return {x, y};
}

const ANGLE_CORRECTION = 9; // zgodnie z Twoim oryginalnym kodem

// Shared rotate+translate+flatten step for both the hull and the LOD arrow:
// rotates by (angle + ANGLE_CORRECTION), translates to (x,y), then flattens to
// Konva's [x1,y1,x2,y2,...] point format. Kept in one place so a future change
// to that convention only has to happen once — the ship-list arrow
// (renderShipListArrow) deliberately does NOT use this helper, see the
// comment there for why.
function rotateTranslateFlatten(vertices, angle, x, y) {
    const radians = (angle + ANGLE_CORRECTION) * Math.PI / 180;
    const flat = [];
    for (const v of vertices) {
        flat.push(v.x * Math.cos(radians) - v.y * Math.sin(radians) + x);
        flat.push(v.x * Math.sin(radians) + v.y * Math.cos(radians) + y);
    }
    return flat;
}

// funkcja obliczająca wierzchołki statku (używana dla Konva)
function computeShipVerticesForKonva(x, y, scale, angle, yy, xx, shift) {
    // Twój oryginalny zbiór wierzchołków (bez kopiowania ctx)
    let vertices = [
        {x:       0, y: -0.5*yy + shift*(yy/10)},
        {x:  0.5*xx, y: -0.4*yy + shift*(yy/10)},
        {x:  0.5*xx, y:  0.5*yy + shift*(yy/10)},
        {x: -0.5*xx, y:  0.5*yy + shift*(yy/10)},
        {x: -0.5*xx, y: -0.4*yy + shift*(yy/10)}
    ];

    // Scale
    vertices = vertices.map(vertex => ({ x: vertex.x * scale * 1.1, y: vertex.y * scale }));

    return rotateTranslateFlatten(vertices, angle, x, y);
}
