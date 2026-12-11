package io.github.christiandonatti.fwip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.christiandonatti.fwip.GitHubStep
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.SyncInfo
import io.github.christiandonatti.fwip.data.JoinRequest
import io.github.christiandonatti.fwip.str
import io.github.christiandonatti.fwip.ui.theme.FwipColors

/** What the GitHub part of the sync screen can ask for. */
class GitHubActions(
    val signIn: () -> Unit = {},
    val cancel: () -> Unit = {},
    val paste: (String) -> Unit = {},
    val pairCode: () -> String? = { null },
    val answer: (JoinRequest, Boolean) -> Unit = { _, _ -> },
    val checkRequests: () -> Unit = {},
)

private fun ghCopy(context: android.content.Context, text: String) {
    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Fwip", text))
}

@Composable
private fun GhCard(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(FwipColors.Surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun GhBigCode(code: String) {
    Text(code, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 30.sp, letterSpacing = 3.sp, color = FwipColors.Text)
}

/** Not syncing yet: sign in with GitHub (or paste a code from a device already in). */
@Composable
internal fun GitHubSignIn(info: SyncInfo, actions: GitHubActions) {
    val context = LocalContext.current
    var pasting by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }

    Text(str(R.string.gh_title).uppercase(), style = MaterialTheme.typography.labelSmall, color = FwipColors.Amber)
    Text(str(R.string.gh_explain), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextMuted)

    when (val step = info.github) {
        GitHubStep.Working -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = FwipColors.Amber, strokeWidth = 2.dp)
            Text(str(R.string.gh_working), style = MaterialTheme.typography.bodyMedium, color = FwipColors.TextSoft)
        }
        is GitHubStep.Code -> {
            GhCard {
                Text(str(R.string.gh_code_title), style = MaterialTheme.typography.labelLarge)
                GhBigCode(step.code)
                Text(str(R.string.gh_code_hint, step.url.removePrefix("https://")), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextSoft)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(str(R.string.gh_open), {
                    ghCopy(context, step.code)
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(step.url))) }
                }, style = PillStyle.Amber, height = 46.dp, modifier = Modifier.weight(1f))
                PillButton(str(R.string.gh_copy), { ghCopy(context, step.code) }, style = PillStyle.Ghost, height = 46.dp)
            }
            PillButton(str(R.string.cancel), actions.cancel, style = PillStyle.Ghost, height = 44.dp)
        }
        is GitHubStep.Waiting -> {
            GhCard {
                Text(str(R.string.gh_wait_title), style = MaterialTheme.typography.labelLarge)
                GhBigCode(step.code)
                Text(str(R.string.gh_wait_hint), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextSoft)
            }
            PillButton(str(R.string.cancel), actions.cancel, style = PillStyle.Ghost, height = 44.dp)
        }
        else -> {
            (step as? GitHubStep.Failed)?.let {
                Text(it.message, style = MaterialTheme.typography.bodyMedium, color = FwipColors.Danger)
            }
            PillButton(str(R.string.gh_sign_in), actions.signIn, style = PillStyle.Amber, height = 50.dp, modifier = Modifier.fillMaxWidth())
            if (!pasting) {
                SheetButton(str(R.string.gh_paste), { pasting = true })
            } else {
                Field(str(R.string.gh_paste_label), code, { code = it }, "FWIP1:…")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(str(R.string.gh_paste_from_clipboard), {
                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.let { code = it }
                    }, style = PillStyle.Ghost, height = 46.dp, modifier = Modifier.weight(1f))
                    PillButton(str(R.string.gh_join), { actions.paste(code) }, style = PillStyle.Amber, height = 46.dp, enabled = code.contains("FWIP1:"))
                }
            }
        }
    }
}

/** Syncing through GitHub: devices asking to join, and letting another device in. */
@Composable
internal fun GitHubConnected(info: SyncInfo, actions: GitHubActions) {
    val context = LocalContext.current
    var showCode by remember { mutableStateOf(false) }

    // While this screen is open, a device asking to join shows up within seconds.
    LaunchedEffect(Unit) {
        while (true) {
            actions.checkRequests()
            kotlinx.coroutines.delay(6000)
        }
    }

    info.requests.forEach { r ->
        GhCard {
            Text(str(R.string.gh_request_title, r.name.ifBlank { "?" }), style = MaterialTheme.typography.labelLarge)
            Text(str(R.string.gh_request_hint), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextSoft)
            GhBigCode(r.code)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(str(R.string.gh_allow), { actions.answer(r, true) }, style = PillStyle.Amber, height = 46.dp, modifier = Modifier.weight(1f))
                PillButton(str(R.string.gh_deny), { actions.answer(r, false) }, style = PillStyle.Ghost, height = 46.dp)
            }
        }
    }

    if (!showCode) {
        SheetButton(str(R.string.gh_add_device), { showCode = true })
    } else {
        GhCard {
            Text(str(R.string.gh_add_device), style = MaterialTheme.typography.labelLarge)
            Text(str(R.string.gh_add_device_hint), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextSoft)
        }
        val code = remember { actions.pairCode() }
        if (code != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(str(R.string.gh_copy_pair), { ghCopy(context, code) }, style = PillStyle.Ghost, height = 46.dp, modifier = Modifier.weight(1f))
                PillButton(str(R.string.gh_share_pair), {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, code)
                    runCatching { context.startActivity(android.content.Intent.createChooser(send, null)) }
                }, style = PillStyle.Ghost, height = 46.dp, modifier = Modifier.weight(1f))
            }
            Text(str(R.string.gh_pair_warning), style = MaterialTheme.typography.bodySmall, color = FwipColors.TextMuted)
        }
    }
}
