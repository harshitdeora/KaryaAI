package app.karyaai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.karyaai.screen.KaryaService
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * Debug builds only. Ask for something over adb while another app stays in front, as the floating mic does:
 * am broadcast -n app.karyaai/.SayReceiver --es say "is screen par kya likha hai"
 */
class SayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as KaryaApp
        // --es find "Wi" writes how Android describes everything around those words.
        intent.getStringExtra("find")?.let { words ->
            KaryaService.running.value?.rootInActiveWindow?.findAccessibilityNodeInfosByText(words)?.forEach { found ->
                var node: android.view.accessibility.AccessibilityNodeInfo? = found
                repeat(4) {
                    node?.let { n ->
                        Log.i("KaryaScreen", "$it ${n.className} '${n.text}' '${n.contentDescription}' click=${n.isClickable} on=${n.isEnabled} seen=${n.isVisibleToUser} ${android.graphics.Rect().also(n::getBoundsInScreen)} children=${n.childCount}")
                    }
                    node = node?.parent
                }
            }
        }
        // --es voice hello plays files/voice/hello.wav (16 kHz, mono) to the mic from this moment on, whether or not anyone listens.
        intent.getStringExtra("voice")?.let { name ->
            val sound = java.nio.ByteBuffer.wrap(java.io.File(app.filesDir, "voice/$name.wav").readBytes().drop(44).toByteArray())
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val start = android.os.SystemClock.elapsedRealtime()
            app.recorder.overdub = { frame, n ->
                val at = ((android.os.SystemClock.elapsedRealtime() - start) * 16).toInt()
                for (i in 0 until n) if (at + i < sound.limit()) frame[i] = sound.get(at + i)
            }
        }
        intent.getStringExtra("say")?.let { app.assistant.submit(it) }
        // --ez screen true writes what KaryaAI can read on the screen to the log, under KaryaScreen.
        if (intent.getBooleanExtra("screen", false)) MainScope().launch {
            val screen = KaryaService.running.value?.screen()
            Log.i("KaryaScreen", screen?.run { "$packageName | $title\n" + items.joinToString("\n") { "${it.id} ${it.kind} ${it.on ?: ""} ${it.fullLabel.replace('\n', '/')}" } } ?: "nothing to read")
        }
    }
}
