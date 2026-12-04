// Whiteboard: pen, marker, eraser, line, box, circle on an A4 page. Strokes are stored relative
// to the page width (same format as the Android app), so the drawing prints sharp at 300 dpi.
import { backend } from '../backend.js';
import { h, clear, icon, iconBtn, menu, confirmDialog, canShareFiles, stamp, toast } from '../ui.js';
import { openOverlay, closeOverlay, task, addFiles, openEditor, deliver, isDevice } from '../app.js';

const KEY = 'printify.board';
const INKS = [0xFF111111 | 0, 0xFF555555 | 0, 0xFF8C8C8C | 0, 0xFFBEBEBE | 0];
const WIDTHS = [0.003, 0.006, 0.012, 0.024]; // of the page width: ~0.6, 1.2, 2.5, 5 mm
const TOOLS = [['Pen', 'pen', 'Pen'], ['Marker', 'marker', 'Marker'], ['Eraser', 'eraser', 'Eraser'], ['Line', 'line', 'Line'], ['Rect', 'rect', 'Box'], ['Ellipse', 'circle', 'Circle']];
const SHAPES = new Set(['Line', 'Rect', 'Ellipse']);
const css = (c) => '#' + (c & 0xffffff).toString(16).padStart(6, '0');

function load() {
  try {
    const o = JSON.parse(localStorage.getItem(KEY) || '{}');
    return {
      landscape: !!o.landscape, background: o.background || 'blank',
      strokes: (o.strokes || []).filter((s) => s && s.t && Array.isArray(s.p)).map((s) => ({ t: s.t, c: s.c, w: s.w, p: s.p.map((v) => v / 10000) })),
    };
  } catch { return { landscape: false, background: 'blank', strokes: [] }; }
}
function save(b) {
  try {
    localStorage.setItem(KEY, JSON.stringify({ landscape: b.landscape, background: b.background,
      strokes: b.strokes.map((s) => ({ t: s.t, c: s.c, w: s.w, p: s.p.map((v) => Math.round(v * 10000)) })) }));
  } catch { toast('The drawing is too big to keep in this browser. Download it to keep it.'); }
}

function strokePath(ctx, s) {
  const p = s.p;
  ctx.beginPath();
  if (p.length < 2) return;
  const [x0, y0, x1, y1] = [p[0], p[1], p[p.length - 2], p[p.length - 1]];
  if (s.t === 'Line') { ctx.moveTo(x0, y0); ctx.lineTo(x1, y1); return; }
  if (s.t === 'Rect') { ctx.rect(Math.min(x0, x1), Math.min(y0, y1), Math.abs(x1 - x0), Math.abs(y1 - y0)); return; }
  if (s.t === 'Ellipse') {
    ctx.ellipse((x0 + x1) / 2, (y0 + y1) / 2, Math.abs(x1 - x0) / 2, Math.abs(y1 - y0) / 2, 0, 0, Math.PI * 2);
    return;
  }
  ctx.moveTo(x0, y0);
  if (p.length === 2) { ctx.lineTo(x0 + 0.0001, y0); return; }
  for (let i = 2; i < p.length - 2; i += 2) ctx.quadraticCurveTo(p[i], p[i + 1], (p[i] + p[i + 2]) / 2, (p[i + 1] + p[i + 3]) / 2);
  ctx.lineTo(x1, y1);
}

function drawStrokes(ctx, w, strokes) {
  ctx.save();
  ctx.scale(w, w);
  ctx.lineJoin = 'round';
  for (const s of strokes) {
    ctx.lineWidth = s.w;
    ctx.lineCap = s.t === 'Marker' ? 'square' : 'round';
    if (s.t === 'Eraser') { ctx.globalCompositeOperation = 'destination-out'; ctx.strokeStyle = '#000'; ctx.globalAlpha = 1; }
    else { ctx.globalCompositeOperation = 'source-over'; ctx.strokeStyle = css(s.c); ctx.globalAlpha = s.t === 'Marker' ? 0x66 / 255 : 1; }
    strokePath(ctx, s);
    ctx.stroke();
  }
  ctx.restore();
}

function drawTemplate(ctx, w, h, b) {
  const mm = w / (b.landscape ? 297 : 210);
  ctx.save();
  ctx.strokeStyle = '#bdbdbd';
  ctx.fillStyle = '#a8a8a8';
  ctx.lineWidth = Math.max(1, 0.25 * mm);
  if (b.background === 'lines') {
    ctx.beginPath();
    for (let y = 25 * mm; y < h - 10 * mm; y += 8 * mm) { ctx.moveTo(12 * mm, y); ctx.lineTo(w - 12 * mm, y); }
    ctx.stroke();
  } else if (b.background === 'grid') {
    ctx.beginPath();
    for (let x = 5 * mm; x < w; x += 5 * mm) { ctx.moveTo(x, 0); ctx.lineTo(x, h); }
    for (let y = 5 * mm; y < h; y += 5 * mm) { ctx.moveTo(0, y); ctx.lineTo(w, y); }
    ctx.stroke();
  } else if (b.background === 'dots') {
    const r = Math.max(1.2, 0.35 * mm);
    for (let y = 5 * mm; y < h; y += 5 * mm) for (let x = 5 * mm; x < w; x += 5 * mm) { ctx.beginPath(); ctx.arc(x, y, r, 0, Math.PI * 2); ctx.fill(); }
  }
  ctx.restore();
}

