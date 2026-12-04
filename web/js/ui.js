// Small DOM helpers, icons, menus, dialogs, toasts and file delivery.
import { imageUrl } from './api.js';

/** h('div.card.pad', {onclick}, child, ...) */
export function h(tag, props, ...kids) {
  const [name, ...classes] = tag.split('.');
  const el = name === 'svg' || name === 'path' ? document.createElementNS('http://www.w3.org/2000/svg', name) : document.createElement(name || 'div');
  if (classes.length) el.setAttribute('class', classes.join(' '));
  if (props && (typeof props !== 'object' || props instanceof Node || Array.isArray(props))) { kids.unshift(props); props = null; }
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2).toLowerCase(), v);
    else if (k === 'style' && typeof v === 'object') Object.assign(el.style, v);
    else if (k === 'class') el.setAttribute('class', [el.getAttribute('class'), v].filter(Boolean).join(' '));
    else if (!(el instanceof SVGElement) && k in el && !k.includes('-') && k !== 'list') {
      try { el[k] = v; } catch { el.setAttribute(k, v); }
    } else el.setAttribute(k, v === true ? '' : v);
  }
  append(el, kids);
  return el;
}
function append(el, kids) {
  for (const k of kids.flat(Infinity)) {
    if (k == null || k === false) continue;
    el.append(k instanceof Node ? k : document.createTextNode(String(k)));
  }
}
export function clear(el, ...kids) { el.replaceChildren(); append(el, kids); return el; }

