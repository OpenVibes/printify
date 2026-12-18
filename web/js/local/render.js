// On-device rendering for printing without a server. A port of server/app/render.py:
// the same page ranges, crop, rotation, layout, pages per sheet and filters, drawn on a canvas.
const MM = 72 / 25.4;
export const PAPER_PT = {
  A4: [210 * MM, 297 * MM], A5: [148 * MM, 210 * MM], B5: [176 * MM, 250 * MM],
  Letter: [612, 792], Legal: [612, 1008],
};
const IMAGE_DPI = 300; // photos are placed as if scanned at 300 dpi, like the server

export class RenderError extends Error {}

let pdfjsP = null;
export function pdfjs() {
  pdfjsP ||= import('../../vendor/pdfjs.min.js').then((m) => {
    m.GlobalWorkerOptions.workerSrc = new URL('../../vendor/pdfjs.worker.min.js', import.meta.url).href;
    return m;
  });
  return pdfjsP;
}
let pdfLibP = null;
export const pdfLib = () => (pdfLibP ||= import('../../vendor/pdf-lib.min.js'));

// ------------------------------------------------------------------ page ranges
export function parsePages(spec, n) {
  if (!spec || !spec.trim()) return [...Array(n).keys()];
  const out = [];
  for (const part of spec.replace(/\s/g, '').split(',')) {
    if (!part) continue;
    const m = /^(\d*)-(\d*)$|^(\d+)$/.exec(part);
    if (!m || part === '-') throw new RenderError(`'${part}' is not a page range (use e.g. 1-3,5)`);
    let a, b;
    if (m[3]) a = b = +m[3];
    else { a = m[1] ? +m[1] : 1; b = m[2] ? +m[2] : n; }
    if (a < 1 || b > n || a > b) throw new RenderError(`Pages '${part}' are outside 1-${n}`);
    for (let i = a - 1; i < b; i++) out.push(i);
  }
  if (!out.length) throw new RenderError('No pages selected');
  return out;
}

// ------------------------------------------------------------------ sources
const isPdfBytes = (u8) => u8[0] === 0x25 && u8[1] === 0x50 && u8[2] === 0x44 && u8[3] === 0x46; // %PDF

export async function sniffKind(blob) {
  const head = new Uint8Array(await blob.slice(0, 1024).arrayBuffer());
  for (let i = 0; i < head.length - 4; i++) if (isPdfBytes(head.subarray(i))) return 'pdf';
  return 'image';
}

export async function decodeImage(blob) {
  try {
    return await createImageBitmap(blob, { imageOrientation: 'from-image' });
  } catch {
    // Some browsers can't decode via createImageBitmap (or the format, e.g. HEIC outside Safari).
    const url = URL.createObjectURL(blob);
    try {
      const img = new Image();
      img.src = url;
      await img.decode();
      return img;
    } catch {
      throw new RenderError(/heic|heif/i.test(blob.type || blob.name || '')
        ? "This browser can't open HEIC photos. Use Safari, or save the photo as JPEG."
        : "Couldn't read this image.");
    } finally { setTimeout(() => URL.revokeObjectURL(url), 1000); }
  }
}

export class Source {
  static async open(blob, kind) {
    const s = new Source();
    s.kind = kind || (await sniffKind(blob));
    s.rasters = new Map();
    if (s.kind === 'image') {
      s.image = await decodeImage(blob);
      s.pageCount = 1;
      s.sizes = [[s.image.width * 72 / IMAGE_DPI, s.image.height * 72 / IMAGE_DPI]];
    } else {
      const lib = await pdfjs();
      try {
        s.doc = await lib.getDocument({ data: new Uint8Array(await blob.arrayBuffer()), isEvalSupported: false }).promise;
      } catch (e) {
        if (e?.name === 'PasswordException') throw new RenderError('This PDF is password protected.');
        throw new RenderError(`Could not open PDF: ${e?.message || e}`);
      }
      s.pageCount = s.doc.numPages;
      if (!s.pageCount) throw new RenderError('This PDF has no pages.');
      s.sizes = new Array(s.pageCount);
      s.pages = new Array(s.pageCount);
    }
    return s;
  }

