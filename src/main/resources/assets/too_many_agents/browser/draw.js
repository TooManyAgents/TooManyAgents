// The player's drawing on this page. Strokes go on one see-through layer over everything, which takes no pointer
// events; the game draws through window.__screenDraw, so the page itself sees none of it. Each stroke keeps to what
// scrolls under where it began - the document, or the nearest scrolling box - so it stays on what it marked. The brush
// is a hard square on the page's own pixels, with no smoothing. The game hears how many strokes there are and where,
// when they change, as scrolling starts and once it settles. Main frame only.
(() => {
  if (window.__screenDraw || window !== window.top) return;
  const WIDTH = 4, ERASER = 8, SETTLE = 100, FAR = 1e5;
  const query = window.cefQuery;
  // Each stroke: its color, the box it scrolls with (null for the document), the boxes that cut it off, its points as
  // whole x, y pairs in its box's content, and where that content's corner was last seen in the viewport.
  let strokes = [], stroke = null, erasing = null, removed = false;
  let host = null, canvas = null, frame = 0, settling = 0, said = '';

  // A box's overflow as its own, of the kinds given. The root's is the viewport's, and so is the body's unless the
  // root has its own.
  const overflows = (e, kinds) => {
    if (e === document.documentElement) return false;
    if (e === document.body && getComputedStyle(document.documentElement).overflow === 'visible') return false;
    const style = getComputedStyle(e);
    return kinds.test(style.overflowX + style.overflowY);
  };
  const scrolls = e => e !== document.scrollingElement && overflows(e, /auto|scroll|overlay/)
    && (e.scrollHeight > e.clientHeight || e.scrollWidth > e.clientWidth);
  const above = e => e.parentElement || e.getRootNode().host;
  const boxAt = (x, y) => {
    for (let e = document.elementFromPoint(x, y); e; e = above(e)) if (scrolls(e)) return e;
    return null;
  };
  // The boxes that cut a stroke off: the one it scrolls with, and every box around that which hides what leaves it.
  const walls = box => {
    const out = [];
    for (let e = box; e; e = above(e)) if (e === box || overflows(e, /hidden|clip|auto|scroll|overlay/)) out.push(e);
    return out;
  };
  // Where a box's content corner is in the viewport now. A box that left the page leaves its strokes on the
  // document, where they were last seen.
  const place = s => {
    if (s.box && !s.box.isConnected) {
      const dx = s.at.x + scrollX, dy = s.at.y + scrollY;
      s.points = s.points.map((v, i) => Math.round(v + (i % 2 ? dy : dx)));
      s.box = null;
      s.walls = [];
    }
    if (!s.box) return s.at = {x: -scrollX, y: -scrollY};
    const r = s.box.getBoundingClientRect();
    return s.at = {x: r.left + s.box.clientLeft - s.box.scrollLeft, y: r.top + s.box.clientTop - s.box.scrollTop};
  };
  // What of the viewport a stroke shows in, as left, top, width and height: the inside of every box that cuts it off.
  const clip = s => {
    let left = 0, top = 0, right = innerWidth, bottom = innerHeight;
    for (const e of s.walls) {
      const r = e.getBoundingClientRect(), x = r.left + e.clientLeft, y = r.top + e.clientTop;
      left = Math.max(left, x); right = Math.min(right, x + e.clientWidth);
      top = Math.max(top, y); bottom = Math.min(bottom, y + e.clientHeight);
    }
    return [left, top, Math.max(0, right - left), Math.max(0, bottom - top)];
  };
  // The part of a line that lies in a box, as two fractions of the way along it, or null when none does.
  const span = (x, y, dx, dy, left, top, right, bottom) => {
    let from = 0, to = 1;
    for (const [d, near, far] of [[dx, left - x, right - x], [dy, top - y, bottom - y]]) {
      if (!d) { if (near > 0 || far < 0) return null; continue; }
      from = Math.max(from, Math.min(near / d, far / d));
      to = Math.min(to, Math.max(near / d, far / d));
    }
    return from <= to ? [from, to] : null;
  };

  const draw = () => {
    frame = 0;
    if (!strokes.length) { host?.remove(); return; }
    if (!host) {
      host = document.createElement('too-many-agents-drawing');
      host.style.cssText = 'all:initial;display:block;position:fixed;left:0;top:0;width:100vw;height:100vh;'
        + 'z-index:2147483647;pointer-events:none';
      canvas = document.createElement('canvas');
      canvas.style.cssText = 'display:block;width:100%;height:100%;image-rendering:pixelated';
      host.attachShadow({mode: 'closed'}).append(canvas);
    }
    if (!host.isConnected) (document.documentElement || document).append(host);
    // One canvas pixel to a page pixel, whatever the screen's detail, so the brush's edges stay hard.
    if (canvas.width !== innerWidth || canvas.height !== innerHeight) { canvas.width = innerWidth; canvas.height = innerHeight; }
    const c = canvas.getContext('2d');
    c.clearRect(0, 0, innerWidth, innerHeight);
    for (const s of strokes) {
      const o = place(s), p = s.points, [cx, cy, cw, ch] = clip(s).map(Math.round);
      const ox = Math.round(o.x) - WIDTH / 2, oy = Math.round(o.y) - WIDTH / 2;
      if (!cw || !ch) continue;
      c.save();
      c.beginPath();
      c.rect(cx, cy, cw, ch);
      c.clip();
      c.fillStyle = s.color;
      // The square brush is stamped a pixel at a time along each straight run between points, where it can show: a
      // run drawn past the page's edge may be far longer than the page.
      for (let i = 0; i < p.length; i += 2) {
        const x = p[i], y = p[i + 1], dx = (p[i + 2] ?? x) - x, dy = (p[i + 3] ?? y) - y, steps = Math.max(Math.abs(dx), Math.abs(dy), 1);
        const seen = span(x + ox, y + oy, dx, dy, cx - WIDTH - 1, cy - WIDTH - 1, cx + cw + 1, cy + ch + 1);
        if (!seen) continue;
        for (let k = Math.ceil(seen[0] * steps), last = Math.floor(seen[1] * steps); k <= last; k++)
          c.fillRect(ox + Math.round(x + dx * k / steps), oy + Math.round(y + dy * k / steps), WIDTH, WIDTH);
      }
      c.restore();
    }
  };
  const redraw = () => { if (!frame) frame = requestAnimationFrame(draw); };

  // The drawing's bounds in the viewport, a stroke's half width around its points, and whether every stroke shows whole.
  const report = changed => {
    let rect = null, inView = true;
    for (const s of strokes) {
      const o = place(s), p = s.points, [cx, cy, cw, ch] = clip(s);
      let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
      for (let i = 0; i < p.length; i += 2) {
        x0 = Math.min(x0, p[i] + o.x); x1 = Math.max(x1, p[i] + o.x);
        y0 = Math.min(y0, p[i + 1] + o.y); y1 = Math.max(y1, p[i + 1] + o.y);
      }
      x0 -= WIDTH / 2; y0 -= WIDTH / 2; x1 += WIDTH / 2; y1 += WIDTH / 2;
      inView &&= x0 >= cx && y0 >= cy && x1 <= cx + cw && y1 <= cy + ch;
      rect = rect ? [Math.min(rect[0], x0), Math.min(rect[1], y0), Math.max(rect[2], x1), Math.max(rect[3], y1)] : [x0, y0, x1, y1];
    }
    if (rect) rect = [Math.floor(rect[0]), Math.floor(rect[1]), Math.ceil(rect[2] - Math.floor(rect[0])), Math.ceil(rect[3] - Math.floor(rect[1]))];
    const where = JSON.stringify({strokes: strokes.length, rect, inView});
    if (!changed && where === said) return;
    said = where;
    query?.({request: 'screen-draw:' + JSON.stringify({strokes: strokes.length, changed, rect, inView})});
  };

  // Whether a point in the viewport is within the eraser of a stroke, where that stroke shows.
  const touches = (s, x, y) => {
    const [cx, cy, cw, ch] = clip(s);
    if (x < cx || y < cy || x > cx + cw || y > cy + ch) return false;
    const o = place(s), p = s.points, reach = (ERASER + WIDTH / 2) ** 2;
    for (let i = 0; i < p.length; i += 2) {
      const ax = p[i] + o.x, ay = p[i + 1] + o.y, dx = (p[i + 2] ?? p[i]) + o.x - ax, dy = (p[i + 3] ?? p[i + 1]) + o.y - ay;
      const t = dx || dy ? Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy))) : 0;
      if ((ax + t * dx - x) ** 2 + (ay + t * dy - y) ** 2 <= reach) return true;
    }
    return false;
  };
  // Erases every stroke along the way from the last erasing point, a couple of pixels at a time, where it crosses the page.
  const erase = (x, y) => {
    const [fx, fy] = erasing;
    erasing = [x, y];
    const steps = Math.max(1, Math.ceil(Math.hypot(x - fx, y - fy) / 2)), reach = ERASER + WIDTH;
    const seen = span(fx, fy, x - fx, y - fy, -reach, -reach, innerWidth + reach, innerHeight + reach);
    if (!seen) return;
    const first = Math.ceil(seen[0] * steps), last = Math.floor(seen[1] * steps);
    const kept = strokes.filter(s => {
      for (let i = first; i <= last; i++) if (touches(s, fx + (x - fx) * i / steps, fy + (y - fy) * i / steps)) return false;
      return true;
    });
    if (kept.length === strokes.length) return;
    strokes = kept;
    removed = true;
    redraw();
  };

  const clear = () => {
    strokes = [];
    stroke = erasing = null;
    draw();
    report(true);
  };

  window.__screenDraw = {
    // color is '' to erase.
    press(x, y, color) {
      if (!color) {
        erasing = [x, y];
        removed = false;
        erase(x, y);
        return;
      }
      const box = boxAt(x, y);
      stroke = {color, box, walls: walls(box), points: []};
      const o = place(stroke);
      stroke.points.push(Math.round(x - o.x), Math.round(y - o.y));
      strokes.push(stroke);
      redraw();
    },
    move(x, y) {
      // A drag toward the horizon lands nowhere near the page.
      if (!(Math.abs(x) + Math.abs(y) < FAR)) return;
      if (erasing) { erase(x, y); return; }
      if (!stroke) return;
      const o = place(stroke);
      stroke.points.push(Math.round(x - o.x), Math.round(y - o.y));
      redraw();
    },
    release() {
      if (stroke || erasing && removed) report(true);
      stroke = erasing = null;
    },
    clear,
  };

  const moved = () => {
    if (!strokes.length) return;
    redraw();
    // Said at once, so a jump is known where it lands, and again when a longer scroll comes to rest.
    if (!settling) report(false);
    clearTimeout(settling);
    settling = setTimeout(() => { settling = 0; report(false); }, SETTLE);
  };
  addEventListener('scroll', moved, {capture: true, passive: true});
  addEventListener('resize', moved);
  // A page kept for going back to comes back without its drawing, as a page loaded afresh would.
  addEventListener('pagehide', () => {
    strokes = [];
    stroke = erasing = null;
    draw();
  });
  // Going to another page without a new document, as single-page apps do, takes the drawing too.
  let path = location.pathname + location.search;
  window.navigation?.addEventListener('currententrychange', () => {
    const now = location.pathname + location.search;
    if (now === path) return;
    path = now;
    if (strokes.length) clear();
  });
})();
