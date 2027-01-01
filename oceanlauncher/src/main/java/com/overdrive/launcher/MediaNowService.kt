package com.overdrive.launcher

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Notification listener that exposes the active media session (title, artist, cover) and
 * transport controls (previous / play-pause / next) to OceanLauncherActivity. Ranks all active
 * media sessions, keeps callbacks on them, and falls back to media notification extras for
 * projected players (Android Auto / CarPlay) whose session is remote or short-lived.
 */
class MediaNowService : NotificationListenerService() {

    companion object {
        private const val TAG = "OceanMedia"
        const val ACTION_REFRESH = "com.overdrive.launcher.MEDIA_REFRESH"
        private const val ACTION_PRESS = "com.overdrive.launcher.MEDIA_PRESS"
        private const val EXTRA_WHAT = "what"

        private val KNOWN_MEDIA_PACKAGES = setOf(
            "com.byd.androidauto", "com.google.android.projection.sink", "com.ts.androidauto.app",
            "com.google.android.projection.gearhead", "com.byd.carplay.ui", "com.ts.carplay.app",
            "com.spotify.music", "com.google.android.apps.youtube.music", "com.vivid.music.byd",
            "com.byd.music", "com.netease.cloudmusic", "com.tencent.qqmusic", "com.kugou.android",
            "com.android.bluetooth", "com.byd.bt", "com.byd.bluetooth"
        )

        private val main = Handler(Looper.getMainLooper())
        private val lock = Any()

        @Volatile
        var latest: MediaSnapshot? = null

        private var localLatest: MediaSnapshot? = null
        private var coreLatest: MediaSnapshot? = null

        fun requestRefresh(context: Context) {
            try {
                context.startService(Intent(context, MediaNowService::class.java).setAction(ACTION_REFRESH))
            } catch (e: Throwable) {
                Log.w(TAG, "media refresh request failed", e)
            }
        }

        /** True when the press reached the service; false (logged) when it could not even start. */
        fun press(context: Context, what: String): Boolean {
            return try {
                val i = Intent(context, MediaNowService::class.java)
                    .setAction(ACTION_PRESS)
                    .putExtra(EXTRA_WHAT, what)
                context.startService(i)
                true
            } catch (e: Throwable) {
                Log.e(TAG, "media press '$what' could not reach the service", e)
                false
            }
        }

        /** Snapshot from core's /api/launcher/media (daemon shell UID sees every media session). */
        fun applyCore(snap: MediaSnapshot?) {
            synchronized(lock) {
                coreLatest = snap
                publishMergedLocked()
            }
        }

        private fun publishLocal(snap: MediaSnapshot?) {
            synchronized(lock) {
                localLatest = snap
                publishMergedLocked()
            }
        }

        private fun choose(local: MediaSnapshot?, core: MediaSnapshot?): MediaSnapshot? {
            if (local == null) return core?.copy(viaCore = true)
            if (core == null) return local
            val localHas = !local.title.isNullOrBlank()
            val coreHas = !core.title.isNullOrBlank()
            // Core's daemon sees real sessions and playback state; a local notification-only
            // fallback must not shadow it with a stale title or an "ongoing" flag.
            if (!local.fromSession && (coreHas || core.playing)) return core.copy(viaCore = true)
            if (localHas && (!coreHas || local.playing || !core.playing)) return local
            if (coreHas && (!localHas || core.playing)) return core.copy(viaCore = true)
            return when {
                local.playing -> local
                core.playing -> core.copy(viaCore = true)
                localHas -> local
                coreHas -> core.copy(viaCore = true)
                else -> local
            }
        }

        private fun publishMergedLocked() {
            val chosen = choose(localLatest, coreLatest)
            val old = latest
            if (sameMedia(old, chosen)) return
            latest = chosen
            try {
                val ctx = AppContextHolder.context
                if (ctx != null) {
                    ctx.sendBroadcast(Intent(ACTION_REFRESH).setPackage(ctx.packageName))
                }
            } catch (_: Throwable) {
            }
        }

        private fun sameMedia(a: MediaSnapshot?, b: MediaSnapshot?): Boolean {
            if (a === b) return true
            if (a == null || b == null) return false
            return a.title == b.title && a.artist == b.artist && a.album == b.album &&
                a.playing == b.playing && a.canNext == b.canNext && a.canPrev == b.canPrev &&
                a.durationMs == b.durationMs && a.pkg == b.pkg && a.mediaId == b.mediaId &&
                a.appName == b.appName && a.isBluetooth == b.isBluetooth && a.viaCore == b.viaCore &&
                a.fromSession == b.fromSession && a.art === b.art &&
                a.positionMs == b.positionMs && a.positionAtMs == b.positionAtMs
        }
    }

