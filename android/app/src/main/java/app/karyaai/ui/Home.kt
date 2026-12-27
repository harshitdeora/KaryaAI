package app.karyaai.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.Assistant
import app.karyaai.AssistantState
import app.karyaai.Card
import app.karyaai.Entry
import app.karyaai.PausedFor
import app.karyaai.Phase
import app.karyaai.Prefs
import app.karyaai.R
import app.karyaai.Route
import app.karyaai.TaskMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Home(assistant: Assistant, prefs: Prefs, go: (Route) -> Unit) {
    val state by assistant.state.collectAsStateWithLifecycle()
    val level by assistant.level.collectAsStateWithLifecycle()
    val entries by assistant.chat.entries.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().background(palette.paper)) {
        Row(Modifier.statusBarsPadding().padding(start = 20.dp, end = 6.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            if (entries.isNotEmpty() || state.phase.working) Buddy(state.mood(), Modifier.padding(end = 10.dp).size(40.dp), level)
            Text(stringResource(R.string.app_name), Modifier.weight(1f), color = palette.ink, style = Type.heading)
            if (entries.isNotEmpty()) IconTap(R.drawable.ic_new_chat, R.string.new_chat, assistant::newChat)
            IconTap(R.drawable.ic_settings, R.string.settings, { go(Route.Settings) })
        }
        val pausedFor by prefs.pausedFor.collectAsStateWithLifecycle()
        pausedFor?.let { Paused(it) }
        AnimatedContent(
            entries.isEmpty() && !state.phase.working,
            Modifier.weight(1f),
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "home",
        ) { fresh ->
            if (fresh) Welcome(state, level, assistant::submit, go) else Chat(assistant, state, entries)
        }
        ModeChoice(state.mode, !state.phase.working, assistant::selectMode)
        Composer(assistant, state.phase, level, go)
    }
}

@Composable
fun ModeChoice(mode: TaskMode, enabled: Boolean, onSelect: (TaskMode) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(TaskMode.Do, TaskMode.Teach).forEach { choice ->
            val selected = mode == choice
            Surface(
                onClick = { if (enabled) onSelect(choice) },
                modifier = Modifier.weight(1f).semantics { role = Role.Switch; toggleableState = ToggleableState(selected) },
                shape = RoundedCornerShape(22.dp),
                color = if (selected) palette.blue else palette.surface,
                border = BorderStroke(1.dp, if (selected) palette.blue else palette.line),
            ) {
                Text(stringResource(if (choice == TaskMode.Do) R.string.mode_do else R.string.mode_teach),
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    color = if (selected) palette.onBlue else palette.ink, style = Type.small, textAlign = TextAlign.Center)
            }
        }
    }
}

/** Only the user can turn the access on again, so take them to the page for it. */
@Composable
private fun Paused(why: PausedFor) {
    val context = LocalContext.current
    Group(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Labels(stringResource(R.string.paused_title), stringResource(if (why == PausedFor.Payment) R.string.paused_hint else R.string.paused_unused_hint))
            SmallButton(stringResource(R.string.turn_on), { openAccessSettings(context) })
        }
    }
}

// -- before the first message ------------------------------------------------

@Composable
private fun Welcome(state: AssistantState, level: Float, say: (String) -> Unit, go: (Route) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Buddy(state.mood(), Modifier.size(104.dp), level)
        Text(stringResource(R.string.home_title), Modifier.padding(top = 12.dp).semantics { heading() }, color = palette.ink, style = Type.title)
        Text(stringResource(R.string.home_sub), color = palette.soft, style = Type.body)
        Column(Modifier.padding(top = 26.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((icon, example) in EXAMPLES) {
                val text = stringResource(example)
                Suggestion(icon, text) { say(text) }
            }
            Suggestion(R.drawable.ic_heart, stringResource(R.string.care_title)) { go(Route.Care) }
            Suggestion(R.drawable.ic_page, stringResource(R.string.tool_page)) { go(Route.Page) }
            Suggestion(R.drawable.ic_shield, stringResource(R.string.tool_check)) { go(Route.Check()) }
            Suggestion(R.drawable.ic_rupee, stringResource(R.string.tool_practice)) { go(Route.Practice) }
        }
    }
}

private val EXAMPLES = listOf(
    R.drawable.ic_text_size to R.string.try_text,
    R.drawable.ic_alarm to R.string.try_alarm,
    R.drawable.ic_pointer to R.string.try_teach,
)

@Composable
private fun Suggestion(icon: Int, text: String, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.semantics { role = Role.Button }, shape = RoundedCornerShape(26.dp), color = palette.surface) {
        Row(
            Modifier.heightIn(min = 52.dp).padding(start = 16.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null, Modifier.size(22.dp), tint = palette.blueText)
            Text(text, color = palette.ink, style = Type.body)
        }
    }
}

// -- the conversation ----------------------------------------------------------

