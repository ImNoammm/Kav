package uk.noammm.kav.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// The pictures a source and an extension show about themselves, as an app's page in a store does: a source's banner behind
// its header (Bundle.banner), and screenshots in a row, one opened large by a tap (Bundle.screenshots,
// Manifest.screenshots).

// One of them: a file of an installed package, or a bundle's bytes while it's offered and not added yet. Its size comes
// from its header alone, so its place is held before it's read.
internal class ExtPicture(private val file: File? = null, private val bytes: ByteArray? = null) {
    private val name = file?.let { "${it.path}:${it.lastModified()}" } ?: "bytes:${bytes!!.size}:${bytes.contentHashCode()}"
    val ratio: Float = BitmapFactory.Options().run {
        inJustDecodeBounds = true
        if (file != null) BitmapFactory.decodeFile(file.path, this) else BitmapFactory.decodeByteArray(bytes, 0, bytes!!.size, this)
        if (outWidth > 0 && outHeight > 0) outWidth.toFloat() / outHeight else 1f
    }

    // Sampled down to about px on its shorter side.
    @Composable
    fun image(px: Int): ImageBitmap? {
        val stamp = "$name:$px"
        val image by produceState(Avatars.cached(stamp), stamp) {
            if (value == null) value = withContext(Dispatchers.IO) { runCatching { Avatars.decode(bytes ?: file!!.readBytes(), stamp, px) }.getOrNull() }
        }
        return image
    }
}

// Fades in on its own quiet tile, which holds its place.
@Composable
private fun Picture(p: ExtPicture, px: Int, modifier: Modifier, said: String?, fit: ContentScale = ContentScale.Crop) {
    Box(modifier.background(K.fill)) {
        androidx.compose.animation.Crossfade(p.image(px), animationSpec = androidx.compose.animation.core.tween(220), label = "picture") {
            if (it != null) Image(it, said, Modifier.fillMaxSize(), contentScale = fit)
        }
    }
}

// Behind a header's picture and name, over all of their part of the card, with a shadow in the middle for them to read on:
// white on it is told from a white picture too. The picture shows at the sides.
@Composable
internal fun BoxScope.SourceBanner(p: ExtPicture) {
    val px = with(LocalDensity.current) { 240.dp.roundToPx() }
    Picture(p, px, Modifier.matchParentSize(), null)
    Spacer(Modifier.matchParentSize().drawBehind {
        scale(size.width / size.height, 1f) {
            drawRect(Brush.radialGradient(0f to Color.Black.copy(alpha = .72f), .6f to Color.Black.copy(alpha = .62f), 1f to Color.Black.copy(alpha = .15f),
                center = center, radius = size.height * .62f), topLeft = Offset(-size.width, 0f), size = Size(size.width * 3, size.height))
        }
    })
}

// Side by side at one height, running on to the edges of the screen (edge: the page's own side margin).
@Composable
internal fun Screenshots(shots: List<ExtPicture>, modifier: Modifier = Modifier, height: Dp = 220.dp, edge: Dp = K.gap4) {
    var open by remember(shots) { mutableIntStateOf(-1) }
    val px = with(LocalDensity.current) { height.roundToPx() }
    LazyRow(
        modifier.layout { m, c ->
            val e = edge.roundToPx()
            val p = m.measure(c.copy(minWidth = c.maxWidth + 2 * e, maxWidth = c.maxWidth + 2 * e))
            layout(c.maxWidth, p.height) { p.place(-e, 0) }
        },
        contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(K.gap2),
    ) {
        items(shots.size) { i ->
            val ratio = shots[i].ratio.coerceIn(.4f, 2.2f)
            Picture(shots[i], if (ratio < 1) (px * ratio).toInt() else px,
                Modifier.height(height).aspectRatio(ratio, matchHeightConstraintsFirst = true).edged()
                    .clickable(role = Role.Button) { open = i },
                T("Screenshot ${i + 1} of ${shots.size}", "צילום מסך ${i + 1} מתוך ${shots.size}"))
        }
    }
    if (open >= 0) Large(shots, open) { open = -1 }
}

// All of them over the whole screen, swiped through; a tap or Back closes it.
@Composable
private fun Large(shots: List<ExtPicture>, first: Int, onClose: () -> Unit) {
    androidx.compose.ui.window.Dialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(first) { shots.size }
        val px = androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics.widthPixels
        HorizontalPager(
            pager, Modifier.fillMaxSize().background(K.bg.copy(alpha = .94f)).clickable(role = Role.Button, onClickLabel = T("Close", "סגירה"), onClick = onClose)
                .safeDrawingPadding(),
            contentPadding = PaddingValues(horizontal = K.gap6, vertical = K.gap6), pageSpacing = K.gap3,
        ) { i ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                shots[i].image(px)?.let {
                    Image(it, T("Screenshot ${i + 1} of ${shots.size}", "צילום מסך ${i + 1} מתוך ${shots.size}"),
                        Modifier.aspectRatio(shots[i].ratio).edged(), contentScale = ContentScale.Fit)
                }
            }
        }
    }
}

// A screenshot of a black app ends somewhere on a black page.
private fun Modifier.edged() = RoundedCornerShape(K.rTile).let { clip(it).border(1.dp, K.separator, it) }
