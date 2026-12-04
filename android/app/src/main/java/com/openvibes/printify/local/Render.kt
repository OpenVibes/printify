package com.openvibes.printify.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import com.openvibes.printify.PrintSettings
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// On-phone rendering for printing without a server: a port of the server's render.py (and the web
// app's render.js). Same page ranges, crop, rotation, layout, pages per sheet and filters.

class RenderError(message: String) : Exception(message)

private const val MM = 72f / 25.4f
val PAPER_PT: Map<String, Pair<Float, Float>> = mapOf(
    "A4" to (210 * MM to 297 * MM), "A5" to (148 * MM to 210 * MM), "B5" to (176 * MM to 250 * MM),
    "Letter" to (612f to 792f), "Legal" to (612f to 1008f),
)
/** Photos are placed as if scanned at 300 dpi, like the server. */
const val IMAGE_DPI = 300f
/** Never draw a page bigger than this many pixels (memory). */
private const val MAX_PIXELS = 12_000_000f

fun parsePages(spec: String, n: Int): List<Int> {
    if (spec.isBlank()) return (0 until n).toList()
    val out = mutableListOf<Int>()
    val re = Regex("^(\\d*)-(\\d*)$|^(\\d+)$")
    for (part in spec.replace(Regex("\\s"), "").split(',')) {
        if (part.isEmpty()) continue
        val m = re.find(part)
        if (m == null || part == "-") throw RenderError("'$part' is not a page range (use e.g. 1-3,5)")
        val (a, b) = if (m.groupValues[3].isNotEmpty()) m.groupValues[3].toInt().let { it to it }
        else (m.groupValues[1].toIntOrNull() ?: 1) to (m.groupValues[2].toIntOrNull() ?: n)
        if (a < 1 || b > n || a > b) throw RenderError("Pages '$part' are outside 1-$n")
        for (i in a - 1 until b) out.add(i)
    }
    if (out.isEmpty()) throw RenderError("No pages selected")
    return out
}

fun isPdfFile(f: File): Boolean = f.inputStream().use { input ->
    val head = ByteArray(1024)
    val n = input.read(head).coerceAtLeast(0)
    (0 until n - 4).any { head[it] == '%'.code.toByte() && head[it + 1] == 'P'.code.toByte() && head[it + 2] == 'D'.code.toByte() && head[it + 3] == 'F'.code.toByte() }
}

/** A PDF or photo on disk, opened for drawing. Not thread-safe: use it from one coroutine at a time. */
class Source private constructor(val file: File, val isPdf: Boolean) : AutoCloseable {
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var image: Bitmap? = null
    private var sizes: Array<Pair<Float, Float>?> = emptyArray()
    private val rasters = LinkedHashMap<String, Bitmap>()
    var pageCount = 1
        private set

    companion object {
        fun open(file: File): Source {
            val s = Source(file, isPdfFile(file))
            if (s.isPdf) {
                try {
                    s.pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    s.renderer = PdfRenderer(s.pfd!!)
                } catch (e: SecurityException) {
                    s.close(); throw RenderError("This PDF is password protected.")
                } catch (e: Exception) {
                    s.close(); throw RenderError("Couldn't open this PDF.")
                }
                s.pageCount = s.renderer!!.pageCount
                if (s.pageCount == 0) { s.close(); throw RenderError("This PDF has no pages.") }
                s.sizes = arrayOfNulls(s.pageCount)
            } else {
                val (w, h) = imageSize(file) ?: throw RenderError("Couldn't read this image.")
                s.sizes = arrayOf(w * 72 / IMAGE_DPI to h * 72 / IMAGE_DPI)
            }
            return s
        }

        /** Displayed pixel size of a photo (EXIF rotation applied), without decoding it. */
        fun imageSize(file: File): Pair<Int, Int>? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            return if (exifRotation(file) % 180 == 90) o.outHeight to o.outWidth else o.outWidth to o.outHeight
        }

