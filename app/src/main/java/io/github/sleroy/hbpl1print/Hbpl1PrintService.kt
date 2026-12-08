package io.github.sleroy.hbpl1print

import android.os.Handler
import android.os.Looper
import android.print.PageRange
import android.print.PrintAttributes
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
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
    private val running = ConcurrentHashMap.newKeySet<String>()   // jobs this process owns
    internal val known = ConcurrentHashMap<String, RawPrinter>()

    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        worker = Executors.newSingleThreadExecutor { Thread(it, "hbpl1-job") }
    }

    override fun onConnected() {
        super.onConnected()
        val jobs = activePrintJobs
        Diag.i("service connected, ${jobs.size} active job(s): " +
            jobs.joinToString { "${shortId(it)} ${stateOf(it)}" })
        // A started job we don't own was left behind by a process Android
        // killed mid-job: fail it so it doesn't stay "in progress" forever.
        for (job in jobs) {
            if (job.isStarted && shortId(job) !in running) {
                Diag.w("job ${shortId(job)} was interrupted by a previous process; failing it")
                job.fail(getString(R.string.err_interrupted))
            }
        }
    }

    override fun onDestroy() {
        Diag.i("service destroyed")
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession =
        Hbpl1DiscoverySession(this)

    override fun onRequestCancelPrintJob(job: PrintJob) {
        val id = shortId(job)
        Diag.i("job $id: cancel requested (${stateOf(job)})")
        cancelled += id
        // A queued job that never started can be cancelled right away.
        if (job.isQueued) { job.cancel(); cancelled -= id }
    }

    override fun onPrintJobQueued(job: PrintJob) {
        val id = shortId(job)
        if (!job.isQueued) { Diag.w("job $id delivered but not queued (${stateOf(job)}); ignoring"); return }
        val info = job.info
        val localId = info.printerId?.localId ?: ""
        val printer = known[localId] ?: PrinterStore(this).all().firstOrNull { it.localId == localId }
        val attrs = info.attributes
        val media = attrs.mediaSize
        Diag.i("job $id queued: printer=$localId (${printer?.name ?: "UNKNOWN"}), media=${media?.id} " +
            "${media?.widthMils}x${media?.heightMils} mils, colour=${attrs.colorMode}, copies=${info.copies}, " +
            "pages=${info.pages?.joinToString { "${it.start}-${it.end}" }}")
        if (printer == null) return fail(job, getString(R.string.err_unknown_printer))
        if (media == null) return fail(job, getString(R.string.err_no_media))
        val doc = job.document.data ?: return fail(job, getString(R.string.err_no_document))

        job.start()
        running += id
        val geometry = PageGeometry.fromMils(media.widthMils, media.heightMils)
        val color = attrs.colorMode == PrintAttributes.COLOR_MODE_COLOR
        val ranges = info.pages.orEmpty().map { it.toIntRange() }
        val copies = info.copies.coerceIn(1, 99)
        val label = info.label
        val pdf = File.createTempFile("job", ".pdf", cacheDir)

        worker.execute {
            val result = runCatching {
                val t0 = System.nanoTime()
                // PdfRenderer needs a seekable file; the framework may hand us a pipe.
                doc.use { pfd ->
                    java.io.FileInputStream(pfd.fileDescriptor).use { input ->
                        pdf.outputStream().use { input.copyTo(it) }
                    }
                }
                Diag.i("job $id: document ${pdf.length()} bytes copied in ${(System.nanoTime() - t0) / 1_000_000} ms")
                PdfBandRenderer(pdf, geometry).use { r ->
                    val pages = PageSelection.expand(ranges, r.pageCount)
                    Diag.i("job $id: ${r.pageCount} page(s) in document, printing ${pages.size} x $copies, " +
                        "raster ${geometry.widthPx}x${geometry.heightPx} ${if (color) "CMYK" else "grey"}")
                    val j = PrintPipeline.Job(geometry, color, pages, copies,
                        Hbpl1Encoder.Options(mediaCode = 1, jobName = label, userName = "Android"))
                    JobRunner(encoder(), log = { l, m -> Diag.sink.log(l, "job $id: $m") })
                        .print(printer, j, r, isCancelled = { id in cancelled }) { n, total ->
                            main.post { if (!job.isCancelled) job.setStatus(getString(R.string.status_page, n, total)) }
                        }
                }
            }
            pdf.delete()
            main.post { finish(job, id, result) }
        }
    }

    private fun fail(job: PrintJob, message: String) {
        Diag.e("job ${shortId(job)} failed: $message")
        job.fail(message)
    }

    private fun finish(job: PrintJob, id: String, result: Result<Unit>) {
        cancelled -= id
        running -= id
        val e = result.exceptionOrNull()
        when {
            e == null -> { Diag.i("job $id: completed"); job.complete() }
            e is JobCancelledException -> { Diag.i("job $id: cancelled"); job.cancel() }
            else -> {
                Diag.e("job $id failed", e)
                job.fail(if (e is JobRunner.PrintFailure) e.message else describe(e))
            }
        }
    }

    private fun describe(e: Throwable): String = when (e) {
        is OutOfMemoryError -> getString(R.string.err_memory)
        else -> e.message ?: e.javaClass.simpleName
    }

    internal fun encoder() = Hbpl1Encoder(encoderExecutable(this))

    companion object {
        fun encoderExecutable(ctx: android.content.Context) =
            File(ctx.applicationInfo.nativeLibraryDir, "libfoo2hbpl1.so")

        private fun shortId(job: PrintJob) = job.id.toString().filter { it.isLetterOrDigit() }.takeLast(8)

        private fun stateOf(job: PrintJob) = when {
            job.isQueued -> "queued"
            job.isStarted -> "started"
            job.isBlocked -> "blocked"
            job.isCompleted -> "completed"
            job.isFailed -> "failed"
            job.isCancelled -> "cancelled"
            else -> "unknown"
        }
    }
}

private fun PageRange.toIntRange(): IntRange = start..end
