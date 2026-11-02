package app.waraqa.capture.debug

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.Modifier
import app.waraqa.capture.CaptureScreenContent
import app.waraqa.core.Point
import app.waraqa.core.Quad
import java.io.File
import kotlin.math.sin

/**
 * Debug-only host for the capture screen, launched over adb.
 *
 * Extras: `demo` (string) replaces detection with a synthetic page, so the overlay and auto-capture can
 * be inspected without paper in front of the camera. "still" holds it steady, "drift" moves it.
 * `single` (boolean) enables single-shot mode.
 */
class CaptureDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val demo = intent.getStringExtra("demo")
        val single = intent.getBooleanExtra("single", false)
        val workDir = File(cacheDir, "capture-debug")
        val quad: (() -> Quad?)? = when (demo) {
            "still" -> ({ DEMO_PAGE })
            "drift" -> ({ driftingPage() })
            else -> null
        }
        setContent {
            CaptureScreenContent(
                workDir = workDir,
                onFinished = { pages ->
                    pages.forEach { Log.i(TAG, "Finished: $it") }
                    finish()
                },
                onCancel = {
                    Log.i(TAG, "Cancelled")
                    finish()
                },
                modifier = Modifier,
                singleShot = single,
                debugQuad = quad,
                statsLogging = true,
            )
        }
    }

    private fun driftingPage(): Quad {
        val t = SystemClock.elapsedRealtime() / 1000f
        val dx = 0.07f * sin(t * 1.6f)
        val dy = 0.05f * sin(t * 1.1f)
        return Quad(
            Point(DEMO_PAGE.topLeft.x + dx, DEMO_PAGE.topLeft.y + dy),
            Point(DEMO_PAGE.topRight.x + dx, DEMO_PAGE.topRight.y + dy),
            Point(DEMO_PAGE.bottomRight.x + dx, DEMO_PAGE.bottomRight.y + dy),
            Point(DEMO_PAGE.bottomLeft.x + dx, DEMO_PAGE.bottomLeft.y + dy),
        )
    }

    private companion object {
        const val TAG = "WaraqaDebug"
        val DEMO_PAGE = Quad(Point(0.16f, 0.14f), Point(0.84f, 0.16f), Point(0.88f, 0.86f), Point(0.12f, 0.84f))
    }
}
