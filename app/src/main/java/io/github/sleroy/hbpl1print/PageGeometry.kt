package io.github.sleroy.hbpl1print

import kotlin.math.roundToInt

/**
 * Page size in printer pixels (600 dpi), always portrait: the printer
 * feeds short edge first and has no rotation of its own.
 *
 * Rounding mils * 0.6 reproduces the foo2hbpl1-wrapper / PPD sizes the
 * printer recognises (A4 4961x7016, Letter 5100x6600, Legal 5100x8400,
 * A5 3496x4961, JIS B5 4299x6071).
 */
data class PageGeometry(val widthPx: Int, val heightPx: Int) {
    companion object {
        const val DPI = 600

        fun fromMils(widthMils: Int, heightMils: Int): PageGeometry {
            require(widthMils > 0 && heightMils > 0) { "bad media size" }
            val a = (minOf(widthMils, heightMils) * DPI / 1000.0).roundToInt()
            val b = (maxOf(widthMils, heightMils) * DPI / 1000.0).roundToInt()
            return PageGeometry(a, b)
        }
    }
}

/** Expands selected page ranges (inclusive, 0-based) into page indices. */
object PageSelection {
    fun expand(ranges: List<IntRange>, pageCount: Int): List<Int> {
        if (pageCount <= 0) return emptyList()
        val all = 0 until pageCount
        val pages = sortedSetOf<Int>()
        for (r in ranges) {
            val first = maxOf(r.first, 0)
            val last = minOf(r.last, pageCount - 1)
            if (first <= last) pages.addAll(first..last)
        }
        return if (ranges.isEmpty()) all.toList() else pages.toList()
    }
}

/**
 * Printers that speak HBPL version 1 (foo2hbpl1). The Dell 1355 and
 * C1765, Xerox 3010/3040/6015 and Fuji Xerox CM205/CM215 speak HBPL v2
 * and must NOT match.
 */
object Models {
    private val HBPL1 = Regex(
        """(?ix)
        \b(?:dell\s*)?(?:1250c|1350cnw|c1660w?|c1760nw?)\b
        | \bphaser\s*60(?:00|10)\w*\b
        | \baculaser\s*c1700\b
        | \bdocuprint\s*cp10[05]\w*\b
        """
    )

    fun isHbpl1(name: String): Boolean = HBPL1.containsMatchIn(name)
}

/**
 * Text for the PJL JOBATTR / COMMENT strings foo2hbpl1 writes inside
 * double quotes: keep printable ASCII without quotes or backslashes so
 * a document title cannot inject PJL commands.
 */
object PjlText {
    fun sanitize(s: String?, max: Int = 64): String =
        (s ?: "").filter { it in ' '..'~' && it != '"' && it != '\\' }
            .trim().take(max)
}

/**
 * Paper size pre-selected in the print dialog. The printer stops and waits
 * for paper (blinking light, no display) when a job asks for a size that
 * is not loaded, so users can pin it instead of following the region.
 */
object PaperDefault {
    const val AUTO = "auto"
    const val A4 = "a4"
    const val LETTER = "letter"

    private val LETTER_REGIONS = setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "PR")

    fun parse(stored: String?): String = when (stored) { A4, LETTER -> stored; else -> AUTO }

    fun letterFirst(choice: String, country: String): Boolean = when (choice) {
        A4 -> false
        LETTER -> true
        else -> country.uppercase() in LETTER_REGIONS
    }
}