    /** Keeps the application context for broadcasts made from static helpers. */
    internal object AppContextHolder {
        @Volatile var context: Context? = null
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
        val isBluetooth: Boolean = false,
        val viaCore: Boolean = false,
        /** True when built from a real MediaController session (not only a notification). */
        val fromSession: Boolean = false
    )

    private var controller: MediaController? = null
    private val controllerCallbacks = HashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private val notificationMeta = HashMap<String, MediaSnapshot>()
    private val notificationArt = HashMap<String, Bitmap>()
    private val notifiedTokens = HashSet<MediaSession.Token>()
    @Volatile private var lastPicture: Bitmap? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var refreshScheduled = false

    private val pendingRefresh = Runnable {
        refreshScheduled = false
        refreshNow()
    }

    private val sessionManager: MediaSessionManager
        get() = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager

    override fun onCreate() {
        super.onCreate()
        AppContextHolder.context = applicationContext
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        for ((_, pair) in controllerCallbacks) {
            try { pair.first.unregisterCallback(pair.second) } catch (_: Throwable) {}
        }
        controllerCallbacks.clear()
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        AppContextHolder.context = applicationContext
        scheduleRefresh(0L)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        scheduleRefresh(250L)
    }

    @Suppress("DEPRECATION")
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            onNotificationPostedInner(sbn)
        } catch (e: Throwable) {
            Log.e(TAG, "media notification handling failed", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun onNotificationPostedInner(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val extras = sbn.notification.extras
        val picture = extras.get(Notification.EXTRA_PICTURE) as? Bitmap
        if (picture != null) {
            lastPicture = picture
            notificationArt[pkg] = picture
        }
        val token = extras.get(Notification.EXTRA_MEDIA_SESSION) as? MediaSession.Token
        if (token != null) {
            notifiedTokens.add(token)
            tryOfferController(MediaController(this, token))
        }
        val fallback = parseNotification(sbn, pkg, picture)
        synchronized(notificationMeta) {
            if (fallback != null) notificationMeta[pkg] = fallback else {
                // A media notification of this package can drop its media extras while paused;
                // keep the last one only if it is still a media notification.
                if (isMediaNotification(sbn, pkg, token)) notificationMeta.remove(pkg)
            }
        }
        scheduleRefresh(80L)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        try {
            onNotificationRemovedInner(sbn)
        } catch (e: Throwable) {
            Log.e(TAG, "media notification removal handling failed", e)
        }
    }

    private fun onNotificationRemovedInner(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        val pkg = sbn?.packageName ?: return
        synchronized(notificationMeta) {
            notificationMeta.remove(pkg)
            notificationArt.remove(pkg)
        }
        scheduleRefresh(120L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PRESS -> {
                val what = intent.getStringExtra(EXTRA_WHAT) ?: "toggle"
                // A projected player's session can die between the tap and here; a dead binder
                // must fall back to the core, never take the launcher process down with it.
                try {
                    pressNow(what)
                } catch (e: Throwable) {
                    Log.e(TAG, "media press '$what' failed; falling back to core", e)
                    coreAction(when (what) {
                        "next" -> "next"
                        "prev" -> "previous"
                        else -> if (latest?.playing == true) "pause" else "play"
                    })
                }
            }
            ACTION_REFRESH -> scheduleRefresh(0L)
            else -> scheduleRefresh(0L)
        }
        return START_STICKY
    }

    private fun pressNow(what: String) {
        val viaCore = latest?.viaCore == true
        val c = if (viaCore) null else controller
        when (what) {
            "next" -> {
                if (c != null) {
                    try { c.transportControls.skipToNext() } catch (e: Throwable) {
                        Log.w(TAG, "skipToNext failed; falling back to core", e); coreAction("next")
                    }
                } else coreAction("next")
            }
            "prev" -> {
                if (c != null) {
                    try { c.transportControls.skipToPrevious() } catch (e: Throwable) {
                        Log.w(TAG, "skipToPrevious failed; falling back to core", e); coreAction("previous")
                    }
                } else coreAction("previous")
            }
            "toggle" -> {
                var sent = false
                if (c != null) {
                    try {
                        val s = c.playbackState
                        if (s != null && s.isActive) {
                            if (s.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
                            else c.transportControls.play()
                            sent = true
                        }
                    } catch (e: Throwable) {
                        Log.w(TAG, "play/pause on the local session failed; falling back to core", e)
                    }
                }
                if (!sent) coreAction(if (latest?.playing == true) "pause" else "play")
            }
            else -> Log.w(TAG, "unknown media press '$what'")
        }
    }

    private fun coreAction(action: String) {
        Thread {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("http://127.0.0.1:8080/api/vehicle/media").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1500
                    readTimeout = 2500
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                val body = JSONObject().put("target", "media_session").put("action", action).toString()
                val bytes = body.toByteArray(Charsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
                val code = try { conn.responseCode } catch (e: Throwable) {
                    Log.w(TAG, "core media '$action' gave no response", e); -1
                }
                if (code !in 200..299) Log.w(TAG, "core media '$action' answered HTTP $code")
            } catch (e: Throwable) {
                Log.w(TAG, "core media '$action' failed", e)
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
            scheduleRefresh(250L)
        }.apply { isDaemon = true }.start()
    }

    private fun scheduleRefresh(delayMs: Long) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (delayMs <= 0L) {
                mainHandler.removeCallbacks(pendingRefresh)
                refreshScheduled = false
                refreshNow()
            } else {
                mainHandler.removeCallbacks(pendingRefresh)
                refreshScheduled = true
                mainHandler.postDelayed(pendingRefresh, delayMs)
            }
        } else {
            mainHandler.post {
                mainHandler.removeCallbacks(pendingRefresh)
                if (delayMs <= 0L) {
                    refreshScheduled = false
                    refreshNow()
                } else {
                    refreshScheduled = true
                    mainHandler.postDelayed(pendingRefresh, delayMs)
                }
            }
        }
    }

    private fun tryOfferController(c: MediaController) {
        val token = try { c.sessionToken } catch (_: Throwable) { return }
        if (controllerCallbacks.containsKey(token)) return
        val cb = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                scheduleRefresh(80L)
            }

            override fun onPlaybackStateChanged(state: PlaybackState?) {
                scheduleRefresh(80L)
            }

            override fun onSessionDestroyed() {
                scheduleRefresh(80L)
            }
        }
        try {
            c.registerCallback(cb, mainHandler)
            controllerCallbacks[token] = c to cb
        } catch (_: Throwable) {
        }
    }

    private fun refreshNow() {
        // A refresh runs right after a press (the player reposts its notification and state);
        // a bad session or notification must log and skip, not kill the launcher.
        try {
            refreshNowInner()
        } catch (e: Throwable) {
            Log.e(TAG, "media refresh failed", e)
        }
    }

    private fun refreshNowInner() {
        val sessions = try {
            sessionManager.getActiveSessions(ComponentName(this, MediaNowService::class.java))
        } catch (_: Throwable) {
            emptyList()
        }
        val activeTokens = HashSet<MediaSession.Token>()
        // Register callbacks on every active session so a change on any player re-ranks promptly.
        for (session in sessions) {
            val token = try { session.sessionToken } catch (_: Throwable) { null } ?: continue
            activeTokens.add(token)
            tryOfferController(session)
        }
        // Drop callbacks for sessions that are no longer active and were not left by a
        // notification token that might still be delivering metadata.
        val it = controllerCallbacks.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (!activeTokens.contains(entry.key) && !notifiedTokens.contains(entry.key)) {
                try { entry.value.first.unregisterCallback(entry.value.second) } catch (_: Throwable) {}
                it.remove()
            }
        }
        notifiedTokens.retainAll { token ->
            activeTokens.contains(token) || controllerCallbacks.containsKey(token)
        }

        var best: MediaSnapshot? = null
        var bestController: MediaController? = null
        var bestScore = -1.0
        var order = 0
        val candidates = ArrayList<MediaController>(sessions.size + controllerCallbacks.size)
        candidates.addAll(sessions)
        for ((token, pair) in controllerCallbacks) {
            if (!activeTokens.contains(token)) candidates.add(pair.first)
        }
        for (c in candidates) {
            val snap = snapshot(c)
            val title = snap.title
            val hasTitle = !title.isNullOrBlank()
            val state = try { c.playbackState } catch (_: Throwable) { null }
            var score = (if (snap.playing) 100.0 else 0.0) + (if (hasTitle) 20.0 else 0.0) - order * 0.1
            if (state != null && state.state == PlaybackState.STATE_PLAYING) score += 20.0
            if (state == null && !snap.playing && hasTitle) score += 1.0
            if (score > bestScore && (hasTitle || snap.playing)) {
                bestScore = score
                best = snap
                bestController = c
            }
            order++
        }
        val fallback = synchronized(notificationMeta) {
            var chosen: MediaSnapshot? = null
            var chosenScore = -1.0
            for ((pkg, snap) in notificationMeta) {
                if (snap.title.isNullOrBlank()) continue
                var score = 20.0 + (if (snap.playing) 80.0 else 0.0)
                if (pkg in KNOWN_MEDIA_PACKAGES && (pkg.contains("androidauto") || pkg.contains("projection")
                        || pkg.contains("carplay"))) score += 5.0
                if (score > chosenScore) {
                    chosenScore = score
                    chosen = snap
                }
            }
            chosen
        }
        if (fallback != null && fallbackScore(fallback) > bestScore) {
            best = fallback
            bestController = null
        }
        controller = bestController
        publishLocal(best)
    }

    private fun fallbackScore(snap: MediaSnapshot): Double {
        var score = 20.0 + (if (snap.playing) 80.0 else 0.0)
        if (snap.pkg != null && (snap.pkg.contains("androidauto") || snap.pkg.contains("projection")
                || snap.pkg.contains("carplay"))) score += 5.0
        return score
    }

    private fun snapshot(c: MediaController): MediaSnapshot {
        val md = try { c.metadata } catch (_: Throwable) { null }
        val s = try { c.playbackState } catch (_: Throwable) { null }
        val pkg = try { c.packageName } catch (_: Throwable) { null }
        val fallback = if (pkg != null) synchronized(notificationMeta) { notificationMeta[pkg] } else null
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: (if (pkg != null) notificationArt[pkg] else null)
            ?: fallback?.art
            ?: lastPicture
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: fallback?.title
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: fallback?.artist
        val album = md?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: fallback?.album
        val playing = if (s != null) s.state == PlaybackState.STATE_PLAYING else fallback?.playing == true
        val canNext = if (s != null) (s.actions == 0L || (s.actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L)
            else fallback?.canNext ?: true
        val canPrev = if (s != null) (s.actions == 0L || (s.actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L)
            else fallback?.canPrev ?: true
        val appName = try {
            val name = pkg ?: fallback?.pkg
            val pm = packageManager
            val ai = pm.getApplicationInfo(name ?: "", 0)
            pm.getApplicationLabel(ai).toString()
        } catch (_: Throwable) { fallback?.appName }
        val bt = pkg != null && (pkg.contains("bluetooth", true) || appName?.contains("bluetooth", true) == true)
        return MediaSnapshot(
            title,
            artist,
            art,
            playing,
            canNext,
            canPrev,
            album = album,
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: fallback?.durationMs ?: -1L,
            positionMs = s?.position ?: -1L,
            positionAtMs = android.os.SystemClock.uptimeMillis(),
            speed = s?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            pkg = pkg ?: fallback?.pkg,
            mediaId = md?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID) ?: fallback?.mediaId,
            appName = appName,
            isBluetooth = bt,
            fromSession = s != null || md != null
        )
    }

    private fun isMediaNotification(sbn: StatusBarNotification, pkg: String, token: MediaSession.Token?): Boolean {
        val n = sbn.notification
        val extras = n.extras
        if (token != null) return true
        if (n.category == Notification.CATEGORY_TRANSPORT) return true
        if (extras.containsKey("android.mediaSession") || extras.containsKey("android.mediaTitle")
            || extras.containsKey("android.mediaArtist")) return true
        return pkg in KNOWN_MEDIA_PACKAGES && !extras.getCharSequence(Notification.EXTRA_TITLE).isNullOrBlank()
    }

    @Suppress("DEPRECATION")
    private fun parseNotification(sbn: StatusBarNotification, pkg: String, picture: Bitmap?): MediaSnapshot? {
        val n = sbn.notification
        val extras = n.extras
        val token = extras.get(Notification.EXTRA_MEDIA_SESSION) as? MediaSession.Token
        if (!isMediaNotification(sbn, pkg, token)) return null
        fun text(key: String): String? = extras.getCharSequence(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val title = text(Notification.EXTRA_TITLE) ?: text("android.mediaTitle") ?: text("android.title")
            ?: return null
        val artist = text("android.mediaArtist") ?: text(Notification.EXTRA_TEXT)
            ?: text(Notification.EXTRA_SUB_TEXT)?.takeIf { it != title }
        val album = text("android.mediaAlbum")
            ?: text(Notification.EXTRA_SUB_TEXT)?.takeIf { it != artist && it != title }
        val art = picture ?: extras.get(Notification.EXTRA_PICTURE) as? Bitmap
            ?: extras.get(Notification.EXTRA_LARGE_ICON_BIG) as? Bitmap
        val ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val appName = try {
            val pm = packageManager
            val ai = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(ai).toString()
        } catch (_: Throwable) { null }
        val bt = pkg.contains("bluetooth", true) || appName?.contains("bluetooth", true) == true
        return MediaSnapshot(
            title = title,
            artist = artist,
            art = art,
            playing = ongoing,
            canNext = true,
            canPrev = true,
            album = album,
            pkg = pkg,
            appName = appName,
            isBluetooth = bt,
            positionAtMs = android.os.SystemClock.uptimeMillis()
        )
    }
}
