// Text notes, journals and lists (the apps' NoteEditorActivity / NoteEditorView).
//
// Text and journal bodies are blocks: words, and pictures between them stored as a line of
// their own, `![[IMG_….png]]`, exactly as the desktop writes them, so a note with pictures
// reads the same everywhere. Pictures come from the button, a paste, or a drop.

import { h, icon, iconButton, toast, choices, dialog, snackbar } from './ui.js';
import { richEditor } from './rich.js';
import * as due from './due.js';
import * as reminders from './reminders.js';
import * as noteLinks from './notelinks.js';
import { parse as parsePicture, format as formatPicture, snap } from './picline.js';
import { TEXT, LIST, JOURNAL, PICTURE_LINE, todos, todosJson, wraps, journal, journalJson, MOODS, mediaName, isVideo, dayStart } from './model.js';

const PIC_TYPE = 'application/x-notesplus-picture';

// Where the browser can size a field to its text itself (CSS field-sizing), nothing is measured here.
const SELF_SIZING = typeof CSS !== 'undefined' && CSS.supports && CSS.supports('field-sizing', 'content');

function autoGrow(ta) {
  if (SELF_SIZING) {
    ta.classList.add('self-sizing');
    ta._fit = () => {};
    return ta;
  }
  const fit = () => { ta.style.height = 'auto'; ta.style.height = ta.scrollHeight + 'px'; };
  ta.addEventListener('input', fit);
  fitSoon(ta);
  ta._fit = fit;
  return ta;
}

// New fields are sized together, once a frame: every height reset first, then every height read,
// then every height set. Fitting each on its own made a 500-item list lay the page out 500 times.
const toFit = new Set();
function fitSoon(ta) {
  if (!toFit.size) requestAnimationFrame(() => {
    const all = [...toFit];
    toFit.clear();
    for (const t of all) t.style.height = 'auto';
    const heights = all.map(t => t.scrollHeight);
    all.forEach((t, i) => { t.style.height = heights[i] + 'px'; });
  });
  toFit.add(ta);
}

export function titleField(ctx, placeholder, onEnter) {
  const t = autoGrow(h('textarea.title-field', { rows: 1, placeholder, readOnly: ctx.readOnly, maxlength: 500 }));
  t.value = ctx.note.title || '';
  t.addEventListener('input', () => ctx.changed());
  t.addEventListener('keydown', e => {
    if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); onEnter && onEnter(); }
  });
  return t;
}

const extOf = blob => ((blob.type || '').split('/')[1] || 'png').replace('jpeg', 'jpg').replace(/[^a-z0-9]/g, '') || 'png';

/**
 * Words with pictures between them: blocks of formatted words (rich.js, edited as they look,
 * kept as Markdown), and pictures, each a line of its own `![[IMG_….png]]`.
 */