@Composable
private fun Chat(assistant: Assistant, state: AssistantState, entries: List<Entry>) {
    val reading by assistant.reading.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val last = entries.lastOrNull()
    val taskRuns = (last as? Entry.Task)?.status == Entry.Status.Running
    // Always show the newest thing, and all of it.
    LaunchedEffect(entries, state.phase, state.card) { list.animateScrollToItem(entries.size + 1) }
    // The keyboard takes room from below, so stay at the end while it opens.
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.viewportSize.height }.collect { list.scrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
    }
    LazyColumn(
        Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        items(entries, key = { it.id }) { entry ->
            when (entry) {
                is Entry.Said -> SaidBubble(entry.text)
                is Entry.Reply -> ReplyText(entry, newest = entry == last, reading = reading == entry.id, onRead = { assistant.read(entry) }, onRetry = assistant::submit)
                is Entry.Task -> TaskCard(entry, state.phase)
            }
        }
        item("now") {
            val card = state.card
            when {
                card != null -> Answers(card, assistant::answer, assistant::pick)
                state.phase.working && !taskRuns -> Working(state.phase)
            }
        }
        item("end") { Box(Modifier.size(1.dp)) }
    }
}

@Composable
private fun SaidBubble(text: String) = Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
    val spoken = "${stringResource(R.string.you_said)}: $text"
    Surface(Modifier.padding(start = 48.dp).widthIn(max = 420.dp).semantics { contentDescription = spoken }, shape = RoundedCornerShape(22.dp), color = palette.surface) {
        Text(text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = palette.ink, style = Type.body)
    }
}

@Composable
private fun ReplyText(reply: Entry.Reply, newest: Boolean, reading: Boolean, onRead: () -> Unit, onRetry: (String) -> Unit) = Column(Modifier.fillMaxWidth()) {
    val context = LocalContext.current
    Text(
        reply.text,
        if (newest) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        color = if (reply.problem) palette.soft else palette.ink, style = Type.reply,
    )
    reply.photo?.let { Photo(it, 240) }
    if (reply.retry != null && newest) SmallButton(stringResource(R.string.retry), { onRetry(reply.retry) }, Modifier.padding(top = 10.dp))
    // The icons line up with the text, although their touch areas are larger.
    if (!reply.problem && (newest || reading)) Row(Modifier.offset(x = (-14).dp)) {
        IconTap(
            if (reading) R.drawable.ic_stop else R.drawable.ic_speaker, if (reading) R.string.stop_reading else R.string.read_aloud, onRead,
            tint = if (reading) palette.blueText else palette.soft, iconSize = 20.dp,
        )
        IconTap(
            R.drawable.ic_copy, R.string.copy,
            { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("KaryaAI", reply.text)) },
            tint = palette.soft, iconSize = 20.dp,
        )
    }
}

/** What KaryaAI is doing in other apps, step by step. It stays in the chat afterwards. */
@Composable
private fun TaskCard(task: Entry.Task, phase: Phase) {
    val running = task.status == Entry.Status.Running
    Surface(Modifier.fillMaxWidth(), shape = Round, color = palette.paper, border = BorderStroke(1.dp, palette.line)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when (task.status) {
                    Entry.Status.Running -> VoiceLine(Phase.Thinking, 0f, Modifier.size(32.dp, 22.dp))
                    Entry.Status.Done -> Icon(painterResource(R.drawable.ic_check), null, Modifier.size(22.dp), tint = palette.go)
                    else -> Icon(painterResource(R.drawable.ic_close), null, Modifier.size(22.dp), tint = palette.soft)
                }
                val label = when (task.status) {
                    Entry.Status.Running -> if (phase == Phase.Waiting) R.string.mic_waiting else if (task.teaching) R.string.mic_guiding else R.string.mic_acting
                    Entry.Status.Done -> R.string.task_done
                    Entry.Status.Stopped -> R.string.task_stopped
                    Entry.Status.Unfinished -> R.string.task_unfinished
                }
                Text(stringResource(label), color = palette.ink, style = Type.strong)
            }
            task.steps.forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val now = running && i == task.steps.lastIndex
                    Text("${i + 1}", Modifier.widthIn(min = 22.dp), color = palette.soft, style = Type.small)
                    Text(step, color = if (now) palette.ink else palette.soft, style = Type.small)
                }
            }
        }
    }
}

@Composable
private fun Working(phase: Phase) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    VoiceLine(Phase.Thinking, 0f, Modifier.size(40.dp, 24.dp))
    Text(stringResource(phase.label()), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.soft, style = Type.body)
}

@Composable
private fun Answers(card: Card, onAnswer: (Boolean) -> Unit, onPick: (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (card.yesNo) YesNo(onAnswer)
    for (option in card.options) Choice(option) { onPick(option) }
}

/** The latest answer or question by itself, where there is no room for the whole chat. */
@Composable
fun Latest(state: AssistantState, onAnswer: (Boolean) -> Unit, onPick: (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val notice = state.notice
    val text = state.card?.question ?: if (notice != null) stringResource(notice.text()) else state.reply
    if (text.isBlank() && state.heard.isNotBlank()) Text(state.heard, color = palette.soft, style = Type.body)
    if (text.isNotBlank()) Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.ink, style = Type.body)
    state.card?.let { card ->
        card.photo?.let { Photo(it, 150) }
        Answers(card, onAnswer, onPick)
    }
}

@Composable
private fun Choice(text: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = Round, color = palette.paper, border = BorderStroke(1.dp, palette.soft.copy(alpha = 0.6f)), modifier = Modifier.semantics { role = Role.Button }) {
        Text(text, Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 14.dp), color = palette.ink, style = Type.strong)
    }
}

@Composable
private fun Photo(photo: Uri, height: Int) {
    val image = rememberPhoto(photo, 900)
    // Takes up its room before it has loaded. Otherwise it would push the yes and no buttons off the screen.
    Box(Modifier.padding(top = 12.dp).fillMaxWidth().height(height.dp).clip(Round).background(palette.surface)) {
        if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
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