// ------------------------------------------------------------------ icons (drawn for Printify)
const P = {
  home: 'M4 11.5 12 5l8 6.5M6.5 9.5V19h11V9.5M10 19v-5h4v5',
  library: 'M4 6.5h6l2 2h8V18a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1zM4 6.5V5.8A.8.8 0 0 1 4.8 5H9l1.5 1.5',
  jobs: 'M7 9V4h10v5M7 17H5a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1h14a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-2M7 14h10v6H7zM16.5 11.5h.01',
  print: 'M7 9V4h10v5M7 17H5a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1h14a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-2M7 14h10v6H7z',
  settings: 'M4 7h9M17 7h3M4 17h3M11 17h9M15 5v4M9 15v4',
  image: 'M5 5h14v14H5zM5 16l4-4 3 3 2-2 5 5M14.5 9.5h.01',
  pdf: 'M7 3.5h7l4 4V20H7zM14 3.5V8h4M9.5 12.5h5M9.5 15.5h5',
  camera: 'M4 8.5h3.5L9 6h6l1.5 2.5H20V18H4zM12 15.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z',
  text: 'M5 6V5h14v1M12 5v14M9.5 19h5',
  draw: 'M4 17c3-6 5-9 7-9 3 0-2 9 1 9 2 0 3-4 5-5M15.5 4.5l4 4-6 6h-4v-4z',
  merge: 'M6 4v5a3 3 0 0 0 3 3h6a3 3 0 0 1 3 3v5M18 4v5a3 3 0 0 1-3 3M15 17l3 3 3-3',
  back: 'M19 12H5M11 6l-6 6 6 6',
  more: 'M12 6h.01M12 12h.01M12 18h.01',
  close: 'M6 6l12 12M18 6 6 18',
  check: 'M5 12.5l4.5 4.5L19 7.5',
  plus: 'M12 5v14M5 12h14',
  minus: 'M5 12h14',
  trash: 'M5 7h14M10 7V4.5h4V7M7 7l1 13h8l1-13M10.5 11v5M13.5 11v5',
  download: 'M12 4v11M7 10.5l5 5 5-5M5 19.5h14',
  share: 'M12 15V4M7.5 8.5 12 4l4.5 4.5M6 12v7.5h12V12',
  edit: 'M5 19l1-4L16 5l3 3L9 18zM13.5 7.5l3 3',
  star: 'M12 4.5l2.3 4.7 5.2.8-3.8 3.6.9 5.2L12 16.4l-4.6 2.4.9-5.2-3.8-3.6 5.2-.8z',
  crop: 'M7 3v14h14M3 7h14v14',
  rotl: 'M5 12a7 7 0 1 0 2.2-5.1M4.5 4v4h4',
  rotr: 'M19 12a7 7 0 1 1-2.2-5.1M19.5 4v4h-4',
  reset: 'M4 12a8 8 0 1 0 2.5-5.8L4 8.5M4 4v4.5h4.5',
  undo: 'M9 14 4 9l5-5M4 9h10a6 6 0 0 1 0 12h-3',
  redo: 'M15 14l5-5-5-5M20 9H10a6 6 0 0 0 0 12h3',
  pen: 'M5 19l1-4L16 5l3 3L9 18zM5 19h4',
  marker: 'M9 15l-3 3 2 2h5l2-2M9 15l6-10 4 3-6 10zM9 15l4 3',
  eraser: 'M8.5 19.5 4 15l9.5-9.5 6 6-8 8zM20 19.5H8.5M8 11l6 6',
  line: 'M5 19 19 5',
  rect: 'M5 6h14v12H5z',
  circle: 'M12 19a7 7 0 1 0 0-14 7 7 0 0 0 0 14z',
  key: 'M14.5 13a4.5 4.5 0 1 0-4-2.4L4 17v3h3l1-1v-2h2l1.6-1.6A4.5 4.5 0 0 0 14.5 13zM15.5 8.5h.01',
  lock: 'M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3',
  logout: 'M10 5H5v14h5M14 8l4 4-4 4M18 12H9',
  copy: 'M9 9h10v10H9zM5 15V5h10',
  search: 'M11 17.5a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13zM16 16l4 4',
  eye: 'M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12zM12 14.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z',
  eyeoff: 'M4 4l16 16M9.9 6a9 9 0 0 1 2.1-.5c6 0 9.5 6.5 9.5 6.5a16 16 0 0 1-2.6 3.3M6.5 7.6A16 16 0 0 0 2.5 12S6 18.5 12 18.5a9 9 0 0 0 3.8-.8M10.2 10.2a2.5 2.5 0 0 0 3.6 3.6',
  left: 'M15 5l-7 7 7 7',
  right: 'M9 5l7 7-7 7',
  up: 'M6 15l6-6 6 6',
  down: 'M6 9l6 6 6-6',
  grid: 'M5 5h5v6H5zM14 5h5v6h-5zM5 14h5v5H5zM14 14h5v5h-5z',
  drag: 'M9 6h.01M15 6h.01M9 12h.01M15 12h.01M9 18h.01M15 18h.01',
  upload: 'M12 16V5M7 9.5l5-5 5 5M5 19.5h14',
  spark: 'M12 3.5c.7 4 2.8 6.1 6.5 6.8-3.7.7-5.8 2.8-6.5 6.8-.7-4-2.8-6.1-6.5-6.8 3.7-.7 5.8-2.8 6.5-6.8zM18.5 15.5c.3 1.7 1.1 2.5 2.5 2.8-1.4.3-2.2 1.1-2.5 2.8-.3-1.7-1.1-2.5-2.5-2.8 1.4-.3 2.2-1.1 2.5-2.8z',
  file: 'M7 3.5h7l4 4V20H7zM14 3.5V8h4',
  server: 'M4.5 5h15v5.5h-15zM4.5 13.5h15V19h-15zM8 7.75h.01M8 16.25h.01M12 7.75h4M12 16.25h4',
  page: 'M6 3.5h12v17H6z',
  landscape: 'M3.5 6h17v12h-17z',
};
export function icon(name, cls = '') {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', 'i' + (cls ? ' ' + cls : ''));
  svg.setAttribute('aria-hidden', 'true');
  const p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  p.setAttribute('d', P[name] || P.file);
  if (name === 'more') { p.setAttribute('stroke-width', '3.2'); }
  if (name === 'drag') { p.setAttribute('stroke-width', '3'); }
  svg.append(p);
  return svg;
}
/** The Printify mark: a sheet coming out of a printer slot. */
export function logo(size = 40) {
  const el = h('div.logo', { style: { width: size + 'px', height: size + 'px', borderRadius: size * 0.28 + 'px' } });
  el.innerHTML = `<svg viewBox="0 0 24 24" width="${size * 0.62}" height="${size * 0.62}" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 9.5h16v6H4zM7.5 15.5V20h9v-4.5M7.5 9.5V4h9v5.5"/><path d="M10 17.8h4" stroke-width="1.6"/></svg>`;
  return el;
}

