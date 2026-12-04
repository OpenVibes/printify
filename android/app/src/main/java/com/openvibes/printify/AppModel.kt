package com.openvibes.printify

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job as CoJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

enum class Tab { Home, Library, Jobs, Settings }

sealed interface Overlay {
    data class Editor(val file: PFile, val initial: PrintSettings? = null, val title: String = "", val saved: Boolean = false) : Overlay
    data object Compose : Overlay
    data object Draw : Overlay
    /** Merge PDFs and photos; the list lives in AppModel.mergeList. */
    data object Merge : Overlay
}

/** A snackbar message, optionally with one action ("Open"). */
class Msg(val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

enum class Format { Pdf, Png }

class AppModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("printify", Context.MODE_PRIVATE)

    var server by mutableStateOf(prefs.getString("server", null) ?: BuildConfig.DEFAULT_SERVER)
        private set
    val api = Api(server, prefs.getString("token", null))

    var user by mutableStateOf<User?>(
        prefs.getString("user_email", null)?.let {
            User(prefs.getString("user_id", "")!!, it, prefs.getString("user_name", "")!!, prefs.getBoolean("user_admin", false))
        }
    )
        private set
    val signedIn get() = user != null && api.token != null

    var tab by mutableStateOf(Tab.Home)
    val overlays = mutableStateListOf<Overlay>()

    var printer by mutableStateOf(PrinterStatus.Unknown)
        private set
    var files by mutableStateOf<List<PFile>>(emptyList())
        private set
    var jobs by mutableStateOf<List<Job>>(emptyList())
        private set
    var filesLoaded by mutableStateOf(false)
        private set
    var jobsLoaded by mutableStateOf(false)
        private set
    /** Text shared from another app, picked up by the compose screen. */
    var pendingText: Pair<String, String>? = null
    var busy by mutableStateOf<String?>(null) // "Uploading 40%" etc.
        private set

    private val _messages = Channel<Msg>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()
    fun say(msg: String) { _messages.trySend(Msg(msg)) }
    fun say(msg: String, actionLabel: String, action: () -> Unit) { _messages.trySend(Msg(msg, actionLabel, action)) }

    /** Files lined up on the merge screen, in order. */
    val mergeList = mutableStateListOf<PFile>()
    private val ctx: Context get() = getApplication<Application>()

    val images = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** The whiteboard, kept on the phone between visits. */
    val board = BoardState(java.io.File(app.filesDir, "board.json"))

    val deviceName: String get() = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    // ------------------------------------------------------------ auth

    fun changeServer(url: String) {
        val clean = url.trim().trimEnd('/').let { if (it.startsWith("http")) it else "http://$it" }
        server = clean
        api.baseUrl = clean
        prefs.edit().putString("server", clean).apply()
    }

    suspend fun signIn(email: String, password: String, register: Boolean, name: String) {
        val (token, u) = if (register) api.register(email.trim(), password, name.trim(), deviceName)
        else api.login(email.trim(), password, deviceName)
        api.token = token
        prefs.edit().putString("token", token).putString("user_id", u.id).putString("user_email", u.email)
            .putString("user_name", u.name).putBoolean("user_admin", u.isAdmin).apply()
        user = u
        tab = Tab.Home
        refreshAll()
    }

    fun signOut() {
        viewModelScope.launch {
            try { api.logout() } catch (_: ApiException) {}
            clearSession()
        }
    }

    private fun clearSession() {
        api.token = null
        prefs.edit().remove("token").remove("user_id").remove("user_email").remove("user_name").remove("user_admin").apply()
        user = null
        files = emptyList(); jobs = emptyList(); filesLoaded = false; jobsLoaded = false
        overlays.clear()
        images.evictAll()
    }

    /** Wrap an API call: report errors as a snackbar, sign out on 401. */
    suspend fun <T> guard(block: suspend () -> T): T? = try {
        block()
    } catch (e: ApiException) {
        if (e.status == 401 && signedIn) {
            clearSession()
            say("Signed out: ${e.message}")
        } else say(e.message)
        null
    }

    // ------------------------------------------------------------ data

    fun refreshAll() {
        viewModelScope.launch { refreshFiles(); refreshJobs(); refreshPrinter() }
    }

    suspend fun refreshFiles() {
        guard { api.files() }?.let { files = it; filesLoaded = true }
    }

    suspend fun refreshJobs() {
        val new = guard { api.jobs() } ?: return
        val old = jobs.associateBy { it.id }
        for (j in new) {
            val before = old[j.id] ?: continue
            if (before.isActive && !j.isActive) when (j.status) {
                "done" -> say("Printed “${j.title}”")
                "failed" -> say("“${j.title}” failed: ${j.message}")
            }
        }
        jobs = new
        jobsLoaded = true
    }

    suspend fun refreshPrinter() {
        printer = try {
            api.printer()
        } catch (e: ApiException) {
            if (e.status == 401) { guard<Unit> { throw e }; return }
            PrinterStatus.Unreachable
        }
    }

    /** Runs while the app is on screen. */
    suspend fun pollLoop() {
        var n = 0
        while (true) {
            if (signedIn) {
                refreshPrinter()
                if (jobs.any { it.isActive } || printer.myActiveJobs > 0 || n % 10 == 0) refreshJobs()
            }
            n++
            delay(if (jobs.any { it.isActive }) 2000 else 4000)
        }
    }

    // ------------------------------------------------------------ actions

    private var uploadJob: CoJob? = null

    /** Upload picked/shared files and open the editor on the result. */
    fun uploadAndEdit(uris: List<Uri>, combinePhotos: Boolean = true, scan: Boolean = false) {
        if (uris.isEmpty()) return
        if (!signedIn) { say("Sign in first, then share again."); return }
        uploadJob?.cancel()
        uploadJob = viewModelScope.launch {
            val cr = getApplication<Application>().contentResolver
            val items = try { uris.map { cr.toUpload(it) } } catch (e: Exception) { say("Can't read that file."); return@launch }
            val allImages = items.all { it.mime.startsWith("image/") }
            val combine = combinePhotos && allImages && items.size > 1
            busy = "Uploading…"
            val out = guard {
                api.upload(items, combine) { p -> busy = "Uploading ${(p * 100).toInt()}%" }
            }
            busy = null
            if (out.isNullOrEmpty()) return@launch
            files = (out + files).distinctBy { it.id }
            if (out.size > 1) say("Added ${out.size} files")
            val first = out.first()
            val initial = if (scan) PrintSettings(filter = "document") else null
            overlays.add(Overlay.Editor(first, initial))
        }
    }

    fun createText(title: String, text: String, fontSize: Float, onDone: () -> Unit) {
        viewModelScope.launch {
            busy = "Making document…"
            val f = guard { api.textDocument(title, text, fontSize) }
            busy = null
            if (f != null) {
                files = listOf(f) + files
                onDone()
                overlays.add(Overlay.Editor(f))
            }
        }
    }

    /** Render the whiteboard at 300 dpi, upload it and open it in the print editor. */
    fun printBoard() {
        if (busy != null) return
        viewModelScope.launch {
            busy = "Preparing drawing…"
            val stamp = java.text.SimpleDateFormat("d MMM HH.mm", java.util.Locale.getDefault()).format(java.util.Date())
            val png = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    board.exportPng(java.io.File(getApplication<Application>().cacheDir, "drawing.png"))
                }
            } catch (e: Exception) { busy = null; say("Couldn't render the drawing."); return@launch }
            val item = Upload("Drawing $stamp.png", "image/png", { png.inputStream() }, png.length())
            val out = guard { api.upload(listOf(item), false) { p -> busy = "Uploading ${(p * 100).toInt()}%" } }
            busy = null
            val f = out?.firstOrNull() ?: return@launch
            files = listOf(f) + files
            closeOverlay()
            overlays.add(Overlay.Editor(f))
        }
    }

    suspend fun print(file: PFile, s: PrintSettings, title: String, save: Boolean): Job? {
        val j = guard { api.createJob(file.id, s, title, save) } ?: return null
        jobs = listOf(j) + jobs
        say(
            if (printer.online) "Sent “${j.title}” to the printer"
            else "Queued. It will print when the printer is back online."
        )
        refreshPrinter()
        return j
    }

    fun cancel(j: Job) = viewModelScope.launch {
        guard { api.cancelJob(j.id) }?.let { replaceJob(it); say("Cancelled") }
    }

    fun reprint(j: Job, copies: Int? = null) = viewModelScope.launch {
        guard { api.reprint(j.id, copies) }?.let {
            jobs = listOf(it) + jobs
            say(if (printer.online) "Printing “${it.title}” again" else "Queued for when the printer is back")
        }
    }

    fun toggleSaved(j: Job) = viewModelScope.launch {
        guard { api.setSaved(j.id, !j.saved) }?.let { replaceJob(it) }
    }

    fun deleteJob(j: Job) = viewModelScope.launch {
        guard { api.deleteJob(j.id) }?.let { jobs = jobs.filterNot { it.id == j.id } }
    }

    fun deleteFile(f: PFile) = viewModelScope.launch {
        guard { api.deleteFile(f.id) }?.let { files = files.filterNot { it.id == f.id }; say("Deleted ${f.name}") }
    }

    fun renameFile(f: PFile, name: String) = viewModelScope.launch {
        guard { api.renameFile(f.id, name) }?.let { nf -> files = files.map { if (it.id == nf.id) nf else it } }
    }

    /** Open a past job in the editor with its settings (needs the original file). */
    fun editJob(j: Job) = viewModelScope.launch {
        val fid = j.fileId
        if (fid == null) { say("The original file was deleted; you can still reprint it."); return@launch }
        val f = files.firstOrNull { it.id == fid } ?: guard { api.file(fid) } ?: return@launch
        overlays.add(Overlay.Editor(f, j.settings, j.title, j.saved))
    }

    // ------------------------------------------------------------ save, share, merge

    private fun stamp() = java.text.SimpleDateFormat("d MMM HH.mm", java.util.Locale.getDefault()).format(java.util.Date())

    private fun cacheFile(ext: String) = java.io.File(java.io.File(ctx.cacheDir, "dl").apply { mkdirs() },
        java.util.UUID.randomUUID().toString() + ext)

    private suspend fun fetch(path: String, fallback: String, mime: String, label: String): Exported? {
        val out = cacheFile(if (mime == "application/pdf") ".pdf" else ".bin")
        val headers = guard {
            api.downloadTo(path, out) { p -> busy = "$label ${(p * 100).toInt()}%" }
        } ?: run { out.delete(); return null }
        return Exported(out, Exporter.filename(headers, fallback), headers["content-type"]?.substringBefore(';')?.trim()
            ?.takeIf { it.contains('/') } ?: mime)
    }

    /** Saves to Downloads/Pictures (share=false) or opens the share sheet (share=true). */
    private suspend fun deliver(items: List<Exported>, share: Boolean) {
        if (items.isEmpty()) return
        try {
            if (share) {
                Exporter.share(ctx, items)
                return
            }
            val uris = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { items.map { Exporter.saveToPhone(ctx, it) } }
            val where = Exporter.place(items[0].mime)
            if (items.size == 1) {
                val e = items[0]
                say("Saved “${e.name}” to $where", "Open") {
                    if (!Exporter.open(ctx, uris[0], e.mime)) say("No app on the phone can open ${e.mime.substringAfter('/').uppercase()} files")
                }
            } else say("Saved ${items.size} images to $where")
        } catch (e: Exception) {
            say("Couldn't save: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            items.forEach { it.file.delete() }
        }
    }

    private fun task(block: suspend () -> Unit) {
        if (busy != null) { say("Wait for the current task to finish"); return }
        viewModelScope.launch {
            try { block() } finally { busy = null }
        }
    }

    /** The file with the editor's changes, as a colour PDF or one PNG per sheet. */
    fun exportEdited(file: PFile, s: PrintSettings, format: Format, share: Boolean) = task {
        val stem = file.name.substringBeforeLast('.', file.name)
        if (format == Format.Pdf) {
            busy = "Making PDF…"
            fetch(api.exportPdfPath(file.id, s), "$stem.pdf", "application/pdf", "Downloading")?.let { deliver(listOf(it), share) }
            return@task
        }
        val out = mutableListOf<Exported>()
        var sheets = 1
        var i = 1
        while (i <= sheets) {
            busy = if (sheets > 1) "Making image $i of $sheets…" else "Making image…"
            val f = cacheFile(".png")
            val headers = guard { api.downloadTo(api.exportPngPath(file.id, s, i), f) }
            if (headers == null) { f.delete(); out.forEach { it.file.delete() }; return@task }
            sheets = headers["x-sheets"]?.toIntOrNull() ?: 1
            out.add(Exported(f, Exporter.filename(headers, if (sheets > 1) "$stem $i.png" else "$stem.png"), "image/png"))
            i++
        }
        deliver(out, share)
    }

    /** The file exactly as it was uploaded (or as it was merged). */
    fun downloadOriginal(file: PFile, share: Boolean) = task {
        busy = "Downloading…"
        val mime = if (file.isPdf) "application/pdf" else "image/jpeg"
        fetch(api.downloadPath(file.id), file.name, mime, "Downloading")?.let { deliver(listOf(it), share) }
    }

    /** The exact PDF a job sent to the printer. */
    fun downloadJob(j: Job, share: Boolean) = task {
        busy = "Downloading…"
        fetch(api.jobPdfPath(j.id), j.title.substringBeforeLast(".pdf") + ".pdf", "application/pdf", "Downloading")
            ?.let { deliver(listOf(it), share) }
    }

    /** Keep the edited version in the library as a new PDF. */
    fun saveEditedCopy(file: PFile, s: PrintSettings, name: String) = task {
        busy = "Saving a copy…"
        guard { api.saveEdited(file.id, s, name) }?.let { f ->
            files = listOf(f) + files
            say("Added “${f.name}” to your library", "Open") { overlays.add(Overlay.Editor(f)) }
        }
    }

    fun openMerge(start: List<PFile>) {
        mergeList.clear()
        mergeList.addAll(start)
        overlays.add(Overlay.Merge)
    }

    /** Upload files from the phone (never combined) and add them to the merge list. */
    fun addToMerge(uris: List<Uri>) {
        if (uris.isEmpty()) return
        task {
            val cr = ctx.contentResolver
            val items = try { uris.map { cr.toUpload(it) } } catch (_: Exception) { say("Can't read that file."); return@task }
            busy = "Uploading…"
            val out = guard { api.upload(items, false) { p -> busy = "Uploading ${(p * 100).toInt()}%" } } ?: return@task
            files = (out + files).distinctBy { it.id }
            mergeList.addAll(out)
        }
    }

    fun merge(name: String) = task {
        if (mergeList.isEmpty()) return@task
        busy = "Merging ${mergeList.size} files…"
        val f = guard { api.merge(mergeList.map { it.id }, name.ifBlank { "Merged ${stamp()}" }) } ?: return@task
        files = listOf(f) + files
        closeOverlay()
        mergeList.clear()
        overlays.add(Overlay.Editor(f))
        say("Merged into “${f.name}” (${f.pageCount} pages)")
    }

    /** The whiteboard as a PNG straight to the phone (no server needed). */
    fun saveBoard(share: Boolean) = task {
        busy = "Saving drawing…"
        val f = cacheFile(".png")
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { board.exportPng(f) }
        } catch (_: Exception) { f.delete(); say("Couldn't render the drawing."); return@task }
        deliver(listOf(Exported(f, "Drawing ${stamp()}.png", "image/png")), share)
    }

    private fun replaceJob(j: Job) { jobs = jobs.map { if (it.id == j.id) j else it } }

    fun closeOverlay() { if (overlays.isNotEmpty()) overlays.removeAt(overlays.lastIndex) }
}
