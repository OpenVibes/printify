// Talks to a Printify server. The address is whatever the user entered (the web app can be
// opened from the server itself, from GitHub Pages or from a file), saved in localStorage.
const SERVER_KEY = 'printify.server';
let BASE = '';

/** Normalise what someone typed: "100.1.2.3:8810" -> "http://100.1.2.3:8810". */
export function normalizeServer(raw) {
  let v = (raw || '').trim().replace(/\/+$/, '');
  if (!v) return '';
  if (!/^https?:\/\//i.test(v)) v = 'http://' + v;
  const u = new URL(v); // throws on nonsense
  return (u.origin + u.pathname).replace(/\/+$/, '').replace(/\/app$/, '');
}
export function setServer(url) {
  serverUrl = url ? normalizeServer(url) : '';
  BASE = serverUrl ? serverUrl + '/api/v1' : '';
  serverUrl ? localStorage.setItem(SERVER_KEY, serverUrl) : localStorage.removeItem(SERVER_KEY);
}
/** The server's own address (where /mcp lives), e.g. http://100.x.y.z:8810 */
export let serverUrl = '';
/** If this page is served by a Printify server (at <server>/app/), that server's address. */
export const hostServer = /\/app\/(index\.html)?$/.test(location.pathname) && location.protocol.startsWith('http')
  ? location.origin + location.pathname.replace(/\/app\/(index\.html)?$/, '') : '';
setServer(localStorage.getItem(SERVER_KEY) || '');

export class ApiError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

// One sign-in per server address.
const TOKEN_KEY = 'printify.token';
export const auth = {
  get token() { return localStorage.getItem(TOKEN_KEY + ':' + serverUrl) || ''; },
  set token(v) { const k = TOKEN_KEY + ':' + serverUrl; v ? localStorage.setItem(k, v) : localStorage.removeItem(k); },
};

let onUnauthorized = () => {};
export function setUnauthorizedHandler(fn) { onUnauthorized = fn; }

function headers(extra = {}) {
  const h = { ...extra };
  if (auth.token) h.Authorization = `Bearer ${auth.token}`;
  return h;
}

async function fail(res) {
  let code = 'http_' + res.status, message = `The server answered ${res.status}.`;
  try {
    const body = await res.json();
    if (body?.error) { code = body.error.code; message = body.error.message; }
    else if (body?.detail) message = typeof body.detail === 'string' ? body.detail : message;
  } catch { /* not JSON */ }
  if (res.status === 401 && code !== 'bad_credentials') onUnauthorized();
  throw new ApiError(res.status, code, message);
}

export function unreachableMessage() {
  if (location.protocol === 'https:' && serverUrl.startsWith('http:')) {
    return 'This page is on HTTPS, so the browser blocks a plain-HTTP server. Open the web app from the server itself ('
      + serverUrl + '/app), or give the server an HTTPS address.';
  }
  return `Can't reach the Printify server at ${serverUrl}. Check the address and your connection.`;
}

async function request(method, path, body) {
  let res;
  try {
    res = await fetch(BASE + path, {
      method,
      headers: headers(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
      body: body !== undefined ? JSON.stringify(body) : undefined,
      cache: 'no-store',
    });
  } catch {
    throw new ApiError(0, 'unreachable', unreachableMessage());
  }
  if (!res.ok) await fail(res);
  return res.status === 204 ? null : res.json();
}

/** GET a binary resource. Returns { blob, headers }. */
export async function getBlob(path, signal) {
  let res;
  try {
    res = await fetch(BASE + path, { headers: headers(), signal });
  } catch (e) {
    if (e.name === 'AbortError') throw e;
    throw new ApiError(0, 'unreachable', unreachableMessage());
  }
  if (!res.ok) await fail(res);
  return { blob: await res.blob(), headers: res.headers };
}

/** Upload files with progress (fetch can't report upload progress). */
function upload(files, { combine = false, name = '', source = 'web' } = {}, onProgress) {
  return new Promise((resolve, reject) => {
    const fd = new FormData();
    for (const f of files) fd.append('files', f, f.name || 'upload');
    fd.append('combine', combine ? 'true' : 'false');
    if (name) fd.append('name', name);
    fd.append('source', source);
    const xhr = new XMLHttpRequest();
    xhr.open('POST', BASE + '/files');
    if (auth.token) xhr.setRequestHeader('Authorization', `Bearer ${auth.token}`);
    xhr.upload.onprogress = (e) => { if (e.lengthComputable && onProgress) onProgress(e.loaded / e.total); };
    xhr.onerror = () => reject(new ApiError(0, 'unreachable', unreachableMessage()));
    xhr.onload = () => {
      let body = null;
      try { body = JSON.parse(xhr.responseText); } catch { /* ignore */ }
      if (xhr.status >= 200 && xhr.status < 300) return resolve(body.files);
      if (xhr.status === 401) onUnauthorized();
      const err = body?.error;
      reject(new ApiError(xhr.status, err?.code || 'http_' + xhr.status,
        err?.message || (xhr.status === 413 ? 'That file is too big for this server.' : `Upload failed (${xhr.status}).`)));
    };
    xhr.send(fd);
  });
}

/** Print settings as the server expects them. Preview and export ignore the print-only keys. */
export function settingsJson(s, forPrint = false) {
  const o = {
    pages: s.pages && s.pages.trim() ? s.pages.trim() : null,
    paper: s.paper, orientation: s.orientation, fit: s.fit, margin_mm: s.margin_mm, nup: s.nup,
    rotate: s.rotate, crop: s.crop, filter: s.filter, brightness: s.brightness, contrast: s.contrast,
    threshold: s.threshold, sharpen: s.sharpen, invert: s.invert,
  };
  if (forPrint) Object.assign(o, { copies: s.copies, toner_save: s.toner_save, manual_duplex: s.manual_duplex });
  return o;
}

export function defaultSettings(over = {}) {
  return {
    copies: 1, pages: '', paper: 'A4', orientation: 'auto', fit: 'fit', margin_mm: 5, nup: 1, rotate: 0,
    crop: { left: 0, top: 0, right: 0, bottom: 0 }, filter: 'none', brightness: 0, contrast: 0, threshold: 160,
    sharpen: false, invert: false, toner_save: false, manual_duplex: false, ...over,
  };
}

/** Settings from a stored job, with the defaults for anything missing. */
export function settingsFrom(raw) {
  const d = defaultSettings();
  const s = { ...d, ...(raw || {}) };
  s.crop = { ...d.crop, ...(raw?.crop || {}) };
  s.pages = raw?.pages || '';
  return s;
}

const q = (s) => encodeURIComponent(JSON.stringify(s));

export const api = {
  health: () => request('GET', '/health'),
  authConfig: () => request('GET', '/auth/config'),
  login: (email, password) => request('POST', '/auth/login', { email, password, device: deviceName() }),
  register: (email, password, name) => request('POST', '/auth/register', { email, password, name, device: deviceName() }),
  logout: () => request('POST', '/auth/logout'),
  me: () => request('GET', '/auth/me'),
  changePassword: (current_password, new_password) => request('POST', '/auth/password', { current_password, new_password }),

  keys: () => request('GET', '/keys').then((r) => r.keys),
  createKey: (name) => request('POST', '/keys', { name }),
  deleteKey: (id) => request('DELETE', `/keys/${id}`),

  printer: () => request('GET', '/printer'),

  files: (query = '') => request('GET', `/files?limit=500${query ? '&q=' + encodeURIComponent(query) : ''}`).then((r) => r.files),
  file: (id) => request('GET', `/files/${id}`),
  upload,
  text: (title, text, font_size) => request('POST', '/files/text', { title, text, font_size }),
  rename: (id, name) => request('PATCH', `/files/${id}`, { name }),
  deleteFile: (id) => request('DELETE', `/files/${id}`),
  merge: (file_ids, name) => request('POST', '/files/merge', { file_ids, name }),
  saveEdited: (id, s, name) => request('POST', `/files/${id}/save-edited`, { settings: settingsJson(s), name }),

  thumbPath: (id) => `/files/${id}/thumb.png`,
  pagePath: (id, page, w = 300) => `/files/${id}/page.png?page=${page}&w=${w}`,
  previewPath: (id, s, sheet, w) => `/files/${id}/preview.png?settings=${q(settingsJson(s))}&sheet=${sheet}&w=${w}`,
  exportPdfPath: (id, s) => `/files/${id}/export.pdf?settings=${q(settingsJson(s))}`,
  exportPngPath: (id, s, sheet, dpi = 200) => `/files/${id}/export.png?settings=${q(settingsJson(s))}&sheet=${sheet}&dpi=${dpi}`,
  downloadPath: (id) => `/files/${id}/download`,

  jobs: () => request('GET', '/jobs?limit=200').then((r) => r.jobs),
  createJob: (file_id, s, title, save) => request('POST', '/jobs', { file_id, settings: settingsJson(s, true), title, save }),
  cancelJob: (id) => request('POST', `/jobs/${id}/cancel`),
  reprint: (id, copies) => request('POST', `/jobs/${id}/reprint`, copies ? { copies } : {}),
  patchJob: (id, body) => request('PATCH', `/jobs/${id}`, body),
  deleteJob: (id) => request('DELETE', `/jobs/${id}`),
  jobPdfPath: (id) => `/jobs/${id}/output.pdf`,
};



function deviceName() {
  const ua = navigator.userAgent;
  const os = /iPad|Macintosh.*Mobile|Macintosh.*Touch/.test(ua) && navigator.maxTouchPoints > 1 ? 'iPad'
    : /iPhone/.test(ua) ? 'iPhone' : /Android/.test(ua) ? 'Android' : /Mac/.test(ua) ? 'Mac'
    : /Windows/.test(ua) ? 'Windows' : /Linux/.test(ua) ? 'Linux' : 'browser';
  const br = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome'
    : /Safari\//.test(ua) ? 'Safari' : 'browser';
  return `Web (${br} on ${os})`;
}

/** Authenticated image URLs. <img> can't send a header, so images come in as blobs. */
const cache = new Map(); // path -> Promise<objectURL>
const MAX = 400;
export function imageUrl(path) {
  if (cache.has(path)) {
    const p = cache.get(path);
    cache.delete(path); cache.set(path, p); // keep recent ones
    return p;
  }
  const p = getBlob(path).then(({ blob }) => URL.createObjectURL(blob));
  p.catch(() => cache.delete(path));
  cache.set(path, p);
  while (cache.size > MAX) {
    const [k, old] = cache.entries().next().value;
    cache.delete(k);
    old.then((u) => URL.revokeObjectURL(u)).catch(() => {});
  }
  return p;
}
export function forgetImages(prefix) {
  for (const [k, p] of cache) if (k.startsWith(prefix)) { cache.delete(k); p.then((u) => URL.revokeObjectURL(u)).catch(() => {}); }
}
export function clearImages() { forgetImages(''); }
