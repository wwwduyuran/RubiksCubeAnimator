/**
 * RubiksCubeAnimator - 3D Rubik's Cube with formula-driven animation.
 * Renders a 3x3 cube, parses standard notation (R U R' U' etc.) and animates
 * at a configurable TPS. Video export is handled by the Android host using
 * MediaProjection (see ScreenRecordService.kt) - the JS side only plays the
 * animation; the screen capture picks up the rendered frames.
 */

// ---------- Globals ----------
let scene, camera, renderer;
let viewGroup, cubeGroup, pivot;
let cubies = [];

let tps = 3;
let moveQueue = [];
let currentMove = null;
let animStart = 0;
let isAnimating = false;
let greenScreen = false;

const EXPORT_BG = 0x1a1a2e;
const GREEN_BG = 0x00FF00;

// View rotation (user drag)
let rotX = -0.5, rotY = -0.6;
let isDragging = false;
let prevX = 0, prevY = 0;

const COLORS = {
    right:  0xC41E3A, // Red   (+X)
    left:   0xFF5800, // Orange(-X)
    top:    0xFFFFFF, // White (+Y)
    bottom: 0xFFD500, // Yellow(-Y)
    front:  0x009E60, // Green (+Z)
    back:   0x0051BA, // Blue  (-Z)
    inner:  0x1A1A1A, // Black (internal faces)
};

// ---------- Move definitions ----------
// axis: which axis to rotate around
// layer: -1 / 1 for the outer slice (null = whole cube)
// angle: rotation in radians (negative = clockwise from positive axis view)
// wide:  if true, also includes the centre slice (two-layer turn)
const MOVE_DEFS = {};
(function buildMoveDefs() {
    const base = [
        ['R', 'x',  1, -Math.PI / 2],
        ['L', 'x', -1,  Math.PI / 2],
        ['U', 'y',  1, -Math.PI / 2],
        ['D', 'y', -1,  Math.PI / 2],
        ['F', 'z',  1, -Math.PI / 2],
        ['B', 'z', -1,  Math.PI / 2],
    ];
    base.forEach(([letter, axis, layer, cw]) => {
        // Standard face turn (clockwise)
        MOVE_DEFS[letter]       = { axis, layer, angle: cw,        wide: false };
        // Prime (counter-clockwise)
        MOVE_DEFS[letter + "'"] = { axis, layer, angle: -cw,       wide: false };
        // Double (180°)
        MOVE_DEFS[letter + '2'] = { axis, layer, angle:  Math.PI,  wide: false };
        // Wide turn (two layers), lowercase letter
        const wide = letter.toLowerCase();
        MOVE_DEFS[wide]         = { axis, layer, angle: cw,        wide: true };
        MOVE_DEFS[wide + "'"]   = { axis, layer, angle: -cw,       wide: true };
        MOVE_DEFS[wide + '2']   = { axis, layer, angle:  Math.PI,  wide: true };
    });
    // Whole-cube rotations
    ['x', 'y', 'z'].forEach((axis, i) => {
        const angles = [-Math.PI / 2, -Math.PI / 2, -Math.PI / 2]; // all clockwise
        const a = angles[i];
        MOVE_DEFS[axis]       = { axis, layer: null, angle:  a,         whole: true };
        MOVE_DEFS[axis + "'"] = { axis, layer: null, angle: -a,         whole: true };
        MOVE_DEFS[axis + '2'] = { axis, layer: null, angle:  Math.PI,   whole: true };
    });
    // Middle slice turns (M, E, S)
    // M: middle slice along x (between R/L), direction follows L
    // E: middle slice along y (between U/D), direction follows D
    // S: middle slice along z (between F/B), direction follows F
    const middleSlices = [
        ['M', 'x',  Math.PI / 2],
        ['E', 'y',  Math.PI / 2],
        ['S', 'z', -Math.PI / 2],
    ];
    middleSlices.forEach(([letter, axis, cw]) => {
        MOVE_DEFS[letter]       = { axis, layer: 0, angle:  cw,       middle: true };
        MOVE_DEFS[letter + "'"] = { axis, layer: 0, angle: -cw,       middle: true };
        MOVE_DEFS[letter + '2'] = { axis, layer: 0, angle:  Math.PI,  middle: true };
    });
})();

