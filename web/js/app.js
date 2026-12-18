// App state, polling, overlays and the actions shared by every screen.
import { api, auth, getBlob, clearImages, settingsFrom, defaultSettings, setUnauthorizedHandler } from './api.js';
import { backend, useBackend, setMode, getMode } from './backend.js';
import { h, toast, showError, confirmDialog, promptDialog, saveBlob, canShareFiles, shareFiles, filenameFrom, stem, stamp, plural } from './ui.js';

export const state = {
  mode: '', // 'device' (print from this device) or 'server'
  user: null,
  authMode: 'accounts', // the server's: 'accounts' or 'none'
  files: [], filesLoaded: false,
  jobs: [], jobsLoaded: false,
  printer: { state: 'checking', label: 'Printer', online: false },
  busy: null, // { text, progress }
  mergeList: [],
};

const subs = new Set();
export function subscribe(fn) { subs.add(fn); return () => subs.delete(fn); }
export function emit(what) { for (const fn of [...subs]) try { fn(what); } catch (e) { console.error(e); } }

export async function guard(fn) {
  try { return await fn(); } catch (e) { showError(e); return null; }
}

// ------------------------------------------------------------------ busy pill
let busyEl;
export function setBusy(text, progress) {
  state.busy = text ? { text, progress } : null;
  if (!text) { busyEl?.remove(); busyEl = null; emit('busy'); return; }
  if (!busyEl) { busyEl = h('div.banner.busy.global-busy', { role: 'status' }); document.body.append(busyEl); }
  busyEl.replaceChildren(h('span.spin'), text + (progress != null ? ` ${Math.round(progress * 100)}%` : ''));
  emit('busy');
}
/** Run one task at a time with a busy label. */
export async function task(label, fn) {
  if (state.busy) { toast('Wait for the current task to finish.'); return null; }
  setBusy(label);
  try { return await fn(); } catch (e) { showError(e); return null; } finally { setBusy(null); }
}

// ------------------------------------------------------------------ data
const sameList = (a, b) => JSON.stringify(a) === JSON.stringify(b);
export async function refreshFiles() {
  const files = await backend().files();
  const changed = !state.filesLoaded || !sameList(files, state.files);
  state.files = files; state.filesLoaded = true;
  if (changed) emit('files');
}
export async function refreshJobs() {
  const jobs = await api.jobs();
  const changed = !state.jobsLoaded || !sameList(jobs, state.jobs);
  state.jobs = jobs; state.jobsLoaded = true;
  if (changed) emit('jobs');
}
export async function refreshPrinter() {
  try {
    const p = await api.printer();
    const changed = !sameList(p, state.printer);
    state.printer = p;
    if (changed) emit('printer');
  } catch (e) {
    if (e.code === 'unreachable' && state.printer.state !== 'unreachable') {
      state.printer = { ...state.printer, state: 'unreachable', online: false };
      emit('printer');
    }
  }
}
export function addFiles(list) {
  const ids = new Set(list.map((f) => f.id));
  state.files = [...list, ...state.files.filter((f) => !ids.has(f.id))];
  emit('files');
}
function replaceJob(j) {
  state.jobs = state.jobs.map((x) => (x.id === j.id ? j : x));
  emit('jobs');
}
export const isActive = (j) => ['queued', 'sent', 'printing'].includes(j.status);

let pollTimer = null, slowTick = 0;
async function poll() {
  clearTimeout(pollTimer);
  if (!state.user || state.mode !== 'server') return;
  if (!document.hidden) {
    await refreshPrinter();
    const busy = state.jobs.some(isActive) || state.printer.state === 'printing' || (state.printer.my_active_jobs || 0) > 0;
    if (busy || slowTick % 4 === 0) await refreshJobs().catch(() => {});
    if (slowTick % 10 === 0 && slowTick) await refreshFiles().catch(() => {}); // files added from other devices
    slowTick++;
  }
  const fast = state.jobs.some(isActive);
  pollTimer = setTimeout(poll, fast ? 2500 : 5000);
}
document.addEventListener('visibilitychange', () => { if (!document.hidden && state.user) { slowTick = 0; poll(); } });

