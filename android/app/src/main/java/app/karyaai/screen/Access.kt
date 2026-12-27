package app.karyaai.screen

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Android's page where the user turns on our screen access. An app may not turn it on itself, and Android keeps the page with
 * our own switch for system apps. So open the page that is closest to it.
 *
 * Every phone has [Settings.ACTION_ACCESSIBILITY_SETTINGS], and that is what is used unless a maker has a page of its own that
 * saves the user a step. If such a page is missing or refuses, the common one opens.
 */
object Access {
    private val LISTS = listOf(
        "oplus.intent.action.settings.ACCESSIBILITY_DOWNLOAD", // OnePlus, Oppo and Realme: "Downloaded apps"
        "com.samsung.accessibility.installed_service", // Samsung: "Installed apps"
    )

    /** The user went to turn it on. If it is still off when they are back, the phone may have blocked the switch. */
    val tried = MutableStateFlow(false)

    /** Whether this phone has a page that shows KaryaAI at once. Elsewhere the user may have to tap "Downloaded apps" first. */
    fun opensList(context: Context) = list(context) != null

    fun page(context: Context) = page(context, list(context) ?: Settings.ACTION_ACCESSIBILITY_SETTINGS)

    /** True if KaryaAI is on the page that opened. */
    fun open(context: Context): Boolean {
        try {
            context.startActivity(page(context))
            return opensList(context)
        } catch (e: ActivityNotFoundException) {
            Log.w("KaryaAI", "this phone has no such page after all", e)
        } catch (e: SecurityException) {
            Log.w("KaryaAI", "this phone keeps its list of services to itself", e)
        }
        for (action in listOf(Settings.ACTION_ACCESSIBILITY_SETTINGS, Settings.ACTION_SETTINGS)) {
            if (runCatching { context.startActivity(page(context, action)) }.isSuccess) break
        }
        return false
    }

    private fun page(context: Context, action: String): Intent {
        val us = ComponentName(context, KaryaService::class.java).flattenToString()
        return Intent(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            // Android's Settings scrolls to this item and marks it. A phone that does not know this ignores it.
            .putExtra(MARKED, us).putExtra(":settings:show_fragment_args", Bundle().apply { putString(MARKED, us) })
    }

    private fun list(context: Context) = LISTS.firstOrNull { Intent(it).resolveActivity(context.packageManager) != null }

    private const val MARKED = ":settings:fragment_args_key"
}