  async page(i) {
    return (this.pages[i] ||= await this.doc.getPage(i + 1));
  }

  /** Displayed size of page i in points (the page's own rotation included). */
  async size(i) {
    if (!this.sizes[i]) {
      const vp = (await this.page(i)).getViewport({ scale: 1 });
      this.sizes[i] = [vp.width, vp.height];
    }
    return this.sizes[i];
  }

  /** Page i as a canvas (or image) at about `dpi`, white background. */
  async raster(i, dpi) {
    if (this.image) return this.image;
    const [w, h] = await this.size(i);
    dpi = Math.max(36, Math.min(dpi, Math.sqrt(40e6 / Math.max((w / 72) * (h / 72), 0.01)))); // cap ~40 MP
    const key = `${i}@${Math.round(dpi)}`;
    if (this.rasters.has(key)) return this.rasters.get(key);
    const page = await this.page(i);
    const vp = page.getViewport({ scale: dpi / 72 });
    const c = canvas(Math.max(1, Math.round(vp.width)), Math.max(1, Math.round(vp.height)));
    const ctx = c.getContext('2d');
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, c.width, c.height);
    await page.render({ canvasContext: ctx, viewport: vp, background: 'white' }).promise;
    this.rasters.set(key, c);
    while (this.rasters.size > 6) this.rasters.delete(this.rasters.keys().next().value);
    return c;
  }

  close() { this.doc?.destroy?.(); this.image?.close?.(); this.rasters?.clear(); }
}

export function canvas(w, h) {
  const c = document.createElement('canvas');
  c.width = w; c.height = h;
  return c;
}

// ------------------------------------------------------------------ layout (same numbers as the server)
export function sheetLayout(s, firstAspect) {
  let [pw, ph] = PAPER_PT[s.paper] || PAPER_PT.A4;
  const landscape = s.orientation === 'auto'
    ? (s.nup === 2 ? firstAspect < 1 : firstAspect > 1.02)
    : s.orientation === 'landscape';
  if (landscape) [pw, ph] = [ph, pw];
  const m = s.margin_mm * MM;
  const area = { x0: m, y0: m, x1: pw - m, y1: ph - m };
  const aw = area.x1 - area.x0, ah = area.y1 - area.y0;
  const gap = Math.max(6, m / 2);
  const R = (x0, y0, x1, y1) => ({ x0, y0, x1, y1 });
  let cells;
  if (s.nup === 1) cells = [area];
  else if (s.nup === 2) {
    if (pw > ph) {
      const w = (aw - gap) / 2;
      cells = [R(area.x0, area.y0, area.x0 + w, area.y1), R(area.x1 - w, area.y0, area.x1, area.y1)];
    } else {
      const h = (ah - gap) / 2;
      cells = [R(area.x0, area.y0, area.x1, area.y0 + h), R(area.x0, area.y1 - h, area.x1, area.y1)];
    }
  } else {
    const w = (aw - gap) / 2, h = (ah - gap) / 2;
    cells = [R(area.x0, area.y0, area.x0 + w, area.y0 + h), R(area.x1 - w, area.y0, area.x1, area.y0 + h),
      R(area.x0, area.y1 - h, area.x0 + w, area.y1), R(area.x1 - w, area.y1 - h, area.x1, area.y1)];
  }
  return { width: pw, height: ph, cells };
}

function place(cw, ch, cell, fit) {
  const W = cell.x1 - cell.x0, H = cell.y1 - cell.y0;
  if (fit === 'fit') {
    const sc = Math.min(W / cw, H / ch);
    const w = cw * sc, h = ch * sc;
    const x0 = cell.x0 + (W - w) / 2, y0 = cell.y0 + (H - h) / 2;
    return { vis: [0, 0, 1, 1], dest: { x0, y0, x1: x0 + w, y1: y0 + h } };
  }
  if (fit === 'fill') {
    const sc = Math.max(W / cw, H / ch);
    const fw = Math.min(1, W / (cw * sc)), fh = Math.min(1, H / (ch * sc));
    return { vis: [(1 - fw) / 2, (1 - fh) / 2, (1 + fw) / 2, (1 + fh) / 2], dest: { ...cell } };
  }
  const fw = Math.min(1, W / cw), fh = Math.min(1, H / ch);
  const w = cw * fw, h = ch * fh;
  const x0 = cell.x0 + (W - w) / 2, y0 = cell.y0 + (H - h) / 2;
  return { vis: [(1 - fw) / 2, (1 - fh) / 2, (1 + fw) / 2, (1 + fh) / 2], dest: { x0, y0, x1: x0 + w, y1: y0 + h } };
}

