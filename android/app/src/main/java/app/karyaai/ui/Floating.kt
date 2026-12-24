package app.karyaai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** The mic that stays over other apps. Tap to talk, drag to move it out of the way. */
@Composable
fun FloatingMic(onTap: () -> Unit, onDrag: (Float, Float) -> Unit) {
    val p = palette
    val name = stringResource(R.string.mic_idle)
    Box(
        Modifier
            .size(64.dp)
            .background(p.blue, RoundedCornerShape(22.dp))
            .border(2.dp, p.onBlue, RoundedCornerShape(22.dp))
            .semantics {
                contentDescription = name
                onClick { onTap(); true }
            }
            .pointerInput(Unit) { detectTapGestures { onTap() } }
            .pointerInput(Unit) { detectDragGestures { change, drag -> change.consume(); onDrag(drag.x, drag.y) } },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_mic), null, Modifier.size(34.dp), tint = p.marker)
    }
}

/** What the floating mic opens into. Stop is always in the same place. */
@Composable
fun FloatingPanel(assistant: Assistant, onClose: () -> Unit) {
    val state by assistant.state.collectAsStateWithLifecycle()
    val level by assistant.level.collectAsStateWithLifecycle()
    val p = palette
    Surface(
        Modifier.statusBarsPadding().navigationBarsPadding().padding(10.dp).fillMaxWidth(),
        shape = RoundedCornerShape(26.dp), color = p.surface, shadowElevation = 10.dp,
    ) {
        Column {
            val hasText = state.reply.isNotBlank() || state.heard.isNotBlank() || state.card != null || state.notice != null
            if (hasText) Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) { Conversation(state, assistant::answer, compact = true) }
            Surface(onClick = assistant::tapMic, color = p.blue, contentColor = p.onBlue) {
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(if (state.phase == Phase.Listening) R.drawable.ic_mic else state.phase.icon()), null, Modifier.size(26.dp), tint = p.marker)
                    Text(stringResource(state.phase.label()), Modifier.padding(start = 12.dp), style = Type.strong)
                    VoiceLine(state.phase, level, Modifier.weight(1f).padding(horizontal = 16.dp).height(36.dp))
                    IconTap(R.drawable.ic_close, R.string.stop, onClose, tint = p.onBlue)
                }
            }
        }
    }
}
