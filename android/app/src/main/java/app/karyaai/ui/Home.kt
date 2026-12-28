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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.karyaai.screen.Access
import app.karyaai.screen.KaryaService
import app.karyaai.Assistant
import app.karyaai.AssistantState
import app.karyaai.Card
import app.karyaai.Entry
import app.karyaai.PausedFor
import app.karyaai.Phase
import app.karyaai.Prefs
import app.karyaai.R
import app.karyaai.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
        val service by KaryaService.running.collectAsStateWithLifecycle()
        // It can only change on Android's own page, so look again each time we come back.
        val context = LocalContext.current
        var off by remember { mutableStateOf(false) }
        LifecycleResumeEffect(service) {
            off = service == null && !KaryaService.isEnabled(context)
            onPauseOrDispose { }
        }
        // Someone new first gets to see what this is.
        if (off && (pausedFor != null || entries.isNotEmpty())) AccessOff(pausedFor)
        AnimatedContent(
            entries.isEmpty() && !state.phase.working,
            Modifier.weight(1f),
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "home",
        ) { fresh ->
            if (fresh) Welcome(state, level, assistant::submit, go) else Chat(assistant, state, entries)
        }
        if (state.held && state.phase == Phase.Idle) StopOrGoOn(assistant::stop, assistant::goOn, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        Composer(assistant, state.phase, level, go)
    }
}

/** Only the user can turn the access on again, so take them to the page for it. */
@Composable
private fun AccessOff(why: PausedFor?) {
    val context = LocalContext.current
    val tried by Access.tried.collectAsStateWithLifecycle()
    Group(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Labels(stringResource(R.string.paused_title), stringResource(
                when (why) {
                    PausedFor.Payment -> R.string.paused_hint
                    PausedFor.NotInUse -> R.string.paused_unused_hint
                    null -> R.string.access_off_hint
                },
            ))
            SmallButton(stringResource(R.string.turn_on), { openAccessSettings(context) })
        }
        // They tried and it is still off. Android 13 and later block this switch for apps installed outside a store.
        if (tried && Build.VERSION.SDK_INT >= 33) {
            Rule(Modifier.padding(horizontal = 18.dp))
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                Text(stringResource(R.string.access_help), color = palette.ink, style = Type.small)
                SmallButton(stringResource(R.string.access_help_button), { openAppInfo(context) }, Modifier.padding(top = 10.dp))
            }
        }
    }
}

// -- before the first message ------------------------------------------------

@Composable
private fun Welcome(state: AssistantState, level: Float, say: (String) -> Unit, go: (Route) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val p = palette
    Column(
        Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Buddy(state.mood(), Modifier.size(108.dp), level, interactive = true)
        Text(stringResource(R.string.home_title), Modifier.padding(top = 12.dp).semantics { heading() }, color = p.ink, style = Type.title)
        Text(stringResource(R.string.home_sub), Modifier.padding(top = 2.dp), color = p.soft, style = Type.body)
        Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((icon, example) in EXAMPLES) {
                val text = stringResource(example)
                Suggestion(icon, text) { say(text) }
            }
        }
        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolTile(R.drawable.ic_heart, stringResource(R.string.care_title), p.blueText, Modifier.weight(1f)) { go(Route.Care) }
                ToolTile(R.drawable.ic_page, stringResource(R.string.tool_page), p.blueText, Modifier.weight(1f)) { go(Route.Page) }
            }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolTile(R.drawable.ic_shield, stringResource(R.string.tool_check), p.danger, Modifier.weight(1f)) { go(Route.Check()) }
                ToolTile(R.drawable.ic_rupee, stringResource(R.string.tool_practice), p.go, Modifier.weight(1f)) { go(Route.Practice) }
            }
        }
    }
}

private val EXAMPLES = listOf(
    R.drawable.ic_text_size to R.string.try_text,
    R.drawable.ic_alarm to R.string.try_alarm,
)

@Composable
private fun Suggestion(icon: Int, text: String, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Surface(
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
        modifier = Modifier.semantics { role = Role.Button },
        shape = RoundedCornerShape(24.dp),
        color = palette.blueTint,
        border = BorderStroke(1.dp, palette.blue.copy(alpha = 0.16f)),
    ) {
        Row(
            Modifier.heightIn(min = 52.dp).padding(start = 14.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null, Modifier.size(22.dp), tint = palette.blueText)
            Text(text, color = palette.ink, style = Type.body)
        }
    }
}

@Composable
private fun ToolTile(icon: Int, label: String, accent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Surface(
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
        modifier = modifier.fillMaxHeight().heightIn(min = 76.dp).semantics { role = Role.Button },
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.line),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(accent.copy(alpha = 0.13f)), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), null, Modifier.size(20.dp), tint = accent)
            }
            // A little smaller, so that fewer long words have to break.
            Text(label, color = palette.ink, style = Type.strong.copy(fontSize = 15.sp, lineHeight = 22.sp))
        }
    }
}

// -- the conversation ----------------------------------------------------------

