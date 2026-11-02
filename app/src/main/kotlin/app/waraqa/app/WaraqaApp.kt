package app.waraqa.app

import android.app.Application
import app.waraqa.app.settings.SettingsStore
import app.waraqa.capture.CaptureSettings
import app.waraqa.data.DocumentRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class WaraqaApp : Application() {
    /** Outlives screens, so a save or delete isn't cancelled by leaving the screen that began it. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val repository: DocumentRepository by lazy { DocumentRepository(this) }
    val settings: SettingsStore by lazy { SettingsStore(this, appScope) }
    val controller: AppController by lazy { AppController(this, repository, appScope) }

    /** Where the camera keeps shots until the repository takes them. */
    val captureWorkDir: File get() = File(filesDir, "capture")

    override fun onCreate() {
        super.onCreate()
        // Starts the read now so that the theme is known by the time the first frame is due.
        settings.state
        appScope.launch(Dispatchers.IO) {
            CaptureSettings.deleteAbandonedCaptures(captureWorkDir)
        }
    }
}
