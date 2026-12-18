// The four tabs: Home, Library, Jobs, Settings.
import { api, serverUrl } from '../api.js';
import { backend } from '../backend.js';
import {
  h, clear, icon, iconBtn, logo, menu, ago, sizeLabel, plural, toast, dialog, confirmDialog, copyText,
  pickFiles, authImg, showError,
} from '../ui.js';
import {
  state, refreshJobs, refreshFiles, uploadAndEdit, openEditor, openCompose, openDraw, openMerge, isActive,
  cancelJob, reprint, toggleSaved, deleteJob, editJob, downloadJob, downloadOriginal, deleteFiles, renameFile,
  signOut, changeSetup, guard, task, deliver, isDevice,
} from '../app.js';

// ------------------------------------------------------------------ shared bits
export function printerTitle(s) {
  return ({
    online: 'Ready to print', printing: 'Printing', offline: 'Printer offline', error: 'Needs attention',
    not_installed: 'Printer not set up', unreachable: 'Server unreachable',
  })[s.state] || 'Checking printer…';
}
export function statusColor(st) {
  return ({ online: ['var(--ok)', 'var(--ok-soft)'], printing: ['var(--accent)', 'var(--accent-soft)'], error: ['var(--warn)', 'var(--warn-soft)'] })[st]
    || ['var(--off)', 'var(--off-soft)'];
}
export function statusDot(st) {
  return h('span.dot', { class: st === 'printing' ? 'pulse' : '', style: { background: statusColor(st)[0] } });
}
const JOB_LABEL = { queued: 'Waiting', sent: 'In queue', printing: 'Printing', done: 'Printed', failed: 'Failed', cancelled: 'Cancelled' };
function jobColors(st) {
  if (st === 'done') return ['var(--ok)', 'var(--ok-soft)'];
  if (st === 'printing' || st === 'sent') return ['var(--accent)', 'var(--accent-soft)'];
  if (st === 'queued') return ['var(--warn)', 'var(--warn-soft)'];
  if (st === 'failed') return ['var(--bad)', 'var(--bad-soft)'];
  return ['var(--off)', 'var(--off-soft)'];
}
const pill = (text, [fg, bg]) => h('span.pill', { style: { color: fg, background: bg } }, text);

function deviceCard() {
  return h('section.card.printer-card', { 'aria-label': 'Printer' },
    h('div.badge', { style: { background: 'var(--ok-soft)', color: 'var(--ok)' } }, icon('print')),
    h('div.grow',
      h('b', { style: { fontSize: '17px', fontWeight: 650 } }, "This device's printers"),
      h('div.hint', 'Print opens the print dialog, with every printer this device knows: Wi-Fi, Bluetooth or USB.')));
}

function printerCard() {
  if (isDevice()) return deviceCard();
  const s = state.printer;
  const [fg, bg] = statusColor(s.state);
  const msg = s.message && s.message.toLowerCase() !== printerTitle(s).toLowerCase() ? s.message : '';
  const sub = s.state === 'online' || s.state === 'printing' ? s.label
    : s.state === 'offline' ? "Turn it on or plug it in. Jobs wait and print when it's back."
    : s.state === 'unreachable' ? "Can't reach the Printify server. Check your connection."
    : msg;
  return h('section.card.printer-card', { 'aria-label': 'Printer' },
    h('div.badge', { style: { background: bg, color: fg } }, icon('print')),
    h('div.grow',
      h('div.row', { style: { gap: '8px' } }, statusDot(s.state), h('b', { style: { fontSize: '17px', fontWeight: 650 } }, printerTitle(s))),
      sub && h('div.hint', sub)),
    s.my_active_jobs > 0 && pill(`${s.my_active_jobs} waiting`, [fg, bg]));
}

function fileMeta(f) {
  return `${f.kind === 'pdf' ? 'PDF' : 'Photo'} · ${sizeLabel(f.size)} · ${ago(f.created_at)}`;
}

function fileMenu(btn, f, onSelect) {
  menu(btn, [
    { label: 'Edit & print', icon: 'print', onclick: () => openEditor(f) },
    { label: 'Download', icon: 'download', onclick: () => downloadOriginal(f) },
    { label: 'Share…', icon: 'share', onclick: () => downloadOriginal(f, true) },
    { label: 'Merge with others…', icon: 'merge', onclick: () => openMerge([f]) },
    onSelect && { label: 'Select', icon: 'check', onclick: onSelect },
    { label: 'Rename', icon: 'edit', onclick: () => renameFile(f) },
    { label: 'Delete', icon: 'trash', danger: true, onclick: () => deleteFiles([f]) },
  ]);
}

