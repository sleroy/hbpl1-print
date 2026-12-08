package io.github.sleroy.hbpl1print

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RasterTest {
    private fun gray(vararg px: Int) = ByteArray(px.size).also { Raster.toGray(px, px.size, it) }
    private fun cmyk(vararg px: Int) = ByteArray(px.size * 4).also { Raster.toCmyk(px, px.size, it) }
    private fun u(b: ByteArray) = b.map { it.toInt() and 0xff }

    @Test fun grayEndpointsAndWeights() {
        assertEquals(listOf(255, 0, 77, 150, 28),
            u(gray(0xffffffff.toInt(), 0xff000000.toInt(), 0xffff0000.toInt(),
                0xff00ff00.toInt(), 0xff0000ff.toInt())))
    }

    @Test fun cmykFullUcr() {
        assertEquals(listOf(0, 0, 0, 0), u(cmyk(0xffffffff.toInt())))
        assertEquals(listOf(0, 0, 0, 255), u(cmyk(0xff000000.toInt())))
        assertEquals(listOf(0, 255, 255, 0), u(cmyk(0xffff0000.toInt())))
        assertEquals(listOf(0, 0, 0, 127), u(cmyk(0xff808080.toInt())))
        assertEquals(listOf(0, 64, 128, 55), u(cmyk(0xffc88848.toInt())))
    }

    @Test fun headers() {
        assertEquals("P5\n10 20\n255\n", String(Raster.header(10, 20, false)))
        assertEquals("P7\nWIDTH 10\nHEIGHT 20\nDEPTH 4\nMAXVAL 255\nTUPLTYPE CMYK\nENDHDR\n",
            String(Raster.header(10, 20, true)))
    }

    @Test fun writerEmitsExactlyOnePageOfBytesInBands() {
        val geo = PageGeometry(17, 9)
        val out = java.io.ByteArrayOutputStream()
        val calls = mutableListOf<Pair<Int, Int>>()
        RasterWriter(geo, color = true, bandRows = 4).writePage(out, 0) { _, top, rows, w, px ->
            calls += top to rows
            px.fill(0xff000000.toInt(), 0, w * rows)
        }
        assertEquals(listOf(0 to 4, 4 to 4, 8 to 1), calls)
        val hdr = Raster.header(17, 9, true)
        assertEquals(hdr.size + 17 * 9 * 4, out.size())
    }

    @Test fun writerStopsWhenCancelled() {
        var n = 0
        val w = RasterWriter(PageGeometry(8, 100), false, bandRows = 10, isCancelled = { n >= 2 })
        assertThrows(JobCancelledException::class.java) {
            w.writePage(java.io.OutputStream.nullOutputStream(), 0) { _, _, _, _, _ -> n++ }
        }
        assertEquals(2, n)
    }
}

class PageGeometryTest {
    // Expected values: foo2hbpl1-wrapper DIM table, matched by foo2hbpl1's papers[].
    @Test fun knownSizes() {
        assertEquals(PageGeometry(4961, 7016), PageGeometry.fromMils(8268, 11693)) // A4
        assertEquals(PageGeometry(5100, 6600), PageGeometry.fromMils(8500, 11000)) // Letter
        assertEquals(PageGeometry(5100, 8400), PageGeometry.fromMils(8500, 14000)) // Legal
        assertEquals(PageGeometry(3496, 4961), PageGeometry.fromMils(5827, 8268))  // A5
        assertEquals(PageGeometry(4299, 6071), PageGeometry.fromMils(7165, 10118)) // JIS B5
    }

    @Test fun landscapeIsNormalisedToPortrait() {
        assertEquals(PageGeometry(4961, 7016), PageGeometry.fromMils(11693, 8268))
    }

    @Test fun rejectsEmpty() {
        assertThrows(IllegalArgumentException::class.java) { PageGeometry.fromMils(0, 100) }
    }
}

class PageSelectionTest {
    @Test fun allWhenNoRanges() = assertEquals(listOf(0, 1, 2), PageSelection.expand(emptyList(), 3))
    @Test fun rangesMergedSortedClamped() =
        assertEquals(listOf(0, 2, 3, 4), PageSelection.expand(listOf(2..10, 0..0, 3..3), 5))
    @Test fun outOfRangeIgnored() = assertEquals(emptyList<Int>(), PageSelection.expand(listOf(7..9), 5))
    @Test fun noPages() = assertEquals(emptyList<Int>(), PageSelection.expand(emptyList(), 0))
}

class ModelsTest {
    @Test fun hbpl1Printers() {
        listOf(
            "Dell 1350cnw Color Printer (B7:4E:57)", "Dell 1250c Color Printer",
            "Dell C1660w Color Printer", "Dell C1760nw Color Printer",
            "Xerox Phaser 6000B", "Xerox Phaser 6010N", "EPSON AcuLaser C1700",
            "FX DocuPrint CP105 b", "Fuji Xerox DocuPrint CP105b",
        ).forEach { assertTrue(it, Models.isHbpl1(it)) }
    }

    @Test fun hbpl2AndOthersRejected() {
        listOf(
            "Dell 1355cnw Color MFP", "Dell C1765nfw Color MFP", "Xerox Phaser 3010",
            "Xerox WorkCentre 6015", "Fuji Xerox DocuPrint CM205 b",
            "HP ENVY 5540 series [AE7914]", "Dell 13500",
        ).forEach { assertFalse(it, Models.isHbpl1(it)) }
    }
}

class PjlTextTest {
    @Test fun stripsInjection() {
        assertEquals("x@PJL SET COPIES=99",
            PjlText.sanitize("x\"\n@PJL SET COPIES=99\\"))
    }
    @Test fun nonAsciiAndLength() {
        assertEquals("Facture t", PjlText.sanitize("Facture été"))
        assertEquals(64, PjlText.sanitize("a".repeat(200)).length)
        assertEquals("", PjlText.sanitize(null))
    }
    @Test fun optionsArgs() {
        assertEquals(listOf("-m", "6", "-J", "a b", "-U", "me"),
            Hbpl1Encoder.Options(6, "a\" b", "me").args())
        assertEquals(listOf("-m", "1"), Hbpl1Encoder.Options().args())
        assertThrows(IllegalArgumentException::class.java) { Hbpl1Encoder.Options(13) }
        assertThrows(IllegalArgumentException::class.java) { Hbpl1Encoder.Options(0) }
    }
}

internal fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
internal fun assertBytes(e: ByteArray, a: ByteArray) = assertArrayEquals(e, a)

class PaperDefaultTest {
    @Test fun autoFollowsRegion() {
        assertTrue(PaperDefault.letterFirst(PaperDefault.AUTO, "US"))
        assertTrue(PaperDefault.letterFirst(PaperDefault.AUTO, "CA"))
        assertFalse(PaperDefault.letterFirst(PaperDefault.AUTO, "CH"))
        assertFalse(PaperDefault.letterFirst(PaperDefault.AUTO, ""))
    }

    @Test fun explicitChoiceWins() {
        assertFalse(PaperDefault.letterFirst(PaperDefault.A4, "US"))
        assertTrue(PaperDefault.letterFirst(PaperDefault.LETTER, "CH"))
    }

    @Test fun unknownStoredValueFallsBackToAuto() {
        assertEquals(PaperDefault.AUTO, PaperDefault.parse("legal?"))
        assertEquals(PaperDefault.A4, PaperDefault.parse("a4"))
    }
}
