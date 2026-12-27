package app.karyaai.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.AppLanguage
import app.karyaai.KaryaApp
import app.karyaai.R
import app.karyaai.localized
import app.karyaai.phone.PhoneActions
import app.karyaai.phone.PhotoFinder
import app.karyaai.screen.Access
import app.karyaai.screen.KaryaService

/** First run: language, then permissions. Later it is only the permissions page. */
@Composable
fun Setup(app: KaryaApp, onDone: () -> Unit) {
    var choosingLanguage by rememberSaveable { mutableStateOf(!app.prefs.welcomed) }
    Column(
        Modifier.fillMaxSize().background(palette.paper).systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
    ) {
        if (choosingLanguage) {
            Languages(app) { choosingLanguage = false }
        } else {
            Permissions(app) {
                app.prefs.welcomed = true
                onDone()
            }
        }
    }
}

@Composable
private fun Languages(app: KaryaApp, onNext: () -> Unit) {
    Buddy(Mood.Happy, Modifier.padding(top = 32.dp).size(104.dp))
    Text(stringResource(R.string.setup_language), Modifier.padding(top = 12.dp).semantics { heading() }, color = palette.ink, style = Type.title)
    Text(stringResource(R.string.setup_language_hint), Modifier.padding(top = 4.dp, bottom = 24.dp), color = palette.soft, style = Type.body)
    LanguageChoice(app)
    Spacer(Modifier.height(28.dp))
    BigButton(R.string.next, onNext, Modifier.fillMaxWidth())
}

@Composable
fun LanguageChoice(app: KaryaApp) {
    val chosen by app.prefs.language.collectAsStateWithLifecycle()
    Group {
        for (language in AppLanguage.entries) {
            if (language.ordinal > 0) Rule(Modifier.padding(horizontal = 18.dp))
            Choice(language.label, language == chosen) { app.prefs.setLanguage(language) }
        }
    }
}

@Composable
fun VoiceChoice(man: Boolean, onChoose: (Boolean) -> Unit) = Group {
    Choice(stringResource(R.string.voice_woman), !man) { onChoose(false) }
    Rule(Modifier.padding(horizontal = 18.dp))
    Choice(stringResource(R.string.voice_man), man) { onChoose(true) }
}

@Composable
private fun Choice(label: String, on: Boolean, onChoose: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = onChoose).heightIn(min = 56.dp).padding(horizontal = 18.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), color = palette.ink, style = if (on) Type.strong else Type.body)
    if (on) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(24.dp), tint = palette.blueText)
}

@Composable
private fun Permissions(app: KaryaApp, onDone: () -> Unit) {
    val context = LocalContext.current
    val actions = remember { PhoneActions(app, app.prefs) }
    // Permissions change in Android's own screens, so look again each time we come back.
    var look by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        look++
        onPauseOrDispose { }
    }
    val hasMic = remember(look) { app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val hasAccess = remember(look) { KaryaService.isEnabled(app) }
    val hasNotices = remember(look) { app.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
    val hasSize = remember(look) { actions.canChangeSettings }
    val hasPhotos = remember(look) { app.photos.allowed && !app.photos.onlySome }

    fun appInfo() = openAppInfo(context)
    val asker = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        look++
        // Android stops asking after two refusals. Then only its settings page can change it.
        if (answers.isNotEmpty() && answers.values.none { it }) appInfo()
    }

    Text(stringResource(R.string.setup_title), Modifier.padding(top = 12.dp, bottom = 20.dp).semantics { heading() }, color = palette.ink, style = Type.title)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Permission(R.string.mic_title, R.string.mic_why, hasMic) { asker.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        Permission(R.string.access_title, R.string.access_why, hasAccess, steps = if (remember { Access.opensList(app) }) R.string.access_steps_here else R.string.access_steps) {
            openAccessSettings(context)
        }
        Text(stringResource(R.string.access_shortcut), Modifier.padding(horizontal = 18.dp), color = palette.soft, style = Type.small)
        // Android 13 and later grey out this switch for apps installed outside a store.
        if (!hasAccess && Build.VERSION.SDK_INT >= 33) {
            Column(Modifier.padding(horizontal = 18.dp)) {
                Text(stringResource(R.string.access_help), color = palette.soft, style = Type.small)
                BigButton(R.string.access_help_button, ::appInfo, Modifier.padding(top = 10.dp).fillMaxWidth(), filled = false)
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            Permission(R.string.notice_title, R.string.notice_why_care, hasNotices) { asker.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
        }
        Permission(R.string.size_title, R.string.size_why, hasSize) { actions.askToChangeSettings() }
        val ready by app.photos.ready.collectAsStateWithLifecycle()
        val progress = ready?.let { stringResource(R.string.photos_preparing, it.done, it.total) }
        Permission(R.string.photos_title, R.string.photos_why, hasPhotos, progress = progress) { asker.launch(PhotoFinder.permissions) }
    }
    Text(stringResource(R.string.privacy_title), Modifier.padding(top = 28.dp), color = palette.ink, style = Type.strong)
    Text(stringResource(R.string.privacy_body), Modifier.padding(top = 4.dp, bottom = 28.dp), color = palette.soft, style = Type.body)
    BigButton(if (hasMic) R.string.setup_done else R.string.setup_later, onDone, Modifier.fillMaxWidth(), filled = hasMic)
}

/** Where Android's three dots allow the settings that it keeps from apps installed outside a store. */
fun openAppInfo(context: Context) = context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))

/** Android's page to turn on screen access, with a hint on top of what to tap there. */
fun openAccessSettings(context: Context, stuck: Boolean = KaryaService.isEnabled(context)) {
    Access.tried.value = true
    val there = Access.open(context)
    val hint = when {
        stuck -> context.localized((context.applicationContext as KaryaApp).prefs.language.value).getString(R.string.access_stuck)
        there -> context.getString(R.string.access_toast_here)
        else -> context.getString(R.string.access_toast)
    }
    Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
}

@Composable
private fun Permission(@StringRes title: Int, @StringRes why: Int, on: Boolean, @StringRes steps: Int? = null, progress: String? = null, onTurnOn: () -> Unit) {
    Group {
        Column(Modifier.padding(18.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(title), Modifier.weight(1f), color = palette.ink, style = Type.strong)
                if (on) Tag(stringResource(R.string.is_on), palette.go) else SmallButton(stringResource(R.string.turn_on), onTurnOn)
            }
            Text(stringResource(why), Modifier.padding(top = 4.dp), color = palette.soft, style = Type.small)
            if (progress != null) Text(progress, Modifier.padding(top = 10.dp), color = palette.ink, style = Type.small)
            if (!on && steps != null) Text(stringResource(steps), Modifier.padding(top = 10.dp), color = palette.ink, style = Type.small)
        }
    }
}
