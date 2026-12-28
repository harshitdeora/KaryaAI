package app.karyaai.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.Assistant
import app.karyaai.AssistantState
import app.karyaai.Phase
import app.karyaai.R

/**
 * KaryaAI over other apps. Tap to talk or type, whichever the user did last; the small sign says which. While it works, this is all
 * there is to see, and a tap makes it wait and listen. The sign is filled while the mic is on without a tap ([hearing]).
 * It rests half behind the edge of the screen. Drag to move it.
 */
@Composable
fun FloatingMic(state: AssistantState, types: Boolean, hearing: Boolean, atLeft: Boolean, onTap: () -> Unit, onDrag: (Float, Float) -> Unit, onDrop: () -> Unit) {
    val p = palette
    val haptic = LocalHapticFeedback.current
    val working = state.phase.working
    val name = stringResource(if (working) R.string.interrupt else if (types) R.string.ask_hint else if (hearing) R.string.whats_next else R.string.mic_idle)
    Box(
        Modifier
            .size(68.dp)
            .semantics {
                contentDescription = name
                onClick { onTap(); true }
            }
            .pointerInput(Unit) {
                detectTapGestures {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onTap()
                }
            }
            .pointerInput(Unit) { detectDragGestures(onDragEnd = onDrop, onDragCancel = onDrop) { change, drag -> change.consume(); onDrag(drag.x, drag.y) } },
        contentAlignment = Alignment.Center,
    ) {
        Buddy(if (working) state.mood() else if (state.wondering) Mood.Thinking else if (hearing) Mood.Listening else Mood.Calm, Modifier.size(62.dp), outlined = true)
        Box(
            // On the side that is not behind the edge.
            Modifier.align(if (atLeft) Alignment.BottomEnd else Alignment.BottomStart).size(28.dp).background(if (hearing) p.blue else p.onBlue, CircleShape).border(2.dp, if (hearing) p.onBlue else p.blue, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (working) R.drawable.ic_pause else if (types) R.drawable.ic_keyboard else R.drawable.ic_mic), null,
                Modifier.size(16.dp), tint = if (hearing) p.onBlue else p.blue,
            )
        }
    }
}

/** What KaryaAI said ends in a question, so the user will want to answer. */
val AssistantState.asks: Boolean get() = card != null || reply.trimEnd().endsWith("?")

/**
 * What the character opens into, as small as it can be: one row to talk or type in, a short answer, or a question with its buttons.
 * It is never open while KaryaAI works, so the user sees the whole screen.
 */
@Composable
fun FloatingPanel(assistant: Assistant, typing: Boolean, onType: (Boolean) -> Unit, onHold: () -> Unit, onClose: () -> Unit) {
    val state by assistant.state.collectAsStateWithLifecycle()
    val level by assistant.level.collectAsStateWithLifecycle()
    val p = palette
    val listening = state.phase == Phase.Listening
    val border = if (listening) BorderStroke(2.dp, p.blue) else BorderStroke(1.dp, p.line)
    val hint = if (state.card != null) R.string.answer_hint else R.string.ask_hint
    val panel = LocalView.current
    // The overlay is reused. A longer follow-up can inherit the previous question's window height.
    LaunchedEffect(state.card?.question, typing) {
        panel.post { panel.requestLayout() }
    }
    Surface(
        Modifier.statusBarsPadding().navigationBarsPadding().padding(10.dp).fillMaxWidth(),
        shape = RoundedCornerShape(28.dp), color = p.paper, border = border, shadowElevation = 10.dp,
    ) {
        Column(Modifier.padding(6.dp)) {
            val inputRow = typing || listening || state.asks || state.held
            // The last answer is only in the way once the user goes on, unless it was a question.
            if (state.asks || !(typing || listening || state.held)) Row(verticalAlignment = Alignment.CenterVertically) {
                Said(state, assistant, onHold, Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 8.dp), if (assistant.typed) null else ({ assistant.correct(it); onType(true) }))
                if (!inputRow) {
                    // Cut a long answer short by saying the next thing.
                    if (state.phase == Phase.Speaking && assistant.canHear) IconTap(R.drawable.ic_mic, R.string.mic_idle, assistant::tapMic)
                    IconTap(R.drawable.ic_close, R.string.stop, onClose)
                }
            }
            when {
                typing -> PanelTyping(
                    assistant, hint, onClose, shortcuts = !state.asks && !state.held && state.phase == Phase.Idle,
                    onTalk = if (assistant.canHear) ({ onType(false); assistant.tapMic() }) else null,
                    onSend = { onType(false); assistant.submit(it) },
                )
                listening -> Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTap(R.drawable.ic_keyboard, R.string.type_instead, { onType(true) })
                    VoiceLine(Phase.Listening, level, Modifier.weight(1f).padding(horizontal = 8.dp).height(36.dp))
                    RoundTap(R.drawable.ic_check, R.string.mic_listening_hint, assistant::tapMic)
                    IconTap(R.drawable.ic_close, R.string.stop, onClose)
                }
                inputRow -> Row(verticalAlignment = Alignment.CenterVertically) {
                    TypeHere(hint, Modifier.weight(1f)) { onType(true) }
                    if (assistant.canHear) RoundTap(R.drawable.ic_mic, R.string.mic_idle, assistant::tapMic, Modifier.padding(start = 6.dp))
                    IconTap(R.drawable.ic_close, R.string.stop, onClose)
                }
            }
            if (state.held) StopOrGoOn(onClose, onGoOn = { onType(false); assistant.goOn() }, Modifier.padding(top = 6.dp))
        }
    }
}

