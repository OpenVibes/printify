package com.openvibes.printify.local

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.File
import java.io.FileOutputStream

/**
 * Hands a finished PDF to Android's print dialog, which lists every printer the phone can reach:
 * Wi-Fi and network printers through their print service (Mopria, the maker's plug-in), and others the
 * phone has a service for.
 */
object DevicePrint {
    private fun media(paper: String): PrintAttributes.MediaSize = when (paper) {
        "A5" -> PrintAttributes.MediaSize.ISO_A5
        "B5" -> PrintAttributes.MediaSize.ISO_B5
        "Letter" -> PrintAttributes.MediaSize.NA_LETTER
        "Legal" -> PrintAttributes.MediaSize.NA_LEGAL
        else -> PrintAttributes.MediaSize.ISO_A4
    }

    fun print(activity: Activity, pdf: File, pages: Int, title: String, paper: String, landscape: Boolean, color: Boolean) {
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val size = media(paper).let { if (landscape) it.asLandscape() else it.asPortrait() }
        val attrs = PrintAttributes.Builder()
            .setMediaSize(size)
            .setColorMode(if (color) PrintAttributes.COLOR_MODE_COLOR else PrintAttributes.COLOR_MODE_MONOCHROME)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        val name = title.ifBlank { "Printify" }
        pm.print(name, Adapter(pdf, pages, name), attrs)
    }

    private class Adapter(val pdf: File, val pages: Int, val name: String) : PrintDocumentAdapter() {
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal?,
                              callback: LayoutResultCallback, extras: Bundle?) {
            if (cancel?.isCanceled == true) { callback.onLayoutCancelled(); return }
            val info = PrintDocumentInfo.Builder(name.replace('/', '-') + ".pdf")
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(pages)
                .build()
            callback.onLayoutFinished(info, old == null || old != new)
        }

        override fun onWrite(range: Array<out PageRange>, dest: ParcelFileDescriptor, cancel: CancellationSignal?,
                             callback: WriteResultCallback) {
            try {
                pdf.inputStream().use { input ->
                    FileOutputStream(dest.fileDescriptor).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancel?.isCanceled == true) { callback.onWriteCancelled(); return }
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                // The whole document is written; the print system picks the pages chosen in the dialog.
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback.onWriteFailed(e.message)
            }
        }
    }
}
