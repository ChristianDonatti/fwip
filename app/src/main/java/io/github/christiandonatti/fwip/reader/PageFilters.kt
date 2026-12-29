package io.github.christiandonatti.fwip.reader

import android.graphics.Bitmap
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.str

enum class Sharpness(@androidx.annotation.StringRes private val labelRes: Int, val amount: Int) {
    Off(R.string.sharp_off, 0), Light(R.string.sharp_light, 6), Strong(R.string.sharp_strong, 12);

    val label: String get() = str(labelRes)
}

/**
 * Touch-ups for scanned pages, applied once when a page is decoded:
 * - [color] stretches each colour channel between its darkest and brightest parts, which turns
 *   yellowed paper white again and brings faded ink back to black;
 * - [denoise] smooths grain and JPEG blotches, but only where the page is flat, so lines stay crisp;
 * - [sharp] is an unsharp mask that firms up soft scans.
 */
data class PageFilters(
    val color: Boolean = false,
    val denoise: Boolean = false,
    val sharp: Sharpness = Sharpness.Off,
    /** Pages as an e-ink screen shows them: 16 greys, or the soft colours of colour e-ink. */
    val ink: InkLook = InkLook.Off,
    /** On a real e-ink screen: stronger colour for colour e-ink, or pure grey for black and white pages. */
    val eink: io.github.christiandonatti.fwip.ui.EReader.Pages = io.github.christiandonatti.fwip.ui.EReader.Pages.Off,
    /** How strong colour pages come out on colour e-ink. */
    val einkBoost: io.github.christiandonatti.fwip.ui.EReader.Boost = io.github.christiandonatti.fwip.ui.EReader.Boost.Normal,
    /** Grey pages in the screen's 16 greys, dotted so shading has no bands. */
    val einkDither: Boolean = false,
) {
    val active: Boolean get() = color || denoise || sharp != Sharpness.Off || ink != InkLook.Off ||
        eink != io.github.christiandonatti.fwip.ui.EReader.Pages.Off

    fun apply(src: Bitmap): Bitmap {
        if (!active) return src
        val w = src.width
        val h = src.height
        if (w < 3 || h < 3) return src
        val px = IntArray(w * h)
        val soft = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
        soft.getPixels(px, 0, w, 0, 0, w, h)
        if (soft !== src) soft.recycle()
        process(px, w, h)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    /** Works on packed ARGB pixels in place (kept apart from Bitmap so it can be tested). */
    fun process(px: IntArray, w: Int, h: Int) {
        if (color) levels(px)
        if (denoise) smooth(px, w, h)
        if (sharp != Sharpness.Off) sharpen(px, w, h, sharp.amount)
        if (ink != InkLook.Off) inkScreen(px, w, ink == InkLook.Color)
        if (eink != io.github.christiandonatti.fwip.ui.EReader.Pages.Off) forEink(px, w, h, eink, einkBoost, einkDither)
    }

    companion object {
        /** E-ink paper and ink: never pure white nor pure black. */
        private const val PAPER_R = 236; private const val PAPER_G = 233; private const val PAPER_B = 224
        private const val INK_R = 28; private const val INK_G = 28; private const val INK_B = 31
        private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

        /**
         * The e-ink look: [color] false gives 16 greys between paper and ink (with ordered dithering,
         * as the screens do); true keeps colour, softer and lighter, in 16 steps per channel.
         */
        internal fun inkScreen(px: IntArray, w: Int, color: Boolean) {
            for (k in px.indices) {
                val p = px[k]
                var r = (p shr 16) and 0xff
                var g = (p shr 8) and 0xff
                var b = p and 0xff
                val lum = (r * 77 + g * 150 + b * 29) shr 8
                // Threshold from a 4x4 Bayer matrix: -7.5..7.5 of a 17-wide step.
                val d = (BAYER[((k / w) and 3) * 4 + ((k % w) and 3)] - 7.5f) * 17f / 16f
                if (!color) {
                    val q = (((lum + d) / 17f).toInt().coerceIn(0, 15)) / 15f
                    r = (INK_R + (PAPER_R - INK_R) * q).toInt()
                    g = (INK_G + (PAPER_G - INK_G) * q).toInt()
                    b = (INK_B + (PAPER_B - INK_B) * q).toInt()
                } else {
                    // Colour e-ink: a filter over grey ink, so colours come out pale and a bit muted.
                    fun ch(c: Int, ink: Int, paper: Int): Int {
                        val soft = lum + (c - lum) * 0.55f
                        val q = (((soft + d) / 17f).toInt().coerceIn(0, 15)) / 15f
                        return (ink + (paper - ink) * q).toInt()
                    }
                    r = ch(r, INK_R, PAPER_R)
                    g = ch(g, INK_G, PAPER_G)
                    b = ch(b, INK_B, PAPER_B)
                }
                px[k] = (p and 0xff000000.toInt()) or (r shl 16) or (g shl 8) or b
            }
        }

        /** How much of a page is in colour: the share of sampled pixels that are clearly not grey. */
        internal fun colourShare(px: IntArray): Float {
            val step = maxOf(1, px.size / 40_000)
            var n = 0
            var coloured = 0
            var i = 0
            while (i < px.size) {
                val p = px[i]
                val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
                val hi = maxOf(r, maxOf(g, b)); val lo = minOf(r, minOf(g, b))
                // Yellowed paper is not colour: a faint even tint is let through.
                if (hi - lo > 48 && hi > 40) coloured++
                n++
                i += step
            }
            return if (n == 0) 0f else coloured.toFloat() / n
        }

        /**
         * A page made for an e-ink screen. Colour e-ink (Kaleido) lays a colour filter over grey
         * ink, so colours come out pale and at half the sharpness: coloured pages get stronger
         * colour and contrast. Black and white pages go out as pure grey, which the screen shows
         * at full sharpness, with the paper made white and the ink black.
         */
        internal fun forEink(
            px: IntArray, w: Int, h: Int,
            mode: io.github.christiandonatti.fwip.ui.EReader.Pages,
            boost: io.github.christiandonatti.fwip.ui.EReader.Boost = io.github.christiandonatti.fwip.ui.EReader.Boost.Normal,
            dither: Boolean = false,
        ) {
            val grey = when (mode) {
                io.github.christiandonatti.fwip.ui.EReader.Pages.Grey -> true
                io.github.christiandonatti.fwip.ui.EReader.Pages.Color -> false
                else -> colourShare(px) < 0.02f
            }
            if (grey) {
                // Levels on brightness, from the darkest and lightest 1%, with midtones a touch darker.
                val hist = IntArray(256)
                val step = maxOf(1, px.size / 200_000)
                var n = 0
                var i = 0
                while (i < px.size) { val p = px[i]; hist[(((p shr 16) and 0xff) * 77 + ((p shr 8) and 0xff) * 150 + (p and 0xff) * 29) shr 8]++; n++; i += step }
                var lo = 0; var acc = 0
                while (lo < 255 && acc + hist[lo] < n / 100) { acc += hist[lo]; lo++ }
                var hi = 255; acc = 0
                while (hi > 0 && acc + hist[hi] < n / 100) { acc += hist[hi]; hi-- }
                if (hi - lo < 64) { lo = 0; hi = 255 }
                val lut = IntArray(256) { v ->
                    val t = ((v - lo).toFloat() / (hi - lo)).coerceIn(0f, 1f)
                    (Math.pow(t.toDouble(), 1.15) * 255).toInt().coerceIn(0, 255)
                }
                for (k in px.indices) {
                    val p = px[k]
                    val l = lut[(((p shr 16) and 0xff) * 77 + ((p shr 8) and 0xff) * 150 + (p and 0xff) * 29) shr 8]
                    px[k] = (p and 0xff000000.toInt()) or (l shl 16) or (l shl 8) or l
                }
                if (dither) sixteenGreys(px, w, h)
            } else {
                // Colour e-ink lays a colour filter over grey ink: colours come out pale and the
                // page darker. Saturation up, contrast up a little, and the midtones lifted.
                val sat = boost.saturation
                val con = boost.contrast
                val lift = IntArray(256) { v -> (Math.pow(v / 255.0, boost.lift.toDouble()) * 255).toInt().coerceIn(0, 255) }
                for (k in px.indices) {
                    val p = px[k]
                    val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
                    val lum = (r * 77 + g * 150 + b * 29) shr 8
                    fun ch(c: Int): Int {
                        val s = lum + (c - lum) * sat
                        return lift[((s - 128f) * con + 128f).toInt().coerceIn(0, 255)]
                    }
                    px[k] = (p and 0xff000000.toInt()) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
                }
            }
        }

        /**
         * A grey page in the 16 greys an e-ink screen can show (0, 17, 34 ... 255), with the
         * rounding spread to the neighbours (Floyd-Steinberg). Left to the screen, shading falls
         * into flat bands; dotted like this it stays smooth, as in print. Pure white and pure
         * black stay clean, so text and line art are not speckled.
         */
        internal fun sixteenGreys(px: IntArray, w: Int, h: Int) {
            var cur = IntArray(w + 2)
            var next = IntArray(w + 2)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val p = px[row + x]
                    val g = p and 0xff
                    if (g == 0 || g == 255) continue
                    val v = g * 16 + cur[x + 1]
                    val want = v.coerceIn(0, 255 * 16)
                    val q = ((want + 8 * 17) / (17 * 16)).coerceIn(0, 15) * 17
                    val err = want - q * 16
                    px[row + x] = (p and 0xff000000.toInt()) or (q shl 16) or (q shl 8) or q
                    cur[x + 2] += err * 7 / 16
                    next[x] += err * 3 / 16
                    next[x + 1] += err * 5 / 16
                    next[x + 2] += err / 16
                }
                val t = cur; cur = next; next = t
                java.util.Arrays.fill(next, 0)
            }
        }

        /** Per-channel auto levels from a sample of the page, ignoring the extreme 0.5%. */
        internal fun levels(px: IntArray) {
            val hist = Array(3) { IntArray(256) }
            val step = maxOf(1, px.size / 200_000)
            var n = 0
            var i = 0
            while (i < px.size) {
                val p = px[i]
                hist[0][(p shr 16) and 0xff]++
                hist[1][(p shr 8) and 0xff]++
                hist[2][p and 0xff]++
                n++
                i += step
            }
            val luts = Array(3) { c ->
                val lowCut = n / 200
                val highCut = n / 200
                var lo = 0
                var acc = 0
                while (lo < 255 && acc + hist[c][lo] <= lowCut) { acc += hist[c][lo]; lo++ }
                var hi = 255
                acc = 0
                while (hi > 0 && acc + hist[c][hi] <= highCut) { acc += hist[c][hi]; hi-- }
                // Pages that already use the whole range, or are nearly flat, are left alone.
                // The black point moves less than the white one: dark colour areas stay rich.
                lo = minOf(lo, 60)
                if (hi - lo < 80 || (lo <= 2 && hi >= 253)) null
                else IntArray(256) { v -> (((v - lo) * 255f) / (hi - lo)).toInt().coerceIn(0, 255) }
            }
            if (luts.all { it == null }) return
            val r = luts[0]
            val g = luts[1]
            val b = luts[2]
            for (k in px.indices) {
                val p = px[k]
                val rr = (p shr 16) and 0xff
                val gg = (p shr 8) and 0xff
                val bb = p and 0xff
                px[k] = (p and 0xff000000.toInt()) or
                    ((r?.get(rr) ?: rr) shl 16) or ((g?.get(gg) ?: gg) shl 8) or (b?.get(bb) ?: bb)
            }
        }

        /** 3x3 box average of each channel, from running sums (fast enough for whole pages). */
        internal fun blur(px: IntArray, w: Int, h: Int): IntArray {
            val tmp = IntArray(px.size)
            // Horizontal: sums of three, each channel kept in its own 10-bit lane.
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val a = px[row + maxOf(x - 1, 0)]
                    val b = px[row + x]
                    val c = px[row + minOf(x + 1, w - 1)]
                    val r = ((a shr 16) and 0xff) + ((b shr 16) and 0xff) + ((c shr 16) and 0xff)
                    val g = ((a shr 8) and 0xff) + ((b shr 8) and 0xff) + ((c shr 8) and 0xff)
                    val bl = (a and 0xff) + (b and 0xff) + (c and 0xff)
                    tmp[row + x] = (r shl 20) or (g shl 10) or bl
                }
            }
            val out = IntArray(px.size)
            for (y in 0 until h) {
                val up = maxOf(y - 1, 0) * w
                val mid = y * w
                val down = minOf(y + 1, h - 1) * w
                for (x in 0 until w) {
                    val a = tmp[up + x]
                    val b = tmp[mid + x]
                    val c = tmp[down + x]
                    val r = (((a shr 20) and 0x3ff) + ((b shr 20) and 0x3ff) + ((c shr 20) and 0x3ff)) / 9
                    val g = (((a shr 10) and 0x3ff) + ((b shr 10) and 0x3ff) + ((c shr 10) and 0x3ff)) / 9
                    val bl = ((a and 0x3ff) + (b and 0x3ff) + (c and 0x3ff)) / 9
                    out[mid + x] = (px[mid + x] and 0xff000000.toInt()) or (r shl 16) or (g shl 8) or bl
                }
            }
            return out
        }

        /** Replaces a pixel by its neighbourhood average only where it differs little from it (grain, not lines). */
        internal fun smooth(px: IntArray, w: Int, h: Int) {
            val avg = blur(px, w, h)
            for (k in px.indices) {
                val p = px[k]
                val m = avg[k]
                val d = Math.abs(((p shr 16) and 0xff) - ((m shr 16) and 0xff)) +
                    Math.abs(((p shr 8) and 0xff) - ((m shr 8) and 0xff)) +
                    Math.abs((p and 0xff) - (m and 0xff))
                if (d < 36) px[k] = m
            }
        }

        /** Unsharp mask: pushes each pixel away from its neighbourhood average by amount/10. */
        internal fun sharpen(px: IntArray, w: Int, h: Int, amount: Int) {
            val avg = blur(px, w, h)
            for (k in px.indices) {
                val p = px[k]
                val m = avg[k]
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                val r2 = (r + (r - ((m shr 16) and 0xff)) * amount / 10).coerceIn(0, 255)
                val g2 = (g + (g - ((m shr 8) and 0xff)) * amount / 10).coerceIn(0, 255)
                val b2 = (b + (b - (m and 0xff)) * amount / 10).coerceIn(0, 255)
                px[k] = (p and 0xff000000.toInt()) or (r2 shl 16) or (g2 shl 8) or b2
            }
        }
    }
}