function fileTile(f, { selecting = false, selected = false, onToggle, onSelect } = {}) {
  const more = !selecting && h('button.icon-btn.more', {
    type: 'button', 'aria-label': `More for ${f.name}`, 'aria-haspopup': 'menu',
    onclick: (e) => { e.stopPropagation(); fileMenu(more, f, onSelect); },
  }, icon('more', 's'));
  return h('div.tile', { class: selected ? 'sel' : '' },
    h('button.thumb', {
      type: 'button', 'aria-label': selecting ? `${selected ? 'Deselect' : 'Select'} ${f.name}` : `Open ${f.name}`,
      'aria-pressed': selecting ? String(selected) : null,
      onclick: () => (selecting ? onToggle(f) : openEditor(f)),
      oncontextmenu: (e) => { if (!selecting && more) { e.preventDefault(); fileMenu(more, f, onSelect); } },
    },
    authImg(() => backend().thumb(f)),
    f.page_count > 1 && h('span.pill.count', `${f.page_count} pages`),
    selecting && h('span.check', selected && icon('check', 's'))),
    more,
    h('div.name.ellipsis', { title: f.name }, f.name),
    h('div.meta.ellipsis', fileMeta(f)));
}

function jobMenu(btn, j) {
  menu(btn, [
    { label: 'Print again', icon: 'print', onclick: () => reprint(j) },
    j.file_id && { label: 'Edit settings & print', icon: 'edit', onclick: () => editJob(j) },
    { label: j.saved ? 'Remove from Saved' : 'Keep in Saved', icon: 'star', onclick: () => toggleSaved(j) },
    'sep',
    { label: 'Download PDF', icon: 'download', onclick: () => downloadJob(j) },
    { label: 'Share PDF…', icon: 'share', onclick: () => downloadJob(j, true) },
    'sep',
    isActive(j) ? { label: 'Cancel', icon: 'close', onclick: () => cancelJob(j) }
      : { label: 'Delete', icon: 'trash', danger: true, onclick: () => deleteJob(j) },
  ]);
}

function jobRow(j, compact = false) {
  const sheets = j.sheets * j.copies;
  const active = isActive(j);
  const moreBtn = h('button.icon-btn', { type: 'button', 'aria-label': `More for ${j.title}`, 'aria-haspopup': 'menu', onclick: (e) => { e.stopPropagation(); jobMenu(moreBtn, j); } }, icon('more', 's'));
  const star = h('button.icon-btn', {
    type: 'button', 'aria-label': j.saved ? 'Remove from Saved' : 'Keep in Saved', 'aria-pressed': String(!!j.saved),
    style: { color: j.saved ? 'var(--accent)' : 'var(--muted)' }, onclick: (e) => { e.stopPropagation(); toggleSaved(j); },
  }, icon('star', j.saved ? 's f' : 's'));
  const showMsg = j.message && j.status !== 'done' && j.status !== 'cancelled';
  const pct = active && sheets ? Math.min(100, (j.sheets_done / sheets) * 100) : 0;
  return h('article.card.job', { onclick: () => jobMenu(moreBtn, j) },
    h('div.row',
      h('div.thumb-sm', j.file_id && authImg(api.thumbPath(j.file_id))),
      h('div.grow',
        h('div.ellipsis', { style: { fontWeight: 650 } }, j.title),
        h('div.sub.ellipsis', `${j.summary} · ${plural(sheets, 'sheet')} · ${ago(j.created_at)}${j.source === 'mcp' ? ' · AI' : ''}`)),
      star, moreBtn),
    (!compact || active) && h('div.row', { style: { marginTop: '8px', gap: '8px' } },
      pill(JOB_LABEL[j.status] || j.status, jobColors(j.status)),
      showMsg && h('span.msg.grow', j.message),
      !showMsg && h('span.grow'),
      active ? h('button.link', { type: 'button', onclick: (e) => { e.stopPropagation(); cancelJob(j); } }, 'Cancel')
        : h('button.link', { type: 'button', style: { color: 'var(--ink)' }, onclick: (e) => { e.stopPropagation(); reprint(j); } }, 'Print again')),
    j.status === 'printing' && sheets > 1 && h('div.bar.det.prog', { style: { '--p': pct + '%' } }));
}

