"""Turns an uploaded PDF or image plus PrintSettings into a print-ready PDF.

Vector PDF pages stay vector (crop, rotate, fit, N-up via show_pdf_page) unless an effect
needs pixels (brightness, contrast, filters, invert, sharpen); then the page is rasterised.
Images always go through Pillow. Raster output is grayscale for black-and-white printers
and colour for colour printers and for saving and exporting.
"""

from __future__ import annotations

import io
import math
import re
import textwrap
from dataclasses import dataclass
from typing import Literal

import fitz  # PyMuPDF
import numpy as np
from PIL import Image, ImageEnhance, ImageFilter, ImageOps
from pydantic import BaseModel, ConfigDict, Field, model_validator

try:  # HEIC photos from phones
    from pillow_heif import register_heif_opener

    register_heif_opener()
except Exception:  # pragma: no cover - optional
    pass

Image.MAX_IMAGE_PIXELS = 200_000_000
fitz.TOOLS.mupdf_display_errors(False)

MM = 72 / 25.4
PAPER_PT: dict[str, tuple[float, float]] = {
    "A4": (210 * MM, 297 * MM),
    "A5": (148 * MM, 210 * MM),
    "B5": (176 * MM, 250 * MM),
    "Letter": (612.0, 792.0),
    "Legal": (612.0, 1008.0),
}


class RenderError(Exception):
    pass


class Crop(BaseModel):
    """Fractions (0..1) cut from each edge of the original, unrotated page."""

    model_config = ConfigDict(extra="ignore")
    left: float = Field(0, ge=0, le=0.95)
    top: float = Field(0, ge=0, le=0.95)
    right: float = Field(0, ge=0, le=0.95)
    bottom: float = Field(0, ge=0, le=0.95)

    @model_validator(mode="after")
    def _sane(self) -> "Crop":
        if self.left + self.right > 0.95 or self.top + self.bottom > 0.95:
            raise ValueError("crop leaves less than 5% of the page")
        return self

    @property
    def is_empty(self) -> bool:
        return not (self.left or self.top or self.right or self.bottom)


class PrintSettings(BaseModel):
    model_config = ConfigDict(extra="ignore")

    copies: int = Field(1, ge=1, le=99)
    pages: str | None = Field(None, description="Page ranges like '1-3,5'. Empty = all pages.")
    paper: Literal["A4", "A5", "B5", "Letter", "Legal"] = "A4"
    orientation: Literal["auto", "portrait", "landscape"] = "auto"
    fit: Literal["fit", "fill", "actual"] = "fit"
    margin_mm: float = Field(5, ge=0, le=40)
    nup: Literal[1, 2, 4] = 1
    rotate: Literal[0, 90, 180, 270] = 0
    crop: Crop = Field(default_factory=Crop)
    filter: Literal["none", "document", "bw", "photo"] = "none"
    brightness: int = Field(0, ge=-100, le=100)
    contrast: int = Field(0, ge=-100, le=100)
    threshold: int = Field(160, ge=1, le=254)
    sharpen: bool = False
    invert: bool = False
    toner_save: bool = False
    manual_duplex: bool = False

    @property
    def needs_raster(self) -> bool:
        return bool(
            self.brightness or self.contrast or self.filter != "none" or self.invert or self.sharpen
        )


def parse_pages(spec: str | None, n: int) -> list[int]:
    """'1-3,5,8-' -> zero-based indices. Empty means all pages."""
    if not spec or not spec.strip():
        return list(range(n))
    out: list[int] = []
    for part in spec.replace(" ", "").split(","):
        if not part:
            continue
        m = re.fullmatch(r"(\d*)-(\d*)|(\d+)", part)
        if not m or part == "-":
            raise RenderError(f"'{part}' is not a page range (use e.g. 1-3,5)")
        if m.group(3):
            a = b = int(m.group(3))
        else:
            a = int(m.group(1)) if m.group(1) else 1
            b = int(m.group(2)) if m.group(2) else n
        if a < 1 or b > n or a > b:
            raise RenderError(f"Pages '{part}' are outside 1-{n}")
        out.extend(range(a - 1, b))
    if not out:
        raise RenderError("No pages selected")
    return out