// ---------- Three.js setup ----------
function init() {
    const container = document.getElementById('container');
    const w = container.clientWidth || window.innerWidth;
    const h = container.clientHeight || window.innerHeight;

    scene = new THREE.Scene();
    scene.background = new THREE.Color(0x1a1a2e);

    camera = new THREE.PerspectiveCamera(40, w / h, 0.1, 100);
    camera.position.set(6, 5, 8);
    camera.lookAt(0, 0, 0);

    renderer = new THREE.WebGLRenderer({
        antialias: true,
        alpha: false,
    });
    renderer.setSize(w, h);
    renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2));
    container.appendChild(renderer.domElement);

    // Lighting
    scene.add(new THREE.AmbientLight(0xffffff, 0.65));
    const dir = new THREE.DirectionalLight(0xffffff, 0.7);
    dir.position.set(6, 10, 8);
    scene.add(dir);
    const dir2 = new THREE.DirectionalLight(0xffffff, 0.3);
    dir2.position.set(-6, -4, -8);
    scene.add(dir2);

    // viewGroup holds the view rotation; cubeGroup stays at identity so that
    // layer selection by integer position always works correctly.
    viewGroup = new THREE.Group();
    scene.add(viewGroup);

    cubeGroup = new THREE.Group();
    viewGroup.add(cubeGroup);

    pivot = new THREE.Group();
    cubeGroup.add(pivot);

    createCube();
    setupControls();
    window.addEventListener('resize', onResize);
    animate();
}

// ---------- Build the 3x3 cube ----------
function createCube() {
    const s = 0.96; // cubie size (gap shows as black)
    for (let x = -1; x <= 1; x++) {
        for (let y = -1; y <= 1; y++) {
            for (let z = -1; z <= 1; z++) {
                const mats = [
                    new THREE.MeshLambertMaterial({ color: x ===  1 ? COLORS.right  : COLORS.inner }),
                    new THREE.MeshLambertMaterial({ color: x === -1 ? COLORS.left   : COLORS.inner }),
                    new THREE.MeshLambertMaterial({ color: y ===  1 ? COLORS.top    : COLORS.inner }),
                    new THREE.MeshLambertMaterial({ color: y === -1 ? COLORS.bottom : COLORS.inner }),
                    new THREE.MeshLambertMaterial({ color: z ===  1 ? COLORS.front  : COLORS.inner }),
                    new THREE.MeshLambertMaterial({ color: z === -1 ? COLORS.back   : COLORS.inner }),
                ];
                const geo = new THREE.BoxGeometry(s, s, s);
                const cubie = new THREE.Mesh(geo, mats);
                cubie.position.set(x, y, z);

                // Black edge lines for the classic look
                const edges = new THREE.EdgesGeometry(geo);
                cubie.add(new THREE.LineSegments(
                    edges, new THREE.LineBasicMaterial({ color: 0x000000 })
                ));

                cubeGroup.add(cubie);
                cubies.push(cubie);
            }
        }
    }
}

function disposeCube() {
    for (const c of cubies) {
        if (c.parent) c.parent.remove(c);
        c.geometry.dispose();
        if (Array.isArray(c.material)) c.material.forEach(m => m.dispose());
        c.children.forEach(ch => {
            if (ch.geometry) ch.geometry.dispose();
            if (ch.material) ch.material.dispose();
        });
    }
    cubies = [];
    // Clear any leftovers in pivot
    while (pivot.children.length) pivot.remove(pivot.children[0]);
}

function resetCube() {
    disposeCube();
    createCube();
    moveQueue = [];
    currentMove = null;
    isAnimating = false;
    realTimeMode = false;
    lastMoveTime = 0;
    lastMoveInterval = 200;
    currentMoveDuration = 200;
    moveIndex = 0;
    totalMoves = 0;
    setMoveDisplay('');
    setProgress(0);
}

// ---------- Touch / mouse drag to rotate view ----------
function setupControls() {
    const el = renderer.domElement;
    el.addEventListener('mousedown', e => { isDragging = true; prevX = e.clientX; prevY = e.clientY; });
    window.addEventListener('mousemove', e => {
        if (!isDragging) return;
        rotY += (e.clientX - prevX) * 0.01;
        rotX += (e.clientY - prevY) * 0.01;
        rotX = Math.max(-1.4, Math.min(1.4, rotX));
        prevX = e.clientX; prevY = e.clientY;
    });
    window.addEventListener('mouseup', () => { isDragging = false; });

    el.addEventListener('touchstart', e => {
        if (e.touches.length === 1) {
            isDragging = true;
            prevX = e.touches[0].clientX;
            prevY = e.touches[0].clientY;
        }
    }, { passive: true });
    el.addEventListener('touchmove', e => {
        if (!isDragging || e.touches.length !== 1) return;
        e.preventDefault();
        rotY += (e.touches[0].clientX - prevX) * 0.01;
        rotX += (e.touches[0].clientY - prevY) * 0.01;
        rotX = Math.max(-1.4, Math.min(1.4, rotX));
        prevX = e.touches[0].clientX;
        prevY = e.touches[0].clientY;
    }, { passive: false });
    el.addEventListener('touchend', () => { isDragging = false; });
}

