package com.overdrive.app.auth;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * The log-read token: one long random bearer the owner can hand to a helper
 * (their own assistant) so it can fetch the redacted daemon logs without a
 * browser session or the step-up prompt. Scope is enforced by the caller
 * (AuthMiddleware only ever asks about the two GET download routes); this
 * class only knows whether a presented token is the current one.
 *
 * Only the SHA-256 hash is stored, in an owner-only file next to the other
 * auth state (same pattern as {@link ShortcutTokens}); it is not part of the
 * config backup bundle. The clear token is returned once, at generation.
 * Generating again replaces it (the old one stops working at once); revoking
 * clears it. With nothing configured, every validation fails and the log
 * downloads keep their session + step-up behaviour.
 */
public final class LogReadToken {

    public static final String PREFIX = "odlog_";
    private static final int TOKEN_BYTES = 32;
    /** Granted reads per rolling hour; plenty for fetching a few daemons, caps abuse. */
    static final int MAX_READS_PER_HOUR = 120;
    private static final long READ_WINDOW_MS = 60L * 60L * 1000L;
    /** lastUsed is kept in memory on every use and written at most this often. */
    private static final long LAST_USED_PERSIST_MS = 10L * 60L * 1000L;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Writes the file owner-only; replaced in tests (the Android call isn't available there). */
    interface Chmod {
        void ownerOnly(String path) throws Exception;
    }

    static volatile String file = com.overdrive.app.util.ScratchRoot.path(".overdrive_log_read_token.json");
    static volatile Chmod chmod = path -> android.system.Os.chmod(path, 0600);

    // Guarded by LogReadToken.class.
    private static String storedHash;
    private static long createdAtMs;
    private static long lastUsedAtMs;
    private static long loadedMtime = -1L;
    private static long persistedLastUsedMs = 0L;
    private static final Deque<Long> grantedReads = new ArrayDeque<>();

    private LogReadToken() {}

    /**
     * A fresh token, replacing any current one, or null when it can't be saved
     * (the previous state is kept then: fail closed, never a token that works
     * only until the daemon restarts).
     */
    public static String generate() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        String token = PREFIX + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        synchronized (LogReadToken.class) {
            refreshLocked();
            String oldHash = storedHash;
            long oldCreated = createdAtMs;
            long oldUsed = lastUsedAtMs;
            storedHash = hashOf(token);
            createdAtMs = System.currentTimeMillis();
            lastUsedAtMs = 0L;
            if (!persistLocked()) {
                storedHash = oldHash;
                createdAtMs = oldCreated;
                lastUsedAtMs = oldUsed;
                return null;
            }
            return token;
        }
    }

    /** Revokes the token; false when none was configured or the change couldn't be saved. */
    public static boolean revoke() {
        synchronized (LogReadToken.class) {
            refreshLocked();
            if (storedHash == null) return false;
            String oldHash = storedHash;
            long oldCreated = createdAtMs;
            long oldUsed = lastUsedAtMs;
            storedHash = null;
            createdAtMs = 0L;
            lastUsedAtMs = 0L;
            if (!persistLocked()) {
                storedHash = oldHash;
                createdAtMs = oldCreated;
                lastUsedAtMs = oldUsed;
                return false;
            }
            return true;
        }
    }

    public static boolean isConfigured() {
        synchronized (LogReadToken.class) {
            refreshLocked();
            return storedHash != null;
        }
    }

    /** Status for the settings UI. Never contains the token or its hash. */
    public static JSONObject status() {
        synchronized (LogReadToken.class) {
            refreshLocked();
            JSONObject r = new JSONObject();
            try {
                r.put("configured", storedHash != null);
                r.put("createdAt", createdAtMs);
                r.put("lastUsedAt", lastUsedAtMs);
            } catch (Exception ignored) {}
            return r;
        }
    }

