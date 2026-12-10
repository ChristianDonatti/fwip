package io.github.christiandonatti.fwip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.dp
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.str
import io.github.christiandonatti.fwip.ui.theme.FwipColors
import kotlinx.coroutines.launch

/**
 * Lists on e-ink move a screenful at a time, at once, instead of scrolling: every frame of a
 * scroll is a smear on the screen. The volume keys turn these pages too, outside the readers.
 */
object EinkPaging {
    private val pagers = ArrayList<(Int) -> Unit>()

    /** Moves the list on screen by a page; false when there is none. */
    fun page(direction: Int): Boolean {
        val p = synchronized(pagers) { pagers.lastOrNull() } ?: return false
        p(direction)
        return true
    }

    internal fun push(p: (Int) -> Unit) = synchronized(pagers) { pagers.add(p) }
    internal fun pop(p: (Int) -> Unit) = synchronized(pagers) { pagers.remove(p) }
}

@Composable
fun EinkPager(state: LazyGridState, modifier: Modifier = Modifier) =
    EinkPager(state, { state.layoutInfo.viewportSize.height }, modifier)

@Composable
fun EinkPager(state: LazyListState, modifier: Modifier = Modifier) =
    EinkPager(state, { state.layoutInfo.viewportSize.height }, modifier)

/** Up and down buttons for a list on e-ink; nothing on other screens. */
@Composable
private fun EinkPager(state: ScrollableState, viewport: () -> Int, modifier: Modifier) {
    if (!EReader.active) return
    val scope = rememberCoroutineScope()
    val move: (Int) -> Unit = { dir -> scope.launch { state.scrollBy(dir * viewport() * 0.88f) } }
    DisposableEffect(state) {
        EinkPaging.push(move)
        onDispose { EinkPaging.pop(move) }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PageButton(up = true, enabled = state.canScrollBackward) { move(-1) }
        PageButton(up = false, enabled = state.canScrollForward) { move(1) }
    }
}

@Composable
private fun PageButton(up: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val label = str(if (up) R.string.ereader_page_up else R.string.ereader_page_down)
    val ink = if (enabled) FwipColors.Text else FwipColors.TextMuted.copy(alpha = 0.4f)
    Box(
        Modifier
            .size(52.dp)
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
