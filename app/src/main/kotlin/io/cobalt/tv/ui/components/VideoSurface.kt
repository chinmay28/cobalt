package io.cobalt.tv.ui.components

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.cobalt.tv.browse.frameSize
import kotlinx.coroutines.delay

/** How long a picture has been showing before the first still of it is taken. */
private const val FIRST_STILL_MS = 2_500L

/** How long between one still and the next, while the picture goes on. */
private const val NEXT_STILL_MS = 30_000L

/**
 * The picture, and nothing else: the app draws its own controls (Media3's are
 * laid out for a phone, edge to edge, and run off a TV's cropped edge). The
 * preview and the full screen each have one; the player moves to whichever
 * is showing.
 *
 * With [onStill], a small copy of the picture is handed over soon after it
 * shows and every half minute while it plays: what a tile shows of a channel
 * the next time. A picture that cannot be copied hands over nothing.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(player: Player, modifier: Modifier = Modifier, onStill: ((Bitmap) -> Unit)? = null) {
    var view by remember { mutableStateOf<PlayerView?>(null) }
    val hand by rememberUpdatedState(onStill)
    LaunchedEffect(player, view, onStill != null) {
        val shown = view ?: return@LaunchedEffect
        if (hand == null) return@LaunchedEffect
        var wait = FIRST_STILL_MS
        while (true) {
            delay(wait)
            wait = NEXT_STILL_MS
            if (player.isPlaying) copyOf(shown) { hand?.invoke(it) }
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            PlayerView(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                setKeepContentOnPlayerReset(false)
                keepScreenOn = true
                isFocusable = false
                this.player = player
                view = this
            }
        },
        update = { if (it.player !== player) it.player = player },
        onRelease = {
            it.player = null
            view = null
        },
    )
}

/** Copies what [view] is showing, tile-sized, and hands it to [then] on the main thread; nothing, if it cannot be copied. */
@OptIn(UnstableApi::class)
private fun copyOf(view: PlayerView, then: (Bitmap) -> Unit) {
    val surface = view.videoSurfaceView as? SurfaceView ?: return
    val size = frameSize(surface.width, surface.height) ?: return
    if (!surface.holder.surface.isValid) return
    try {
        val copy = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(surface, copy, { result -> if (result == PixelCopy.SUCCESS) then(copy) }, Handler(Looper.getMainLooper()))
    } catch (_: IllegalArgumentException) {
        // The surface went as it was asked: there is no picture to copy.
    }
}
