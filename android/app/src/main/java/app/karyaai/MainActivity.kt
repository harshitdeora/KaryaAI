package app.karyaai

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
                BackHandler(enabled = route != Route.Home && app.prefs.welcomed, onBack = home)
                when (val r = route) {
                    Route.Home -> Home(app.assistant, app.prefs, app.navigator::go)
                    Route.Setup -> Setup(app, home)
                    Route.Settings -> Settings(app, app.navigator::go)
                    Route.Practice -> Practice(app, home)
                    Route.Page -> Page(app, home)
                    Route.Care -> CarePage(app, home)
                    Route.Photos -> Photos(app, app.navigator::go)
                    is Route.Check -> Check(app, r.shared, home)
                }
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

    /** A message shared to us from another app goes straight to the check. */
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
        if (text.isNotEmpty()) app.navigator.go(Route.Check(text))
    }

    companion object {
        /** Set by our own reminders, to open the page they come from. */
        const val CARE = "care"
    }
}
