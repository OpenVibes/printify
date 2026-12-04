package com.openvibes.printify.local

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Writes a PDF where every page is one picture, straight to a file. Colour pages are JPEG; pages that are
 * already black and white (Document, Black & white) are stored losslessly as 8-bit grey, so text stays sharp.
 * Android's own PdfDocument would store every picture uncompressed-ish and make huge files.
 */
class ImagePdfWriter(file: File) : AutoCloseable {
    private val out = CountingStream(file.outputStream().buffered(256 * 1024))
    private val offsets = mutableMapOf<Int, Long>()
    private val pageIds = mutableListOf<Int>()
    private var next = 3 // 1 = catalog, 2 = page tree
    var pages = 0
        private set

    init {
        out.write("%PDF-1.4\n%âãÏÓ\n".toByteArray(Charsets.ISO_8859_1))
    }

    /** Adds a page widthPt x heightPt showing `bmp` edge to edge. */
    fun addPage(bmp: Bitmap, widthPt: Float, heightPt: Float, lossless: Boolean, jpegQuality: Int = 90) {
        val img = next++
        val content = next++
        val page = next++
        val w = bmp.width
        val h = bmp.height
        if (lossless) {
            val packed = ByteArrayOutputStream(w * h / 8)
            DeflaterOutputStream(packed, Deflater(6)).use { z ->
                val row = IntArray(w)
                val bytes = ByteArray(w)
                for (y in 0 until h) {
                    bmp.getPixels(row, 0, w, 0, y, w, 1)
                    for (x in 0 until w) {
                        val c = row[x]
                        bytes[x] = ((((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000).toByte()
                    }
                    z.write(bytes)
                }
            }
            stream(img, "/Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode", packed)
        } else {
            val jpeg = ByteArrayOutputStream(w * h / 4)
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, jpeg)) throw RenderError("Couldn't compress the page.")
            stream(img, "/Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode", jpeg)
        }
        val ops = ByteArrayOutputStream().apply { write("q ${n(widthPt)} 0 0 ${n(heightPt)} 0 0 cm /Im0 Do Q".toByteArray()) }
        stream(content, "", ops)
        obj(page, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${n(widthPt)} ${n(heightPt)}] " +
            "/Resources << /XObject << /Im0 $img 0 R >> >> /Contents $content 0 R >>")
        pageIds.add(page)
        pages++
    }

    override fun close() {
        if (pages == 0) throw RenderError("Nothing to put in the PDF.")
        obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        obj(2, "<< /Type /Pages /Kids [${pageIds.joinToString(" ") { "$it 0 R" }}] /Count $pages >>")
        val xref = out.count
        val total = next
        val sb = StringBuilder("xref\n0 $total\n0000000000 65535 f \n")
        for (i in 1 until total) sb.append(String.format("%010d 00000 n \n", offsets[i] ?: 0L))
        sb.append("trailer\n<< /Size $total /Root 1 0 R /Producer (Printify) >>\nstartxref\n$xref\n%%EOF\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.close()
    }

    private fun obj(id: Int, body: String) {
        offsets[id] = out.count
        out.write("$id 0 obj\n$body\nendobj\n".toByteArray(Charsets.ISO_8859_1))
    }

    private fun stream(id: Int, dict: String, data: ByteArrayOutputStream) {
        offsets[id] = out.count
        out.write("$id 0 obj\n<< $dict /Length ${data.size()} >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
        data.writeTo(out)
        out.write("\nendstream\nendobj\n".toByteArray(Charsets.ISO_8859_1))
    }

    private fun n(v: Float) = String.format(java.util.Locale.US, "%.2f", v)

    private class CountingStream(private val inner: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { inner.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { inner.write(b, off, len); count += len }
        override fun flush() = inner.flush()
        override fun close() = inner.close()
    }
}
