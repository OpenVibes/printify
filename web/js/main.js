// Entry point: sign-in, the app shell with its four tabs, drag-and-drop and paste.
import { h, clear, icon, logo, toast, showError } from './ui.js';
import { state, subscribe, uploadAndEdit, openCompose, overlayCount } from './app.js';
import { homeView, libraryView, jobsView, settingsView } from './views/tabs.js';
import { boot, signedOutScreen } from './views/setup.js';

const root = document.getElementById('app');
const TABS = [
  { id: 'home', label: 'Home', icon: 'home', view: homeView },
  { id: 'library', label: 'Library', icon: 'library', view: libraryView },
  { id: 'jobs', label: 'Jobs', icon: 'jobs', view: jobsView, server: true },
  { id: 'settings', label: 'Settings', icon: 'settings', view: settingsView },
];

let current = null; // { id, el, update, destroy }
let main, nav;

const tabs = () => TABS.filter((t) => !t.server || state.mode === 'server');

export function goTab(id) {
  if (!tabs().some((t) => t.id === id)) id = 'home';
  history.replaceState(history.state, '', '#' + id);
  if (current?.id === id) { main.scrollTo?.(0, 0); scrollTo(0, 0); return; }
  current?.destroy?.();
  const tab = tabs().find((t) => t.id === id);
  const v = tab.view({ goTab });
  current = { id, ...v };
  clear(main, v.el);
  scrollTo(0, 0);
  for (const b of nav.querySelectorAll('button[data-tab]')) {
    const on = b.dataset.tab === id;
    b.classList.toggle('on', on);
    on ? b.setAttribute('aria-current', 'page') : b.removeAttribute('aria-current');
  }
  document.title = id === 'home' ? 'Printify' : `${tab.label} · Printify`;
}

function shell() {
  nav = h('nav.nav', { 'aria-label': 'Main' },
    h('div.brand', logo(34), 'Printify'),
    tabs().map((t) => h('button', { type: 'button', 'data-tab': t.id, onclick: () => goTab(t.id) }, h('span.ico', icon(t.icon)), t.label)),
    h('div.navfoot', 'Drop PDFs or photos anywhere to print them.'));
  main = h('main.main', { id: 'main' });
  clear(root, h('div.shell', nav, main));
  current = null;
  goTab(location.hash.slice(1) || 'home');
}

subscribe((what) => {
  if (what === 'user') {
    if (state.user) return shell();
    current?.destroy?.(); current = null;
    return signedOutScreen();
  }
  current?.update?.(what);
});

// ------------------------------------------------------------------ drop files anywhere, paste
let dragDepth = 0, dropEl = null;
const hasFiles = (e) => [...(e.dataTransfer?.types || [])].includes('Files');
addEventListener('dragenter', (e) => {
  if (!state.user || !hasFiles(e) || document.querySelector('.overlay[data-drop=own]')) return;
  e.preventDefault();
  if (dragDepth++ === 0) {
    dropEl = h('div.dropzone', h('div', 'Drop to print'));
    document.body.append(dropEl);
  }
});
addEventListener('dragleave', () => { if (dragDepth && --dragDepth === 0) { dropEl?.remove(); dropEl = null; } });
addEventListener('dragover', (e) => { if (hasFiles(e)) e.preventDefault(); });
addEventListener('drop', (e) => {
  if (!hasFiles(e)) return;
  e.preventDefault();
  dragDepth = 0; dropEl?.remove(); dropEl = null;
  if (!state.user || document.querySelector('.overlay[data-drop=own]')) return;
  uploadAndEdit(e.dataTransfer.files);
});
addEventListener('paste', (e) => {
  if (!state.user) return;
  const t = e.target;
  if (t.closest?.('input, textarea, [contenteditable]')) return;
  if (document.querySelector('.overlay[data-drop=own], .scrim')) return;
  const files = [...(e.clipboardData?.files || [])];
  if (files.length) { e.preventDefault(); uploadAndEdit(files); return; }
  const text = e.clipboardData?.getData('text/plain');
  if (text && text.trim() && overlayCount() === 0) { e.preventDefault(); openCompose(text); }
});

// ------------------------------------------------------------------ boot
if ('serviceWorker' in navigator && isSecureContext) {
  navigator.serviceWorker.register('sw.js').catch(() => {});
}
boot(root).catch((e) => {
  showError(e);
  clear(root, h('div.login', h('div.setup', logo(56), h('h1', 'Printify'), h('p.lead', e.message || 'Printify could not start.'),
    h('button.btn.big', { type: 'button', onclick: () => location.reload() }, 'Try again'))));
});
export { toast };
