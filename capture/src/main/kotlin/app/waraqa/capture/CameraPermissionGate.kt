package app.waraqa.capture

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaColors

internal fun Context.findActivity(): Activity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/**
 * Shows [content] once the camera may be used. Otherwise explains why it is needed and offers exactly
 * one next step: the system prompt, or Settings once the system will no longer show that prompt.
 * Permission is rechecked on every resume, so returning from Settings just works.
 */
@Composable
internal fun CameraPermissionGate(onCancel: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var granted by rememberSaveable { mutableStateOf(context.hasCameraPermission()) }
    var permanentlyDenied by rememberSaveable { mutableStateOf(false) }

    val request = remember { PermissionRequest() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
        granted = result
        permanentlyDenied = !result && isPermanentlyDenied(
            rationaleBefore = request.rationaleBefore,
            rationaleAfter = context.needsCameraRationale(),
            answeredInMillis = SystemClock.elapsedRealtime() - request.startedAt,
        )
    }

    LifecycleResumeEffect(Unit) {
        granted = context.hasCameraPermission()
        if (granted) permanentlyDenied = false
        onPauseOrDispose { }
    }

    if (granted) {
        content()
        return
    }

    BackHandler(onBack = onCancel)
    PermissionExplanation(
        permanentlyDenied = permanentlyDenied,
        onAllow = {
            request.rationaleBefore = context.needsCameraRationale()
            request.startedAt = SystemClock.elapsedRealtime()
            launcher.launch(Manifest.permission.CAMERA)
        },
        onOpenSettings = {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        },
        onNotNow = onCancel,
    )
}

private class PermissionRequest {
    var rationaleBefore = false
    var startedAt = 0L
}

private fun Context.needsCameraRationale() =
    findActivity()?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true

private fun Context.hasCameraPermission() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable
private fun PermissionExplanation(
    permanentlyDenied: Boolean,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    onNotNow: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(WaraqaColors.Night)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = Space.xl, vertical = Space.lg),
    ) {
        Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PageIllustration(Modifier.size(width = 148.dp, height = 188.dp))
            Spacer(Modifier.height(Space.xxl))
            Text(
                stringResource(R.string.permission_title),
                style = MaterialTheme.typography.headlineMedium,
                color = WaraqaColors.Moon,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Space.md))
            Text(
                stringResource(if (permanentlyDenied) R.string.permission_denied_body else R.string.permission_body),
                style = MaterialTheme.typography.bodyLarge,
                color = WaraqaColors.MoonMuted,
                textAlign = TextAlign.Center,
            )
        }
        Column(
            Modifier.align(Alignment.BottomCenter),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            PrimaryPillButton(
                text = stringResource(if (permanentlyDenied) R.string.permission_open_settings else R.string.permission_allow),
                onClick = if (permanentlyDenied) onOpenSettings else onAllow,
            )
            FlatTextButton(stringResource(R.string.permission_not_now), onNotNow)
        }
    }
}

/** A sheet of paper inside viewfinder brackets, which is what the app does in one picture. */
@Composable
private fun PageIllustration(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val pageLeft = w * 0.2f
        val pageTop = h * 0.14f
        val pageWidth = w * 0.6f
        val pageHeight = h * 0.72f
        drawRoundRect(
            WaraqaColors.Paper,
            topLeft = Offset(pageLeft, pageTop),
            size = Size(pageWidth, pageHeight),
            cornerRadius = CornerRadius(6.dp.toPx()),
        )
        val lineStroke = 3.dp.toPx()
        val lineLeft = pageLeft + pageWidth * 0.14f
        val lineRight = pageLeft + pageWidth * 0.86f
        val lengths = floatArrayOf(1f, 0.82f, 1f, 0.9f, 0.55f)
        for (i in lengths.indices) {
            val y = pageTop + pageHeight * (0.2f + i * 0.14f)
            drawLine(
                WaraqaColors.Rule,
                Offset(lineLeft, y),
                Offset(lineLeft + (lineRight - lineLeft) * lengths[i], y),
                strokeWidth = lineStroke,
                cap = StrokeCap.Round,
            )
        }
        val bracket = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        val arm = w * 0.17f
        val edge = 2.dp.toPx()
        val corners = arrayOf(
            Triple(Offset(edge, edge), 1f, 1f),
            Triple(Offset(w - edge, edge), -1f, 1f),
            Triple(Offset(w - edge, h - edge), -1f, -1f),
            Triple(Offset(edge, h - edge), 1f, -1f),
        )
        for ((corner, dx, dy) in corners) {
            drawLine(WaraqaColors.OverlayLocked, corner, corner + Offset(arm * dx, 0f), strokeWidth = bracket.width, cap = StrokeCap.Round)
            drawLine(WaraqaColors.OverlayLocked, corner, corner + Offset(0f, arm * dy), strokeWidth = bracket.width, cap = StrokeCap.Round)
        }
    }
}

@Composable
internal fun CameraErrorPanel(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(Space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(R.string.camera_error_title),
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Space.sm))
        Text(
            stringResource(R.string.camera_error_body),
            style = MaterialTheme.typography.bodyMedium,
            color = WaraqaColors.MoonMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Space.lg))
        PrimaryPillButton(stringResource(R.string.camera_error_retry), onRetry)
    }
}
