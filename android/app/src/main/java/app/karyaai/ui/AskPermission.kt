package app.karyaai.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.KaryaApp
import app.karyaai.Need
import app.karyaai.R
import app.karyaai.phone.PhotoFinder

/**
 * Asks for the one permission that the task needs, at the moment it needs it. The task goes on by itself once it is there.
 * Android has a box of its own for the mic and photos. For the others the user has to go to a page, so they first read why.
 */
@Composable
fun AskPermission(app: KaryaApp) {
    val need = app.assistant.need.collectAsStateWithLifecycle().value ?: return
    val activity = LocalActivity.current ?: return
    // Android stops showing its box after two refusals. Then only its settings page can change it.
    var refused by remember(need) { mutableStateOf(false) }
    val asked = when (need) {
        Need.Mic -> arrayOf(Manifest.permission.RECORD_AUDIO)
        Need.Photos -> PhotoFinder.permissions
        else -> null
    }
    if (asked != null) {
        val box = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
            when {
                answers.values.any { it } -> Unit // the task sees it and goes on
                answers.isNotEmpty() && !activity.shouldShowRequestPermissionRationale(asked.first()) -> refused = true
                else -> app.assistant.refuse()
            }
        }
        LaunchedEffect(need) { box.launch(asked) }
        if (!refused) return
    }
    val context = LocalContext.current
    var tried by remember(need) { mutableStateOf(false) }
    val (icon, why) = when (need) {
        Need.Mic -> R.drawable.ic_mic to R.string.ask_mic
        Need.Photos -> R.drawable.ic_image to R.string.ask_photos
        Need.Access -> R.drawable.ic_eye to R.string.ask_access
        Need.Settings -> R.drawable.ic_settings to R.string.ask_settings
    }
    fun turnOn() {
        tried = true
        when (need) {
            Need.Mic, Need.Photos -> openAppInfo(context)
            Need.Access -> openAccessSettings(context)
            Need.Settings -> openChangeSettings(activity)
        }
    }
    LaunchedEffect(need) { if (app.assistant.takeWilling()) turnOn() }
    // One slim row just above the text box, with the chat still in view.
    Box(Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(start = 12.dp, end = 12.dp, bottom = 82.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(Modifier.fillMaxWidth(), shape = Round, color = palette.blueTint, border = BorderStroke(1.dp, palette.blue.copy(alpha = 0.3f)), shadowElevation = 3.dp) {
            Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(icon), null, Modifier.size(22.dp), tint = palette.blueText)
                    Text(
                        stringResource(why), Modifier.weight(1f).padding(horizontal = 10.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                        color = palette.ink, style = Type.small,
                    )
                    SmallButton(stringResource(R.string.turn_on), ::turnOn, filled = true)
                    IconTap(R.drawable.ic_close, R.string.not_now, app.assistant::refuse, tint = palette.soft, iconSize = 18.dp)
                }
                // Android 13 and later block this switch for apps installed outside a store. That only matters once they have tried.
                if (need == Need.Access && tried && Build.VERSION.SDK_INT >= 33) {
                    Text(stringResource(R.string.access_help), Modifier.padding(top = 4.dp, end = 10.dp), color = palette.soft, style = Type.small)
                    SmallButton(stringResource(R.string.access_help_button), { openAppInfo(context) }, Modifier.padding(top = 6.dp, bottom = 6.dp))
                }
            }
        }
    }
}
