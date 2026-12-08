package io.github.sleroy.hbpl1print

import java.io.OutputStream

/**
 * Netpbm/PAM raster output in the formats foo2hbpl1 reads:
 * P5 (8-bit gray, 0 = black) for monochrome, P7 CMYK (TUPLTYPE CMYK,
 * 0 = no ink) for colour -- the same formats Ghostscript's pgmraw and
 * pamcmyk32 devices produce for the CUPS driver.
 */
object Raster {
    fun header(width: Int, height: Int, color: Boolean): ByteArray =
        (if (color)
            "P7\nWIDTH $width\nHEIGHT $height\nDEPTH 4\nMAXVAL 255\nTUPLTYPE CMYK\nENDHDR\n"
        else
            "P5\n$width $height\n255\n").toByteArray(Charsets.US_ASCII)

    fun bytesPerPixel(color: Boolean) = if (color) 4 else 1

    /** Luminance, ITU-R BT.601 weights (as Ghostscript's RGB->Gray). */
    fun toGray(argb: IntArray, count: Int, out: ByteArray) {
        for (i in 0 until count) {
            val p = argb[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            out[i] = ((r * 30 + g * 59 + b * 11 + 50) / 100).toByte()
        }
    }

    /**
     * RGB -> CMYK with full black generation and undercolour removal
     * (PostScript's classic conversion): K = 1 - max(R,G,B),
     * C = max - R, M = max - G, Y = max - B.
     */
    fun toCmyk(argb: IntArray, count: Int, out: ByteArray) {
        var o = 0
        for (i in 0 until count) {
            val p = argb[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            val max = maxOf(r, maxOf(g, b))
            out[o++] = (max - r).toByte()
            out[o++] = (max - g).toByte()
            out[o++] = (max - b).toByte()
            out[o++] = (255 - max).toByte()
        }
    }
}

/** Supplies opaque ARGB pixels for a horizontal band of one page. */
fun interface BandRenderer {
    /** Fill [out] with rows [top, top+rows) of [page], [width] pixels each. */
    fun render(page: Int, top: Int, rows: Int, width: Int, out: IntArray)
}

/** Streams pages as a concatenated PNM/PAM sequence, band by band. */
class RasterWriter(
    private val geometry: PageGeometry,
    private val color: Boolean,
    private val bandRows: Int = 256,
    private val isCancelled: () -> Boolean = { false },
) {
    fun writePage(out: OutputStream, page: Int, renderer: BandRenderer) {
        val w = geometry.widthPx
        val h = geometry.heightPx
        val bpp = Raster.bytesPerPixel(color)
        val argb = IntArray(w * bandRows)
        val bytes = ByteArray(w * bandRows * bpp)
        out.write(Raster.header(w, h, color))
        var top = 0
        while (top < h) {
            if (isCancelled()) throw JobCancelledException()
            val rows = minOf(bandRows, h - top)
            renderer.render(page, top, rows, w, argb)
            if (color) Raster.toCmyk(argb, w * rows, bytes)
            else Raster.toGray(argb, w * rows, bytes)
            out.write(bytes, 0, w * rows * bpp)
            top += rows
        }
    }
}

class JobCancelledException : RuntimeException("Print job cancelled")