        fun exifRotation(file: File): Int = try {
            when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
                else -> 0
            }
        } catch (_: Exception) { 0 }
    }

    /** Displayed size of page i in points. */
    fun size(i: Int): Pair<Float, Float> {
        sizes[i]?.let { return it }
        val r = renderer!!
        val sz = r.openPage(i).use { it.width.toFloat() to it.height.toFloat() }
        sizes[i] = sz
        return sz
    }

    /** Page i as a bitmap at about `dpi`, white background. Photos come at their own size (capped). */
    fun raster(i: Int, dpi: Float): Bitmap {
        if (!isPdf) return image ?: decodeImage().also { image = it }
        val (w, h) = size(i)
        val capped = min(dpi, sqrt(MAX_PIXELS / max((w / 72) * (h / 72), 0.01f))).coerceAtLeast(36f)
        val key = "$i@${capped.roundToInt()}"
        rasters[key]?.let { return it }
        val k = capped / 72
        val bw = max(1, (w * k).roundToInt())
        val bh = max(1, (h * k).roundToInt())
        val bmp = try { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) } catch (e: OutOfMemoryError) {
            throw RenderError("Not enough memory to draw this page.")
        }
        bmp.eraseColor(Color.WHITE)
        renderer!!.openPage(i).use { p ->
            p.render(bmp, null, Matrix().apply { setScale(bw / p.width.toFloat(), bh / p.height.toFloat()) }, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
        }
        rasters[key] = bmp
        while (rasters.size > 2) rasters.remove(rasters.keys.first())
        return bmp
    }

    private fun decodeImage(): Bitmap {
        val (w, h) = imageSize(file) ?: throw RenderError("Couldn't read this image.")
        var sample = 1
        while ((w.toLong() / sample) * (h.toLong() / sample) > MAX_PIXELS) sample *= 2
        val raw = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw RenderError("Couldn't read this image.")
        val rot = exifRotation(file)
        val out = if (rot == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
        // Transparent photos print on white paper.
        if (!out.hasAlpha()) return out
        val flat = Bitmap.createBitmap(out.width, out.height, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(out, 0f, 0f, null) }
        return flat
    }

    override fun close() {
        rasters.clear()
        image = null
        try { renderer?.close() } catch (_: Exception) {}
        try { pfd?.close() } catch (_: Exception) {}
        renderer = null; pfd = null
    }
}

// ------------------------------------------------------------------ layout (same numbers as the server)

data class Box(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val w get() = x1 - x0
    val h get() = y1 - y0
}
class SheetLayout(val width: Float, val height: Float, val cells: List<Box>)

fun sheetLayout(s: PrintSettings, firstAspect: Float): SheetLayout {
    var (pw, ph) = PAPER_PT[s.paper] ?: PAPER_PT.getValue("A4")
    val landscape = if (s.orientation == "auto") (if (s.nup == 2) firstAspect < 1 else firstAspect > 1.02f)
    else s.orientation == "landscape"
    if (landscape) { val t = pw; pw = ph; ph = t }
    val m = s.marginMm * MM
    val area = Box(m, m, pw - m, ph - m)
    val gap = max(6f, m / 2)
    val cells = when (s.nup) {
        1 -> listOf(area)
        2 -> if (pw > ph) {
            val w = (area.w - gap) / 2
            listOf(Box(area.x0, area.y0, area.x0 + w, area.y1), Box(area.x1 - w, area.y0, area.x1, area.y1))
        } else {
            val h = (area.h - gap) / 2
            listOf(Box(area.x0, area.y0, area.x1, area.y0 + h), Box(area.x0, area.y1 - h, area.x1, area.y1))
        }
        else -> {
            val w = (area.w - gap) / 2
            val h = (area.h - gap) / 2
            listOf(Box(area.x0, area.y0, area.x0 + w, area.y0 + h), Box(area.x1 - w, area.y0, area.x1, area.y0 + h),
                Box(area.x0, area.y1 - h, area.x0 + w, area.y1), Box(area.x1 - w, area.y1 - h, area.x1, area.y1))
        }
    }
    return SheetLayout(pw, ph, cells)
}