function unrotateBox([a0, b0, a1, b1], rot) {
  if (rot === 90) return [b0, 1 - a1, b1, 1 - a0];
  if (rot === 180) return [1 - a1, 1 - b1, 1 - a0, 1 - b0];
  if (rot === 270) return [1 - b1, a0, 1 - b0, a1];
  return [a0, b0, a1, b1];
}

const needsEffects = (s) => !!(s.brightness || s.contrast || s.filter !== 'none' || s.invert || s.sharpen);

/** How many sheets, and the layout of each, for these settings. */
export async function plan(src, s) {
  const indices = parsePages(s.pages, src.pageCount);
  const c = s.crop, rot = s.rotate;
  const contentSize = async (i) => {
    let [w, h] = await src.size(i);
    w *= 1 - c.left - c.right;
    h *= 1 - c.top - c.bottom;
    return rot === 90 || rot === 270 ? [h, w] : [w, h];
  };
  const aspect = async (i) => { const [w, h] = await contentSize(i); return h ? w / h : 1; };
  const first = sheetLayout(s, await aspect(indices[0]));
  const per = first.cells.length;
  const perSheet = s.orientation === 'auto' && per === 1;
  const sheets = Math.ceil(indices.length / per);
  return { indices, per, perSheet, sheets, first, contentSize, aspect };
}

/**
 * Draw sheet `si` (0-based) as a canvas at `dpi`. color=false makes it grey, as a black-and-white
 * printer would. Returns { canvas, sheets, widthPt, heightPt }.
 */
export async function renderSheet(src, s, si, { dpi = 150, color = true } = {}) {
  const p = await plan(src, s);
  si = Math.min(Math.max(si, 0), p.sheets - 1);
  const layout = p.perSheet ? sheetLayout(s, await p.aspect(p.indices[si])) : p.first;
  const k = dpi / 72;
  const out = canvas(Math.max(1, Math.round(layout.width * k)), Math.max(1, Math.round(layout.height * k)));
  const ctx = out.getContext('2d');
  ctx.fillStyle = '#fff';
  ctx.fillRect(0, 0, out.width, out.height);
  for (let j = 0; j < layout.cells.length; j++) {
    const n = si * p.per + j;
    if (n >= p.indices.length) break;
    const i = p.indices[n];
    const [cw, ch] = await p.contentSize(i);
    const { vis, dest } = place(cw, ch, layout.cells[j], s.fit);
    const dx = Math.round(dest.x0 * k), dy = Math.round(dest.y0 * k);
    const dw = Math.max(1, Math.round(dest.x1 * k) - dx), dh = Math.max(1, Math.round(dest.y1 * k) - dy);
    // Enough source pixels for the destination, never more than ~400 dpi there.
    const scale = (dest.x1 - dest.x0) / (cw * (vis[2] - vis[0]));
    const img = await src.raster(i, Math.min(400, dpi * Math.max(scale, 0.1) * 1.1));
    const cell = drawCell(img, s, vis, dw, dh);
    if (needsEffects(s) || !color) {
      const id = cell.getContext('2d').getImageData(0, 0, dw, dh);
      applyEffects(id, s, color);
      cell.getContext('2d').putImageData(id, 0, 0);
    }
    ctx.drawImage(cell, dx, dy);
  }
  return { canvas: out, sheets: p.sheets, widthPt: layout.width, heightPt: layout.height };
}

