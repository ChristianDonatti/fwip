package io.github.christiandonatti.fwip.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import io.github.christiandonatti.fwip.data.LibraryItem
import io.github.christiandonatti.fwip.ui.theme.FwipColors
import io.github.christiandonatti.fwip.ui.theme.Unbounded
import java.io.File
import kotlin.math.max

/**
 * What sits behind the library, as picked in Appearance: soft colour blobs that follow the
 * selected cover (launcher style), a plain colour, slowly drifting colours, or a picture of the
 * user's, blurred. The Comic theme adds halftone dots over any of them.
 */
@Composable
fun AmbientBackground(color: Color, intensity: Float = 0.55f, content: @Composable BoxScope.() -> Unit) {
    val ui = UiSettings.get(androidx.compose.ui.platform.LocalContext.current)
    val animated by animateColorAsState(color, tween(700), label = "ambient")
    // Coloured light is stronger on paper-white than on black, so it is toned down there.
    val k = if (FwipColors.isLight) 0.6f else 1f
    Box(
        Modifier
            .fillMaxSize()
            .background(FwipColors.Ink)
    ) {
        // E-ink themes are plain paper: no coloured light behind (a picture still shows).
        val backdrop = if (FwipColors.grain && ui.backdrop != Backdrop.Image) Backdrop.Solid else ui.backdrop
        when (backdrop) {
            Backdrop.Glow -> Canvas(Modifier.fillMaxSize()) {
                val r = max(size.width, size.height)
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(animated.copy(alpha = intensity * k), animated.copy(alpha = intensity * k * 0.35f), Color.Transparent),
                        center = Offset(size.width * 0.12f, size.height * 0.05f),
                        radius = r * 0.75f,
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(animated.copy(alpha = intensity * k * 0.25f), Color.Transparent),
                        center = Offset(size.width * 0.95f, size.height * 1.05f),
                        radius = r * 0.55f,
                    )
                )
            }
            Backdrop.Solid -> {}
            Backdrop.Living -> if (!EReader.active) LivingColours(animated, k)
            Backdrop.Image -> BackdropPicture(ui)
        }
        if (FwipColors.halftone) Halftone()
        // E-ink themes: the matte grain of the screen film.
        if (FwipColors.grain && !EReader.active) Canvas(Modifier.fillMaxSize()) {
            drawRect(io.github.christiandonatti.fwip.reader.PaperGrain.brush, alpha = if (FwipColors.isLight) 0.10f else 0.06f, blendMode = androidx.compose.ui.graphics.BlendMode.Overlay)
        }
        content()
    }
}

/** Two or three colours drifting very slowly across the screen. */
@Composable
private fun LivingColours(cover: Color, k: Float) {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "living")
    val t by transition.animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(tween(28_000, easing = androidx.compose.animation.core.LinearEasing)),
        label = "drift",
    )
    val accent = FwipColors.Amber
    val third = remember(cover) { cover.shiftHue(140f) }
    Canvas(Modifier.fillMaxSize()) {
        val r = max(size.width, size.height)
        val a = (t * 2 * Math.PI).toFloat()
        fun blob(c: Color, x: Float, y: Float, radius: Float, alpha: Float) = drawRect(
            Brush.radialGradient(listOf(c.copy(alpha = alpha * k), Color.Transparent), center = Offset(x, y), radius = radius)
        )
        blob(cover, size.width * (0.25f + 0.2f * kotlin.math.cos(a)), size.height * (0.2f + 0.15f * kotlin.math.sin(a)), r * 0.7f, 0.5f)
        blob(accent, size.width * (0.8f + 0.15f * kotlin.math.sin(a * 2)), size.height * (0.75f + 0.2f * kotlin.math.cos(a)), r * 0.55f, 0.32f)
        blob(third, size.width * (0.55f + 0.3f * kotlin.math.sin(a + 2f)), size.height * (0.5f + 0.3f * kotlin.math.cos(a * 1.5f)), r * 0.45f, 0.22f)
    }
}

