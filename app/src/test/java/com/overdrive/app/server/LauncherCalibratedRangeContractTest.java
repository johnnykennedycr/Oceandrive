package com.overdrive.app.server;

import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * The learned (personalised) range rides the launcher summary, and the bar
 * keeps the last good value through a transient null from widgets/values.
 */
public class LauncherCalibratedRangeContractTest {

    @Test
    public void summaryCarriesCalibratedKm() throws Exception {
        String core = read("app/src/main/java/com/overdrive/app/server/LauncherApiHandler.java");
        assertTrue(core.contains("o.put(\"calibratedKm\""));
        assertTrue(core.contains("getRangeEstimator()"));
    }

    @Test
    public void barAndHomeReadSummaryAndKeepLastGood() throws Exception {
        String bar = read("oceanlauncher/src/main/java/com/overdrive/launcher/SystemBarController.kt");
        assertTrue(bar.contains("optDouble(\"calibratedKm\""));
        assertTrue(bar.contains("readTimeout = 6000"));
        String feed = read("oceanlauncher/src/main/java/com/overdrive/launcher/LauncherFeed.kt");
        assertTrue(feed.contains("\"calibratedKm\""));
        assertTrue(feed.contains("?: calibratedRangeKm"));
    }

    private static String read(String relativePath) throws Exception {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }
}
