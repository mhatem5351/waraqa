package app.waraqa.app

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateList

/**
 * Navigation 3 leaves the back stack to the app. A plain saved list of these avoids the kotlinx
 * serialization plugin and its R8 rules, for a stack this small.
 */
sealed interface Route {
    data object Library : Route

    /** A new document, or pages for [documentId], or a retake of [replacePageId]. */
    data class Capture(val documentId: String? = null, val replacePageId: String? = null) : Route

    data class Review(val documentId: String, val startPageId: String? = null) : Route

    data class Crop(val documentId: String, val pageId: String) : Route
}

private const val SEPARATOR = '\u001F'

internal fun Route.encode(): String {
    val parts = when (this) {
        Route.Library -> listOf("L")
        is Route.Capture -> listOf("C", documentId.orEmpty(), replacePageId.orEmpty())
        is Route.Review -> listOf("R", documentId, startPageId.orEmpty())
        is Route.Crop -> listOf("X", documentId, pageId)
    }
    return parts.joinToString(SEPARATOR.toString())
}

internal fun decodeRoute(encoded: String): Route? {
    val parts = encoded.split(SEPARATOR)
    fun part(index: Int) = parts.getOrNull(index)?.takeIf(String::isNotEmpty)
    return when (parts.firstOrNull()) {
        "L" -> Route.Library
        "C" -> Route.Capture(part(1), part(2))
        "R" -> part(1)?.let { Route.Review(it, part(2)) }
        "X" -> {
            val document = part(1)
            val page = part(2)
            if (document != null && page != null) Route.Crop(document, page) else null
        }
        else -> null
    }
}

internal val BackStackSaver: Saver<SnapshotStateList<Route>, Any> = listSaver(
    save = { stack -> stack.map(Route::encode) },
    restore = { saved ->
        val routes = saved.mapNotNull(::decodeRoute).ifEmpty { listOf(Route.Library) }
        mutableStateListOf<Route>().apply { addAll(routes) }
    },
)
