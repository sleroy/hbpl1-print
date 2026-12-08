package io.github.sleroy.hbpl1print

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * End-to-end pipeline tests against a host build of native/foo2hbpl1.c
 * (the exact source cross-compiled into the APK).
 */
class PipelineTest {
    private lateinit var exe: File
    private lateinit var encoder: Hbpl1Encoder

    @Before fun setUp() {
        val path = System.getProperty("hbpl1.hostEncoder")
        assumeTrue("host encoder not built", path != null && File(path).canExecute())
        exe = File(path!!)
        encoder = Hbpl1Encoder(exe)
    }

    /** Text-like stripes, colour blocks and blank margins. */
    private val pattern = BandRenderer { page, top, rows, w, out ->
        for (y in 0 until rows) for (x in 0 until w) {
            val yy = top + y
            out[y * w + x] = when {
                yy < 40 || x < 40 || x > w - 40 -> 0xffffffff.toInt()
                (yy / 12 + page) % 3 == 0 && (x / 7) % 4 != 0 -> 0xff000000.toInt()
                yy in 300..500 -> 0xff000000.toInt() or ((x * 5 and 0xff) shl 16) or
                        ((yy and 0xff) shl 8) or ((x + yy) and 0xff)
                else -> 0xffffffff.toInt()
            }
        }
    }

    private fun normalize(b: ByteArray): String =
        String(b, Charsets.ISO_8859_1).lineSequence()
            .filterNot { it.startsWith("@PJL COMMENT DATE=") || it.startsWith("@PJL COMMENT TIME=") }
            .joinToString("\n")

    private fun runEncoderDirectly(raster: ByteArray, args: List<String>): ByteArray {
        val p = ProcessBuilder(listOf(exe.path) + args).start()
        val w = thread { p.outputStream.use { it.write(raster) } }
        val out = p.inputStream.readBytes()
        w.join(); assertEquals(0, p.waitFor())
        return out
    }

    private fun job(geo: PageGeometry, color: Boolean, pages: List<Int> = listOf(0), copies: Int = 1) =
        PrintPipeline.Job(geo, color, pages, copies, Hbpl1Encoder.Options(1, "Test doc", "tester"))

    private fun printToBytes(job: PrintPipeline.Job, tee: OutputStream? = null): ByteArray {
        val sink = ByteArrayOutputStream()
        PrintPipeline(encoder).run(job, pattern, sink, tee = tee)
        return sink.toByteArray()
    }

    @Test fun pipelineOutputEqualsEncoderOnSameRaster_colour() = assertSameAsDirect(true)

    @Test fun pipelineOutputEqualsEncoderOnSameRaster_mono() = assertSameAsDirect(false)

    private fun assertSameAsDirect(color: Boolean) {
        val j = job(PageGeometry(1200, 900), color, pages = listOf(0, 1), copies = 2)
        val raster = ByteArrayOutputStream()
        val stream = printToBytes(j, tee = raster)
        val pageBytes = Raster.header(1200, 900, color).size + 1200 * 900 * Raster.bytesPerPixel(color)
        assertEquals(4 * pageBytes, raster.size())
        val direct = runEncoderDirectly(raster.toByteArray(), j.options.args())
        assertEquals(normalize(direct), normalize(stream))
        val s = String(stream, Charsets.ISO_8859_1)
        assertTrue(s.startsWith("\u001b%-12345X@PJL SET STRINGCODESET=UTF8\n"))
        assertTrue(s.endsWith("@PJL EOJ\n"))
        assertTrue(s.contains("RENDERMODE=" + if (color) "COLOR" else "GRAYSCALE"))
        assertTrue(s.contains("@JOAU=tester\"") && s.contains("DNAME=Test doc\n"))
    }

    /** head[12] = paper >> 1, from foo2hbpl1's papers[] table. */
    private fun paperCodeOf(stream: ByteArray): Int {
        val sig = bytes(0x43, 0x91, 0xa1, 0x00, 0x92, 0xa1, 0x01, 0x93)
        val i = (0..stream.size - sig.size).first { k -> sig.indices.all { stream[k + it] == sig[it] } }
        return stream[i + 12].toInt() and 0xff
    }

