package app.waraqa.app.common

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri

private const val PDF = "application/pdf"

/** Opens the system share sheet. Returns false if nothing on the phone can take a PDF. */
fun Context.sharePdfs(uris: List<Uri>, chooserTitle: String): Boolean {
    if (uris.isEmpty()) return false
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.type = PDF
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uris.first()).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    return runCatching { startActivity(Intent.createChooser(send, chooserTitle)) }.isSuccess
}

/** Opens a saved PDF in the user's viewer. Returns false if there isn't one. */
fun Context.openPdf(uri: Uri): Boolean {
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, PDF)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return runCatching { startActivity(view) }.isSuccess
}
