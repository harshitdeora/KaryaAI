package app.karyaai.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.KaryaApp
import app.karyaai.R
import app.karyaai.care.FocusService
import app.karyaai.care.InstalledApp
import app.karyaai.care.MINUTE
import app.karyaai.care.Use
import app.karyaai.care.length
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Everything KaryaAI looks after, on one page. It can all be asked for by voice too. */
@Composable
fun CarePage(app: KaryaApp, onBack: () -> Unit) {
    val care = app.care
    val plan by care.plan.collectAsStateWithLifecycle()
    val day by care.day.collectAsStateWithLifecycle()
    val until by care.focusUntil.collectAsStateWithLifecycle()
    var choosing by rememberSaveable { mutableStateOf(false) }
    // Both can change in Android's own settings, so look again each time we come back.
    var look by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        look++
        care.refresh()
        onPauseOrDispose { }
    }
    val watching = remember(look) { care.usage.allowed }
    val canNotify = remember(look) { care.canNotify }
    val use by produceState<Use?>(null, look) { value = withContext(Dispatchers.Default) { care.usage.today() } }
    val context = LocalContext.current

    fun noticeSettings() = context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName))
    // Android stops asking after two refusals. Then only its settings page can change it.
    val asker = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        look++
        if (!yes) noticeSettings()
    }

    if (choosing) {
        AppChoice(app, use, onBack = { choosing = false }) {
            care.setLimit(it, 30)
            choosing = false
        }
        return
    }
    Column(Modifier.fillMaxSize().background(palette.paper).systemBarsPadding()) {
        TopBar(stringResource(R.string.care_title), onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Buddy(if (until > 0) Mood.Calm else Mood.Happy, Modifier.size(84.dp))
                use?.let { Today(app, it) }
            }
            if (!canNotify) Missing(R.string.care_notices, R.string.care_notices_why) {
                if (Build.VERSION.SDK_INT >= 33) asker.launch(Manifest.permission.POST_NOTIFICATIONS) else noticeSettings()
            }
            if (!watching) Missing(R.string.care_usage, R.string.care_usage_why, restricted = true) { care.usage.askForAccess() }

            Group {
                Focus(until, onStart = { FocusService.start(app, it) }, onStop = { FocusService.stop(app) })
                if (day.focused > 0) Text(
                    stringResource(R.string.care_focused, context.length(day.focused)), Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp), color = palette.soft, style = Type.small,
                )
            }
            Group {
                Toggle(R.string.care_water, R.string.care_water_hint, plan.water) { on -> care.change { it.copy(water = on) } }
                if (plan.water) Stepper(stringResource(R.string.care_every, context.length(plan.waterEvery)), plan.waterEvery, WATER) { every -> care.change { it.copy(waterEvery = every) } }
                Row(Modifier.padding(start = 18.dp, end = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.care_glasses, day.glasses), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        color = palette.ink, style = Type.body,
                    )
                    SmallButton(stringResource(R.string.care_drank), care::drank)
                }
            }
            Group {
                Toggle(R.string.care_break, R.string.care_break_hint, plan.breaks) { on -> care.change { it.copy(breaks = on) } }
                if (plan.breaks) Stepper(stringResource(R.string.care_after, context.length(plan.breakAfter)), plan.breakAfter, BREAKS) { after -> care.change { it.copy(breakAfter = after) } }
                Rule(Modifier.padding(horizontal = 18.dp))
                Toggle(R.string.care_sleep, R.string.care_sleep_hint, plan.sleep) { on -> care.change { it.copy(sleep = on) } }
                if (plan.sleep) Stepper("%02d:%02d".format(plan.bedtime / 60, plan.bedtime % 60), plan.bedtime, BEDTIMES) { at -> care.change { it.copy(bedtime = at) } }
            }
            Group(Modifier.padding(bottom = 20.dp)) {
                Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) { Labels(stringResource(R.string.care_limits), stringResource(R.string.care_limits_hint)) }
                for (limit in plan.limits) {
                    val it = InstalledApp(limit.packageName, limit.label)
                    Rule(Modifier.padding(horizontal = 18.dp))
                    Row(Modifier.padding(start = 18.dp, end = 6.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(it.packageName)
                        Labels(it.label, use?.let { u -> stringResource(R.string.care_limit_used, context.length(u.minutes(it.packageName)), context.length(limit.minutes)) })
                        IconTap(R.drawable.ic_close, R.string.remove, { care.setLimit(it, 0) }, tint = palette.soft, iconSize = 20.dp)
                    }
                    Stepper(context.length(limit.minutes), limit.minutes, LIMITS) { minutes -> care.setLimit(it, minutes) }
                }
                SmallButton(stringResource(R.string.care_add), { choosing = true }, Modifier.padding(start = 18.dp, bottom = 14.dp, top = 4.dp))
            }
        }
    }
}

