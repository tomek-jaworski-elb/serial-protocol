// The illustrated map of /about. The ships and their routes are invented; the map below them is drawn by the code of
// /chart (map-image.js, enc-chart.js). The chapter in the middle of the screen (data-view) decides what the map shows.
(() => {
    // Invented routes per ship id, in map coordinates and on the water, with the speed shown beside the ship.
    const ROUTES = {
        1: {path: 'M1150 560 C1300 420 1480 480 1560 640 S1580 900 1480 1020', knots: '6.2'},
        2: {path: 'M1240 2250 C1100 2100 1120 1850 1200 1650 S1230 1400 1180 1250', knots: '4.8'},
        3: {path: 'M780 1700 C850 1850 930 1950 1060 1980 S1250 2080 1330 2200', knots: '5.5'},
        4: {path: 'M1560 2460 C1640 2600 1700 2700 1790 2800 S1930 3000 1970 3120', knots: '3.9'},
        5: {path: 'M1320 760 C1240 900 1200 1000 1130 1120', knots: '3.0'},
        6: {path: 'M2260 3560 C2180 3400 2080 3300 1960 3230 S1800 3090 1720 2980', knots: '7.1'}
    };
    const FIRST_FOLLOWED_ID = '2';
    const RECEIVER = {x: 330, y: 960}; // by the port
    // Ships look as on /chart (chart-script.js): the hull of ship-hulls.yml in the scale of the map close in, an arrow of
    // constant size on the screen where that hull is too small to see, and a fade between these two map scales.
    const ARROW = 'M0 -6.7 L4 5.3 L0 2.7 L-4 5.3 Z'; // screen pixels
    const ARROW_ONLY_SCALE = 0.4;
    const HULL_ONLY_SCALE = 0.9;
    const TRAIL_PX = 2;
    const OUTLINE_PX = 1;
    const FOLLOW_SCALE = 1.4; // map scale of the follow chapter on every screen; must show hulls, not arrows
    const TRACK_SHARE_PER_S = 0.22; // ships move at a steady speed
    const EASE_PER_S = 3.2;         // the camera and the fading ease out

    // at: how far along the route; trail: share of the route left visible behind the ship.
    // follow: camera on the followed ship; signal: lines to the receiver; labels: name, heading and speed (0 or 1).
    const VIEWS = {
        lake: {at: 0.45, trail: 0.12, follow: 0, signal: 0, labels: 0},
        live: {at: 0.72, trail: 0.4, follow: 0, signal: 0, labels: 1},
        follow: {at: 0.93, trail: 0.5, follow: 1, signal: 0, labels: 0},
        replay: {at: 1, trail: 1, follow: 0, signal: 0, labels: 0},
        signal: {at: 1, trail: 0.25, follow: 0, signal: 1, labels: 0}
    };
    const STATUS = {
        lake: () => 'Silm Lake',
        live: () => 'Six ships under way',
        follow: () => 'Following ' + followed.name,
        replay: () => 'Replaying an exercise',
        signal: () => 'About one report a second'
    };

    const box = document.getElementById('aboutMap');
    const svg = document.getElementById('aboutShips');
    const status = document.getElementById('aboutStatus');
    const play = document.getElementById('aboutPlay');
    const seek = document.getElementById('aboutSeek');
    const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');

    const world = add('g', {}, svg);
    const labels = add('g', {}, svg);
    const signals = add('g', {}, world);
    const ships = [...document.querySelectorAll('#aboutPick button')].filter((b) => ROUTES[b.dataset.ship]).map(createShip);
    add('circle', {cx: RECEIVER.x, cy: RECEIVER.y, r: 46, fill: '#0d3b46'}, signals);

    const stage = new Konva.Stage({container: 'aboutChart', width: box.clientWidth, height: box.clientHeight, listening: false});
    const mapLayer = new Konva.Layer({listening: false});
    stage.add(mapLayer);

    let viewName = null;
    let target = {...VIEWS.lake};
    const now = {...VIEWS.lake, at: 0.3};
    let followed = ships.find((ship) => ship.button.dataset.ship === FIRST_FOLLOWED_ID) || ships[0];
    // What is left of the camera's way from the ship followed before; runs down to 0.
    const pan = {x: 0, y: 0, angle: 0};
    let running = false;
    let lastFrame = 0;

    function add(tag, attributes, parent) {
        const element = document.createElementNS('http://www.w3.org/2000/svg', tag);
        for (const [name, value] of Object.entries(attributes)) element.setAttribute(name, value);
        return parent.appendChild(element);
    }

    function createShip(button) {
        const {name, color, ship: id} = button.dataset;
        const track = add('path', {d: ROUTES[id].path, fill: 'none', stroke: color}, world);
        const {scale, shipParams} = SHIP_HULLS[id];
        // The angles of this page are map angles, so the compass correction of the shared function is taken back.
        const corners = computeShipVerticesForKonva(0, 0, scale, -ANGLE_CORRECTION, ...shipParams);
        const shape = {fill: color, stroke: '#0d3b46'};
        return {
            button, name, track,
            knots: ROUTES[id].knots,
            length: track.getTotalLength(),
            hull: add('polygon', {points: corners.join(' '), ...shape}, world),
            arrow: add('path', {d: ARROW, ...shape, 'stroke-width': OUTLINE_PX}, world),
            signal: add('line', {stroke: '#2f7de0', 'stroke-width': 7, 'stroke-dasharray': '18 22', x2: RECEIVER.x, y2: RECEIVER.y}, signals),
            label: add('text', {'font-size': 12, 'font-weight': 600, fill: '#0d3b46', stroke: '#fff', 'stroke-width': 3, 'paint-order': 'stroke'}, labels)
        };
    }

    function positionOf(ship) {
        const along = ship.length * now.at;
        const {x, y} = ship.track.getPointAtLength(along);
        const behind = ship.track.getPointAtLength(Math.max(0, along - 8));
        return {x, y, along, angle: Math.atan2(x - behind.x, behind.y - y) * 180 / Math.PI};
    }

    const mix = (from, to, share) => from + (to - from) * share;
    const isPlaying = () => viewName === 'replay' && now.at < target.at;

    // The ships are SVG and the map below them is a Konva layer; both get the same camera.
    function camera() {
        const ship = positionOf(followed);
        const whole = Math.min(stage.width() / mapBounds.width, stage.height() / mapBounds.height);
        return {
            x: stage.width() / 2,
            y: stage.height() * mix(0.5, 0.58, now.follow),
            scale: mix(whole, FOLLOW_SCALE, now.follow),
            rotation: -(ship.angle + pan.angle) * now.follow,
            offsetX: mix(mapBounds.x + mapBounds.width / 2, ship.x + pan.x, now.follow),
            offsetY: mix(mapBounds.y + mapBounds.height / 2, ship.y + pan.y, now.follow)
        };
    }

    function draw() {
        const {scale, ...view} = camera();
        world.setAttribute('transform', `translate(${view.x} ${view.y}) scale(${scale}) rotate(${view.rotation}) translate(${-view.offsetX} ${-view.offsetY})`);
        mapLayer.setAttrs({...view, scaleX: scale, scaleY: scale});
        mapLayer.batchDraw();
        signals.setAttribute('opacity', now.signal);
        labels.setAttribute('opacity', now.labels);
        for (const ship of ships) drawShip(ship, view, scale);
        play.textContent = isPlaying() ? 'Pause' : 'Play'; // in every chapter: the button may still be on the screen
        if (viewName === 'replay') seek.value = now.at * 100;
    }

    function drawShip(ship, view, scale) {
        const {x, y, along, angle} = positionOf(ship);
        const trail = Math.min(along, ship.length * now.trail);
        const place = `translate(${x} ${y}) rotate(${angle})`;
        const hullShare = Math.max(0, Math.min(1, (scale - ARROW_ONLY_SCALE) / (HULL_ONLY_SCALE - ARROW_ONLY_SCALE)));
        ship.hull.setAttribute('transform', place);
        ship.hull.setAttribute('stroke-width', OUTLINE_PX / scale);
        ship.hull.setAttribute('opacity', hullShare);
        ship.arrow.setAttribute('transform', `${place} scale(${1 / scale})`);
        ship.arrow.setAttribute('opacity', 1 - hullShare);
        ship.track.setAttribute('stroke-width', TRAIL_PX / scale);
        ship.track.setAttribute('stroke-dasharray', `0 ${along - trail} ${trail} ${ship.length}`);
        ship.signal.setAttribute('x1', x);
        ship.signal.setAttribute('y1', y);
        if (now.labels < 0.01) return;
        // Labels keep their size, so they live outside the zoomed group. No view with labels turns the map.
        const heading = String(Math.round(angle + 360) % 360).padStart(3, '0');
        ship.label.textContent = `${ship.name} ${heading}° ${ship.knots} kn`;
        const left = view.x + (x - view.offsetX) * scale;
        const fits = left + 14 + ship.label.getComputedTextLength() < stage.width();
        ship.label.setAttribute('x', fits ? left + 14 : left - 14);
        ship.label.setAttribute('text-anchor', fits ? 'start' : 'end');
        ship.label.setAttribute('y', view.y + (y - view.offsetY) * scale + 4);
    }

    // Runs only while something moves: an idle page costs nothing.
    function animate(time) {
        const seconds = Math.min(0.05, (time - lastFrame) / 1000);
        lastFrame = time;
        const eased = Math.min(1, seconds * EASE_PER_S);
        let moving = false;
        for (const key of Object.keys(now)) {
            const gap = target[key] - now[key];
            now[key] += key === 'at' ? Math.sign(gap) * Math.min(Math.abs(gap), seconds * TRACK_SHARE_PER_S) : gap * eased;
            if (Math.abs(gap) > 0.001) moving = true;
        }
        for (const key of Object.keys(pan)) {
            pan[key] *= 1 - eased;
            if (Math.abs(pan[key]) > 0.5) moving = true; else pan[key] = 0;
        }
        if (!moving) Object.assign(now, target);
        draw();
        running = moving;
        if (moving) requestAnimationFrame(animate);
    }

    function wake() {
        if (running) return;
        running = true;
        lastFrame = performance.now();
        requestAnimationFrame(animate);
    }

    function show(name) {
        if (viewName === name) return;
        viewName = name;
        target = {...VIEWS[name]};
        status.textContent = STATUS[name]();
        if (reducedMotion.matches) {
            Object.assign(now, target);
            draw();
            return;
        }
        if (name === 'replay') now.at = 0;
        wake();
    }

    function follow(ship) {
        const from = positionOf(followed);
        const to = positionOf(ship);
        if (viewName === 'follow' && !reducedMotion.matches) {
            pan.x += from.x - to.x;
            pan.y += from.y - to.y;
            pan.angle = ((pan.angle + from.angle - to.angle) % 360 + 540) % 360 - 180; // the short way round
        }
        followed = ship;
        for (const {button} of ships) button.setAttribute('aria-pressed', button === ship.button);
        show('follow');
        status.textContent = STATUS.follow();
        draw();
        wake();
    }

    for (const ship of ships) ship.button.addEventListener('click', () => follow(ship));
    followed.button.setAttribute('aria-pressed', 'true');

    play.addEventListener('click', () => {
        if (isPlaying()) {
            target.at = now.at;
        } else {
            const from = viewName === 'replay' && now.at < 1 ? now.at : 0;
            show('replay');
            now.at = from;
            target.at = 1;
            wake(); // also with reduced motion: the visitor asked for it
        }
        draw();
    });

    seek.addEventListener('input', () => {
        const at = seek.value / 100;
        show('replay');
        now.at = target.at = at;
        draw();
        wake();
    });

    showMap(mapLayer, () => 3, draw);
    // Fires once at the start as well, which draws the first picture
    new ResizeObserver(() => {
        stage.size({width: box.clientWidth, height: box.clientHeight});
        draw();
    }).observe(box);
    // The chapter that crosses the middle of the screen
    const reading = new IntersectionObserver((entries) => {
        for (const entry of entries) if (entry.isIntersecting) show(entry.target.dataset.view);
    }, {rootMargin: '-50% 0px -49% 0px'});
    document.querySelectorAll('.about-step').forEach((step) => reading.observe(step));
})();