/** Crop, rotate (clockwise) and cut the visible part of `img` into a dw x dh canvas. */
function drawCell(img, s, vis, dw, dh) {
  const W = img.width, H = img.height, c = s.crop, rot = s.rotate;
  const cx = W * c.left, cy = H * c.top, cw = W * (1 - c.left - c.right), ch = H * (1 - c.top - c.bottom);
  const [u0, v0, u1, v1] = unrotateBox(vis, rot);
  const sx = cx + cw * u0, sy = cy + ch * v0, sw = Math.max(1, cw * (u1 - u0)), sh = Math.max(1, ch * (v1 - v0));
  const out = canvas(dw, dh);
  const ctx = out.getContext('2d', { willReadFrequently: true });
  ctx.fillStyle = '#fff';
  ctx.fillRect(0, 0, dw, dh);
  ctx.imageSmoothingEnabled = true;
  ctx.imageSmoothingQuality = 'high';
  ctx.translate(dw / 2, dh / 2);
  ctx.rotate((rot * Math.PI) / 180);
  const [tw, th] = rot === 90 || rot === 270 ? [dh, dw] : [dw, dh];
  ctx.drawImage(img, sx, sy, sw, sh, -tw / 2, -th / 2, tw, th);
  return out;
}

// ------------------------------------------------------------------ effects (Pillow's maths)
const clamp = (v) => (v < 0 ? 0 : v > 255 ? 255 : Math.round(v));

/** Apply filters to ImageData in place. */
export function applyEffects(id, s, color) {
  const { width: w, height: h, data } = id;
  const n = w * h;
  const gray = !color || s.filter === 'document' || s.filter === 'bw';
  let ch;
  if (gray) {
    const L = new Float32Array(n);
    for (let p = 0, q = 0; p < n; p++, q += 4) L[p] = Math.round((data[q] * 299 + data[q + 1] * 587 + data[q + 2] * 114) / 1000);
    ch = [L];
  } else {
    ch = [new Float32Array(n), new Float32Array(n), new Float32Array(n)];
    for (let p = 0, q = 0; p < n; p++, q += 4) { ch[0][p] = data[q]; ch[1][p] = data[q + 1]; ch[2][p] = data[q + 2]; }
  }
  if (s.filter === 'document') ch[0] = flattenDocument(ch[0], w, h);
  else if (s.filter === 'photo') ch = ch.map((a) => autocontrast(a, 0.5));
  if (s.brightness) {
    const f = 1 + (s.brightness / 100) * 0.8;
    for (const a of ch) for (let p = 0; p < n; p++) a[p] = clamp(a[p] * f);
  }
  if (s.contrast) {
    // Pillow blends with the mean grey of the image.
    let sum = 0;
    if (ch.length === 1) for (let p = 0; p < n; p++) sum += ch[0][p];
    else for (let p = 0; p < n; p++) sum += (ch[0][p] * 299 + ch[1][p] * 587 + ch[2][p] * 114) / 1000;
    const mean = Math.floor(sum / n + 0.5);
    const f = Math.max(0, 1 + s.contrast / 100);
    for (const a of ch) for (let p = 0; p < n; p++) a[p] = clamp(mean + (a[p] - mean) * f);
  }
  if (s.sharpen || s.filter === 'photo') {
    const pct = s.sharpen ? 110 : 60;
    ch = ch.map((a) => {
      const b = gaussian(a, w, h, 2);
      for (let p = 0; p < n; p++) {
        const d = a[p] - b[p];
        if (Math.abs(d) >= 3) a[p] = clamp(a[p] + (d * pct) / 100);
      }
      return a;
    });
  }
  if (s.filter === 'bw') {
    const t = s.threshold;
    const a = ch[0];
    for (let p = 0; p < n; p++) a[p] = a[p] >= t ? 255 : 0;
  }
  if (s.invert) for (const a of ch) for (let p = 0; p < n; p++) a[p] = 255 - a[p];
  for (let p = 0, q = 0; p < n; p++, q += 4) {
    if (ch.length === 1) { const v = clamp(ch[0][p]); data[q] = data[q + 1] = data[q + 2] = v; }
    else { data[q] = clamp(ch[0][p]); data[q + 1] = clamp(ch[1][p]); data[q + 2] = clamp(ch[2][p]); }
    data[q + 3] = 255;
  }
}

