// "Print from this device": files live in this browser (IndexedDB), pages are drawn here and
// printing goes through the browser's print dialog, so any printer the device knows works:
// Wi-Fi (AirPrint, Mopria, IPP), Bluetooth or USB.
import {
  Source, RenderError, renderSheet, exportPdf, pagePicture, toBlob, rotateCW, pdfLib, sniffKind, decodeImage, canvas, plan, PAPER_PT,
} from './render.js';

const DB = 'printify-device', VERSION = 1;
let dbP = null;
function db() {
  dbP ||= new Promise((res, rej) => {
    const r = indexedDB.open(DB, VERSION);
    r.onupgradeneeded = () => {
      const d = r.result;
      d.createObjectStore('files', { keyPath: 'id' });
      d.createObjectStore('blobs');
      d.createObjectStore('thumbs');
    };
    r.onsuccess = () => res(r.result);
    r.onerror = () => rej(new Error("This browser won't let Printify keep files (private browsing?)."));
  });
  return dbP;
}
async function tx(store, mode, fn) {
  const d = await db();
  return new Promise((res, rej) => {
    const t = d.transaction(store, mode);
    let out;
    Promise.resolve(fn(t.objectStore(store))).then((v) => { out = v; });
    t.oncomplete = () => res(out);
    t.onerror = () => rej(t.error?.name === 'QuotaExceededError' ? new Error('This device is out of storage for Printify. Delete some files.') : t.error);
  });
}
const req = (r) => new Promise((res, rej) => { r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error); });

const uid = () => (crypto.randomUUID ? crypto.randomUUID() : Date.now().toString(36) + Math.random().toString(36).slice(2));
const now = () => Date.now() / 1000;
const stem = (n) => (n.lastIndexOf('.') > 0 && n.length - n.lastIndexOf('.') <= 6 ? n.slice(0, n.lastIndexOf('.')) : n);

// Open documents, most recent last.
const sources = new Map();
async function source(f) {
  if (sources.has(f.id)) {
    const s = sources.get(f.id);
    sources.delete(f.id); sources.set(f.id, s);
    return s;
  }
  const blob = await getBlob(f.id);
  const p = Source.open(blob, f.kind);
  sources.set(f.id, p);
  p.catch(() => sources.delete(f.id));
  while (sources.size > 4) {
    const [k, old] = sources.entries().next().value;
    sources.delete(k);
    old.then((s) => s.close()).catch(() => {});
  }
  return p;
}
async function getBlob(id) {
  const b = await tx('blobs', 'readonly', (st) => req(st.get(id)));
  if (!b) throw new Error('This file is gone from this device.');
  return b;
}

async function addBlob(name, blob, sourceTag) {
  const kind = await sniffKind(blob);
  let page_count = 1, width = 0, height = 0;
  if (kind === 'pdf') {
    const s = await Source.open(blob, 'pdf');
    page_count = s.pageCount;
    [width, height] = await s.size(0);
    s.close();
  } else {
    const img = await decodeImage(blob);
    width = img.width; height = img.height;
    img.close?.();
  }
  const f = {
    id: uid(), name, kind, mime: kind === 'pdf' ? 'application/pdf' : blob.type || 'image/jpeg', size: blob.size,
    page_count, width, height, source: sourceTag, created_at: now(),
  };
  await tx('blobs', 'readwrite', (st) => st.put(blob, f.id));
  await tx('files', 'readwrite', (st) => st.put(f));
  return f;
}

/** Photos and PDFs joined into one PDF. PDF pages stay as they are; each photo becomes a page. */
async function mergeBlobs(blobs) {
  const { PDFDocument } = await pdfLib();
  const out = await PDFDocument.create();
  for (const b of blobs) {
    if ((await sniffKind(b)) === 'pdf') {
      let src;
      try { src = await PDFDocument.load(new Uint8Array(await b.arrayBuffer())); } catch (e) {
        throw new RenderError(/encrypt/i.test(e.message) ? 'A PDF in the list is password protected.' : `Could not open a PDF: ${e.message}`);
      }
      for (const p of await out.copyPages(src, src.getPageIndices())) out.addPage(p);
    } else {
      const img = await decodeImage(b);
      const c = canvas(img.width, img.height);
      const ctx = c.getContext('2d');
      ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, c.width, c.height);
      ctx.drawImage(img, 0, 0);
      const jpg = await out.embedJpg(new Uint8Array(await (await toBlob(c, 'image/jpeg', 0.92)).arrayBuffer()));
      const w = img.width * 72 / 300, h = img.height * 72 / 300;
      out.addPage([w, h]).drawImage(jpg, { x: 0, y: 0, width: w, height: h });
    }
  }
  return new Blob([await out.save()], { type: 'application/pdf' });
}

