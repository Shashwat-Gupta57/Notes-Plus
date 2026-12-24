// The home page's one ink line. It leaves the first sentence, turns into each kind of note as you
// scroll, carries a tick between two devices, ties a knot, and closes into the logo.
// Everything here draws only while it's on screen, and holds still when the system asks for less motion.
(function () {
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
  let colour = {};
  const colours = () => { colour = { nib: css('--nib'), ink: css('--ink'), rule: css('--rule'), night: css('--night'), nightRule: css('--rule', $('.night')) }; wake(); };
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

  // ------------------------------------------------------------------------ open
  const hero = $('.hero'), h1 = $('h1', hero), show = $('.show', hero);
  const size = () => parseFloat(getComputedStyle(h1).fontSize);
  let heroGap = 60, heroFirst = 0;
  const heroLine = $('.ink path', hero);
  let heroLen = 0, heroBefore = 0, heroStart = 0;
  function layHero() {
    const o = hero.getBoundingClientRect(), f = size(), r = h1.getBoundingClientRect(), s = show.getBoundingClientRect();
    heroGap = f * .49; heroFirst = r.top - o.top + f * .8375 + 4; // The headline sits on the rules.
    const e = $('.end', h1).getBoundingClientRect(), w = o.width, H = o.height;
    const x = e.right - o.left + f * .1, y = e.top - o.top + e.height * .5 + f * .28, st = s.top - o.top, sh = s.height;
    const X = v => w * v;
    const turn = Math.max(.2, (st - 20 - y - f * 1.7) / (f * 1.4)); // Leaves the loop the way it came in, so there's no corner.
    heroLine.setAttribute('d', w > 860
      ? `M${x} ${y} C${x + f} ${y + f * .3} ${X(.99)} ${y - f * .9} ${X(.95)} ${y + f * .5} C${X(.92)} ${y + f * 1.6} ${X(.74)} ${y + f * 1.5} ${X(.755)} ${y + f * .7} C${X(.77)} ${y} ${X(.9)} ${y + f * .3} ${X(.85)} ${y + f * 1.7} C${X(.85 - .05 * turn)} ${y + f * (1.7 + 1.4 * turn)} ${X(.52)} ${st - 150} ${X(.4)} ${st - 60} C${X(.2)} ${st + 90} ${X(-.09)} ${st + sh * .2} ${X(.02)} ${st + sh * .66} C${X(.1)} ${st + sh * 1.12} ${X(.42)} ${st + sh * .9} ${X(.47)} ${H + 90}`
      : `M${x} ${y} C${X(1)} ${y - 6} ${X(1.07)} ${y + 40} ${X(1.08)} ${y + 190} L${X(1.08)} ${st - 190} C${X(1.08)} ${st - 60} ${X(.86)} ${st - 52} ${X(.6)} ${st - 44} C${X(.24)} ${st - 30} ${X(-.12)} ${st + 40} ${X(.04)} ${st + sh * .8} C${X(.12)} ${st + sh * 1.3} ${X(.5)} ${st + sh * 1.1} ${X(.5)} ${H + 60}`);
    heroLen = heroLine.getTotalLength();
    heroLine.style.strokeDasharray = heroLen + ' ' + heroLen;
    // The part drawn on its own: until the line reaches the product.
    let a = 0, b = heroLen;
    for (let i = 0; i < 14; i++) { const m = (a + b) / 2; heroLine.getPointAtLength(m).y < st - 10 && m < heroLen * .7 ? a = m : b = m; }
    heroBefore = a / heroLen;
    wake();
  }
  rules($('.rules', hero), () => heroGap, () => heroFirst, 'rule');
  $$('.lift').forEach(el => { el.dataset.d = el.dataset.drift || 0; });
  part(hero, (t, box) => {
    if (!heroStart) heroStart = performance.now() + 1500;
    const own = calm ? 1 : ease(clamp((performance.now() - heroStart) / 1900));
    const p = own * heroBefore + (1 - heroBefore) * clamp((-box.top) / (box.height - innerHeight * .75)) * (own === 1 ? 1 : 0);
    heroLine.style.strokeDashoffset = heroLen * (1 - p);
    heroLine.style.visibility = p > 0 ? '' : 'hidden';
    if (calm) return;
    $$('.lift', hero).forEach(el => {
      const d = +el.dataset.d;
      el.style.setProperty('--drift', (-box.top - innerHeight * .4) * d + 'px');
      el.style.setProperty('--px', pointer.u * d * 90 + 'px');
      el.style.setProperty('--ry', pointer.u * 3.2 + 'deg');
      el.style.setProperty('--rx', -pointer.v * 2.4 + 'deg');
    });
  });

  // --------------------------------------------------------- six kinds, one line
  // Each kind is one unbroken stroke in a 600 × 600 square; the line's points travel from one to the next.
  const N = 460;
  const branch = (x, y, bend) => { // From the middle out to an idea, round it, and back again.
    const r = 34, d = Math.hypot(x - 300, y - 300), ux = (x - 300) / d, uy = (y - 300) / d, ex = x - ux * r, ey = y - uy * r;
    const mx = (300 + ex) / 2 - uy * bend, my = (300 + ey) / 2 + ux * bend;
    return `Q${mx} ${my} ${ex} ${ey} A${r} ${r} 0 1 1 ${ex - .1} ${ey + .1} Q${mx} ${my} 300 300`;
  };
  const voice = () => {
    let d = 'M10 300 L75 300';
    for (let i = 0; i < 15; i++) {
      const a = 14 + 190 * Math.abs(Math.sin(i * .9 + .6)) * Math.sin((i + .7) / 15 * Math.PI), x = 75 + i * 30;
      d += ` C${x + 2} ${300 - a} ${x + 13} ${300 - a} ${x + 15} 300 C${x + 17} ${300 + a} ${x + 28} ${300 + a} ${x + 30} 300`;
    }
    return d + ' L590 300';
  };
  const SHAPES = [
    'M14 372C70 362 134 246 130 176C127 134 96 142 93 196L90 374C96 324 122 288 146 292C170 297 160 344 163 362C167 384 194 374 212 352C240 326 262 300 250 284C236 268 212 294 214 330C217 372 256 380 284 344C322 296 344 200 334 172C324 150 304 184 304 250C304 334 308 376 336 372C362 366 392 230 386 176C378 148 356 182 356 250C356 336 360 380 388 372C410 366 418 300 456 290C500 284 504 366 464 374C424 378 418 310 456 290C486 280 520 316 588 288',
    'M60 150L92 184L150 104C176 150 210 146 250 146L520 146C610 150 590 228 500 232L130 240C40 246 28 288 60 306L92 340L150 260C176 306 210 302 250 302L470 302C570 306 560 384 460 388L130 396C40 402 28 444 60 462L92 496L150 416C176 462 210 458 250 458L560 458',
    'M10 396C60 366 110 366 160 392C200 414 236 402 262 374C214 330 220 226 304 214C398 204 440 312 372 372C346 394 296 398 262 374C310 412 350 414 392 394C442 366 500 366 590 398C520 440 470 446 410 462C340 482 280 440 210 462C150 482 110 484 60 470',
    'M300 300' + branch(104, 150, 34) + branch(300, 92, -14) + branch(498, 170, -34) + branch(522, 374, 24) + branch(330, 512, 18) + branch(96, 432, -30) + 'C250 262 352 262 352 300C352 340 250 340 250 300C250 270 280 262 300 262',
    'M118 548L136 366L322 360L336 552L322 360L432 316L446 500L432 316L414 66C360 50 300 52 262 64L280 330L432 316L426 238C376 226 316 230 274 244L268 154C316 138 372 136 420 146L426 238L432 316L280 330L136 366L322 360L330 470L128 470',
    voice(),
  ].map(d => {
    const p = document.createElementNS(SVG, 'path');
    p.setAttribute('d', d);
    const len = p.getTotalLength(), a = new Float32Array(N * 2);
    for (let i = 0; i < N; i++) { const q = p.getPointAtLength(len * i / (N - 1)); a[i * 2] = q.x; a[i * 2 + 1] = q.y; }
    return a;
  });
  const kinds = $('.kinds'), items = $$('.stage li'), reel = $('.reel'), line = $('#line'), K = SHAPES.length;
  let at = 0, shown = 0, active = 0, reelAt = 0;
  const pts = new Float32Array(N * 2);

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

  part(kinds, (t, box) => {
    const room = box.height - innerHeight, s = clamp(-box.top / room) * (K - .35);
    const from = Math.min(K - 1, Math.floor(s)), want = from + (from < K - 1 ? ease(clamp((s - from - .5) / .5)) : 0);
    at += (want - at) * (calm ? 1 : .14);
    const enter = calm ? 1 : clamp((innerHeight * .75 - box.top) / (innerHeight * .8));
    shown += (enter - shown) * (calm ? 1 : .12);

    const now = clamp(Math.round(at), 0, K - 1);
    if (now !== active) { items[active].classList.remove('on'); items[now].classList.add('on'); active = now; items.forEach((li, i) => $('button', li).setAttribute('aria-current', i === now)); }
    reelAt += ((calm ? now : at) - reelAt) * (calm ? 1 : .3);
    reel.style.setProperty('--at', reelAt);

    const [g, w, h] = fresh(line), i0 = Math.min(K - 1, Math.floor(at)), i1 = Math.min(K - 1, i0 + 1), T = at - i0;
    const A = SHAPES[i0], B = SHAPES[i1], k = Math.min(w / 740, h / 640), ox = (w - 690 * k) / 2 + pointer.u * 10, oy = (h - 600 * k) / 2 + pointer.v * 8;
    const talk = clamp(at - (K - 2)); // The last one is sound: it moves like it.
    for (let i = 0; i < N; i++) {
      const u = i / N, m = ease(clamp(T * 1.7 - u * .7)), j = i * 2;
      let x = A[j] + (B[j] - A[j]) * m, y = A[j + 1] + (B[j + 1] - A[j + 1]) * m;
      const loose = Math.sin(m * Math.PI) * 26; // Slack in the thread while it travels.
      if (!calm) {
        y += Math.sin(u * 15 + t * 1.6) * (1.6 + loose);
        x += Math.cos(u * 12 + t * 1.3) * (1.2 + loose * .5);
        y = 300 + (y - 300) * (1 - talk * .5 * (1 + Math.sin(t * 4.2 + u * 19)) / 1.6);
      }
      pts[j] = ox + x * k; pts[j + 1] = oy + y * k;
    }
    const n = Math.max(2, Math.round(N * clamp(shown)));
    g.lineWidth = Math.max(6, 12 * k);
    g.lineCap = g.lineJoin = 'round';
    g.strokeStyle = colour.nib;
    g.beginPath();
    g.moveTo(pts[0], pts[1]);
    for (let i = 1; i < n; i++) g.lineTo(pts[i * 2], pts[i * 2 + 1]);
    if (shown > .01) { g.stroke(); pen(g, pts[n * 2 - 2], pts[n * 2 - 1], Math.max(.62, k), .62 + (calm ? 0 : Math.sin(t * 1.1) * .03 + Math.sin(T * Math.PI) * .25)); }
  });
  items.forEach((li, i) => $('button', li).addEventListener('click', () => {
    const top = kinds.getBoundingClientRect().top + scrollY, room = kinds.offsetHeight - innerHeight;
    scrollTo({ top: top + room * (i + .22) / (K - .35) + 2, behavior: calm ? 'auto' : 'smooth' });
  }));

  // ------------------------------------------------------------- all on one page
  const whole = $('.whole'), wholeLine = $('.ink path', whole);
  let wholeLen = 0;
  function layWhole() {
    const w = whole.offsetWidth, h = whole.offsetHeight;
    const st = $('.shot-col', whole).offsetTop, narrow = w <= 860;
    wholeLine.setAttribute('d', narrow ? `M${w * 1.06} ${st - 40} C${w * .9} ${st + 30} ${w * .5} ${st + 20} ${w * .3} ${(st + h) / 2} S${w * .5} ${h - 10} ${w * 1.06} ${h - 60}` : `M${w * .5} -120 C${w * .5} ${h * .04} ${w * .97} ${h * .02} ${w * .95} ${h * .13} C${w * .93} ${h * .24} ${w * .5} ${h * .12} ${w * .3} ${h * .3} S${w * .1} ${h * .8} ${w * .55} ${h * .86} S${w * .98} ${h * .84} ${w * 1.04} ${h * .97}`);
    wholeLen = wholeLine.getTotalLength();
    wholeLine.style.strokeDasharray = wholeLen + ' ' + wholeLen;
    wake();
  }
  part(whole, (t, box) => {
    const p = clamp((innerHeight * .9 - box.top) / box.height);
    wholeLine.style.strokeDashoffset = calm ? 0 : wholeLen * (1 - p);
    if (!calm) whole.style.setProperty('--grow', .88 + .12 * ease(clamp((innerHeight - box.top) / (innerHeight * 1.1))));
  });

  // -------------------------------------------------------------- in two places
  const pair = $('.pair'), pads = $$('.pad', pair), way = $('.way', pair), run = $('.run', pair);
  let wayLen = 0, flip = false;
  function layPair() {
    const o = pair.getBoundingClientRect(), a = pads[0].getBoundingClientRect(), b = pads[1].getBoundingClientRect();
    const side = b.left > a.right;
    const x1 = side ? a.right - o.left : a.left - o.left + a.width * .3, y1 = side ? a.top - o.top + a.height * .56 : a.bottom - o.top;
    const x2 = side ? b.left - o.left : b.left - o.left + b.width * .6, y2 = side ? b.top - o.top + b.height * .4 : b.top - o.top;
    const dx = x2 - x1, dy = y2 - y1;
    const d = side
      ? `M${x1} ${y1} C${x1 + dx * .45} ${y1 + 70} ${x1 + dx * .75} ${y1 - 20} ${x1 + dx * .55} ${y1 - 74} C${x1 + dx * .36} ${y1 - 116} ${x1 + dx * .28} ${y1 + 8} ${x1 + dx * .6} ${y1 + 10} C${x1 + dx * .8} ${y1 + 8} ${x2 - dx * .16} ${y2} ${x2} ${y2}`
      : `M${x1} ${y1} C${x1} ${y1 + dy * .6} ${x2} ${y2 - dy * .7} ${x2} ${y2}`;
    [way, run].forEach(p => p.setAttribute('d', d));
    wayLen = way.getTotalLength();
    run.style.strokeDasharray = `0 ${wayLen * 2}`;
  }
  pair.addEventListener('change', e => {
    const mine = e.target.closest('.pad'), other = pads.find(p => p !== mine), i = $$('input', mine).indexOf(e.target);
    const twin = $$('input', other)[i], on = e.target.checked, back = mine === pads[1];
    const count = () => pads.forEach(p => { $('small', p).textContent = `${$$('input:checked', p).length} of ${$$('input', p).length} done`; });
    count();
    if (calm) { twin.checked = on; return count(); }
    // A drop of ink takes it across.
    const drop = wayLen * .3;
    run.animate([{ strokeDasharray: `${drop} ${wayLen * 2}`, strokeDashoffset: back ? -wayLen : drop, opacity: 1 }, { strokeDasharray: `${drop} ${wayLen * 2}`, strokeDashoffset: back ? drop : -wayLen, opacity: 1 }],
      { duration: 850, easing: 'cubic-bezier(.45,0,.35,1)' });
    setTimeout(() => { twin.checked = on; count(); }, 640);
  });

  // ------------------------------------------------------------------- the knot
  const quiet = $('.quiet'), knot = $('#knot'), M = 260;
  rules($('.rules', quiet), () => 74, () => 40, 'nightRule');
  let tied = 0;
  part(quiet, (t, box) => {
    const [g, w, h] = fresh(knot), R = Math.min(w, h) * .128;
    tied = calm ? 1 : tied + (clamp((innerHeight * .8 - box.top) / (innerHeight * .95)) - tied) * .09;
    const ry = (calm ? .25 : Math.sin(t * .35) * .45) + pointer.u * .55, rx = -.12 + pointer.v * .45;
    const cy = Math.cos(ry), sy = Math.sin(ry), cx = Math.cos(rx), sx = Math.sin(rx), P = [], n = Math.floor(M * tied);
    for (let i = 0; i <= n + 1; i++) { // A trefoil, turned a little in space.
      const a = i / M * Math.PI * 2 + 2.6, x = Math.sin(a) + 2 * Math.sin(2 * a), y = Math.cos(a) - 2 * Math.cos(2 * a), z = -Math.sin(3 * a) * 1.1;
      const x1 = x * cy + z * sy, z1 = z * cy - x * sy;
      P.push([w * .61 + x1 * R, h * .43 + (y * cx - z1 * sx) * R, z]);
    }
    const thick = Math.max(12, R * .2);
    const strip = (from, to, width, tone, cap) => {
      g.lineWidth = width; g.strokeStyle = tone; g.lineCap = cap; g.lineJoin = 'round';
      g.beginPath();
      for (let i = from; i <= to; i++) i === from ? g.moveTo(P[i][0], P[i][1]) : g.lineTo(P[i][0], P[i][1]);
      g.stroke();
    };
    if (n < 2) return;
    strip(0, n, thick, colour.nib, 'round');
    // Then each stretch that passes over, clearing the paper beside it first.
    for (let i = 0, from = -1; i <= n; i++) {
      const over = P[i][2] > .45;
      if (over && from < 0) from = i;
      if (from >= 0 && (!over || i === n)) {
        if (i - from > 1) { strip(from, i, thick * 2.1, colour.night, 'butt'); strip(Math.max(0, from - 1), Math.min(n, i + 1), thick, colour.nib, i === n || from === 0 ? 'round' : 'butt'); }
        from = -1;
      }
    }
  });

  // -------------------------------------------------------------------- the logo
  const get = $('.get'), mark = $('.mark', get);
  part(get, (t, box) => { mark.style.setProperty('--p', calm ? 1 : ease(clamp((innerHeight * .85 - box.top) / (innerHeight * .85)))); });

  // This visitor's own system comes first.
  const ua = navigator.userAgent, os = /Android/.test(ua) ? 'android' : /Windows/.test(ua) ? 'windows' : /iPhone|iPad|Mac OS/.test(ua) ? 'web' : /Linux/.test(ua) ? 'linux' : 'web';
  const mineRow = $(`[data-os="${os}"]`), mainBtn = $('#main-get');
  mineRow.parentElement.insertBefore(mineRow, $('.row'));
  $('.btn', mineRow).classList.remove('plain');
  if (os === 'web') mainBtn.remove();
  else {
    const src = $('.btn', mineRow);
    mainBtn.firstChild.textContent = 'Get it for ' + { android: 'Android', windows: 'Windows', linux: 'Linux' }[os];
    // Follows the row's own link, which version.json fills in.
    const copy = () => { mainBtn.href = src.href; };
    copy();
    new MutationObserver(copy).observe(src, { attributeFilter: ['href'] });
  }

  // ------------------------------------------------------------------- headings
  const writing = new IntersectionObserver(es => es.forEach(e => { if (e.isIntersecting) { e.target.classList.add('written'); writing.unobserve(e.target); } }), { threshold: 0, rootMargin: '0px 0px -12% 0px' });
  document.documentElement.classList.add('drawing'); // Only now: a script that never ran must not leave them hidden.
  $$('h2').forEach(h => writing.observe(h));

  // ------------------------------------------------------------------- feedback
  const form = $('.tell form'), said = $('output', form), send = $('.btn', form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const f = new FormData(form), message = f.get('message').trim(), email = f.get('email').trim(), now = Date.now();
    said.className = '';
    if (!message) { said.textContent = 'Write a few words first.'; said.className = 'bad'; form.elements.message.focus(); return; }
    send.disabled = true;
    said.textContent = 'Sending…';
    try {
      const who = email ? email.split('@')[0] : '';
      const r = await fetch(`https://notes-plus-88985-default-rtdb.asia-southeast1.firebasedatabase.app/feedback/fb_${now}.json`, {
        method: 'PUT', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ uid: 'web_visitor_' + Math.random().toString(36).slice(2, 10), username: who || 'visitor', displayName: who || 'Web Visitor', email,
          rating: +f.get('rating'), type: f.get('type'), message, platform: 'Website Landing Page', version: window.npVersion || '', ts: now, date: new Date(now).toLocaleDateString() }),
      });
      if (!r.ok) throw new Error('HTTP ' + r.status);
      form.reset();
      said.textContent = 'Sent. Thank you, it goes straight to the person who makes Notes+.';
    } catch (err) {
      said.textContent = 'It wasn’t sent. Check your connection and press Send again; your words are still here.';
      said.className = 'bad';
    }
    send.disabled = false;
  });

  // ---------------------------------------------------------------------- layout
  const lay = () => { layHero(); layWhole(); layPair(); };
  let wait;
  const later = () => { clearTimeout(wait); wait = setTimeout(lay, 120); };
  lay();
  document.fonts.ready.then(lay);
  addEventListener('load', lay);
  new ResizeObserver(later).observe(hero);
  new ResizeObserver(later).observe(whole);
  new ResizeObserver(later).observe(pair);
})();
