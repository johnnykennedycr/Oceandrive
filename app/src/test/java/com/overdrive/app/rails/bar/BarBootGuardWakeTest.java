package com.overdrive.app.rails.bar;

import static com.overdrive.app.config.SourceTextForTest.body;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * The wake restore behind the cut screen at ACC-on: a DiLink 3 wakes from quickboot without rebooting, so the
 * boot_count gate alone never restored BYD's bar and the last session's overscan stayed until core started.
 * Android-bound, so checked in the source: a wake restores only while core is not up, and the restore writes
 * only what still differs from BYD's original settings.
 */
public class BarBootGuardWakeTest {
    private static final String GUARD = "app/src/main/java/com/overdrive/app/rails/bar/BarBootGuard.java";
    private static final String RECEIVER = "app/src/main/java/com/overdrive/app/receiver/BootReceiver.kt";

    private static String read(String path) throws Exception {
        // Unit tests run from the app module dir; the paths above are repo-root relative.
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 6 && current != null; depth++, current = current.getParent()) {
            Path candidate = current.resolve(path);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + path);
    }

    @Test
    public void repeatBootBroadcastIsAWakeNotASkip() throws Exception {
        String onBoot = body(read(GUARD), "public static void onBoot(Context context)");
        int sameBoot = onBoot.indexOf("prefs.getInt(\"boot\", -2) == boot");
        int wake = onBoot.indexOf("onWake(context, \"quickboot wake\")");
        assertTrue(onBoot, sameBoot >= 0 && wake > sameBoot);
    }

    @Test
    public void wakeRestoresOnlyWhileCoreIsNotUp() throws Exception {
        String onWake = body(read(GUARD), "public static void onWake(Context context, String why)");
        int alive = onWake.indexOf("if (coreAlive()) return;");
        int restore = onWake.indexOf("restore(app, false, why)");
        assertTrue(onWake, alive >= 0 && restore > alive);
        String coreAlive = body(read(GUARD), "private static boolean coreAlive()");
        assertTrue(coreAlive, coreAlive.contains("RailsBroker.get().coreRails()"));
        assertTrue(coreAlive, coreAlive.contains("isBinderAlive()"));
    }

    @Test
    public void accOnWakesTheGuardBeforeTheDebounce() throws Exception {
        String receiver = read(RECEIVER);
        int wake = receiver.indexOf("BarBootGuard.onWake(context, \"ACC-on wake\")");
        int debounce = receiver.indexOf("Debounce rapid restarts");
        assertTrue(receiver, wake >= 0 && debounce > wake);
        assertTrue(receiver, receiver.contains("\"com.byd.action.ACC_ON\" || action == \"com.byd.action.IGN_ON\""));
    }

    @Test
    public void restoreWritesOnlyWhatStillDiffers() throws Exception {
        String restore = body(read(GUARD), "static boolean restore(Context context, boolean onlyIfStillOurs, String why)");
        assertTrue(restore, restore.contains("!java.util.Objects.equals(original, now)"));
        assertTrue(restore, restore.contains("if (!overscanIs(context, r))"));
        assertTrue(restore, restore.contains("return wrote;"));
    }
}
