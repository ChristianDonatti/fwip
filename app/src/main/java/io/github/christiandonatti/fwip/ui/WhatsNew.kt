package io.github.christiandonatti.fwip.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.str

/**
 * What changed, shown once after an update, each with a way to try it. [batch] numbers grow with
 * every release that has news; the app remembers the last batch it showed.
 */
data class NewsItem(
    val batch: Int,
    val glyph: GroupGlyph,
    @StringRes val title: Int,
    @StringRes val text: Int,
    /** A Settings place to try it ("light/ink"), or null. */
    val target: String?,
)

object WhatsNew {
    val items = listOf(
        NewsItem(1, GroupGlyph.Folder, R.string.news_settings, R.string.news_settings_text, ""),
        NewsItem(1, GroupGlyph.Sun, R.string.news_light, R.string.news_light_text, "light/schedule"),
        NewsItem(1, GroupGlyph.Panels, R.string.news_ink, R.string.news_ink_text, "light/ink"),
        NewsItem(1, GroupGlyph.Chart, R.string.news_clock, R.string.news_clock_text, "light/clock"),
        NewsItem(1, GroupGlyph.Wifi, R.string.news_keys, R.string.news_keys_text, "comics/keys"),
        NewsItem(1, GroupGlyph.Info, R.string.news_dream, R.string.news_dream_text, "alerts/dream"),
        NewsItem(1, GroupGlyph.Sync, R.string.news_backup, R.string.news_backup_text, "sync/autobackup"),
        NewsItem(1, GroupGlyph.Disk, R.string.news_drop, R.string.news_drop_text, null),
        NewsItem(2, GroupGlyph.Book, R.string.news_books, R.string.news_books_text, null),
        NewsItem(2, GroupGlyph.Palette, R.string.news_book_look, R.string.news_book_look_text, "books/bookTheme"),
        NewsItem(2, GroupGlyph.Chart, R.string.news_book_time, R.string.news_book_time_text, null),
        NewsItem(2, GroupGlyph.Bell, R.string.news_book_tools, R.string.news_book_tools_text, null),
        NewsItem(3, GroupGlyph.Book, R.string.news_book3d, R.string.news_book3d_text, "books/book3d"),
        NewsItem(3, GroupGlyph.Sun, R.string.news_scenes, R.string.news_scenes_text, "books/scene"),
        NewsItem(3, GroupGlyph.Panels, R.string.news_paper_books, R.string.news_paper_books_text, "books/bookTurn"),
        NewsItem(3, GroupGlyph.Panels, R.string.news_comic3d, R.string.news_comic3d_text, "comics/comic3d"),
        NewsItem(3, GroupGlyph.Sync, R.string.news_inapp_update, R.string.news_inapp_update_text, null),
        NewsItem(4, GroupGlyph.Book, R.string.news_real_book, R.string.news_real_book_text, "books/book3d"),
        NewsItem(4, GroupGlyph.Chart, R.string.news_up_next, R.string.news_up_next_text, null),
        NewsItem(4, GroupGlyph.Folder, R.string.news_filters, R.string.news_filters_text, null),
        NewsItem(4, GroupGlyph.Panels, R.string.news_rotation, R.string.news_rotation_text, null),
        NewsItem(4, GroupGlyph.Folder, R.string.news_swipe, R.string.news_swipe_text, null),
        NewsItem(4, GroupGlyph.Palette, R.string.news_covers, R.string.news_covers_text, null),
        NewsItem(4, GroupGlyph.Info, R.string.news_end, R.string.news_end_text, null),
        NewsItem(5, GroupGlyph.Book, R.string.news_places, R.string.news_places_text, "books/book3d"),
        NewsItem(5, GroupGlyph.Book, R.string.news_shut, R.string.news_shut_text, null),
        NewsItem(5, GroupGlyph.Palette, R.string.news_touches, R.string.news_touches_text, null),
        NewsItem(6, GroupGlyph.Reader, R.string.news_ereader, R.string.news_ereader_text, "ereader/ereaderMode"),
        NewsItem(7, GroupGlyph.Sync, R.string.news_github_sync, R.string.news_github_sync_text, "sync/sync"),
        NewsItem(8, GroupGlyph.Panels, R.string.news_series, R.string.news_series_text, null),
        NewsItem(8, GroupGlyph.Reader, R.string.news_panel, R.string.news_panel_text, null),
        NewsItem(8, GroupGlyph.Panels, R.string.news_fill, R.string.news_fill_text, "comics/fit"),
        NewsItem(8, GroupGlyph.Folder, R.string.news_webtoon, R.string.news_webtoon_text, null),
        NewsItem(8, GroupGlyph.Palette, R.string.news_home2, R.string.news_home2_text, null),
        NewsItem(8, GroupGlyph.Info, R.string.news_lean, R.string.news_lean_text, ""),
        NewsItem(8, GroupGlyph.Sun, R.string.news_places2, R.string.news_places2_text, "books/scene"),
        NewsItem(8, GroupGlyph.Sync, R.string.news_safe, R.string.news_safe_text, null),
    )

    val latest: Int get() = items.maxOf { it.batch }
}

/**
 * The news since the last time ([all] shows everything, from Settings › About). [onTry] opens a
 * Settings place; without it the buttons are left out.
 */
@Composable
fun WhatsNewDialog(all: Boolean, onDismiss: () -> Unit, since: Int = 0, onTry: ((String) -> Unit)? = null) {
    val list = WhatsNew.items.filter { all || it.batch > since }.sortedByDescending { it.batch }
    FwipDialog(onDismiss) {
        // After an update to an official version, say which one it is.
        val title = if (!all && io.github.christiandonatti.fwip.BuildConfig.OFFICIAL) {
            str(R.string.whats_new_in, io.github.christiandonatti.fwip.BuildConfig.VERSION_NAME)
        } else str(R.string.whats_new)
        DialogTitle(title, onDismiss)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            list.forEach { n ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(io.github.christiandonatti.fwip.ui.theme.FwipColors.Surface)
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        Modifier.size(38.dp).clip(CircleShape).background(io.github.christiandonatti.fwip.ui.theme.FwipColors.Amber.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) { GroupIcon(n.glyph, io.github.christiandonatti.fwip.ui.theme.FwipColors.Amber, size = 20.dp) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(str(n.title), style = MaterialTheme.typography.labelLarge)
                        Text(str(n.text), style = MaterialTheme.typography.bodySmall, color = io.github.christiandonatti.fwip.ui.theme.FwipColors.TextMuted)
                        if (onTry != null && n.target != null) {
                            PillButton(str(R.string.news_try), { onTry(n.target) }, style = PillStyle.Ghost, height = 36.dp)
                        }
                    }
                }
            }
        }
        PillButton(str(R.string.news_done), onDismiss, style = PillStyle.Amber, height = 48.dp, modifier = Modifier.fillMaxWidth())
    }
}
