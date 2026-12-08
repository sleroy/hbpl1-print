package io.github.sleroy.hbpl1print

import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Append-only text log bounded on disk: when the current file would pass
 * [maxBytes] it becomes the ".1" file (replacing the older one), so the
 * log never takes more than 2 x [maxBytes].
 */
class RotatingLog(
    private val dir: File,
    private val maxBytes: Long = 256 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val current = File(dir, "hbpl1.log")
    private val previous = File(dir, "hbpl1.log.1")
    private val maxLine = minOf(8 * 1024L, maxBytes / 2).toInt()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)

    @Synchronized
    fun append(level: Char, tag: String, message: String, error: Throwable? = null) {
        val body = buildString {
            append(message)
            if (error != null) append('\n').append(stackOf(error))
        }
        var line = "${fmt.format(Date(clock()))} $level/$tag: $body\n"
        if (line.length > maxLine) line = line.take(maxLine - 16) + "…[truncated]\n"
        val bytes = line.toByteArray(Charsets.UTF_8)
        try {
            dir.mkdirs()
            if (current.length() + bytes.size > maxBytes) {
                previous.delete()
                current.renameTo(previous)
            }
            current.appendBytes(bytes)
        } catch (_: Exception) {
            // Logging must never break printing (e.g. disk full).
        }
    }

    @Synchronized
    fun readAll(): String =
        listOf(previous, current).filter { it.isFile }.joinToString("") { it.readText() }

    fun totalBytes(): Long = current.length() + previous.length()

    private fun stackOf(t: Throwable): String =
        StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString().take(4000)
}

/** Log callback for the Android-free job code. */
fun interface LogSink {
    fun log(level: Char, message: String)
}

/**
 * Calls [onStall] once if [progress] is not called for [timeoutMs]
 * (e.g. the printer stops reading, the encoder hangs).
 */
class StallWatchdog(
    private val timeoutMs: Long,
    private val onStall: (String) -> Unit,
) : Closeable {
    @Volatile private var last = System.nanoTime()
    @Volatile private var stage = "starting"
    @Volatile var stalledStage: String? = null
        private set
    @Volatile private var running = true

    private val thread = Thread({
        val tick = (timeoutMs / 4).coerceIn(50, 1000)
        while (running) {
            try { Thread.sleep(tick) } catch (_: InterruptedException) { return@Thread }
            if (running && stalledStage == null &&
                (System.nanoTime() - last) / 1_000_000 > timeoutMs
            ) {
                stalledStage = stage
                runCatching { onStall(stage) }
            }
        }
    }, "hbpl1-watchdog").apply { isDaemon = true; start() }

    fun progress(stage: String? = null) {
        last = System.nanoTime()
        if (stage != null) this.stage = stage
    }

    override fun close() {
        running = false
        thread.interrupt()
    }
}

/** Counts bytes and reports progress for every write. */
class ProgressOutputStream(private val out: OutputStream, private val onWrite: (Long) -> Unit) : OutputStream() {
    var count = 0L
        private set

    override fun write(b: Int) { out.write(b); count++; onWrite(count) }
    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len; onWrite(count) }
    override fun flush() = out.flush()
    override fun close() = out.close()
}
