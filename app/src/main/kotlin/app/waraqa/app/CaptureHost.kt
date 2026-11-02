package app.waraqa.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.waraqa.R
import app.waraqa.capture.CaptureScreen
import app.waraqa.core.Document
import app.waraqa.designsystem.Space

/** Runs the camera and stores its pages. The camera stays underneath a brief veil while they save. */
@Composable
fun CaptureHost(
    route: Route.Capture,
    controller: AppController,
    onSaved: (Document) -> Unit,
    onCancel: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as WaraqaApp
    val workDir = remember { app.captureWorkDir.apply { mkdirs() } }
    var saving by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        CaptureScreen(
            workDir = workDir,
            singleShot = route.replacePageId != null,
            onCancel = onCancel,
            onFinished = { pages ->
                if (!saving) controller.saveCaptured(route, pages, onBusy = { saving = it }, onSaved = onSaved)
            },
        )
        // After the camera, so that it takes priority: leaving now could discard files being saved.
        BackHandler(enabled = saving) { }
        if (saving) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000))
                    .pointerInput(Unit) {
                        // Swallows every touch, so the controls beneath can't act on pages mid-save.
                        awaitEachGesture {
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.md), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                    Text(stringResource(R.string.saving_pages), color = Color.White, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}
