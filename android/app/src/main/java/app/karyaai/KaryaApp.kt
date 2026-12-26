package app.karyaai

import android.app.Application
import app.karyaai.net.KaryaApi
import app.karyaai.phone.PhotoFinder
import app.karyaai.voice.Recorder
import app.karyaai.voice.Speaker

/** Holds the few objects the whole app shares. */
class KaryaApp : Application() {
    val prefs by lazy { Prefs(this) }
    val api by lazy { KaryaApi(prefs, this) }
    val speaker by lazy { Speaker(this, api) }
    val photos by lazy { PhotoFinder(this, prefs) }
    val navigator = Navigator()
    val assistant by lazy { Assistant(this, prefs, api, Recorder(this), speaker) }
}