export function iconBtn(name, label, onclick, props = {}) {
  return h('button.icon-btn', { type: 'button', 'aria-label': label, title: label, onclick, ...props }, icon(name));
}

// ------------------------------------------------------------------ text helpers
export function ago(sec) {
  const diff = Date.now() / 1000 - sec;
  if (diff < 60) return 'just now';
  if (diff < 3600) return `${Math.floor(diff / 60)} min ago`;
  if (diff < 86400) return `${Math.floor(diff / 3600)} h ago`;
  if (diff < 7 * 86400) return `${Math.floor(diff / 86400)} d ago`;
  return new Date(sec * 1000).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });
}
export function sizeLabel(b) {
  if (b < 1024) return `${b} B`;
  if (b < 1024 * 1024) return `${Math.floor(b / 1024)} KB`;
  return `${(b / 1024 / 1024).toFixed(1)} MB`;
}
export const plural = (n, word, many = word + 's') => `${n} ${n === 1 ? word : many}`;
export function stamp() {
  const d = new Date();
  return `${d.getDate()} ${d.toLocaleString('en', { month: 'short' })} ${String(d.getHours()).padStart(2, '0')}.${String(d.getMinutes()).padStart(2, '0')}`;
}
export const stem = (name) => (name.lastIndexOf('.') > 0 && name.length - name.lastIndexOf('.') <= 6 ? name.slice(0, name.lastIndexOf('.')) : name);

// ------------------------------------------------------------------ toasts
let toastBox;
export function toast(msg, action, onAction, ms = 4200) {
  if (!toastBox) { toastBox = h('div.toasts', { role: 'status', 'aria-live': 'polite' }); document.body.append(toastBox); }
  toastBox.classList.toggle('lift', !!document.querySelector('.overlay .actions-bar, .overlay .footer, .overlay .tools'));
  const el = h('div.toast', h('span.grow', msg), action && h('button', { type: 'button', onclick: () => { el.remove(); onAction(); } }, action));
  toastBox.append(el);
  while (toastBox.children.length > 3) toastBox.firstChild.remove();
  setTimeout(() => el.remove(), action ? ms + 2500 : ms);
}
export function showError(e) {
  if (e?.name === 'AbortError') return;
  toast(e?.message || 'Something went wrong.');
}

// ------------------------------------------------------------------ menus
let openMenu = null;
export function closeMenu() {
  if (!openMenu) return;
  const { el, anchor, cleanup } = openMenu;
  openMenu = null;
  el.remove(); cleanup();
  anchor?.setAttribute('aria-expanded', 'false');
}
/**
 * items: [{label, icon, onclick, disabled, danger, checked}] | 'sep' | {note}
 */
