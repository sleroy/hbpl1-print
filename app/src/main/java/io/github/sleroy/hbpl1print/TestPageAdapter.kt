package io.github.sleroy.hbpl1print

import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.pdf.PrintedPdfDocument
import android.content.Context
import java.io.FileOutputStream
import java.text.DateFormat
import java.util.Date

/** One-page test page: text, primary/secondary colour patches, grey ramp. */
class TestPageAdapter(private val context: Context) : PrintDocumentAdapter() {
    private var attributes: PrintAttributes? = null

    override fun onLayout(
        old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal,
        callback: LayoutResultCallback, extras: Bundle?,
    ) {
        if (cancel.isCanceled) { callback.onLayoutCancelled(); return }
        attributes = new
        val info = PrintDocumentInfo.Builder("hbpl1-test-page.pdf")
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(1)
            .build()
        callback.onLayoutFinished(info, old != new)
    }

    override fun onWrite(
        pages: Array<out PageRange>, destination: ParcelFileDescriptor,
        cancel: CancellationSignal, callback: WriteResultCallback,
    ) {
        val doc = PrintedPdfDocument(context, attributes ?: return callback.onWriteFailed("no layout"))
        try {
            val page = doc.startPage(0)
            val c = page.canvas
            val w = c.width.toFloat()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.textSize = 22f; p.isFakeBoldText = true
            c.drawText(context.getString(R.string.app_name) + " test page", 36f, 60f, p)
            p.textSize = 11f; p.isFakeBoldText = false
            val lines = listOf(
                DateFormat.getDateTimeInstance().format(Date()),
                "Paper: ${attributes?.mediaSize?.id}  Colour: " +
                    if (attributes?.colorMode == PrintAttributes.COLOR_MODE_COLOR) "colour" else "mono",
                "If the colour patches print as labelled, colour output is correct.",
            )
            lines.forEachIndexed { i, s -> c.drawText(s, 36f, 90f + i * 16f, p) }

            val patches = listOf(
                Color.CYAN to "C", Color.MAGENTA to "M", Color.YELLOW to "Y", Color.BLACK to "K",
                Color.RED to "R", Color.GREEN to "G", Color.BLUE to "B",
            )
            val size = (w - 72f) / patches.size
            patches.forEachIndexed { i, (col, label) ->
                p.color = col
                c.drawRect(36f + i * size, 160f, 36f + (i + 1) * size - 4f, 160f + size, p)
                p.color = Color.BLACK
                c.drawText(label, 36f + i * size + 4f, 160f + size + 14f, p)
            }
            val steps = 11
            val sw = (w - 72f) / steps
            for (i in 0 until steps) {
                val v = 255 - i * 255 / (steps - 1)
                p.color = Color.rgb(v, v, v)
                c.drawRect(36f + i * sw, 260f + size, 36f + (i + 1) * sw, 300f + size, p)
            }
            p.color = Color.BLACK; p.style = Paint.Style.STROKE; p.strokeWidth = 0.5f
            c.drawRect(36f, 260f + size, w - 36f, 300f + size, p)
            doc.finishPage(page)
            FileOutputStream(destination.fileDescriptor).use { doc.writeTo(it) }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: Exception) {
            callback.onWriteFailed(e.message)
        } finally {
            doc.close()
        }
    }
}
