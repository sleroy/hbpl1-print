package io.github.sleroy.hbpl1print

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.net.StandardSocketOptions
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class RotatingLogTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun staysWithinTwiceTheLimit() {
        val log = RotatingLog(tmp.root, maxBytes = 4096)
        repeat(5000) { log.append('I', "test", "line $it " + "x".repeat(40)) }
        assertTrue("total ${log.totalBytes()}", log.totalBytes() <= 2 * 4096)
        val text = log.readAll()
        assertTrue(text.contains("line 4999 "))
        assertTrue(!text.contains("line 10 "))
        // Older file first, then current: chronological order.
        assertTrue(text.indexOf("line 4999 ") > text.indexOf("line 4900 "))
    }

    @Test fun hugeMessageIsTruncated() {
        val log = RotatingLog(tmp.root, maxBytes = 4096)
        log.append('E', "t", "y".repeat(100_000))
        assertTrue(log.totalBytes() <= 4096)
        assertTrue(log.readAll().contains("…[truncated]"))
    }

    @Test fun throwableStackIsRecorded() {
        val log = RotatingLog(tmp.root)
        log.append('E', "t", "failed", IllegalStateException("boom"))
        val text = log.readAll()
        assertTrue(text.contains("E/t: failed") && text.contains("IllegalStateException: boom"))
    }

    @Test fun survivesMissingDirectory() {
        val dir = File(tmp.root, "a/b")
        RotatingLog(dir).append('I', "t", "hello")
        assertTrue(File(dir, "hbpl1.log").readText().contains("hello"))
    }
}

class StallWatchdogTest {
    @Test fun firesWhenNoProgress() {
        val stage = AtomicReference<String?>()
        StallWatchdog(300, { stage.set(it) }).use { wd ->
            wd.progress("sending")
            Thread.sleep(900)
            assertEquals("sending", stage.get())
            assertEquals("sending", wd.stalledStage)
        }
    }

    @Test fun quietWhileProgressing() {
        val stage = AtomicReference<String?>()
        StallWatchdog(300, { stage.set(it) }).use { wd ->
            repeat(10) { wd.progress(); Thread.sleep(100) }
            assertNull(stage.get()); assertNull(wd.stalledStage)
        }
    }
}

class JobRunnerTest {
    private val exe = System.getProperty("hbpl1.hostEncoder")?.let(::File)

    private val white = BandRenderer { _, _, rows, w, out -> out.fill(-1, 0, w * rows) }

    /** Incompressible content: megabytes of printer stream, more than socket buffers hold. */
    private val noise = BandRenderer { p, top, rows, w, out ->
        var x = (p * 7919 + top) * 2654435761L.toInt() or 1
        for (i in 0 until w * rows) {
            x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
            out[i] = x or (0xff shl 24)
        }
    }

    private fun job() = PrintPipeline.Job(PageGeometry(2400, 3000), true, listOf(0, 1))

    @Test fun printerThatNeverReadsFailsWithStallMessage() {
        assumeTrue(exe?.canExecute() == true)
        val lines = mutableListOf<String>()
        ServerSocket().use { server ->
            server.setOption(StandardSocketOptions.SO_RCVBUF, 4096)
            server.bind(null)
            val held = mutableListOf<java.net.Socket>()
            val acceptor = thread { held += server.accept() }   // accept, never read
            val runner = JobRunner(Hbpl1Encoder(exe!!), stallMs = 1500) { l, m -> synchronized(lines) { lines += "$l $m" } }
            val start = System.nanoTime()
            val e = assertThrows(JobRunner.PrintFailure::class.java) {
                runner.print(RawPrinter("p", "127.0.0.1", server.localPort), job(), noise)
            }
            val secs = (System.nanoTime() - start) / 1e9
            assertTrue("took $secs s", secs < 15)
            assertTrue(e.message!!, e.message!!.startsWith("The printer stopped responding"))
            acceptor.join(1000); held.forEach { it.close() }
        }
        assertTrue(lines.toString(), lines.any { it.contains("connected") })
        assertTrue(lines.toString(), lines.any { it.startsWith("W") && it.contains("no progress") })
    }

    @Test fun successLogsEachStage() {
        assumeTrue(exe?.canExecute() == true)
        val lines = mutableListOf<String>()
        ServerSocket(0).use { server ->
            var n = 0
            val t = thread { server.accept().use { n = it.getInputStream().readBytes().size } }
            val pages = mutableListOf<Pair<Int, Int>>()
            JobRunner(Hbpl1Encoder(exe!!)) { l, m -> lines += "$l $m" }
                .print(RawPrinter("p", "127.0.0.1", server.localPort), job(), white,
                    onPage = { p, total -> pages += p to total })
            t.join(10_000)
            assertTrue(n > 1000)
            assertEquals(listOf(1 to 2, 2 to 2), pages)
        }
        val all = lines.joinToString("\n")
        listOf("connecting to 127.0.0.1", "connected", "page 1/2", "page 2/2", "sent").forEach {
            assertTrue("missing '$it' in\n$all", all.contains(it))
        }
    }

    @Test fun unreachablePrinterFailsFast() {
        val port = ServerSocket(0).use { it.localPort }    // closed port
        val start = System.nanoTime()
        val e = assertThrows(JobRunner.PrintFailure::class.java) {
            JobRunner(Hbpl1Encoder(File("/nonexistent"))).print(RawPrinter("p", "127.0.0.1", port), job(), white)
        }
        assertTrue((System.nanoTime() - start) / 1e9 < 10)
        assertTrue(e.message!!, e.message!!.startsWith("Can't connect to the printer"))
    }
}
