package app.karyaai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.karyaai.screen.KaryaService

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
        intent.getStringExtra("say")?.let { app.assistant.submit(it) }
        // --ez screen true writes what KaryaAI can read on the screen to the log, under KaryaScreen.
        if (intent.getBooleanExtra("screen", false)) {
            val screen = KaryaService.running.value?.screen()
            Log.i("KaryaScreen", screen?.run { "$packageName | $title\n" + items.joinToString("\n") { "${it.id} ${it.kind} ${it.on ?: ""} ${it.fullLabel.replace('\n', '/')}" } } ?: "nothing to read")
        }
    }
}
