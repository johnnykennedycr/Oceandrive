package com.overdrive.app.server;

import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.List;

/**
 * Loopback helpers for OceanLauncher (own-app callers only, checked by AuthMiddleware): reports
 * which phone projection receiver (Android Auto / CarPlay) currently has a task or activity on the
 * head unit, so the launcher can show it embedded instead of the map card.
 */
public final class LauncherStateApiHandler {

    private static final String[] CARPLAY = {
            "com.byd.carplay.ui", "com.ts.carplay.app"
    };
    private static final String[] ANDROID_AUTO = {
            "com.byd.androidauto", "com.google.android.projection.sink", "com.ts.androidauto.app"
    };

    private LauncherStateApiHandler() {}

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        int q = path.indexOf('?');
        String pathOnly = q >= 0 ? path.substring(0, q) : path;
        if (pathOnly.equals("/api/launcher/projection") && method.equals("GET")) {
            JSONObject r = new JSONObject();
            r.put("success", true);
            r.put("projection", detectProjection());
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (pathOnly.equals("/api/launcher/media") && method.equals("GET")) {
            JSONObject r = new JSONObject();
            r.put("success", true);
            JSONObject m = buildMedia();
            r.put("active", m != null);
            r.put("media", m != null ? m : JSONObject.NULL);
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (pathOnly.equals("/api/launcher/weather") && method.equals("GET")) {
            JSONObject r = new JSONObject();
            r.put("success", true);
            double lat = Double.NaN, lon = Double.NaN;
            boolean hasLoc = false;
            try {
                com.overdrive.app.monitor.GpsMonitor gps = com.overdrive.app.monitor.GpsMonitor.getInstance();
                if (gps != null && gps.hasLocation()) {
                    lat = gps.getLatitude();
                    lon = gps.getLongitude();
                    hasLoc = lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180
                            && !(lat == 0 && lon == 0);
                }
            } catch (Throwable ignored) {}
            r.put("hasLocation", hasLoc);
            if (hasLoc) {
                try {
                    com.overdrive.app.weather.WeatherTemperature.refreshForWidget(lat, lon, true);
                } catch (Throwable ignored) {}
            }
            try {
                com.overdrive.app.weather.WeatherForecast f =
                        com.overdrive.app.weather.WeatherTemperature.getCachedForecast();
                r.put("forecast", f != null ? f.toJson() : JSONObject.NULL);
            } catch (Throwable t) {
                r.put("forecast", JSONObject.NULL);
            }
            try {
                com.overdrive.app.weather.WeatherAir a =
                        com.overdrive.app.weather.WeatherTemperature.getCachedAir();
                r.put("air", a != null ? a.toJson() : JSONObject.NULL);
            } catch (Throwable t) {
                r.put("air", JSONObject.NULL);
            }
            try {
                r.put("status", com.overdrive.app.weather.WeatherTemperature.widgetStatus(hasLoc));
            } catch (Throwable t) {
                r.put("status", 4);
            }
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (pathOnly.equals("/api/launcher/vehicle") && method.equals("GET")) {
            JSONObject r = new JSONObject();
            r.put("success", true);
            try {
                com.overdrive.app.byd.BydVehicleData vd =
                        com.overdrive.app.byd.BydDataCollector.getInstance().getData();
                if (vd != null) {
                    if (!Double.isNaN(vd.steeringAngleDegrees)) r.put("steeringDeg", vd.steeringAngleDegrees);
                    if (vd.brakePercent != com.overdrive.app.byd.BydVehicleData.UNAVAILABLE)
                        r.put("brakePct", vd.brakePercent);
                    if (vd.accelPercent != com.overdrive.app.byd.BydVehicleData.UNAVAILABLE)
                        r.put("accelPct", vd.accelPercent);
                }
                com.overdrive.app.monitor.GpsMonitor gps = com.overdrive.app.monitor.GpsMonitor.getInstance();
                JSONObject loc = gps.getLocationJson();
                if (loc != null) {
                    if (loc.has("lat")) r.put("lat", loc.optDouble("lat"));
                    if (loc.has("lng")) r.put("lng", loc.optDouble("lng"));
                    if (loc.has("heading")) r.put("heading", loc.optDouble("heading"));
                    if (loc.has("speed")) r.put("speed", loc.optDouble("speed"));
                }
            } catch (Throwable t) {
                r.put("success", false);
            }
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        return false;
    }

    private static String detectProjection() {
        String out = run("dumpsys activity activities 2>/dev/null | grep -E "
                + "'com\\.byd\\.carplay\\.ui|com\\.byd\\.androidauto|com\\.google\\.android\\.projection\\.sink"
                + "|com\\.ts\\.carplay\\.app|com\\.ts\\.androidauto\\.app' | head -n 120");
        if (out == null || out.isEmpty()) return "none";
        boolean cp = matchesTask(out, CARPLAY);
        boolean aa = matchesTask(out, ANDROID_AUTO);
        if (cp) return "carplay";
        if (aa) return "androidauto";
        // Some receivers draw a window without an activity line in the task dump; check the
        // window dump too before reporting none.
        String wins = run("dumpsys window windows 2>/dev/null | grep -E "
                + "'com\\.byd\\.carplay\\.ui|com\\.byd\\.androidauto|com\\.google\\.android\\.projection\\.sink"
                + "|com\\.ts\\.carplay\\.app|com\\.ts\\.androidauto\\.app' | head -n 120");
        if (wins != null && !wins.isEmpty()) {
            for (String pkg : CARPLAY) if (wins.contains(pkg)) return "carplay";
            for (String pkg : ANDROID_AUTO) if (wins.contains(pkg)) return "androidauto";
        }
        return "none";
    }

    private static boolean matchesTask(String dump, String[] pkgs) {
        for (String line : dump.split("\n")) {
            boolean activityLine = line.contains("ActivityRecord{") || line.contains("Task{")
                    || line.contains("ResumedActivity") || line.contains("mFocusedApp")
                    || line.contains("mCurrentFocus") || line.contains("realActivity=");
            if (!activityLine) continue;
            for (String pkg : pkgs) {
                if (line.contains(pkg)) return true;
            }
        }
        return false;
    }

    private static volatile String lastMediaArtKey = "";
    private static volatile String lastMediaArtB64 = "";

    /**
     * The currently active media session (playing first, then a paused one with metadata), as the
     * launcher's Music card expects it. Runs in the daemon (shell UID has MEDIA_CONTENT_CONTROL), so
     * it sees every session on the head unit, including ones the launcher's notification listener
     * does not receive.
     */
    private static JSONObject buildMedia() {
        try {
            MediaSessionControl.Read read = MediaSessionControl.read(false);
            List<MediaController> controllers = read.controllers;
            if (controllers == null || controllers.isEmpty()) return null;
            long now = SystemClock.uptimeMillis();
            long nowElapsed = SystemClock.elapsedRealtime();
            MediaController best = null;
            MediaMetadata bestMd = null;
            PlaybackState bestPs = null;
            double bestScore = -1.0;
            for (int i = 0; i < controllers.size(); i++) {
                MediaController c = controllers.get(i);
                if (c == null) continue;
                MediaMetadata md = null;
                PlaybackState ps = null;
                try { md = c.getMetadata(); } catch (Throwable ignored) {}
                try { ps = c.getPlaybackState(); } catch (Throwable ignored) {}
                String title = mediaText(md, MediaMetadata.METADATA_KEY_TITLE);
                if (title == null) title = mediaText(md, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                boolean hasTitle = title != null;
                boolean playing = isPlaying(ps);
                double score = (playing ? 100.0 : 0.0) + (hasTitle ? 20.0 : 0.0) - i * 0.1;
                if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) score += 20.0;
                if (score > bestScore) {
                    bestScore = score;
                    best = c;
                    bestMd = md;
                    bestPs = ps;
                }
            }
            if (best == null || bestMd == null && !isPlaying(bestPs)) return null;
            String title = mediaText(bestMd, MediaMetadata.METADATA_KEY_TITLE);
            if (title == null) title = mediaText(bestMd, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            boolean playing = isPlaying(bestPs);
            if (title == null && !playing) return null;
            String artist = mediaText(bestMd, MediaMetadata.METADATA_KEY_ARTIST);
            if (artist == null) artist = mediaText(bestMd, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            if (artist == null) artist = mediaText(bestMd, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            String album = mediaText(bestMd, MediaMetadata.METADATA_KEY_ALBUM);
            String mediaId = mediaText(bestMd, MediaMetadata.METADATA_KEY_MEDIA_ID);
            long duration = -1L;
            if (bestMd != null && bestMd.containsKey(MediaMetadata.METADATA_KEY_DURATION)) {
                duration = bestMd.getLong(MediaMetadata.METADATA_KEY_DURATION);
            }
            String pkg = null;
            try { pkg = best.getPackageName(); } catch (Throwable ignored) {}
            String appName = null;
            if (pkg != null) {
                try {
                    android.content.Context ctx = com.overdrive.app.daemon.CameraDaemon.getAppContext();
                    if (ctx != null) {
                        android.content.pm.PackageManager pm = ctx.getPackageManager();
                        android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        appName = pm.getApplicationLabel(ai).toString();
                    }
                } catch (Throwable ignored) {}
            }
            long pos = bestPs != null ? bestPs.getPosition() : -1L;
            float speed = bestPs != null && bestPs.getPlaybackSpeed() > 0f ? bestPs.getPlaybackSpeed() : 1f;
            if (bestPs != null && bestPs.getState() == PlaybackState.STATE_PLAYING
                    && bestPs.getLastPositionUpdateTime() > 0L) {
                long dt = Math.max(0L, nowElapsed - bestPs.getLastPositionUpdateTime());
                pos += (long) (dt * speed);
                if (duration > 0 && pos > duration) pos = duration;
            }
            long actions = bestPs != null ? bestPs.getActions() : 0L;
            boolean canNext = actions == 0L || (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0L;
            boolean canPrev = actions == 0L || (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L;
            boolean bt = pkg != null && (pkg.contains("bluetooth")
                    || (appName != null && appName.toLowerCase(java.util.Locale.ROOT).contains("bluetooth")));
            String artB64 = encodeArt(bestMd, pkg, mediaId, title, album);
            JSONObject o = new JSONObject();
            o.put("title", title != null ? title : JSONObject.NULL);
            o.put("artist", artist != null ? artist : JSONObject.NULL);
            o.put("album", album != null ? album : JSONObject.NULL);
            o.put("package", pkg != null ? pkg : JSONObject.NULL);
            o.put("mediaId", mediaId != null ? mediaId : JSONObject.NULL);
            o.put("appName", appName != null ? appName : JSONObject.NULL);
            o.put("playing", playing);
            o.put("canNext", canNext);
            o.put("canPrev", canPrev);
            o.put("durationMs", duration);
            o.put("positionMs", pos);
            o.put("positionAtMs", now);
            o.put("speed", speed);
            o.put("isBluetooth", bt);
            o.put("artBase64", artB64 != null && !artB64.isEmpty() ? artB64 : JSONObject.NULL);
            return o;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String mediaText(MediaMetadata md, String key) {
        if (md == null) return null;
        String v = null;
        try { v = md.getString(key); } catch (Throwable ignored) {}
        if (v == null) return null;
        v = v.trim();
        return v.isEmpty() ? null : v;
    }

    private static boolean isPlaying(PlaybackState ps) {
        if (ps == null) return false;
        switch (ps.getState()) {
            case PlaybackState.STATE_PLAYING:
            case PlaybackState.STATE_BUFFERING:
            case PlaybackState.STATE_CONNECTING:
            case PlaybackState.STATE_FAST_FORWARDING:
            case PlaybackState.STATE_REWINDING:
            case PlaybackState.STATE_SKIPPING_TO_NEXT:
            case PlaybackState.STATE_SKIPPING_TO_PREVIOUS:
            case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
                return true;
            default:
                return false;
        }
    }

    private static String encodeArt(MediaMetadata md, String pkg, String mediaId, String title, String album) {
        String key = (pkg == null ? "" : pkg) + "|" + (mediaId == null ? "" : mediaId)
                + "|" + (title == null ? "" : title) + "|" + (album == null ? "" : album);
        if (key.equals(lastMediaArtKey)) return lastMediaArtB64;
        Bitmap art = null;
        if (md != null) {
            try { art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART); } catch (Throwable ignored) {}
            if (art == null) {
                try { art = md.getBitmap(MediaMetadata.METADATA_KEY_ART); } catch (Throwable ignored) {}
            }
            if (art == null) {
                try { art = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON); } catch (Throwable ignored) {}
            }
        }
        String out = "";
        if (art != null) {
            try {
                int max = 256;
                int w = art.getWidth();
                int h = art.getHeight();
                Bitmap scaled = art;
                if (w > max || h > max) {
                    float scale = Math.min(max / (float) w, max / (float) h);
                    scaled = Bitmap.createScaledBitmap(art, Math.max(1, Math.round(w * scale)),
                            Math.max(1, Math.round(h * scale)), true);
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, bos);
                byte[] bytes = bos.toByteArray();
                if (bytes.length > 0 && bytes.length <= 300_000) {
                    out = Base64.encodeToString(bytes, Base64.NO_WRAP);
                }
                if (scaled != art) scaled.recycle();
            } catch (Throwable ignored) {
            }
        }
        lastMediaArtKey = key;
        lastMediaArtB64 = out;
        return out;
    }

    private static String run(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                int n = 0;
                while ((line = r.readLine()) != null && n++ < 120) sb.append(line).append('\n');
            }
            p.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) p.destroy();
        }
    }
}
