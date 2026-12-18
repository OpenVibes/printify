// The editor: live preview of exactly what will print, crop, rotate, filters, layout, page
// picker, save menu and Print. Works the same with a server or on this device.
import { defaultSettings } from '../api.js';
import { backend } from '../backend.js';
import { h, clear, icon, iconBtn, menu, toast, debounce, authImg, plural, canShareFiles, stem, dialog } from '../ui.js';
import {
  state, openOverlay, closeOverlay, print, exportEdited, saveEditedCopy, downloadOriginal, subscribe, isDevice,
} from '../app.js';

const FILTERS = [['none', 'Original'], ['document', 'Document'], ['bw', 'Black & white'], ['photo', 'Photo']];
const FILTER_HINT = {
  document: 'Cleans up phone photos of paper: white background, dark text, no shadows.',
  bw: 'Pure black and white. Move Threshold to keep more or less ink.',
  photo: 'Stretches contrast and sharpens for photos.',
};
const PAPERS = ['A4', 'A5', 'B5', 'Letter', 'Legal'];

/** '1-3,5' <-> a set of 1-based page numbers. Invalid text gives null. */
export function pagesToSet(spec, n) {
  const all = new Set(Array.from({ length: n }, (_, i) => i + 1));
  if (!spec || !spec.trim()) return all;
  const out = new Set();
  for (const part of spec.replace(/\s/g, '').split(',')) {
    if (!part) continue;
    const m = /^(\d*)-(\d*)$|^(\d+)$/.exec(part);
    if (!m || part === '-') return null;
    let a, b;
    if (m[3]) a = b = +m[3];
    else { a = m[1] ? +m[1] : 1; b = m[2] ? +m[2] : n; }
    if (a < 1 || b > n || a > b) return null;
    for (let i = a; i <= b; i++) out.add(i);
  }
  return out;
}
export function setToSpec(set, n) {
  const pages = [...set].sort((a, b) => a - b);
  if (pages.length === n) return '';
  const parts = [];
  for (let i = 0; i < pages.length; i++) {
    let j = i;
    while (j + 1 < pages.length && pages[j + 1] === pages[j] + 1) j++;
    parts.push(j > i ? `${pages[i]}-${pages[j]}` : `${pages[i]}`);
    i = j;
  }
  return parts.join(',');
}

