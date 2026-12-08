package io.github.sleroy.hbpl1print

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/** Setup screen: add printers by IP, test reachability, open print settings. */
class MainActivity : Activity() {

    private lateinit var store: PrinterStore
    private lateinit var list: LinearLayout
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = PrinterStore(this)
        list = findViewById(R.id.printer_list)

        val name = findViewById<EditText>(R.id.name)
        val host = findViewById<EditText>(R.id.host)
        val port = findViewById<EditText>(R.id.port)

        findViewById<Button>(R.id.add).setOnClickListener {
            try {
                store.add(RawPrinter.validate(name.text.toString(), host.text.toString(), port.text.toString()))
                name.text.clear(); host.text.clear()
                refresh()
                toast(getString(R.string.added))
            } catch (e: IllegalArgumentException) {
                toast(e.message ?: "")
            }
        }
        findViewById<Button>(R.id.test).setOnClickListener {
            val p = try {
                RawPrinter.validate(name.text.toString(), host.text.toString(), port.text.toString())
            } catch (e: IllegalArgumentException) { toast(e.message ?: ""); return@setOnClickListener }
            probe(p)
        }
        findViewById<Button>(R.id.open_settings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_PRINT_SETTINGS))
        }
        findViewById<Button>(R.id.test_page).setOnClickListener {
            (getSystemService(PRINT_SERVICE) as android.print.PrintManager)
                .print(getString(R.string.test_page_job), TestPageAdapter(this), null)
        }
        findViewById<Button>(R.id.share_log).setOnClickListener { shareLog() }
        val paper = findViewById<android.widget.RadioGroup>(R.id.paper)
        paper.check(when (store.paperDefault) {
            PaperDefault.A4 -> R.id.paper_a4
            PaperDefault.LETTER -> R.id.paper_letter
            else -> R.id.paper_auto
        })
        paper.setOnCheckedChangeListener { _, id ->
            store.paperDefault = when (id) {
                R.id.paper_a4 -> PaperDefault.A4
                R.id.paper_letter -> PaperDefault.LETTER
                else -> PaperDefault.AUTO
            }
            Diag.i("default paper set to ${store.paperDefault}")
        }
        refresh()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun refresh() {
        list.removeAllViews()
        val printers = store.all()
        findViewById<View>(R.id.empty).visibility = if (printers.isEmpty()) View.VISIBLE else View.GONE
        for (p in printers) {
            val row = layoutInflater.inflate(R.layout.row_printer, list, false)
            row.findViewById<TextView>(R.id.row_name).text = p.name
            row.findViewById<TextView>(R.id.row_addr).text = p.localId
            row.findViewById<Button>(R.id.row_test).setOnClickListener { probe(p) }
            row.findViewById<Button>(R.id.row_remove).setOnClickListener {
                store.remove(p.localId); refresh()
            }
            list.addView(row)
        }
    }

    private fun probe(p: RawPrinter) {
        toast(getString(R.string.testing, p.localId))
        io.execute {
            val ok = RawPort.isReachable(p.host, p.port, 3000)
            runOnUiThread {
                if (!isDestroyed) toast(getString(if (ok) R.string.reachable else R.string.unreachable, p.localId))
            }
        }
    }

    /** Writes the diagnostic report (one bounded file, overwritten) and shares it. */
    private fun shareLog() {
        io.execute {
            val result = runCatching {
                val dir = java.io.File(cacheDir, "diag").apply { mkdirs() }
                val file = java.io.File(dir, "hbpl1-print-diagnostics.txt")
                file.writeText(Diag.report(this))
                androidx.core.content.FileProvider.getUriForFile(this, "$packageName.diag", file)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                result.onSuccess { uri ->
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.share_log_subject))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(send, getString(R.string.share_log)))
                }.onFailure { toast(it.message ?: it.javaClass.simpleName) }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
