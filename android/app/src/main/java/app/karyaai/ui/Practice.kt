package app.karyaai.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.karyaai.KaryaApp
import app.karyaai.R

/** The steps of both lessons. Nothing here touches a real payment, and the only PIN it accepts is 1234. */
enum class Lesson(@StringRes val say: Int) {
    Choose(R.string.practice_start_title),
    Amount(R.string.practice_1),
    AmountWrong(R.string.practice_1_wrong),
    CheckName(R.string.practice_2),
    Pin(R.string.practice_3),
    PinWrong(R.string.practice_3_wrong),
    Paid(R.string.practice_done),
    Trap(R.string.trap_1),
    TrapWrong(R.string.trap_wrong),
    TrapRight(R.string.trap_right),
    ;

    /** What happens after the user types this and presses Next. */
    fun typed(text: String): Lesson = when (this) {
        Amount, AmountWrong -> if (text.toIntOrNull() == 120) CheckName else AmountWrong
        Pin, PinWrong -> if (text == "1234") Paid else PinWrong
        else -> this
    }
}

@Composable
fun Practice(app: KaryaApp, onBack: () -> Unit) {
    var step by rememberSaveable { mutableStateOf(Lesson.Choose) }
    var typed by rememberSaveable { mutableStateOf("") }
    val back = { if (step == Lesson.Choose) onBack() else step = Lesson.Choose }
    BackHandler(onBack = back)

    val line = stringResource(step.say)
    LaunchedEffect(line) {
        typed = ""
        app.speaker.say(line, app.prefs.language.value.speech)
    }

    Column(Modifier.fillMaxSize().background(palette.paper).systemBarsPadding()) {
        TopBar(stringResource(R.string.practice_title), back)
        // Always visible, so nobody mistakes this for a real payment.
        Text(
            stringResource(R.string.practice_banner),
            Modifier.fillMaxWidth().background(palette.marker).padding(horizontal = 24.dp, vertical = 10.dp),
            color = palette.onMarker, style = Type.strong,
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(line, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.ink, style = Type.reply)
            when (step) {
                Lesson.Choose -> {
                    BigButton(R.string.practice_pay, { step = Lesson.Amount }, Modifier.fillMaxWidth())
                    BigButton(R.string.practice_trap, { step = Lesson.Trap }, Modifier.fillMaxWidth(), filled = false)
                }
                Lesson.Amount, Lesson.AmountWrong -> {
                    Shop()
                    Entry(R.string.amount, if (typed.isEmpty()) "₹" else "₹$typed")
                    Keys(typed, max = 5, { typed = it }) {
                        step = step.typed(typed)
                        typed = ""
                    }
                }
                Lesson.CheckName -> {
                    Shop()
                    Entry(R.string.amount, "₹120")
                    BigButton(R.string.practice_2_button, { step = Lesson.Pin }, Modifier.fillMaxWidth())
                }
                Lesson.Pin, Lesson.PinWrong -> {
                    Entry(R.string.practice_pin, typed.padEnd(4, '–').toList().joinToString(" "))
                    Keys(typed, max = 4, { typed = it }) {
                        step = step.typed(typed)
                        typed = ""
                    }
                }
                Lesson.Trap -> {
                    Column(Modifier.fillMaxWidth().clip(Round).background(palette.surface).padding(20.dp)) {
                        Text(stringResource(R.string.trap_from), color = palette.ink, style = Type.strong)
                        Text(stringResource(R.string.trap_request), color = palette.ink, style = Type.heading)
                    }
                    BigButton(R.string.trap_enter, { step = Lesson.TrapWrong }, Modifier.fillMaxWidth(), filled = false)
                    BigButton(R.string.trap_decline, { step = Lesson.TrapRight }, Modifier.fillMaxWidth(), filled = false)
                }
                Lesson.TrapWrong -> BigButton(R.string.again, { step = Lesson.Trap }, Modifier.fillMaxWidth())
                Lesson.Paid, Lesson.TrapRight -> {
                    BigButton(R.string.finish, { step = Lesson.Choose }, Modifier.fillMaxWidth(), color = palette.go, icon = R.drawable.ic_check)
                    BigButton(R.string.again, { step = if (step == Lesson.Paid) Lesson.Amount else Lesson.Trap }, Modifier.fillMaxWidth(), filled = false)
                }
            }
        }
    }
}

@Composable
private fun Shop() {
    Text(stringResource(R.string.practice_shop), Modifier.fillMaxWidth().clip(Round).background(palette.surface).padding(20.dp), color = palette.ink, style = Type.strong)
}

@Composable
private fun Entry(@StringRes label: Int, value: String) {
    Column {
        Text(stringResource(label), color = palette.soft, style = Type.small)
        Text(value, color = palette.ink, style = Type.title)
    }
}

@Composable
private fun Keys(typed: String, max: Int, onType: (String) -> Unit, onEnter: () -> Unit) {
    fun add(digit: String) {
        if (typed.length < max) onType(typed + digit)
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in listOf("123", "456", "789")) KeyRow { row.forEach { d -> Key(Modifier.weight(1f), onClick = { add("$d") }) { Digit("$d") } } }
        KeyRow {
            Key(Modifier.weight(1f), onClick = { onType(typed.dropLast(1)) }) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.delete_digit), tint = palette.ink)
            }
            Key(Modifier.weight(1f), onClick = { add("0") }) { Digit("0") }
            Key(Modifier.weight(1f), main = true, onClick = { if (typed.isNotEmpty()) onEnter() }) {
                Text(stringResource(R.string.enter), color = palette.onBlue, style = Type.strong)
            }
        }
    }
}

@Composable
private fun KeyRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)

@Composable
private fun Key(modifier: Modifier, main: Boolean = false, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier.heightIn(min = 60.dp).clip(Round).background(if (main) palette.blue else palette.surface)
            .border(1.dp, if (main) palette.blue else palette.line, Round).clickable(role = Role.Button, onClick = onClick).padding(8.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun Digit(text: String) = Text(text, color = palette.ink, style = Type.heading, textAlign = TextAlign.Center)
