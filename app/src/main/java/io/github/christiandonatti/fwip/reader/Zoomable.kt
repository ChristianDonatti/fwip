package io.github.christiandonatti.fwip.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.launch

@Stable
class ZoomState {
    var scale by mutableFloatStateOf(1f)
        internal set
    var offset by mutableStateOf(Offset.Zero)
        internal set
    internal var size = IntSize.Zero

    /**
     * How much of the page hangs below the screen when it is as wide as the screen ("fill"), in
     * px without zoom. The page can then be pulled up and down without counting as zoomed.
     */
    var overflow by mutableFloatStateOf(0f)
        internal set

    val isZoomed: Boolean get() = scale > 1.02f

    internal fun clamp(o: Offset, s: Float): Offset {
        val maxX = (size.width * (s - 1f)) / 2f
        val maxY = (size.height * (s - 1f)) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY - overflow * s, maxY))
    }

    /** Zooms by [factor] keeping the screen point [focus] (relative to the top-left) under the finger. */
    internal fun zoomBy(factor: Float, focus: Offset) {
        val newScale = (scale * factor).coerceIn(MIN, MAX)
        val c = focus - Offset(size.width / 2f, size.height / 2f)
        val ratio = newScale / scale
        offset = clamp(c - (c - offset) * ratio, newScale)
        scale = newScale
    }

    internal fun panBy(delta: Offset) {
        offset = clamp(offset + delta, scale)
    }

    /** Smoothly moves to [target] scale centred on [focus]. */
    suspend fun animateTo(target: Float, focus: Offset? = null) {
        val startScale = scale
        val startOffset = offset
        val endOffset = if (focus == null || target <= 1f) {
            clamp(startOffset, 1f)
        } else {
            val c = focus - Offset(size.width / 2f, size.height / 2f)
            clamp(c - (c - startOffset) * (target / startScale), target)
        }
        val anim = Animatable(0f)
        anim.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 380f)) {
            val t = value
            scale = startScale + (target - startScale) * t
            offset = startOffset + (endOffset - startOffset) * t
        }
    }

    /**
     * Zooms so that [target] (in layout coordinates, before zoom) fills a comfortable part of the
     * screen and sits in the middle of it.
     */
    suspend fun animateToRect(target: androidx.compose.ui.geometry.Rect, fill: Float = 0.82f, maxScale: Float = 4f) {
        if (size.width == 0 || target.width <= 0f || target.height <= 0f) return
        val s = minOf(size.width * fill / target.width, size.height * fill / target.height, maxScale).coerceAtLeast(1f)
        val c = target.center - Offset(size.width / 2f, size.height / 2f)
        val endOffset = clamp(-c * s, s)
        val startScale = scale
        val startOffset = offset
        val anim = Animatable(0f)
        anim.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 260f)) {
            scale = startScale + (s - startScale) * value
            offset = startOffset + (endOffset - startOffset) * value
        }
    }

    /** Where a point of the unzoomed layout currently appears on screen. */
    fun toScreen(p: Offset): Offset {
        val c = Offset(size.width / 2f, size.height / 2f)
        return c + (p - c) * scale + offset
    }

    /** The unzoomed layout point under a screen position. */
    fun toLayout(p: Offset): Offset {
        val c = Offset(size.width / 2f, size.height / 2f)
        return c + (p - c - offset) / scale
    }

    /**
     * With part of the page below the screen, moves on by most of a screen ([direction] 1 down,
     * -1 up). False when the page is already at that end: time to turn it.
     */
    fun canStep(direction: Int): Boolean = !isZoomed && overflow > 1f && if (direction > 0) offset.y > -overflow + 2f else offset.y < -2f

    suspend fun step(direction: Int) {
        val from = offset
        val to = clamp(Offset(0f, from.y - direction * size.height * 0.85f), 1f)
        Animatable(0f).animateTo(1f, spring(dampingRatio = 1f, stiffness = 320f)) { offset = from + (to - from) * value }
    }

    /** Lets the page run on after the finger leaves it. */
    internal suspend fun fling(velocity: Float) {
        val v = Animatable(offset.y)
        v.updateBounds(-overflow, 0f)
        v.animateDecay(velocity, exponentialDecay(frictionMultiplier = 1.6f)) { if (!isZoomed) offset = Offset(0f, value) }
    }

    fun snapReset() {
        scale = 1f
        offset = Offset.Zero
    }

    companion object {
        const val MIN = 1f
        const val MAX = 5f
        const val DOUBLE_TAP = 2.5f
    }
}