export function menu(anchor, items, { align = 'end', above = false } = {}) {
  if (openMenu?.anchor === anchor) { closeMenu(); return; }
  closeMenu();
  const el = h('div.menu', { role: 'menu' });
  for (const it of items) {
    if (!it) continue;
    if (it === 'sep') { el.append(h('hr')); continue; }
    if (it.note) { el.append(h('div.note', it.note)); continue; }
    el.append(h('button', {
      type: 'button', role: 'menuitem', disabled: !!it.disabled, class: it.danger ? 'danger' : '',
      onclick: () => { closeMenu(); it.onclick(); },
    }, it.icon ? icon(it.icon, 's') : (it.checked !== undefined ? h('span', { style: { width: '18px', textAlign: 'center' } }, it.checked ? '✓' : '') : null), it.label));
  }
  document.body.append(el);
  const r = anchor.getBoundingClientRect();
  const mw = el.offsetWidth, mh = el.offsetHeight;
  let left = align === 'end' ? r.right - mw : r.left;
  left = Math.max(8, Math.min(left, innerWidth - mw - 8));
  let top = above || r.bottom + mh + 8 > innerHeight ? r.top - mh - 6 : r.bottom + 6;
  top = Math.max(8, Math.min(top, innerHeight - mh - 8));
  Object.assign(el.style, { left: left + 'px', top: top + 'px' });
  anchor.setAttribute('aria-expanded', 'true');
  const onDown = (e) => { if (!el.contains(e.target) && !anchor.contains(e.target)) closeMenu(); };
  const onKey = (e) => {
    if (e.key === 'Escape') { e.stopPropagation(); closeMenu(); anchor.focus(); }
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      const btns = [...el.querySelectorAll('button:not(:disabled)')];
      const i = btns.indexOf(document.activeElement);
      btns[(i + (e.key === 'ArrowDown' ? 1 : -1) + btns.length) % btns.length]?.focus();
      e.preventDefault();
    }
  };
  setTimeout(() => document.addEventListener('pointerdown', onDown, true));
  document.addEventListener('keydown', onKey, true);
  addEventListener('resize', closeMenu, { once: true });
  openMenu = { el, anchor, cleanup: () => { document.removeEventListener('pointerdown', onDown, true); document.removeEventListener('keydown', onKey, true); } };
  if (document.activeElement === anchor && matchMedia('(hover: hover)').matches) el.querySelector('button:not(:disabled)')?.focus();
}

// ------------------------------------------------------------------ dialogs
export function dialog({ title, body, actions, onClose, wide = false }) {
  const prev = document.activeElement;
  const box = h('div.dialog', { role: 'dialog', 'aria-modal': 'true', 'aria-label': title, style: wide ? { width: 'min(560px,100%)' } : null },
    title && h('h2', title), body, h('div.acts', actions));
  const scrim = h('div.scrim', box);
  const close = (v) => {
    scrim.remove(); document.removeEventListener('keydown', onKey, true);
    prev?.focus?.(); onClose?.(v);
  };
  const onKey = (e) => {
    if (e.key === 'Escape') { e.stopPropagation(); close(undefined); }
    if (e.key === 'Tab') { // keep focus inside
      const f = [...box.querySelectorAll('button,input,textarea,select,[tabindex]')].filter((x) => !x.disabled);
      if (!f.length) return;
      if (e.shiftKey && document.activeElement === f[0]) { f.at(-1).focus(); e.preventDefault(); }
      else if (!e.shiftKey && document.activeElement === f.at(-1)) { f[0].focus(); e.preventDefault(); }
    }
  };
  scrim.addEventListener('pointerdown', (e) => { if (e.target === scrim) close(undefined); });
  document.addEventListener('keydown', onKey, true);
  document.body.append(scrim);
  setTimeout(() => (box.querySelector('input,textarea') || box.querySelector('.acts button:last-child'))?.focus());
  return close;
}

export function confirmDialog(title, text, okLabel = 'OK', danger = false) {
  return new Promise((resolve) => {
    const close = dialog({
      title, body: text && h('p.hint', { style: { fontSize: '15px', margin: 0 } }, text), onClose: (v) => resolve(!!v),
      actions: [
        h('button.btn.ghost.small', { type: 'button', onclick: () => close(false) }, 'Cancel'),
        h('button.btn.small', { type: 'button', class: danger ? 'accent' : '', style: danger ? { background: 'var(--bad)' } : null, onclick: () => close(true) }, okLabel),
      ],
    });
  });
}

