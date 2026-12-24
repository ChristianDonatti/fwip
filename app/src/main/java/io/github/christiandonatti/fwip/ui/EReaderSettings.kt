package io.github.christiandonatti.fwip.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.reader.Choice
import io.github.christiandonatti.fwip.str
import io.github.christiandonatti.fwip.ui.theme.FwipColors

/** Settings > E-reader: when the mode is on, how pages are prepared, how often the screen is cleaned. */
@Composable
fun EReaderSettings() {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        Text(
            EReader.device?.let { str(R.string.ereader_found, it) } ?: str(R.string.ereader_not_found),
            style = MaterialTheme.typography.bodyMedium,
            color = FwipColors.TextSoft,
        )
        Choice(
            str(R.string.ereader_mode), EReader.Mode.entries, EReader.mode, { it.label },
            { EReader.updateMode(context, it) }, key = "ereaderMode", hint = str(R.string.ereader_mode_hint),
        )
        if (EReader.active) {
            Choice(
                str(R.string.ereader_pages), EReader.Pages.entries, EReader.pages, { it.label },
                EReader::updatePages, key = "ereaderPages", hint = EReader.pages.description,
            )
            Choice(
                str(R.string.ereader_flash), listOf(0, 3, 6, 10, 20), EReader.flashEvery,
                { if (it == 0) str(R.string.ereader_flash_never) else str(R.string.ereader_flash_n, it) },
                EReader::updateFlashEvery, key = "ereaderFlash", hint = str(R.string.ereader_flash_hint),
            )
            io.github.christiandonatti.fwip.reader.Toggle(
                str(R.string.ereader_start_panels), str(R.string.ereader_start_panels_hint),
                EReader.startPanels, EReader::updateStartPanels, key = "ereaderPanels",
            )
            Advanced("ereaderBoost", "ereaderSmooth", "ereaderFlashClose") {
                if (EReader.pages == EReader.Pages.Auto || EReader.pages == EReader.Pages.Color) Choice(
                    str(R.string.ereader_boost), EReader.Boost.entries, EReader.boost, { it.label },
                    EReader::updateBoost, key = "ereaderBoost", hint = str(R.string.ereader_boost_hint),
                )
                if (EReader.pages == EReader.Pages.Auto || EReader.pages == EReader.Pages.Grey) io.github.christiandonatti.fwip.reader.Toggle(
                    str(R.string.ereader_smooth), str(R.string.ereader_smooth_hint),
                    EReader.smoothGreys, EReader::updateSmoothGreys, key = "ereaderSmooth",
                )
                io.github.christiandonatti.fwip.reader.Toggle(
                    str(R.string.ereader_flash_close), str(R.string.ereader_flash_close_hint),
                    EReader.flashOnClose, EReader::updateFlashOnClose, key = "ereaderFlashClose",
                )
            }
            Text(str(R.string.ereader_what), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextMuted)
            Text(str(R.string.ereader_device_tip), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextMuted)
        }
    }
}
