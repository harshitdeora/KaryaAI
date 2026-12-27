package app.karyaai.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.Assistant
import app.karyaai.Phase
import app.karyaai.R
import app.karyaai.Route

/** The server takes this much in one message. */
private const val MAX_TYPED = 1000

/**
 * Where the user types or talks. The round button does the one thing that makes sense now: the mic while the box is
 * empty, send once there is text, and stop while KaryaAI is working.
 */
@Composable
fun Composer(assistant: Assistant, phase: Phase, level: Float, go: (Route) -> Unit) {
    val state by assistant.state.collectAsStateWithLifecycle()
    val hearing by assistant.overhearing.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val input = LocalInputModeManager.current
    val box = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val draft by assistant.draft.collectAsStateWithLifecycle()
    LaunchedEffect(draft, phase) {
        // While it listens there is no text box to put it in.
        if (draft != null && phase != Phase.Listening) {
            assistant.takeDraft()?.let { text = it }
            box.requestFocus()
            keyboard?.show()
        }
    }
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        // Android stops asking after two refusals. The permissions page explains what to do then.
        if (yes) assistant.tapMic() else go(Route.Setup)
    }
    fun send() {
        if (text.isBlank() || (phase.working && state.held)) return // it is still thinking about the last words
        assistant.submit(text)
        text = ""
        // Put the keyboard away. With a real keyboard, stay in the box, or the focus would jump to some button.
        if (input.inputMode == InputMode.Touch) focus.clearFocus()
    }
    val activeBorder = when {
        phase == Phase.Listening || hearing -> BorderStroke(2.dp, palette.blue)
        else -> BorderStroke(1.dp, palette.line)
    }
    Surface(
        Modifier.navigationBarsPadding().imePadding().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp).fillMaxWidth(),
        shape = RoundedCornerShape(30.dp), color = palette.surface, border = activeBorder,
    ) {
        if (phase == Phase.Listening) {
            Listening(level, onCancel = assistant::preferTyping, onDone = assistant::tapMic)
            return@Surface
        }
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.Bottom) {
            Tools(go)
            TypingBox(
                text, { text = it }, ::send, if (hearing) R.string.whats_next else R.string.ask_hint,
                Modifier.weight(1f).padding(start = 2.dp, end = 8.dp).focusRequester(box).onFocusChanged { if (it.isFocused) assistant.preferTyping() },
            )
            when {
                text.isNotBlank() -> RoundTap(R.drawable.ic_send, R.string.send, ::send)
                phase.working -> {
                    if (assistant.canHear && !state.held) IconTap(R.drawable.ic_mic, R.string.interrupt, { assistant.interrupt(byVoice = true) })
                    RoundTap(R.drawable.ic_stop, R.string.stop, assistant::stop, color = palette.ink.copy(alpha = 0.72f))
                }
                else -> RoundTap(R.drawable.ic_mic, R.string.mic_idle, { if (assistant.canHear) assistant.tapMic() else askForMic.launch(Manifest.permission.RECORD_AUDIO) })
            }
        }
    }
}

@Composable
private fun Listening(level: Float, onCancel: () -> Unit, onDone: () -> Unit) {
    Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTap(R.drawable.ic_close, R.string.cancel_mic, onCancel)
        Text(stringResource(R.string.mic_listening), Modifier.padding(start = 2.dp), color = palette.ink, style = Type.body)
        VoiceLine(Phase.Listening, level, Modifier.weight(1f).padding(horizontal = 14.dp).height(40.dp))
        RoundTap(R.drawable.ic_check, R.string.mic_listening_hint, onDone)
    }
}

/** A plain text box that grows to a few lines. Also used in the floating panel. */
@Composable
fun TypingBox(text: String, onText: (String) -> Unit, onSend: () -> Unit, @StringRes hint: Int, modifier: Modifier = Modifier) {
    var field by remember { mutableStateOf(TextFieldValue(text)) }
    BasicTextField(
        // Words that were put in for the user, to correct them, start with the cursor at the end.
        if (field.text == text) field else TextFieldValue(text, TextRange(text.length)),
        {
            field = if (it.text.length > MAX_TYPED) TextFieldValue(it.text.take(MAX_TYPED), TextRange(MAX_TYPED)) else it
            onText(field.text)
        },
        // A real keyboard's Enter key sends too. Shift and Enter starts a new line.
        modifier.onPreviewKeyEvent { key ->
            val enter = key.key == Key.Enter && !key.isShiftPressed
            if (enter && key.type == KeyEventType.KeyDown) onSend()
            enter
        },
        textStyle = Type.body.copy(color = palette.ink), maxLines = 5, cursorBrush = SolidColor(palette.blueText),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onSend() }),
        decorationBox = { box ->
            Box(Modifier.padding(vertical = 11.dp), contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) Text(stringResource(hint), color = palette.soft, style = Type.body, maxLines = 1)
                box()
            }
        },
    )
}

@Composable
private fun Tools(go: (Route) -> Unit) {
    var open by remember { mutableStateOf(false) }
    // Read here, because a menu is its own window and would use the phone's language instead of the app's.
    val care = stringResource(R.string.care_title)
    val page = stringResource(R.string.tool_page)
    val check = stringResource(R.string.tool_check)
    val practice = stringResource(R.string.tool_practice)
    Box {
        IconTap(R.drawable.ic_plus, R.string.more_tools, { open = true })
        DropdownMenu(open, { open = false }, shape = Round, containerColor = palette.surface) {
            Tool(R.drawable.ic_heart, care) { open = false; go(Route.Care) }
            Tool(R.drawable.ic_page, page) { open = false; go(Route.Page) }
            Tool(R.drawable.ic_shield, check) { open = false; go(Route.Check()) }
            Tool(R.drawable.ic_rupee, practice) { open = false; go(Route.Practice) }
        }
    }
}

@Composable
private fun Tool(icon: Int, name: String, onClick: () -> Unit) = DropdownMenuItem(
    text = { Row { Text(name, style = Type.body); Spacer(Modifier.width(12.dp)) } },
    onClick = onClick,
    leadingIcon = { Icon(painterResource(icon), null, tint = palette.blueText) },
)