/** The user's own picture, blurred and veiled so text stays readable over it. */
@Composable
private fun BackdropPicture(ui: UiSettings) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val file = remember(ui.backdropVersion) { Backdrops.file(context) }
    if (!file.exists()) return
    val canBlur = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    AsyncImage(
        model = coil.request.ImageRequest.Builder(context).data(file).memoryCacheKey(file.path + ui.backdropVersion).diskCacheKey(file.path + ui.backdropVersion).build(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = if (canBlur) 0.9f else 0.55f }
            .then(if (canBlur) Modifier.blur(36.dp) else Modifier),
    )
    val ink = FwipColors.Ink
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(ink.copy(alpha = 0.55f), ink.copy(alpha = 0.72f)))))
}

/** Comic-book dots over the background. */
@Composable
private fun Halftone() {
    val dot = FwipColors.Text.copy(alpha = 0.09f)
    Canvas(Modifier.fillMaxSize()) {
        val step = 11.dp.toPx()
        val radius = 1.3.dp.toPx()
        var y = step / 2
        var row = 0
        while (y < size.height) {
            var x = if (row % 2 == 0) step / 2 else step
            while (x < size.width) {
                drawCircle(dot, radius, Offset(x, y))
                x += step
            }
            y += step
            row++
        }
    }
}

fun Color.shiftHue(degrees: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(android.graphics.Color.argb(255, (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt()), hsv)
    hsv[0] = (hsv[0] + degrees) % 360f
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/** Cover rounding as chosen in Appearance. */
@Composable
fun coverCorner(base: Dp): Dp = base * UiSettings.get(androidx.compose.ui.platform.LocalContext.current).corners.factor

/** A cover's drop shadow, unless shadows are turned off. */
@Composable
fun Modifier.coverShadow(elevation: Dp, corner: Dp): Modifier {
    val ui = UiSettings.get(androidx.compose.ui.platform.LocalContext.current)
    return if (!EReader.active) this.shadow(elevation, RoundedCornerShape(corner * ui.corners.factor)) else this
}

@Composable
fun CircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
    filled: Boolean = false,
) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (filled) FwipColors.Amber else FwipColors.Surface)
            .border(1.dp, if (filled) Color.Transparent else FwipColors.Stroke, CircleShape)
            .clickable(role = Role.Button, onClickLabel = contentDescription, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = if (filled) FwipColors.AmberInk else FwipColors.Text, modifier = Modifier.size(size * 0.45f))
    }
}

enum class PillStyle { Solid, Ghost, Amber }

@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PillStyle = PillStyle.Solid,
    height: Dp = 52.dp,
    enabled: Boolean = true,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val (bg, fg) = when (style) {
        PillStyle.Solid -> FwipColors.Text to FwipColors.Ink
        PillStyle.Ghost -> FwipColors.Surface to FwipColors.Text
        PillStyle.Amber -> FwipColors.Amber to FwipColors.AmberInk
    }
    Row(
        modifier
            .height(height)
            .clip(CircleShape)
            .background(bg.copy(alpha = if (enabled) bg.alpha else bg.alpha * 0.35f))
            .then(if (style == PillStyle.Ghost) Modifier.border(1.dp, FwipColors.Stroke, CircleShape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        val tint = fg.copy(alpha = if (enabled) 1f else 0.4f)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides tint) {
            leading?.invoke(this)
            Text(text, style = MaterialTheme.typography.labelLarge, color = tint)
            trailing?.invoke(this)
        }
    }
}

/** A cover from the library, or a generated placeholder while the real one is being rendered. */
@Composable
fun CoverImage(item: LibraryItem, modifier: Modifier = Modifier, corner: Dp = 18.dp, titleSize: Int = 26, track: Boolean = false) {
    val shape = RoundedCornerShape(coverCorner(corner))
    val base = item.color?.let { Color(it) } ?: placeholderColor(item.comic.id)
    val id = item.comic.id
    if (track) {
        androidx.compose.runtime.DisposableEffect(id) {
            onDispose { CoverPositions.forget(id) }
        }
    }
    Box(
        modifier
            .then(if (track) Modifier.onGloballyPositioned { CoverPositions.remember(id, it) } else Modifier)
            .clip(shape)
            .background(base.copy(alpha = 1f).darken(0.45f))
    ) {
        if (item.coverPath != null) {
            AsyncImage(
                model = File(item.coverPath),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(base, radius = size.width * 0.32f, center = Offset(size.width * 0.66f, size.height * 0.55f))
                drawRect(base.darken(0.7f), topLeft = Offset(0f, size.height * 0.74f))
            }
            Text(
                item.title.uppercase(),
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.Black,
                fontSize = titleSize.sp,
                lineHeight = (titleSize * 0.95f).sp,
                color = Color.White,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp),
            )
        }
    }
}

