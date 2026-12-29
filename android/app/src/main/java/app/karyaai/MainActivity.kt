package app.karyaai

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.ui.AskPermission
import app.karyaai.ui.CarePage
import app.karyaai.ui.Check
import app.karyaai.ui.Home
import app.karyaai.ui.Localized
import app.karyaai.ui.Page
import app.karyaai.ui.Photos
import app.karyaai.ui.Practice
import app.karyaai.ui.Settings
import app.karyaai.ui.Setup

class MainActivity : ComponentActivity() {
    private val app get() = application as KaryaApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!app.prefs.welcomed) app.navigator.go(Route.Setup)
        if (savedInstanceState == null) takeShared(intent)
        setContent {
            Localized(app.prefs) {
                val route by app.navigator.route.collectAsStateWithLifecycle()
                val home = { app.navigator.go(Route.Home) }
                val firstRun = remember(route) { !app.prefs.welcomed }
                BackHandler(enabled = route != Route.Home && !firstRun) { app.navigator.go(if (route == Route.Setup) Route.Settings else Route.Home) }
                when (val r = route) {
                    Route.Home -> Home(app, app.navigator::go)
                    Route.Setup -> Setup(app) { app.navigator.go(if (firstRun) Route.Home else Route.Settings) }
                    Route.Settings -> Settings(app, app.navigator::go)
                    Route.Practice -> Practice(app, home)
                    Route.Page -> Page(app, home)
                    Route.Care -> CarePage(app, home)
                    Route.Photos -> Photos(app, app.navigator::go)
                    is Route.Check -> Check(app, r.shared, home)
                }
                AskPermission(app)
            }
        }
    }

    /** Also after the user has just allowed photos. */
    override fun onResume() {
        super.onResume()
        app.inFront.value = true
        app.photos.come()
        // Some phones drop an app's alarms when they close it.
        app.care.schedule()
    }

    override fun onPause() {
        app.inFront.value = false
        super.onPause()
    }

    override fun onStop() {
        app.photos.leave()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    /** A message shared to us from another app goes straight to the check, and a picture or file into the chat. */
    private fun takeShared(intent: Intent) {
        // For repeated tests over adb: am start -n app.karyaai/.MainActivity --es say "text bada karo"
        if (BuildConfig.DEBUG) {
            intent.getStringExtra("say")?.let {
                app.navigator.go(Route.Home)
                app.assistant.submit(it)
            }
        }
        if (intent.getBooleanExtra(CARE, false) && app.prefs.welcomed) app.navigator.go(Route.Care)
        if (intent.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val file = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (file != null) {
            // A picture or a file is added to a message, for the user to ask about.
            app.files.add(file)
            app.navigator.go(if (app.prefs.welcomed) Route.Home else Route.Setup)
        } else if (text.isNotEmpty()) app.navigator.go(Route.Check(text))
    }

    companion object {
        /** Set by our own reminders, to open the page they come from. */
        const val CARE = "care"
    }
}