export function richBody(ctx, content, placeholder, opts = {}) {
  const wrap = h('div.rich');
  const blocks = [];
  let moving = null; // A picture being dragged to another place.
  let active = null;
  let onCaret = () => {};

  function textBlock(md) {
    const ed = richEditor({
      readOnly: ctx.readOnly, placeholder: '',
      onChange: () => ctx.changed(),
      onFocus: e => { active = e; onCaret(); },
    });
    ed.setMarkdown(md);
    if (ctx.linkNotes) noteLinks.decorate(ed.node, ctx);
    const block = { kind: 'text', node: ed.node, ed, value: () => ed.markdown() };
    // "/" alone on a line (Ultimate notes): the menu of what can go there.
    if (opts.onSlash && !ctx.readOnly) ed.node.addEventListener('input', e => {
      if (e.inputType !== 'insertText' || e.data !== '/') return;
      const sel = getSelection();
      if (!sel.rangeCount) return;
      let line = sel.anchorNode;
      while (line && line.parentNode !== ed.node) line = line.parentNode;
      const text = line ? line.textContent : ed.node.textContent;
      if ((text || '').replace(/\u200b/g, '').trim() !== '/') return;
      const rect = (line || ed.node).getBoundingClientRect();
      active = ed;
      // The "/" goes (straight from its text: an editing command run inside this event would be ignored).
      const clear = () => {
        const s = getSelection(), at = s.anchorNode, off = s.anchorOffset;
        if (at && at.nodeType === 3 && at.data[off - 1] === '/') at.deleteData(off - 1, 1);
        else if (line) line.textContent = '';
        if (line && !line.textContent) line.innerHTML = '<br>';
      };
      opts.onSlash({ left: rect.left, right: rect.left + 40, top: rect.top, bottom: rect.bottom }, clear);
    });
    ed.node.addEventListener('paste', e => {
      const files = [...(e.clipboardData ? e.clipboardData.files : [])].filter(f => f.type.startsWith('image/'));
      if (!files.length || ctx.readOnly) return;
      e.preventDefault();
      files.forEach(f => insertPicture(f, block));
    });
    ed.node.addEventListener('keydown', e => {
      // Backspace at the very start, right after a picture, removes the picture.
      if (e.key !== 'Backspace' || ctx.readOnly) return;
      const sel = getSelection();
      if (!sel.isCollapsed || !sel.rangeCount) return;
      const r = document.createRange();
      r.selectNodeContents(ed.node);
      r.setEnd(sel.anchorNode, sel.anchorOffset);
      if (r.toString().replace(/​/g, '') !== '') return;
      const i = blocks.indexOf(block);
      const prev = blocks[i - 1];
      if (prev && prev.kind === 'pic') { e.preventDefault(); removeBlock(prev); }
    });
    return block;
  }

  // ------------------------------------------------ pictures: select, resize, place, move
  // Click a picture to select it: handles on its corners and sides resize it (a share of the
  // column, in steps of 5%), and a bar sizes, places, moves, views or removes it. Dragging it into
  // the words moves it there. The line keeps it all: `![[name|60%|center]]` (picline.js).

  let selected = null;
  function select(b) {
    if (selected === b) return;
    deselect();
    selected = b;
    b.node.classList.add('on');
    b.node.append(...picUi(b));
    if (document.activeElement && wrap.contains(document.activeElement)) document.activeElement.blur();
  }
  function deselect() {
    if (!selected) return;
    selected.node.classList.remove('on');
    selected.node.querySelectorAll('.pic-ui').forEach(n => n.remove());
    selected = null;
  }
  document.addEventListener('pointerdown', e => { if (selected && !selected.node.contains(e.target)) deselect(); }, true);
  document.addEventListener('keydown', e => {
    if (!selected || !wrap.isConnected) return;
    if (e.key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      deselect();
    } else if ((e.key === 'Delete' || e.key === 'Backspace') && !e.target.closest('input, textarea, [contenteditable="true"]')) {
      e.preventDefault();
      const b = selected;
      deselect();
      removeBlock(b);
    }
  }, true);

  const view = img => { if (img.src) window.open(img.src, '_blank'); };

  function picBlock(p) {
    const img = h('img', { alt: '', draggable: !ctx.readOnly });
    ctx.fileUrl(p.name).then(u => {
      if (u) img.src = u;
      else fig.classList.add('missing');
    });
    const fig = h('figure.pic', img, h('figcaption', 'Picture on another device'));
    const block = { kind: 'pic', node: fig, p: { ...p }, img, value: () => formatPicture(block.p) };
    block.apply = () => {
      fig.style.width = block.p.width ? block.p.width + '%' : '';
      fig.dataset.align = block.p.align;
    };
    block.apply();
    if (ctx.readOnly) {
      img.addEventListener('click', () => view(img));
      return block;
    }
    img.title = 'Click to select · double-click to view';
    img.addEventListener('click', () => select(block));
    img.addEventListener('dblclick', () => view(img));
    img.addEventListener('dragstart', e => {
      moving = block;
      e.dataTransfer.setData(PIC_TYPE, block.p.name);
      e.dataTransfer.effectAllowed = 'move';
    });
    img.addEventListener('dragend', () => { moving = null; });
    return block;
  }

  function picUi(b) {
    const fig = b.node;
    const label = h('span.pic-size.pic-ui');
    const showLabel = () => { label.textContent = b.p.width ? b.p.width + '%' : 'As it comes'; };
    const chips = [];
    const paint = () => {
      for (const [btn, test] of chips) btn.classList.toggle('on', test());
      showLabel();
    };
    const set = patch => {
      Object.assign(b.p, patch);
      b.apply();
      paint();
      ctx.changed();
    };
    const size = (text, w, title) => {
      const btn = h('button.pic-chip', { type: 'button', title, onClick: () => set({ width: w }) }, text);
      chips.push([btn, () => b.p.width === w]);
      return btn;
    };
    const place = (a, ic, title) => {
      const btn = iconButton(ic, title, () => set({ align: a }));
      chips.push([btn, () => b.p.align === a]);
      return btn;
    };
    const bar = h('div.pic-bar.pic-ui',
      size('S', 25, 'Small (25%)'), size('M', 50, 'Medium (50%)'), size('L', 75, 'Large (75%)'), size('Full', 100, 'Full width'), size('Auto', 0, 'As it comes'),
      h('span.pic-sep'),
      place('left', 'formatAlignLeft', 'Left'), place('center', 'formatAlignCenter', 'Centre'), place('right', 'formatAlignRight', 'Right'),
      h('span.pic-sep'),
      iconButton('arrowUp', 'Move up', () => moveBlock(b, -1)),
      iconButton('arrowDown', 'Move down', () => moveBlock(b, 1)),
      iconButton('photo', 'View', () => view(b.img)),
      iconButton('delete', 'Remove picture', () => { deselect(); removeBlock(b); }));
    const handles = ['nw', 'ne', 'sw', 'se', 'w', 'e'].map(pos => {
      const hd = h('span.pic-handle.pic-ui.' + pos);
      hd.addEventListener('pointerdown', e => {
        e.preventDefault();
        e.stopPropagation();
        hd.setPointerCapture(e.pointerId);
        const x0 = e.clientX, w0 = fig.getBoundingClientRect().width, column = wrap.clientWidth || 1;
        // A left handle grows to the left; a centred picture grows both ways.
        const sign = pos.includes('w') ? -1 : 1, both = b.p.align === 'center' ? 2 : 1;
        fig.classList.add('resizing');
        const move = ev => {
          b.p.width = snap((w0 + sign * both * (ev.clientX - x0)) / column * 100) || 10;
          b.apply();
          showLabel();
        };
        const up = () => {
          hd.removeEventListener('pointermove', move);
          hd.removeEventListener('pointerup', up);
          hd.removeEventListener('pointercancel', up);
          fig.classList.remove('resizing');
          paint();
          ctx.changed();
        };
        hd.addEventListener('pointermove', move);
        hd.addEventListener('pointerup', up);
        hd.addEventListener('pointercancel', up);
      });
      return hd;
    });
    paint();
    return [bar, label, ...handles];
  }

  /** The note's lines now, with every block as it stands. */
  function lines() {
    const out = [];
    for (const b of blocks) {
      const v = b.value();
      if (b.kind === 'text' && v === '' && blocks.length > 1) continue;
      out.push(v);
    }
    return out.join('\n').split('\n');
  }

  /** Up or down past the next line of words (or picture). */
  function moveBlock(b, dir) {
    const all = lines();
    const i = all.findIndex(l => { const q = parsePicture(l); return q && q.name === b.p.name; });
    let j = i + dir;
    while (j >= 0 && j < all.length && !all[j].trim()) j += dir;
    if (i < 0 || j < 0 || j >= all.length) return;
    const [line] = all.splice(i, 1);
    all.splice(j, 0, line);
    render(all.join('\n'), b.p.name);
    ctx.changed();
  }

  /** A picture dragged into the words: it goes where it was dropped, between two paragraphs or splitting one. */
  function dropMoving(e) {
    const b = moving;
    moving = null;
    let range = null;
    if (document.caretRangeFromPoint) range = document.caretRangeFromPoint(e.clientX, e.clientY);
    else if (document.caretPositionFromPoint) {
      const pos = document.caretPositionFromPoint(e.clientX, e.clientY);
      if (pos) { range = document.createRange(); range.setStart(pos.offsetNode, pos.offset); }
    }
    const target = range && blocks.find(x => x.kind === 'text' && x.node.contains(range.startContainer));
    if (!b || !target) return;
    // Never inside a sentence: before the paragraph dropped on (its top half) or after it.
    let para = range.startContainer.nodeType === 1 ? range.startContainer : range.startContainer.parentNode;
    while (para && para.parentNode !== target.node) para = para.parentNode;
    if (para) {
      const r = para.getBoundingClientRect();
      range = document.createRange();
      range.selectNodeContents(para);
      range.collapse(e.clientY < r.top + r.height / 2);
    }
    const sel = getSelection();
    sel.removeAllRanges();
    sel.addRange(range);
    const [before, rest] = target.ed.split();
    const out = [];
    for (const x of blocks) {
      if (x === b) continue;
      if (x === target) {
        if (before) out.push(before);
        out.push(b.value());
        if (rest) out.push(rest);
        continue;
      }
      const v = x.value();
      if (x.kind === 'text' && v === '') continue;
      out.push(v);
    }
    render(out.join('\n'), b.p.name);
    ctx.changed();
  }

  function removeBlock(b) {
    const i = blocks.indexOf(b);
    if (i < 0) return;
    blocks.splice(i, 1);
    b.node.remove();
    // Two runs of words now meet: they become one.
    const a = blocks[i - 1], c = blocks[i];
    if (a && c && a.kind === 'text' && c.kind === 'text') {
      const x = a.value(), y = c.value();
      a.ed.setMarkdown(x && y ? x + '\n' + y : x + y);
      blocks.splice(i, 1);
      c.node.remove();
      a.ed.focusEnd();
    }
    ctx.changed();
  }

  async function insertPicture(blob, at) {
    const name = mediaName('IMG', extOf(blob));
    await ctx.putFile(name, blob);
    let i = blocks.indexOf(at);
    if (i < 0) i = blocks.length - 1;
    const target = blocks[i];
    let after = '';
    if (target.kind === 'text') {
      const [before, rest] = target.ed.split();
      after = rest;
      target.ed.setMarkdown(before);
    }
    const pic = picBlock({ name, width: 0, align: 'left' }), next = textBlock(after);
    blocks.splice(i + 1, 0, pic, next);
    target.node.after(pic.node, next.node);
    next.ed.focusStart();
    ctx.changed();
  }

  /** Runs of words, and picture lines, drawn afresh from `md` (a picture called `keep` stays selected). */
  function render(md, keep) {
    deselect();
    blocks.length = 0;
    active = null;
    let run = [];
    const flush = () => { blocks.push(textBlock(run.join('\n'))); run = []; };
    for (const line of (md || '').split('\n')) {
      const p = parsePicture(line);
      if (p) { flush(); blocks.push(picBlock(p)); } else run.push(line);
    }
    flush();
    blocks[0].node.dataset.placeholder = placeholder;
    wrap.replaceChildren(...blocks.map(b => b.node));
    const again = keep && blocks.find(b => b.kind === 'pic' && b.p.name === keep);
    if (again) select(again);
  }
  render(content);

  const activeBlock = () => (active ? blocks.find(b => b.ed === active) : null) || blocks[blocks.length - 1];
  wrap.addEventListener('dragover', e => {
    if (!ctx.readOnly && (e.dataTransfer.types.includes('Files') || (moving && e.dataTransfer.types.includes(PIC_TYPE)))) e.preventDefault();
  });
  wrap.addEventListener('drop', e => {
    if (moving && e.dataTransfer.types.includes(PIC_TYPE)) {
      e.preventDefault();
      dropMoving(e);
      return;
    }
    const files = [...e.dataTransfer.files].filter(f => f.type.startsWith('image/'));
    if (!files.length || ctx.readOnly) return;
    e.preventDefault();
    files.forEach(f => insertPicture(f, activeBlock()));
  });
  document.addEventListener('selectionchange', () => {
    const sel = getSelection();
    if (sel.rangeCount && wrap.contains(sel.anchorNode)) onCaret();
  });

  return {
    node: wrap,
    value() {
      const parts = [];
      for (const b of blocks) {
        const v = b.value();
        if (b.kind === 'text' && v === '' && blocks.length > 1) continue;
        parts.push(v);
      }
      return parts.join('\n');
    },
    words() {
      return blocks.filter(b => b.kind === 'text').map(b => b.ed.text()).join(' ').trim().split(/\s+/).filter(Boolean).length;
    },
    focusEnd() { [...blocks].reverse().find(b => b.kind === 'text').ed.focusEnd(); },
    /** The Markdown before and after the caret, pictures included (where something else goes in). */
    split() {
      const at = activeBlock(), i = blocks.indexOf(at);
      const [a, b] = at.kind === 'text' ? at.ed.split() : [at.value(), ''];
      const join = list => list.filter(x => x !== '').join('\n');
      const before = join([...blocks.slice(0, i).map(x => x.value()), a]).replace(/\n+$/, '');
      const after = join([b, ...blocks.slice(i + 1).map(x => x.value())]).replace(/^\n+/, '');
      return [before, after];
    },
    /** Whether the caret (or the last focus) is in these words. */
    focused: () => !!active && wrap.contains(document.activeElement),
    focusStart() { blocks.find(b => b.kind === 'text').ed.focusStart(); },
    addPicture(files) { [...files].forEach(f => insertPicture(f, activeBlock())); },
    editor: () => active || blocks.find(b => b.kind === 'text').ed,
    onCaret(f) { onCaret = f; },
  };
}