// ------------------------------------------------------------------ home
export function homeView({ goTab }) {
  const top = h('div');
  const printer = h('div');
  const active = h('div.stack');
  const recent = h('div');
  const first = isDevice() || state.authMode === 'none' ? '' : (state.user?.name || '').split(' ')[0];
  const pick = async (opts, extra) => uploadAndEdit(await pickFiles(opts), extra);
  const quick = [
    ['Photos', 'image', () => pick({ accept: 'image/*' })],
    ['PDF', 'pdf', () => pick({ accept: 'application/pdf,.pdf' })],
    ['Scan', 'camera', () => pick({ accept: 'image/*', capture: 'environment', multiple: false }, { scan: true })],
    ['Text', 'text', () => openCompose()],
    ['Draw', 'draw', () => openDraw()],
    ['Merge', 'merge', () => openMerge([])],
  ];
  clear(top,
    h('div.hello', logo(44), h('h1.page.grow', first ? `Hi, ${first}` : 'Printify')));

  function render() {
    clear(printer, printerCard());
    const act = isDevice() ? [] : state.jobs.filter(isActive);
    clear(active, act.length ? [h('h2.section-title', 'Printing now'), act.map((j) => jobRow(j, true))] : null);
    const files = state.files.slice(0, 12);
    clear(recent,
      h('div.row', { style: { margin: '6px 0 10px' } }, h('h2.section-title.grow', { style: { margin: 0 } }, 'Recent'),
        state.files.length > 0 && h('button.link', { type: 'button', onclick: () => goTab('library') }, 'See all')),
      !state.filesLoaded ? h('p.hint', 'Loading…')
        : files.length ? h('div.grid.small', files.map((f) => fileTile(f)))
        : h('div.card.empty', h('b', { style: { color: 'var(--ink)', fontSize: '17px' } }, 'Nothing here yet'), h('p', { style: { margin: '6px 0 0' } }, 'Add a PDF or photo above, or drop one on this page.')));
  }
  render();
  const el = h('div.stack', top, printer,
    h('div.quick', quick.map(([label, ic, fn]) => h('button', { type: 'button', onclick: fn }, icon(ic), label))),
    h('div.drop-hint', 'Drop PDFs or photos anywhere, or paste them with ', h('kbd', /Mac|iP/.test(navigator.platform) ? '⌘V' : 'Ctrl+V'), '.'),
    active, recent);
  return { el, update: (what) => { if (['files', 'jobs', 'printer'].includes(what)) render(); } };
}

// ------------------------------------------------------------------ library
export function libraryView() {
  let query = '', selecting = false;
  const picked = new Set();
  const head = h('div.row');
  const search = h('input.input', { type: 'search', placeholder: 'Search files', 'aria-label': 'Search files', oninput: () => { query = search.value.trim().toLowerCase(); render(); } });
  const body = h('div');
  const bar = h('div.selwrap');

  const shown = () => state.files.filter((f) => !query || f.name.toLowerCase().includes(query));
  const toggle = (f) => { picked.has(f.id) ? picked.delete(f.id) : picked.add(f.id); render(); };
  const startSelect = (f) => { selecting = true; picked.clear(); if (f) picked.add(f.id); render(); };
  const stop = () => { selecting = false; picked.clear(); render(); };

  function render() {
    for (const id of [...picked]) if (!state.files.some((f) => f.id === id)) picked.delete(id);
    const list = shown();
    clear(head,
      selecting ? [
        iconBtn('close', 'Stop selecting', stop),
        h('h1.page.grow', { style: { fontSize: '22px' } }, `${picked.size} selected`),
        h('button.link', { type: 'button', onclick: () => { list.forEach((f) => picked.add(f.id)); render(); } }, 'All'),
      ] : [
        h('h1.page.grow', 'Library'),
        state.files.length > 0 && h('button.btn.ghost.small', { type: 'button', onclick: () => startSelect() }, 'Select'),
        h('button.btn.small', { type: 'button', onclick: async () => uploadAndEdit(await pickFiles(), { combine: false }) }, icon('upload', 's'), 'Add files'),
      ]);
    clear(body,
      !state.filesLoaded ? h('p.hint', 'Loading…')
        : !state.files.length ? h('div.card.empty', h('b', { style: { color: 'var(--ink)', fontSize: '17px' } }, 'No files yet'), h('p', 'PDFs and photos you add show up here.'))
        : !list.length ? h('p.empty', `No files match “${search.value}”.`)
        : h('div.grid', list.map((f) => fileTile(f, { selecting, selected: picked.has(f.id), onToggle: toggle, onSelect: () => startSelect(f) }))));
    const sel = state.files.filter((f) => picked.has(f.id));
    clear(bar, selecting && h('div.selbar',
      h('button.btn.accent.grow', { type: 'button', disabled: !sel.length, onclick: () => { const s = sel; stop(); openMerge(s); } }, icon('merge', 's'), sel.length > 1 ? `Merge ${sel.length}` : 'Merge'),
      h('button.btn.outline', { type: 'button', disabled: !sel.length, 'aria-label': 'Download selected', onclick: () => downloadMany(sel) }, icon('download', 's'), h('span.hide-sm', 'Download')),
      h('button.btn.outline', { type: 'button', disabled: !sel.length, style: { color: 'var(--bad)' }, onclick: async () => { if (await deleteFiles(sel)) stop(); } }, icon('trash', 's'), h('span.hide-sm', 'Delete'))));
  }
  render();
  refreshFiles().catch(() => {});
  return {
    el: h('div.stack', head, search, body, bar),
    update: (what) => { if (what === 'files') render(); },
  };
}