let resizeTimer = null;
function onResize() {
    if (resizeTimer) clearTimeout(resizeTimer);
    resizeTimer = setTimeout(function() {
        const c = document.getElementById('container');
        const w = c.clientWidth, h = c.clientHeight;
        if (w > 0 && h > 0) {
            camera.aspect = w / h;
            camera.updateProjectionMatrix();
            renderer.setSize(w, h);
        }
    }, 100);
}

// ---------- Animation loop ----------
function easeInOutQuad(t) {
    return t < 0.5 ? 2 * t * t : 1 - Math.pow(-2 * t + 2, 2) / 2;
}

let realTimeMode = false;
let lastMoveTime = 0;        // timestamp of last smart cube move
let lastMoveInterval = 200;  // ms between last two moves, default 200ms (5 TPS)
let currentMoveDuration = 200; // ms duration for the currently animating move

function animate() {
    requestAnimationFrame(animate);

    viewGroup.rotation.x = rotX;
    viewGroup.rotation.y = rotY;

    if (currentMove) {
        const now = performance.now();
        const duration = currentMoveDuration;
        const t = Math.min((now - animStart) / duration, 1);
        pivot.rotation[currentMove.axis] = currentMove.totalAngle * easeInOutQuad(t);

        if (t >= 1) {
            pivot.rotation[currentMove.axis] = currentMove.totalAngle;
            finishMove();
        }
    }

    renderer.render(scene, camera);
}

// ---------- Move execution ----------
function getAffectedCubies(def) {
    if (def.whole) return cubies.slice();
    const axis = def.axis;
    const layer = def.layer;
    return cubies.filter(c => {
        const pos = Math.round(c.position[axis]);
        if (def.middle) {
            return pos === 0;
        }
        if (def.wide) {
            // Two slices: the named outer slice + the centre slice
            return (layer === 1 && (pos === 1 || pos === 0)) ||
                   (layer === -1 && (pos === -1 || pos === 0));
        }
        return pos === layer;
    });
}

function startMove(moveStr) {
    const def = MOVE_DEFS[moveStr];
    if (!def) {
        // Skip unknown move
        nextMove();
        return;
    }
    const affected = getAffectedCubies(def);
    // Attach affected cubies to the pivot (preserves world transform)
    for (const c of affected) {
        pivot.attach(c);
    }
    currentMove = {
        axis: def.axis,
        totalAngle: def.angle,
        moveStr: moveStr,
    };

    if (realTimeMode) {
        // In real-time mode, use the actual interval between smart cube moves
        // as the animation duration. If queue is building up, speed up to catch up.
        const queueLen = moveQueue.length;
        if (queueLen >= 3) {
            // Queue building up — use shorter duration to catch up
            currentMoveDuration = Math.max(60, lastMoveInterval * 0.5);
        } else {
            currentMoveDuration = Math.max(60, Math.min(600, lastMoveInterval));
        }
    } else {
        // Formula playback mode — use fixed TPS
        currentMoveDuration = 1000 / tps;
    }

    animStart = performance.now();
    setMoveDisplay(moveStr);
    moveIndex++;
    setProgress(moveIndex / totalMoves);
    if (window.Android) Android.onProgress(moveIndex, totalMoves);
}

function finishMove() {
    // Bake rotation: reparent cubies from pivot back to cubeGroup
    // Update full world matrix chain to ensure attach() is accurate
    cubeGroup.updateMatrixWorld(true);
    pivot.updateMatrixWorld();
    const children = pivot.children.slice();
    for (const c of children) {
        cubeGroup.attach(c);
    }
    pivot.rotation.set(0, 0, 0);
    // Snap positions to integers to avoid drift
    for (const c of children) {
        c.position.x = Math.round(c.position.x);
        c.position.y = Math.round(c.position.y);
        c.position.z = Math.round(c.position.z);
        // Snap rotation to nearest 90 degrees to prevent floating point drift
        c.rotation.x = Math.round(c.rotation.x / (Math.PI / 2)) * (Math.PI / 2);
        c.rotation.y = Math.round(c.rotation.y / (Math.PI / 2)) * (Math.PI / 2);
        c.rotation.z = Math.round(c.rotation.z / (Math.PI / 2)) * (Math.PI / 2);
        c.updateMatrix();
    }
    currentMove = null;
    nextMove();
}