export const isDevice = () => state.mode === 'device';

/** Start the app in a setup: 'device', or 'server' with the signed-in (or open-server) user. */
export async function start(mode, user) {
  await useBackend(mode);
  setMode(mode);
  state.mode = mode;
  state.user = user || { name: '', email: '' };
  if (mode === 'device') {
    state.printer = { state: 'device', label: "This device's printers", online: true };
    state.jobs = []; state.jobsLoaded = true;
  }
  emit('user');
  const loads = mode === 'device' ? [refreshFiles()] : [refreshFiles(), refreshJobs(), refreshPrinter()];
  await Promise.all(loads.map((p) => p.catch(showError)));
  slowTick = 1;
  poll();
}
export { getMode };

export function signedOut(message) {
  if (state.mode === 'server') auth.token = '';
  clearTimeout(pollTimer);
  closeAllOverlays();
  clearImages();
  Object.assign(state, { user: null, files: [], jobs: [], filesLoaded: false, jobsLoaded: false, mergeList: [] });
  emit('user');
  if (message) toast(message);
}
setUnauthorizedHandler(() => { if (state.user && state.mode === 'server') signedOut('Your session ended. Sign in again.'); });

export async function signOut() {
  if (state.mode === 'server' && state.authMode !== 'none') { try { await api.logout(); } catch { /* signed out anyway */ } }
  signedOut();
}
/** Back to the setup choice (keeps the files on this device and the server's sign-in). */
export function changeSetup() {
  setMode('');
  clearTimeout(pollTimer);
  closeAllOverlays();
  Object.assign(state, { mode: '', user: null, files: [], jobs: [], filesLoaded: false, jobsLoaded: false, mergeList: [] });
  emit('user');
}

// ------------------------------------------------------------------ overlays (with the browser's back button)
const stack = [];
export function openOverlay(el, { onClose, onKey, replace = false } = {}) {
  // replace: take the place of the top screen (merge -> editor) without a history race.
  if (replace && stack.length) popOverlay(); else replace = false;
  const entry = { el, onClose, onKey };
  stack.push(entry);
  document.body.append(el);
  document.querySelector('.shell')?.setAttribute('inert', '');
  stack.slice(0, -1).forEach((o) => o.el.setAttribute('inert', ''));
  if (replace) history.replaceState({ overlay: stack.length }, '');
  else history.pushState({ overlay: stack.length }, '');
  document.documentElement.style.overflow = 'hidden';
  return entry;
}
function popOverlay() {
  const top = stack.pop();
  if (!top) return;
  top.el.remove();
  top.onClose?.();
  const next = stack.at(-1);
  if (next) next.el.removeAttribute('inert');
  else { document.querySelector('.shell')?.removeAttribute('inert'); document.documentElement.style.overflow = ''; }
}
/** Close the top screen (goes back one step in history, like the Android back button). */
export function closeOverlay() { if (stack.length) history.back(); }
export function closeAllOverlays() { while (stack.length) popOverlay(); }
export const overlayCount = () => stack.length;
addEventListener('popstate', (e) => {
  const want = e.state?.overlay || 0;
  while (stack.length > want) popOverlay();
});
document.addEventListener('keydown', (e) => {
  const top = stack.at(-1);
  if (!top || document.querySelector('.scrim, .menu')) return;
  if (top.onKey?.(e)) return;
  if (e.key === 'Escape') { e.preventDefault(); closeOverlay(); }
});

// ------------------------------------------------------------------ opening screens
export async function openEditor(file, opts = {}) {
  const { openEditorScreen } = await import('./views/editor.js');
  openEditorScreen(file, opts);
}
export async function openCompose(text = '', title = '') {
  const { openComposeScreen } = await import('./views/compose.js');
  openComposeScreen(text, title);
}
export async function openDraw() {
  const { openDrawScreen } = await import('./views/draw.js');
  openDrawScreen();
}
export async function openMerge(start = []) {
  state.mergeList = [...start];
  const { openMergeScreen } = await import('./views/merge.js');
  openMergeScreen();
}

