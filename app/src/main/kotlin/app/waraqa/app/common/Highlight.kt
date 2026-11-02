package app.waraqa.app.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import app.waraqa.data.searchMatchRanges

fun highlighted(text: String, query: String, marker: Color): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    for (range in searchMatchRanges(text, query)) {
        append(text, cursor, range.first)
        // Background only: a different font weight mid-word would break Arabic letters apart.
        withStyle(SpanStyle(background = marker)) {
            append(text, range.first, range.last + 1)
        }
        cursor = range.last + 1
    }
    append(text, cursor, text.length)
}