# ---------------------------------------------------------------- sources


class Source:
    """An uploaded document: either a PDF (vector) or a single image."""

    def __init__(self, path: str, kind: str, color: bool = False) -> None:
        self.kind = kind
        self.color = color
        self.doc: fitz.Document | None = None
        self.image: Image.Image | None = None
        if kind == "image":
            self.image = load_image(path, color)
            self.page_count = 1
        else:
            try:
                doc = fitz.open(path)
            except Exception as exc:
                raise RenderError(f"Could not open PDF: {exc}") from exc
            if doc.needs_pass:
                raise RenderError("This PDF is password protected.")
            if doc.page_count == 0:
                raise RenderError("This PDF has no pages.")
            # Bake /Rotate into the content so page coordinates == what the user sees.
            for page in doc:
                if page.rotation:
                    page.remove_rotation()
            self.doc = doc
            self.page_count = doc.page_count

    def size(self, i: int) -> tuple[float, float]:
        """Displayed size of page i in points (images assume their dpi, default 300)."""
        if self.image is not None:
            dpi = image_dpi(self.image)
            return self.image.width * 72 / dpi, self.image.height * 72 / dpi
        r = self.doc[i].rect
        return r.width, r.height

    def raster(self, i: int, dpi: int) -> Image.Image:
        """Image of page i at roughly `dpi` (grayscale for printing, RGB for exports)."""
        if self.image is not None:
            return self.image
        page = self.doc[i]
        # Cap at ~40 MP so huge posters don't eat the RAM.
        w_in, h_in = page.rect.width / 72, page.rect.height / 72
        dpi = min(dpi, int(math.sqrt(40_000_000 / max(w_in * h_in, 0.01))))
        cs = fitz.csRGB if self.color else fitz.csGRAY
        pix = page.get_pixmap(dpi=max(dpi, 36), colorspace=cs, alpha=False)
        return Image.frombytes("RGB" if self.color else "L", (pix.width, pix.height), pix.samples)

    def close(self) -> None:
        if self.doc is not None:
            self.doc.close()


def image_dpi(img: Image.Image) -> float:
    dpi = img.info.get("dpi")
    try:
        d = float(dpi[0]) if dpi else 0
    except (TypeError, ValueError, IndexError):
        d = 0
    return d if 50 <= d <= 2400 else 300.0


def load_image(path_or_bytes, color: bool = False) -> Image.Image:
    try:
        img = Image.open(path_or_bytes)
        img.load()
    except Exception as exc:
        raise RenderError(f"Could not read image: {exc}") from exc
    info_dpi = img.info.get("dpi")
    img = ImageOps.exif_transpose(img)
    if img.mode in ("RGBA", "LA", "P"):
        img = img.convert("RGBA")
        bg = Image.new("RGBA", img.size, (255, 255, 255, 255))
        img = Image.alpha_composite(bg, img)
    img = img.convert("RGB" if color else "L")
    if info_dpi:
        img.info["dpi"] = info_dpi
    return img


# ---------------------------------------------------------------- effects


def apply_effects(img: Image.Image, s: PrintSettings) -> Image.Image:
    # Grey (L) for black-and-white printers; colour (RGB) otherwise, unless a filter is black and white.
    if img.mode not in ("L", "RGB"):
        img = img.convert("RGB")
    if s.filter in ("document", "bw") and img.mode != "L":
        img = img.convert("L")
    if s.filter == "document":
        img = flatten_document(img)
    elif s.filter == "photo":
        img = ImageOps.autocontrast(img, cutoff=0.5)
    if s.brightness:
        img = ImageEnhance.Brightness(img).enhance(1 + s.brightness / 100 * 0.8)
    if s.contrast:
        img = ImageEnhance.Contrast(img).enhance(max(0.0, 1 + s.contrast / 100))
    if s.sharpen or s.filter == "photo":
        img = img.filter(ImageFilter.UnsharpMask(radius=2, percent=110 if s.sharpen else 60, threshold=3))
    if s.filter == "bw":
        t = s.threshold
        img = img.point(lambda p: 255 if p >= t else 0)
    if s.invert:
        img = ImageOps.invert(img)
    return img


