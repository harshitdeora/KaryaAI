package app.karyaai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.KaryaApp
import app.karyaai.PausedFor
import app.karyaai.R
import app.karyaai.Route
import app.karyaai.screen.KaryaService
import kotlinx.coroutines.launch

@Composable
fun Settings(app: KaryaApp, go: (Route) -> Unit) {
    val mic by app.prefs.floatingMic.collectAsStateWithLifecycle()
    val aloud by app.prefs.speakAll.collectAsStateWithLifecycle()
    val onlyInUse by app.prefs.onlyInUse.collectAsStateWithLifecycle()
    val payPause by app.prefs.payPause.collectAsStateWithLifecycle()
    val service by KaryaService.running.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var forgotten by remember { mutableStateOf(false) }
    var server by remember { mutableStateOf(app.prefs.server) }
    var token by remember { mutableStateOf(app.prefs.token) }
    Column(Modifier.fillMaxSize().background(palette.paper).systemBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.settings)) { go(Route.Home) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.settings_language), Modifier.padding(start = 4.dp, bottom = 8.dp), color = palette.soft, style = Type.small)
            LanguageChoice(app)
            Group(Modifier.padding(top = 20.dp)) {
                Toggle(R.string.settings_aloud, R.string.settings_aloud_hint, aloud, app.prefs::setSpeakAll)
                Rule(Modifier.padding(horizontal = 18.dp))
                Toggle(R.string.settings_mic, R.string.settings_mic_hint, mic, app.prefs::setFloatingMic)
            }
            Group(Modifier.padding(top = 20.dp)) {
                Toggle(R.string.settings_in_use, R.string.settings_in_use_hint, onlyInUse, app.prefs::setOnlyInUse)
                Rule(Modifier.padding(horizontal = 18.dp))
                Toggle(R.string.settings_pay, R.string.settings_pay_hint, payPause, app.prefs::setPayPause)
                service?.let {
                    Rule(Modifier.padding(horizontal = 18.dp))
                    Line(stringResource(R.string.settings_pay_now)) { it.switchOff(PausedFor.Payment) }
                }
            }
            Group(Modifier.padding(top = 20.dp)) {
                Line(stringResource(R.string.care_title)) { go(Route.Care) }
                Rule(Modifier.padding(horizontal = 18.dp))
                Line(stringResource(R.string.settings_permissions)) { go(Route.Setup) }
                Rule(Modifier.padding(horizontal = 18.dp))
                Line(stringResource(if (forgotten) R.string.settings_forgotten else R.string.settings_forget)) {
                    scope.launch { app.photos.forget() }
                    forgotten = true
                }
            }
            Text(stringResource(R.string.settings_advanced), Modifier.padding(start = 4.dp, top = 28.dp, bottom = 8.dp), color = palette.soft, style = Type.small)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
