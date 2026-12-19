package com.reelvault.app

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * MediaSessionService around the shared ExoPlayer. Media3 turns it into a foreground service with a
 * media notification (title, artwork, previous / play-pause / next) while something is playing.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, PlayerHub.player(this))
            .setBitmapLoader(ThumbBitmapLoader(this))
            .setSessionActivity(open)
            .build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_notification)
        })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** App swiped away from recents = the user closed it: stop playback and remove the notification. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        PlayerHub.stopAndClear(this)      // pause, clear, drop notification
        stopSelf()
    }

    override fun onDestroy() {
        // The player belongs to PlayerHub, so only the session is released here.
        session?.release(); session = null
        super.onDestroy()
    }
}

/** A MediaController we only use to bind the service, so Media3 shows the notification when playback starts. */
@OptIn(UnstableApi::class)
object PlaybackLink {
    private var future: ListenableFuture<MediaController>? = null

    fun connect(ctx: Context) {
        if (future != null) return
        val app = ctx.applicationContext
        future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    }

    fun disconnect() {
        future?.let { MediaController.releaseFuture(it) }
        future = null
    }
}

/** Notification artwork = a frame of the video (the media item's artworkUri is the video itself). */
@OptIn(UnstableApi::class)
class ThumbBitmapLoader(private val ctx: Context) : BitmapLoader {
    private val exec = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())

    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = exec.submit(Callable {
        BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IllegalStateException("Could not decode artwork")
    })

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = exec.submit(Callable { thumbnail(uri) })

    private fun thumbnail(uri: Uri): Bitmap {
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { return ctx.contentResolver.loadThumbnail(uri, Size(512, 512), null) }
        }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val f = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: r.getFrameAtTime(0)
            return f ?: throw IllegalStateException("No frame")
        } finally { runCatching { r.release() } }
    }
}
