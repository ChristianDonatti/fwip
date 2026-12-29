package io.github.christiandonatti.fwip.reader

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.christiandonatti.fwip.ui.theme.FwipColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** How far into which page a strip was left: a page of a webtoon can be ten screens tall. */
class ScrollSpots(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("fwip_spots", Context.MODE_PRIVATE)

    /** Page and how much of it (0..1) had gone by. */
    fun load(id: String): Pair<Int, Float>? = prefs.getString(id, null)?.split(':')?.let { p ->
        val page = p.getOrNull(0)?.toIntOrNull() ?: return null
        page to (p.getOrNull(1)?.toFloatOrNull() ?: 0f)
    }

    fun save(id: String, page: Int, part: Float) = prefs.edit().putString(id, "$page:$part").apply()
}

/** Zoom of a whole strip: sideways it pans, up and down it is the list that scrolls. */
private class StripZoom(private val list: LazyListState) {
    var scale by mutableFloatStateOf(1f)
        private set
    var x by mutableFloatStateOf(0f)
        private set
    var size = IntSize.Zero
    val zoomed get() = scale > 1.02f

    private fun clampX(v: Float, s: Float) = (size.width * (s - 1f) / 2f).let { v.coerceIn(-it, it) }

    /** To [target] times, keeping what is under [focus] there. */
    fun zoomTo(target: Float, focus: Offset) {
        val s = target.coerceIn(1f, MAX)
        val cx = focus.x - size.width / 2f
        x = clampX(cx - (cx - x) * (s / scale), s)
        // The strip grows from the top edge, so the list has to give way for what is above the fingers.
        list.dispatchRawDelta(focus.y / scale - focus.y / s)
        scale = s
    }

    fun pan(dx: Float) { x = clampX(x + dx, scale) }

    suspend fun animateTo(target: Float, focus: Offset) {
        Animatable(scale).animateTo(target, spring(dampingRatio = 0.9f, stiffness = 380f)) { zoomTo(value, focus) }
    }

    companion object {
        const val MAX = 4f
        const val DOUBLE_TAP = 2f
    }
}

/**
 * Vertical scrolling, for webtoons and other long strips: every page one under the other with no
 * gaps, scrolled with the finger. Pinch or double tap to zoom. Side taps (and the volume keys)
 * move most of a screen down or up. On a screen lying sideways the strip keeps to the middle, or
 * a panel would be taller than the screen; [fill] uses the whole width anyway.
 */
