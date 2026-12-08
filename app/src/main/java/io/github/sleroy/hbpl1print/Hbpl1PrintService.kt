package io.github.sleroy.hbpl1print

import android.os.Handler
import android.os.Looper
import android.print.PageRange
import android.print.PrintAttributes
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Android print service for HBPL v1 printers. The system print UI hands
 * us a PDF; we rasterise it at 600 dpi, encode it with foo2hbpl1 and send
 * it to the printer's raw port 9100. No computer is involved.
 */
class Hbpl1PrintService : PrintService() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var worker: ExecutorService      // one job at a time: printers are serial
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    internal val known = ConcurrentHashMap<String, RawPrinter>()

    override fun onCreate() {
        super.onCreate()
        worker = Executors.newSingleThreadExecutor { Thread(it, "hbpl1-job") }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession =
        Hbpl1DiscoverySession(this)

    override fun onRequestCancelPrintJob(job: PrintJob) {
        val id = job.id.toString()
        cancelled += id
        // A queued job that never started can be cancelled right away.
        if (job.isQueued) { job.cancel(); cancelled -= id }
    }

    override fun onPrintJobQueued(job: PrintJob) {
        if (!job.isQueued) return
        val info = job.info
        val printer = known[info.printerId?.localId ?: ""]
            ?: PrinterStore(this).all().firstOrNull { it.localId == info.printerId?.localId }
        if (printer == null) { job.fail(getString(R.string.err_unknown_printer)); return }
        val attrs = info.attributes
        val media = attrs.mediaSize
            ?: run { job.fail(getString(R.string.err_no_media)); return }
        val doc = job.document.data
            ?: run { job.fail(getString(R.string.err_no_document)); return }

        job.start()
        val id = job.id.toString()
        val geometry = PageGeometry.fromMils(media.widthMils, media.heightMils)
        val color = attrs.colorMode == PrintAttributes.COLOR_MODE_COLOR
        val ranges = info.pages.orEmpty().map { it.toIntRange() }
        val copies = info.copies.coerceIn(1, 99)
        val label = info.label
        val pdf = File.createTempFile("job", ".pdf", cacheDir)

        worker.execute {
            val result = runCatching {
                // PdfRenderer needs a seekable file; the framework may hand us a pipe.
                doc.use { pfd ->
                    java.io.FileInputStream(pfd.fileDescriptor).use { input ->
                        pdf.outputStream().use { input.copyTo(it) }
                    }
                }
                PdfBandRenderer(pdf, geometry).use { r ->
                    val pages = PageSelection.expand(ranges, r.pageCount)
                    val j = PrintPipeline.Job(geometry, color, pages, copies,
                        Hbpl1Encoder.Options(mediaCode = 1, jobName = label, userName = "Android"))
                    var done = 0
                    val total = pages.size * copies
                    val progress = BandRenderer { page, top, rows, w, out ->
                        if (top == 0) {
                            val n = ++done
                            main.post { job.setStatus(getString(R.string.status_page, n, total)) }
                        }
                        r.render(page, top, rows, w, out)
                    }
                    RawPort.open(printer.host, printer.port) { sink ->
                        PrintPipeline(encoder()).run(j, progress, sink, isCancelled = { id in cancelled })
                    }
                }
            }
            pdf.delete()
            main.post { finish(job, id, result) }
        }
    }

    private fun finish(job: PrintJob, id: String, result: Result<Unit>) {
        cancelled -= id
        val e = result.exceptionOrNull()
        when {
            e == null -> job.complete()
            e is JobCancelledException -> job.cancel()
            else -> {
                Log.w(TAG, "print job failed", e)
                job.fail(describe(e))
            }
        }
    }

    private fun describe(e: Throwable): String = when (e) {
        is java.net.SocketTimeoutException, is java.net.ConnectException,
        is java.net.NoRouteToHostException -> getString(R.string.err_unreachable)
        is java.net.UnknownHostException -> getString(R.string.err_unknown_host)
        is OutOfMemoryError -> getString(R.string.err_memory)
        else -> e.message ?: e.javaClass.simpleName
    }

    internal fun encoder() = Hbpl1Encoder(encoderExecutable(this))

    companion object {
        private const val TAG = "Hbpl1Print"

        fun encoderExecutable(ctx: android.content.Context) =
            File(ctx.applicationInfo.nativeLibraryDir, "libfoo2hbpl1.so")
    }
}

private fun PageRange.toIntRange(): IntRange = start..end
