package io.github.christiandonatti.fwip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.str
import io.github.christiandonatti.fwip.ui.theme.FwipColors
import kotlinx.coroutines.launch

/**
 * Lists on e-ink move a screenful at a time, at once, instead of scrolling: every frame of a
 * scroll is a smear on the screen. The volume keys turn these pages too, outside the readers,
 * and [EinkArrows] in the bar at the bottom of the screen.
 */
object EinkPaging {
    internal class Pager(val state: ScrollableState, val move: (Int) -> Unit)

    private val pagers = mutableStateListOf<Pager>()
    internal val current: Pager? get() = pagers.lastOrNull()

    /** Moves the list on screen by a page; false when there is none. */
    fun page(direction: Int): Boolean {
        val p = current ?: return false
        p.move(direction)
        return true
    }

    internal fun push(p: Pager) { pagers.add(p) }
    internal fun pop(p: Pager) { pagers.remove(p) }
}

@Composable
fun EinkPager(state: LazyGridState) = EinkPager(state) { state.layoutInfo.viewportSize.height }

@Composable
fun EinkPager(state: LazyListState) = EinkPager(state) { state.layoutInfo.viewportSize.height }

/** Makes a list on e-ink the one the arrows and the volume keys move; nothing on other screens. */
@Composable
private fun EinkPager(state: ScrollableState, viewport: () -> Int) {
    if (!EReader.active) return
    val scope = rememberCoroutineScope()
    DisposableEffect(state) {
        val pager = EinkPaging.Pager(state) { dir -> scope.launch { state.scrollBy(dir * viewport() * 0.88f) } }
        EinkPaging.push(pager)
        onDispose { EinkPaging.pop(pager) }
    }
}

/** Previous and next page of the list on screen, side by side. */
@Composable
fun EinkArrows(modifier: Modifier = Modifier) {
    val pager = EinkPaging.current
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PageButton(up = true, enabled = pager?.state?.canScrollBackward == true) { EinkPaging.page(-1) }
        PageButton(up = false, enabled = pager?.state?.canScrollForward == true) { EinkPaging.page(1) }
    }
}

/** Room under the last item of a list: over the floating tabs of a phone, none needed on e-ink. */
internal fun listBottom(wide: Boolean): Dp = if (wide) 40.dp else if (EReader.active) 20.dp else 110.dp

@Composable
private fun PageButton(up: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val label = str(if (up) R.string.ereader_page_up else R.string.ereader_page_down)
    val ink = if (enabled) FwipColors.Text else FwipColors.TextMuted.copy(alpha = 0.4f)
    Box(
        Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(FwipColors.Panel)
            .border(1.5.dp, ink, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(20.dp)) {
            val w = size.width
            val p = Path().apply {
                if (up) { moveTo(w * 0.15f, w * 0.68f); lineTo(w * 0.5f, w * 0.3f); lineTo(w * 0.85f, w * 0.68f) }
                else { moveTo(w * 0.15f, w * 0.32f); lineTo(w * 0.5f, w * 0.7f); lineTo(w * 0.85f, w * 0.32f) }
            }
            drawPath(p, ink, style = androidx.compose.ui.graphics.drawscope.Stroke(w * 0.12f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
    }
}
