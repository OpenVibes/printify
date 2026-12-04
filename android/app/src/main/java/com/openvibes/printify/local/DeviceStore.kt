package com.openvibes.printify.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import com.openvibes.printify.ApiException
import com.openvibes.printify.FileStore
import com.openvibes.printify.PFile
import com.openvibes.printify.PrintSettings
import com.openvibes.printify.Upload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The library kept on this phone, for printing without a server. Files live in the app's private storage;
 * pictures and exports are made here with the ported renderer. Answers the same paths as the server.
 */
class DeviceStore(ctx: Context, private val color: () -> Boolean) : FileStore {
    private val dir = File(ctx.filesDir, "library").apply { mkdirs() }
    private val thumbs = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
    private val index = File(dir, "index.json")
    private val lock = Mutex()
    private var cache: MutableList<PFile>? = null
    /** One open document at a time (PdfRenderer and big bitmaps are heavy). */
    private var open: Pair<String, Source>? = null

    // ------------------------------------------------------------ index

    private fun load(): MutableList<PFile> {
        cache?.let { return it }
        val list = try {
            val a = JSONArray(index.readText())
            (0 until a.length()).map { PFile.from(a.getJSONObject(it)) }.toMutableList()
        } catch (_: Exception) { mutableListOf() }
        cache = list
        return list
    }

    private fun persist(list: List<PFile>) {
        val a = JSONArray()
        list.forEach { f ->
            a.put(JSONObject().put("id", f.id).put("name", f.name).put("kind", f.kind).put("size", f.size)
                .put("page_count", f.pageCount).put("width", f.width.toDouble()).put("height", f.height.toDouble())
                .put("source", f.source).put("created_at", f.createdAt))
        }
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(index)
    }

    private fun blob(f: PFile) = File(dir, f.id + if (f.isPdf) ".pdf" else ".img")
    private fun blob(id: String) = File(dir, "$id.pdf").takeIf { it.exists() } ?: File(dir, "$id.img")

    private fun get(id: String): PFile = load().firstOrNull { it.id == id } ?: throw ApiException(404, "not_found", "That file is gone.")

    /** Wraps rendering errors as ApiException so the app reports them the same way as server errors. */
    private suspend fun <T> work(block: suspend () -> T): T = withContext(Dispatchers.Default) {
        lock.withLock {
            try {
                block()
            } catch (e: ApiException) {
                throw e
            } catch (e: RenderError) {
                throw ApiException(0, "render", e.message ?: "Couldn't draw this file.")
            } catch (e: OutOfMemoryError) {
                closeSource()
                throw ApiException(0, "memory", "Not enough memory for this. Try fewer pages or a smaller paper size.")
            } catch (e: IOException) {
                throw ApiException(0, "io", "Couldn't read or write the file: ${e.message ?: "storage error"}")
            }
        }
    }

    private fun source(id: String): Source {
        open?.let { (oid, s) -> if (oid == id) return s }
        closeSource()
        val s = Source.open(blob(id))
        open = id to s
        return s
    }

    private fun closeSource() { open?.second?.close(); open = null }

    /** Adds a file already written to `tmp` (moved into the library). */
    private fun add(tmp: File, name: String, source: String): PFile {
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val pdf = isPdfFile(tmp)
        val dest = File(dir, id + if (pdf) ".pdf" else ".img")
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
        val (pages, w, h) = try {
            Source.open(dest).use { s -> val (pw, ph) = s.size(0); Triple(s.pageCount, pw, ph) }
        } catch (e: Exception) {
            dest.delete(); throw e
        }
        val f = PFile(id, name, if (pdf) "pdf" else "image", dest.length(), pages, w.toDouble(), h.toDouble(), source,
            System.currentTimeMillis() / 1000.0)
        val list = load()
        list.add(0, f)
        persist(list)
        return f
    }

    private fun tmpFile(ext: String = ".tmp") = File(dir, "incoming-" + UUID.randomUUID() + ext)

    // ------------------------------------------------------------ FileStore

    override suspend fun files(q: String): List<PFile> = work {
        val list = load().filter { blob(it).exists() }
        if (q.isBlank()) list else list.filter { it.name.contains(q, ignoreCase = true) }
    }

    override suspend fun file(id: String): PFile = work { get(id) }