// ------------------------------------------------------------------ text to PDF
/** Plain text with light Markdown (# headings, - lists) laid out like the server does, drawn at 300 dpi. */
async function textToPdf(title, text, fontSize = 11, paper = 'A4') {
  const { PDFDocument } = await pdfLib();
  fontSize = Math.max(6, Math.min(+fontSize || 11, 36));
  const [pw, ph] = PAPER_PT[paper] || PAPER_PT.A4;
  const k = 300 / 72, margin = 20 * 72 / 25.4, width = pw - 2 * margin;
  const family = '"Helvetica Neue", Helvetica, Arial, "Noto Sans", sans-serif';
  const pages = [];
  let ctx = null, y = 0;
  const newPage = () => {
    const c = canvas(Math.round(pw * k), Math.round(ph * k));
    ctx = c.getContext('2d');
    ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, c.width, c.height);
    ctx.fillStyle = '#000'; ctx.textBaseline = 'alphabetic';
    pages.push(c);
    y = margin;
  };
  const font = (bold, size) => `${bold ? '700' : '400'} ${size * k}px ${family}`;
  const measure = (s, bold, size) => { const m = ctx || canvas(1, 1).getContext('2d'); m.font = font(bold, size); return m.measureText(s).width / k; };
  const emit = (line, bold, size, indent = 0) => {
    const lh = size * 1.35;
    if (!ctx || y + lh > ph - margin) newPage();
    ctx.font = font(bold, size);
    ctx.fillText(line, (margin + indent) * k, (y + size) * k);
    y += lh;
  };
  const wrap = (par, bold, size, avail) => {
    const lines = []; let cur = '';
    for (let w of par.split(' ')) {
      const cand = cur ? cur + ' ' + w : w;
      if (measure(cand, bold, size) <= avail) { cur = cand; continue; }
      if (cur) lines.push(cur);
      while (measure(w, bold, size) > avail && w.length > 1) {
        const cut = Math.max(1, Math.floor(w.length * avail / measure(w, bold, size)));
        lines.push(w.slice(0, cut)); w = w.slice(cut);
      }
      cur = w;
    }
    lines.push(cur);
    return lines;
  };
  if (title.trim()) {
    for (const ln of wrap(title.trim(), true, fontSize * 1.6, width)) emit(ln, true, fontSize * 1.6);
    y += fontSize * 0.6;
  }
  for (const raw of text.replace(/\r\n/g, '\n').replace(/\t/g, '    ').split('\n')) {
    const m = /^(#{1,3})\s+(.*)$/.exec(raw);
    if (m) {
      const size = fontSize * { 1: 1.45, 2: 1.25, 3: 1.1 }[m[1].length];
      y += size * 0.4;
      for (const ln of wrap(m[2], true, size, width)) emit(ln, true, size);
      continue;
    }
    const b = /^(\s*)([-*]|\d+[.)])\s+(.*)$/.exec(raw);
    if (b) {
      const indent = 12 + b[1].length * 4;
      const bullet = '-*'.includes(b[2]) ? '•' : b[2];
      wrap(b[3], false, fontSize, width - indent - 12).forEach((ln, n) => {
        if (n === 0) emit((bullet === '•' ? bullet + '  ' : bullet + ' ') + ln, false, fontSize, indent - 12);
        else emit(ln, false, fontSize, indent);
      });
      continue;
    }
    if (!raw.trim()) { y += fontSize * 0.8; continue; }
    for (const ln of wrap(raw.trimEnd(), false, fontSize, width)) emit(ln, false, fontSize);
  }
  if (!pages.length) newPage();
  const doc = await PDFDocument.create();
  for (const c of pages) {
    const png = await doc.embedPng(new Uint8Array(await (await toBlob(c, 'image/png')).arrayBuffer()));
    doc.addPage([pw, ph]).drawImage(png, { x: 0, y: 0, width: pw, height: ph });
  }
  return new Blob([await doc.save()], { type: 'application/pdf' });
}

// ------------------------------------------------------------------ printing
const CSS_PAPER = { A4: 'A4', A5: 'A5', B5: 'B5', Letter: 'letter', Legal: 'legal' };

/** Draw every sheet and open the system print dialog. Landscape sheets are turned to fit portrait paper. */
async function printSheets(src, s, color, onProgress) {
  const p = await plan(src, s);
  const dpi = p.sheets > 12 ? 200 : 300;
  const urls = [];
  try {
    for (let si = 0; si < p.sheets; si++) {
      onProgress?.(si, p.sheets);
      const r = await renderSheet(src, s, si, { dpi, color });
      const c = r.widthPt > r.heightPt ? rotateCW(r.canvas) : r.canvas;
      urls.push(URL.createObjectURL(await toBlob(c, 'image/jpeg', 0.95)));
      r.canvas.width = r.canvas.height = 0;
    }
  } catch (e) { urls.forEach(URL.revokeObjectURL); throw e; }
  document.getElementById('print-root')?.remove();
  document.getElementById('print-page')?.remove();
  const root = document.createElement('div');
  root.id = 'print-root';
  for (const u of urls) {
    const img = document.createElement('img');
    img.src = u; img.alt = '';
    root.append(img);
  }
  const style = document.createElement('style');
  style.id = 'print-page';
  style.textContent = `@page { size: ${CSS_PAPER[s.paper] || 'A4'} portrait; margin: 0; }`;
  document.head.append(style);
  document.body.append(root);
  await Promise.all([...root.querySelectorAll('img')].map((i) => i.decode().catch(() => {})));
  const cleanup = () => {
    setTimeout(() => { root.remove(); style.remove(); urls.forEach(URL.revokeObjectURL); }, 1000);
    removeEventListener('afterprint', cleanup);
  };
  addEventListener('afterprint', cleanup);
  window.print();
  return p.sheets;
}