def flatten_document(img: Image.Image) -> Image.Image:
    """Scanned-paper look: removes shadows/uneven light, white background, dark text."""
    small_w = max(64, img.width // 8)
    small = img.resize((small_w, max(1, img.height * small_w // img.width)), Image.BILINEAR)
    # Background = local maximum (paper is the brightest thing), then blurred.
    bg_small = small.filter(ImageFilter.MaxFilter(9)).filter(ImageFilter.GaussianBlur(small_w / 40))
    bg = np.asarray(bg_small.resize(img.size, Image.BILINEAR), dtype=np.float32)
    a = np.asarray(img, dtype=np.float32)
    norm = np.clip(a / np.maximum(bg, 1.0) * 255.0, 0, 255)
    # Push near-white to white, deepen the ink.
    norm = np.clip((norm - 40) * (255.0 / (235 - 40)), 0, 255)
    out = Image.fromarray(norm.astype(np.uint8), "L")
    return ImageOps.autocontrast(out, cutoff=0.2)


# ---------------------------------------------------------------- layout


@dataclass
class Layout:
    width: float
    height: float
    cells: list[fitz.Rect]


def sheet_layout(s: PrintSettings, first_aspect: float) -> Layout:
    pw, ph = PAPER_PT[s.paper]
    if s.orientation == "auto":
        landscape = first_aspect < 1 if s.nup == 2 else first_aspect > 1.02
    else:
        landscape = s.orientation == "landscape"
    if landscape:
        pw, ph = ph, pw
    m = s.margin_mm * MM
    area = fitz.Rect(m, m, pw - m, ph - m)
    gap = max(6.0, m / 2)
    if s.nup == 1:
        cells = [area]
    elif s.nup == 2:
        if pw > ph:  # side by side
            w = (area.width - gap) / 2
            cells = [fitz.Rect(area.x0, area.y0, area.x0 + w, area.y1),
                     fitz.Rect(area.x1 - w, area.y0, area.x1, area.y1)]
        else:
            h = (area.height - gap) / 2
            cells = [fitz.Rect(area.x0, area.y0, area.x1, area.y0 + h),
                     fitz.Rect(area.x0, area.y1 - h, area.x1, area.y1)]
    else:
        w = (area.width - gap) / 2
        h = (area.height - gap) / 2
        cells = [
            fitz.Rect(area.x0, area.y0, area.x0 + w, area.y0 + h),
            fitz.Rect(area.x1 - w, area.y0, area.x1, area.y0 + h),
            fitz.Rect(area.x0, area.y1 - h, area.x0 + w, area.y1),
            fitz.Rect(area.x1 - w, area.y1 - h, area.x1, area.y1),
        ]
    return Layout(pw, ph, cells)


def place(cw: float, ch: float, cell: fitz.Rect, fit: str) -> tuple[tuple[float, float, float, float], fitz.Rect]:
    """For content of size cw x ch (points, after crop+rotate) in `cell`, return
    (visible fraction box of the content in rotated space, destination rect)."""
    if fit == "fit":
        sc = min(cell.width / cw, cell.height / ch)
        w, h = cw * sc, ch * sc
        x0 = cell.x0 + (cell.width - w) / 2
        y0 = cell.y0 + (cell.height - h) / 2
        return (0.0, 0.0, 1.0, 1.0), fitz.Rect(x0, y0, x0 + w, y0 + h)
    if fit == "fill":
        sc = max(cell.width / cw, cell.height / ch)
        fw = min(1.0, cell.width / (cw * sc))
        fh = min(1.0, cell.height / (ch * sc))
        return ((1 - fw) / 2, (1 - fh) / 2, (1 + fw) / 2, (1 + fh) / 2), fitz.Rect(cell)
    # actual size
    fw = min(1.0, cell.width / cw)
    fh = min(1.0, cell.height / ch)
    w, h = cw * fw, ch * fh
    x0 = cell.x0 + (cell.width - w) / 2
    y0 = cell.y0 + (cell.height - h) / 2
    return ((1 - fw) / 2, (1 - fh) / 2, (1 + fw) / 2, (1 + fh) / 2), fitz.Rect(x0, y0, x0 + w, y0 + h)


def unrotate_box(box: tuple[float, float, float, float], rot: int) -> tuple[float, float, float, float]:
    """Map a fraction box from clockwise-rotated content space back to unrotated space."""
    a0, b0, a1, b1 = box
    if rot == 90:
        return (b0, 1 - a1, b1, 1 - a0)
    if rot == 180:
        return (1 - a1, 1 - b1, 1 - a0, 1 - b0)
    if rot == 270:
        return (1 - b1, a0, 1 - b0, a1)
    return box


# ---------------------------------------------------------------- render


@dataclass
class RenderResult:
    pdf: bytes
    sheets: int  # sheets for the whole document (one copy)
    pages: int  # source pages used


def render(
    path: str,
    kind: str,
    s: PrintSettings,
    *,
    dpi: int = 300,
    only_sheet: int | None = None,
    color: bool = False,
) -> RenderResult:
    """Build the print-ready PDF. With only_sheet (0-based), just that sheet is drawn.
    color=True keeps colour (colour printers, saving and exporting); False makes rasters grey."""
    src = Source(path, kind, color)
    try:
        indices = parse_pages(s.pages, src.page_count)
        c = s.crop
        rot = s.rotate

        def content_size(i: int) -> tuple[float, float]:
            w, h = src.size(i)
            w *= 1 - c.left - c.right
            h *= 1 - c.top - c.bottom
            return (h, w) if rot in (90, 270) else (w, h)

        def aspect(i: int) -> float:
            w, h = content_size(i)
            return w / h if h else 1.0

        layout = sheet_layout(s, aspect(indices[0]))
        per = len(layout.cells)
        # One page per sheet with auto orientation: each sheet turns to suit its own page,
        # so a merged mix of portrait and landscape pages all come out the right way up.
        per_sheet = s.orientation == "auto" and per == 1
        sheets = math.ceil(len(indices) / per)
        out = fitz.open()
        sheet_range = range(sheets) if only_sheet is None else [min(max(only_sheet, 0), sheets - 1)]
        raster = s.needs_raster or src.kind == "image"
        for si in sheet_range:
            if per_sheet:
                layout = sheet_layout(s, aspect(indices[si]))
            page = out.new_page(width=layout.width, height=layout.height)
            for j, cell in enumerate(layout.cells):
                k = si * per + j
                if k >= len(indices):
                    break
                i = indices[k]
                cw, ch = content_size(i)
                vis, dest = place(cw, ch, cell, s.fit)
                if raster:
                    _draw_raster(page, dest, src.raster(i, dpi), s, vis)
                else:
                    _draw_vector(page, dest, src, i, s, vis)
        data = out.tobytes(deflate=True, garbage=3)
        out.close()
        return RenderResult(pdf=data, sheets=sheets, pages=len(indices))
    finally:
        src.close()


def _draw_vector(page, dest, src: Source, i: int, s: PrintSettings, vis) -> None:
    r = src.doc[i].rect
    c = s.crop
    u0, v0, u1, v1 = unrotate_box(vis, s.rotate)
    cx0, cy0 = r.x0 + r.width * c.left, r.y0 + r.height * c.top
    cw, ch = r.width * (1 - c.left - c.right), r.height * (1 - c.top - c.bottom)
    clip = fitz.Rect(cx0 + cw * u0, cy0 + ch * v0, cx0 + cw * u1, cy0 + ch * v1)
    # show_pdf_page rotates counter-clockwise for positive angles; we use clockwise.
    page.show_pdf_page(dest, src.doc, i, clip=clip, rotate=(-s.rotate) % 360, keep_proportion=True)


_ROT = {90: Image.Transpose.ROTATE_270, 180: Image.Transpose.ROTATE_180, 270: Image.Transpose.ROTATE_90}


def _draw_raster(page, dest, img: Image.Image, s: PrintSettings, vis) -> None:
    c = s.crop
    if not c.is_empty:
        W, H = img.size
        img = img.crop((round(W * c.left), round(H * c.top), round(W * (1 - c.right)), round(H * (1 - c.bottom))))
    if s.rotate:
        img = img.transpose(_ROT[s.rotate])
    if vis != (0.0, 0.0, 1.0, 1.0):
        W, H = img.size
        img = img.crop((round(W * vis[0]), round(H * vis[1]), round(W * vis[2]), round(H * vis[3])))
    # Never send more pixels than ~400 dpi at the destination size.
    max_w = max(16, int(dest.width / 72 * 400))
    if img.width > max_w:
        img = img.resize((max_w, max(1, round(img.height * max_w / img.width))), Image.LANCZOS)
    img = apply_effects(img, s)
    buf = io.BytesIO()
    if s.filter in ("bw", "document"):
        img.save(buf, format="PNG", optimize=False)
    else:
        img.save(buf, format="JPEG", quality=92)
    page.insert_image(dest, stream=buf.getvalue(), keep_proportion=False)


def render_page_png(path: str, kind: str, page_index: int, width: int) -> bytes:
    """The original page (no edits) as PNG, for thumbnails and the crop editor."""
    width = max(32, min(width, 2400))
    if kind == "image":
        img = load_image(path, color=True)
        if img.width > width:
            img = img.resize((width, max(1, round(img.height * width / img.width))), Image.LANCZOS)
        buf = io.BytesIO()
        img.save(buf, format="PNG")
        return buf.getvalue()
    src = Source(path, kind)
    try:
        page = src.doc[min(max(page_index, 0), src.page_count - 1)]
        zoom = width / page.rect.width
        pix = page.get_pixmap(matrix=fitz.Matrix(zoom, zoom), colorspace=fitz.csRGB, alpha=False)
        return pix.tobytes("png")
    finally:
        src.close()


def pdf_page_png(pdf: bytes, index: int, width: int, gray: bool = False) -> bytes:
    doc = fitz.open(stream=pdf, filetype="pdf")
    try:
        page = doc[min(max(index, 0), doc.page_count - 1)]
        zoom = max(32, min(width, 4000)) / page.rect.width
        cs = fitz.csGRAY if gray else fitz.csRGB
        return page.get_pixmap(matrix=fitz.Matrix(zoom, zoom), colorspace=cs, alpha=False).tobytes("png")
    finally:
        doc.close()


def pdf_page_count(pdf: bytes) -> int:
    doc = fitz.open(stream=pdf, filetype="pdf")
    try:
        return doc.page_count
    finally:
        doc.close()


# ---------------------------------------------------------------- inputs


def probe(path: str) -> dict:
    """Detect kind and basic geometry of an uploaded file."""
    with open(path, "rb") as fh:
        head = fh.read(8)
    if head.startswith(b"%PDF"):
        try:
            doc = fitz.open(path)
        except Exception as exc:
            raise RenderError(f"Could not open PDF: {exc}") from exc
        try:
            if doc.needs_pass:
                raise RenderError("This PDF is password protected.")
            if doc.page_count == 0:
                raise RenderError("This PDF has no pages.")
            r = doc[0].rect
            return {"kind": "pdf", "mime": "application/pdf", "page_count": doc.page_count,
                    "width": r.width, "height": r.height}
        finally:
            doc.close()
    img = load_image(path)
    return {"kind": "image", "mime": "image/" + (Image.open(path).format or "jpeg").lower(),
            "page_count": 1, "width": float(img.width), "height": float(img.height)}


def _add_image_page(out: fitz.Document, path: str) -> None:
    img = load_image(path, color=True)
    dpi = image_dpi(img)
    page = out.new_page(width=img.width * 72 / dpi, height=img.height * 72 / dpi)
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=92)
    page.insert_image(page.rect, stream=buf.getvalue())


def images_to_pdf(paths: list[str]) -> bytes:
    """Combine several photos into one PDF, one photo per page (page = photo size), in colour."""
    return merge_files([(p, "image") for p in paths])


def merge_files(items: list[tuple[str, str]]) -> bytes:
    """Join PDFs and images, in order, into one PDF. PDF pages are copied as they are
    (vector, colour); each image becomes a page of its own size."""
    if not items:
        raise RenderError("Nothing to merge")
    out = fitz.open()
    try:
        for path, kind in items:
            if kind == "image":
                _add_image_page(out, path)
                continue
            try:
                doc = fitz.open(path)
            except Exception as exc:
                raise RenderError(f"Could not open PDF: {exc}") from exc
            try:
                if doc.needs_pass:
                    raise RenderError("A PDF in the list is password protected.")
                out.insert_pdf(doc)
            finally:
                doc.close()
        return out.tobytes(deflate=True, garbage=3)
    finally:
        out.close()


def text_to_pdf(title: str, text: str, font_size: float = 11, paper: str = "A4") -> bytes:
    """Plain text / light Markdown (# headings, - bullets) to a paginated PDF."""
    font_size = max(6.0, min(float(font_size), 36.0))
    pw, ph = PAPER_PT.get(paper, PAPER_PT["A4"])
    margin = 20 * MM
    width = pw - 2 * margin
    out = fitz.open()
    page = None
    y = 0.0

    def new_page():
        nonlocal page, y
        page = out.new_page(width=pw, height=ph)
        y = margin

    def emit(line: str, font: str, size: float, indent: float = 0.0):
        nonlocal y
        lh = size * 1.35
        if page is None or y + lh > ph - margin:
            new_page()
        page.insert_text((margin + indent, y + size), line, fontname=font, fontsize=size)
        y += lh

    def wrap(par: str, font: str, size: float, avail: float) -> list[str]:
        words, lines, cur = par.split(" "), [], ""
        for w in words:
            cand = w if not cur else cur + " " + w
            if fitz.get_text_length(cand, fontname=font, fontsize=size) <= avail:
                cur = cand
                continue
            if cur:
                lines.append(cur)
            # Break words longer than the line.
            while fitz.get_text_length(w, fontname=font, fontsize=size) > avail and len(w) > 1:
                cut = max(1, int(len(w) * avail / fitz.get_text_length(w, fontname=font, fontsize=size)))
                lines.append(w[:cut])
                w = w[cut:]
            cur = w
        lines.append(cur)
        return lines

    if title.strip():
        for ln in wrap(title.strip(), "hebo", font_size * 1.6, width):
            emit(ln, "hebo", font_size * 1.6)
        y += font_size * 0.6
    for raw in text.replace("\r\n", "\n").replace("\t", "    ").split("\n"):
        m = re.match(r"^(#{1,3})\s+(.*)$", raw)
        if m:
            size = font_size * {1: 1.45, 2: 1.25, 3: 1.1}[len(m.group(1))]
            y += size * 0.4
            for ln in wrap(m.group(2), "hebo", size, width):
                emit(ln, "hebo", size)
            continue
        b = re.match(r"^(\s*)([-*]|\d+[.)])\s+(.*)$", raw)
        if b:
            indent = 12 + len(b.group(1)) * 4
            bullet = "•" if b.group(2) in "-*" else b.group(2)
            lines = wrap(b.group(3), "helv", font_size, width - indent - 12)
            for n, ln in enumerate(lines):
                if n == 0:
                    emit((bullet + "  " if bullet == "•" else bullet + " ") + ln, "helv", font_size, indent - 12)
                else:
                    emit(ln, "helv", font_size, indent)
            continue
        if not raw.strip():
            y += font_size * 0.8
            continue
        for ln in wrap(raw.rstrip(), "helv", font_size, width):
            emit(ln, "helv", font_size)
    if out.page_count == 0:
        new_page()
    data = out.tobytes(deflate=True)
    out.close()
    return data


def summarize_settings(s: PrintSettings) -> str:
    parts = [s.paper]
    if s.copies > 1:
        parts.append(f"{s.copies} copies")
    if s.pages:
        parts.append(f"pages {s.pages}")
    if s.nup > 1:
        parts.append(f"{s.nup}-up")
    if s.filter != "none":
        parts.append(s.filter)
    if s.manual_duplex:
        parts.append("two-sided")
    if s.toner_save:
        parts.append("draft")
    return ", ".join(parts)


__all__ = [
    "PrintSettings", "Crop", "RenderError", "render", "render_page_png", "pdf_page_png",
    "probe", "images_to_pdf", "text_to_pdf", "parse_pages", "summarize_settings", "textwrap",
]
