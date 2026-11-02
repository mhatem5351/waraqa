package app.waraqa.capture

/** Faster than anyone can answer a dialog, so the system refused without showing one. */
private const val NO_DIALOG_SHOWN_MILLIS = 200L

/**
 * Whether the system will refuse to show the permission prompt again, which only Settings can undo.
 * Android has no direct answer, and rationale alone misleads: it is also false after the user merely
 * dismisses the very first prompt, when asking again is still perfectly possible.
 *
 * @param rationaleBefore shouldShowRequestPermissionRationale just before asking.
 * @param rationaleAfter the same just after being refused.
 */
internal fun isPermanentlyDenied(rationaleBefore: Boolean, rationaleAfter: Boolean, answeredInMillis: Long): Boolean {
    if (rationaleAfter) return false
    return rationaleBefore || answeredInMillis < NO_DIALOG_SHOWN_MILLIS
}
