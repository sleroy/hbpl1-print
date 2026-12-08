package io.github.sleroy.hbpl1print

import java.io.OutputStream

/** One job, independent of Android: pages -> raster -> encoder -> sink. */
class PrintPipeline(private val encoder: Hbpl1Encoder) {

    data class Job(
        val geometry: PageGeometry,
        val color: Boolean,
        val pages: List<Int>,
        val copies: Int = 1,
        val options: Hbpl1Encoder.Options = Hbpl1Encoder.Options(),
    ) {
        init {
            require(pages.isNotEmpty()) { "no pages to print" }
            require(copies in 1..99) { "copies must be 1-99" }
        }
    }

    /**
     * @param tee optional copy of the raster fed to the encoder (tests).
     */
    fun run(
        job: Job,
        renderer: BandRenderer,
        sink: OutputStream,
        isCancelled: () -> Boolean = { false },
        tee: OutputStream? = null,
        onProcess: (Process) -> Unit = {},
    ) {
        val writer = RasterWriter(job.geometry, job.color, isCancelled = isCancelled)
        encoder.encode(job.options, sink, onProcess) { encoderIn ->
            val out = if (tee == null) encoderIn else TeeStream(encoderIn, tee)
            repeat(job.copies) {
                for (p in job.pages) writer.writePage(out, p, renderer)
            }
            out.flush()
        }
    }

    private class TeeStream(val a: OutputStream, val b: OutputStream) : OutputStream() {
        override fun write(x: Int) { a.write(x); b.write(x) }
        override fun write(buf: ByteArray, off: Int, len: Int) {
            a.write(buf, off, len); b.write(buf, off, len)
        }
        override fun flush() { a.flush(); b.flush() }
    }
}
