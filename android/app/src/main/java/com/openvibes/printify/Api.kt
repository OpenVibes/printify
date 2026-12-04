package com.openvibes.printify

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

class ApiException(val status: Int, val code: String, override val message: String) : Exception(message)

// ------------------------------------------------------------------ models

data class User(val id: String, val email: String, val name: String, val isAdmin: Boolean) {
    companion object {
        fun from(o: JSONObject) = User(o.getString("id"), o.getString("email"), o.optString("name"), o.optBoolean("is_admin"))
    }
}

data class PFile(
    val id: String, val name: String, val kind: String, val size: Long, val pageCount: Int,
    val width: Double, val height: Double, val source: String, val createdAt: Double,
) {
    val isPdf get() = kind == "pdf"
    companion object {
        fun from(o: JSONObject) = PFile(
            o.getString("id"), o.getString("name"), o.getString("kind"), o.optLong("size"),
            o.optInt("page_count", 1), o.optDouble("width"), o.optDouble("height"),
            o.optString("source"), o.optDouble("created_at"),
        )
    }
}

data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f) {
    val isEmpty get() = left == 0f && top == 0f && right == 0f && bottom == 0f
    fun json() = JSONObject().put("left", left.toDouble()).put("top", top.toDouble())
        .put("right", right.toDouble()).put("bottom", bottom.toDouble())
    companion object {
        fun from(o: JSONObject?) = if (o == null) Crop() else Crop(
            o.optDouble("left", 0.0).toFloat(), o.optDouble("top", 0.0).toFloat(),
            o.optDouble("right", 0.0).toFloat(), o.optDouble("bottom", 0.0).toFloat(),
        )
    }
}

/** Mirrors the server's PrintSettings. */
data class PrintSettings(
    val copies: Int = 1,
    val pages: String = "",
    val paper: String = "A4",
    val orientation: String = "auto",
    val fit: String = "fit",
    val marginMm: Float = 5f,
    val nup: Int = 1,
    val rotate: Int = 0,
    val crop: Crop = Crop(),
    val filter: String = "none",
    val brightness: Int = 0,
    val contrast: Int = 0,
    val threshold: Int = 160,
    val sharpen: Boolean = false,
    val invert: Boolean = false,
    val tonerSave: Boolean = false,
    val manualDuplex: Boolean = false,
) {
    fun json(): JSONObject = JSONObject()
        .put("copies", copies).put("pages", pages.ifBlank { JSONObject.NULL })
        .put("paper", paper).put("orientation", orientation).put("fit", fit)
        .put("margin_mm", marginMm.toDouble()).put("nup", nup).put("rotate", rotate)
        .put("crop", crop.json()).put("filter", filter).put("brightness", brightness)
        .put("contrast", contrast).put("threshold", threshold).put("sharpen", sharpen)
        .put("invert", invert).put("toner_save", tonerSave).put("manual_duplex", manualDuplex)

    /** Settings that change the picture (everything except copies and printer options). */
    fun previewJson(): String = json().apply { remove("copies"); remove("toner_save"); remove("manual_duplex") }.toString()

    val hasEdits get() = !crop.isEmpty || rotate != 0 || filter != "none" || brightness != 0 ||
        contrast != 0 || sharpen || invert

    companion object {
        fun from(o: JSONObject?): PrintSettings {
            if (o == null) return PrintSettings()
            return PrintSettings(
                copies = o.optInt("copies", 1),
                pages = if (o.isNull("pages")) "" else o.optString("pages"),
                paper = o.optString("paper", "A4"),
                orientation = o.optString("orientation", "auto"),
                fit = o.optString("fit", "fit"),
                marginMm = o.optDouble("margin_mm", 5.0).toFloat(),
                nup = o.optInt("nup", 1),
                rotate = o.optInt("rotate", 0),
                crop = Crop.from(o.optJSONObject("crop")),
                filter = o.optString("filter", "none"),
                brightness = o.optInt("brightness"),
                contrast = o.optInt("contrast"),
                threshold = o.optInt("threshold", 160),
                sharpen = o.optBoolean("sharpen"),
                invert = o.optBoolean("invert"),
                tonerSave = o.optBoolean("toner_save"),
                manualDuplex = o.optBoolean("manual_duplex"),
            )
        }
    }
}

