package app.waraqa.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Hand-drawn icon set: 24 dp grid, 1.75 dp stroke, round caps. Only Back mirrors in RTL. */
object WaraqaIcons {
    val Scan = R.drawable.ic_scan
    val Gallery = R.drawable.ic_gallery
    val Search = R.drawable.ic_search
    val Close = R.drawable.ic_close
    val Back = R.drawable.ic_back
    val ChevronDown = R.drawable.ic_chevron_down
    val Settings = R.drawable.ic_settings
    val Crop = R.drawable.ic_crop
    val Rotate = R.drawable.ic_rotate
    val Filter = R.drawable.ic_filter
    val Retake = R.drawable.ic_retake
    val Delete = R.drawable.ic_delete
    val AddPage = R.drawable.ic_add_page
    val Share = R.drawable.ic_share
    val Download = R.drawable.ic_download
    val SaveAs = R.drawable.ic_save_as
    val Copy = R.drawable.ic_copy
    val Text = R.drawable.ic_text
    val Check = R.drawable.ic_check
    val Pencil = R.drawable.ic_pencil
    val Auto = R.drawable.ic_auto
    val NoCrop = R.drawable.ic_no_crop
    val Camera = R.drawable.ic_camera
    val Language = R.drawable.ic_language
    val BrokenPage = R.drawable.ic_broken_page
}

@Composable
fun WaraqaIcon(
    @DrawableRes icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
) {
    Icon(painterResource(icon), contentDescription, modifier.size(size), tint)
}
