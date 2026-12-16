package com.overdrive.launcher

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Notification listener that exposes the active media session (title, artist, cover) and
 * transport controls (previous / play-pause / next) to OceanLauncherActivity.
 */
class MediaNowService : NotificationListenerService() {

    companion object {
        const val ACTION_REFRESH = "com.overdrive.launcher.MEDIA_REFRESH"
        private const val ACTION_PRESS = "com.overdrive.launcher.MEDIA_PRESS"
        private const val EXTRA_WHAT = "what"

        @Volatile
        var latest: MediaSnapshot? = null

        fun requestRefresh(context: Context) {
            try {
                context.startService(Intent(context, MediaNowService::class.java).setAction(ACTION_REFRESH))
            } catch (_: Throwable) {
            }
        }

        fun press(context: Context, what: String) {
            try {
                val i = Intent(context, MediaNowService::class.java)
                    .setAction(ACTION_PRESS)
                    .putExtra(EXTRA_WHAT, what)
                context.startService(i)
            } catch (_: Throwable) {
            }
        }
    }

    data class MediaSnapshot(
        val title: String?,
        val artist: String?,
        val art: Bitmap?,
        val playing: Boolean,
        val canNext: Boolean,
        val canPrev: Boolean,
        val album: String? = null,
        val durationMs: Long = -1L,
        val positionMs: Long = -1L,
        val positionAtMs: Long = 0L,
        val speed: Float = 1f,
        val pkg: String? = null,
        val mediaId: String? = null,
        val appName: String? = null,
        val isBluetooth: Boolean = false
    )

    private var controller: MediaController? = null
    @Volatile private var lastPicture: Bitmap? = null

    private val sessionManager: MediaSessionManager
        get() = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager

    override fun onListenerConnected() {
        super.onListenerConnected()
        refresh()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return
        val extras = sbn.notification.extras
        val picture = extras.get(Notification.EXTRA_PICTURE) as? Bitmap
        if (picture != null) lastPicture = picture
        val token = extras.get(Notification.EXTRA_MEDIA_SESSION) as? MediaSession.Token
        if (token != null) {
            attach(MediaController(this, token))
        } else {
            refresh()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        refresh()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PRESS -> when (intent.getStringExtra(EXTRA_WHAT)) {
                "next" -> controller?.transportControls?.skipToNext()
                "prev" -> controller?.transportControls?.skipToPrevious()
                "toggle" -> {
                    val c = controller ?: return START_STICKY
                    val s = c.playbackState
                    if (s != null && s.isActive) {
                        if (s.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
                        else c.transportControls.play()
                    }
                }
            }
            ACTION_REFRESH -> refresh()
        }
        return START_STICKY
    }

    private fun refresh() {
        val sessions = try {
            sessionManager.getActiveSessions(ComponentName(this, MediaNowService::class.java))
        } catch (_: Throwable) {
            emptyList()
        }
        val c = sessions.firstOrNull { it.playbackState != null } ?: sessions.firstOrNull()
        attach(c)
    }

    private fun attach(c: MediaController?) {
        controller = c
        if (c == null) {
            publish(null)
            return
        }
        c.registerCallback(object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                publish(snapshot(c))
            }

            override fun onPlaybackStateChanged(state: PlaybackState?) {
                publish(snapshot(c))
            }
        })
        publish(snapshot(c))
    }

    private fun snapshot(c: MediaController): MediaSnapshot {
        val md = c.metadata
        val s = c.playbackState
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: lastPicture
        val playing = s != null && s.state == PlaybackState.STATE_PLAYING
        val canNext = s == null || (s.actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L
        val canPrev = s == null || (s.actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L
        val pkg = try { c.packageName } catch (_: Throwable) { null }
        val appName = try {
            val pm = packageManager
            val ai = pm.getApplicationInfo(pkg ?: "", 0)
            pm.getApplicationLabel(ai).toString()
        } catch (_: Throwable) { null }
        val bt = pkg != null && (pkg.contains("bluetooth", true) || appName?.contains("bluetooth", true) == true)
        return MediaSnapshot(
            md?.getString(MediaMetadata.METADATA_KEY_TITLE),
            md?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            art,
            playing,
            canNext,
            canPrev,
            album = md?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: -1L,
            positionMs = s?.position ?: -1L,
            positionAtMs = android.os.SystemClock.uptimeMillis(),
            speed = s?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            pkg = pkg,
            mediaId = md?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
            appName = appName,
            isBluetooth = bt
        )
    }

    private fun publish(snap: MediaSnapshot?) {
        latest = snap
        try {
            sendBroadcast(Intent(ACTION_REFRESH).setPackage(packageName))
        } catch (_: Throwable) {
        }
    }
}
