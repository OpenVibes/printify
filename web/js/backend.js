// One interface over the two setups: a Printify server, or this device on its own.
import { api, getBlob, imageUrl, forgetImages } from './api.js';
import { filenameFrom } from './ui.js';

const MODE_KEY = 'printify.mode';
export const getMode = () => localStorage.getItem(MODE_KEY) || '';
export function setMode(m) { m ? localStorage.setItem(MODE_KEY, m) : localStorage.removeItem(MODE_KEY); }

async function fetchFile(path, fallback) {
  const { blob, headers } = await getBlob(path);
  return { blob, name: filenameFrom(headers, fallback), headers };
}
const stem = (n) => (n.lastIndexOf('.') > 0 && n.length - n.lastIndexOf('.') <= 6 ? n.slice(0, n.lastIndexOf('.')) : n);

export const server = {
  kind: 'server',
  files: () => api.files(),
  file: (id) => api.file(id),
  upload: (files, opts, onProgress) => api.upload(files, opts, onProgress),
  text: (title, text, size) => api.text(title, text, size),
  rename: (id, name) => api.rename(id, name),
  deleteFile: (id) => api.deleteFile(id),
  merge: (ids, name) => api.merge(ids, name),
  saveEdited: (id, s, name) => api.saveEdited(id, s, name),
  thumb: (f) => imageUrl(api.thumbPath(f.id)),
  page: (f, page, w = 300) => imageUrl(api.pagePath(f.id, page, w)),
  async preview(f, s, sheet, w, signal) {
    const { blob, headers } = await getBlob(api.previewPath(f.id, s, sheet, Math.round(w)), signal);
    return { url: URL.createObjectURL(blob), sheets: parseInt(headers.get('X-Sheets') || '1', 10) || 1 };
  },
  exportPdf: (f, s) => fetchFile(api.exportPdfPath(f.id, s), stem(f.name) + '.pdf'),
  async exportPng(f, s, sheet, dpi = 200) {
    const r = await fetchFile(api.exportPngPath(f.id, s, sheet, dpi), `${stem(f.name)} ${sheet}.png`);
    return { ...r, sheets: parseInt(r.headers.get('X-Sheets') || '1', 10) || 1 };
  },
  download: (f) => fetchFile(api.downloadPath(f.id), f.name),
  forget: (f) => forgetImages(`/files/${f.id}/`),
};

let devP = null;
/** The on-device backend, loaded only when it's used (it brings pdf.js and pdf-lib). */
export const loadDevice = () => (devP ||= import('./local/device.js').then((m) => m.device));

let current = server;
export const backend = () => current;
export async function useBackend(mode) {
  current = mode === 'device' ? await loadDevice() : server;
  return current;
}
