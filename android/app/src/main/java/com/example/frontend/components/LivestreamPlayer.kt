package com.example.frontend.components

import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW

private const val TAG = "LivestreamPlayer"

const val DEFAULT_LIVESTREAM_URL =
    "https://compared-meetup-contractors-demographic.trycloudflare.com/cam/index.m3u8"

/**
 * MediaMTX serves an HTML player at `http://<host>:8888/<path>` and the actual HLS playlist
 * at `http://<host>:8888/<path>/index.m3u8`. Normalize bare path URLs so ExoPlayer always
 * requests the `.m3u8` playlist.
 */
internal fun normalizeHlsUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return trimmed
    return if (trimmed.contains(".m3u8", ignoreCase = true)) {
        trimmed
    } else {
        "${trimmed.trimEnd('/')}/index.m3u8"
    }
}

@OptIn(UnstableApi::class)
@Composable
fun LivestreamPlayer(
    modifier: Modifier = Modifier,
    streamUrl: String = DEFAULT_LIVESTREAM_URL,
    onExpandClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hlsUrl = remember(streamUrl) { normalizeHlsUrl(streamUrl) }

    var isBuffering by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var isManuallyPaused by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isFullscreen by remember { mutableStateOf(false) }

    val httpDataSourceFactory = remember {
        DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
            .setAllowCrossProtocolRedirects(true)
    }

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context)
            .build()
            .apply {
                volume = 0f
                playWhenReady = true
            }
    }

    val prepareStream: () -> Unit = remember(exoPlayer, httpDataSourceFactory, hlsUrl) {
        {
            if (hlsUrl.isBlank()) {
                isBuffering = false
                isPlaying = false
                errorMessage = "No livestream URL configured."
            } else {
                errorMessage = null
                isBuffering = true
                isManuallyPaused = false
                val mediaItem = MediaItem.Builder()
                    .setUri(hlsUrl)
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build()
                val mediaSource = HlsMediaSource.Factory(httpDataSourceFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem)
                exoPlayer.setMediaSource(mediaSource)
                exoPlayer.prepare()
                exoPlayer.playWhenReady = true
            }
        }
    }

    LaunchedEffect(hlsUrl) {
        prepareStream()
    }

    LaunchedEffect(isMuted) {
        exoPlayer.volume = if (isMuted) 0f else 1f
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING ||
                    playbackState == Player.STATE_IDLE
                if (playbackState == Player.STATE_READY) {
                    errorMessage = null
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing) {
                    isBuffering = false
                    errorMessage = null
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "HLS playback error for $hlsUrl: ${error.errorCodeName}", error)
                isBuffering = false
                isPlaying = false
                errorMessage = error.localizedMessage ?: "Unable to connect to livestream."
            }
        }

        exoPlayer.addListener(listener)

        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    exoPlayer.playWhenReady = false
                }
                Lifecycle.Event.ON_START -> {
                    if (!isManuallyPaused && errorMessage == null) {
                        if (exoPlayer.playbackState == Player.STATE_IDLE ||
                            exoPlayer.playbackState == Player.STATE_ENDED
                        ) {
                            exoPlayer.prepare()
                        }
                        exoPlayer.playWhenReady = true
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val togglePlayPause: () -> Unit = {
        if (exoPlayer.isPlaying || exoPlayer.playWhenReady) {
            isManuallyPaused = true
            exoPlayer.playWhenReady = false
        } else {
            isManuallyPaused = false
            if (errorMessage != null || exoPlayer.playbackState == Player.STATE_IDLE) {
                prepareStream()
            } else {
                exoPlayer.seekToDefaultPosition()
                exoPlayer.playWhenReady = true
            }
        }
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Black)
    ) {
        if (!isFullscreen) {
            LivestreamViewport(
                player = exoPlayer,
                isBuffering = isBuffering,
                isPlaying = isPlaying,
                isMuted = isMuted,
                isFullscreen = false,
                errorMessage = errorMessage,
                onTogglePlayPause = togglePlayPause,
                onToggleMute = { isMuted = !isMuted },
                onRetry = prepareStream,
                onToggleFullscreen = {
                    if (onExpandClick != null) {
                        onExpandClick()
                    } else {
                        isFullscreen = true
                    }
                }
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Playing in fullscreen",
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }

    if (isFullscreen) {
        Dialog(
            onDismissRequest = { isFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                LivestreamViewport(
                    player = exoPlayer,
                    isBuffering = isBuffering,
                    isPlaying = isPlaying,
                    isMuted = isMuted,
                    isFullscreen = true,
                    errorMessage = errorMessage,
                    onTogglePlayPause = togglePlayPause,
                    onToggleMute = { isMuted = !isMuted },
                    onRetry = prepareStream,
                    onToggleFullscreen = { isFullscreen = false }
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun LivestreamViewport(
    player: ExoPlayer,
    isBuffering: Boolean,
    isPlaying: Boolean,
    isMuted: Boolean,
    isFullscreen: Boolean,
    errorMessage: String?,
    onTogglePlayPause: () -> Unit,
    onToggleMute: () -> Unit,
    onRetry: () -> Unit,
    onToggleFullscreen: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        ContentFrame(
            player = player,
            modifier = Modifier.fillMaxSize(),
            surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
            contentScale = ContentScale.Fit
        )

        // Top-left LIVE indicator
        if (errorMessage == null) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) Color(0xFFE53935) else Color.Gray)
                )
                Text(
                    text = if (isPlaying) "LIVE" else if (isBuffering) "CONNECTING" else "PAUSED",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        // Loading overlay
        if (isBuffering && errorMessage == null) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    color = Color.White,
                    modifier = Modifier.size(32.dp),
                    strokeWidth = 3.dp
                )
                Text(
                    text = "Connecting to livestream...",
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // Error overlay
        if (errorMessage != null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.VideocamOff,
                    contentDescription = "Stream unavailable",
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.size(36.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Livestream unavailable",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = errorMessage,
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(onClick = onRetry) {
                    Text("Retry")
                }
            }
        }

        // Bottom-right player controls
        if (errorMessage == null) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OverlayControlButton(
                    onClick = onTogglePlayPause,
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause livestream" else "Play livestream"
                )

                OverlayControlButton(
                    onClick = onToggleMute,
                    imageVector = if (isMuted) {
                        Icons.AutoMirrored.Filled.VolumeOff
                    } else {
                        Icons.AutoMirrored.Filled.VolumeUp
                    },
                    contentDescription = if (isMuted) "Unmute livestream" else "Mute livestream"
                )

                OverlayControlButton(
                    onClick = onRetry,
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Reconnect livestream"
                )

                OverlayControlButton(
                    onClick = onToggleFullscreen,
                    imageVector = if (isFullscreen) {
                        Icons.Default.FullscreenExit
                    } else {
                        Icons.Default.Fullscreen
                    },
                    contentDescription = if (isFullscreen) "Exit fullscreen" else "Fullscreen"
                )
            }
        }
    }
}

@Composable
private fun OverlayControlButton(
    onClick: () -> Unit,
    imageVector: ImageVector,
    contentDescription: String
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.6f))
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}
