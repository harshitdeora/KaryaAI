package app.karyaai.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.Assistant
import app.karyaai.Phase
import app.karyaai.R

/** KaryaAI over other apps. Tap to talk, drag to move it out of the way. The small mic says that it listens. */
@Composable
fun FloatingMic(onTap: () -> Unit, onDrag: (Float, Float) -> Unit) {
    val p = palette
    val name = stringResource(R.string.mic_idle)
    Box(
        Modifier
            .size(68.dp)
            .semantics {
                contentDescription = name
                onClick { onTap(); true }
            }
            .pointerInput(Unit) { detectTapGestures { onTap() } }
            .pointerInput(Unit) { detectDragGestures { change, drag -> change.consume(); onDrag(drag.x, drag.y) } },
        contentAlignment = Alignment.Center,
    ) {
        Buddy(Mood.Calm, Modifier.size(62.dp), outlined = true)
        Box(
            Modifier.align(Alignment.BottomEnd).size(26.dp).background(p.onBlue, CircleShape).border(2.dp, p.blue, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_mic), null, Modifier.size(16.dp), tint = p.blue)
        }
    }
}

/** What the floating mic opens into. The user can talk or type here too. Stop is always in the same place. */
@Composable
fun FloatingPanel(assistant: Assistant, typing: Boolean, onType: (Boolean) -> Unit, onClose: () -> Unit) {
    val state by assistant.state.collectAsStateWithLifecycle()
    val level by assistant.level.collectAsStateWithLifecycle()
    val p = palette
    Surface(
        Modifier.statusBarsPadding().navigationBarsPadding().padding(10.dp).fillMaxWidth(),
        shape = RoundedCornerShape(28.dp), color = p.paper, border = BorderStroke(1.dp, p.line), shadowElevation = 10.dp,
    ) {
        Column(Modifier.padding(6.dp)) {
            ModeChoice(state.mode, !state.phase.working, assistant::selectMode)
            val hasText = state.reply.isNotBlank() || state.heard.isNotBlank() || state.card != null || state.notice != null
            if (hasText) Box(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp)) { Latest(state, assistant::answer, assistant::pick) }
            if (typing) {
                PanelTyping(if (state.card != null) R.string.answer_hint else if (state.guideQuestions) R.string.guide_ask_hint else R.string.ask_hint, onClose) {
                    onType(false)
                    assistant.submit(it)
                }
            } else {
                Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Buddy(state.mood(), Modifier.size(48.dp), level)
                    Text(stringResource(state.phase.label()), Modifier.weight(1f).padding(horizontal = 12.dp), color = p.soft, style = Type.body)
                    if (!state.phase.working || state.guideQuestions) {
                        IconTap(R.drawable.ic_keyboard, R.string.type_instead, { onType(true) })
                        when {
                            state.phase == Phase.Listening -> RoundTap(R.drawable.ic_check, R.string.mic_listening_hint, assistant::tapMic)
                            state.guideQuestions && assistant.canHear -> RoundTap(R.drawable.ic_mic, R.string.guide_ask_voice, assistant::askGuideByVoice)
                            assistant.canHear -> RoundTap(R.drawable.ic_mic, R.string.mic_idle, assistant::tapMic)
                        }
                    }
                    IconTap(R.drawable.ic_close, R.string.stop, onClose)
                }
            }
        }
    }
}

@Composable
private fun PanelTyping(hint: Int, onClose: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun send() {
        if (text.isNotBlank()) onSend(text)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(verticalAlignment = Alignment.Bottom) {
        Surface(Modifier.weight(1f), shape = RoundedCornerShape(24.dp), color = palette.surface) {
            TypingBox(text, { text = it }, ::send, hint, Modifier.padding(horizontal = 16.dp).focusRequester(focus))
        }
        if (text.isNotBlank()) RoundTap(R.drawable.ic_send, R.string.send, ::send, Modifier.padding(start = 6.dp))
        IconTap(R.drawable.ic_close, R.string.stop, onClose)
    }
}
