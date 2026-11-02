package app.waraqa.capture

import android.content.Context

/** The one remembered camera setting. SharedPreferences is plenty for a single boolean. */
internal class CapturePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("waraqa_capture", Context.MODE_PRIVATE)

    var autoCapture: Boolean
        get() = prefs.getBoolean(KEY_AUTO, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO, value).apply()

    private companion object {
        const val KEY_AUTO = "auto_capture"
    }
}
