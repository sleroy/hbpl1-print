package io.github.sleroy.hbpl1print

import android.content.Context

/** A printer reachable on a raw TCP port. [localId] is stable: host:port. */
data class RawPrinter(val name: String, val host: String, val port: Int = RawPort.DEFAULT_PORT) {
    val localId: String get() = "$host:$port"

    companion object {
        private val HOST = Regex("""^[A-Za-z0-9.\-:\[\]%]{1,253}$""")

        fun validate(name: String, host: String, port: String): RawPrinter {
            val h = host.trim()
            require(HOST.matches(h)) { "Enter the printer's IP address or host name" }
            val p = port.trim().ifEmpty { RawPort.DEFAULT_PORT.toString() }.toIntOrNull()
            require(p != null && p in 1..65535) { "Port must be 1-65535" }
            val n = name.trim().ifEmpty { "Printer at $h" }.take(80)
            return RawPrinter(n, h, p)
        }
    }
}

/** Printers added by hand (for networks where discovery doesn't work). */
class PrinterStore(context: Context) {
    private val prefs = context.getSharedPreferences("printers", Context.MODE_PRIVATE)

    fun all(): List<RawPrinter> =
        prefs.getStringSet(KEY, emptySet()).orEmpty().mapNotNull { decode(it) }.sortedBy { it.name }

    fun add(p: RawPrinter) = edit { set -> set.removeAll { decode(it)?.localId == p.localId }; set += encode(p) }

    fun remove(localId: String) = edit { set -> set.removeAll { decode(it)?.localId == localId } }

    var paperDefault: String
        get() = PaperDefault.parse(prefs.getString(PAPER, null))
        set(v) { prefs.edit().putString(PAPER, PaperDefault.parse(v)).apply() }

    private fun edit(change: (MutableSet<String>) -> Unit) {
        val set = prefs.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()
        change(set)
        prefs.edit().putStringSet(KEY, set).apply()
    }

    private fun encode(p: RawPrinter) = listOf(p.name, p.host, p.port.toString()).joinToString(SEP)

    private fun decode(s: String): RawPrinter? = s.split(SEP).takeIf { it.size == 3 }?.let {
        val port = it[2].toIntOrNull() ?: return null
        RawPrinter(it[0], it[1], port)
    }

    private companion object {
        const val KEY = "manual"
        const val PAPER = "paper_default"
        const val SEP = "\t"
    }
}