function autocontrast(a, cutoffPct) {
  const n = a.length;
  const hist = new Uint32Array(256);
  for (let p = 0; p < n; p++) hist[clamp(a[p])]++;
  const cut = Math.floor((n * cutoffPct) / 100);
  let lo = 0, acc = 0;
  for (; lo < 256; lo++) { acc += hist[lo]; if (acc > cut) break; }
  let hi = 255; acc = 0;
  for (; hi >= 0; hi--) { acc += hist[hi]; if (acc > cut) break; }
  if (hi <= lo) return a;
  const sc = 255 / (hi - lo), off = -lo * sc;
  for (let p = 0; p < n; p++) a[p] = clamp(a[p] * sc + off);
  return a;
}

/** Scanned-paper look: divide by the paper's own brightness, then push white and ink apart. */
function flattenDocument(L, w, h) {
  const sw = Math.max(64, Math.floor(w / 8)), sh = Math.max(1, Math.floor((h * sw) / w));
  let small = resizeArea(L, w, h, sw, sh);
  small = maxFilter(small, sw, sh, 4);
  small = gaussian(small, sw, sh, sw / 40);
  const bg = resizeBilinear(small, sw, sh, w, h);
  const out = new Float32Array(w * h);
  for (let p = 0; p < out.length; p++) {
    let v = Math.min(255, Math.max(0, (L[p] / Math.max(bg[p], 1)) * 255));
    v = Math.min(255, Math.max(0, (v - 40) * (255 / 195)));
    out[p] = Math.floor(v);
  }
  return autocontrast(out, 0.2);
}

function resizeArea(a, w, h, nw, nh) {
  const out = new Float32Array(nw * nh);
  const fx = w / nw, fy = h / nh;
  for (let y = 0; y < nh; y++) {
    const y0 = Math.floor(y * fy), y1 = Math.max(y0 + 1, Math.floor((y + 1) * fy));
    for (let x = 0; x < nw; x++) {
      const x0 = Math.floor(x * fx), x1 = Math.max(x0 + 1, Math.floor((x + 1) * fx));
      let s = 0, c = 0;
      for (let yy = y0; yy < y1 && yy < h; yy++) for (let xx = x0; xx < x1 && xx < w; xx++) { s += a[yy * w + xx]; c++; }
      out[y * nw + x] = c ? s / c : 0;
    }
  }
  return out;
}

function resizeBilinear(a, w, h, nw, nh) {
  const out = new Float32Array(nw * nh);
  const fx = w / nw, fy = h / nh;
  for (let y = 0; y < nh; y++) {
    const sy = Math.min(h - 1, Math.max(0, (y + 0.5) * fy - 0.5));
    const y0 = Math.floor(sy), y1 = Math.min(h - 1, y0 + 1), ty = sy - y0;
    for (let x = 0; x < nw; x++) {
      const sx = Math.min(w - 1, Math.max(0, (x + 0.5) * fx - 0.5));
      const x0 = Math.floor(sx), x1 = Math.min(w - 1, x0 + 1), tx = sx - x0;
      const top = a[y0 * w + x0] * (1 - tx) + a[y0 * w + x1] * tx;
      const bot = a[y1 * w + x0] * (1 - tx) + a[y1 * w + x1] * tx;
      out[y * nw + x] = top * (1 - ty) + bot * ty;
    }
  }
  return out;
}

function maxFilter(a, w, h, r) {
  const tmp = new Float32Array(a.length), out = new Float32Array(a.length);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    let m = 0;
    for (let k = Math.max(0, x - r); k <= Math.min(w - 1, x + r); k++) m = Math.max(m, a[y * w + k]);
    tmp[y * w + x] = m;
  }
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    let m = 0;
    for (let k = Math.max(0, y - r); k <= Math.min(h - 1, y + r); k++) m = Math.max(m, tmp[k * w + x]);
    out[y * w + x] = m;
  }
  return out;
}