export function openEditorScreen(file, { initial, title = '', saved = false, replace = false } = {}) {
  const device = isDevice();
  const s = initial ? structuredClone(initial) : defaultSettings();
  if (!device && !initial && state.printer.color === false && file.kind === 'image') s.filter = 'none';
  let jobTitle = title || file.name;
  let keep = saved;
  let sheet = 1, sheets = 1, seq = 0, lastUrl = null;
  let panelTab = 'edit', collapsed = false;
  const n = file.page_count || 1;
  const abort = { c: null };

  // ---------------------------------------------------------- preview
  const img = h('img.sheet', { alt: 'Preview of the printed sheet' });
  const banner = h('div.banner', { hidden: true, role: 'status' });
  const sheetLabel = h('span', { style: { padding: '0 4px', minWidth: '64px', textAlign: 'center' } });
  const prevBtn = iconBtn('left', 'Previous sheet', () => go(sheet - 1));
  const nextBtn = iconBtn('right', 'Next sheet', () => go(sheet + 1));
  const sheetNav = h('div.sheetnav', { hidden: true }, prevBtn, sheetLabel, nextBtn);
  const stage = h('div.stage', img, banner, sheetNav);

  function go(k) { if (k >= 1 && k <= sheets) { sheet = k; refresh(true); } }
  function showBusy(on) {
    img.classList.toggle('loading', on);
    if (on) { banner.className = 'banner busy'; clear(banner, h('span.spin'), 'Updating preview'); }
    banner.hidden = !on;
  }
  function showError(msg) { banner.className = 'banner err'; banner.textContent = msg; banner.hidden = false; }

  async function load() {
    const my = ++seq;
    abort.c?.abort();
    abort.c = new AbortController();
    const slow = setTimeout(() => { if (my === seq) showBusy(true); }, 250);
    try {
      const w = Math.min(device ? 1300 : 1800, Math.max(500, Math.round(stage.clientWidth * (devicePixelRatio || 1))));
      const r = await backend().preview(file, s, sheet, w, abort.c.signal);
      if (my !== seq) { URL.revokeObjectURL(r.url); return; }
      sheets = r.sheets;
      if (sheet > sheets) { sheet = sheets; return load(); }
      if (lastUrl) URL.revokeObjectURL(lastUrl);
      lastUrl = r.url;
      img.src = r.url;
      banner.hidden = true;
      sheetNav.hidden = sheets < 2;
      sheetLabel.textContent = `Sheet ${sheet} of ${sheets}`;
      prevBtn.disabled = sheet <= 1; nextBtn.disabled = sheet >= sheets;
      subtitle.textContent = summary();
      printBtn.disabled = false;
    } catch (e) {
      if (e.name === 'AbortError' || my !== seq) return;
      showError(e.message || 'Could not draw the preview.');
      if (/page/i.test(e.message || '')) printBtn.disabled = true;
    } finally {
      clearTimeout(slow);
      if (my === seq) img.classList.remove('loading');
    }
  }
  const debounced = debounce(load, 320);
  function refresh(now = false) { now ? (debounced.cancel(), load()) : debounced(); }

  // ---------------------------------------------------------- settings changes
  function set(patch, { rerender = true } = {}) {
    Object.assign(s, patch);
    if (rerender) renderPanel();
    renderStrip();
    refresh();
  }

  // ---------------------------------------------------------- page strip
  const strip = h('div.strip-wrap');
  function selectedPages() { return pagesToSet(s.pages, n) || new Set(Array.from({ length: n }, (_, i) => i + 1)); }
  function setPages(set) {
    if (!set.size) { toast('Keep at least one page.'); return; }
    s.pages = setToSpec(set, n);
    if (panelTab === 'layout') renderPanel();
    renderStrip();
    refresh();
  }
  const stripThumbs = new Map();
  function renderStrip() {
    if (n < 2) return clear(strip);
    const sel = selectedPages();
    let list = strip.querySelector('.list');
    if (!list) {
      list = h('div.list', { role: 'group', 'aria-label': 'Pages to print' });
      for (let p = 1; p <= n; p++) {
        const box = h('button.box', { type: 'button', onclick: () => { const x = selectedPages(); x.has(p) ? x.delete(p) : x.add(p); setPages(x); } },
          authImg(() => backend().page(file, p, 160)), h('span.check', icon('check', 's')));
        const el = h('div.pg', box, h('div', p));
        stripThumbs.set(p, { el, box });
        list.append(el);
      }
      clear(strip, h('div.strip',
        h('div.head', h('b.grow', { style: { fontSize: '13px' }, class: 'pages-count' }),
          h('button.link', { type: 'button', onclick: pageGrid }, icon('grid', 's'), ' All pages')),
        list));
    }
    strip.querySelector('.pages-count').textContent = `Pages: ${sel.size} of ${n}`;
    for (const [p, { el, box }] of stripThumbs) {
      const on = sel.has(p);
      el.classList.toggle('on', on);
      box.setAttribute('aria-pressed', String(on));
      box.setAttribute('aria-label', `Page ${p}`);
    }
  }
  function pageGrid() {
    let sel = selectedPages();
    const grid = h('div.grid.small', { style: { gridTemplateColumns: 'repeat(auto-fill, minmax(84px, 1fr))', maxHeight: '55vh', overflowY: 'auto', padding: '4px' } });
    const count = h('span.hint');
    const tiles = [];
    for (let p = 1; p <= n; p++) {
      const box = h('button.box', { type: 'button', 'aria-label': `Page ${p}`, onclick: () => { sel.has(p) ? sel.delete(p) : sel.add(p); paint(); } },
        authImg(() => backend().page(file, p, 160)), h('span.check', icon('check', 's')));
      const el = h('div.pg', { style: { width: 'auto' } }, box, h('div', p));
      tiles.push([p, el, box]);
      grid.append(el);
    }
    const paint = () => {
      for (const [p, el, box] of tiles) { el.classList.toggle('on', sel.has(p)); box.setAttribute('aria-pressed', String(sel.has(p))); }
      count.textContent = `${sel.size} of ${n} selected`;
    };
    const pick = (fn) => { sel = new Set(Array.from({ length: n }, (_, i) => i + 1).filter(fn)); paint(); };
    paint();
    const close = dialog({
      title: 'Pages to print', wide: true,
      body: h('div', h('div.chips', { style: { marginBottom: '10px' } },
        h('button.chip', { type: 'button', onclick: () => pick(() => true) }, 'All'),
        h('button.chip', { type: 'button', onclick: () => pick(() => false) }, 'None'),
        h('button.chip', { type: 'button', onclick: () => pick((p) => p % 2) }, 'Odd'),
        h('button.chip', { type: 'button', onclick: () => pick((p) => !(p % 2)) }, 'Even')), grid, count),
      actions: [h('button.btn.ghost.small', { type: 'button', onclick: () => close() }, 'Cancel'),
        h('button.btn.small', { type: 'button', onclick: () => { if (!sel.size) { toast('Choose at least one page.'); return; } close(); setPages(sel); } }, 'Done')],
    });
  }

  // ---------------------------------------------------------- panels
  const tabs = h('div.seg.tabs', { role: 'tablist' });
  const body = h('div.body', { role: 'tabpanel' });
  const panel = h('div.panel', tabs, body);
  const TABS = [['edit', 'Edit'], ['layout', 'Layout'], ...(device ? [] : [['print', 'Print']])];

  const chips = (opts, cur, onPick, label) => h('div.chips', { role: 'radiogroup', 'aria-label': label },
    opts.map(([v, l]) => h('button.chip', { type: 'button', role: 'radio', 'aria-checked': String(cur === v), class: cur === v ? 'on' : '', onclick: () => onPick(v) }, l)));
  const seg = (opts, cur, onPick, label) => h('div.seg', { role: 'radiogroup', 'aria-label': label },
    opts.map(([v, l]) => h('button', { type: 'button', role: 'radio', 'aria-checked': String(cur === v), class: cur === v ? 'on' : '', onclick: () => onPick(v) }, l)));
  const label = (t) => h('div.label', t);
  function slider(name, value, min, max, onInput) {
    const out = h('span', { style: { width: '42px', textAlign: 'right', fontVariantNumeric: 'tabular-nums' } }, value > 0 && min < 0 ? '+' + value : value);
    const r = h('input', {
      type: 'range', min, max, value, 'aria-label': name,
      oninput: () => { const v = +r.value; out.textContent = v > 0 && min < 0 ? '+' + v : v; onInput(v); },
    });
    return h('div.slider-row', h('span', { style: { width: '84px' } }, name), r, out);
  }
  function toggle(title, hint, checked, onChange) {
    const input = h('input', { type: 'checkbox', checked, onchange: () => onChange(input.checked) });
    return h('label.switch', input, h('span.grow', h('div', { style: { fontWeight: 550 } }, title), hint && h('div.hint', hint)));
  }
  const printerColor = () => (device ? backend().color : state.printer.color);

  function renderPanel() {
    clear(tabs, TABS.map(([id, l]) => h('button', {
      type: 'button', role: 'tab', 'aria-selected': String(panelTab === id), class: panelTab === id ? 'on' : '',
      onclick: () => { collapsed = panelTab === id ? !collapsed : false; panelTab = id; renderPanel(); },
    }, l)));
    body.hidden = collapsed;
    if (panelTab === 'edit') {
      clear(body,
        h('div.row', { style: { marginTop: '6px', flexWrap: 'wrap', gap: '8px' } },
          h('button.btn.outline.small', { type: 'button', onclick: openCrop }, icon('crop', 's'), 'Crop'),
          iconBtn('rotl', 'Rotate left', () => set({ rotate: (s.rotate + 270) % 360 })),
          iconBtn('rotr', 'Rotate right', () => set({ rotate: (s.rotate + 90) % 360 })),
          h('span.grow'),
          h('button.link', { type: 'button', onclick: () => set({ rotate: 0, crop: { left: 0, top: 0, right: 0, bottom: 0 }, filter: 'none', brightness: 0, contrast: 0, threshold: 160, sharpen: false, invert: false }) }, 'Reset')),
        label('Filter'),
        chips(FILTERS, s.filter, (v) => set({ filter: v }), 'Filter'),
        h('p.hint', { style: { margin: '6px 0 0' } }, FILTER_HINT[s.filter] || (printerColor() ? 'Prints as it is.' : 'Prints as it is, in grayscale.')),
        slider('Brightness', s.brightness, -100, 100, (v) => set({ brightness: v }, { rerender: false })),
        slider('Contrast', s.contrast, -100, 100, (v) => set({ contrast: v }, { rerender: false })),
        s.filter === 'bw' && slider('Threshold', s.threshold, 1, 254, (v) => set({ threshold: v }, { rerender: false })),
        toggle('Sharpen', '', s.sharpen, (v) => set({ sharpen: v })),
        toggle('Invert', 'White on black.', s.invert, (v) => set({ invert: v })));
    } else if (panelTab === 'layout') {
      const pagesInput = h('input.input', {
        value: s.pages || '', placeholder: n > 1 ? `All ${n} pages, or e.g. 1-3,5` : 'All pages', 'aria-label': 'Page ranges', disabled: n < 2,
        oninput: () => { s.pages = pagesInput.value; renderStrip(); refresh(); },
      });
      clear(body,
        label('Paper'), chips(PAPERS.map((p) => [p, p]), s.paper, (v) => set({ paper: v }), 'Paper'),
        label('Orientation'), seg([['auto', 'Auto'], ['portrait', 'Portrait'], ['landscape', 'Landscape']], s.orientation, (v) => set({ orientation: v }), 'Orientation'),
        label('Size'), seg([['fit', 'Fit page'], ['fill', 'Fill page'], ['actual', 'Actual size']], s.fit, (v) => set({ fit: v }), 'Size'),
        label('Pages per sheet'), seg([[1, '1'], [2, '2'], [4, '4']], s.nup, (v) => set({ nup: v }), 'Pages per sheet'),
        slider('Margin', s.margin_mm, 0, 20, (v) => set({ margin_mm: v }, { rerender: false })),
        label('Pages'), pagesInput);
    } else {
      const titleInput = h('input.input', { value: jobTitle, 'aria-label': 'Job name', oninput: () => { jobTitle = titleInput.value; } });
      const duplex = state.printer.duplex || 'manual';
      clear(body,
        label('Job name'), titleInput,
        duplex !== 'none' && toggle(duplex === 'auto' ? 'Two-sided' : 'Two-sided (manual)',
          duplex === 'auto' ? 'Prints on both sides of the paper.' : 'Prints the odd side first, then asks you to put the stack back in.',
          s.manual_duplex, (v) => { s.manual_duplex = v; }),
        toggle('Draft quality', 'Lighter print that uses less ink or toner. Good for drafts.', s.toner_save, (v) => { s.toner_save = v; }),
        toggle('Keep in Saved jobs', 'Reprint later in one click.', keep, (v) => { keep = v; }));
    }
  }

  // ---------------------------------------------------------- actions
  const copiesVal = h('b', s.copies);
  const stepper = !device && h('div.stepper', { role: 'group', 'aria-label': 'Copies' },
    iconBtn('minus', 'Fewer copies', () => { if (s.copies > 1) { s.copies--; copiesVal.textContent = s.copies; } }),
    h('div.val', copiesVal, h('small', 'copies')),
    iconBtn('plus', 'More copies', () => { if (s.copies < 99) { s.copies++; copiesVal.textContent = s.copies; } }));
  const saveBtn = h('button.savebtn', { type: 'button', 'aria-haspopup': 'menu', onclick: () => saveMenu(saveBtn) }, icon('download'), 'Save');
  const printBtn = h('button.btn.accent.big.grow', { type: 'button', onclick: doPrint }, icon('print', 's'), device ? 'Print…' : 'Print');
  const offline = h('div.offline-note.hint');
  const actions = h('div.actions-bar', stepper, saveBtn, printBtn);
  function renderOffline() {
    if (device) return clear(offline);
    const p = state.printer;
    offline.hidden = p.online;
    clear(offline, !p.online && [h('span.dot', { style: { background: 'var(--off)' } }),
      p.state === 'unreachable' ? "Can't reach the server." : 'Printer is offline. The job waits and prints when it comes back.']);
  }

  function saveMenu(anchor) {
    const share = canShareFiles();
    menu(anchor, [
      { note: 'With your edits, in colour' },
      { label: 'Download PDF', icon: 'pdf', onclick: () => exportEdited(file, s, 'pdf', false) },
      { label: sheets > 1 ? `Download ${sheets} PNG images` : 'Download PNG image', icon: 'image', onclick: () => exportEdited(file, s, 'png', false) },
      share && { label: 'Share PDF…', icon: 'share', onclick: () => exportEdited(file, s, 'pdf', true) },
      share && { label: 'Share PNG…', icon: 'share', onclick: () => exportEdited(file, s, 'png', true) },
      'sep',
      { label: 'Keep edited copy in library', icon: 'plus', onclick: () => saveEditedCopy(file, s) },
      { label: 'Download original', icon: 'download', onclick: () => downloadOriginal(file) },
    ], { above: true });
  }

  async function doPrint() {
    if (printBtn.disabled) return;
    printBtn.disabled = true;
    try {
      if (device) { await print(file, s); return; }
      const j = await print(file, s, jobTitle.trim() || file.name, keep);
      if (j) closeOverlay();
    } finally { printBtn.disabled = false; }
  }

  // ---------------------------------------------------------- crop
  async function openCrop() {
    const first = [...selectedPages()].sort((a, b) => a - b)[0] || 1;
    let c = { ...s.crop };
    const pic = h('img', { alt: `Page ${first}` });
    const rect = h('div.rect', { 'data-mode': 'move' },
      ['tl', 'tr', 'bl', 'br'].map((k) => h('div.h.' + k, { 'data-mode': k })),
      ['l', 'r', 't', 'b'].map((k) => h('div.e.' + k, { 'data-mode': k })));
    const frame = h('div.frame', pic, rect);
    const area = h('div.area', frame);
    const paint = () => Object.assign(rect.style, {
      left: c.left * 100 + '%', top: c.top * 100 + '%', right: c.right * 100 + '%', bottom: c.bottom * 100 + '%',
    });
    const fitFrame = () => {
      if (!pic.naturalWidth) return;
      const aw = area.clientWidth - 72, ah = area.clientHeight - 56;
      const sc = Math.min(aw / pic.naturalWidth, ah / pic.naturalHeight);
      pic.style.width = Math.round(pic.naturalWidth * sc) + 'px';
      pic.style.height = Math.round(pic.naturalHeight * sc) + 'px';
    };
    let drag = null;
    const MIN = 0.05;
    rect.addEventListener('pointerdown', (e) => {
      const mode = e.target.dataset.mode;
      if (!mode) return;
      e.preventDefault();
      rect.setPointerCapture(e.pointerId);
      drag = { mode, x: e.clientX, y: e.clientY, c0: { ...c }, w: pic.clientWidth, h: pic.clientHeight };
    });
    rect.addEventListener('pointermove', (e) => {
      if (!drag) return;
      const dx = (e.clientX - drag.x) / drag.w, dy = (e.clientY - drag.y) / drag.h;
      const o = drag.c0, m = drag.mode;
      const n2 = { ...o };
      const lim = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
      if (m === 'move') {
        const dxx = lim(dx, -o.left, o.right), dyy = lim(dy, -o.top, o.bottom);
        Object.assign(n2, { left: o.left + dxx, right: o.right - dxx, top: o.top + dyy, bottom: o.bottom - dyy });
      } else {
        if (m.includes('l')) n2.left = lim(o.left + dx, 0, 1 - o.right - MIN);
        if (m.includes('r')) n2.right = lim(o.right - dx, 0, 1 - o.left - MIN);
        if (m.includes('t')) n2.top = lim(o.top + dy, 0, 1 - o.bottom - MIN);
        if (m.includes('b')) n2.bottom = lim(o.bottom - dy, 0, 1 - o.top - MIN);
      }
      c = n2; paint();
    });
    const end = () => { drag = null; };
    rect.addEventListener('pointerup', end);
    rect.addEventListener('pointercancel', end);
    const round = (v) => Math.round(v * 10000) / 10000;
    const done = () => { set({ crop: { left: round(c.left), top: round(c.top), right: round(c.right), bottom: round(c.bottom) } }); closeOverlay(); };
    const el = h('div.overlay.crop', { 'data-drop': 'own', role: 'dialog', 'aria-label': 'Crop' },
      h('div.topbar', h('button.btn.ghost.small', { type: 'button', onclick: closeOverlay }, 'Cancel'),
        h('div.title.grow', { style: { textAlign: 'center' } }, 'Crop'),
        h('button.btn.accent.small', { type: 'button', onclick: done }, 'Done')),
      area,
      h('div.foot', h('p.hint', { style: { color: '#bbb', margin: 0 } }, s.rotate ? 'Shown before rotating. The crop applies to every page.' : (n > 1 ? 'The crop applies to every page.' : 'Drag the corners or edges.')),
        h('button.btn.ghost.small', { type: 'button', style: { color: '#fff' }, onclick: () => { c = { left: 0, top: 0, right: 0, bottom: 0 }; paint(); } }, 'Reset crop')));
    const onResize = () => fitFrame();
    addEventListener('resize', onResize);
    openOverlay(el, {
      onKey: (e) => { if (e.key === 'Enter') { done(); return true; } return false; },
      onClose: () => removeEventListener('resize', onResize),
    });
    pic.onload = () => { fitFrame(); paint(); };
    try { pic.src = await backend().page(file, first, 1400); } catch (e) { toast(e.message); }
    paint();
  }

  // ---------------------------------------------------------- screen
  const subtitle = h('div.subtitle.ellipsis');
  const summary = () => {
    const bits = [plural(n, 'page')];
    const sel = selectedPages().size;
    if (sel !== n) bits.push(`${sel} chosen`);
    bits.push(plural(sheets, 'sheet'));
    return bits.join(' · ');
  };
  const top = h('div.topbar',
    iconBtn('back', 'Back', closeOverlay),
    h('div.grow', { style: { minWidth: 0 } }, h('div.title.ellipsis', { title: file.name }, file.name), subtitle));
  const side = h('div.side', panel, actions, offline);
  const el = h('div.overlay', { 'data-drop': 'own', role: 'dialog', 'aria-label': `Edit ${file.name}` },
    top, h('div.editor', stage, strip, side));

  const unsub = subscribe((what) => { if (what === 'printer') { renderOffline(); if (panelTab === 'print') renderPanel(); } });
  const onResize = debounce(() => refresh(true), 250);
  addEventListener('resize', onResize);
  openOverlay(el, {
    replace,
    onClose: () => { unsub(); removeEventListener('resize', onResize); abort.c?.abort(); debounced.cancel(); seq++; if (lastUrl) URL.revokeObjectURL(lastUrl); },
    onKey: (e) => {
      if (e.target.closest?.('input, textarea')) return false;
      if (e.key === 'ArrowLeft' && sheets > 1) { go(sheet - 1); return true; }
      if (e.key === 'ArrowRight' && sheets > 1) { go(sheet + 1); return true; }
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'p') { e.preventDefault(); doPrint(); return true; }
      return false;
    },
  });
  renderPanel();
  renderStrip();
  renderOffline();
  setTimeout(() => refresh(true), 0);
}

export { stem };