export function pickFiles(accept, multiple, onFiles) {
  const input = h('input', { type: 'file', accept, multiple });
  input.addEventListener('change', () => { if (input.files.length) onFiles(input.files); });
  input.click();
}

export function footer(ctx, getExtraText) {
  const el = h('div.editor-footer');
  const update = () => {
    const extra = typeof getExtraText === 'function' ? getExtraText() : getExtraText;
    const statusText = ctx && ctx.syncStatus ? `  ·  ${ctx.syncStatus}` : '';
    el.textContent = (extra || '') + statusText;
  };
  if (ctx && ctx.onSyncStatus) ctx.onSyncStatus(update);
  update();
  el._update = update;
  return el;
}

export const editedLine = note => 'Edited ' + new Date(note.timestamp || Date.now())
  .toLocaleString([], { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });

// ========================================================= formatting

const TEXT_COLORS = [
  ['Automatic', null], ['Yellow', '#E6A700'], ['Orange', '#FF9500'], ['Red', '#FF3B30'], ['Pink', '#FF2D55'],
  ['Purple', '#AF52DE'], ['Blue', '#007AFF'], ['Teal', '#30B0C7'], ['Green', '#34C759'], ['Grey', '#8E8E93'],
];
const BLOCK_NAMES = { NORMAL: 'Normal text', H1: 'Heading 1', H2: 'Heading 2', H3: 'Heading 3', QUOTE: 'Quote' };

