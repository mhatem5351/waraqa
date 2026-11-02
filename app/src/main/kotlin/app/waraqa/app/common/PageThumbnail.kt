package app.waraqa.app.common

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import app.waraqa.core.Page
import app.waraqa.data.DocumentRepository
import app.waraqa.designsystem.CachedImage
import app.waraqa.designsystem.WaraqaIcon
import app.waraqa.designsystem.WaraqaIcons

/** A processed page preview. [revision] should change when the document changes, to catch retakes. */
@Composable
fun PageThumbnail(
    repository: DocumentRepository,
    documentId: String,
    page: Page,
    revision: Long,
    modifier: Modifier = Modifier,
    targetPx: Int = 480,
    contentDescription: String? = null,
) {
    CachedImage(
        key = "t$targetPx/${page.imageKey(documentId)}",
        revision = revision,
        targetPx = targetPx,
        file = { repository.thumbnailFile(documentId, page.id) },
        contentDescription = contentDescription,
        modifier = modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        failure = {
            WaraqaIcon(
                WaraqaIcons.BrokenPage,
                null,
                modifier = Modifier.align(Alignment.Center),
                tint = Color(0x66000000),
            )
        },
    )
}
