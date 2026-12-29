package app.karyaai.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.Assistant
import app.karyaai.ChatInfo
import app.karyaai.R

/** The menu on the side: a new chat, the earlier ones, and the settings. [close] puts it away and then does what it is given. */
@Composable
fun ChatMenu(assistant: Assistant, onSettings: () -> Unit, close: (() -> Unit) -> Unit) {
    val chats by assistant.chats.list.collectAsStateWithLifecycle()
    val open by assistant.chat.now.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var asking by remember { mutableStateOf<String?>(null) }
    val found = remember(chats, search) { chats.filter { it.title.contains(search.trim(), ignoreCase = true) } }
    Surface(Modifier.fillMaxHeight().width(320.dp), shape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp), color = palette.paper) {
        Column(Modifier.systemBarsPadding().imePadding().padding(horizontal = 12.dp)) {
            Row(Modifier.padding(start = 8.dp, top = 14.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Mark()
                Text(stringResource(R.string.app_name), color = palette.ink, style = Type.heading)
            }
            Entry(R.drawable.ic_new_chat, R.string.new_chat) { close(assistant::newChat) }
            if (chats.size > 5 || search.isNotEmpty()) Search(search) { search = it }
            LazyColumn(Modifier.weight(1f).padding(top = 8.dp)) {
                if (found.isEmpty()) item {
                    Text(stringResource(if (chats.isEmpty()) R.string.chats_none else R.string.chats_not_found), Modifier.padding(12.dp), color = palette.soft, style = Type.small)
                }
                for ((day, those) in found.groupBy { day(it.at) }) {
                    item(day) { Text(stringResource(day), Modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp).semantics { heading() }, color = palette.soft, style = Type.small) }
                    items(those, key = { it.id }) { chat ->
                        if (asking == chat.id) {
                            AskDelete(R.string.chat_delete_ask) { yes ->
                                asking = null
                                if (yes) assistant.delete(chat)
                            }
                        } else Saved(chat, chat.id == open.id, onOpen = { close { assistant.open(chat) } }, onDelete = { asking = chat.id })
                    }
                }
            }
            Rule(Modifier.padding(vertical = 6.dp))
            Entry(R.drawable.ic_settings, R.string.settings) { close(onSettings) }
            Box(Modifier.size(8.dp))
        }
    }
}

/** The heading that a chat belongs under. */
private fun day(at: Long): Int = when {
    DateUtils.isToday(at) -> R.string.day_today
    DateUtils.isToday(at + DateUtils.DAY_IN_MILLIS) -> R.string.day_yesterday
    else -> R.string.day_earlier
}

@Composable
private fun Entry(icon: Int, name: Int, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(Round).clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(painterResource(icon), null, Modifier.size(24.dp), tint = palette.blueText)
    Text(stringResource(name), color = palette.ink, style = Type.strong)
}

@Composable
private fun Saved(chat: ChatInfo, open: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(Round).background(if (open) palette.blueTint else palette.paper)
        .semantics { selected = open }.clickable(role = Role.Button, onClick = onOpen).padding(start = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(chat.title, Modifier.weight(1f), color = palette.ink, style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    IconTap(R.drawable.ic_trash, R.string.chat_delete, onDelete, tint = palette.soft, iconSize = 20.dp)
}

/** Asked right where it was tapped. There is no way back after it. */
@Composable
fun AskDelete(question: Int, onAnswer: (Boolean) -> Unit) = Column(Modifier.fillMaxWidth().clip(Round).background(palette.dangerPaper).padding(12.dp)) {
    Text(stringResource(question), color = palette.ink, style = Type.strong)
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton(stringResource(R.string.no), { onAnswer(false) }, Modifier.weight(1f))
        SmallButton(stringResource(R.string.yes), { onAnswer(true) }, Modifier.weight(1f), color = palette.danger)
    }
}

@Composable
private fun Search(text: String, onText: (String) -> Unit) = Row(
    Modifier.padding(top = 6.dp).fillMaxWidth().clip(Pill).background(palette.surface).heightIn(min = 48.dp).padding(start = 14.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp), tint = palette.soft)
    BasicTextField(
        text, onText, Modifier.weight(1f), textStyle = Type.body.copy(color = palette.ink), singleLine = true, cursorBrush = SolidColor(palette.blueText),
        decorationBox = { box ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) Text(stringResource(R.string.chats_search), color = palette.soft, style = Type.body, maxLines = 1)
                box()
            }
        },
    )
    if (text.isNotEmpty()) IconTap(R.drawable.ic_close, R.string.page_clear, { onText("") }, tint = palette.soft, iconSize = 18.dp)
}
