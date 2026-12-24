package io.github.christiandonatti.fwip.book.scene

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.floor
import kotlin.math.sin

// Small tools shared by the scenes: repeatable randomness, smooth noise, and the moving touches.

/** A repeatable number in 0..1 for [i]: the same scene always looks the same. */
internal fun hash(i: Int): Float {
    var x = i * 374761393 + 668265263
    x = (x xor (x ushr 13)) * 1274126177
    return ((x xor (x ushr 16)) and 0xFFFFFF) / 16777215f
}

/** Smooth value noise in 0..1. */
internal fun noise(x: Float, seed: Int = 0): Float {
    val i = floor(x).toInt()
    val f = x - i
    val u = f * f * (3f - 2f * f)
    val a = hash(i + seed * 9973)
    val b = hash(i + 1 + seed * 9973)
    return a + (b - a) * u
}

/** Two octaves of [noise], for ridgelines and flicker that do not look regular. */
internal fun fbm(x: Float, seed: Int = 0): Float = noise(x, seed) * 0.65f + noise(x * 2.3f, seed + 7) * 0.35f

internal fun DrawScope.vignette(strength: Float = 0.55f) {
    drawRect(
        Brush.radialGradient(
            0f to Color.Transparent, 0.62f to Color.Transparent, 1f to Color.Black.copy(alpha = strength),
            center = center, radius = maxOf(size.width, size.height) * 0.72f,
        ),
    )
}

internal fun DrawScope.glow(c: Offset, radius: Float, color: Color, alpha: Float) {
    if (radius <= 0f || alpha <= 0f) return
    drawCircle(
        Brush.radialGradient(listOf(color.copy(alpha = alpha), color.copy(alpha = alpha * 0.35f), Color.Transparent), center = c, radius = radius),
        radius = radius,
        center = c,
    )
}

/** Specks of dust floating slowly, lit where [lit] says (for a beam of light). */
internal fun DrawScope.dust(t: Float, count: Int, seed: Int, color: Color = Color(0xFFFFF1D0), lit: (Offset) -> Float = { 1f }) {
    for (i in 0 until count) {
        val bx = hash(i + seed) * size.width
        val by = hash(i * 5 + seed) * size.height
        val x = (bx + (noise(t * 0.07f + i, seed) - 0.5f) * size.width * 0.12f + t * 4f) % size.width
        val y = (by + (noise(t * 0.06f + i * 2, seed + 1) - 0.5f) * size.height * 0.12f + size.height) % size.height
        val p = Offset(x, y)
        val a = lit(p) * (0.25f + 0.75f * noise(t * 0.9f + i, seed + 3))
        if (a > 0.02f) drawCircle(color.copy(alpha = a * 0.75f), radius = 0.8f + hash(i * 11 + seed) * 1.8f, center = p)
    }
}

/** Leaves falling and swinging, in autumn colours (or green). */
internal fun DrawScope.leaves(t: Float, count: Int, seed: Int, autumn: Boolean = true) {
    val palette = if (autumn) listOf(Color(0xFFD9822B), Color(0xFFE8B23A), Color(0xFFB4462A), Color(0xFF8DA243))
    else listOf(Color(0xFF6E9B45), Color(0xFF8DB255), Color(0xFF557F37))
    for (i in 0 until count) {
        val fall = 9f + hash(i + seed) * 9f
        val phase = ((t + hash(i * 3 + seed) * fall) % fall) / fall
        val baseX = hash(i * 7 + seed) * size.width * 1.2f - size.width * 0.1f
        val x = baseX + sin((t * 1.3f + i) * 0.9f) * size.width * 0.03f + phase * size.width * 0.08f
        val y = -20f + phase * (size.height + 40f)
        val r = 5f + hash(i * 13 + seed) * 6f
        val angle = sin(t * 1.7f + i) * 70f + i * 40f
        rotate(angle, Offset(x, y)) {
            drawOval(palette[i % palette.size].copy(alpha = 0.9f), topLeft = Offset(x - r, y - r * 0.45f), size = Size(r * 2, r * 0.9f))
            drawLine(Color.Black.copy(alpha = 0.25f), Offset(x - r, y), Offset(x + r, y), strokeWidth = 0.7f)
        }
    }
}

/** Fireflies drifting and blinking over the lower part of the scene. */
internal fun DrawScope.fireflies(t: Float, seed: Int, count: Int, top: Float) {
    for (i in 0 until count) {
        val x = (hash(i + seed) + (noise(t * 0.12f + i, seed) - 0.5f) * 0.25f) * size.width
        val y = top + (hash(i * 3 + seed) + (noise(t * 0.1f + i * 3, seed + 1) - 0.5f) * 0.2f) * (size.height - top)
        val blink = (sin(t * (0.8f + hash(i * 5 + seed)) + i * 2f) * 0.5f + 0.5f).let { it * it * it }
        glow(Offset(x, y), 14f, Color(0xFFDFFF7A), 0.55f * blink)
        drawCircle(Color(0xFFF4FFC0).copy(alpha = blink), 1.8f, Offset(x, y))
    }
}

