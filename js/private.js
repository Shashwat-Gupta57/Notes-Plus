// The private spaces page. The ink line is a finger here: it sweeps the notes aside, draws the pattern
// that opens a vault, and splits a picture into what you see and what the cloud sees. All of it is a
// demo in the page: nothing is stored or sent.
(function () {
  const { $, $$, calm, clamp, ease, part, wake, fresh, colour, rules, pen } = window.Ink;
  const sleep = ms => new Promise(r => setTimeout(r, ms));

  /** Nine dots in a square of side `s` at (ox, oy), as on the lock screen. */
  const dotsIn = (ox, oy, s) => Array.from({ length: 9 }, (_, i) => ({ x: ox + (i % 3 + .5) * s / 3, y: oy + (Math.floor(i / 3) + .5) * s / 3 }));
  function drawDots(g, dots, hit, tone, r) {
    dots.forEach((d, i) => { g.beginPath(); g.fillStyle = hit.has(i) ? colour.nib : tone; g.arc(d.x, d.y, hit.has(i) ? r * 1.6 : r, 0, 7); g.fill(); });
  }

  // ------------------------------------------------------------- the phone you can try
  const door = $('.door'), phone = $('.try .phone'), face = $('.face', phone), lock = $('.lock', phone), finger = $('#finger');
  const says = $('.try output'), pad = $('canvas', lock), note = $('small', lock), ways = $$('.ways button');
  rules($('.rules', door), () => 62, () => 40, 'rule');
  const HOLD = { photos: 2000, chat: 2000, hidden: 1200 };
  const START = says.textContent;
  const OPEN = {
    photos: 'The photo vault. Whichever lock you draw decides which vault opens.',
    chat: 'The chat. It has its own lock, and never sends a notification.',
    hidden: 'Your hidden notes. They leave the list again when you do.',
  };
  let trail = [], held = 0, kind = null, touched = false, busy = 0, done = false; // busy: the number of the demo playing.

  const show = name => {
    $$('.scr:not(.face)', phone).forEach(s => { const on = s.dataset.is === name; s.classList.toggle('on', on); s.inert = !on; });
    face.inert = !!name;
  };
  const spot = p => { const r = phone.getBoundingClientRect(), o = door.getBoundingClientRect(); $$('.scr', phone).forEach(s => { s.style.setProperty('--x', p.x + o.left - r.left + 'px'); s.style.setProperty('--y', p.y + o.top - r.top + 'px'); }); };
  const mark = k => ways.forEach(b => b.setAttribute('aria-current', b.dataset.go === k));
  function home() { busy++; kind = null; held = 0; trail = []; path = []; done = false; show(null); mark(null); says.textContent = START; wake(); }
  function toLock() {
    done = true;
    if (navigator.vibrate) navigator.vibrate(60);
    spot(trail[trail.length - 1]);
    note.textContent = '';
    path = [];
    show('lock');
    mark(kind);
    says.textContent = 'Draw any pattern of four dots or more. Here, every pattern is right.';
    held = 0; trail = [];
    wake();
  }
  const at = e => { const o = door.getBoundingClientRect(); return { x: e.clientX - o.left, y: e.clientY - o.top }; };
  function sense() { // The apps' own rule: sideways twice as much as up or down; or down from the top.
    if (kind || !trail.length) return;
    const a = trail[0], b = trail[trail.length - 1], dx = b.x - a.x, dy = b.y - a.y;
    kind = Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy) * 2 ? (dx < 0 ? 'photos' : 'chat') : dy > 80 && Math.abs(dx) < dy / 2 ? 'hidden' : null;
    if (kind) { held = performance.now(); says.textContent = 'Keep holding…'; }
  }
  face.addEventListener('pointerdown', e => {
    if (e.button) return;
    home(); touched = true;
    face.setPointerCapture(e.pointerId);
    trail = [at(e)];
  });
  face.addEventListener('pointermove', e => { if (!trail.length || !face.hasPointerCapture(e.pointerId)) return; trail.push(at(e)); if (trail.length > 160) trail.splice(1, 1); sense(); wake(); });
  const let_go = () => { if (done || !trail.length) return; const k = kind; home(); if (k) says.textContent = 'Almost. Hold it there a little longer before you let go.'; };
  face.addEventListener('pointerup', let_go);
  face.addEventListener('pointercancel', let_go);
  face.addEventListener('dragstart', e => e.preventDefault());

  // The lock's own pad.
  let path = [], tip = null;
  const drawPad = () => {
    const [g, w] = fresh(pad), dots = dotsIn(0, 0, w);
    if (path.length) {
      g.lineWidth = w * .035; g.lineCap = g.lineJoin = 'round'; g.strokeStyle = '#ffcc00'; g.beginPath();
      path.forEach((i, k) => (k ? g.lineTo(dots[i].x, dots[i].y) : g.moveTo(dots[i].x, dots[i].y)));
      if (tip) g.lineTo(tip.x, tip.y);
      g.stroke();
    }
    drawDots(g, dots, new Set(path), '#8e8e93', w * .022);
  };
  const enter = () => {
    tip = null;
    if (path.length < 4) { note.textContent = path.length ? 'Connect at least 4 dots' : ''; path = []; wake(); return; }
    show(kind || 'photos');
    says.textContent = OPEN[kind || 'photos'];
  };
  const padAt = e => { const r = pad.getBoundingClientRect(); tip = { x: e.clientX - r.left, y: e.clientY - r.top }; dotsIn(0, 0, r.width).forEach((d, i) => { if (!path.includes(i) && Math.hypot(d.x - tip.x, d.y - tip.y) < r.width * .11) path.push(i); }); wake(); };
  pad.addEventListener('pointerdown', e => { busy++; pad.setPointerCapture(e.pointerId); path = []; note.textContent = ''; padAt(e); });
  pad.addEventListener('pointermove', e => { if (pad.hasPointerCapture(e.pointerId)) padAt(e); });
  pad.addEventListener('pointerup', enter);
  $$('.shut', phone).forEach(b => b.addEventListener('click', home));

  // Or watch it done.
  async function play(k) {
    home(); touched = true;
    const me = busy, mine = () => me === busy;
    if (calm) { kind = k; done = true; show(k); mark(k); says.textContent = OPEN[k]; return; }
    const r = phone.getBoundingClientRect(), o = door.getBoundingClientRect(), X = u => r.left - o.left + r.width * u, Y = v => r.top - o.top + r.height * v;
    if (r.top < 0 || r.bottom > innerHeight) phone.scrollIntoView({ block: 'center', behavior: 'smooth' });
    mark(k);
    const [a, b] = { photos: [[.84, .6], [.24, .55]], chat: [[.16, .6], [.78, .55]], hidden: [[.5, .24], [.54, .68]] }[k];
    for (let i = 0; i <= 34; i++) {
      const u = ease(i / 34);
      trail.push({ x: X(a[0] + (b[0] - a[0]) * u), y: Y(a[1] + (b[1] - a[1]) * u + Math.sin(u * 3.14) * .02) });
      sense(); wake();
      await sleep(16);
      if (!mine()) return;
    }
    await sleep(Math.max(0, HOLD[k] + 300 - (performance.now() - held)));
    if (!mine()) return;
    await sleep(850);
    for (const i of [6, 3, 0, 4, 8, 5, 2]) { if (!mine()) return; path.push(i); wake(); await sleep(130); }
    await sleep(260);
    if (mine()) enter();
  }
  ways.forEach(b => b.addEventListener('click', () => play(b.dataset.go)));

  part(door, t => {
    const [g] = fresh(finger);
    drawPad();
    let line = trail, faint = 1;
    if (!touched && !calm) { // Until somebody tries, a ghost of the sweep now and then.
      const u = (t % 5.5) / 5.5, r = phone.getBoundingClientRect(), o = door.getBoundingClientRect(), go = ease(clamp((u - .15) / .3));
      if (u > .12 && u < .75) {
        line = Array.from({ length: 24 }, (_, i) => { const q = go * i / 23; return { x: r.left - o.left + r.width * (.82 - .56 * q), y: r.top - o.top + r.height * (.6 - .04 * q + Math.sin(q * 3.1) * .02) }; });
        faint = clamp((.75 - u) / .12) * clamp((u - .12) / .05);
      }
    }
    if (!line.length) return;
    const end = line[line.length - 1];
    g.globalAlpha = faint;
    g.lineCap = g.lineJoin = 'round'; g.strokeStyle = colour.nib; g.lineWidth = 11;
    g.beginPath(); line.forEach((p, i) => (i ? g.lineTo(p.x, p.y) : g.moveTo(p.x, p.y))); g.stroke();
    g.fillStyle = colour.nib; g.beginPath(); g.arc(end.x, end.y, 15, 0, 7); g.fill();
    if (held && kind && !done) {
      const u = clamp((performance.now() - held) / HOLD[kind]);
      g.lineWidth = 6; g.globalAlpha = .28; g.beginPath(); g.arc(end.x, end.y, 38, 0, 7); g.stroke();
      g.globalAlpha = 1; g.beginPath(); g.arc(end.x, end.y, 38, -1.571, -1.571 + u * 6.283); g.stroke();
      if (u >= 1) toLock();
    }
    g.globalAlpha = 1;
  });
  // With less motion asked for the clock rests between events; a held finger still has to count.
  if (calm) setInterval(() => { if (held) wake(); }, 100);

  // From the headline to the phone.
  const doorLine = $('.ink path', door);
  function layDoor() {
    const o = door.getBoundingClientRect(), e = $('.end', door).getBoundingClientRect(), p = phone.getBoundingClientRect(), f = parseFloat(getComputedStyle($('h1', door)).fontSize);
    const x = e.right - o.left + f * .1, y = e.top - o.top + e.height * .5 + f * .28, px = p.left - o.left, py = p.top - o.top;
    const d = innerWidth > 860
      ? `M${x} ${y} C${x + f * .9} ${y + f * .25} ${px - f * .15} ${y - f * .1} ${px - f * .35} ${y + f * .75} C${px - f * .55} ${y + f * 1.5} ${px - f * 1.5} ${y + f * 1.2} ${px - f * 1.1} ${y + f * .7} C${px - f * .75} ${y + f * .25} ${px - f * .3} ${y + f * 1.5} ${px + 30} ${y + f * 1.35}`
      : `M${x} ${y} C${o.width * 1.02} ${y} ${o.width * 1.08} ${y + 120} ${o.width * 1.06} ${(y + py) / 2} S${o.width * .9} ${py + 90} ${px + p.width - 20} ${py + 110}`;
    doorLine.setAttribute('d', d);
    const len = doorLine.getTotalLength();
    doorLine.style.strokeDasharray = `${len} ${len}`;
    if (!calm && !doorLine.dataset.drawn) { doorLine.dataset.drawn = 1; doorLine.animate([{ strokeDashoffset: len }, { strokeDashoffset: 0 }], { duration: 1300, delay: 2000, easing: 'cubic-bezier(.5,0,.3,1)', fill: 'backwards' }); }
  }

  // --------------------------------------------------------------- one lock, many doors
  const doors = $('.doors'), stage = $('.stage', doors), items = $$('li', stage), pins = $('#pins'), layers = $$('.scr[data-at]', stage), told = $('.wait', stage);
  const KEYS = [[0, 3, 6, 7, 8], [6, 3, 0, 4, 8, 5, 2], [0, 1, 2, 4, 6, 7, 8], [2, 1, 4, 3, 6]], K = KEYS.length;
  rules($('.rules', doors), () => 74, () => 40, 'nightRule');
  let active = 0, opened = -1, s = 0;
  part(doors, (t, box) => {
    const room = box.height - innerHeight, want = clamp(-box.top / room) * (K - .12);
    s += (want - s) * (calm ? 1 : .16);
    const now = Math.min(K - 1, Math.floor(s)), f = s - now;
    if (now !== active) { items[active].classList.remove('on'); items[now].classList.add('on'); active = now; }
    const drawn = now === 0 && box.top > 0 ? 0 : ease(clamp((f - .04) / .4)), back = now < K - 1 ? clamp((f - .88) / .12) : 0, full = drawn >= .995 && back < .3;
    const open = full ? now : -1;
    if (open !== opened) {
      opened = open;
      layers.forEach(l => l.classList.toggle('on', +l.dataset.at === open));
      told.classList.toggle('on', open === K - 1);
    }
    const [g, w, h] = fresh(pins), side = Math.min(w * .92, h * .8, 520), wrong = now === K - 1 && full;
    const shake = wrong && !calm ? Math.sin(t * 46) * 9 * clamp(1 - (f - .44) / .1) : 0;
    const dots = dotsIn((w - side) / 2 + shake, (h - side) / 2, side), way = KEYS[now].map(i => dots[i]);
    const legs = way.slice(1).map((p, i) => Math.hypot(p.x - way[i].x, p.y - way[i].y)), all = legs.reduce((a, b) => a + b, 0);
    let from = all * back, to = all * drawn, run = 0, end = way[0];
    const hit = new Set(), tone = wrong ? '#ff6b5e' : colour.nib;
    if (to > 0) hit.add(KEYS[now][0]);
    g.strokeStyle = tone; g.lineWidth = Math.max(9, side * .034); g.lineCap = g.lineJoin = 'round'; g.beginPath();
    let begun = false;
    legs.forEach((len, i) => {
      const a = way[i], b = way[i + 1], p = clamp((from - run) / len), q = clamp((to - run) / len);
      if (q > p) {
        if (!begun) { g.moveTo(a.x + (b.x - a.x) * p, a.y + (b.y - a.y) * p); begun = true; }
        end = { x: a.x + (b.x - a.x) * q, y: a.y + (b.y - a.y) * q };
        g.lineTo(end.x, end.y);
      }
      if (q >= .98) hit.add(KEYS[now][i + 1]);
      run += len;
    });
    if (begun) g.stroke();
    dots.forEach((d, i) => { const on = hit.has(i) && back < .5; g.beginPath(); g.fillStyle = on ? tone : '#6d7aa6'; g.arc(d.x, d.y, side * (on ? .034 : .017), 0, 7); g.fill(); });
    if (back === 0) { const ink = colour.ink; colour.ink = '#f1f3fa'; pen(g, end.x, end.y, Math.max(.6, side / 620), .62 + (calm ? 0 : Math.sin(t * 1.1) * .04)); colour.ink = ink; }
  });
  items.forEach((li, i) => $('button', li).addEventListener('click', () => {
    scrollTo({ top: doors.getBoundingClientRect().top + scrollY + (doors.offsetHeight - innerHeight) * (i + .55) / (K - .12), behavior: calm ? 'auto' : 'smooth' });
  }));

  // -------------------------------------------------------------------- the gallery
  const whole = $('.whole'), wholeLine = $('.ink path', whole);
  let wholeLen = 0;
  function layWhole() {
    const w = whole.offsetWidth, h = whole.offsetHeight, st = $('.shot-col', whole).offsetTop;
    wholeLine.setAttribute('d', w <= 860
      ? `M${w * 1.06} ${st - 40} C${w * .9} ${st + 30} ${w * .5} ${st + 20} ${w * .3} ${(st + h) / 2} S${w * .5} ${h - 10} ${w * 1.06} ${h - 60}`
      : `M${w * .98} -30 C${w * 1.02} ${h * .16} ${w * .62} ${h * .02} ${w * .42} ${h * .16} S${w * .2} ${h * .86} ${w * .5} ${h * .88} S${w * .9} ${h * .8} ${w * 1.04} ${h * .96}`);
    wholeLen = wholeLine.getTotalLength();
    wholeLine.style.strokeDasharray = wholeLen + ' ' + wholeLen;
    wake();
  }
  part(whole, (t, box) => {
    wholeLine.style.strokeDashoffset = calm ? 0 : wholeLen * (1 - clamp((innerHeight * .9 - box.top) / box.height));
    if (!calm) whole.style.setProperty('--grow', .88 + .12 * ease(clamp((innerHeight - box.top) / (innerHeight * 1.1))));
  });

  // ------------------------------------------------------------ what the cloud can see
  const split = $('.split'), slide = $('input', split), seen = $('canvas', split), cat = new Image();
  cat.onload = wake;
  cat.src = 'res/product/vault-cat.webp';
  const static_ = document.createElement('canvas');
  static_.width = static_.height = 360;
  { // Encrypted bytes look like nothing in particular: every value as likely as any other.
    const g = static_.getContext('2d'), im = g.createImageData(360, 360);
    for (let i = 0; i < im.data.length; i++) im.data[i] = i % 4 === 3 ? 255 : Math.random() * 256;
    g.putImageData(im, 0, 0);
  }
  let cut = 1, moved = false;
  slide.addEventListener('input', () => { moved = true; wake(); });
  part(split, (t, box) => {
    if (!moved) slide.value = 100 - 50 * ease(clamp((innerHeight * .75 - box.top) / (innerHeight * .75)));
    cut += (slide.value / 100 - cut) * (calm ? 1 : .2);
    const [g, w, h] = fresh(seen);
    if (!cat.naturalWidth) return;
    const k = Math.max(w / cat.naturalWidth, h / cat.naturalHeight), iw = cat.naturalWidth * k, ih = cat.naturalHeight * k;
    g.drawImage(cat, (w - iw) / 2, (h - ih) * .4, iw, ih);
    const edge = y => w * cut + (Math.sin(y * .011 + t * 1.3) * 13 + Math.sin(y * .027 - t) * 5) * (calm ? .6 : 1);
    const trace = () => { for (let y = -20; y <= h + 20; y += 14) g.lineTo(edge(y), y); };
    g.save();
    g.beginPath(); g.moveTo(w + 20, -20); trace(); g.lineTo(w + 20, h + 20); g.closePath(); g.clip();
    g.imageSmoothingEnabled = false;
    const step = calm ? 0 : Math.floor(t * 9), dx = -(step * 97 % 360), dy = -(step * 53 % 360);
    for (let x = dx * 2; x < w; x += 720) for (let y = dy * 2; y < h; y += 720) g.drawImage(static_, x, y, 720, 720);
    g.restore();
    g.lineWidth = 11; g.lineCap = 'round'; g.strokeStyle = colour.nib; g.beginPath(); trace(); g.stroke();
    const my = h / 2, mx = edge(my);
    g.fillStyle = colour.nib; g.beginPath(); g.arc(mx, my, 30, 0, 7); g.fill();
    g.strokeStyle = '#18213d'; g.lineWidth = 4; g.lineJoin = 'round'; g.beginPath();
    [-1, 1].forEach(d => { g.moveTo(mx + d * 8, my - 8); g.lineTo(mx + d * 16, my); g.lineTo(mx + d * 8, my + 8); });
    g.stroke();
  });

  // --------------------------------------------------------------------------- the chat
  const talk = $('.talk'), said = $('.said', talk), form = $('form', talk), once = $('.once', talk), peek = $('.peek', talk);
  const TICK = '<svg class="tick" viewBox="0 0 22 14" role="img"><path pathLength="1" d="M2 8l4 4L14 3"/><path pathLength="1" d="M9 11l1.500 1L20 3"/></svg>';
  const REPLIES = ['Perfect. I’ll bring the cake.', 'Not a word till Sunday, then.', 'She just walked in. Later!'];
  let turn = 0;
  const bubble = (text, me) => {
    const b = document.createElement('div');
    b.className = 'bub new' + (me ? ' me' : '');
    b.textContent = text;
    said.append(b);
    said.scrollTo({ top: said.scrollHeight, behavior: calm ? 'auto' : 'smooth' });
    return b;
  };
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const text = form.elements.text.value.trim();
    if (!text) return;
    form.reset();
    const b = bubble(text, true);
    b.insertAdjacentHTML('beforeend', TICK);
    const tick = $('.tick', b);
    for (const [is, label] of [[1, 'Sent'], [2, 'Received'], [3, 'Seen']]) { await sleep(650); tick.dataset.is = is; tick.setAttribute('aria-label', label); }
    await sleep(900);
    bubble(REPLIES[turn++ % REPLIES.length]);
  });
  let closing;
  const shut = () => {
    clearTimeout(closing);
    if (!once.classList.contains('on')) return;
    once.classList.remove('on');
    once.inert = true;
    peek.disabled = true;
    $('span', peek).textContent = 'Photo, opened';
    form.elements.text.focus({ preventScroll: true });
  };
  peek.addEventListener('click', () => { once.classList.add('on'); once.inert = false; once.focus({ preventScroll: true }); closing = setTimeout(shut, 6000); });
  once.addEventListener('click', shut);

  // ------------------------------------------------------------------ under the notes
  const under = $('.under'), sheet = $('.sheet', under);
  let pull = 0;
  part(under, (t, box) => {
    const want = ease(clamp((-box.top - innerHeight * .15) / (box.height - innerHeight * 1.45)));
    pull += (want - pull) * (calm ? 1 : .14);
    sheet.style.setProperty('--pull', pull);
  });

  // ------------------------------------------------------------------------ the logo
  const get = $('.get'), logo = $('.mark', get);
  part(get, (t, box) => { logo.style.setProperty('--p', calm ? 1 : ease(clamp((innerHeight * .85 - box.top) / (innerHeight * .85)))); });

  const lay = () => { layDoor(); layWhole(); };
  let later;
  const soon = () => { clearTimeout(later); later = setTimeout(lay, 120); };
  document.fonts.ready.then(lay);
  addEventListener('load', lay);
  new ResizeObserver(soon).observe(door);
  new ResizeObserver(soon).observe(whole);
})();
