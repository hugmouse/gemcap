package mysh.dev.gemcap.ui.content

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.annotation.OptIn
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import androidx.media3.ui.compose.material3.buttons.PlayPauseButton
import androidx.media3.ui.compose.material3.buttons.SeekBackButton
import androidx.media3.ui.compose.material3.buttons.SeekForwardButton
import androidx.media3.ui.compose.indicators.TimeText
import androidx.media3.common.util.Util
import androidx.compose.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import mysh.dev.gemcap.R

@OptIn(UnstableApi::class)
@Composable
fun FullscreenVideoDialog(
    player: Player,
    onDismiss: () -> Unit
) {
    BackHandler { onDismiss() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ImmersiveSystemBarsEffect()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .systemBarsPadding()
        ) {
            // Video surface — ContentFrame handles aspect ratio automatically
            ContentFrame(
                player = player,
                surfaceType = SURFACE_TYPE_SURFACE_VIEW,
                modifier = Modifier.fillMaxSize()
            )

            // Close button (top-right)
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.embedded_media_exit_fullscreen),
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }

            // Bottom controls overlay
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Progress slider
                FullscreenProgressSlider(
                    player = player,
                    modifier = Modifier.fillMaxWidth()
                )

                // Controls row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Media3's default labels pass no format arg to its
                    // "%d seconds" plurals; supply the amount the button
                    // actually seeks by (its state tracks the player increment).
                    SeekBackButton(
                        player,
                        modifier = Modifier.size(48.dp),
                        contentDescription = {
                            val seconds = seekBackAmountMs / 1000
                            if (seconds == 1L) "Skip back 1 second" else "Skip back $seconds seconds"
                        },
                        tint = Color.White
                    )
                    PlayPauseButton(
                        player,
                        modifier = Modifier.size(48.dp),
                        tint = Color.White
                    )
                    SeekForwardButton(
                        player,
                        modifier = Modifier.size(48.dp),
                        contentDescription = {
                            val seconds = seekForwardAmountMs / 1000
                            if (seconds == 1L) "Skip forward 1 second" else "Skip forward $seconds seconds"
                        },
                        tint = Color.White
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        TimeText(player) {
                            val position = Util.getStringForTime(this.currentPositionMs)
                            val duration = Util.getStringForTime(this.durationMs)
                            Text(
                                text = "$position / $duration",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = Color.White
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Hides the system bars while the fullscreen dialog is shown (swipe from an
 * edge transiently reveals them) and restores them on dispose. Null-guarded
 * throughout: if no Activity/window can be found, bars are left untouched.
 */
@Composable
private fun ImmersiveSystemBarsEffect() {
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(view) {
        val window = context.findActivity()?.window
        val controller = window?.let { WindowInsetsControllerCompat(it, view) }
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

/**
 * Progress slider for fullscreen mode with white-tinted track colors.
 */
@Composable
private fun FullscreenProgressSlider(
    player: Player,
    modifier: Modifier = Modifier
) {
    var sliderPosition by remember { mutableFloatStateOf(0f) }
    var isSeeking by remember { mutableStateOf(false) }

    // Publish slider movements at most every 250ms and only when changed;
    // playback-state events refresh immediately so completion is not delayed.
    fun refreshSliderPosition() {
        if (!isSeeking) {
            val duration = player.duration.coerceAtLeast(1L)
            val position = player.currentPosition
            val next = (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            if (next != sliderPosition) {
                sliderPosition = next
            }
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                refreshSliderPosition()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                refreshSliderPosition()
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player) {
        while (isActive) {
            refreshSliderPosition()
            delay(250L)
        }
    }

    androidx.compose.material3.Slider(
        value = sliderPosition,
        onValueChange = { value ->
            isSeeking = true
            sliderPosition = value
        },
        onValueChangeFinished = {
            val duration = player.duration
            if (duration > 0) {
                player.seekTo((sliderPosition * duration).toLong())
            }
            isSeeking = false
        },
        modifier = modifier,
        colors = androidx.compose.material3.SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = Color.White,
            inactiveTrackColor = Color.White.copy(alpha = 0.3f)
        )
    )
}
