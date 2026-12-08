package io.github.sleroy.hbpl1print

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference

/**
 * One print job, independent of Android: connect, render, encode, send.
 * Every stage is logged, and a watchdog aborts the job if nothing moves
 * for [stallMs], so a job can never hang "in progress" forever.
 */
class JobRunner(
    private val encoder: Hbpl1Encoder,
    private val stallMs: Long = 90_000,
    private val log: LogSink = LogSink { _, _ -> },
) {
    /** A failure with a message meant for the user. */
    class PrintFailure(message: String, cause: Throwable? = null) : Exception(message, cause)

    fun print(
        printer: RawPrinter,
        job: PrintPipeline.Job,
        renderer: BandRenderer,
        isCancelled: () -> Boolean = { false },
        onPage: (page: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val socket = AtomicReference<Socket?>()
        val process = AtomicReference<Process?>()
        val sent = java.util.concurrent.atomic.AtomicLong()
        val total = job.pages.size * job.copies
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000

        val watchdog = StallWatchdog(stallMs) { stage ->
            log.log('W', "no progress for ${stallMs / 1000} s while $stage, ${sent.get()} bytes accepted by the printer: aborting job")
            runCatching { socket.get()?.close() }
            process.get()?.destroyForcibly()
        }
        watchdog.use { wd ->
            try {
                wd.progress("connecting to ${printer.localId}")
                log.log('I', "connecting to ${printer.localId}")
                RawPort.open(printer.host, printer.port, onConnected = {
                    socket.set(it)
                    log.log('I', "connected to ${it.inetAddress.hostAddress}:${it.port} in ${ms()} ms")
                }) { sink ->
                    val counting = ProgressOutputStream(sink) { sent.set(it); wd.progress() }
                    var page = 0
                    val tracked = BandRenderer { p, top, rows, w, out ->
                        if (top == 0) {
                            page++
                            wd.progress("rendering page $page/$total")
                            log.log('I', "page $page/$total (document page ${p + 1}) at ${ms()} ms, ${counting.count} bytes sent")
                            onPage(page, total)
                        }
                        renderer.render(p, top, rows, w, out)
                        wd.progress()
                    }
                    PrintPipeline(encoder).run(job, tracked, counting, isCancelled,
                        onProcess = { process.set(it) })
                    wd.progress("finishing")
                    log.log('I', "sent ${counting.count} bytes in ${ms()} ms")
                }
            } catch (e: JobCancelledException) {
                log.log('I', "cancelled at ${ms()} ms")
                throw e
            } catch (e: Throwable) {
                val stalled = wd.stalledStage
                val failure = when {
                    stalled != null -> PrintFailure(
                        "The printer stopped responding (no progress for ${stallMs / 1000} s at $stalled; " +
                            "${sent.get() / 1024} KB accepted)", e)
                    e is SocketTimeoutException || e is ConnectException || e is NoRouteToHostException ->
                        PrintFailure("Can't connect to the printer at ${printer.localId}. Is it on and on the same network?", e)
                    e is UnknownHostException -> PrintFailure("Printer address ${printer.host} not found", e)
                    e is OutOfMemoryError -> PrintFailure("Not enough memory to render this page", e)
                    e is EncodeException -> PrintFailure(e.message ?: "Encoder failed", e)
                    e is PrintFailure -> e
                    else -> PrintFailure(e.message ?: e.javaClass.simpleName, e)
                }
                log.log('E', "failed at ${ms()} ms: ${failure.message} [${e.javaClass.simpleName}: ${e.message}]")
                throw failure
            }
        }
    }
}
