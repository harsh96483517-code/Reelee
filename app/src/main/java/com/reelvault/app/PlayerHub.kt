package com.reelvault.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer

/**
 * The ONE ExoPlayer of the app. The Reels screen draws it, PlaybackService (MediaSession) exposes the
 * very same instance to the notification / lock screen / Bluetooth, and PiP keeps showing it.
 * Nothing else ever builds a second player.
 */
@OptIn(UnstableApi::class)
object PlayerHub {
    @Volatile private var exo: ExoPlayer? = null

    /** Request currently loaded in the player; lets the UI re-attach after the app was minimized/locked. */
    @Volatile var active: PlayRequest? = null
    @Volatile var loaded: List<String> = emptyList()

    fun player(ctx: Context): ExoPlayer = exo ?: synchronized(this) {
        exo ?: ExoPlayer.Builder(ctx.applicationContext)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(2000, 8000, 500, 1000).build())
            .setHandleAudioBecomingNoisy(true)          // headphones unplugged -> pause
            .setWakeMode(C.WAKE_MODE_LOCAL)             // keep the CPU awake while playing with the screen off
            .build().apply {
                // handleAudioFocus = true: calls, other media apps and assistants pause / duck us correctly.
                setAudioAttributes(
                    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
                )
            }.also { exo = it }
    }

    fun isLoaded(uris: List<String>): Boolean {
        val p = exo ?: return false
        return loaded == uris && p.mediaItemCount == uris.size
    }

    val isPlaying: Boolean get() = exo?.isPlaying == true

    fun toggle() { exo?.let { if (it.isPlaying) it.pause() else it.play() } }

    /** In the background only the sound is needed: stop decoding video to save battery and memory. */
    fun setVideoEnabled(on: Boolean) {
        val p = exo ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !on).build()
    }

    /** Explicit close (back button, hide, app closed): stop sound, drop the notification, stop the service. */
    fun stopAndClear(ctx: Context) {
        exo?.run { pause(); stop(); clearMediaItems() }
        setVideoEnabled(true)
        loaded = emptyList(); active = null
        PlaybackLink.disconnect()
        runCatching { ctx.applicationContext.stopService(Intent(ctx.applicationContext, PlaybackService::class.java)) }
    }

    fun mediaItem(uri: String, e: VideoEntity?, artist: String): MediaItem {
        val title = e?.name?.substringBeforeLast('.')?.ifBlank { null }
            ?: Uri.decode(Uri.parse(uri).lastPathSegment ?: "Video").substringAfterLast('/').substringBeforeLast('.')
        return MediaItem.Builder().setUri(uri).setMediaId(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title).setArtist(artist.ifBlank { "ReelVault" })
                    .setArtworkUri(Uri.parse(uri))               // resolved to a thumbnail by ThumbBitmapLoader
                    .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO).setIsPlayable(true).build(),
            ).build()
    }
}