data class Job(
    val id: String, val fileId: String?, val title: String, val status: String, val message: String,
    val settings: PrintSettings, val summary: String, val sheets: Int, val copies: Int, val sheetsDone: Int,
    val source: String, val saved: Boolean, val createdAt: Double, val finishedAt: Double?,
) {
    val isActive get() = status == "queued" || status == "sent" || status == "printing"
    companion object {
        fun from(o: JSONObject) = Job(
            o.getString("id"), if (o.isNull("file_id")) null else o.getString("file_id"),
            o.optString("title"), o.optString("status"), o.optString("message"),
            PrintSettings.from(o.optJSONObject("settings")), o.optString("summary"),
            o.optInt("sheets"), o.optInt("copies", 1), o.optInt("sheets_done"), o.optString("source"),
            o.optBoolean("saved"), o.optDouble("created_at"),
            if (o.isNull("finished_at")) null else o.optDouble("finished_at"),
        )
    }
}

data class PrinterStatus(
    val state: String, val online: Boolean, val message: String, val label: String,
    val queuedJobs: Int, val myActiveJobs: Int,
    /** The printer prints colour. Older servers don't say: they drive a black-and-white printer. */
    val color: Boolean = false,
    /** "auto" (the printer turns the paper), "manual" (you turn the stack) or "none". */
    val duplex: String = "manual",
) {
    companion object {
        fun from(o: JSONObject) = PrinterStatus(
            o.optString("state"), o.optBoolean("online"), o.optString("message"),
            o.optString("label", "Printer"), o.optInt("queued_jobs"), o.optInt("my_active_jobs"),
            o.optBoolean("color", false), o.optString("duplex", "manual").ifBlank { "manual" },
        )
        val Unknown = PrinterStatus("unknown", false, "Checking…", "Printer", 0, 0)
        val Unreachable = PrinterStatus("unreachable", false, "Can't reach the Printify server", "Printer", 0, 0)
    }
}

data class ApiKey(val id: String, val name: String, val prefix: String, val createdAt: Double, val lastUsedAt: Double?) {
    companion object {
        fun from(o: JSONObject) = ApiKey(
            o.getString("id"), o.optString("name"), o.optString("prefix"), o.optDouble("created_at"),
            if (o.isNull("last_used_at")) null else o.optDouble("last_used_at"),
        )
    }
}

class Upload(val name: String, val mime: String, val open: () -> InputStream, val size: Long)

/**
 * Where files live and get rendered: the Printify server (Api) or this phone (DeviceStore).
 * Pictures and exports are addressed by the server's paths (previewPath etc.), which DeviceStore reads too.
 */
interface FileStore {
    suspend fun files(q: String = ""): List<PFile>
    suspend fun file(id: String): PFile
    suspend fun deleteFile(id: String)
    suspend fun renameFile(id: String, name: String): PFile
    suspend fun textDocument(title: String, text: String, fontSize: Float): PFile
    suspend fun upload(items: List<Upload>, combine: Boolean, name: String = "", progress: (Float) -> Unit = {}): List<PFile>
    suspend fun merge(fileIds: List<String>, name: String): PFile
    suspend fun saveEdited(fileId: String, s: PrintSettings, name: String): PFile
    /** A picture (thumb, page, preview) and its headers; previews carry x-sheets. */
    suspend fun bitmap(path: String): Pair<Bitmap, Map<String, String>>
    /** An export or download written to `out`. Returns headers (content-disposition, content-type, x-sheets). */
    suspend fun downloadTo(path: String, out: java.io.File, progress: (Float) -> Unit = {}): Map<String, String>
}

// ------------------------------------------------------------------ client

class Api(var baseUrl: String, var token: String?) : FileStore {

    private fun url(path: String) = baseUrl.trimEnd('/') + "/api/v1" + path

    private fun open(path: String, method: String, timeoutMs: Int = 20_000): HttpURLConnection {
        if (!baseUrl.startsWith("http")) throw ApiException(0, "no_server", "Enter your Printify server address first.")
        val c = try {
            URL(url(path)).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw ApiException(0, "bad_server", "That server address doesn't look right.")
        }
        c.requestMethod = method
        c.connectTimeout = 8_000
        c.readTimeout = timeoutMs
        c.setRequestProperty("Accept", "application/json")
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        return c
    }

    private fun readError(c: HttpURLConnection, code: Int): ApiException {
        val body = try { c.errorStream?.bufferedReader()?.readText() } catch (_: IOException) { null }
        return try {
            val e = JSONObject(body ?: "").getJSONObject("error")
            ApiException(code, e.optString("code"), e.optString("message", "Request failed ($code)"))
        } catch (_: Exception) {
            ApiException(code, "http_$code", "Server error ($code)")
        }
    }

    private fun <T> exec(c: HttpURLConnection, read: (HttpURLConnection) -> T): T {
        try {
            val code = c.responseCode
            if (code !in 200..299) throw readError(c, code)
            return read(c)
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException(0, "network", "Can't reach the server. Check the address and your connection.")
        } finally {
            c.disconnect()
        }
    }

