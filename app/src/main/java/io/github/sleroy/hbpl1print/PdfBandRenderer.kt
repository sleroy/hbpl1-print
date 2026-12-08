package io.github.sleroy.hbpl1print

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File

/**
 * Renders PDF pages into printer-resolution bands with [PdfRenderer].
 * Only one band (width x [bandRows] ARGB) is in the Java heap at a time.
 * Landscape pages are rotated 90 degrees: the printer always feeds portrait.
 */
class PdfBandRenderer(
    pdf: File,
    private val geometry: PageGeometry,
    bandRows: Int = 256,
) : BandRenderer, Closeable {

    private val fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private val bitmap = Bitmap.createBitmap(geometry.widthPx, bandRows, Bitmap.Config.ARGB_8888)
    private var page: PdfRenderer.Page? = null
    private val matrix = Matrix()

    val pageCount: Int get() = renderer.pageCount

    override fun render(page: Int, top: Int, rows: Int, width: Int, out: IntArray) {
        val p = open(page)
        val w = geometry.widthPx.toFloat()
        val h = geometry.heightPx.toFloat()
        matrix.reset()
        if (p.width > p.height) {
            // (x, y) -> (W - y*sy, x*sx): page top edge lands on the right.
            matrix.setScale(h / p.width, w / p.height)
            matrix.postRotate(90f)
            matrix.postTranslate(w, 0f)
        } else {
            matrix.setScale(w / p.width, h / p.height)
        }
        matrix.postTranslate(0f, -top.toFloat())
        bitmap.eraseColor(Color.WHITE)
        p.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
        bitmap.getPixels(out, 0, width, 0, 0, width, rows)
    }

    private fun open(index: Int): PdfRenderer.Page {
        page?.let { if (it.index == index) return it; it.close() }
        return renderer.openPage(index).also { page = it }
    }

    override fun close() {
        page?.close(); page = null
        renderer.close()
        fd.close()
        bitmap.recycle()
    }
}