/**
 * Pinch, pan and double-tap zoom. With one finger at normal size the touches are left
 * untouched so the pager underneath can still swipe between pages.
 */
@Composable
fun Zoomable(
    state: ZoomState,
    onTap: (Offset, IntSize) -> Unit,
    modifier: Modifier = Modifier,
    /** Return true to take over a double tap (e.g. zooming into a balloon). */
    onDoubleTap: ((Offset) -> Boolean)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    var fling by remember { mutableStateOf<Job?>(null) }
    // Gesture handlers live as long as the pointer block; always call the latest callbacks.
    val tapHandler by androidx.compose.runtime.rememberUpdatedState(onTap)
    val doubleTapHandler by androidx.compose.runtime.rememberUpdatedState(onDoubleTap)
    val gestures by androidx.compose.runtime.rememberUpdatedState(LocalPageGestures.current)
    Box(
        modifier
            .onSizeChanged { state.size = it }
            .pointerInput(state) {
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    // A quick vertical swipe with one finger on an unzoomed page is a gesture of its own,
                    // unless the page goes on below the screen: then it is how one reads on.
                    var multi = state.isZoomed || state.overflow > 1f
                    var pulling = false
                    val tracker = VelocityTracker()
                    fling?.cancel()
                    var last = first.position
                    val startTime = first.uptimeMillis
                    var endTime = startTime
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers >= 2) multi = true
                        event.changes.firstOrNull { it.id == first.id }?.let { last = it.position; endTime = it.uptimeMillis }
                        if (fingers >= 2 || state.isZoomed) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (zoom != 1f && centroid != Offset.Unspecified) state.zoomBy(zoom, centroid)
                            state.panBy(pan)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            pulling = false
                        } else if (state.overflow > 1f) {
                            val c = event.changes.firstOrNull { it.id == first.id }
                            if (c != null && !c.isConsumed) {
                                val d = c.position - first.position
                                if (!pulling && kotlin.math.abs(d.y) > viewConfiguration.touchSlop && kotlin.math.abs(d.y) > kotlin.math.abs(d.x)) pulling = true
                                if (pulling) {
                                    tracker.addPosition(c.uptimeMillis, c.position)
                                    state.panBy(Offset(0f, c.position.y - c.previousPosition.y))
                                    c.consume()
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (pulling) fling = scope.launch { state.fling(tracker.calculateVelocity().y) }
                    val g = gestures
                    if (!multi && g != null) {
                        val dy = last.y - first.position.y
                        val dx = last.x - first.position.x
                        val quick = endTime - startTime < 700
                        if (kotlin.math.abs(dy) > 90.dp.toPx() && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 2f && quick) {
                            g.onSwipe(if (dy < 0) -1 else 1)
                        }
                    }
                    if (state.scale < 1.05f && state.scale != 1f) {
                        scope.launch { state.animateTo(1f) }
                    }
                }
            }
            .pointerInput(state) {
                detectTapGestures(
                    onLongPress = { pos -> gestures?.onLongPress?.invoke(pos) },
                    onDoubleTap = { pos ->
                        if (doubleTapHandler?.invoke(pos) != true) scope.launchZoomToggle(state, pos)
                    },
                    onTap = { pos -> tapHandler(pos, state.size) },
                )
            }
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = state.scale
                scaleY = state.scale
                translationX = state.offset.x
                translationY = state.offset.y
            },
            content = content,
        )
    }
}

private fun CoroutineScope.launchZoomToggle(state: ZoomState, pos: Offset) {
    launch {
        if (state.isZoomed) state.animateTo(1f) else state.animateTo(ZoomState.DOUBLE_TAP, pos)
    }
}

/** What a long press and vertical swipes on a page do; set by the reader around its pages. */
class PageGestures(val onLongPress: ((Offset) -> Unit)?, val onSwipe: (direction: Int) -> Unit)

val LocalPageGestures = androidx.compose.runtime.staticCompositionLocalOf<PageGestures?> { null }

@Composable
fun rememberZoomState(key: Any?): ZoomState = remember(key) { ZoomState() }