const ACCEPT = /^(image\/|application\/pdf$)/;
const isPrintable = (f) => ACCEPT.test(f.type) || /\.(pdf|jpe?g|png|gif|webp|heic|heif|bmp|tiff?)$/i.test(f.name);
const isText = (f) => f.type === 'text/plain' || /\.(txt|md|markdown)$/i.test(f.name);

/** Upload files and open the first in the editor. Photos are combined into one PDF, as on Android. */
export async function uploadAndEdit(list, { scan = false, combine = true } = {}) {
  list = [...list];
  if (!list.length) return;
  const texts = list.filter((f) => !isPrintable(f) && isText(f));
  const files = list.filter(isPrintable);
  if (!files.length && texts.length) {
    const t = texts[0];
    openCompose(await t.text(), stem(t.name));
    return;
  }
  if (!files.length) { toast('Printify prints PDFs and photos. That file is neither.'); return; }
  if (files.length < list.length) toast(`Skipped ${plural(list.length - files.length, 'file')} that aren't PDFs or photos.`);
  const allImages = files.every((f) => f.type.startsWith('image/') || /\.(jpe?g|png|gif|webp|heic|heif|bmp|tiff?)$/i.test(f.name));
  const doCombine = combine && allImages && files.length > 1;
  if (state.busy) { toast('Wait for the current task to finish.'); return; }
  setBusy(isDevice() ? 'Adding' : 'Uploading', 0);
  let out;
  try {
    out = await backend().upload(files, { combine: doCombine }, (p) => setBusy(isDevice() ? 'Adding' : 'Uploading', p));
  } catch (e) { showError(e); return; } finally { setBusy(null); }
  addFiles(out);
  if (out.length > 1) toast(`Added ${plural(out.length, 'file')}`);
  openEditor(out[0], scan ? { initial: defaultSettings({ filter: 'document' }) } : {});
}

export async function print(file, s, title, save) {
  if (isDevice()) {
    // The browser's print dialog: any printer this device knows (Wi-Fi, Bluetooth, USB).
    return task('Preparing pages', () => backend().print(file, s, (i, n) => setBusy(n > 1 ? `Preparing page ${i + 1} of ${n}` : 'Preparing page')));
  }
  const j = await guard(() => api.createJob(file.id, s, title, save));
  if (!j) return null;
  state.jobs = [j, ...state.jobs.filter((x) => x.id !== j.id)];
  emit('jobs');
  toast(state.printer.online ? `Sent “${j.title}” to the printer` : 'Queued. It will print when the printer is back online.');
  refreshPrinter();
  poll();
  return j;
}

export async function cancelJob(j) { const r = await guard(() => api.cancelJob(j.id)); if (r) replaceJob(r); }
export async function reprint(j) {
  const r = await guard(() => api.reprint(j.id));
  if (!r) return;
  state.jobs = [r, ...state.jobs]; emit('jobs');
  toast(state.printer.online ? `Printing “${r.title}” again` : 'Queued. It will print when the printer is back online.');
  poll();
}
export async function toggleSaved(j) {
  const r = await guard(() => api.patchJob(j.id, { saved: !j.saved }));
  if (r) { replaceJob(r); toast(r.saved ? 'Kept in Saved jobs' : 'Removed from Saved jobs'); }
}
export async function deleteJob(j) {
  if (!(await guard(() => api.deleteJob(j.id)))) return;
  state.jobs = state.jobs.filter((x) => x.id !== j.id); emit('jobs');
}
export async function editJob(j) {
  if (!j.file_id) { toast('The original file of this job is gone.'); return; }
  const f = state.files.find((x) => x.id === j.file_id) || (await guard(() => backend().file(j.file_id)));
  if (f) openEditor(f, { initial: settingsFrom(j.settings), title: j.title, saved: j.saved });
}
export async function deleteFiles(files) {
  const n = files.length;
  const ok = await confirmDialog(n === 1 ? `Delete “${files[0].name}”?` : `Delete ${n} files?`,
    isDevice() ? (n === 1 ? "It's removed from this device." : "They're removed from this device.")
      : n === 1 ? "It's removed from the server. Past jobs can still be reprinted." : "They're removed from the server. Past jobs can still be reprinted.",
    'Delete', true);
  if (!ok) return false;
  let done = 0;
  for (const f of files) {
    if (await guard(() => backend().deleteFile(f.id))) { done++; backend().forget?.(f); }
  }
  const gone = new Set(files.map((f) => f.id));
  state.files = state.files.filter((f) => !gone.has(f.id)); emit('files');
  if (done) toast(done === 1 ? 'Deleted' : `Deleted ${done} files`);
  return true;
}
export async function renameFile(f) {
  const name = await promptDialog('Rename', { value: f.name, label: 'Name' });
  if (!name || name === f.name) return;
  const r = await guard(() => backend().rename(f.id, name));
  if (r) { state.files = state.files.map((x) => (x.id === r.id ? r : x)); emit('files'); }
}

