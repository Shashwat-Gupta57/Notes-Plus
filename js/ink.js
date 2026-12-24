// What the pages with the ink line share: one clock for everything that moves, sharp canvases, the ruled
// paper, the pen, and headings that write themselves. Everything draws only while it's on screen, and
// holds still when the system asks for less motion.
window.Ink = (function () {
  const $ = (s, e = document) => e.querySelector(s), $$ = (s, e = document) => [...e.querySelectorAll(s)];
  const calm = matchMedia('(prefers-reduced-motion: reduce)').matches;
  const clamp = (v, a = 0, b = 1) => Math.min(b, Math.max(a, v));
  const ease = t => t * t * (3 - 2 * t);
  const css = (n, e = document.documentElement) => getComputedStyle(e).getPropertyValue(n).trim();
  const SVG = 'http://www.w3.org/2000/svg';
  const pointer = { x: -9999, y: -9999, u: 0, v: 0 }; // Where the mouse is; u, v from -1 to 1, eased.

  // ------------------------------------------------------------ one clock for all
  const parts = []; // {el, frame(time, rect), on}
  const watch = new IntersectionObserver(es => es.forEach(e => { parts.filter(p => p.el === e.target).forEach(p => { p.on = e.isIntersecting; }); wake(); }), { rootMargin: '15% 0px' });
  let running = false, still = 0;
  function part(el, frame) { parts.push({ el, frame, on: false }); watch.observe(el); }
  function wake() { still = 0; if (!running) { running = true; requestAnimationFrame(tick); } }
  function tick(now) {
    const tu = pointer.x < -999 ? 0 : pointer.x / innerWidth * 2 - 1, tv = pointer.x < -999 ? 0 : pointer.y / innerHeight * 2 - 1;
    pointer.u += (tu - pointer.u) * .06;
    pointer.v += (tv - pointer.v) * .06;
    const live = parts.filter(p => p.on);
    const rects = live.map(p => p.el.getBoundingClientRect()); // Read everything, then write.
    live.forEach((p, i) => p.frame(calm ? 0 : now / 1000, rects[i]));
    // With less motion asked for, a few frames after each scroll are enough.
    running = live.length > 0 && (!calm || still++ < 3);
    if (running) requestAnimationFrame(tick);
  }
  addEventListener('scroll', wake, { passive: true });
  if (!calm && matchMedia('(hover: hover)').matches) addEventListener('pointermove', e => { pointer.x = e.clientX; pointer.y = e.clientY; }, { passive: true });

  /** A canvas kept at the screen's sharpness: returns its 2D context, cleared, in CSS pixels. */
  const sizes = new WeakMap();
  new ResizeObserver(() => wake()).observe(document.body);
  function fresh(c) {
    const w = c.clientWidth, h = c.clientHeight, r = Math.min(2, devicePixelRatio || 1), k = w + 'x' + h + '@' + r;
    if (sizes.get(c) !== k) { sizes.set(c, k); c.width = w * r; c.height = h * r; }
    const g = c.getContext('2d');
    g.setTransform(r, 0, 0, r, 0, 0);
    g.clearRect(0, 0, w, h);
    return [g, w, h];
  }
  const colour = {};
  const colours = () => { Object.assign(colour, { nib: css('--nib'), ink: css('--ink'), rule: css('--rule'), night: css('--night'), nightRule: css('--rule', $('.night')) }); wake(); };
  colours();
  addEventListener('np-theme', colours);

  // -------------------------------------------- ruled paper that gives under the mouse
  function rules(canvas, gap, first, tone) {
    part(canvas.parentElement, (t, box) => {
      const [g, w, h] = fresh(canvas), mx = pointer.x - box.left, my = pointer.y - box.top;
      const top = Math.max(0, -box.top - 60), end = Math.min(h, innerHeight - box.top + 60), step = gap();
      g.strokeStyle = colour[tone];
      g.lineWidth = 1.25;
      g.beginPath();
      for (let y = first() % step; y < end; y += step) {
        if (y < top) continue;
        for (let x = 0; x <= w + 20; x += 20) {
          const dx = (x - mx) / 210, dy = (y - my) / 120;
          const by = Math.sin(x * .0042 + t * .7 + y * .011) * 3.2 * (calm ? 0 : 1) + dy * 46 * Math.exp(-dx * dx - dy * dy);
          x ? g.lineTo(x, y + by) : g.moveTo(x, y + by);
        }
      }
      g.stroke();
    });
  }

  /** The pen itself, its point at (x, y). */
  function pen(g, x, y, s, tilt) {
    g.save();
    g.translate(x, y);
    g.rotate(tilt);
    g.scale(s, s);
    g.fillStyle = colour.ink;
    g.beginPath();
    g.moveTo(0, 0);
    g.lineTo(13, -36); g.lineTo(13, -118); g.quadraticCurveTo(13, -130, 0, -130); g.quadraticCurveTo(-13, -130, -13, -118); g.lineTo(-13, -36);
    g.closePath();
    g.fill();
    g.fillStyle = colour.nib;
    g.fillRect(-13, -50, 26, 7);
    g.restore();
  }

  // ------------------------------------------------------------------- headings
  // Measured, not watched: to an IntersectionObserver a heading still clipped away is never on screen.
  let unwritten = $$('h2');
  function write() {
    unwritten = unwritten.filter(h => {
      const r = h.getBoundingClientRect(), seen = r.top < innerHeight * .88; // Or already passed, in one quick flick.
      if (seen) h.classList.add('written');
      return !seen;
    });
  }
  document.documentElement.classList.add('drawing'); // Only now: a script that never ran must not leave them hidden.
  addEventListener('scroll', write, { passive: true });
  addEventListener('resize', write);
  addEventListener('load', write);
  write();

  return { $, $$, calm, clamp, ease, css, SVG, pointer, part, wake, fresh, colour, rules, pen };
})();
