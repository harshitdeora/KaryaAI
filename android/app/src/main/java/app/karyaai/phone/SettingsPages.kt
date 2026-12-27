package app.karyaai.phone

import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Pages of the phone's settings that Android opens by itself. Every maker arranges the menus differently, so looking for
 * "Storage" can take many steps and still fail, while these are the same on all phones. The names are the ones the server uses,
 * see SETTINGS_PAGES in tools.py. Where a page is missing, the first page of Settings opens and the task looks for it there.
 */
object SettingsPages {
    private val PAGES = mapOf(
        "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
        "battery saver" to Settings.ACTION_BATTERY_SAVER_SETTINGS,
        "data usage" to "android.settings.DATA_USAGE_SETTINGS",
        "hotspot" to "android.settings.TETHER_SETTINGS",
        "wifi" to Settings.ACTION_WIFI_SETTINGS,
        "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "aeroplane mode" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
        "display" to Settings.ACTION_DISPLAY_SETTINGS,
        "dark mode" to "android.settings.DARK_THEME_SETTINGS",
        "sound" to Settings.ACTION_SOUND_SETTINGS,
        "notifications" to "android.settings.NOTIFICATION_SETTINGS",
        "do not disturb" to "android.settings.ZEN_MODE_SETTINGS",
        "apps" to Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS,
        "default apps" to Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
        "language" to Settings.ACTION_LOCALE_SETTINGS,
        "keyboard" to Settings.ACTION_INPUT_METHOD_SETTINGS,
        "date and time" to Settings.ACTION_DATE_SETTINGS,
        "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "security" to Settings.ACTION_SECURITY_SETTINGS,
        "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        "developer options" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
        "about phone" to Settings.ACTION_DEVICE_INFO_SETTINGS,
    )

    /** The page in "Settings: storage". Empty for Settings as a whole, null if this is not about Settings. */
    fun pageOf(start: String): String? {
        val name = Regex("settings(?:\\s*[:>-]\\s*(.*))?", RegexOption.IGNORE_CASE).matchEntire(start.trim()) ?: return null
        return name.groupValues[1].trim().lowercase()
    }

    fun knows(page: String) = page in PAGES

    /** False if this phone has no such page. */
    fun open(context: Context, page: String): Boolean {
        val action = PAGES[page] ?: return false
        // Another app may offer a page of the same name, and Android would ask which one. Nearly all phones use this name for their Settings.
        return listOf(Intent(action).setPackage("com.android.settings"), Intent(action)).any { intent ->
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }.isSuccess
        }
    }
}
