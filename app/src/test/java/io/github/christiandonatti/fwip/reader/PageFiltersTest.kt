package io.github.christiandonatti.fwip.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageFiltersTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b
    private fun r(p: Int) = (p shr 16) and 0xff
    private fun g(p: Int) = (p shr 8) and 0xff
    private fun b(p: Int) = p and 0xff

    @Test
    fun yellowedPaperTurnsWhiteAndInkBlack() {
        // A page of old yellow paper with some faded ink.
        val px = IntArray(100 * 100) { i -> if (i % 7 == 0) rgb(50, 48, 44) else rgb(232, 220, 170) }
        PageFilters(color = true).process(px, 100, 100)
        val paper = px[1]
        assertTrue("paper ${r(paper)},${g(paper)},${b(paper)}", r(paper) >= 250 && g(paper) >= 250 && b(paper) >= 250)
        val ink = px[0]
        assertTrue("ink ${r(ink)},${g(ink)},${b(ink)}", r(ink) <= 10 && b(ink) <= 10)
    }

    @Test
    fun cleanPagesAreLeftAlone() {
        val px = IntArray(50 * 50) { i -> if (i % 3 == 0) rgb(0, 0, 0) else rgb(255, 255, 255) }
        val before = px.copyOf()
        PageFilters(color = true).process(px, 50, 50)
        assertTrue(before.contentEquals(px))
    }

    @Test
    fun sharpenKeepsFlatAreasAndBoostsEdges() {
        val w = 20
        val px = IntArray(w * w) { i -> if (i % w < 10) rgb(100, 100, 100) else rgb(150, 150, 150) }
        PageFilters(sharp = Sharpness.Strong).process(px, w, w)
        assertEquals(100, r(px[2 * w + 3]))
        assertTrue(r(px[2 * w + 9]) < 100)
        assertTrue(r(px[2 * w + 10]) > 150)
    }

    @Test
    fun denoiseSmoothsGrainButNotLines() {
        val w = 30
        val px = IntArray(w * w) { i -> val x = i % w; if (x == 15) rgb(0, 0, 0) else rgb(200 + (i % 2) * 8, 200, 200) }
        PageFilters(denoise = true).process(px, w, w)
        assertEquals(0, r(px[5 * w + 15]))
        val a = r(px[5 * w + 4])
        val b = r(px[5 * w + 5])
        assertTrue("grain $a $b", Math.abs(a - b) <= 4)
    }

    @Test
    fun splitMapKeepsRealPages() {
        val m = PageMap(5, setOf(2), rtl = false)
        assertEquals(6, m.count)
        assertEquals(listOf(0, 1, 2, 2, 3, 4), (0 until m.count).map(m::real))
        assertEquals(listOf(0, 0, 1, 2, 0, 0), (0 until m.count).map(m::half))
        val manga = PageMap(5, setOf(2), rtl = true)
        assertEquals(listOf(0, 0, 2, 1, 0, 0), (0 until manga.count).map(manga::half))
        assertTrue(PageMap(3, emptySet(), false).identity)
    }

    @Test
    fun einkMakesBlackAndWhitePagesGrey() {
        val w = 40
        // Yellowed paper with grey ink lines: no real colour, so it goes out as pure grey.
        val px = IntArray(w * w) { i -> if (i % 7 == 0) rgb(40, 38, 30) else rgb(225, 215, 185) }
        PageFilters(eink = io.github.christiandonatti.fwip.ui.EReader.Pages.Auto).process(px, w, w)
        val p = px[1]
        assertEquals(r(p), (p shr 8) and 0xff)
        assertEquals(r(p), p and 0xff)
        assertTrue("paper ${r(p)}", r(p) > 245)
        assertTrue("ink ${r(px[0])}", r(px[0]) < 10)
    }

    @Test
    fun einkStrengthensColour() {
        val w = 20
        val px = IntArray(w * w) { rgb(200, 110, 90) }
        PageFilters(eink = io.github.christiandonatti.fwip.ui.EReader.Pages.Auto).process(px, w, w)
        val p = px[0]
        val spread = r(p) - (p and 0xff)
        assertTrue("spread $spread", spread > 110 + 40)
    }

    @Test
    fun einkSmoothGreysUseTheScreensSixteenGreys() {
        val w = 64
        // A grey ramp with black text-like lines on white paper.
        val px = IntArray(w * w) { i ->
            val x = i % w; val y = i / w
            when {
                y < 4 -> rgb(255, 255, 255)
                y in 4..5 -> rgb(0, 0, 0)
                else -> { val v = x * 255 / (w - 1); rgb(v, v, v) }
            }
        }
        PageFilters(eink = io.github.christiandonatti.fwip.ui.EReader.Pages.Grey, einkDither = true).process(px, w, w)
        for (p in px) assertEquals("level ${r(p)}", 0, r(p) % 17)
        // Paper and ink stay clean.
        assertEquals(255, r(px[0]))
        assertEquals(0, r(px[4 * w + 10]))
        // The average along a row still follows the ramp: the middle is mid grey, not a band.
        val mid = (10 until w).map { y -> r(px[y * w + w / 2]) }.average()
        assertTrue("mid $mid", mid in 90.0..170.0)
    }

    @Test
    fun einkColourStrengthCanBeSoftOrStrong() {
        fun spread(b: io.github.christiandonatti.fwip.ui.EReader.Boost): Int {
            val px = IntArray(16) { rgb(200, 110, 90) }
            PageFilters(eink = io.github.christiandonatti.fwip.ui.EReader.Pages.Color, einkBoost = b).process(px, 4, 4)
            return r(px[0]) - (px[0] and 0xff)
        }
        val soft = spread(io.github.christiandonatti.fwip.ui.EReader.Boost.Soft)
        val strong = spread(io.github.christiandonatti.fwip.ui.EReader.Boost.Strong)
        assertTrue("soft $soft strong $strong", strong > soft && soft > 110)
    }

    @Test
    fun einkReadersAreFound() {
        assertEquals("Bigme B6 Color", io.github.christiandonatti.fwip.ui.EReader.detect("bigme", "Bigme", "B6 Color", "b6", "b6c"))
        assertEquals("Onyx BOOX Go Color 7", io.github.christiandonatti.fwip.ui.EReader.detect("Onyx", "Boox", "BOOX Go Color 7", "go7", "go7"))
        assertEquals(null, io.github.christiandonatti.fwip.ui.EReader.detect("samsung", "samsung", "SM-X920", "gts11u", "gts11u"))
    }
}