/**
 * Word's formatting row: paragraph style, bold, italic, underline, strike, code, colour, lists,
 * tasks. Every button acts on the words themselves; the buttons light up for what the caret is on.
 */
export function formatBar(ctx, body) {
  if (ctx.readOnly) return null;
  const btn = (title, ic, onClick, label) =>
    h('button.fmt-btn', { type: 'button', title, onmousedown: e => { e.preventDefault(); onClick(); } }, ic ? icon(ic, 18) : null, label || null);
  const ed = () => body.editor();
  const para = h('button.fmt-dropdown-btn', { type: 'button', title: 'Paragraph style (Ctrl+Alt+1, 2, 3; Ctrl+Alt+0 normal)', onmousedown: e => {
    e.preventDefault();
    choices('Paragraph style', Object.entries(BLOCK_NAMES).map(([k, v]) => ({ text: v, onClick: () => ed().setBlock(k) })));
  } }, 'Normal text');
  const bold = btn('Bold (Ctrl+B)', 'bold', () => ed().cmd('bold'));
  const italic = btn('Italic (Ctrl+I)', 'italic', () => ed().cmd('italic'));
  const underline = btn('Underline (Ctrl+U)', 'underline', () => ed().cmd('underline'));
  const strike = btn('Strikethrough (Ctrl+Shift+X)', 'strikethrough', () => ed().cmd('strikeThrough'));
  const code = btn('Code (Ctrl+E)', 'formatCode', () => ed().toggleCode());
  const color = btn('Text colour', 'palette', () => choices('Text colour', TEXT_COLORS.map(([n, hex]) => ({ text: n, onClick: () => ed().color(hex) }))));
  const bullets = btn('Bulleted list (Ctrl+Shift+L, or type "- ")', 'formatListBulleted', () => ed().setBlock('BULLET'));
  const numbers = btn('Numbered list (type "1. ")', 'formatListNumbered', () => ed().setBlock('NUMBER'));
  const tasks = btn('Tick boxes (type "[] ")', 'check', () => ed().setBlock('TASK'));
  const bar = h('div.format-bar', para, h('div.format-sep'), h('div.format-group', bold, italic, underline, strike, code, color),
    h('div.format-sep'), h('div.format-group', bullets, numbers, tasks));
  body.onCaret(() => {
    const s = ed().state();
    for (const [b, on] of [[bold, s.bold], [italic, s.italic], [underline, s.underline], [strike, s.strike],
      [bullets, s.block === 'BULLET'], [numbers, s.block === 'NUMBER'], [tasks, s.block === 'TASK' || s.block === 'TASK_DONE']]) b.classList.toggle('on', !!on);
    para.textContent = BLOCK_NAMES[s.block] || 'Normal text';
  });
  return bar;
}

// ================================================================== text

export function textEditor(ctx) {
  const n = ctx.note;
  let body;
  const title = titleField(ctx, 'Title', () => body.focusStart());
  body = richBody(ctx, n.content, 'Note');
  const toolbar = formatBar(ctx, body);
  const foot = footer(ctx, () => editedLine(ctx.note) + '  ·  ' + body.words() + (body.words() === 1 ? ' word' : ' words'));
  body.node.addEventListener('input', () => foot._update());
  const addPic = ctx.readOnly ? null : h('button.chip-btn', { type: 'button', onClick: () => pickFiles('image/*', true, f => body.addPicture(f)) }, icon('photo', 18), 'Add picture');
  const page = h('div.page', title, toolbar, body.node, h('div.page-actions', addPic), foot);
  page.addEventListener('click', e => { if (e.target === page && !ctx.readOnly) body.focusEnd(); });
  return {
    node: page,
    collect(note) {
      note.title = title.value.trim();
      note.content = body.value().trim();
      return !!(note.content || note.title);
    },
    focus(isNew) { if (isNew) title.focus(); },
  };
}

// =============================================================== journal