/** The drawing as a PNG at print resolution (A4, 300 dpi). */
function exportPng(b) {
  const w = b.landscape ? 3508 : 2480, hgt = b.landscape ? 2480 : 3508;
  const c = document.createElement('canvas');
  c.width = w; c.height = hgt;
  const ctx = c.getContext('2d');
  ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, w, hgt);
  drawTemplate(ctx, w, hgt, b);
  const layer = document.createElement('canvas');
  layer.width = w; layer.height = hgt;
  drawStrokes(layer.getContext('2d'), w, b.strokes);
  ctx.drawImage(layer, 0, 0);
  return new Promise((res, rej) => c.toBlob((x) => (x ? res(x) : rej(new Error("Couldn't draw the picture."))), 'image/png'));
}

export function openDrawScreen() {
  const b = load();
  const undone = [];
  let tool = 'Pen', ink = INKS[0], widthIdx = 1;
  let live = null, penSeen = false;

  const cv = h('canvas', { 'aria-label': 'Drawing page', role: 'img' });
  const desk = h('div.board-desk', cv);
  const layer = document.createElement('canvas'); // committed strokes
  let W = 0, H = 0, dpr = 1;

  function layout() {
    const aspect = b.landscape ? 210 / 297 : 297 / 210;
    const aw = desk.clientWidth - 28, ah = desk.clientHeight - 28;
    W = Math.max(50, Math.floor(Math.min(aw, ah / aspect)));
    H = Math.floor(W * aspect);
    dpr = Math.min(3, devicePixelRatio || 1);
    cv.style.width = W + 'px'; cv.style.height = H + 'px';
    cv.width = layer.width = Math.round(W * dpr);
    cv.height = layer.height = Math.round(H * dpr);
    rebuild();
  }
  function rebuild() {
    const l = layer.getContext('2d');
    l.clearRect(0, 0, layer.width, layer.height);
    drawStrokes(l, layer.width, b.strokes);
    paint();
  }
  function paint() {
    const ctx = cv.getContext('2d');
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, cv.width, cv.height);
    drawTemplate(ctx, cv.width, cv.height, b);
    if (live && live.t === 'Eraser') {
      const tmp = document.createElement('canvas');
      tmp.width = layer.width; tmp.height = layer.height;
      const t = tmp.getContext('2d');
      t.drawImage(layer, 0, 0);
      drawStrokes(t, tmp.width, [live]);
      ctx.drawImage(tmp, 0, 0);
    } else {
      ctx.drawImage(layer, 0, 0);
      if (live) drawStrokes(ctx, cv.width, [live]);
    }
    undoBtn.disabled = !b.strokes.length;
    redoBtn.disabled = !undone.length;
    nextBtn.disabled = !b.strokes.length;
  }

  const pos = (e) => { const r = cv.getBoundingClientRect(); return [(e.clientX - r.left) / r.width, (e.clientY - r.top) / r.width]; };
  cv.addEventListener('pointerdown', (e) => {
    if (e.pointerType === 'pen') penSeen = true;
    else if (e.pointerType === 'touch' && penSeen) return; // palm on the screen while using a stylus
    if (e.button > 0) return;
    e.preventDefault();
    cv.setPointerCapture(e.pointerId);
    const [x, y] = pos(e);
    const w = WIDTHS[widthIdx] * (tool === 'Marker' ? 3 : tool === 'Eraser' ? 2.5 : 1);
    live = { t: tool, c: ink, w, p: [x, y], id: e.pointerId };
    paint();
  });
  cv.addEventListener('pointermove', (e) => {
    if (!live || e.pointerId !== live.id) return;
    const evs = e.getCoalescedEvents ? e.getCoalescedEvents() : [e];
    for (const ev of evs.length ? evs : [e]) {
      const [x, y] = pos(ev);
      const p = live.p;
      if (SHAPES.has(live.t)) { p.length = 2; p.push(x, y); continue; }
      const lx = p[p.length - 2], ly = p[p.length - 1];
      if ((x - lx) ** 2 + (y - ly) ** 2 < 0.0000015) continue; // jitter
      p.push(x, y);
    }
    paint();
  });
  const finish = (e) => {
    if (!live || e.pointerId !== live.id) return;
    const { id, ...s } = live;
    live = null;
    if (!(SHAPES.has(s.t) && s.p.length < 4)) { b.strokes.push(s); undone.length = 0; save(b); }
    rebuild();
  };
  cv.addEventListener('pointerup', finish);
  cv.addEventListener('pointercancel', (e) => { if (live && e.pointerId === live.id) { live = null; paint(); } });

  const undo = () => { if (b.strokes.length) { undone.push(b.strokes.pop()); save(b); rebuild(); } };
  const redo = () => { if (undone.length) { b.strokes.push(undone.pop()); save(b); rebuild(); } };
  const undoBtn = iconBtn('undo', 'Undo', undo);
  const redoBtn = iconBtn('redo', 'Redo', redo);

  async function next() {
    const f = await task(isDevice() ? 'Preparing drawing' : 'Uploading drawing', async () => {
      const blob = await exportPng(b);
      const file = new File([blob], `Drawing ${stamp()}.png`, { type: 'image/png' });
      return (await backend().upload([file], { combine: false }))[0];
    });
    if (!f) return;
    addFiles([f]);
    openEditor(f, { replace: true });
  }
  const nextBtn = h('button.btn.accent.small', { type: 'button', onclick: next, style: { marginRight: '6px' } }, 'Next');
  const moreBtn = iconBtn('more', 'More', () => menu(moreBtn, [
    { label: 'Download PNG', icon: 'download', disabled: !b.strokes.length, onclick: () => task('Saving drawing', async () => deliver([{ blob: await exportPng(b), name: `Drawing ${stamp()}.png` }], false)) },
    canShareFiles() && { label: 'Share PNG…', icon: 'share', disabled: !b.strokes.length, onclick: () => task('Saving drawing', async () => deliver([{ blob: await exportPng(b), name: `Drawing ${stamp()}.png` }], true)) },
    'sep',
    { label: b.landscape ? 'Portrait page' : 'Landscape page', icon: b.landscape ? 'page' : 'landscape', onclick: () => { b.landscape = !b.landscape; save(b); layout(); } },
    'sep',
    ...[['blank', 'Blank paper'], ['lines', 'Lined paper'], ['grid', 'Grid paper'], ['dots', 'Dot paper']].map(([k, l]) => ({
      label: l, checked: b.background === k, onclick: () => { b.background = k; save(b); paint(); },
    })),
    'sep',
    { label: 'Clear board', icon: 'trash', danger: true, disabled: !b.strokes.length, onclick: async () => {
      if (await confirmDialog('Clear the board?', 'Everything on it is removed.', 'Clear', true)) { b.strokes = []; undone.length = 0; save(b); rebuild(); }
    } },
  ]), { 'aria-haspopup': 'menu' });

  const toolRow = h('div.toolrow', { role: 'radiogroup', 'aria-label': 'Tool' });
  const inkRow = h('div.toolrow', { role: 'radiogroup', 'aria-label': 'Ink and width', style: { alignItems: 'center' } });
  function renderTools() {
    clear(toolRow, TOOLS.map(([t, ic, l]) => h('button.tool', {
      type: 'button', role: 'radio', 'aria-checked': String(tool === t), class: tool === t ? 'on' : '', onclick: () => { tool = t; renderTools(); },
    }, icon(ic, 's'), l)));
    clear(inkRow,
      INKS.map((c, i) => h('button.swatch', {
        type: 'button', role: 'radio', 'aria-checked': String(ink === c), 'aria-label': ['Black', 'Dark grey', 'Grey', 'Light grey'][i] + ' ink',
        class: ink === c ? 'on' : '', style: { backgroundColor: css(c) }, onclick: () => { ink = c; if (tool === 'Eraser') tool = 'Pen'; renderTools(); },
      })),
      h('span', { style: { width: '10px', flex: 'none' } }),
      WIDTHS.map((_, i) => h('button.width', {
        type: 'button', role: 'radio', 'aria-checked': String(widthIdx === i), 'aria-label': ['Fine', 'Medium', 'Thick', 'Very thick'][i],
        class: widthIdx === i ? 'on' : '', onclick: () => { widthIdx = i; renderTools(); },
      }, h('i', { style: { width: 4 + i * 4 + 'px', height: 4 + i * 4 + 'px' } }))));
  }
  renderTools();

  const el = h('div.overlay', { role: 'dialog', 'aria-label': 'Whiteboard', 'data-drop': 'own' },
    h('div.topbar', iconBtn('back', 'Back', closeOverlay), h('div.title.grow', 'Whiteboard'), undoBtn, redoBtn, moreBtn, nextBtn),
    h('div.board-layout', desk, h('div.tools', toolRow, inkRow,
      h('p.hint', { style: { margin: 0 } }, 'Next opens it in the editor to print. Your drawing stays here until you clear it.'))));
  const onResize = () => layout();
  addEventListener('resize', onResize);
  openOverlay(el, {
    onClose: () => removeEventListener('resize', onResize),
    onKey: (e) => {
      const k = e.key.toLowerCase();
      if ((e.metaKey || e.ctrlKey) && k === 'z') { e.preventDefault(); e.shiftKey ? redo() : undo(); return true; }
      if ((e.metaKey || e.ctrlKey) && k === 'y') { e.preventDefault(); redo(); return true; }
      return false;
    },
  });
  setTimeout(layout, 0);
}