/** The answer, question or step. A long one is cut short until it is tapped; all of it is in the chat too. */
@Composable
private fun Said(state: AssistantState, assistant: Assistant, onHold: () -> Unit, modifier: Modifier, onCorrect: ((String) -> Unit)?) {
    val notice = state.notice
    val text = state.card?.question ?: if (notice != null) stringResource(notice.text()) else state.reply
    var whole by remember(text) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // What was heard, to see at a glance whether it was right.
        if (onCorrect != null && state.heard.isNotBlank()) Row(
            Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = stringResource(R.string.correct_said), role = Role.Button) { onCorrect(state.heard) }.heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(state.heard, Modifier.weight(1f, fill = false), color = palette.soft, style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.correct_said), Modifier.padding(start = 8.dp).size(18.dp), tint = palette.soft)
        }
        if (text.isNotBlank()) Text(
            text,
            (if (cut && !whole) Modifier.clickable { whole = true; onHold() } else Modifier)
                .then(when {
                    state.card?.formAnswer == true -> Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState())
                    whole -> Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())
                    else -> Modifier
                })
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = palette.ink, style = Type.body, maxLines = if (whole || state.card != null) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (it.hasVisualOverflow) cut = true },
        )
        state.card?.let { card ->
            card.photo?.let { Photo(it, 150) }
            Answers(card, assistant::answer, assistant::pick)
        }
    }
}

/** Looks like the text box, and becomes it when tapped. A real one would take the keyboard from the app below. */
@Composable
private fun TypeHere(hint: Int, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier.heightIn(min = 48.dp).clip(shape).background(palette.surface)
            .clickable(onClickLabel = stringResource(R.string.type_instead), role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(hint), Modifier.weight(1f), color = palette.soft, style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(painterResource(R.drawable.ic_keyboard), null, Modifier.size(22.dp), tint = palette.soft)
    }
}

@Composable
private fun PanelTyping(assistant: Assistant, hint: Int, onClose: () -> Unit, shortcuts: Boolean, onTalk: (() -> Unit)?, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf(assistant.takeDraft().orEmpty()) }
    val focus = remember { FocusRequester() }
    fun send() {
        if (text.isNotBlank()) onSend(text)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    if (shortcuts && text.isBlank()) {
        QuickChoices(listOf(stringResource(R.string.quick_fill), stringResource(R.string.quick_explain)), onSend, Modifier.padding(bottom = 6.dp))
    }
    Row(verticalAlignment = Alignment.Bottom) {
        Surface(Modifier.weight(1f), shape = RoundedCornerShape(24.dp), color = palette.surface) {
            TypingBox(text, { text = it }, ::send, hint, Modifier.padding(horizontal = 16.dp).focusRequester(focus))
        }
        if (text.isNotBlank()) RoundTap(R.drawable.ic_send, R.string.send, ::send, Modifier.padding(start = 6.dp))
        else if (onTalk != null) RoundTap(R.drawable.ic_mic, R.string.mic_idle, onTalk, Modifier.padding(start = 6.dp))
        IconTap(R.drawable.ic_close, R.string.stop, onClose)
    }
}