    override suspend fun deleteFile(id: String) = work {
        if (open?.first == id) closeSource()
        val list = load()
        list.removeAll { it.id == id }
        persist(list)
        File(dir, "$id.pdf").delete(); File(dir, "$id.img").delete()
        thumbs.listFiles { f -> f.name.startsWith(id) }?.forEach { it.delete() }
        Unit
    }

    override suspend fun renameFile(id: String, name: String): PFile = work {
        val list = load()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) throw ApiException(404, "not_found", "That file is gone.")
        val f = list[i].copy(name = name.trim().ifBlank { list[i].name }.take(200))
        list[i] = f
        persist(list)
        f
    }

    override suspend fun upload(items: List<Upload>, combine: Boolean, name: String, progress: (Float) -> Unit): List<PFile> = work {
        val total = items.sumOf { max(it.size, 1L) }.toFloat()
        var done = 0L
        val copied = items.map { u ->
            val t = tmpFile()
            try {
                u.open().use { input -> t.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress((done / total).coerceAtMost(0.99f))
                    }
                } }
            } catch (e: SecurityException) {
                t.delete(); throw ApiException(0, "no_access", "Printify wasn't allowed to read that file. Try sharing it again.")
            }
            u to t
        }
        try {
            if (combine && copied.size > 1) {
                val out = tmpFile(".pdf")
                writePictures(copied.map { it.second }, out)
                val stamp = java.text.SimpleDateFormat("d MMM HH.mm", java.util.Locale.getDefault()).format(java.util.Date())
                listOf(add(out, name.ifBlank { "${copied.size} photos $stamp" }.let { if (it.endsWith(".pdf", true)) it else "$it.pdf" }, "photos"))
            } else copied.map { (u, t) -> add(t, u.name, "upload") }
        } finally {
            copied.forEach { it.second.delete() }
            progress(1f)
        }
    }

    override suspend fun textDocument(title: String, text: String, fontSize: Float): PFile = work {
        val out = tmpFile(".pdf")
        writeText(title, text, fontSize, out)
        add(out, (title.trim().ifBlank { "Note" }).take(180) + ".pdf", "text")
    }

    override suspend fun merge(fileIds: List<String>, name: String): PFile = work {
        if (fileIds.isEmpty()) throw ApiException(400, "empty", "Nothing to merge.")
        val out = tmpFile(".pdf")
        try {
            ImagePdfWriter(out).use { w ->
                for (id in fileIds) {
                    get(id)
                    val src = source(id)
                    for (i in 0 until src.pageCount) {
                        val (pw, ph) = src.size(i)
                        val bmp = src.raster(i, if (src.isPdf) 300f else IMAGE_DPI)
                        w.addPage(bmp, pw, ph, lossless = false)
                    }
                    closeSource()
                }
            }
        } catch (e: Exception) { out.delete(); throw e }
        add(out, name.trim().ifBlank { "Merged" }.let { if (it.endsWith(".pdf", true)) it else "$it.pdf" }, "merge")
    }

    override suspend fun saveEdited(fileId: String, s: PrintSettings, name: String): PFile = work {
        get(fileId)
        val out = tmpFile(".pdf")
        try { exportPdf(fileId, s, out, color = true) } catch (e: Exception) { out.delete(); throw e }
        add(out, name.trim().ifBlank { "Edited" }.let { if (it.endsWith(".pdf", true)) it else "$it.pdf" }, "edited")
    }

    override suspend fun bitmap(path: String): Pair<Bitmap, Map<String, String>> = work {
        val (id, what, q) = parse(path)
        get(id)
        when (what) {
            "thumb.png" -> {
                val f = File(thumbs, "$id.png")
                BitmapFactory.decodeFile(f.path)?.let { return@work it to emptyMap() }
                val b = pagePicture(source(id), 0, 360)
                f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
                b to emptyMap()
            }
            "page.png" -> {
                val src = source(id)
                val page = (q["page"]?.toIntOrNull() ?: 1).coerceIn(1, src.pageCount) - 1
                pagePicture(src, page, (q["w"]?.toIntOrNull() ?: 600).coerceIn(32, 2400)) to emptyMap()
            }
            "preview.png" -> {
                val s = settings(q)
                val src = source(id)
                val plan = Plan(src, s)
                val si = (q["sheet"]?.toIntOrNull() ?: 1).coerceIn(1, plan.sheets) - 1
                val w = (q["w"]?.toIntOrNull() ?: 900).coerceIn(100, 2000)
                val dpi = w / plan.layout(si).width * 72
                val sheet = renderSheet(src, s, si, dpi, color(), plan)
                sheet.bitmap to mapOf("x-sheets" to plan.sheets.toString())
            }
            else -> throw ApiException(404, "not_found", "Unknown picture.")
        }
    }

    override suspend fun downloadTo(path: String, out: File, progress: (Float) -> Unit): Map<String, String> = work {
        val (id, what, q) = parse(path)
        val f = get(id)
        when (what) {
            "download" -> {
                blob(f).copyTo(out, overwrite = true)
                mapOf("content-type" to if (f.isPdf) "application/pdf" else guessImageMime(blob(f)))
            }
            "export.pdf" -> {
                exportPdf(id, settings(q), out, color = true) { i, n -> progress(i / n.toFloat()) }
                mapOf("content-type" to "application/pdf")
            }
            "export.png" -> {
                val s = settings(q)
                val src = source(id)
                val plan = Plan(src, s)
                val si = (q["sheet"]?.toIntOrNull() ?: 1).coerceIn(1, plan.sheets) - 1
                val dpi = (q["dpi"]?.toFloatOrNull() ?: 200f).coerceIn(72f, 300f)
                val sheet = renderSheet(src, s, si, dpi, color = true, plan = plan)
                out.outputStream().buffered().use { sheet.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                sheet.bitmap.recycle()
                mapOf("content-type" to "image/png", "x-sheets" to plan.sheets.toString())
            }
            else -> throw ApiException(404, "not_found", "Unknown export.")
        }
    }

    // ------------------------------------------------------------ printing and exports

    /** The edited document as a PDF, one picture per sheet. Returns the number of sheets. */
    fun exportPdf(id: String, s: PrintSettings, out: File, color: Boolean, onSheet: (Int, Int) -> Unit = { _, _ -> }): Int {
        val src = source(id)
        val plan = Plan(src, s)
        val lossless = s.filter == "bw" || s.filter == "document"
        val dpi = if (plan.sheets > 30) 200f else 300f
        ImagePdfWriter(out).use { w ->
            for (si in 0 until plan.sheets) {
                onSheet(si, plan.sheets)
                val sheet = renderSheet(src, s, si, dpi, color, plan)
                w.addPage(sheet.bitmap, sheet.widthPt, sheet.heightPt, lossless)
                sheet.bitmap.recycle()
            }
        }
        return plan.sheets
    }

    /**
     * The file ready for Android's print dialog. A PDF with no edits goes as it is (sharp vector text, and the
     * dialog's own page choice works); anything else is drawn sheet by sheet.
     * Returns the PDF, its sheet count and whether the first sheet is landscape.
     */
    suspend fun printFile(id: String, s: PrintSettings, out: File, onSheet: (Int, Int) -> Unit): Triple<File, Int, Boolean> = work {
        val f = get(id)
        val src = source(id)
        val plan = Plan(src, s)
        val first = plan.layout(0)
        val landscape = first.width > first.height
        val untouched = f.isPdf && !s.hasEdits && s.pages.isBlank() && s.nup == 1 && s.fit == "fit" && color()
        if (untouched) Triple(blob(f), src.pageCount, landscape)
        else Triple(out, exportPdf(id, s, out, color()) { i, n -> onSheet(i, n) }, landscape)
    }

    /** Bytes used on the phone by the library. */
    fun usage(): Long = (dir.listFiles() ?: emptyArray()).sumOf { it.length() }

    // ------------------------------------------------------------ helpers

    private fun parse(path: String): Triple<String, String, Map<String, String>> {
        val uri = Uri.parse("printify://x$path")
        val seg = uri.pathSegments // files, id, what
        if (seg.size < 3 || seg[0] != "files") throw ApiException(404, "not_found", "Unknown path.")
        val q = uri.queryParameterNames.associateWith { uri.getQueryParameter(it) ?: "" }
        return Triple(seg[1], seg[2], q)
    }

    private fun settings(q: Map<String, String>): PrintSettings =
        PrintSettings.from(q["settings"]?.takeIf { it.isNotBlank() }?.let { JSONObject(it) })

    private fun guessImageMime(f: File): String {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        return o.outMimeType ?: "image/jpeg"
    }

    /** Photos (and PDFs) one after another, each page at its own size. */
    private fun writePictures(files: List<File>, out: File) {
        ImagePdfWriter(out).use { w ->
            for (f in files) Source.open(f).use { src ->
                for (i in 0 until src.pageCount) {
                    val (pw, ph) = src.size(i)
                    w.addPage(src.raster(i, 300f), pw, ph, lossless = false)
                }
            }
        }
    }

    /** Plain text / light Markdown (# headings, - bullets) as a paginated A4 PDF with real text. */
    private fun writeText(title: String, text: String, fontSize0: Float, out: File) {
        val fontSize = fontSize0.coerceIn(6f, 36f)
        val (pw, ph) = PAPER_PT.getValue("A4")
        val margin = 20 * 72f / 25.4f
        val width = pw - 2 * margin
        val doc = PdfDocument()
        var page: PdfDocument.Page? = null
        var n = 0
        var y = 0f
        val regular = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; typeface = Typeface.DEFAULT }
        val bold = Paint(regular).apply { typeface = Typeface.DEFAULT_BOLD }
        fun paint(b: Boolean, size: Float) = (if (b) bold else regular).apply { textSize = size }
        fun newPage() {
            page?.let { doc.finishPage(it) }
            page = doc.startPage(PdfDocument.PageInfo.Builder(pw.roundToInt(), ph.roundToInt(), ++n).create())
            y = margin
        }
        fun emit(line: String, b: Boolean, size: Float, indent: Float = 0f) {
            val lh = size * 1.35f
            if (page == null || y + lh > ph - margin) newPage()
            page!!.canvas.drawText(line, margin + indent, y + size, paint(b, size))
            y += lh
        }
        fun wrap(par: String, b: Boolean, size: Float, avail: Float): List<String> {
            val p = paint(b, size)
            val lines = mutableListOf<String>()
            var cur = ""
            for (w0 in par.split(" ")) {
                var w = w0
                val cand = if (cur.isEmpty()) w else "$cur $w"
                if (p.measureText(cand) <= avail) { cur = cand; continue }
                if (cur.isNotEmpty()) lines.add(cur)
                while (p.measureText(w) > avail && w.length > 1) {
                    val cut = max(1, (w.length * avail / p.measureText(w)).toInt())
                    lines.add(w.substring(0, cut)); w = w.substring(cut)
                }
                cur = w
            }
            lines.add(cur)
            return lines
        }
        if (title.isNotBlank()) {
            wrap(title.trim(), true, fontSize * 1.6f, width).forEach { emit(it, true, fontSize * 1.6f) }
            y += fontSize * 0.6f
        }
        val heading = Regex("^(#{1,3})\\s+(.*)$")
        val bullet = Regex("^(\\s*)([-*]|\\d+[.)])\\s+(.*)$")
        for (raw in text.replace("\r\n", "\n").replace("\t", "    ").split("\n")) {
            val m = heading.find(raw)
            if (m != null) {
                val size = fontSize * when (m.groupValues[1].length) { 1 -> 1.45f; 2 -> 1.25f; else -> 1.1f }
                y += size * 0.4f
                wrap(m.groupValues[2], true, size, width).forEach { emit(it, true, size) }
                continue
            }
            val b = bullet.find(raw)
            if (b != null) {
                val indent = 12f + b.groupValues[1].length * 4
                val mark = if (b.groupValues[2] in listOf("-", "*")) "•" else b.groupValues[2]
                wrap(b.groupValues[3], false, fontSize, width - indent - 12).forEachIndexed { i, ln ->
                    if (i == 0) emit((if (mark == "•") "$mark  " else "$mark ") + ln, false, fontSize, indent - 12)
                    else emit(ln, false, fontSize, indent)
                }
                continue
            }
            if (raw.isBlank()) { y += fontSize * 0.8f; continue }
            wrap(raw.trimEnd(), false, fontSize, width).forEach { emit(it, false, fontSize) }
        }
        if (page == null) newPage()
        doc.finishPage(page)
        try { out.outputStream().use { doc.writeTo(it) } } finally { doc.close() }
    }
}
