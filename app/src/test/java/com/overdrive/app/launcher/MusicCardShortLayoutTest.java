package com.overdrive.app.launcher;

import static com.overdrive.app.config.SourceTextForTest.body;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * The charging grid's short 3-column music card stranded its transport over the progress line, and
 * pausing from that card restarted the launcher. Android-bound, so checked in the source: a short
 * card never takes the stacked layout, the narrow short layout shares its bottom row between
 * progress and transport, and a media press can never throw out of the service unlogged.
 */
public class MusicCardShortLayoutTest {
    private static final String MUSIC = "glasskit/src/main/java/com/overdrive/glasskit/card/MusicCard.kt";
    private static final String SERVICE = "oceanlauncher/src/main/java/com/overdrive/launcher/MediaNowService.kt";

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
    public void shortCardNeverStacks() throws Exception {
        String layout = body(read(MUSIC), "private fun layoutCard()");
        int gate = layout.indexOf("avail < 140f * u");
        int wide = layout.indexOf("layoutWideShort(avail)");
        int bottom = layout.indexOf("layoutShortBottom(avail)");
        int stack = layout.indexOf("st.solve(");
        assertTrue(layout, gate >= 0 && wide > gate && bottom > gate && stack > bottom);
    }

    @Test
    public void shortBottomRowKeepsProgressClearOfTransport() throws Exception {
        String bottom = body(read(MUSIC), "private fun layoutShortBottom(avail: Float)");
        int transport = bottom.indexOf("ctl[0].set(");
        int area = bottom.indexOf("val areaR = ctl[0].left - 14f * u");
        assertTrue(bottom, transport >= 0 && area > transport);
        assertTrue(bottom, bottom.contains("showTimes = showTrack &&"));
    }

    @Test
    public void mediaPressCannotThrowOutOfTheService() throws Exception {
        String service = read(SERVICE);
        String press = body(service, "private fun pressNow(what: String)");
        assertTrue(press, press.contains("c.transportControls.pause()"));
        assertTrue(press, press.contains("Log.w(TAG, \"play/pause on the local session failed"));
        String start = body(service, "override fun onStartCommand(");
        assertTrue(start, start.contains("Log.e(TAG, \"media press '$what' failed; falling back to core\", e)"));
        String refresh = body(service, "private fun refreshNow()");
        assertTrue(refresh, refresh.contains("Log.e(TAG, \"media refresh failed\", e)"));
    }
}
