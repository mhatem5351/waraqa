package app.waraqa.capture

import android.content.Context
import java.io.File

/** What other screens may read and change about the camera. */
object CaptureSettings {
    /** Whether the scanner starts with auto-capture on. The camera's own toggle changes this too. */
    fun isAutoCaptureEnabled(context: Context): Boolean = CapturePrefs(context).autoCapture

    fun setAutoCaptureEnabled(context: Context, enabled: Boolean) {
        CapturePrefs(context).autoCapture = enabled
    }

    /**
     * Removes shots left in [workDir] when a process died mid-batch and the user never came back.
     * Age-based because a batch restored after process death still refers to its recent files.
     * Blocking: call off the main thread.
     */
    fun deleteAbandonedCaptures(workDir: File, olderThanMillis: Long = ABANDONED_AFTER_MILLIS) {
        val cutoff = System.currentTimeMillis() - olderThanMillis
        workDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) file.delete()
        }
    }

    private const val ABANDONED_AFTER_MILLIS = 24L * 60 * 60 * 1000
}