export function journalEditor(ctx) {
  const n = ctx.note;
  const j = journal(n.data, dayStart(n.timestamp || Date.now()));
  let body;
  const title = titleField(ctx, 'Give the day a title', () => body.focusStart());
  body = richBody(ctx, n.content, 'What happened today?');

  const day = h('div.j-day'), weekday = h('div.j-weekday'), month = h('div.j-month');
  const dateInput = h('input.j-date-input', { type: 'date', tabindex: -1 });
  const showDay = () => {
    const d = new Date(j.day);
    day.textContent = d.getDate();
    weekday.textContent = d.toLocaleDateString([], { weekday: 'long' });
    month.textContent = d.toLocaleDateString([], { month: 'long', year: 'numeric' });
    dateInput.value = new Date(j.day - d.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
  };
  dateInput.addEventListener('change', () => {
    if (!dateInput.value) return;
    const [y, m, dd] = dateInput.value.split('-').map(Number);
    j.day = new Date(y, m - 1, dd).getTime();
    showDay();
    ctx.changed();
  });
  const header = h('div.j-header', { title: ctx.readOnly ? null : 'Change the day', onClick: () => { if (!ctx.readOnly) (dateInput.showPicker ? dateInput.showPicker() : dateInput.click()); } },
    day, h('div', weekday, month), dateInput);
  showDay();

  const moods = h('div.moods');
  const paintMoods = () => moods.querySelectorAll('.mood').forEach(b => b.classList.toggle('on', b.textContent === j.mood));
  for (const m of MOODS) {
    moods.appendChild(h('button.mood', { type: 'button', disabled: ctx.readOnly, onClick: () => { j.mood = j.mood === m ? '' : m; paintMoods(); ctx.changed(); } }, m));
  }
  paintMoods();

  const strip = h('div.j-media');
  function showMedia() {
    strip.replaceChildren();
    for (const name of j.media) {
      const video = isVideo(name);
      const el = video ? h('video', { muted: true, playsinline: true, preload: 'metadata' }) : h('img', { alt: '' });
      ctx.fileUrl(name).then(u => {
        if (u) { el.src = u; return; }
        el.remove(); // Or an empty box, saying nothing.
        tile.classList.add('missing');
        tile.append(h('span', `${video ? 'Video' : 'Picture'} on another device`));
      });
      const tile = h('div.j-tile', el, video ? h('span.j-play', icon('play', 22, '#fff')) : null,
        ctx.readOnly ? null : h('button.pic-remove', { type: 'button', title: 'Remove', onClick: e => { e.stopPropagation(); j.media = j.media.filter(x => x !== name); showMedia(); ctx.changed(); } }, icon('close', 16, '#fff')));
      tile.addEventListener('click', () => { if (el.src) window.open(el.src, '_blank'); });
      strip.appendChild(tile);
    }
    if (!ctx.readOnly) {
      strip.appendChild(h('button.j-add', { type: 'button', title: 'Add photos or videos', onClick: () => pickFiles('image/*,video/*', true, async files => {
        for (const f of files) {
          const name = mediaName(f.type.startsWith('video/') ? 'VID' : 'IMG', extOf(f));
          await ctx.putFile(name, f);
          j.media.push(name);
        }
        showMedia();
        ctx.changed();
      }) }, icon('add', 26)));
    }
  }
  showMedia();

  const foot = footer(ctx, () => editedLine(ctx.note) + '  ·  ' + body.words() + (body.words() === 1 ? ' word' : ' words'));
  body.node.addEventListener('input', () => foot._update());
  const addPic = ctx.readOnly ? null : h('button.chip-btn', { type: 'button', onClick: () => pickFiles('image/*', true, f => body.addPicture(f)) }, icon('photo', 18), 'Picture in the text');
  const toolbar = formatBar(ctx, body);
  return {
    node: h('div.page', header, moods, strip, title, toolbar, body.node, h('div.page-actions', addPic), foot),
    collect(note) {
      note.title = title.value.trim();
      note.content = body.value().trim();
      note.data = journalJson(j);
      return !!(note.content || note.title || j.media.length || j.mood);
    },
    focus(isNew) { if (isNew) body.focusStart(); },
  };
}

// ================================================================== list

export function listEditor(ctx) {
  const n = ctx.note;
  const items = todos(n.data);
  // Repeating items whose next day has come show unticked; saved with the next edit, if any
  // (every device works out the same, so nothing needs pushing just for this).
  due.rollover(items, due.today());
  let wrapItems = wraps(n.data);
  if (!items.length) items.push({ text: '', done: false });
  const title = titleField(ctx, 'List name', () => focusItem(0));
  const rows = h('div.list-rows');
  const bar = h('div.progress-fill');
  const progress = h('div.list-progress');
  // Every item unticked, for the next time round (Undo brings the ticks back).
  const renew = h('button.list-renew', { type: 'button', hidden: true, title: 'Untick every item, to use the list again', onClick: () => {
    const before = items.map(i => ({ item: i, done: i.done, due: i.due, undoDue: i.undoDue }));
    if (!due.untickAll(items, due.today())) return;
    const show = () => { render(); updateProgress(); ctx.changed(); };
    show();
    snackbar('List renewed', 'Undo', () => {
      if (!rows.isConnected) return;
      for (const b of before) Object.assign(b.item, { done: b.done, due: b.due, undoDue: b.undoDue });
      show();
    }, () => {});
  } }, icon('renew', 16, 'var(--tile-green)'), 'Renew list');

  // A picture between the items is an item of its own, `![[name]]` (the text notes' embed line).
  const pictureOf = item => { const m = PICTURE_LINE.exec((item.text || '').trim()); return m ? m[1] : null; };

  function updateProgress() {
    const real = items.filter(i => i.text.trim() && !pictureOf(i));
    const done = real.filter(i => i.done).length;
    const late = due.overdue(items, due.today());
    progress.textContent = (!real.length ? 'Nothing yet' : done === real.length ? 'All done 🎉' : `${done} of ${real.length} done`)
      + (late ? `  ·  ${late} overdue` : '');
    renew.hidden = !done || ctx.readOnly;
    bar.style.width = (real.length ? (done * 100) / real.length : 0) + '%';
  }

  /** Pasted or dropped pictures go in as items at `i` (in place of an empty item there). */
  async function addPictures(files, i) {
    showAll();
    for (const f of files) {
      const name = mediaName('IMG', extOf(f));
      await ctx.putFile(name, f);
      const at = Math.max(0, Math.min(i, items.length));
      if (items[at] && !items[at].text.trim() && !pictureOf(items[at]) && items.length > 1) removeAt(at);
      const item = { text: `![[${name}]]`, done: false };
      items.splice(at, 0, item);
      shown = items.length;
      const el = row(item);
      if (at >= rows.children.length) rows.appendChild(el); else rows.children[at].before(el);
      i = at + 1;
    }
    updateProgress();
    ctx.changed();
  }

  function pictureRow(item, name) {
    const img = h('img', { alt: '' });
    const fig = h('figure.pic.item-pic', img, h('figcaption', 'Picture on another device'));
    ctx.fileUrl(name).then(u => { if (u) img.src = u; else fig.classList.add('missing'); });
    img.addEventListener('click', () => { if (img.src) window.open(img.src, '_blank'); });
    const handle = h('span.handle', { title: 'Drag to reorder' }, icon('noteList', 18));
    const del = ctx.readOnly ? null : h('button.item-remove', { type: 'button', title: 'Remove picture' }, icon('close', 18));
    const el = h('div.item.picture-item', handle, fig, del);
    if (del) del.addEventListener('click', () => { removeItem(item); });
    dragByHandle(item, el, handle);
    el._field = null;
    return el;
  }

  function row(item) {
    const picture = pictureOf(item);
    if (picture) return pictureRow(item, picture);
    const field = wrapItems
      ? autoGrow(h('textarea.item-text', { rows: 1, placeholder: 'Item', readOnly: ctx.readOnly }))
      : h('input.item-text', { type: 'text', placeholder: 'Item', readOnly: ctx.readOnly });
    field.value = item.text;
    const check = h('button.check' + (item.done ? '.on' : ''), { type: 'button', role: 'checkbox', 'aria-checked': String(item.done), disabled: ctx.readOnly }, icon('check', 16, '#fff'));
    const handle = h('span.handle', { title: 'Drag to reorder' }, icon('noteList', 18));
    const del = ctx.readOnly ? null : h('button.item-remove', { type: 'button', title: 'Delete item' }, icon('close', 18));
    // Its day under the words, coloured by how near it is; the clock gives it one.
    const pill = h('button.due-pill', { type: 'button', hidden: true, disabled: ctx.readOnly });
    const clock = ctx.readOnly || ctx.noDates ? null : h('button.item-clock', { type: 'button', title: 'Due date (Ctrl+D)', 'aria-label': 'Due date' }, icon('clock', 18));
    const inside = ctx.onItemInside && !ctx.readOnly
      ? h('button.item-inside', { type: 'button', title: 'Put something inside this item', 'aria-label': 'Put something inside this item' }, icon('add', 18)) : null;
    if (inside) inside.addEventListener('click', () => ctx.onItemInside(items.indexOf(item), inside));
    const el = h('div.item' + (item.done ? '.done' : ''), handle, check, h('div.item-col', field, pill), inside, clock, del);
    const showDue = animate => {
      const now = due.today(), s = due.status(item, now), was = !pill.hidden;
      pill.hidden = s === due.NONE;
      el.classList.toggle('dated', s !== due.NONE);
      if (s === due.NONE) return;
      pill.className = 'due-pill' + (s === due.OVERDUE ? ' overdue' : s === due.TODAY ? ' today' : s === due.DONE ? ' done' : '');
      pill.replaceChildren(icon('clock', 12), due.pill(item, now));
      if (animate && !was) pill.animate([{ opacity: 0, transform: 'scale(0.6)' }, { opacity: 1, transform: 'none' }], { duration: 180, easing: 'ease-out' });
    };
    if (clock) {
      pill.addEventListener('click', () => openDue(item, pill, showDue));
      clock.addEventListener('click', () => openDue(item, clock, showDue));
    }
    const setDone = d => {
      due.tick(item, d, due.today());
      showDue(true);
      el.classList.toggle('done', d);
      check.classList.toggle('on', d);
      check.setAttribute('aria-checked', String(d));
      updateProgress();
      ctx.changed();
    };
    check.addEventListener('click', () => setDone(!item.done));
    field.addEventListener('input', () => { item.text = field.value.replace(/\n/g, ' '); updateProgress(); ctx.changed(); });
    if (ctx.linkNotes) {
      noteLinks.linkClicks(field, ctx);
      if (!ctx.readOnly) noteLinks.suggest(field, ctx);
    }
    field.addEventListener('paste', e => {
      const files = [...(e.clipboardData ? e.clipboardData.files : [])].filter(f => f.type.startsWith('image/'));
      if (!files.length || ctx.readOnly) return;
      e.preventDefault();
      const i = items.indexOf(item);
      addPictures(files, item.text.trim() ? i + 1 : i);
    });
    field.addEventListener('keydown', e => {
      const i = items.indexOf(item);
      if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) { e.preventDefault(); setDone(!item.done); }
      else if ((e.key === 'd' || e.key === 'D') && (e.ctrlKey || e.metaKey) && !ctx.readOnly && !ctx.noDates) { e.preventDefault(); openDue(item, pill.hidden ? clock : pill, showDue); }
      else if (e.key === 'Enter') { e.preventDefault(); addAt(i + 1); }
      else if (e.key === 'Backspace' && !field.value && items.length > 1) { e.preventDefault(); removeAt(i); focusItem(Math.max(0, i - 1), true); }
      else if (e.key === 'Backspace' && !field.value && ctx.onLastItemRemoved && !ctx.readOnly) { e.preventDefault(); removeAt(i); ctx.onLastItemRemoved(true); }
      else if (e.key === 'ArrowUp' && !wrapItems) { e.preventDefault(); focusItem(i - 1, true); }
      else if (e.key === 'ArrowDown' && !wrapItems) { e.preventDefault(); focusItem(i + 1, true); }
    });
    if (del) del.addEventListener('click', () => { removeItem(item); });
    dragByHandle(item, el, handle);
    el._field = field;
    showDue(false);
    return el;
  }

  /** An item's day, time and repeat, dropping from its clock or pill: every click applies at once. */
  function openDue(item, anchor, showDue) {
    reminders.askIfNeeded(); // A day means a reminder: notifications have to be allowed (asked on this click).
    document.querySelectorAll('.due-pop').forEach(p => p._close());
    const now = due.today(), wd = due.weekday(now);
    const quick = [[now, 'Today'], [now + 1, 'Tomorrow'], [wd >= 6 ? now : now + (6 - wd), 'This weekend'], [now + (8 - wd), 'Next week']];
    const TIMES = [null, '09:00', '12:00', '18:00', '21:00'];
    const KINDS = [[null, 'Never'], ['daily', 'Daily'], ['weekdays', 'Weekdays'], ['weekly', 'Weekly'], ['monthly', 'Monthly']];
    const apply = fn => { fn(); refresh(); showDue(true); updateProgress(); ctx.changed(); };
    const chip = (label, onClick) => h('button.chip.due-chip', { type: 'button', onClick }, label);

    const summary = h('div.due-summary');
    const remove = h('button.due-remove', { type: 'button', onClick: () => { apply(() => due.clear(item)); close(); } }, 'Remove');
    const dayChips = quick.map(([d, name]) => chip(name, () => apply(() => due.setDay(item, d))));
    const dateInput = h('input.due-date-input', { type: 'date', tabindex: '-1', 'aria-hidden': 'true' });
    dateInput.addEventListener('change', () => { const n = due.day(dateInput.value); if (n !== null) apply(() => due.setDay(item, n)); });
    const pick = chip('Pick a date…', () => {
      dateInput.value = due.dated(item) ? item.due : due.ymd(now);
      try { dateInput.showPicker(); } catch { dateInput.focus(); dateInput.click(); }
    });
    const timeChips = TIMES.map(t => chip(t ? due.time(t) : 'No time', () => apply(() => {
      if (t && !due.dated(item)) due.setDay(item, now);
      if (t) item.time = t; else delete item.time;
    })));
    const timeInput = h('input.due-time', { type: 'time', title: 'Another time', 'aria-label': 'Another time' });
    timeInput.addEventListener('change', () => {
      if (!/^\d{2}:\d{2}$/.test(timeInput.value) || timeInput.value === item.time) return;
      apply(() => { if (!due.dated(item)) due.setDay(item, now); item.time = timeInput.value; });
    });
    const repeatChips = KINDS.map(([k, name]) => chip(name, () => apply(() => due.setRepeat(item, k, now))));
    const dayToggles = [...'MTWTFSS'].map((l, i) => h('button.due-day', {
      type: 'button', title: due.WEEKDAYS[i], 'aria-label': due.WEEKDAYS[i],
      onClick: () => apply(() => due.toggleWeekday(item, i + 1, now)),
    }, l));
    const weekRow = h('div.due-week', dayToggles);
    const words = (item.text || '').trim();
    const pop = h('div.due-pop', { role: 'dialog', 'aria-label': 'Due date' },
      h('div.due-head', icon('clock', 20, 'var(--tile-orange)'), h('span.due-title', words || 'This item'), remove),
      summary,
      h('div.due-label', 'Day'), h('div.due-chips', dayChips, h('span.due-pick', pick, dateInput)),
      h('div.due-label', 'Time'), h('div.due-chips', timeChips, timeInput),
      h('div.due-label', 'Repeat'), h('div.due-chips', repeatChips), weekRow);

    function refresh() {
      const isDated = due.dated(item), d = due.day(item.due);
      summary.textContent = due.summary(item, now);
      remove.hidden = !isDated;
      const lit = isDated ? quick.findIndex(([q]) => q === d) : -1; // "Today" before "This weekend" on a Saturday
      dayChips.forEach((c, i) => c.classList.toggle('on', i === lit));
      pick.classList.toggle('on', isDated && lit < 0);
      pick.textContent = isDated && lit < 0 ? due.when(d, now) : 'Pick a date…';
      let quickTime = false;
      timeChips.forEach((c, i) => { const on = (TIMES[i] || undefined) === item.time; c.classList.toggle('on', on); quickTime ||= on; });
      if (document.activeElement !== timeInput) timeInput.value = quickTime ? '' : (item.time || '');
      const kind = !due.repeats(item) ? null : item.repeat.startsWith('weekly:') ? 'weekly' : item.repeat.startsWith('monthly:') ? 'monthly' : item.repeat;
      repeatChips.forEach((c, i) => c.classList.toggle('on', KINDS[i][0] === kind));
      weekRow.hidden = kind !== 'weekly';
      const on = due.weekDays(item.repeat);
      dayToggles.forEach((t, i) => { t.classList.toggle('on', on[i + 1]); t.setAttribute('aria-pressed', String(on[i + 1])); });
    }
    function close() {
      pop.remove();
      document.removeEventListener('mousedown', away, true);
      document.removeEventListener('keydown', esc, true);
    }
    const away = e => { if (!pop.contains(e.target)) close(); };
    const esc = e => { if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); close(); } };
    pop._close = close;
    refresh();
    document.body.appendChild(pop);
    // Beside its clock on a wide screen; a sheet from the bottom on a phone (see app.css).
    if (window.innerWidth > 640) {
      const r = anchor.getBoundingClientRect(), w = pop.offsetWidth, ht = pop.offsetHeight;
      pop.style.left = Math.max(8, Math.min(window.innerWidth - w - 8, r.right - w)) + 'px';
      pop.style.top = (r.bottom + 4 + ht <= window.innerHeight - 8 ? r.bottom + 4 : Math.max(8, r.top - ht - 4)) + 'px';
    }
    pop.animate([{ opacity: 0, transform: 'scale(0.94)' }, { opacity: 1, transform: 'none' }], { duration: 160, easing: 'ease-out' });
    setTimeout(() => {
      document.addEventListener('mousedown', away, true);
      document.addEventListener('keydown', esc, true);
    });
  }

  /** Drag by the handle: the others make room as it passes their middle. */
  function dragByHandle(item, el, handle) {
    handle.addEventListener('pointerdown', e => {
      if (ctx.readOnly) return;
      e.preventDefault();
      rows.querySelectorAll('.item.dragging').forEach(r => r.classList.remove('dragging')); // None left over.
      showAll();
      handle.setPointerCapture(e.pointerId);
      el.classList.add('dragging');
      const move = ev => {
        const from = items.indexOf(item);
        const kids = [...rows.children];
        let to = from;
        kids.forEach((k, idx) => {
          const r = k.getBoundingClientRect(), mid = r.top + r.height / 2;
          if (idx < from && ev.clientY < mid && to === from) to = idx;
          if (idx > from && ev.clientY > mid) to = idx;
        });
        if (to !== from) {
          items.splice(from, 1);
          items.splice(to, 0, item);
          if (to > from) kids[to].after(el); else kids[to].before(el);
          ctx.changed();
        }
      };
      // Ends however the pointer goes: let go, cancelled (Safari, a scroll), or its capture lost.
      // Before, only pointerup ended it, and a cancelled drag left its row grey and still moving.
      const up = () => {
        el.classList.remove('dragging');
        handle.removeEventListener('pointermove', move);
        for (const t of ['pointerup', 'pointercancel', 'lostpointercapture']) handle.removeEventListener(t, up);
        try { handle.releasePointerCapture(e.pointerId); } catch { /* Already released. */ }
      };
      handle.addEventListener('pointermove', move);
      for (const t of ['pointerup', 'pointercancel', 'lostpointercapture']) handle.addEventListener(t, up);
    });
  }

  // A long list shows its first screen at once and the rest in slices of about 12 ms while the page
  // is idle, so 500 items open as fast as 20 and nothing freezes on a slow phone. Anything that moves
  // rows by index shows them all first.
  const FIRST = 24;
  let shown = 0, renders = 0;
  const idle = window.requestIdleCallback ? f => requestIdleCallback(f, { timeout: 200 }) : f => setTimeout(() => f(null), 16);

  function render() {
    rows.replaceChildren();
    shown = 0;
    addRows(FIRST);
    updateProgress();
    if (shown < items.length) later(++renders);
  }

  function addRows(n) {
    const end = Math.min(items.length, shown + n), frag = document.createDocumentFragment();
    for (; shown < end; shown++) frag.appendChild(row(items[shown]));
    rows.appendChild(frag);
  }

  function later(which) {
    idle(deadline => {
      if (which !== renders || shown >= items.length) return; // Started over, or all shown already.
      const budget = deadline && !deadline.didTimeout ? Math.min(12, Math.max(4, deadline.timeRemaining())) : 8;
      const until = performance.now() + budget, frag = document.createDocumentFragment();
      do frag.appendChild(row(items[shown++])); while (shown < items.length && performance.now() < until);
      rows.appendChild(frag);
      if (shown < items.length) later(which);
    });
  }

  function showAll() {
    if (shown < items.length) addRows(items.length - shown);
  }

  function addAt(i) {
    showAll();
    const item = { text: '', done: false };
    items.splice(i, 0, item);
    shown = items.length; // All shown (showAll above): a new row counts, or the next showAll draws it twice.
    const el = row(item);
    if (i >= rows.children.length) rows.appendChild(el); else rows.children[i].before(el);
    updateProgress();
    el._field.focus();
  }

  /** Its cross: the last one takes an Ultimate note's checklist with it (a list note keeps an empty item). */
  function removeItem(item) {
    removeAt(items.indexOf(item));
    if (items.length) return;
    if (ctx.onLastItemRemoved) ctx.onLastItemRemoved(); else addAt(0);
  }

  function removeAt(i) {
    if (i < 0 || i >= items.length) return;
    showAll();
    items.splice(i, 1);
    shown = items.length;
    rows.children[i].remove();
    updateProgress();
    ctx.changed();
  }

  function focusItem(i, atEnd) {
    showAll();
    const el = rows.children[i];
    if (!el) return;
    if (!el._field) { if (i + (atEnd ? -1 : 1) !== i) focusItem(i + (atEnd ? -1 : 1), atEnd); return; }
    el._field.focus();
    if (atEnd) { const l = el._field.value.length; el._field.setSelectionRange(l, l); }
  }

  render();
  rows.addEventListener('dragover', e => { if (!ctx.readOnly && e.dataTransfer.types.includes('Files')) e.preventDefault(); });
  rows.addEventListener('drop', e => {
    const files = [...e.dataTransfer.files].filter(f => f.type.startsWith('image/'));
    if (!files.length || ctx.readOnly) return;
    e.preventDefault();
    addPictures(files, items.length);
  });
  const add = ctx.readOnly ? null : h('button.add-row', { type: 'button', onClick: () => addAt(items.length) }, icon('add', 24, 'var(--tile-green)'), 'Add item');
  const foot = footer(ctx, () => editedLine(ctx.note));
  return {
    node: h('div.page', title, h('div.progress-track', bar), h('div.list-head', progress, renew), rows, add, foot),
    collect(note) {
      note.title = title.value.trim();
      const kept = items.filter(i => i.text.trim());
      note.data = todosJson(kept, wrapItems);
      note.content = kept.map(i => i.text.trim()).join('\n');
      return !!(kept.length || note.title);
    },
    wrap: () => wrapItems,
    setWrap(w) { wrapItems = w; render(); },
    focus(isNew) { if (isNew) title.focus(); },
    items: () => items,
    renew: () => renew.click(),
    focusItem: i => focusItem(i, true),
  };
}

export const forType = { [TEXT]: textEditor, [LIST]: listEditor, [JOURNAL]: journalEditor };