// ------------------------------------------------------------------ getting files out
/** items: [{blob, name}] */
export async function deliver(items, share) {
  if (share) {
    const files = items.map((it) => new File([it.blob], it.name, { type: it.blob.type }));
    if (canShareFiles(files[0])) {
      try {
        await shareFiles(files, items.length === 1 ? items[0].name : 'Printify');
        return;
      } catch (e) {
        if (e.name === 'NotAllowedError') {
          // Safari wants a fresh tap after a slow download.
          toast(items.length === 1 ? `“${items[0].name}” is ready` : `${items.length} files are ready`, 'Share', () => shareFiles(files, 'Printify').catch(showError), 8000);
          return;
        }
        showError(e);
        return;
      }
    }
    toast("This browser can't share files, so they were downloaded instead.");
  }
  for (const [i, it] of items.entries()) {
    if (i) await new Promise((r) => setTimeout(r, 350)); // browsers drop rapid multiple downloads
    saveBlob(it.blob, it.name);
  }
  if (!share) toast(items.length === 1 ? `Downloaded “${items[0].name}”` : `Downloaded ${items.length} files`);
}

export async function fetchFile(path, fallback) {
  const { blob, headers } = await getBlob(path);
  return { blob, name: filenameFrom(headers, fallback), headers };
}

export const downloadOriginal = (f, share = false) =>
  task(isDevice() ? 'Getting file' : 'Downloading', async () => deliver([await backend().download(f)], share));
export const downloadJob = (j, share = false) =>
  task('Downloading', async () => deliver([await fetchFile(api.jobPdfPath(j.id), stem(j.title || 'Printify job') + '.pdf')], share));

export async function exportEdited(file, s, format, share) {
  const base = stem(file.name);
  if (format === 'pdf') {
    return task('Making PDF', async () => deliver([await backend().exportPdf(file, s, (i, n) => setBusy(`Making PDF, page ${i + 1} of ${n}`))], share));
  }
  if (state.busy) return null;
  try {
    const out = [];
    let sheets = 1;
    for (let i = 1; i <= sheets; i++) {
      setBusy(sheets > 1 ? `Making image ${i} of ${sheets}` : 'Making image');
      const r = await backend().exportPng(file, s, i);
      sheets = r.sheets;
      out.push({ blob: r.blob, name: sheets > 1 ? `${base} ${i}.png` : `${base}.png` });
    }
    setBusy(null);
    await deliver(out, share);
  } catch (e) { showError(e); } finally { setBusy(null); }
  return null;
}

export async function saveEditedCopy(file, s) {
  const name = await promptDialog('Keep an edited copy', {
    value: `${stem(file.name)} (edited).pdf`, label: 'Name', okLabel: 'Save copy',
    hint: 'A new PDF with your edits goes into your library. The original stays as it is.',
  });
  if (!name) return;
  const f = await task('Saving a copy', () => backend().saveEdited(file.id, s, name));
  if (f) { addFiles([f]); toast(`Added “${f.name}” to your library`, 'Open', () => openEditor(f)); }
}

export async function mergeNow(name) {
  if (!state.mergeList.length) return null;
  const f = await task(`Merging ${plural(state.mergeList.length, 'file')}`,
    () => backend().merge(state.mergeList.map((x) => x.id), name || `Merged ${stamp()}`));
  if (!f) return null;
  addFiles([f]);
  state.mergeList = [];
  return f;
}
