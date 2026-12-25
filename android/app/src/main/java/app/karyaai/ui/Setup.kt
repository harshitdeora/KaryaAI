package app.karyaai.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.AppLanguage
import app.karyaai.KaryaApp
import app.karyaai.R
import app.karyaai.phone.PhoneActions
import app.karyaai.phone.PhotoFinder
import app.karyaai.screen.KaryaService

/** First run: language, then permissions. Later it is only the permissions page. */
@Composable
fun Setup(app: KaryaApp, onDone: () -> Unit) {
    var choosingLanguage by rememberSaveable { mutableStateOf(!app.prefs.welcomed) }
    Column(
        Modifier.fillMaxSize().background(palette.paper).systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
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
    Text(stringResource(R.string.setup_language), Modifier.padding(top = 24.dp).semantics { heading() }, color = palette.ink, style = Type.title)
    Text(stringResource(R.string.setup_language_hint), Modifier.padding(top = 12.dp, bottom = 28.dp), color = palette.soft, style = Type.body)
    LanguageChoice(app)
    Spacer(Modifier.height(28.dp))
    BigButton(R.string.next, onNext, Modifier.fillMaxWidth())
}

@Composable
fun LanguageChoice(app: KaryaApp) {
    val chosen by app.prefs.language.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (language in AppLanguage.entries) {
            val on = language == chosen
            Surface(
                onClick = { app.prefs.setLanguage(language) },
                modifier = Modifier.semantics { role = Role.RadioButton; selected = on },
                shape = Round, color = palette.surface,
                border = BorderStroke(if (on) 3.dp else 1.dp, if (on) palette.blueText else palette.line),
            ) {
                Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(language.label, Modifier.weight(1f), color = palette.ink, style = Type.strong)
                    if (on) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(28.dp), tint = palette.blueText)
                }
            }
        }
    }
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
    val hasSize = remember(look) { actions.canChangeSettings }
    val hasPhotos = remember(look) { app.photos.allowed }

    fun appInfo() = context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")))
    val asker = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        look++
        // Android stops asking after two refusals. Then only its settings page can change it.
        if (answers.isNotEmpty() && answers.values.none { it }) appInfo()
    }

    Text(stringResource(R.string.setup_title), Modifier.padding(bottom = 20.dp).semantics { heading() }, color = palette.ink, style = Type.heading)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Permission(R.string.mic_title, R.string.mic_why, hasMic, optional = false) { asker.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        Permission(R.string.access_title, R.string.access_why, hasAccess, optional = true, steps = R.string.access_steps) {
            // Android lets only system apps open our own switch, so say where it is, on top of the page that opens.
            Toast.makeText(context, R.string.access_toast, Toast.LENGTH_LONG).show()
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        // Android 13 and later grey out this switch for apps installed outside a store.
        if (!hasAccess && Build.VERSION.SDK_INT >= 33) {
            Column(Modifier.padding(horizontal = 18.dp)) {
                Text(stringResource(R.string.access_help), color = palette.soft, style = Type.small)
                BigButton(R.string.access_help_button, ::appInfo, Modifier.padding(top = 10.dp).fillMaxWidth(), filled = false)
            }
        }
        Permission(R.string.size_title, R.string.size_why, hasSize, optional = true) { actions.askToChangeSettings() }
        Permission(R.string.photos_title, R.string.photos_why, hasPhotos, optional = true) { asker.launch(PhotoFinder.permissions) }
    }
    Text(stringResource(R.string.privacy_title), Modifier.padding(top = 28.dp), color = palette.ink, style = Type.strong)
    Text(stringResource(R.string.privacy_body), Modifier.padding(top = 4.dp, bottom = 28.dp), color = palette.soft, style = Type.body)
    BigButton(if (hasMic) R.string.setup_done else R.string.setup_later, onDone, Modifier.fillMaxWidth(), enabled = hasMic)
}

@Composable
private fun Permission(@StringRes title: Int, @StringRes why: Int, on: Boolean, optional: Boolean, @StringRes steps: Int? = null, onTurnOn: () -> Unit) {
    Surface(shape = Round, color = palette.surface) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(title), Modifier.weight(1f), color = palette.ink, style = Type.strong)
                if (on) Tag(stringResource(R.string.is_on), palette.go) else if (optional) Text(stringResource(R.string.optional), color = palette.soft, style = Type.small)
            }
            Text(stringResource(why), Modifier.padding(top = 4.dp), color = palette.soft, style = Type.small)
            if (!on && steps != null) Text(stringResource(steps), Modifier.padding(top = 10.dp), color = palette.ink, style = Type.small)
            if (!on) BigButton(R.string.turn_on, onTurnOn, Modifier.padding(top = 14.dp).fillMaxWidth())
        }
    }
}