@Composable
fun ProgressBar(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(6.dp)
            .clip(CircleShape)
            .background(FwipColors.Text.copy(alpha = 0.12f))
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .clip(CircleShape)
                .background(color)
        )
    }
}

@Composable
fun FwipLogo(modifier: Modifier = Modifier, size: Int = 22) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(io.github.christiandonatti.fwip.R.drawable.fwip_mark),
            contentDescription = null,
            modifier = Modifier.size(width = (size * 1.45f).dp, height = (size * 1.3f).dp),
        )
        Text("fwip", fontFamily = Unbounded, fontWeight = FontWeight(700), fontSize = size.sp, letterSpacing = (-0.4).sp, color = FwipColors.Text)
    }
}

fun Color.darken(factor: Float): Color = Color(red * (1 - factor), green * (1 - factor), blue * (1 - factor), alpha)

/** Ambient color that is never too dark to glow nor too bright to read text on. */
fun Color.forGlow(): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(
        android.graphics.Color.argb(255, (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt()),
        hsv,
    )
    hsv[1] = hsv[1].coerceIn(0.35f, 0.85f)
    hsv[2] = hsv[2].coerceIn(0.45f, 0.8f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

private val placeholderPalette = listOf(
    Color(0xFF2E6BB0), Color(0xFFB23A2A), Color(0xFF6D3AD6), Color(0xFF3F7A33), Color(0xFFD9643A), Color(0xFFB8862A),
)

fun placeholderColor(id: String): Color = placeholderPalette[(id.hashCode() and 0x7fffffff) % placeholderPalette.size]

fun LibraryItem.glowColor(): Color = (color?.let { Color(it) } ?: placeholderColor(comic.id)).forGlow()

/** Where each cover sits on screen, so opening a comic can grow it from there into the reader. */
object CoverPositions {
    private val rects = java.util.concurrent.ConcurrentHashMap<String, androidx.compose.ui.geometry.Rect>()

    fun remember(id: String, coords: androidx.compose.ui.layout.LayoutCoordinates) {
        if (!coords.isAttached) return
        val p = coords.positionInRoot()
        rects[id] = androidx.compose.ui.geometry.Rect(p.x, p.y, p.x + coords.size.width, p.y + coords.size.height)
    }

    fun forget(id: String) { rects.remove(id) }

    fun of(id: String): androidx.compose.ui.geometry.Rect? = rects[id]
}

/**
 * Pinch with two fingers to make covers bigger or smaller; one finger still scrolls.
 * [onScale] gets the change of each step, [onEnd] runs when the fingers lift.
 */
fun Modifier.pinchToResize(onScale: (Float) -> Unit, onEnd: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var pinched = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                pinched = true
                val zoom = event.calculateZoom()
                if (zoom != 1f) onScale(zoom)
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (pinched) onEnd()
    }
}

/**
 * A big, blurred copy of a cover that tints the top of a screen, fading into the background.
 * [alpha] lets it fade away as the page scrolls.
 */
@Composable
fun CoverBackdrop(item: LibraryItem?, modifier: Modifier = Modifier, alpha: Float = 1f) {
    val path = item?.coverPath ?: return
    val canBlur = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    val strength = (if (canBlur) 0.6f else 0.28f) * (if (FwipColors.isLight) 0.75f else 1f)
    Box(modifier.graphicsLayer { this.alpha = alpha }) {
        AsyncImage(
            model = File(path),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { this.alpha = strength }
                .then(if (canBlur) Modifier.blur(56.dp) else Modifier),
        )
        val ink = FwipColors.Ink
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(ink.copy(alpha = 0.15f), ink.copy(alpha = 0.55f), ink)))
        )
    }
}
