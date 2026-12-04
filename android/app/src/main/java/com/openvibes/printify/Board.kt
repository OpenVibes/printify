package com.openvibes.printify

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Tool { Pen, Marker, Eraser, Line, Rect, Ellipse }

/**
 * One stroke on the board. Points are stored relative to the page WIDTH (x and y both divided
 * by width), so the same drawing renders at screen size and at 300 dpi for printing.
 */
class Stroke(val tool: Tool, val color: Int, val width: Float, val points: FloatArray) {
    val path: Path by lazy { buildPath(tool, points) }

    fun json(): JSONObject = JSONObject().put("t", tool.name).put("c", color).put("w", width.toDouble())
        .put("p", JSONArray().apply { points.forEach { put((it * 10000).toInt()) } })

    companion object {
        fun from(o: JSONObject): Stroke? = try {
            val arr = o.getJSONArray("p")
            Stroke(Tool.valueOf(o.getString("t")), o.getInt("c"), o.getDouble("w").toFloat(),
                FloatArray(arr.length()) { arr.getInt(it) / 10000f })
        } catch (_: Exception) { null }
    }
}

fun buildPath(tool: Tool, p: FloatArray): Path {
    val path = Path()
    if (p.size < 2) return path
    val x0 = p[0]; val y0 = p[1]
    val x1 = p[p.size - 2]; val y1 = p[p.size - 1]
    when (tool) {
        Tool.Line -> { path.moveTo(x0, y0); path.lineTo(x1, y1) }
        Tool.Rect -> path.addRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1), Path.Direction.CW)
        Tool.Ellipse -> path.addOval(RectF(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1)), Path.Direction.CW)
        else -> {
            path.moveTo(x0, y0)
            if (p.size == 2) { path.lineTo(x0 + 0.0001f, y0); return path } // a dot
            // Smooth: quadratic curves through the midpoints.
            var i = 2
            while (i < p.size - 2) {
                val cx = p[i]; val cy = p[i + 1]
                val mx = (cx + p[i + 2]) / 2; val my = (cy + p[i + 3]) / 2
                path.quadTo(cx, cy, mx, my)
                i += 2
            }
            path.lineTo(x1, y1)
        }
    }
    return path
}

class BoardState(private val file: File) {
    val strokes = mutableStateListOf<Stroke>()
    private val undone = ArrayList<Stroke>()
    var landscape by mutableStateOf(false)
    var background by mutableStateOf("blank") // blank | lines | grid | dots
    var canRedo by mutableStateOf(false)
        private set

    // The stroke being drawn right now; `tick` makes the canvas redraw as it grows.
    var live: Stroke? = null
        private set
    private val livePoints = ArrayList<Float>()
    var tick by mutableIntStateOf(0)
        private set

    /** Height / width of the page. */
    val aspect get() = if (landscape) 210f / 297f else 297f / 210f

    init { load() }

    fun begin(tool: Tool, color: Int, width: Float, x: Float, y: Float) {
        livePoints.clear(); livePoints.add(x); livePoints.add(y)
        live = Stroke(tool, color, width, livePoints.toFloatArray())
        tick++
    }

    fun extend(x: Float, y: Float) {
        val cur = live ?: return
        val shape = cur.tool == Tool.Line || cur.tool == Tool.Rect || cur.tool == Tool.Ellipse
        if (shape) {
            if (livePoints.size > 2) { livePoints[2] = x; livePoints[3] = y } else { livePoints.add(x); livePoints.add(y) }
        } else {
            val lx = livePoints[livePoints.size - 2]; val ly = livePoints[livePoints.size - 1]
            if ((x - lx) * (x - lx) + (y - ly) * (y - ly) < 0.0000015f) return // ignore jitter
            livePoints.add(x); livePoints.add(y)
        }
        live = Stroke(cur.tool, cur.color, cur.width, livePoints.toFloatArray())
        tick++
    }

    fun end() {
        live?.let { strokes.add(it); undone.clear(); canRedo = false; save() }
        live = null
        tick++
    }

