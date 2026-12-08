package io.github.sleroy.hbpl1print

import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Runs on a device/emulator: the cross-compiled encoder, PdfRenderer
 * rasterisation and the raw-port transport, end to end.
 *
 * Artifacts for host-side verification (tools/verify-device.sh) are left
 * in the app's files/verify directory.
 */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private lateinit var encoder: Hbpl1Encoder
    private val outDir = File(ctx.filesDir, "verify").apply { mkdirs() }

    private val a4 = PageGeometry.fromMils(8268, 11693)

    @Before fun setUp() {
        val exe = Hbpl1PrintService.encoderExecutable(ctx)
        assertTrue("encoder missing: $exe", exe.isFile)
        assertTrue("encoder not executable: $exe", exe.canExecute())
        encoder = Hbpl1Encoder(exe)
    }

    /** A4 (595x842 pt) or A4 landscape PDF: red square at the page's top-left. */
    private fun pdf(name: String, landscape: Boolean = false, pages: Int = 1): File {
        val f = File(ctx.cacheDir, name)
        val doc = PdfDocument()
        val (w, h) = if (landscape) 842 to 595 else 595 to 842
        repeat(pages) { i ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, i + 1).create())
            val c = page.canvas
            val p = Paint()
            p.color = Color.RED; c.drawRect(0f, 0f, 72f, 72f, p)           // 1 inch
            p.color = Color.BLUE; c.drawRect(w - 72f, h - 72f, w.toFloat(), h.toFloat(), p)
            p.color = Color.BLACK; p.textSize = 24f
            c.drawText("HBPL1 device test page ${i + 1}", 100f, 300f, p)
            doc.finishPage(page)
        }
        f.outputStream().use { doc.writeTo(it) }
        doc.close()
        return f
    }

    private fun job(geo: PageGeometry, color: Boolean, pages: List<Int> = listOf(0)) =
        PrintPipeline.Job(geo, color, pages, 1, Hbpl1Encoder.Options(1, "device test", "android"))

    /** CMYK of pixel (x, y) in a single-page P7 raster. */
    private fun cmykAt(raster: ByteArray, geo: PageGeometry, x: Int, y: Int): List<Int> {
        val hdr = Raster.header(geo.widthPx, geo.heightPx, true).size
        val o = hdr + (y * geo.widthPx + x) * 4
        return (0..3).map { raster[o + it].toInt() and 0xff }
    }

    @Test fun encoderRunsOnDevice() {
        val p = ProcessBuilder(Hbpl1PrintService.encoderExecutable(ctx).path, "-V").start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor())
        assertTrue(out, out.contains("foo2hbpl1.c"))
    }

    @Test fun portraitA4ColourPageEndToEnd() {
        val raster = ByteArrayOutputStream()
        val stream = ByteArrayOutputStream()
        PdfBandRenderer(pdf("portrait.pdf"), a4).use { r ->
            PrintPipeline(encoder).run(job(a4, true), r, stream, tee = raster)
        }
        val ras = raster.toByteArray()
        assertEquals(Raster.header(4961, 7016, true).size + 4961 * 7016 * 4, ras.size)
        // 1 inch = 600 px: red square covers (0..599, 0..599); blue the opposite corner.
        assertEquals(listOf(0, 255, 255, 0), cmykAt(ras, a4, 300, 300))   // red = M+Y
        assertEquals(listOf(0, 0, 0, 0), cmykAt(ras, a4, 700, 700))       // paper white
        assertEquals(listOf(255, 255, 0, 0), cmykAt(ras, a4, 4961 - 300, 7016 - 300)) // blue = C+M
        File(outDir, "portrait.pam").writeBytes(ras)
        File(outDir, "portrait.hbpl").writeBytes(stream.toByteArray())
        val s = String(stream.toByteArray(), Charsets.ISO_8859_1)
        assertTrue(s.startsWith("\u001b%-12345X@PJL") && s.endsWith("@PJL EOJ\n"))
        assertTrue(s.contains("RENDERMODE=COLOR"))
    }

    @Test fun landscapePageIsRotatedOntoPortraitPaper() {
        val raster = ByteArrayOutputStream()
        PdfBandRenderer(pdf("landscape.pdf", landscape = true), a4).use { r ->
            PrintPipeline(encoder).run(job(a4, true), r, ByteArrayOutputStream(), tee = raster)
        }
        val ras = raster.toByteArray()
        // Page top-left (red) lands at the raster's top-right; bottom-right (blue) at bottom-left.
        assertEquals(listOf(0, 255, 255, 0), cmykAt(ras, a4, 4961 - 300, 300))
        assertEquals(listOf(255, 255, 0, 0), cmykAt(ras, a4, 300, 7016 - 300))
        assertEquals(listOf(0, 0, 0, 0), cmykAt(ras, a4, 300, 300))
    }

    @Test fun monoMultiPageSelection() {
        val raster = ByteArrayOutputStream()
        val stream = ByteArrayOutputStream()
        PdfBandRenderer(pdf("three.pdf", pages = 3), a4).use { r ->
            val pages = PageSelection.expand(listOf(0..0, 2..2), r.pageCount)
            assertEquals(listOf(0, 2), pages)
            PrintPipeline(encoder).run(job(a4, false, pages), r, stream, tee = raster)
        }
        assertEquals(2 * (Raster.header(4961, 7016, false).size + 4961 * 7016), raster.size())
        File(outDir, "mono2.pgm").writeBytes(raster.toByteArray())
        File(outDir, "mono2.hbpl").writeBytes(stream.toByteArray())
        assertTrue(String(stream.toByteArray(), Charsets.ISO_8859_1).contains("RENDERMODE=GRAYSCALE"))
    }

    @Test fun cancellationOnDevice() {
        var bands = 0
        PdfBandRenderer(pdf("cancel.pdf"), a4).use { r ->
            assertThrows(JobCancelledException::class.java) {
                PrintPipeline(encoder).run(job(a4, true), r, ByteArrayOutputStream(),
                    isCancelled = { bands++ >= 5 })
            }
        }
    }

    @Test fun rawPortOnDevice() {
        ServerSocket(0).use { server ->
            var got = 0L
            val t = thread { server.accept().use { got = it.getInputStream().readBytes().size.toLong() } }
            PdfBandRenderer(pdf("socket.pdf"), a4).use { r ->
                RawPort.open("127.0.0.1", server.localPort) { out ->
                    PrintPipeline(encoder).run(job(a4, false), r, out)
                }
            }
            t.join(20_000)
            assertTrue("received $got bytes", got > 10_000)
        }
    }

    @Test fun printServiceIsDeclared() {
        val hits = ctx.packageManager.queryIntentServices(
            Intent("android.printservice.PrintService").setPackage(ctx.packageName), 0)
        assertEquals(1, hits.size)
        assertEquals("android.permission.BIND_PRINT_SERVICE", hits[0].serviceInfo.permission)
    }

    /**
     * Sends one real page to a printer. Only runs when asked:
     *   -e printerHost 192.168.0.251 [-e printerPort 9100]
     */
    @Test fun realPrinterTestPage() {
        val host = args.getString("printerHost")
        assumeTrue("no printerHost argument", !host.isNullOrBlank())
        val port = args.getString("printerPort")?.toInt() ?: RawPort.DEFAULT_PORT
        PdfBandRenderer(pdf("real.pdf"), a4).use { r ->
            RawPort.open(host!!, port) { out -> PrintPipeline(encoder).run(job(a4, true), r, out) }
        }
    }
}