@Composable
fun ScrollReader(
    host: ReaderHost,
    startSpread: Int,
    commands: Flow<NavCommand>,
    onSpreadChanged: (Int) -> Unit,
    onTap: (Offset, IntSize) -> Unit,
    onEnd: () -> Unit,
    /** Returns true to take over a double tap. */
    onDoubleTap: () -> Boolean = { false },
    fill: Boolean = false,
    /** Where in its page the strip was left, and where to keep it. */
    spot: Pair<Int, Float>? = null,
    onSpot: (page: Int, part: Float) -> Unit = { _, _ -> },
) {
    val spreads = host.spreads
    val lastIndex = spreads.lastIndex.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startSpread.coerceIn(0, lastIndex))
    val scope = rememberCoroutineScope()
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val zoom = remember(listState) { StripZoom(listState) }
    val spreadChanged by rememberUpdatedState(onSpreadChanged)
    val end by rememberUpdatedState(onEnd)
    val tap by rememberUpdatedState(onTap)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val gestures by rememberUpdatedState(LocalPageGestures.current)

    val density = LocalDensity.current
    val stripW = when {
        viewport == IntSize.Zero -> 0
        fill || viewport.width <= viewport.height -> viewport.width
        else -> (viewport.height * 0.8f).toInt().coerceAtMost(viewport.width)
    }

    // Back to the exact place inside a tall page. Its height is only known once it is decoded.
    var placed by remember { mutableStateOf(spot == null || spot.second <= 0f) }
    LaunchedEffect(stripW) {
        if (placed || stripW == 0 || spot == null) return@LaunchedEffect
        val index = spreads.indexOfFirst { spot.first in it }
        if (index >= 0 && kotlin.math.abs(index - startSpread) <= 2) {
            host.cache.get(spot.first, host.decodeW, host.decodeW * STRIP)?.let { b ->
                withFrameNanos { }
                withFrameNanos { }
                listState.scrollToItem(index, (stripW * b.height / b.width.toFloat() * spot.second).toInt())
            }
        }
        placed = true
    }

    // The page being read is the one a little above the middle; at the bottom it is the last one,
    // however short, so a strip read to its end counts as read.
    LaunchedEffect(listState, placed) {
        if (!placed) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val line = info.viewportStartOffset + (info.viewportEndOffset - info.viewportStartOffset) * 0.4f / zoom.scale
            val lastReady = host.cache.peek(spreads[lastIndex].first(), host.decodeW, host.decodeW * STRIP) != null
            when {
                info.visibleItemsInfo.isEmpty() -> -1
                !listState.canScrollForward && lastReady && info.visibleItemsInfo.last().index == lastIndex -> lastIndex
                else -> (info.visibleItemsInfo.lastOrNull { it.offset <= line } ?: info.visibleItemsInfo.first()).index
            }
        }.distinctUntilChanged().collect { if (it >= 0) spreadChanged(it) }
    }
    LaunchedEffect(listState, placed) {
        if (!placed) return@LaunchedEffect
        // Kept whenever the scrolling comes to rest.
        snapshotFlow { listState.isScrollInProgress }.distinctUntilChanged().collect { moving ->
            if (moving) return@collect
            val first = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex } ?: return@collect
            val page = spreads.getOrNull(first.index)?.first() ?: return@collect
            onSpot(page, listState.firstVisibleItemScrollOffset / first.size.toFloat().coerceAtLeast(1f))
        }
    }
    LaunchedEffect(listState, commands) {
        commands.collect { cmd ->
            when (cmd) {
                is NavCommand.Go -> {
                    if (cmd.delta > 0 && !listState.canScrollForward) end()
                    else listState.animateScrollBy(cmd.delta * viewport.height * 0.85f / zoom.scale)
                }
                is NavCommand.Seek -> listState.scrollToItem(cmd.spread.coerceIn(0, lastIndex))
            }
        }
    }
    // Decode what comes next before the finger gets there.
    LaunchedEffect(listState.firstVisibleItemIndex, host) {
        val first = listState.firstVisibleItemIndex
        host.cache.hold((first - 1..first + 3).flatMap { spreads.getOrNull(it).orEmpty() }.toSet())
        for (n in first + 1..first + 3) {
            spreads.getOrNull(n)?.firstOrNull()?.let { host.cache.get(it, host.decodeW, host.decodeW * STRIP) }
        }
    }
    // Pulling on past the last page shows the end card; just arriving there does not cover it.
    val pullOn = with(density) { 72.dp.toPx() }
    val pastEnd = remember(listState) {
        object : NestedScrollConnection {
            var pulled = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y < 0f && !listState.canScrollForward) {
                    pulled -= available.y
                    if (pulled > pullOn) { pulled = 0f; end() }
                } else if (consumed.y != 0f) pulled = 0f
                return Offset.Zero
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(FwipColors.ReaderBg)
            .onSizeChanged { viewport = it; zoom.size = it }
            .pointerInput(listState) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    do {
                        // Two fingers are taken before the list sees them; one only pans sideways.
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val fingers = event.changes.count { it.pressed }
                        if (fingers >= 2) {
                            val centre = event.calculateCentroid(useCurrent = false)
                            val by = event.calculateZoom()
                            val pan = event.calculatePan()
                            if (by != 1f && centre != Offset.Unspecified) zoom.zoomTo(zoom.scale * by, centre)
                            zoom.pan(pan.x)
                            listState.dispatchRawDelta(-pan.y / zoom.scale)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (zoom.zoomed) {
                            zoom.pan(event.calculatePan().x)
                        }
                    } while (event.changes.any { it.pressed })
                    if (!zoom.zoomed && zoom.scale != 1f) zoom.zoomTo(1f, Offset(size.width / 2f, 0f))
                }
            }
            .pointerInput(listState) {
                detectTapGestures(
                    onLongPress = { pos -> gestures?.onLongPress?.invoke(pos) },
                    onDoubleTap = { pos ->
                        if (zoom.zoomed) scope.launch { zoom.animateTo(1f, pos) }
                        else if (!doubleTap()) scope.launch { zoom.animateTo(StripZoom.DOUBLE_TAP, pos) }
                    },
                    onTap = { pos -> tap(pos, viewport) },
                )
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        if (stripW > 0) {
            LazyColumn(
                state = listState,
                // Zoomed from the top edge: the last lines need this much more to come into view.
                contentPadding = PaddingValues(bottom = with(density) { (viewport.height * (1f - 1f / zoom.scale)).toDp() }),
                modifier = Modifier
                    .fillMaxHeight()
                    .width(with(density) { stripW.toDp() })
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        scaleX = zoom.scale
                        scaleY = zoom.scale
                        translationX = zoom.x
                    }
                    .nestedScroll(pastEnd),
            ) {
                items(spreads.size, key = { spreads[it].first() }) { i ->
                    StripPage(spreads[i].first(), host)
                }
            }
        }
    }
}

/** Tall strips may be many screens high; they are decoded up to this many widths tall. */
private const val STRIP = 16

@Composable
private fun StripPage(page: Int, host: ReaderHost) {
    val w = host.decodeW
    val bitmap by produceState<Bitmap?>(host.cache.peek(page, w, w * STRIP), page, w) {
        if (value == null) value = host.cache.get(page, w, w * STRIP)
    }
    val b = bitmap
    if (b != null) {
        Image(
            b.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().aspectRatio(b.width / b.height.toFloat().coerceAtLeast(1f)),
        )
    } else {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(28.dp), color = FwipColors.TextMuted, strokeWidth = 2.dp)
        }
    }
}
