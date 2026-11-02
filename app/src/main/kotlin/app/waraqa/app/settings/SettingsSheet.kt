package app.waraqa.app.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.waraqa.R
import app.waraqa.app.common.labelRes
import app.waraqa.capture.CaptureSettings
import app.waraqa.data.PdfQuality
import app.waraqa.designsystem.Pill
import app.waraqa.designsystem.QuietButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcons
import app.waraqa.designsystem.WaraqaSheet

@Composable
fun SettingsSheet(
    settings: AppSettings,
    store: SettingsStore,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    WaraqaSheet(onDismiss = onDismiss, title = stringResource(R.string.settings_title)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SectionLabel(stringResource(R.string.settings_theme))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                ThemeMode.entries.forEach { mode ->
                    Pill(
                        text = stringResource(
                            when (mode) {
                                ThemeMode.SYSTEM -> R.string.theme_system
                                ThemeMode.LIGHT -> R.string.theme_light
                                ThemeMode.DARK -> R.string.theme_dark
                            },
                        ),
                        selected = settings.theme == mode,
                        onClick = { store.setTheme(mode) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            SectionLabel(stringResource(R.string.settings_quality))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                PdfQuality.entries.forEach { quality ->
                    Pill(
                        text = stringResource(quality.labelRes()),
                        selected = settings.defaultQuality == quality,
                        onClick = { store.setDefaultQuality(quality) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            SectionLabel(stringResource(R.string.settings_auto_capture))
            Text(
                stringResource(R.string.settings_auto_capture_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Space.sm),
            )
            var autoCapture by remember { mutableStateOf(CaptureSettings.isAutoCaptureEnabled(context)) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                listOf(true to R.string.setting_on, false to R.string.setting_off).forEach { (value, label) ->
                    Pill(
                        text = stringResource(label),
                        selected = autoCapture == value,
                        onClick = {
                            autoCapture = value
                            CaptureSettings.setAutoCaptureEnabled(context, value)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // The per-app language page exists from Android 13; before that, only the system locale applies.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                SectionLabel(stringResource(R.string.settings_language))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.settings_language_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    QuietButton(
                        text = stringResource(R.string.action_open),
                        icon = WaraqaIcons.Language,
                        onClick = {
                            val intent = Intent(Settings.ACTION_APP_LOCALE_SETTINGS)
                                .setData(Uri.fromParts("package", context.packageName, null))
                            runCatching { context.startActivity(intent) }
                        },
                    )
                }
            }

            Spacer(Modifier.height(Space.lg))
            AboutStatement()
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = Space.md, bottom = Space.xs)
            .semantics { heading() },
    )
}

@Composable
private fun AboutStatement() {
    val context = LocalContext.current
    val version = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty()
    Column(
        Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface))
            .padding(Space.md),
    ) {
        Text(
            stringResource(R.string.about_statement),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            stringResource(R.string.about_body),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = Space.xs),
        )
        Text(
            stringResource(R.string.about_version, version),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xs),
        )
    }
}