    fun cancel() { live = null; tick++ }

    fun undo() {
        if (strokes.isEmpty()) return
        undone.add(strokes.removeAt(strokes.lastIndex)); canRedo = true; save()
    }

    fun redo() {
        if (undone.isEmpty()) return
        strokes.add(undone.removeAt(undone.lastIndex)); canRedo = undone.isNotEmpty(); save()
    }

    fun clear() { strokes.clear(); undone.clear(); canRedo = false; save() }

    fun setPage(landscape: Boolean) { this.landscape = landscape; save() }
    fun setBg(bg: String) { background = bg; save() }

    private fun save() {
        val o = JSONObject().put("landscape", landscape).put("background", background)
            .put("strokes", JSONArray().apply { strokes.forEach { put(it.json()) } })
        Thread { try { file.writeText(o.toString()) } catch (_: Exception) {} }.start()
    }

    private fun load() {
        try {
            if (!file.exists()) return
            val o = JSONObject(file.readText())
            landscape = o.optBoolean("landscape")
            background = o.optString("background", "blank")
            val arr = o.optJSONArray("strokes") ?: return
            for (i in 0 until arr.length()) Stroke.from(arr.getJSONObject(i))?.let { strokes.add(it) }
        } catch (_: Exception) {}
    }

    /** Render at print resolution (A4 at 300 dpi) as a PNG file. */
    fun exportPng(out: File): File {
        val w = if (landscape) 3508 else 2480
        val h = (w * aspect).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(android.graphics.Color.WHITE)
        drawBoard(c, w.toFloat(), this, includeLive = false)
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return out
    }
}

private val templatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFBDBDBD.toInt(); style = Paint.Style.STROKE }
private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFA8A8A8.toInt(); style = Paint.Style.FILL }
private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
}
private val clearMode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)

/** Draws the page template and all strokes onto a canvas `w` pixels wide. Shared by screen and export. */
fun drawBoard(c: Canvas, w: Float, b: BoardState, includeLive: Boolean = true) {
    val h = w * b.aspect
    // Paper templates, in mm of an A4 page (210 mm across portrait, 297 landscape).
    val mm = w / (if (b.landscape) 297f else 210f)
    templatePaint.strokeWidth = maxOf(1f, 0.25f * mm)
    when (b.background) {
        "lines" -> {
            var y = 25 * mm
            while (y < h - 10 * mm) { c.drawLine(12 * mm, y, w - 12 * mm, y, templatePaint); y += 8 * mm }
        }
        "grid" -> {
            var x = 5 * mm
            while (x < w) { c.drawLine(x, 0f, x, h, templatePaint); x += 5 * mm }
            var y = 5 * mm
            while (y < h) { c.drawLine(0f, y, w, y, templatePaint); y += 5 * mm }
        }
        "dots" -> {
            val r = maxOf(1.2f, 0.35f * mm)
            var y = 5 * mm
            while (y < h) { var x = 5 * mm; while (x < w) { c.drawCircle(x, y, r, dotPaint); x += 5 * mm }; y += 5 * mm }
        }
    }
    // Strokes go on their own layer so the eraser clears ink but not the template.
    val layer = c.saveLayer(0f, 0f, w, h, null)
    c.scale(w, w)
    val all = if (includeLive) b.strokes + listOfNotNull(b.live) else b.strokes.toList()
    for (s in all) {
        strokePaint.strokeWidth = s.width
        when (s.tool) {
            Tool.Eraser -> { strokePaint.xfermode = clearMode; strokePaint.color = 0xFF000000.toInt() }
            Tool.Marker -> { strokePaint.xfermode = null; strokePaint.color = (s.color and 0x00FFFFFF) or 0x66000000 }
            else -> { strokePaint.xfermode = null; strokePaint.color = s.color }
        }
        strokePaint.strokeCap = if (s.tool == Tool.Marker) Paint.Cap.SQUARE else Paint.Cap.ROUND
        c.drawPath(s.path, strokePaint)
    }
    strokePaint.xfermode = null
    c.restoreToCount(layer)
}
