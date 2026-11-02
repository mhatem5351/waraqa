package app.waraqa.app.common

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.waraqa.R
import app.waraqa.core.PageFilter
import app.waraqa.data.PdfQuality
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@StringRes
fun PdfQuality.labelRes(): Int = when (this) {
    PdfQuality.SMALL -> R.string.quality_small
    PdfQuality.BALANCED -> R.string.quality_balanced
    PdfQuality.HIGH -> R.string.quality_high
}

@StringRes
fun PageFilter.labelRes(): Int = when (this) {
    PageFilter.AUTO -> R.string.filter_auto
    PageFilter.ORIGINAL -> R.string.filter_original
    PageFilter.COLOR -> R.string.filter_colour
    PageFilter.GREY -> R.string.filter_grey
    PageFilter.BW -> R.string.filter_bw
}

@Composable
fun rememberRelativeDate(millis: Long): String {
    // Recomputed on each return to the screen, so "2 min ago" doesn't stay frozen for hours.
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return remember(millis, lifecycle) { relativeDate(millis) }
}

private fun relativeDate(millis: Long): String =
    DateUtils.getRelativeTimeSpanString(
        millis,
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()

@Composable
fun rememberTodayDateline(): String = remember {
    val locale = Locale.getDefault()
    SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(Date())
}
