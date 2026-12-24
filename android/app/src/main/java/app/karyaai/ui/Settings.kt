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
import app.karyaai.R
import app.karyaai.Route

@Composable
fun Settings(app: KaryaApp, go: (Route) -> Unit) {
    val mic by app.prefs.floatingMic.collectAsStateWithLifecycle()
    var forgotten by remember { mutableStateOf(false) }
    var server by remember { mutableStateOf(app.prefs.server) }
    var token by remember { mutableStateOf(app.prefs.token) }
    Column(Modifier.fillMaxSize().background(palette.paper).systemBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.settings)) { go(Route.Home) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp)) {
            Text(stringResource(R.string.settings_language), Modifier.padding(bottom = 10.dp), color = palette.soft, style = Type.small)
            LanguageChoice(app)
            Row(
                Modifier.padding(top = 16.dp).fillMaxWidth().toggleable(mic, role = Role.Switch, onValueChange = app.prefs::setFloatingMic).padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Labels(stringResource(R.string.settings_mic), stringResource(R.string.settings_mic_hint))
                Switch(mic, null)
            }
            Rule()
            Line(stringResource(R.string.settings_permissions)) { go(Route.Setup) }
            Rule()
            Line(stringResource(if (forgotten) R.string.settings_forgotten else R.string.settings_forget)) {
                app.photos.forget()
                forgotten = true
            }
            Text(stringResource(R.string.settings_advanced), Modifier.padding(top = 32.dp, bottom = 10.dp), color = palette.soft, style = Type.small)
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
private fun Line(text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = palette.ink, style = Type.strong)
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(22.dp), tint = palette.soft)
    }
}
