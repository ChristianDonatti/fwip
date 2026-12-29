package io.github.christiandonatti.fwip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.reader.LocalSettingHighlight
import io.github.christiandonatti.fwip.str
import io.github.christiandonatti.fwip.ui.theme.FwipColors

/**
 * A sheet at the bottom of a reader. With [seeThrough] the page above stays clear and the sheet
 * keeps to the lower half, so a change shows on the page at the moment it is made.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReaderSheet(
    title: String,
    onDismiss: () -> Unit,
    seeThrough: Boolean = false,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (seeThrough) 0f else 0.35f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = str(R.string.close), onClick = onDismiss)
            .imePadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val maxH = maxHeight * (if (seeThrough) 0.52f else 0.82f)
        val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        Column(
            Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .heightIn(max = maxH.coerceAtLeast(minOf(maxHeight, 320.dp)))
                .then(if (EReader.active) Modifier.border2(shape) else Modifier)
                .clip(shape)
                .background(FwipColors.Panel)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(top = 8.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).width(40.dp).height(4.dp).clip(CircleShape).background(FwipColors.Stroke))
            Row(Modifier.padding(start = 22.dp, end = 14.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                actions()
                CircleIconButton(Icons.Filled.Close, str(R.string.close), onDismiss, size = 40.dp)
            }
            content()
        }
    }
}

// On paper there are no shadows or veils to set a sheet apart from the page: a line does it.
@Composable
private fun Modifier.border2(shape: androidx.compose.ui.graphics.Shape): Modifier =
    this.then(Modifier.clip(shape).background(FwipColors.Text).padding(top = 1.5.dp, start = 1.5.dp, end = 1.5.dp))

/**
 * The settings few people touch, folded away at the end of a page. [keys] are the rows inside,
 * so a search that points at one opens it.
 */
@Composable
fun Advanced(vararg keys: String, content: @Composable () -> Unit) {
    val wanted = LocalSettingHighlight.current in keys
    var open by rememberSaveable { mutableStateOf(false) }
    val shown = open || wanted
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(FwipColors.Surface)
                .clickable(role = Role.Button, enabled = !wanted) { open = !open }
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(str(R.string.settings_advanced), style = MaterialTheme.typography.labelLarge)
                Text(str(R.string.settings_advanced_hint), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextMuted)
            }
            Icon(if (shown) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, tint = FwipColors.TextMuted)
        }
        if (shown) content()
    }
}