    private suspend fun json(method: String, path: String, body: JSONObject? = null, timeoutMs: Int = 20_000): JSONObject =
        withContext(Dispatchers.IO) {
            val c = open(path, method, timeoutMs)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                try {
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                } catch (e: IOException) {
                    c.disconnect()
                    throw ApiException(0, "network", "Can't reach the server. Check the address and your connection.")
                }
            }
            exec(c) { JSONObject(it.inputStream.bufferedReader().readText().ifBlank { "{}" }) }
        }

    suspend fun bytes(path: String): Pair<ByteArray, Map<String, String>> = withContext(Dispatchers.IO) {
        val c = open(path, "GET", 60_000)
        exec(c) { conn ->
            val headers = conn.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }
                .mapValues { it.value.firstOrNull() ?: "" }
            conn.inputStream.readBytes() to headers
        }
    }

    override suspend fun bitmap(path: String): Pair<Bitmap, Map<String, String>> {
        val (data, headers) = bytes(path)
        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size)
            ?: throw ApiException(0, "decode", "Couldn't show the image.")
        return bmp to headers
    }

    // auth
    suspend fun authConfig() = json("GET", "/auth/config")
    suspend fun login(email: String, password: String, device: String): Pair<String, User> {
        val o = json("POST", "/auth/login", JSONObject().put("email", email).put("password", password).put("device", device))
        return o.getString("token") to User.from(o.getJSONObject("user"))
    }
    suspend fun register(email: String, password: String, name: String, device: String): Pair<String, User> {
        val o = json("POST", "/auth/register", JSONObject().put("email", email).put("password", password)
            .put("name", name).put("device", device))
        return o.getString("token") to User.from(o.getJSONObject("user"))
    }
    suspend fun logout() { json("POST", "/auth/logout") }
    suspend fun me() = User.from(json("GET", "/auth/me"))
    suspend fun changePassword(current: String, new: String) {
        json("POST", "/auth/password", JSONObject().put("current_password", current).put("new_password", new))
    }

    // printer
    suspend fun printer() = PrinterStatus.from(json("GET", "/printer", timeoutMs = 8_000))

    // files
    override suspend fun files(q: String): List<PFile> {
        val o = json("GET", "/files?limit=300" + if (q.isBlank()) "" else "&q=" + URLEncoder.encode(q, "UTF-8"))
        return o.getJSONArray("files").map { PFile.from(it) }
    }
    override suspend fun file(id: String) = PFile.from(json("GET", "/files/$id"))
    override suspend fun deleteFile(id: String) { json("DELETE", "/files/$id") }
    override suspend fun renameFile(id: String, name: String) = PFile.from(json("PATCH", "/files/$id", JSONObject().put("name", name)))
    override suspend fun textDocument(title: String, text: String, fontSize: Float) =
        PFile.from(json("POST", "/files/text", JSONObject().put("title", title).put("text", text).put("font_size", fontSize.toDouble())))

    fun previewPath(fileId: String, s: PrintSettings, sheet: Int, w: Int) =
        "/files/$fileId/preview.png?sheet=$sheet&w=$w&settings=" + URLEncoder.encode(s.previewJson(), "UTF-8")
    fun pagePath(fileId: String, page: Int, w: Int) = "/files/$fileId/page.png?page=$page&w=$w"
    fun thumbPath(fileId: String) = "/files/$fileId/thumb.png"
    fun exportPdfPath(fileId: String, s: PrintSettings) =
        "/files/$fileId/export.pdf?settings=" + URLEncoder.encode(s.previewJson(), "UTF-8")
    fun exportPngPath(fileId: String, s: PrintSettings, sheet: Int, dpi: Int = 200) =
        "/files/$fileId/export.png?sheet=$sheet&dpi=$dpi&settings=" + URLEncoder.encode(s.previewJson(), "UTF-8")
    fun downloadPath(fileId: String) = "/files/$fileId/download"
    fun jobPdfPath(jobId: String) = "/jobs/$jobId/output.pdf"

    /** Streams a GET into `out` (for big PDFs). Returns the response headers, lower-case. */
    override suspend fun downloadTo(path: String, out: java.io.File, progress: (Float) -> Unit): Map<String, String> =
        withContext(Dispatchers.IO) {
            val c = open(path, "GET", 180_000)
            exec(c) { conn ->
                val headers = conn.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }
                    .mapValues { it.value.firstOrNull() ?: "" }
                val total = conn.contentLengthLong
                var got = 0L
                conn.inputStream.use { input ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            got += n
                            if (total > 0) progress((got.toFloat() / total).coerceAtMost(1f))
                        }
                    }
                }
                headers
            }
        }

    override suspend fun saveEdited(fileId: String, s: PrintSettings, name: String) =
        PFile.from(json("POST", "/files/$fileId/save-edited", JSONObject().put("settings", s.json()).put("name", name), timeoutMs = 180_000))
    override suspend fun merge(fileIds: List<String>, name: String) =
        PFile.from(json("POST", "/files/merge", JSONObject().put("file_ids", JSONArray(fileIds)).put("name", name), timeoutMs = 180_000))

    /** Multipart upload with progress (0..1). combine=true turns several photos into one PDF. */
    override suspend fun upload(items: List<Upload>, combine: Boolean, name: String, progress: (Float) -> Unit): List<PFile> =
        withContext(Dispatchers.IO) {
            val boundary = "----printify" + UUID.randomUUID().toString().replace("-", "")
            val c = open("/files", "POST", 180_000)
            c.doOutput = true
            c.setChunkedStreamingMode(64 * 1024)
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            val total = items.sumOf { maxOf(it.size, 1L) }.toFloat()
            var sent = 0L
            try {
                c.outputStream.buffered().use { out ->
                    fun field(n: String, v: String) {
                        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$v\r\n".toByteArray())
                    }
                    field("combine", combine.toString())
                    if (name.isNotBlank()) field("name", name)
                    for (it in items) {
                        val safe = it.name.replace("\"", "'").replace("\r", "").replace("\n", "")
                        out.write(("--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\"$safe\"\r\n" +
                            "Content-Type: ${it.mime}\r\n\r\n").toByteArray())
                        it.open().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                sent += n
                                progress((sent / total).coerceAtMost(0.99f))
                            }
                        }
                        out.write("\r\n".toByteArray())
                    }
                    out.write("--$boundary--\r\n".toByteArray())
                }
            } catch (e: IOException) {
                c.disconnect()
                throw ApiException(0, "network", "Upload failed. Check your connection.")
            } catch (e: SecurityException) {
                c.disconnect()
                throw ApiException(0, "no_access", "Printify wasn't allowed to read that file. Try sharing it again.")
            }
            exec(c) { conn ->
                progress(1f)
                JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("files").map { PFile.from(it) }
            }
        }

    // jobs
    suspend fun createJob(fileId: String, s: PrintSettings, title: String, save: Boolean) =
        Job.from(json("POST", "/jobs", JSONObject().put("file_id", fileId).put("settings", s.json())
            .put("title", title).put("save", save), timeoutMs = 180_000))
    suspend fun jobs(saved: Boolean? = null): List<Job> =
        json("GET", "/jobs?limit=200" + (saved?.let { "&saved=$it" } ?: "")).getJSONArray("jobs").map { Job.from(it) }
    suspend fun cancelJob(id: String) = Job.from(json("POST", "/jobs/$id/cancel"))
    suspend fun reprint(id: String, copies: Int? = null) =
        Job.from(json("POST", "/jobs/$id/reprint", JSONObject().apply { copies?.let { put("copies", it) } }, timeoutMs = 180_000))
    suspend fun setSaved(id: String, saved: Boolean) = Job.from(json("PATCH", "/jobs/$id", JSONObject().put("saved", saved)))
    suspend fun deleteJob(id: String) { json("DELETE", "/jobs/$id") }

    // API keys
    suspend fun keys(): List<ApiKey> = json("GET", "/keys").getJSONArray("keys").map { ApiKey.from(it) }
    suspend fun createKey(name: String): Pair<String, ApiKey> {
        val o = json("POST", "/keys", JSONObject().put("name", name))
        return o.getString("key") to ApiKey.from(o)
    }
    suspend fun deleteKey(id: String) { json("DELETE", "/keys/$id") }
}

private fun <T> JSONArray.map(f: (JSONObject) -> T): List<T> = (0 until length()).map { f(getJSONObject(it)) }

fun ContentResolver.toUpload(uri: Uri): Upload {
    var name = "upload"
    var size = -1L
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            c.getString(0)?.let { name = it }
            if (!c.isNull(1)) size = c.getLong(1)
        }
    }
    val mime = getType(uri) ?: when {
        name.endsWith(".pdf", true) -> "application/pdf"
        else -> "image/jpeg"
    }
    // The photo picker hands out bare numbers as names; give them a readable one.
    if (!name.contains('.') || Regex("^\\d+(\\.\\w+)?$").matches(name)) {
        val stamp = java.text.SimpleDateFormat("d MMM HH.mm", java.util.Locale.getDefault()).format(java.util.Date())
        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
        name = (if (mime.startsWith("image/")) "Photo $stamp" else "Document $stamp") + ".$ext"
    }
    return Upload(name, mime, { openInputStream(uri) ?: throw IOException("Can't open $name") }, size)
}