    @Test fun geometryIsRecognisedByPrinterPaperTable() {
        assertEquals(4 shr 1, paperCodeOf(printToBytes(job(PageGeometry.fromMils(8268, 11693), false))))  // A4
        // Android's MediaSize constants are rounded differently (ISO_A4 is
        // 8270x11690 mils -> 4962x7014 px): still within the printer's +-36 px.
        assertEquals(4 shr 1, paperCodeOf(printToBytes(job(PageGeometry.fromMils(8270, 11690), false))))
        assertEquals(0, paperCodeOf(printToBytes(job(PageGeometry.fromMils(8500, 11000), false))))        // Letter
        assertEquals(2 shr 1, paperCodeOf(printToBytes(job(PageGeometry.fromMils(8500, 14000), false))))  // Legal
        assertEquals(30 shr 1, paperCodeOf(printToBytes(job(PageGeometry.fromMils(5827, 8268), false))))  // A5
        assertEquals(510 shr 1, paperCodeOf(printToBytes(job(PageGeometry(1200, 900), false))))           // custom
    }

    @Test fun encoderErrorIsReported() {
        val e = assertThrows(EncodeException::class.java) {
            encoder.encode(Hbpl1Encoder.Options(), ByteArrayOutputStream()) {
                it.write("not a raster".toByteArray())
            }
        }
        assertTrue(e.message!!, e.message!!.contains("exit 1") && e.message!!.contains("Not an acceptable"))
    }

    @Test fun encoderDyingWhileFedReportsEncoderError() {
        // The encoder rejects the header and exits while we are still
        // writing: the job must report the encoder's reason, not EPIPE.
        val e = assertThrows(EncodeException::class.java) {
            encoder.encode(Hbpl1Encoder.Options(), ByteArrayOutputStream()) { out ->
                out.write("P5\n100000 100000\n255\n".toByteArray())
                val chunk = ByteArray(1 shl 20)
                repeat(64) { out.write(chunk) }
            }
        }
        assertTrue(e.message!!, e.message!!.contains("exit 1") && e.message!!.contains("exceeds"))
    }

    @Test fun truncatedRasterIsReported() {
        val e = assertThrows(EncodeException::class.java) {
            encoder.encode(Hbpl1Encoder.Options(), ByteArrayOutputStream()) {
                it.write(Raster.header(100, 100, false)); it.write(ByteArray(500))
            }
        }
        assertTrue(e.message!!, e.message!!.contains("Truncated raster"))
    }

    @Test fun cancellationStopsJob() {
        var bands = 0
        val start = System.nanoTime()
        assertThrows(JobCancelledException::class.java) {
            PrintPipeline(encoder).run(job(PageGeometry.fromMils(8268, 11693), true), pattern,
                ByteArrayOutputStream(), isCancelled = { bands++ >= 3 })
        }
        assertTrue("took too long", System.nanoTime() - start < 10_000_000_000L)
    }

    @Test fun lostPrinterConnectionIsReported() {
        val failing = object : OutputStream() {
            override fun write(b: Int) = throw IOException("Connection reset")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("Connection reset")
        }
        val e = assertThrows(EncodeException::class.java) {
            PrintPipeline(encoder).run(job(PageGeometry.fromMils(8268, 11693), false), pattern, failing)
        }
        assertTrue(e.message!!, e.message!!.startsWith("Printer connection lost"))
    }

    @Test fun rawPortDeliversExactStream() {
        val expected = printToBytes(job(PageGeometry(800, 600), true))
        ServerSocket(0).use { server ->
            var received = ByteArray(0)
            val t = thread { server.accept().use { received = it.getInputStream().readBytes() } }
            RawPort.open("127.0.0.1", server.localPort) { out ->
                PrintPipeline(encoder).run(job(PageGeometry(800, 600), true), pattern, out)
            }
            t.join(10_000)
            assertEquals(normalize(expected), normalize(received))
        }
        assertTrue(RawPort.isReachable("127.0.0.1", ServerSocket(0).use { it.localPort }).not())
    }

    @Test fun jobValidation() {
        assertThrows(IllegalArgumentException::class.java) { job(PageGeometry(10, 10), false, pages = emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { job(PageGeometry(10, 10), false, copies = 0) }
        assertArrayEquals(bytes(1), bytes(1))
    }
}
