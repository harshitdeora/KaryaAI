package app.karyaai.ui

import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.karyaai.KaryaApp
import app.karyaai.Notice
import app.karyaai.Phase
import app.karyaai.R
import app.karyaai.net.ApiException
import app.karyaai.net.CheckResult

/** Checks a message for fraud. The answer is "danger" or "not confirmed", never "safe". */
@Composable
fun Check(app: KaryaApp, shared: String, onBack: () -> Unit) {
    var text by rememberSaveable(shared) { mutableStateOf(shared) }
    var checking by remember(shared) { mutableStateOf(shared.isNotBlank()) }
    var result by remember(shared) { mutableStateOf<CheckResult?>(null) }
    var notice by remember(shared) { mutableStateOf<Notice?>(null) }
    val context = LocalContext.current
    val language = app.prefs.language.value.speech

    LaunchedEffect(checking) {
        if (!checking) return@LaunchedEffect
        notice = null
        try {
            result = app.api.check(text, language)
        } catch (e: ApiException) {
            notice = if (e.kind == ApiException.Kind.Offline) Notice.Offline else Notice.Server
        }
        checking = false
    }
    LaunchedEffect(result) { result?.let { app.speaker.play(it.speech, it.say, language) } }

    Column(Modifier.fillMaxSize().background(palette.paper).systemBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.check_title), onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            val found = result
            if (found != null) {
                Verdict(found) { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:1930"))) }
                Text("“${text.trim().take(400)}”", color = palette.soft, style = Type.body)
                BigButton(R.string.check_again, { text = ""; result = null }, Modifier.fillMaxWidth(), filled = false)
            } else {
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 170.dp),
                    enabled = !checking, textStyle = Type.body, shape = Round,
                    placeholder = { Text(stringResource(R.string.check_hint), style = Type.body) },
                )
                notice?.let { Text(stringResource(it.text()), color = palette.danger, style = Type.body) }
                if (checking) {
                    Text(stringResource(R.string.check_working), color = palette.ink, style = Type.strong)
                    VoiceLine(Phase.Thinking, 0f, Modifier.fillMaxWidth().height(40.dp))
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BigButton(
                            R.string.check_paste,
                            {
                                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                                clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.let { text = it.toString() }
                            },
                            Modifier.weight(1f), filled = false,
                        )
                        BigButton(R.string.check_button, { checking = true }, Modifier.weight(1f), enabled = text.isNotBlank())
                    }
                    Text(stringResource(R.string.check_tip), color = palette.soft, style = Type.body)
                }
            }
        }
    }
}

@Composable
private fun Verdict(result: CheckResult, onCall: () -> Unit) {
    val danger = result.verdict == "danger"
    Column(
        Modifier.fillMaxWidth().clip(Round).background(if (danger) palette.dangerPaper else palette.surface).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Buddy(Mood.Worried, Modifier.size(64.dp))
        Text(
            stringResource(if (danger) R.string.danger else R.string.unconfirmed),
            Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            color = if (danger && palette.dangerPaper.red > 0.5f) palette.danger else palette.ink, style = Type.title,
        )
        Text(stringResource(if (danger) R.string.danger_advice else R.string.unconfirmed_advice), color = palette.ink, style = Type.strong)
    }
    val reasons = result.reasons.mapNotNull(::reason)
    if (reasons.isNotEmpty()) {
        Text(stringResource(R.string.why), color = palette.soft, style = Type.small)
        for (r in reasons) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(painterResource(R.drawable.ic_close), null, Modifier.padding(top = 2.dp).size(22.dp), tint = palette.danger)
                Text(stringResource(r), color = palette.ink, style = Type.body)
            }
        }
    }
    if (danger) {
        Text(stringResource(R.string.danger_next), color = palette.ink, style = Type.body)
        BigButton(R.string.call_1930, onCall, Modifier.fillMaxWidth(), color = palette.danger)
    }
}

@StringRes
private fun reason(code: String): Int? = when (code) {
    "asks_secret" -> R.string.reason_asks_secret
    "asks_money" -> R.string.reason_asks_money
    "threat" -> R.string.reason_threat
    "too_good" -> R.string.reason_too_good
    "pretends" -> R.string.reason_pretends
    "install" -> R.string.reason_install
    "link_disguised" -> R.string.reason_link_disguised
    "link_apk" -> R.string.reason_link_apk
    "link_hidden" -> R.string.reason_link_hidden
    "link_lookalike" -> R.string.reason_link_lookalike
    else -> null
}
