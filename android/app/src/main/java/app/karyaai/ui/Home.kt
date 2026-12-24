package app.karyaai.ui

import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.Assistant
import app.karyaai.AssistantState
import app.karyaai.Card
import app.karyaai.Phase
import app.karyaai.R
import app.karyaai.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Home(assistant: Assistant, go: (Route) -> Unit) {
    val state by assistant.state.collectAsStateWithLifecycle()
    val level by assistant.level.collectAsStateWithLifecycle()
    val resting = state == AssistantState()
    Column(Modifier.fillMaxSize().background(palette.paper)) {
        Row(Modifier.statusBarsPadding().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.app_name), Modifier.weight(1f), color = palette.blueText, style = Type.strong)
            if (resting) {
                IconTap(R.drawable.ic_settings, R.string.settings, { go(Route.Settings) })
            } else {
                IconTap(R.drawable.ic_close, R.string.close, assistant::stop)
            }
        }
        AnimatedContent(
            resting,
            Modifier.weight(1f),
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "home",
        ) { atRest ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                if (atRest) Start(assistant::submit, go) else Conversation(state, assistant::answer)
                Spacer(Modifier.height(24.dp))
            }
        }
        MicSlab(state.phase, level, assistant::tapMic)
    }
}

@Composable
private fun Start(say: (String) -> Unit, go: (Route) -> Unit) {
    Text(
        stringResource(R.string.home_title),
        Modifier.padding(top = 20.dp, bottom = 28.dp).semantics { heading() },
        color = palette.ink, style = Type.title, overflow = TextOverflow.Visible,
    )
    Text(stringResource(R.string.home_try), color = palette.soft, style = Type.small)
    for (example in listOf(R.string.try_text, R.string.try_alarm, R.string.try_teach)) {
        val text = stringResource(example)
        Text(
            "“$text”",
            Modifier.fillMaxWidth().clickable(role = Role.Button) { say(text) }.heightIn(min = 56.dp).padding(vertical = 14.dp),
            color = palette.ink, style = Type.strong,
        )
        Rule()
    }
    Spacer(Modifier.height(28.dp))
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Door(R.string.tool_check, R.string.tool_check_hint) { go(Route.Check()) }
        Door(R.string.tool_practice, R.string.tool_practice_hint) { go(Route.Practice) }
    }
}

@Composable
private fun Door(title: Int, hint: Int, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = Round, color = palette.surface) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Labels(stringResource(title), stringResource(hint))
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(24.dp), tint = palette.blueText)
        }
    }
}

/** What was said and what KaryaAI answered. Used on the home screen and in the floating panel. */
@Composable
fun Conversation(state: AssistantState, onAnswer: (Boolean) -> Unit, compact: Boolean = false) {
    if (state.heard.isNotBlank() && !(compact && state.reply.isNotBlank())) {
        Text(stringResource(R.string.you_said), Modifier.padding(top = if (compact) 0.dp else 20.dp), color = palette.soft, style = Type.small)
        Text(state.heard, color = palette.ink, style = Type.body)
        Spacer(Modifier.height(if (compact) 4.dp else 24.dp))
    }
    val notice = state.notice
    val text = state.card?.question ?: if (notice != null) stringResource(notice.text()) else state.reply
    if (text.isNotBlank()) {
        Text(
            text,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = palette.ink, style = if (compact) Type.strong else Type.reply,
        )
    }
    state.card?.let { card ->
        CardPhoto(card, if (compact) 150 else 240)
        YesNo(onAnswer, Modifier.padding(top = 20.dp))
    }
}

@Composable
private fun CardPhoto(card: Card, height: Int) {
    val photo = card.photo ?: return
    val image = rememberPhoto(photo, 900) ?: return
    Image(
        image, null,
        Modifier.padding(top = 16.dp).fillMaxWidth().height(height.dp).clip(Round),
        contentScale = ContentScale.Crop,
    )
}

/** Loads a photo at about the size needed. Null while loading, or if it is gone. */
@Composable
fun rememberPhoto(uri: Uri, pixels: Int): ImageBitmap? {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    context.contentResolver.loadThumbnail(uri, Size(pixels, pixels), null).asImageBitmap()
                } else {
                    context.contentResolver.openInputStream(uri)!!.use {
                        val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                        android.graphics.BitmapFactory.decodeStream(it, null, options)!!.asImageBitmap()
                    }
                }
            }.getOrNull()
        }
    }
    return image
}

/** The one button. It fills the bottom of the screen, where a thumb already is. */
@Composable
fun MicSlab(phase: Phase, level: Float, onTap: () -> Unit) {
    val p = palette
    Surface(
        onClick = onTap,
        color = p.blue,
        contentColor = p.onBlue,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        modifier = Modifier.fillMaxWidth().semantics { role = Role.Button },
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 28.dp).padding(top = 18.dp, bottom = 22.dp)) {
            VoiceLine(phase, level, Modifier.fillMaxWidth().height(56.dp))
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(60.dp).background(p.marker, RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                    Icon(painterResource(phase.icon()), null, Modifier.size(34.dp), tint = p.onMarker)
                }
                Column(Modifier.padding(start = 18.dp).heightIn(min = 60.dp), verticalArrangement = Arrangement.Center) {
                    Text(stringResource(phase.label()), style = Type.heading)
                    phase.hint()?.let { Text(stringResource(it), color = p.onBlue.copy(alpha = 0.85f), style = Type.small) }
                }
            }
        }
    }
}