/** Gaussian blur (sigma in pixels) as three box blurs. Returns a new array. */
function gaussian(a, w, h, sigma) {
  if (sigma < 0.3) return Float32Array.from(a);
  const sizes = boxesForGauss(sigma, 3);
  let src = Float32Array.from(a), tmp = new Float32Array(a.length);
  for (const b of sizes) {
    const r = (b - 1) / 2;
    boxH(src, tmp, w, h, r);
    boxV(tmp, src, w, h, r);
  }
  return src;
}
function boxesForGauss(sigma, n) {
  const wIdeal = Math.sqrt((12 * sigma * sigma) / n + 1);
  let wl = Math.floor(wIdeal);
  if (wl % 2 === 0) wl--;
  const wu = wl + 2;
  const m = Math.round((12 * sigma * sigma - n * wl * wl - 4 * n * wl - 3 * n) / (-4 * wl - 4));
  return Array.from({ length: n }, (_, i) => (i < m ? wl : wu));
}
function boxH(src, dst, w, h, r) {
  const iarr = 1 / (r + r + 1);
  for (let y = 0; y < h; y++) {
    const row = y * w;
    let acc = 0;
    for (let k = -r; k <= r; k++) acc += src[row + Math.min(w - 1, Math.max(0, k))];
    for (let x = 0; x < w; x++) {
      dst[row + x] = acc * iarr;
      acc += src[row + Math.min(w - 1, x + r + 1)] - src[row + Math.max(0, x - r)];
    }
  }
}
function boxV(src, dst, w, h, r) {
  const iarr = 1 / (r + r + 1);
  for (let x = 0; x < w; x++) {
    let acc = 0;
    for (let k = -r; k <= r; k++) acc += src[Math.min(h - 1, Math.max(0, k)) * w + x];
    for (let y = 0; y < h; y++) {
      dst[y * w + x] = acc * iarr;
      acc += src[Math.min(h - 1, y + r + 1) * w + x] - src[Math.max(0, y - r) * w + x];
    }
  }
}

// ------------------------------------------------------------------ outputs
export function toBlob(c, type = 'image/png', quality) {
  return new Promise((res, rej) => c.toBlob((b) => (b ? res(b) : rej(new RenderError('Out of memory drawing the page.'))), type, quality));
}

/** Rotate a canvas a quarter turn clockwise (prints landscape sheets on portrait paper). */
export function rotateCW(c) {
  const out = canvas(c.height, c.width);
  const ctx = out.getContext('2d');
  ctx.translate(out.width, 0);
  ctx.rotate(Math.PI / 2);
  ctx.drawImage(c, 0, 0);
  return out;
}

/** The whole edited document as a PDF (one image per sheet). */
export async function exportPdf(src, s, { dpi = 300, color = true, onSheet } = {}) {
  const { PDFDocument } = await pdfLib();
  const doc = await PDFDocument.create();
  const p = await plan(src, s);
  const png = s.filter === 'bw' || s.filter === 'document';
  for (let si = 0; si < p.sheets; si++) {
    onSheet?.(si, p.sheets);
    const r = await renderSheet(src, s, si, { dpi: p.sheets > 30 ? Math.min(dpi, 200) : dpi, color });
    const bytes = new Uint8Array(await (await toBlob(r.canvas, png ? 'image/png' : 'image/jpeg', 0.92)).arrayBuffer());
    const img = png ? await doc.embedPng(bytes) : await doc.embedJpg(bytes);
    const page = doc.addPage([r.widthPt, r.heightPt]);
    page.drawImage(img, { x: 0, y: 0, width: r.widthPt, height: r.heightPt });
    r.canvas.width = r.canvas.height = 0; // free the memory now
  }
  return new Blob([await doc.save()], { type: 'application/pdf' });
}

/** Original page i (no edits) as a canvas `width` pixels wide, for thumbnails and cropping. */
export async function pagePicture(src, i, width) {
  const [w] = await src.size(i);
  const img = await src.raster(i, (width / w) * 72);
  const scale = width / img.width;
  const c = canvas(Math.max(1, Math.round(img.width * scale)), Math.max(1, Math.round(img.height * scale)));
  const ctx = c.getContext('2d');
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(img, 0, 0, c.width, c.height);
  return c;
}
