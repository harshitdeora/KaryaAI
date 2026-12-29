package app.karyaai

import android.app.Application
import app.karyaai.care.Care
import app.karyaai.net.KaryaApi
import app.karyaai.phone.FileReader
import app.karyaai.phone.PageReader
import app.karyaai.phone.PhotoFinder
import app.karyaai.voice.Recorder
import app.karyaai.voice.Speaker
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Holds the few objects the whole app shares. */
class KaryaApp : Application() {
    val prefs by lazy { Prefs(this) }
    val api by lazy { KaryaApi(prefs, this) }
    val speaker by lazy { Speaker(this, api) }
    val photos by lazy { PhotoFinder(this, prefs) }
    val files by lazy { FileReader(this, File(filesDir, "chats")) }
    val navigator = Navigator()

    /** Our own screen is in front, with nothing over it. */
    val inFront = MutableStateFlow(false)
    val recorder by lazy { Recorder(this) }
    val assistant by lazy { Assistant(this, prefs, api, recorder, speaker) }
    val page by lazy { PageReader(this) }
    val care by lazy { Care(this) }
}
