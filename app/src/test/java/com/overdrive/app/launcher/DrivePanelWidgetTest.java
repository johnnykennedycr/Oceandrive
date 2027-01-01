package com.overdrive.app.launcher;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * The 3D hero left the home's default place for the Drive panel (speed, signed live kW, and the
 * lock/boot/windows keys), the space stays editable like any card, saved layouts migrate once,
 * and the blurred 3D backdrop is an off-by-default setting. Android-bound, so checked in source.
 */
public class DrivePanelWidgetTest {
    private static String read(String path) throws Exception {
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
    public void drivePanelIsACatalogCardWithTheThreeBodyKeys() throws Exception {
        String catalog = read("glasskit/src/main/java/com/overdrive/glasskit/card/CardCatalog.kt");
        assertTrue(catalog, catalog.contains("Kind(\"drivepanel\""));
        assertTrue(catalog, catalog.contains("face = ::DrivePanelFace"));
        String face = read("glasskit/src/main/java/com/overdrive/glasskit/card/VehicleControls.kt");
        assertTrue(face, face.contains("class DrivePanelFace(ctx: Context) : CtlFace(ctx)"));
        assertTrue(face, face.contains("intArrayOf(LOCK, BOOT, WINDOWS)"));
        // signed kW: consumption positive, regen/charging negative
        assertTrue(face, face.contains("if (k > 0) power.add('+')"));
    }

    @Test
    public void presetsAndSavedLayoutsLeaveTheHeroForTheDrivePanel() throws Exception {
        String settings = read("oceanlauncher/src/main/java/com/overdrive/launcher/LauncherSettings.kt");
        // no preset still places the hero (isHero's own definition aside)
        assertFalse(settings, settings.contains("p(\"p1\", \"@hero\""));
        assertFalse(settings, settings.contains("\"@scene\", 8"));
        assertTrue(settings, settings.contains("\"drivepanel\""));
        // one-time migration of saved layouts, persisted so re-adding the hero sticks
        assertTrue(settings, settings.contains("heroToDrive"));
        assertTrue(settings, settings.contains("if (it.isHero) it.copy(ref = \"drivepanel\")"));
    }

    @Test
    public void parkedFiguresRideTheSummaryCadence() throws Exception {
        String feed = read("oceanlauncher/src/main/java/com/overdrive/launcher/LauncherFeed.kt");
        assertTrue(feed, feed.contains("if (mode != DriveMode.DRIVE)"));
        assertTrue(feed, feed.contains("summaryPowerKw ?: Float.NaN"));
    }

    @Test
    public void blurredBackdropIsOffByDefaultAndNeverTakesTouches() throws Exception {
        String settings = read("oceanlauncher/src/main/java/com/overdrive/launcher/LauncherSettings.kt");
        assertTrue(settings, settings.contains("val car3dBackdrop: Boolean = false"));
        assertTrue(settings, settings.contains("shell.getBoolean(\"car3d_backdrop\", false)"));
        String activity = read("oceanlauncher/src/main/java/com/overdrive/launcher/OceanLauncherActivity.kt");
        assertTrue(activity, activity.contains("homeArea.addView(v, 0,"));
        assertTrue(activity, activity.contains("v.isClickable = false"));
        // the blur is a third-size render scaled back up, not a per-frame blur
        assertTrue(activity, activity.contains("hero.scaleX = 3f"));
        String customise = read("oceanlauncher/src/main/java/com/overdrive/launcher/LauncherCustomise.kt");
        assertTrue(customise, customise.contains("Carro 3D atrás dos cards"));
    }
}
