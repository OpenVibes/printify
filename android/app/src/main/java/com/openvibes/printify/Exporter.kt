package com.openvibes.printify

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

/** One file ready to hand to the phone: bytes in the cache, and the name it should get. */
class Exported(val file: File, val name: String, val mime: String)

/** Where saved things land, and how to share them with other apps. No storage permission needed (API 29+). */
object Exporter {
    const val FOLDER = "Printify"

    /** Saves into Downloads/Printify (PDFs) or Pictures/Printify (images). Returns the new item's Uri. */
    fun saveToPhone(ctx: Context, e: Exported): Uri {
        val image = e.mime.startsWith("image/")
        val collection = if (image) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, e.name)
            put(MediaStore.MediaColumns.MIME_TYPE, e.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (image) "Pictures/" else "Download/") + FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(collection, values) ?: throw IllegalStateException("The phone refused to create the file")
        try {
            cr.openOutputStream(uri)?.use { out -> e.file.inputStream().use { it.copyTo(out) } }
                ?: throw IllegalStateException("Can't write the file")
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            cr.delete(uri, null, null)
            throw t
        }
        return uri
    }

    fun place(mime: String) = if (mime.startsWith("image/")) "Pictures/$FOLDER" else "Downloads/$FOLDER"

    /** Opens the system share sheet for one or more files. */
    fun share(ctx: Context, items: List<Exported>) {
        if (items.isEmpty()) return
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.deleteRecursively() }
        val batch = File(dir, System.currentTimeMillis().toString()).apply { mkdirs() }
        val uris = items.map { e ->
            val f = File(batch, e.name.replace('/', '_'))
            e.file.copyTo(f, overwrite = true)
            FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        }
        val mime = items.map { it.mime }.distinct().singleOrNull() ?: "*/*"
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        send.type = mime
        send.clipData = ClipData.newRawUri(items[0].name, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val title = if (items.size == 1) items[0].name else "${items.size} files"
        ctx.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Opens a saved file in the phone's viewer. Returns false when no app can show it. */
    fun open(ctx: Context, uri: Uri, mime: String): Boolean = try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    /** Name from Content-Disposition (prefers the UTF-8 filename*), else the fallback. */
    fun filename(headers: Map<String, String>, fallback: String): String {
        val cd = headers["content-disposition"] ?: return fallback
        Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let {
            return try { Uri.decode(it.groupValues[1]).ifBlank { fallback } } catch (_: Exception) { fallback }
        }
        Regex("filename=\"([^\"]+)\"").find(cd)?.let { return it.groupValues[1] }
        return fallback
    }
}
