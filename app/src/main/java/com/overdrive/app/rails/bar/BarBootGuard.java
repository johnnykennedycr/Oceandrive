package com.overdrive.app.rails.bar;

import android.content.Context;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.IBinder;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;

import com.overdrive.app.rails.broker.RailsBroker;
import com.overdrive.app.util.ScratchRoot;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;

/**
 * Boot-time safety net for BYD's bar, in the main app's process. policy_control and display 0's overscan survive a
 * reboot, so a bar that was up when the head unit lost power would leave the car without any bar until core starts
 * and our bar draws again. At boot, before core runs, this puts BYD's original settings back from core's journal; core
 * hides them again once our bar's first frame is on screen. The same restore runs on a wake (quickboot/ACC-on) when
 * core is not up: a DiLink 3 wakes without rebooting, so boot_count never changes and the boot restore alone would
 * leave the screen cut until core starts. Needs WRITE_SECURE_SETTINGS (the daemon grants it).
 */
public final class BarBootGuard {
    private static final String TAG = "BarBootGuard";
    /** Long enough for a live core to re-register if this process just started; short next to core's start delay. */
    private static final long WAKE_WAIT_MS = 2_500L;

    private BarBootGuard() {}

    /**
     * Boot broadcast, before the receiver starts core: restore BYD's bar when core's journal says it was left hidden.
     * Once per boot (the boot receiver hears several boot actions). A repeat broadcast with the same boot_count is a
     * quickboot wake, not a boot: that goes through {@link #onWake}, which only restores while core is not up.
     */
    public static void onBoot(Context context) {
        try {
            int boot = Settings.Global.getInt(context.getContentResolver(), "boot_count", -1);
            android.content.SharedPreferences prefs = context.createDeviceProtectedStorageContext()
                    .getSharedPreferences("bar_boot_guard", Context.MODE_PRIVATE);
            if (boot >= 0 && prefs.getInt("boot", -2) == boot) {
                onWake(context, "quickboot wake");
                return;
            }
            prefs.edit().putInt("boot", boot).apply();
            restore(context, false, "boot");
        } catch (Throwable t) {
            Log.w(TAG, "boot restore skipped: " + t);
        }
    }

    /**
     * Wake broadcast (quickboot/ACC-on/IGN-on): restore BYD's bar from core's journal when core is not up to manage
     * it, so the screen is whole during core's start delay instead of cut by the last session's overscan. A live
     * core owns the bar and is never restored over: it registers its rails before it brings the bar up, and
     * re-registers when this process restarts, hence the short wait before deciding. Never blocks the caller.
     */
    public static void onWake(Context context, String why) {
        Context app = context.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(WAKE_WAIT_MS);
            } catch (InterruptedException e) {
                return;
            }
            if (coreAlive()) return;
            restore(app, false, why);
        }, "OverDriveBarWakeGuard");
        t.setDaemon(true);
        t.start();
    }

    /** Core registered its rails and the binder is alive: core owns the bar. */
    private static boolean coreAlive() {
        IBinder rails = RailsBroker.get().coreRails();
        return rails != null && rails.isBinderAlive();
    }

    /**
     * Puts BYD's original settings back from core's journal when it says they were left hidden. With
     * {@code onlyIfStillOurs}, only while policy_control still holds the value core applied (nobody, not even the
     * dead-man's switch, has restored it yet). Returns whether it wrote anything.
     */
    static boolean restore(Context context, boolean onlyIfStillOurs, String why) {
        try {
            File f = ScratchRoot.file("bar/journal.json");
            if (!f.isFile()) {
                Log.i(TAG, why + ": no bar journal at " + f + "; nothing to restore");
                return false;
            }
            JSONObject j = new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            if (!j.optBoolean("held", false)) {
                Log.i(TAG, why + ": BYD's bar was not left hidden");
                return false;
            }
            boolean policyTouched = j.optBoolean("policyTouched", false);
            if (onlyIfStillOurs) {
                // Only hide mode can leave a car without any bar; and only while core's value is still in force.
                if (!policyTouched) return false;
                String applied = j.isNull("policyApplied") ? null : j.optString("policyApplied", null);
                String now = Settings.Global.getString(context.getContentResolver(), BarSystem.POLICY_CONTROL);
                if (applied == null || !applied.equals(now)) return false;
            }
            boolean wrote = false;
            if (policyTouched) {
                String original = j.isNull("policyOriginal") ? null : j.optString("policyOriginal", null);
                String now = Settings.Global.getString(context.getContentResolver(), BarSystem.POLICY_CONTROL);
                if (!java.util.Objects.equals(original, now)) {
                    Settings.Global.putString(context.getContentResolver(), BarSystem.POLICY_CONTROL, original);
                    wrote = true;
                }
            }
            if (j.optBoolean("overscanTouched", false)) {
                JSONArray a = j.optJSONArray("overscanOriginal");
                Rect r = a != null && a.length() == 4 ? new Rect(a.optInt(0), a.optInt(1), a.optInt(2), a.optInt(3))
                        : new Rect();
                if (!overscanIs(context, r)) {
                    BarSystem.setOverscan(0, r);
                    wrote = true;
                }
            }
            if (wrote) {
                Log.i(TAG, "BYD's bar restored (" + why + "); core hides it again once our bar is drawn");
            } else {
                Log.i(TAG, why + ": BYD's bar already restored; nothing to write");
            }
            return wrote;
        } catch (Throwable t) {
            Log.w(TAG, why + ": restore skipped: " + t);
            return false;
        }
    }

    /** Display 0's overscan already reads {@code r}. Unreadable counts as not equal, so the restore still writes. */
    private static boolean overscanIs(Context context, Rect r) {
        try {
            DisplayManager dm = context.getSystemService(DisplayManager.class);
            Display display = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
            if (display == null) return false;
            Rect now = new Rect();
            BarSystem.overscanOf(display, now);
            return now.equals(r);
        } catch (Throwable t) {
            return false;
        }
    }
}
