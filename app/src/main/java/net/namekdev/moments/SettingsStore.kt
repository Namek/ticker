package net.namekdev.moments

import android.content.Context

class SettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("tick_settings", Context.MODE_PRIVATE)

    fun load() = TickSettings(
        preferences.getInt("interval", 10).coerceAtLeast(1),
        preferences.getInt("repeats", 10).coerceAtLeast(1),
        preferences.getBoolean("unlimited", false),
        TickSound.fromId(preferences.getString("sound", null)),
        if (preferences.getString("limit_mode", null) == "time") LimitMode.TIME else LimitMode.COUNT,
        preferences.getInt("time_limit", 600).coerceAtLeast(1),
        TickSound.fromId(preferences.getString("boundary_sound", preferences.getString("sound", null))),
    )

    fun saveValid(intervalSeconds: Int, repeats: String, unlimited: Boolean, sound: TickSound,
                  limitMode: LimitMode, minutes: String, seconds: String, boundarySound: TickSound) {
        preferences.edit().apply {
            intervalSeconds.takeIf { it > 0 }?.let { putInt("interval", it) }
            positiveWholeNumber(repeats)?.let { putInt("repeats", it) }
            putBoolean("unlimited", unlimited)
            putString("sound", sound.id)
            putString("boundary_sound", boundarySound.id)
            putString("limit_mode", if (limitMode == LimitMode.TIME) "time" else "count")
            timeLimitSeconds(minutes, seconds)?.let { putInt("time_limit", it) }
        }.apply()
    }

    var keepScreenOn: Boolean
        get() = preferences.getBoolean("keep_screen_on", false)
        set(value) { preferences.edit().putBoolean("keep_screen_on", value).apply() }

    var screenFlash: Boolean
        get() = preferences.getBoolean("screen_flash", true)
        set(value) { preferences.edit().putBoolean("screen_flash", value).apply() }

    var notificationRequested: Boolean
        get() = preferences.getBoolean("notification_requested", false)
        set(value) { preferences.edit().putBoolean("notification_requested", value).apply() }
}