    /**
     * Whether {@code token} is the current log-read token. Constant-time hash
     * comparison; records the use (persisted at most every few minutes).
     */
    public static boolean validate(String token) {
        if (!looksLikeToken(token)) return false;
        synchronized (LogReadToken.class) {
            refreshLocked();
            if (!matches(storedHash, token)) return false;
            long now = System.currentTimeMillis();
            lastUsedAtMs = now;
            if (now - persistedLastUsedMs >= LAST_USED_PERSIST_MS) persistLocked();
            return true;
        }
    }

    /** Shape check only, so callers can tell "a log token was presented" from a session JWT. */
    public static boolean looksLikeToken(String token) {
        if (token == null || !token.startsWith(PREFIX)) return false;
        String body = token.substring(PREFIX.length());
        if (body.length() != 43) return false; // 32 bytes, base64url without padding
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    /** Base64url SHA-256 of the token; what is stored instead of the token itself. */
    static String hashOf(String token) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (Exception e) {
            return "";
        }
    }

    /** Pure comparison, unit-tested: null/empty stored hash never matches. */
    static boolean matches(String storedHash, String token) {
        if (storedHash == null || storedHash.isEmpty() || token == null) return false;
        String presented = hashOf(token);
        if (presented.isEmpty()) return false;
        return MessageDigest.isEqual(storedHash.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * One granted read against the hourly cap. Call once per download actually
     * served to the token, not per validation (a request is validated more
     * than once on its way through HttpServer).
     */
    public static boolean tryAcquireRead() {
        return tryAcquireRead(System.currentTimeMillis());
    }

    static boolean tryAcquireRead(long nowMs) {
        synchronized (LogReadToken.class) {
            while (!grantedReads.isEmpty() && nowMs - grantedReads.peekFirst() >= READ_WINDOW_MS) {
                grantedReads.pollFirst();
            }
            if (grantedReads.size() >= MAX_READS_PER_HOUR) return false;
            grantedReads.addLast(nowMs);
            return true;
        }
    }

    // A missing file means no token; an unreadable one keeps memory until it is next rewritten.
    private static void refreshLocked() {
        File f = new File(file);
        long mtime = f.exists() ? f.lastModified() : 0L;
        if (mtime == loadedMtime) return;
        if (mtime == 0L) {
            storedHash = null;
            createdAtMs = 0L;
            lastUsedAtMs = 0L;
            loadedMtime = 0L;
            return;
        }
        try {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new FileReader(f))) {
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
            }
            JSONObject o = new JSONObject(sb.toString());
            String hash = o.optString("h", "");
            long used = o.optLong("u", 0L);
            storedHash = hash.isEmpty() ? null : hash;
            createdAtMs = o.optLong("c", 0L);
            if (used > lastUsedAtMs) lastUsedAtMs = used;
            loadedMtime = mtime;
        } catch (Exception e) {
            loadedMtime = mtime;
        }
    }

    // Owner-only (0600), written whole then renamed in. No token configured
    // still writes the file (empty hash) so a revoke survives a restart and
    // can't be undone by an older copy reappearing.
    private static boolean persistLocked() {
        File f = new File(file);
        File tmp = new File(file + ".tmp");
        try {
            String content = new JSONObject().put("v", 1)
                    .put("h", storedHash == null ? "" : storedHash)
                    .put("c", createdAtMs).put("u", lastUsedAtMs).toString();
            tmp.delete();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                chmod.ownerOnly(tmp.getPath());
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                return false;
            }
            loadedMtime = f.lastModified();
            persistedLastUsedMs = Math.max(persistedLastUsedMs, lastUsedAtMs);
            return true;
        } catch (Exception e) {
            tmp.delete();
            return false;
        }
    }

    /** Test hook: forget the in-memory copy. */
    static void resetForTest() {
        synchronized (LogReadToken.class) {
            storedHash = null;
            createdAtMs = 0L;
            lastUsedAtMs = 0L;
            loadedMtime = -1L;
            persistedLastUsedMs = 0L;
            grantedReads.clear();
        }
    }
}