/** Where content of size cw x ch goes in a cell, and which part of it (0..1) is visible. */
private fun place(cw: Float, ch: Float, cell: Box, fit: String): Pair<FloatArray, Box> {
    val W = cell.w
    val H = cell.h
    return when (fit) {
        "fit" -> {
            val sc = min(W / cw, H / ch)
            val w = cw * sc
            val h = ch * sc
            val x0 = cell.x0 + (W - w) / 2
            val y0 = cell.y0 + (H - h) / 2
            floatArrayOf(0f, 0f, 1f, 1f) to Box(x0, y0, x0 + w, y0 + h)
        }
        "fill" -> {
            val sc = max(W / cw, H / ch)
            val fw = min(1f, W / (cw * sc))
            val fh = min(1f, H / (ch * sc))
            floatArrayOf((1 - fw) / 2, (1 - fh) / 2, (1 + fw) / 2, (1 + fh) / 2) to cell
        }
        else -> {
            val fw = min(1f, W / cw)
            val fh = min(1f, H / ch)
            val w = cw * fw
            val h = ch * fh
            val x0 = cell.x0 + (W - w) / 2
            val y0 = cell.y0 + (H - h) / 2
            floatArrayOf((1 - fw) / 2, (1 - fh) / 2, (1 + fw) / 2, (1 + fh) / 2) to Box(x0, y0, x0 + w, y0 + h)
        }
    }
}

private fun unrotateBox(v: FloatArray, rot: Int): FloatArray {
    val (a0, b0, a1, b1) = v.toList()
    return when (rot) {
        90 -> floatArrayOf(b0, 1 - a1, b1, 1 - a0)
        180 -> floatArrayOf(1 - a1, 1 - b1, 1 - a0, 1 - b0)
        270 -> floatArrayOf(1 - b1, a0, 1 - b0, a1)
        else -> v
    }
}

fun needsEffects(s: PrintSettings) = s.brightness != 0 || s.contrast != 0 || s.filter != "none" || s.invert || s.sharpen

/** How many sheets, and the layout of each, for these settings. */
class Plan(val src: Source, val s: PrintSettings) {
    val indices = parsePages(s.pages, src.pageCount)
    private val first = sheetLayout(s, aspect(indices[0]))
    val per = first.cells.size
    private val perSheet = s.orientation == "auto" && per == 1
    val sheets = ceil(indices.size / per.toFloat()).toInt()

    fun contentSize(i: Int): Pair<Float, Float> {
        val c = s.crop
        val (w0, h0) = src.size(i)
        val w = w0 * (1 - c.left - c.right)
        val h = h0 * (1 - c.top - c.bottom)
        return if (s.rotate == 90 || s.rotate == 270) h to w else w to h
    }
    private fun aspect(i: Int): Float = contentSize(i).let { (w, h) -> if (h > 0) w / h else 1f }
    fun layout(si: Int): SheetLayout = if (perSheet) sheetLayout(s, aspect(indices[si])) else first
}

class Sheet(val bitmap: Bitmap, val sheets: Int, val widthPt: Float, val heightPt: Float)

/** Draws sheet `si` (0-based) at `dpi`. color=false makes it grey, as a black-and-white printer would. */
fun renderSheet(src: Source, s: PrintSettings, si0: Int, dpi: Float, color: Boolean, plan: Plan = Plan(src, s)): Sheet {
    val si = si0.coerceIn(0, plan.sheets - 1)
    val layout = plan.layout(si)
    val k = dpi / 72
    val out = try {
        Bitmap.createBitmap(max(1, (layout.width * k).roundToInt()), max(1, (layout.height * k).roundToInt()), Bitmap.Config.ARGB_8888)
    } catch (e: OutOfMemoryError) { throw RenderError("Not enough memory to draw this sheet.") }
    out.eraseColor(Color.WHITE)
    val canvas = Canvas(out)
    for ((j, cellBox) in layout.cells.withIndex()) {
        val n = si * plan.per + j
        if (n >= plan.indices.size) break
        val i = plan.indices[n]
        val (cw, ch) = plan.contentSize(i)
        val (vis, dest) = place(cw, ch, cellBox, s.fit)
        val dx = (dest.x0 * k).roundToInt()
        val dy = (dest.y0 * k).roundToInt()
        val dw = max(1, (dest.x1 * k).roundToInt() - dx)
        val dh = max(1, (dest.y1 * k).roundToInt() - dy)
        // Enough source pixels for the destination, never more than ~400 dpi there.
        val scale = dest.w / (cw * (vis[2] - vis[0]))
        val img = src.raster(i, min(400f, dpi * max(scale, 0.1f) * 1.1f))
        val cell = drawCell(img, s, vis, dw, dh)
        if (needsEffects(s) || !color) applyEffects(cell, s, color)
        canvas.drawBitmap(cell, dx.toFloat(), dy.toFloat(), null)
        cell.recycle()
    }
    return Sheet(out, plan.sheets, layout.width, layout.height)
}

