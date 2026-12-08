package io.github.sleroy.hbpl1print

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

class EncodeException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * Runs the foo2hbpl1 executable: raster in on stdin, HBPL printer stream
 * out on stdout. Running it as a process (not via JNI) keeps the C code
 * unmodified, keeps its exit() calls away from the app, and keeps its
 * full-page buffer (~280 MB for colour A4) out of the Java heap limit.
 */
class Hbpl1Encoder(private val executable: File) {

    data class Options(
        val mediaCode: Int = 1,        // 1 = plain paper
        val jobName: String? = null,
        val userName: String? = null,
    ) {
        init { require(mediaCode in 1..12) { "media code must be 1-12" } }

        fun args(): List<String> = buildList {
            add("-m"); add(mediaCode.toString())
            PjlText.sanitize(jobName).takeIf { it.isNotEmpty() }
                ?.let { add("-J"); add(it) }
            PjlText.sanitize(userName).takeIf { it.isNotEmpty() }
                ?.let { add("-U"); add(it) }
        }
    }

    /**
     * Encodes everything [feed] writes and copies the printer stream to
     * [sink]. Throws [EncodeException] if the encoder fails, and destroys
     * the process if feeding or the sink fails.
     */
    fun encode(
        options: Options, sink: OutputStream,
        onProcess: (Process) -> Unit = {},
        feed: (OutputStream) -> Unit,
    ) {
        val proc = ProcessBuilder(listOf(executable.path) + options.args())
            .redirectErrorStream(false)
            .start()
        onProcess(proc)

        var copyError: Throwable? = null
        val copier = Thread({
            try {
                proc.inputStream.use { it.copyTo(sink, 64 * 1024) }
                sink.flush()
            } catch (t: Throwable) {
                copyError = t
                proc.destroy()
            }
        }, "hbpl1-copy")
        val stderr = StringBuilder()
        val errReader = Thread({
            // Reading fails with InterruptedIOException when the process is
            // destroyed (cancel, lost connection): that must not crash the app.
            try {
                proc.errorStream.bufferedReader().useLines { lines ->
                    lines.forEach { if (stderr.length < 4000) stderr.appendLine(it) }
                }
            } catch (_: java.io.IOException) {
            }
        }, "hbpl1-stderr")
        copier.start(); errReader.start()

        try {
            proc.outputStream.buffered(256 * 1024).use { feed(it) }
        } catch (t: Throwable) {
            if (t is JobCancelledException) {
                proc.destroy()
                copier.join(5000); errReader.join(5000)
                throw t
            }
            // A write error usually means the encoder exited: report its
            // status and message rather than "Broken pipe".
            val exited = t is java.io.IOException && proc.waitFor(5, TimeUnit.SECONDS)
            if (!exited) proc.destroy()
            copier.join(5000); errReader.join(5000)
            if (exited && proc.exitValue() != 0) {
                throw EncodeException(
                    "Encoder failed (exit ${proc.exitValue()}): ${stderr.toString().trim()}", t)
            }
            copyError?.let { throw EncodeException("Printer connection lost: ${it.message}", it) }
            throw EncodeException("Rendering failed: ${t.message}", t)
        }

        if (!proc.waitFor(10, TimeUnit.MINUTES)) {
            proc.destroyForcibly()
            throw EncodeException("Encoder timed out")
        }
        copier.join(); errReader.join()
        copyError?.let { throw EncodeException("Printer connection lost: ${it.message}", it) }
        val rc = proc.exitValue()
        if (rc != 0) {
            throw EncodeException("Encoder failed (exit $rc): ${stderr.toString().trim()}")
        }
    }
}

/** Raw "AppSocket / JetDirect" connection to the printer's port 9100. */
object RawPort {
    const val DEFAULT_PORT = 9100

    fun <T> open(
        host: String, port: Int, timeoutMs: Int = 8000,
        onConnected: (Socket) -> Unit = {},
        block: (OutputStream) -> T,
    ): T =
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.tcpNoDelay = false
            onConnected(s)
            // The printer may send status bytes back; drain them so it never blocks.
            val drain = Thread({ drainQuietly(s.getInputStream()) }, "hbpl1-drain")
            drain.isDaemon = true
            drain.start()
            val out = s.getOutputStream().buffered(64 * 1024)
            val result = block(out)
            out.flush()
            s.shutdownOutput()
            result
        }

    fun isReachable(host: String, port: Int, timeoutMs: Int = 2000): Boolean =
        try {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            true
        } catch (_: Exception) {
            false
        }

    private fun drainQuietly(input: InputStream) {
        try {
            val buf = ByteArray(1024)
            while (input.read(buf) >= 0) { /* discard */ }
        } catch (_: Exception) {
        }
    }
}