@Composable
private fun Today(app: KaryaApp, use: Use) {
    val context = LocalContext.current
    val most = use.spent.entries.sortedByDescending { it.value }.take(3).filter { it.value >= MINUTE }
    Column {
        Text(stringResource(R.string.care_today, context.length((use.spent.values.sum() / MINUTE).toInt())), color = palette.ink, style = Type.strong)
        for ((name, time) in most) {
            val label = remember(name) { app.care.usage.label(name) }
            Text("$label: ${context.length((time / MINUTE).toInt())}", color = palette.soft, style = Type.small)
        }
    }
}

@Composable
private fun Missing(@StringRes title: Int, @StringRes why: Int, restricted: Boolean = false, onTurnOn: () -> Unit) {
    Group {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Labels(stringResource(title), stringResource(why))
                SmallButton(stringResource(R.string.turn_on), onTurnOn)
            }
            // Newer Android versions grey out this switch too, for apps installed outside a store.
            if (restricted && Build.VERSION.SDK_INT >= 35) Text(stringResource(R.string.access_help), color = palette.soft, style = Type.small)
        }
    }
}

@Composable
private fun Focus(until: Long, onStart: (Int) -> Unit, onStop: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row { Labels(stringResource(R.string.care_focus), stringResource(R.string.care_focus_hint)) }
        if (until > 0) {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(until) {
                while (true) {
                    now = System.currentTimeMillis()
                    delay(1000)
                }
            }
            val left = ((until - now).coerceAtLeast(0) + MINUTE - 1) / MINUTE
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.care_focus_left, context.length(left.toInt())), Modifier.weight(1f), color = palette.ink, style = Type.heading)
                SmallButton(stringResource(R.string.care_focus_stop), onStop)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (minutes in listOf(15, 25, 45)) SmallButton(context.length(minutes), { onStart(minutes) })
            }
        }
    }
}

/** A value between a minus and a plus. [choices] are the steps, in order. */
@Composable
private fun Stepper(text: String, value: Int, choices: List<Int>, onChange: (Int) -> Unit) {
    // It may have been set by voice to something in between.
    val less = choices.lastOrNull { it < value }
    val more = choices.firstOrNull { it > value }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTap(R.drawable.ic_minus, R.string.less, { less?.let(onChange) }, tint = if (less == null) palette.line else palette.blueText)
        Text(text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, color = palette.ink, style = Type.strong, textAlign = TextAlign.Center)
        IconTap(R.drawable.ic_plus, R.string.more, { more?.let(onChange) }, tint = if (more == null) palette.line else palette.blueText)
    }
}

/** Every app that can be opened, the most used today first. */
@Composable
private fun AppChoice(app: KaryaApp, use: Use?, onBack: () -> Unit, onChoose: (InstalledApp) -> Unit) {
    val context = LocalContext.current
    val apps by produceState(emptyList<InstalledApp>(), use) {
        value = withContext(Dispatchers.Default) {
            app.care.usage.apps().sortedWith(compareByDescending<InstalledApp> { use?.minutes(it.packageName) ?: 0 }.thenBy { it.label.lowercase() })
        }
    }
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(palette.paper).systemBarsPadding()) {
        TopBar(stringResource(R.string.care_add), onBack)
        LazyColumn(Modifier.weight(1f)) {
            items(apps, key = { it.packageName }) { choice ->
                val used = use?.minutes(choice.packageName) ?: 0
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onChoose(choice) }.heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(choice.packageName)
                    Text(choice.label, Modifier.weight(1f), color = palette.ink, style = Type.body)
                    if (used > 0) Text(context.length(used), color = palette.soft, style = Type.small)
                }
            }
        }
    }
}

@Composable
private fun AppIcon(packageName: String) {
    val packages = LocalContext.current.packageManager
    val icon by produceState<ImageBitmap?>(null, packageName) {
        value = withContext(Dispatchers.Default) { runCatching { packages.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap() }.getOrNull() }
    }
    Box(Modifier.size(36.dp)) { icon?.let { Image(it, null, Modifier.fillMaxSize()) } }
}

private val WATER = listOf(30, 45, 60, 90, 120, 150, 180, 240)
private val BREAKS = listOf(15, 20, 30, 45, 60, 90, 120)
private val LIMITS = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240)
private val BEDTIMES = (20 * 60..23 * 60 + 30 step 30).toList()
