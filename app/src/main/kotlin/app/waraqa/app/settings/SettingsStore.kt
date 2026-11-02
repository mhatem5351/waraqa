package app.waraqa.app.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.waraqa.data.PdfQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val defaultQuality: PdfQuality = PdfQuality.BALANCED,
)

private val Context.dataStore by preferencesDataStore("settings")

private val ThemeKey = stringPreferencesKey("theme")
private val QualityKey = stringPreferencesKey("pdf_quality")

private inline fun <reified T : Enum<T>> Preferences.enum(key: Preferences.Key<String>, fallback: T): T =
    this[key]?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: fallback

class SettingsStore(context: Context, private val scope: CoroutineScope) {
    private val store = context.applicationContext.dataStore

    /** Null only until the first read has finished. A corrupt or unreadable file falls back to defaults. */
    val state: StateFlow<AppSettings?> = store.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map<Preferences, AppSettings?> { preferences ->
            AppSettings(
                theme = preferences.enum(ThemeKey, ThemeMode.SYSTEM),
                defaultQuality = preferences.enum(QualityKey, PdfQuality.BALANCED),
            )
        }
        .stateIn(scope, SharingStarted.Eagerly, null)

    fun setTheme(theme: ThemeMode) = write(ThemeKey, theme.name)

    fun setDefaultQuality(quality: PdfQuality) = write(QualityKey, quality.name)

    private fun write(key: Preferences.Key<String>, value: String) {
        scope.launch {
            try {
                store.edit { it[key] = value }
            } catch (_: IOException) {
                // A preference that fails to save keeps its old value; nothing else depends on it.
            }
        }
    }
}