async function downloadMany(files) {
  await task(isDevice() ? `Getting ${plural(files.length, 'file')}` : `Downloading ${plural(files.length, 'file')}`, async () => {
    const out = [];
    for (const f of files) out.push(await backend().download(f));
    await deliver(out, false);
  });
}

// ------------------------------------------------------------------ jobs
export function jobsView() {
  let savedOnly = false;
  const chips = h('div.chips');
  const printer = h('div');
  const list = h('div.stack', { style: { gap: '10px' } });
  function render() {
    clear(chips,
      h('button.chip', { type: 'button', class: !savedOnly ? 'on' : '', 'aria-pressed': String(!savedOnly), onclick: () => { savedOnly = false; render(); } }, 'All'),
      h('button.chip', { type: 'button', class: savedOnly ? 'on' : '', 'aria-pressed': String(savedOnly), onclick: () => { savedOnly = true; render(); } }, 'Saved'));
    clear(printer, printerCard());
    const shown = state.jobs.filter((j) => !savedOnly || j.saved);
    clear(list, !state.jobsLoaded ? h('p.hint', 'Loading…')
      : shown.length ? shown.map((j) => jobRow(j))
      : h('p.empty', savedOnly ? 'Star a job to keep it here for one-click reprints.' : 'Jobs you print show up here.'));
  }
  render();
  refreshJobs().catch(() => {});
  const refresh = iconBtn('reset', 'Refresh', () => refreshJobs().catch(showError));
  return {
    el: h('div.stack', h('div.row', h('h1.page.grow', 'Jobs'), refresh), chips, printer, list),
    update: (what) => { if (what === 'jobs' || what === 'printer') render(); },
  };
}