// ------------------------------------------------------------------ the backend
const thumbUrls = new Map();

export const device = {
  kind: 'device',
  get color() { return localStorage.getItem('printify.deviceColor') !== 'no'; },
  set color(v) { localStorage.setItem('printify.deviceColor', v ? 'yes' : 'no'); },

  async files() {
    const all = await tx('files', 'readonly', (st) => req(st.getAll()));
    return all.sort((a, b) => b.created_at - a.created_at);
  },
  async file(id) { return tx('files', 'readonly', (st) => req(st.get(id))); },

  async upload(files, { combine = false } = {}, onProgress) {
    if (combine && files.length > 1) {
      onProgress?.(0.3);
      const blob = await mergeBlobs(files);
      onProgress?.(1);
      return [await addBlob(`${files.length} photos.pdf`, blob, 'photos')];
    }
    const out = [];
    for (const [i, f] of files.entries()) {
      out.push(await addBlob(f.name || 'upload', f, 'device'));
      onProgress?.((i + 1) / files.length);
    }
    return out;
  },
  async text(title, text, fontSize) {
    if (!text.trim() && !title.trim()) throw new Error('Write something to print.');
    return addBlob((title.trim() || 'Note').slice(0, 180) + '.pdf', await textToPdf(title, text, fontSize), 'text');
  },
  async rename(id, name) {
    const f = await this.file(id);
    f.name = name;
    await tx('files', 'readwrite', (st) => st.put(f));
    return f;
  },
  async deleteFile(id) {
    await tx('files', 'readwrite', (st) => st.delete(id));
    await tx('blobs', 'readwrite', (st) => st.delete(id));
    await tx('thumbs', 'readwrite', (st) => st.delete(id));
    sources.get(id)?.then((s) => s.close()).catch(() => {});
    sources.delete(id);
    const u = thumbUrls.get(id);
    if (u) { thumbUrls.delete(id); u.then(URL.revokeObjectURL).catch(() => {}); }
    return true;
  },
  async merge(ids, name) {
    const blobs = [];
    for (const id of ids) blobs.push(await getBlob(id));
    const n = name.toLowerCase().endsWith('.pdf') ? name : name + '.pdf';
    return addBlob(n, await mergeBlobs(blobs), 'merged');
  },
  async saveEdited(id, s, name) {
    const f = await this.file(id);
    const blob = await exportPdf(await source(f), s, { color: true });
    return addBlob(name || `${stem(f.name)} (edited).pdf`, blob, 'edited');
  },

  thumb(f) {
    if (!thumbUrls.has(f.id)) {
      const p = (async () => {
        let b = await tx('thumbs', 'readonly', (st) => req(st.get(f.id)));
        if (!b) {
          b = await toBlob(await pagePicture(await source(f), 0, 360), 'image/jpeg', 0.85);
          await tx('thumbs', 'readwrite', (st) => st.put(b, f.id));
        }
        return URL.createObjectURL(b);
      })();
      p.catch(() => thumbUrls.delete(f.id));
      thumbUrls.set(f.id, p);
    }
    return thumbUrls.get(f.id);
  },
  async page(f, page, w = 300) {
    return URL.createObjectURL(await toBlob(await pagePicture(await source(f), page - 1, w), 'image/jpeg', 0.88));
  },
  async preview(f, s, sheet, w) {
    const src = await source(f);
    const p = await plan(src, s);
    const si = Math.min(Math.max(sheet - 1, 0), p.sheets - 1);
    const layout = p.perSheet ? null : p.first;
    const widthPt = layout ? layout.width : (await renderSheet(src, s, si, { dpi: 10 })).widthPt;
    const r = await renderSheet(src, s, si, { dpi: (w / widthPt) * 72, color: this.color });
    return { url: URL.createObjectURL(await toBlob(r.canvas, 'image/png')), sheets: r.sheets };
  },
  async exportPdf(f, s, onSheet) {
    return { blob: await exportPdf(await source(f), s, { color: true, onSheet }), name: `${stem(f.name)}.pdf` };
  },
  async exportPng(f, s, sheet, dpi = 200) {
    const r = await renderSheet(await source(f), s, sheet - 1, { dpi, color: true });
    const blob = await toBlob(r.canvas, 'image/png');
    return { blob, name: r.sheets > 1 ? `${stem(f.name)} ${sheet}.png` : `${stem(f.name)}.png`, sheets: r.sheets };
  },
  async download(f) { return { blob: await getBlob(f.id), name: f.name }; },

  async print(f, s, onProgress) { return printSheets(await source(f), s, this.color, onProgress); },

  /** How much this browser lets us store. */
  async usage() {
    try { return await navigator.storage.estimate(); } catch { return null; }
  },
  async persist() {
    try { return (await navigator.storage.persisted()) || (await navigator.storage.persist()); } catch { return false; }
  },
};