let totalMoves = 0;
let moveIndex = 0;
function nextMove() {
    if (moveQueue.length > 0) {
        const m = moveQueue.shift();
        startMove(m);
    } else {
        isAnimating = false;
        setMoveDisplay('');
        setProgress(0);
        onAnimationComplete();
    }
}

// ---------- Formula parsing ----------
function parseFormula(formula) {
    // Split on whitespace. Each token like R, R', R2, r, x, y', z2, etc.
    const tokens = formula.trim().split(/\s+/).filter(t => t.length > 0);
    const invalid = [];
    const valid = [];
    for (const t of tokens) {
        if (MOVE_DEFS[t]) {
            valid.push(t);
        } else {
            invalid.push(t);
        }
    }
    return { valid, invalid };
}

// ---------- Public API (called from Android via evaluateJavascript) ----------
function setTps(value) {
    tps = Math.max(1, Math.min(20, value));
}

function setGreenScreen(enabled) {
    greenScreen = !!enabled;
    if (scene) {
        scene.background = new THREE.Color(greenScreen ? GREEN_BG : EXPORT_BG);
    }
}

let exportView = false;
function setExportView(enabled) {
    exportView = !!enabled;
    const moveEl = document.getElementById('moveDisplay');
    const progEl = document.getElementById('progressBar');
    const infoEl = document.getElementById('exportInfo');
    if (moveEl) moveEl.style.display = exportView ? 'none' : '';
    if (progEl) progEl.style.display = exportView ? 'none' : '';
    if (infoEl) infoEl.style.display = exportView ? 'none' : '';
    if (greenScreen) {
        document.body.style.background = exportView ? '#00FF00' : '';
    }
}

// Plays the formula animation. Used both for plain playback and for video
// export (the Android side starts the screen recorder first, then calls this).
function startPlay(formula) {
    if (isAnimating && !realTimeMode) return;
    const { valid, invalid } = parseFormula(formula);
    if (invalid.length > 0) {
        if (window.Android) Android.onError('Unrecognized moves: ' + invalid.join(', '));
        return;
    }
    if (valid.length === 0) {
        if (window.Android) Android.onError('No valid moves in formula');
        return;
    }
    realTimeMode = false;
    moveQueue = valid.slice();
    totalMoves = valid.length;
    moveIndex = 0;
    isAnimating = true;
    if (window.Android) Android.onAnimationStart();
    nextMove();
}

function queueMove(moveStr) {
    const def = MOVE_DEFS[moveStr];
    if (!def) {
        return;
    }
    realTimeMode = true;
    // Track actual interval between smart cube moves
    const now = performance.now();
    if (lastMoveTime > 0) {
        lastMoveInterval = now - lastMoveTime;
    }
    lastMoveTime = now;
    moveQueue.push(moveStr);
    if (!isAnimating) {
        isAnimating = true;
        nextMove();
    }
}

function queueMoves(moveArray) {
    if (!Array.isArray(moveArray) || moveArray.length === 0) return;
    realTimeMode = true;
    // Track actual interval between smart cube moves
    const now = performance.now();
    if (lastMoveTime > 0) {
        lastMoveInterval = now - lastMoveTime;
    }
    lastMoveTime = now;
    let added = 0;
    for (const m of moveArray) {
        if (MOVE_DEFS[m]) {
            moveQueue.push(m);
            added++;
        }
    }
    if (added > 0 && !isAnimating) {
        isAnimating = true;
        nextMove();
    }
}

// ---------- Animation completion ----------
function onAnimationComplete() {
    if (window.Android) Android.onAnimationComplete();
}

// ---------- UI helpers ----------
function setMoveDisplay(text) {
    const el = document.getElementById('moveDisplay');
    if (el) el.textContent = text;
}

function setProgress(frac) {
    const el = document.getElementById('progressBar');
    if (el) el.style.width = (frac * 100) + '%';
}

// ---------- Init ----------
window.addEventListener('load', init);