// ------------------------------------------------------------------ settings
export function settingsView() {
  const u = state.user;
  const device = isDevice();
  const open = !device && state.authMode === 'none';
  const keysBox = h('div.stack', { style: { gap: '4px', margin: '10px 0' } });
  const printer = h('div');
  const version = h('p.hint', { style: { textAlign: 'center' } });
  const mcpUrl = serverUrl + '/mcp';
  let keys = [];

  async function loadKeys() {
    keys = (await guard(() => api.keys())) || [];
    renderKeys();
  }
  function renderKeys() {
    clear(keysBox, keys.map((k) => h('div.row', { style: { padding: '4px 0' } },
      h('span', { style: { color: 'var(--muted)' } }, icon('key', 's')),
      h('div.grow', h('div', { style: { fontWeight: 550 } }, k.name),
        h('div.hint', `${k.prefix}… · ${k.last_used_at ? 'used ' + ago(k.last_used_at) : 'never used'}`)),
      iconBtn('trash', `Revoke ${k.name}`, async () => {
        if (!(await confirmDialog(`Revoke “${k.name}”?`, 'Anything using this key stops working.', 'Revoke', true))) return;
        if (await guard(() => api.deleteKey(k.id))) { keys = keys.filter((x) => x.id !== k.id); renderKeys(); }
      }))));
  }
  function renderPrinter() {
    if (device) return;
    const p = state.printer;
    const can = [p.color ? 'Prints in colour' : 'Prints in black and white',
      p.duplex === 'auto' ? 'two-sided by itself' : p.duplex === 'manual' ? 'two-sided by turning the stack over' : 'one side only'];
    clear(printer,
      h('div.row', { style: { gap: '8px' } }, statusDot(p.state), h('b', { style: { fontWeight: 550 } }, `${p.label || 'Printer'}: ${printerTitle(p)}`)),
      p.state !== 'not_installed' && p.state !== 'unreachable' && h('p.hint', { style: { margin: '4px 0 0' } }, `${can[0]}, ${can[1]}.`));
  }

  async function copy(text, what) {
    toast((await copyText(text)) ? `Copied ${what}` : `Couldn't copy. Select the text and copy it yourself.`);
  }

  function makeKey() {
    const name = h('input.input', { value: 'Claude', 'aria-label': 'Key name' });
    const go = async () => {
      const r = await guard(() => api.createKey(name.value.trim() || 'AI assistant'));
      if (!r) return;
      close();
      keys = [r, ...keys]; renderKeys();
      showKey(r.key);
    };
    const close = dialog({
      title: 'New AI key',
      body: h('form', { onsubmit: (e) => { e.preventDefault(); go(); } }, h('label.field', h('span', 'Name'), name),
        h('p.hint', 'Give it the name of the assistant that will use it, so you know which key to revoke later.')),
      actions: [h('button.btn.ghost.small', { type: 'button', onclick: () => close() }, 'Cancel'), h('button.btn.small', { type: 'button', onclick: go }, 'Create')],
    });
  }
  function showKey(raw) {
    const cmd = `claude mcp add --transport http printify ${mcpUrl} --header "Authorization: Bearer ${raw}"`;
    const close = dialog({
      title: 'Your key', wide: true,
      body: h('div', h('p.hint', "Copy it now. It isn't shown again."), h('pre', raw),
        h('p.hint', { style: { marginTop: '12px' } }, 'For Claude Code:'), h('pre', cmd)),
      actions: [
        h('button.btn.ghost.small', { type: 'button', onclick: () => copy(cmd, 'Claude Code command') }, icon('copy', 's'), 'Command'),
        h('button.btn.ghost.small', { type: 'button', onclick: () => copy(raw, 'key') }, icon('copy', 's'), 'Key'),
        h('button.btn.small', { type: 'button', onclick: () => close() }, 'Done'),
      ],
    });
  }
  function changePassword() {
    const cur = h('input.input', { type: 'password', autocomplete: 'current-password' });
    const nw = h('input.input', { type: 'password', autocomplete: 'new-password', minLength: 8 });
    const err = h('p.hint', { style: { color: 'var(--bad)' } });
    const go = async () => {
      err.textContent = '';
      try {
        await api.changePassword(cur.value, nw.value);
        close(); toast('Password changed. Other devices were signed out.');
      } catch (e) { err.textContent = e.message; }
    };
    const close = dialog({
      title: 'Change password',
      body: h('form.stack', { style: { gap: '10px' }, onsubmit: (e) => { e.preventDefault(); go(); } },
        h('input', { type: 'email', autocomplete: 'username', value: u.email, hidden: true, readOnly: true }),
        h('label.field', h('span', 'Current password'), cur), h('label.field', h('span', 'New password (8+ characters)'), nw), err,
        h('button', { type: 'submit', hidden: true })),
      actions: [h('button.btn.ghost.small', { type: 'button', onclick: () => close() }, 'Cancel'), h('button.btn.small', { type: 'button', onclick: go }, 'Change')],
    });
  }

  const installHint = /iPhone|iPad|Macintosh/.test(navigator.userAgent) && navigator.maxTouchPoints > 1
    ? 'On iPhone and iPad, tap Share, then Add to Home Screen, to open Printify like an app.'
    : 'In Chrome or Edge, use Install in the address bar or the browser menu to open Printify in its own window. On iPhone and iPad, use Share, then Add to Home Screen.';

  const setupBtn = h('button.btn.outline.small', { type: 'button', onclick: changeSetup }, icon('reset', 's'), 'Change setup');
  let setupCard;
  if (device) {
    const storage = h('p.hint', { style: { margin: '8px 0 0' } });
    backend().usage().then((est) => {
      if (est?.usage != null) storage.textContent = `Using ${sizeLabel(est.usage)} of this browser's storage.`;
    });
    const mono = h('input', { type: 'checkbox', checked: !backend().color, onchange: () => { backend().color = !mono.checked; toast(mono.checked ? 'Previews are now in black and white' : 'Previews are now in colour'); } });
    setupCard = h('section.card.pad',
      h('h2.section-title', { style: { marginTop: 0 } }, 'Printing'),
      h('div', { style: { fontWeight: 650, fontSize: '17px', marginTop: '8px' } }, "This device's printers"),
      h('p.hint', { style: { margin: '4px 0 6px' } }, 'Print opens the print dialog of this browser, with the printers this device knows: AirPrint and other Wi-Fi printers, Bluetooth and USB. Copies, two-sided printing and colour are chosen there. Your files stay in this browser.'),
      h('label.switch', mono, h('span.grow', h('div', { style: { fontWeight: 550 } }, 'Black-and-white printer'), h('div.hint', 'Show previews in grey, the way they will print.'))),
      storage,
      h('div.row', { style: { marginTop: '12px', flexWrap: 'wrap' } }, setupBtn));
  } else {
    setupCard = h('section.card.pad',
      h('h2.section-title', { style: { marginTop: 0 } }, open ? 'Server' : 'Account'),
      open ? h('div', { style: { fontWeight: 650, fontSize: '17px', marginTop: '8px' } }, 'No sign-in')
        : [h('div', { style: { fontWeight: 650, fontSize: '17px', marginTop: '8px' } }, u.name), h('div.hint', { style: { fontSize: '15px' } }, u.email)],
      h('div.hint', `Server: ${serverUrl}`),
      open && h('p.hint', { style: { margin: '4px 0 0' } }, 'This server has no accounts: everyone who can reach it shares one library.'),
      h('div.row', { style: { marginTop: '12px', flexWrap: 'wrap' } },
        !open && h('button.btn.outline.small', { type: 'button', onclick: changePassword }, icon('lock', 's'), 'Password'),
        !open && h('button.btn.outline.small', { type: 'button', onclick: signOut }, icon('logout', 's'), 'Sign out'),
        setupBtn));
  }

  if (!device) { renderPrinter(); loadKeys(); }
  const ver = device ? Promise.resolve(null) : api.health().catch(() => null);
  ver.then((r) => { version.textContent = r ? `Printify web app · server ${r.version}` : 'Printify web app'; });

  const el = h('div.stack',
    h('h1.page', 'Settings'),
    setupCard,
    !device && h('section.card.pad',
      h('div.row', { style: { gap: '8px' } }, h('span', { style: { color: 'var(--accent)' } }, icon('spark')), h('h2.section-title.grow', { style: { margin: 0 } }, 'AI access (MCP)')),
      h('p.hint', { style: { margin: '8px 0 12px' } }, open
        ? 'Let an AI assistant like Claude print for you: it can check the printer, add files, preview and send jobs. This server has no sign-in, so the assistant needs only this address.'
        : 'Let an AI assistant like Claude print for you: it can check the printer, add files, preview and send jobs to your account. Create a key, then add the server to the assistant.'),
      h('button', { type: 'button', class: 'mcp-url', title: 'Copy', onclick: () => copy(mcpUrl, 'MCP address') }, mcpUrl, icon('copy', 's')),
      !open && keysBox,
      !open && h('button.btn.small', { type: 'button', onclick: makeKey }, icon('plus', 's'), 'Create key')),
    !device && h('section.card.pad',
      h('h2.section-title', { style: { marginTop: 0 } }, 'Printer'),
      h('div', { style: { margin: '8px 0 0' } }, printer)),
    h('section.card.pad',
      h('h2.section-title', { style: { marginTop: 0 } }, 'Use it like an app'),
      h('p.hint', { style: { margin: '8px 0 0' } }, installHint)),
    version);
  return { el, update: (what) => { if (what === 'printer') renderPrinter(); } };
}