export function promptDialog(title, { value = '', label = '', placeholder = '', okLabel = 'Save', hint = '' } = {}) {
  return new Promise((resolve) => {
    const input = h('input.input', { value, placeholder, 'aria-label': label || title });
    const form = h('form', { onsubmit: (e) => { e.preventDefault(); close(input.value.trim() || null); } },
      label && h('label.field', h('span', label), input), !label && input, hint && h('p.hint', hint));
    const close = dialog({
      title, body: form, onClose: (v) => resolve(v ?? null),
      actions: [
        h('button.btn.ghost.small', { type: 'button', onclick: () => close(null) }, 'Cancel'),
        h('button.btn.small', { type: 'button', onclick: () => close(input.value.trim() || null) }, okLabel),
      ],
    });
    setTimeout(() => input.select());
  });
}

// ------------------------------------------------------------------ files out
export function filenameFrom(headers, fallback) {
  const cd = headers?.get?.('Content-Disposition') || '';
  const star = /filename\*=UTF-8''([^;]+)/i.exec(cd);
  if (star) try { return decodeURIComponent(star[1]); } catch { /* fall through */ }
  const plain = /filename="([^"]+)"/i.exec(cd);
  return plain ? plain[1] : fallback;
}

export function saveBlob(blob, name) {
  const url = URL.createObjectURL(blob);
  const a = h('a', { href: url, download: name, style: { display: 'none' } });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

/** Share files with the system share sheet when the browser can (Safari, Chrome on Android/Windows). */
export function canShareFiles(sample) {
  try {
    return !!navigator.canShare && navigator.canShare({ files: [sample || new File([''], 'x.pdf', { type: 'application/pdf' })] });
  } catch { return false; }
}
export async function shareFiles(files, title) {
  try {
    await navigator.share({ files, title });
    return true;
  } catch (e) {
    if (e.name === 'AbortError') return true;
    throw e;
  }
}

export async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    // Plain-HTTP pages can't use the clipboard API; the old way still works on most browsers.
    const ta = h('textarea', { value: text, style: { position: 'fixed', opacity: '0', top: '0' } });
    document.body.append(ta);
    ta.select();
    let ok = false;
    try { ok = document.execCommand('copy'); } catch { /* no luck */ }
    ta.remove();
    return ok;
  }
}

/** Ask for files. accept like 'image/*,application/pdf'. */
export function pickFiles({ accept = 'image/*,application/pdf', multiple = true, capture } = {}) {
  return new Promise((resolve) => {
    const input = h('input', { type: 'file', accept, multiple, style: { display: 'none' } });
    if (capture) input.setAttribute('capture', capture);
    input.addEventListener('change', () => { resolve([...input.files]); input.remove(); });
    input.addEventListener('cancel', () => { resolve([]); input.remove(); });
    document.body.append(input);
    input.click();
  });
}

export function debounce(fn, ms) {
  let t;
  const d = (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), ms); };
  d.cancel = () => clearTimeout(t);
  return d;
}

/** An <img> loaded once it scrolls near the screen. `src` is an API image path (fetched with
 * the sign-in header) or a function returning a promise of a URL. */
let io;
export function authImg(src, props = {}) {
  const img = h('img', { alt: '', decoding: 'async', ...props });
  const load = () => (typeof src === 'function' ? src() : imageUrl(src)).then((u) => { img.src = u; }).catch(() => img.classList.add('broken'));
  if (!('IntersectionObserver' in window)) { load(); return img; }
  io ||= new IntersectionObserver((entries) => {
    for (const e of entries) if (e.isIntersecting) { io.unobserve(e.target); e.target._load?.(); }
  }, { rootMargin: '400px' });
  img._load = load;
  io.observe(img);
  return img;
}

export const isTouch = () => matchMedia('(hover: none)').matches;