private val SMOOTH = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

/** Crop, rotate (clockwise) and cut the visible part of `img` into a dw x dh bitmap. */
private fun drawCell(img: Bitmap, s: PrintSettings, vis: FloatArray, dw: Int, dh: Int): Bitmap {
    val W = img.width.toFloat()
    val H = img.height.toFloat()
    val c = s.crop
    val rot = s.rotate
    val cx = W * c.left
    val cy = H * c.top
    val cw = W * (1 - c.left - c.right)
    val ch = H * (1 - c.top - c.bottom)
    val u = unrotateBox(vis, rot)
    val sx = cx + cw * u[0]
    val sy = cy + ch * u[1]
    val sw = max(1f, cw * (u[2] - u[0]))
    val sh = max(1f, ch * (u[3] - u[1]))
    val out = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
    out.eraseColor(Color.WHITE)
    val cv = Canvas(out)
    cv.translate(dw / 2f, dh / 2f)
    cv.rotate(rot.toFloat())
    val (tw, th) = if (rot == 90 || rot == 270) dh.toFloat() to dw.toFloat() else dw.toFloat() to dh.toFloat()
    val srcRect = Rect(sx.toInt(), sy.toInt(), min(W.toInt(), (sx + sw).roundToInt()).coerceAtLeast(sx.toInt() + 1),
        min(H.toInt(), (sy + sh).roundToInt()).coerceAtLeast(sy.toInt() + 1))
    cv.drawBitmap(img, srcRect, RectF(-tw / 2, -th / 2, tw / 2, th / 2), SMOOTH)
    return out
}

// ------------------------------------------------------------------ effects (Pillow's maths)

private fun clamp(v: Float): Float = if (v < 0) 0f else if (v > 255) 255f else Math.round(v).toFloat()

