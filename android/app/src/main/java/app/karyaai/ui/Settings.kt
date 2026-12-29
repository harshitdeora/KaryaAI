package app.karyaai.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.KaryaApp
import app.karyaai.PausedFor
import app.karyaai.R
import app.karyaai.Route
import app.karyaai.net.laptopLink
import app.karyaai.localized
import app.karyaai.screen.KaryaService
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume

@Composable
fun Settings(app: KaryaApp, go: (Route) -> Unit) {
    val mic by app.prefs.floatingMic.collectAsStateWithLifecycle()
    val aloud by app.prefs.speakAll.collectAsStateWithLifecycle()
    val keepListening by app.prefs.keepListening.collectAsStateWithLifecycle()
    val man by app.prefs.man.collectAsStateWithLifecycle()
    var sample by remember { mutableStateOf<Job?>(null) }
    val onlyInUse by app.prefs.onlyInUse.collectAsStateWithLifecycle()
    val payPause by app.prefs.payPause.collectAsStateWithLifecycle()
    val service by KaryaService.running.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var forgotten by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val chats by app.assistant.chats.list.collectAsStateWithLifecycle()
    var server by remember { mutableStateOf(app.prefs.server) }
    var token by remember { mutableStateOf(app.prefs.token) }
    var link by remember { mutableIntStateOf(R.string.link_hint) }
    val context = LocalContext.current
    val picture = remember { File(context.cacheDir, "page/code.jpg") }
    val uri = remember { FileProvider.getUriForFile(context, "${context.packageName}.files", picture.also { it.parentFile?.mkdirs() }) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) scope.launch {
            link = R.string.link_trying
            val found = laptopLink(codeIn(context, uri, picture))
            if (found == null) {
                link = R.string.link_wrong
                return@launch
            }
            server = found.server
            token = found.token
            app.prefs.server = found.server
            app.prefs.token = found.token
            // A new address can take a few seconds to be known everywhere.
            var tries = 0
            while (!app.api.answers() && ++tries < 6) delay(2000)
            link = if (tries < 6) R.string.link_done else R.string.link_failed
        }
    }
    Column(Modifier.fillMaxSize().background(palette.paper).systemBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.settings)) { go(Route.Home) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Heading(R.string.settings_language, first = true)
            LanguageChoice(app)
            Heading(R.string.settings_voice)
            VoiceChoice(man) { chosen ->
                app.prefs.setMan(chosen)
                sample?.cancel()
                // Let them hear it at once.
                val language = app.prefs.language.value
                sample = scope.launch { app.speaker.say(app.localized(language).getString(R.string.home_title), language.speech) }
            }
            Heading(R.string.settings_talking)
            Group {
                Toggle(R.string.settings_aloud, R.string.settings_aloud_hint, aloud, app.prefs::setSpeakAll)
                Rule(Modifier.padding(horizontal = 18.dp))
                Toggle(R.string.settings_listen, R.string.settings_listen_hint, keepListening, app.prefs::setKeepListening)
                Rule(Modifier.padding(horizontal = 18.dp))
                Toggle(R.string.settings_mic, R.string.settings_mic_hint, mic, app.prefs::setFloatingMic)
            }
            Heading(R.string.access_title)
            Group {
                Toggle(R.string.settings_in_use, R.string.settings_in_use_hint, onlyInUse, app.prefs::setOnlyInUse)
                Rule(Modifier.padding(horizontal = 18.dp))
                Toggle(R.string.settings_pay, R.string.settings_pay_hint, payPause, app.prefs::setPayPause)
                service?.let {
                    Rule(Modifier.padding(horizontal = 18.dp))
                    Line(stringResource(R.string.settings_pay_now)) { it.switchOff(PausedFor.Payment) }
                }
            }
            Heading(R.string.settings_data)
            Group {
                Line(stringResource(R.string.settings_permissions)) { go(Route.Setup) }
                Rule(Modifier.padding(horizontal = 18.dp))
                if (clearing) {
                    Box(Modifier.padding(8.dp)) {
                        AskDelete(R.string.chats_delete_ask) { yes ->
                            clearing = false
                            if (yes) app.assistant.deleteChats()
                        }
                    }
                } else {
                    Line(stringResource(if (chats.isEmpty()) R.string.chats_none_left else R.string.chats_delete)) { clearing = chats.isNotEmpty() }
                }
                Rule(Modifier.padding(horizontal = 18.dp))
                Line(stringResource(if (forgotten) R.string.settings_forgotten else R.string.settings_forget)) {
                    scope.launch { app.photos.forget() }
                    forgotten = true
                }
            }
            Privacy(Modifier.padding(top = 12.dp))
            if (!app.prefs.connected) {
                Text(stringResource(R.string.settings_advanced), Modifier.padding(start = 4.dp, top = 28.dp, bottom = 8.dp), color = palette.soft, style = Type.small)
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Group {
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = link != R.string.link_trying, role = Role.Button) {
                                try {
                                    camera.launch(uri)
                                } catch (e: ActivityNotFoundException) {
                                    link = R.string.link_failed
                                }
                            }.semantics { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Labels(stringResource(R.string.link_title), stringResource(link))
                            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(22.dp), tint = palette.soft)
                        }
                    }
                    OutlinedTextField(
                        server, { server = it; app.prefs.server = it }, Modifier.fillMaxWidth(), textStyle = Type.body, singleLine = true, shape = Round,
                        label = { Text(stringResource(R.string.settings_server), style = Type.small) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    OutlinedTextField(
                        token, { token = it; app.prefs.token = it }, Modifier.fillMaxWidth(), textStyle = Type.body, singleLine = true, shape = Round,
                        label = { Text(stringResource(R.string.settings_token), style = Type.small) },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }
        }
    }
}

@Composable
private fun Heading(text: Int, first: Boolean = false) =
    Text(stringResource(text), Modifier.padding(start = 4.dp, top = if (first) 0.dp else 24.dp, bottom = 8.dp).semantics { heading() }, color = palette.blueText, style = Type.small)

@Composable
fun Toggle(title: Int, hint: Int, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Labels(stringResource(title), stringResource(hint))
        Switch(on, null)
    }
}

/** The words of the first square code in a picture, or an empty text. The picture is read on this phone and deleted. */
private suspend fun codeIn(context: Context, uri: Uri, picture: File): String = try {
    val image = withContext(Dispatchers.IO) { InputImage.fromFilePath(context, uri) }
    val scanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
    suspendCancellableCoroutine { found ->
        scanner.process(image)
            .addOnSuccessListener { codes -> found.resume(codes.firstNotNullOfOrNull { it.rawValue }.orEmpty()) }
            .addOnFailureListener { found.resume("") }
            .addOnCompleteListener { scanner.close() }
    }
} catch (e: IOException) {
    ""
} finally {
    picture.delete()
}

@Composable
private fun Line(text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = palette.ink, style = Type.strong)
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(22.dp), tint = palette.soft)
    }
}