@Composable
private fun Chat(assistant: Assistant, state: AssistantState, entries: List<Entry>) {
    val reading by assistant.reading.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val last = entries.lastOrNull()
    val lastSaid = entries.lastOrNull { it is Entry.Said }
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
                is Entry.Said -> SaidBubble(entry.text, onCorrect = if (entry == lastSaid) ({ assistant.correct(entry.text) }) else null)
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
private fun SaidBubble(text: String, onCorrect: (() -> Unit)?) = Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
    val spoken = "${stringResource(R.string.you_said)}: $text"
    // Speech can be misheard, so the newest message can be put right by typing.
    if (onCorrect != null) IconTap(R.drawable.ic_edit, R.string.correct_said, onCorrect, tint = palette.soft, iconSize = 20.dp)
    Surface((if (onCorrect == null) Modifier.padding(start = 48.dp) else Modifier).weight(1f, fill = false).widthIn(max = 420.dp).semantics { contentDescription = spoken }, shape = RoundedCornerShape(22.dp), color = palette.surface) {
        Text(text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = palette.ink, style = Type.body)
    }
}

@Composable
private fun ReplyText(reply: Entry.Reply, newest: Boolean, reading: Boolean, onRead: () -> Unit, onRetry: (String) -> Unit) = Column(Modifier.fillMaxWidth()) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var copied by remember(reply.id) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(Pill).background(if (reply.problem) palette.danger.copy(alpha = 0.5f) else palette.blue.copy(alpha = 0.45f)))
        Text(
            reply.text,
            (if (newest) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier).weight(1f),
            color = if (reply.problem) palette.soft else palette.ink, style = Type.reply,
        )
    }
    reply.photo?.let { Photo(it, 240) }
    if (reply.retry != null && newest) SmallButton(stringResource(R.string.retry), { onRetry(reply.retry) }, Modifier.padding(top = 10.dp))
    // The icons line up with the text, although their touch areas are larger.
    if (!reply.problem && (newest || reading)) Row(Modifier.offset(x = (-2).dp)) {
        IconTap(
            if (reading) R.drawable.ic_stop else R.drawable.ic_speaker, if (reading) R.string.stop_reading else R.string.read_aloud, onRead,
            tint = if (reading) palette.blueText else palette.soft, iconSize = 20.dp,
        )
        IconTap(
            if (copied) R.drawable.ic_check else R.drawable.ic_copy, R.string.copy,
            {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("KaryaAI", reply.text))
                copied = true
            },
            tint = if (copied) palette.go else palette.soft, iconSize = 20.dp,
        )
    }
}

/** What KaryaAI is doing in other apps, step by step. It stays in the chat afterwards. */
@Composable
private fun TaskCard(task: Entry.Task, phase: Phase) {
    val running = task.status == Entry.Status.Running
    Surface(
        Modifier.fillMaxWidth(),
        shape = Round,
        color = if (running) palette.blueTint else palette.surface,
        border = BorderStroke(1.dp, if (running) palette.blue.copy(alpha = 0.55f) else palette.line),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when (task.status) {
                    Entry.Status.Running -> VoiceLine(Phase.Thinking, 0f, Modifier.size(34.dp, 22.dp), color = palette.blueText)
                    Entry.Status.Done -> Icon(painterResource(R.drawable.ic_check), null, Modifier.size(22.dp), tint = palette.go)
                    else -> Icon(painterResource(R.drawable.ic_close), null, Modifier.size(22.dp), tint = palette.soft)
                }
                val label = when (task.status) {
                    Entry.Status.Running -> if (phase == Phase.Waiting) R.string.mic_waiting else R.string.mic_acting
                    Entry.Status.Done -> R.string.task_done
                    Entry.Status.Stopped -> R.string.task_stopped
                    Entry.Status.Unfinished -> R.string.task_unfinished
                }
                Text(stringResource(label), color = palette.ink, style = Type.strong)
            }
            task.steps.forEachIndexed { i, step ->
                val now = running && i == task.steps.lastIndex
                val done = !running && task.status == Entry.Status.Done || i < task.steps.lastIndex
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(22.dp).clip(CircleShape).background(when {
                            now -> palette.blue
                            done -> palette.go.copy(alpha = 0.16f)
                            else -> palette.line
                        }),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (done) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(13.dp), tint = palette.go)
                        else Text("${i + 1}", color = if (now) palette.onBlue else palette.soft, style = Type.small)
                    }
                    Text(step, color = if (now) palette.ink else palette.soft, style = if (now) Type.strong else Type.small)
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
fun Answers(card: Card, onAnswer: (Boolean) -> Unit, onPick: (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (card.yesNo) YesNo(onAnswer)
    if (card.formAnswer && card.options.size == 2) {
        QuickChoices(card.options, onPick)
    } else for (option in card.options) Choice(option) { onPick(option) }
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
internal fun QuickChoices(options: List<String>, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in options) Choice(option, Modifier.weight(1f).fillMaxHeight(), compact = true) { onPick(option) }
    }
}

@Composable
private fun Choice(text: String, modifier: Modifier = Modifier, compact: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = Round, color = palette.paper, border = BorderStroke(1.dp, palette.soft.copy(alpha = 0.6f)), modifier = modifier.semantics { role = Role.Button }) {
        if (compact) {
            Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                Text(text, color = palette.ink, style = Type.strong, textAlign = TextAlign.Center)
            }
        } else Text(text, Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 14.dp), color = palette.ink, style = Type.strong)
    }
}

@Composable
fun Photo(photo: Uri, height: Int) {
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