/** Apply the filters to `bmp` in place. Colour images are worked one channel at a time to save memory. */
fun applyEffects(bmp: Bitmap, s: PrintSettings, color: Boolean) {
    val w = bmp.width
    val h = bmp.height
    val n = w * h
    val px = IntArray(n)
    bmp.getPixels(px, 0, w, 0, 0, w, h)
    val gray = !color || s.filter == "document" || s.filter == "bw"
    if (gray) {
        var a = FloatArray(n) { p -> val c = px[p]; Math.round((((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000f).toFloat() }
        if (s.filter == "document") a = flattenDocument(a, w, h)
        brighten(a, s)
        if (s.contrast != 0) contrast(a, s, mean(a))
        a = sharpen(a, w, h, s)
        if (s.filter == "bw") { val t = s.threshold; for (p in 0 until n) a[p] = if (a[p] >= t) 255f else 0f }
        if (s.invert) for (p in 0 until n) a[p] = 255 - a[p]
        for (p in 0 until n) { val v = clamp(a[p]).toInt(); px[p] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
    } else {
        val shifts = intArrayOf(16, 8, 0)
        // Pass 1: photo autocontrast and brightness, per channel.
        for (sh in shifts) {
            val a = channel(px, sh)
            if (s.filter == "photo") autocontrast(a, 0.5f)
            brighten(a, s)
            put(px, sh, a)
        }
        // Contrast blends with the mean grey of the whole picture, as Pillow does.
        val m = if (s.contrast != 0) {
            var sum = 0.0
            for (c in px) sum += (((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000.0
            floor(sum / n + 0.5).toFloat()
        } else 0f
        for (sh in shifts) {
            var a = channel(px, sh)
            if (s.contrast != 0) contrast(a, s, m)
            a = sharpen(a, w, h, s)
            if (s.invert) for (p in 0 until n) a[p] = 255 - a[p]
            put(px, sh, a)
        }
    }
    bmp.setPixels(px, 0, w, 0, 0, w, h)
}

private fun channel(px: IntArray, shift: Int) = FloatArray(px.size) { ((px[it] shr shift) and 255).toFloat() }
private fun put(px: IntArray, shift: Int, a: FloatArray) {
    val mask = (255 shl shift).inv()
    for (p in px.indices) px[p] = (px[p] and mask) or (clamp(a[p]).toInt() shl shift) or (0xFF shl 24)
}
private fun mean(a: FloatArray): Float { var s = 0.0; for (v in a) s += v; return floor(s / a.size + 0.5).toFloat() }
private fun brighten(a: FloatArray, s: PrintSettings) {
    if (s.brightness == 0) return
    val f = 1 + s.brightness / 100f * 0.8f
    for (p in a.indices) a[p] = clamp(a[p] * f)
}
private fun contrast(a: FloatArray, s: PrintSettings, mean: Float) {
    val f = max(0f, 1 + s.contrast / 100f)
    for (p in a.indices) a[p] = clamp(mean + (a[p] - mean) * f)
}
private fun sharpen(a: FloatArray, w: Int, h: Int, s: PrintSettings): FloatArray {
    if (!s.sharpen && s.filter != "photo") return a
    val pct = if (s.sharpen) 110 else 60
    val b = gaussian(a, w, h, 2f)
    for (p in a.indices) {
        val d = a[p] - b[p]
        if (abs(d) >= 3) a[p] = clamp(a[p] + d * pct / 100)
    }
    return a
}

private fun autocontrast(a: FloatArray, cutoffPct: Float): FloatArray {
    val n = a.size
    val hist = IntArray(256)
    for (v in a) hist[clamp(v).toInt()]++
    val cut = floor(n * cutoffPct / 100).toLong()
    var lo = 0
    var acc = 0L
    while (lo < 256) { acc += hist[lo]; if (acc > cut) break; lo++ }
    var hi = 255
    acc = 0
    while (hi >= 0) { acc += hist[hi]; if (acc > cut) break; hi-- }
    if (hi <= lo) return a
    val sc = 255f / (hi - lo)
    val off = -lo * sc
    for (p in a.indices) a[p] = clamp(a[p] * sc + off)
    return a
}

/** Scanned-paper look: divide by the paper's own brightness, then push white and ink apart. */
private fun flattenDocument(L: FloatArray, w: Int, h: Int): FloatArray {
    val sw = max(64, w / 8)
    val sh = max(1, h * sw / w)
    var small = resizeArea(L, w, h, sw, sh)
    small = maxFilter(small, sw, sh, 4)
    small = gaussian(small, sw, sh, sw / 40f)
    val bg = resizeBilinear(small, sw, sh, w, h)
    for (p in L.indices) {
        var v = min(255f, max(0f, L[p] / max(bg[p], 1f) * 255))
        v = min(255f, max(0f, (v - 40) * (255f / 195f)))
        bg[p] = floor(v)
    }
    return autocontrast(bg, 0.2f)
}

private fun resizeArea(a: FloatArray, w: Int, h: Int, nw: Int, nh: Int): FloatArray {
    val out = FloatArray(nw * nh)
    val fx = w.toFloat() / nw
    val fy = h.toFloat() / nh
    for (y in 0 until nh) {
        val y0 = floor(y * fy).toInt()
        val y1 = max(y0 + 1, floor((y + 1) * fy).toInt())
        for (x in 0 until nw) {
            val x0 = floor(x * fx).toInt()
            val x1 = max(x0 + 1, floor((x + 1) * fx).toInt())
            var s = 0f
            var c = 0
            var yy = y0
            while (yy < y1 && yy < h) {
                var xx = x0
                while (xx < x1 && xx < w) { s += a[yy * w + xx]; c++; xx++ }
                yy++
            }
            out[y * nw + x] = if (c > 0) s / c else 0f
        }
    }
    return out
}

private fun resizeBilinear(a: FloatArray, w: Int, h: Int, nw: Int, nh: Int): FloatArray {
    val out = FloatArray(nw * nh)
    val fx = w.toFloat() / nw
    val fy = h.toFloat() / nh
    for (y in 0 until nh) {
        val sy = min(h - 1f, max(0f, (y + 0.5f) * fy - 0.5f))
        val y0 = sy.toInt()
        val y1 = min(h - 1, y0 + 1)
        val ty = sy - y0
        for (x in 0 until nw) {
            val sx = min(w - 1f, max(0f, (x + 0.5f) * fx - 0.5f))
            val x0 = sx.toInt()
            val x1 = min(w - 1, x0 + 1)
            val tx = sx - x0
            val top = a[y0 * w + x0] * (1 - tx) + a[y0 * w + x1] * tx
            val bot = a[y1 * w + x0] * (1 - tx) + a[y1 * w + x1] * tx
            out[y * nw + x] = top * (1 - ty) + bot * ty
        }
    }
    return out
}

private fun maxFilter(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
    val tmp = FloatArray(a.size)
    val out = FloatArray(a.size)
    for (y in 0 until h) for (x in 0 until w) {
        var m = 0f
        for (k in max(0, x - r)..min(w - 1, x + r)) m = max(m, a[y * w + k])
        tmp[y * w + x] = m
    }
    for (y in 0 until h) for (x in 0 until w) {
        var m = 0f
        for (k in max(0, y - r)..min(h - 1, y + r)) m = max(m, tmp[k * w + x])
        out[y * w + x] = m
    }
    return out
}

/** Gaussian blur (sigma in pixels) as three box blurs. Returns a new array. */
private fun gaussian(a: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
    val src = a.copyOf()
    if (sigma < 0.3f) return src
    val tmp = FloatArray(a.size)
    for (b in boxesForGauss(sigma, 3)) {
        val r = (b - 1) / 2
        boxH(src, tmp, w, h, r)
        boxV(tmp, src, w, h, r)
    }
    return src
}

private fun boxesForGauss(sigma: Float, n: Int): List<Int> {
    val wIdeal = sqrt(12 * sigma * sigma / n + 1)
    var wl = floor(wIdeal).toInt()
    if (wl % 2 == 0) wl--
    val wu = wl + 2
    val m = Math.round((12 * sigma * sigma - n * wl * wl - 4 * n * wl - 3 * n) / (-4f * wl - 4))
    return List(n) { if (it < m) wl else wu }
}

private fun boxH(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
    val iarr = 1f / (r + r + 1)
    for (y in 0 until h) {
        val row = y * w
        var acc = 0f
        for (k in -r..r) acc += src[row + min(w - 1, max(0, k))]
        for (x in 0 until w) {
            dst[row + x] = acc * iarr
            acc += src[row + min(w - 1, x + r + 1)] - src[row + max(0, x - r)]
        }
    }
}

private fun boxV(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
    val iarr = 1f / (r + r + 1)
    for (x in 0 until w) {
        var acc = 0f
        for (k in -r..r) acc += src[min(h - 1, max(0, k)) * w + x]
        for (y in 0 until h) {
            dst[y * w + x] = acc * iarr
            acc += src[min(h - 1, y + r + 1) * w + x] - src[max(0, y - r) * w + x]
        }
    }
}

/** Original page i (no edits) `width` pixels wide, for thumbnails, the page strip and cropping. */
fun pagePicture(src: Source, i: Int, width: Int): Bitmap {
    val (w, _) = src.size(i)
    val img = src.raster(i, width / w * 72)
    val scale = width.toFloat() / img.width
    val outW = max(1, (img.width * scale).roundToInt())
    val outH = max(1, (img.height * scale).roundToInt())
    if (outW == img.width && outH == img.height) return img.copy(Bitmap.Config.ARGB_8888, false)
    return Bitmap.createScaledBitmap(img, outW, outH, true)
}
