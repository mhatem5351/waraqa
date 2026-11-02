package app.waraqa.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal object Naming {
    private const val MAX_FILE_NAME_CHARS = 80
    private const val FALLBACK_FILE_NAME = "Waraqa scan"

    /** A date and time in the system's own style, such as "2 Nov 2026, 20:40" in en-GB. */
    fun localizedDateTime(millis: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale)
            .format(Instant.ofEpochMilli(millis).atZone(zone))

    /** A safe file name from a document title. Arabic stays; characters file systems or share targets reject don't. */
    fun pdfFileName(title: String): String {
        val cleaned = StringBuilder(title.length)
        var i = 0
        while (i < title.length) {
            val codePoint = title.codePointAt(i)
            i += Character.charCount(codePoint)
            when {
                codePoint < 0x20 || codePoint == 0x7F -> cleaned.append(' ')
                codePoint.toChar() in "/\\:*?\"<>|" && codePoint < 0x80 -> cleaned.append('-')
                Character.getType(codePoint).toByte() == Character.FORMAT -> Unit // Bidi marks from localised dates.
                else -> cleaned.appendCodePoint(codePoint)
            }
        }
        var name = cleaned.toString().replace(Regex("\\s+"), " ").trim().trim('.', ' ', '-')
        if (name.length > MAX_FILE_NAME_CHARS) {
            var end = MAX_FILE_NAME_CHARS
            if (Character.isLowSurrogate(name[end])) end--
            name = name.substring(0, end).trim().trimEnd('.', ' ', '-')
        }
        if (name.isEmpty()) name = FALLBACK_FILE_NAME
        return "$name.pdf"
    }
}
