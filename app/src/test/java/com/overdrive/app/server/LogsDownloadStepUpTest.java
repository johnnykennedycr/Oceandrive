package com.overdrive.app.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.json.JSONObject;
import org.junit.Test;

/**
 * Downloading a daemon log works over the tunnel (the owner retrieving their own
 * redacted log from their phone), so public mode no longer blocks it; with the
 * step-up lock on it asks for Face ID or fingerprint first, like backup export.
 * Uploading a log stays blocked in public mode.
 */
public class LogsDownloadStepUpTest {

    private static final String GATE =
            "StepUpGate.requireWhenEnabled(\"logs\", Messages.get(\"stepup.download_logs\"), out)";

    @Test
    public void downloadAsksForStepUpBeforeReadingTheLog() throws Exception {
        String api = read("app/src/main/java/com/overdrive/app/server/LogsApiHandler.java");
        int download = api.indexOf("private static void handleDownload(");
        int gate = api.indexOf(GATE, download);
        int read = api.indexOf("LogUploader.readRedactedForSupport(logPath)", download);
        assertTrue("download is not gated", download > 0 && gate > download);
        assertTrue("the log is read before the step-up check", read > gate);
    }

    @Test
    public void downloadAllAsksForStepUpBeforeReadingAnyLog() throws Exception {
        String api = read("app/src/main/java/com/overdrive/app/server/LogsApiHandler.java");
        int downloadAll = api.indexOf("private static void handleDownloadAll(");
        int gate = api.indexOf(GATE, downloadAll);
        int read = api.indexOf("LogUploader.readRedactedForSupport(", downloadAll);
        assertTrue("download-all is not gated", downloadAll > 0 && gate > downloadAll);
        assertTrue("a log is read before the step-up check", read > gate);
    }

    @Test
    public void downloadsAreNotBlockedInPublicModeButUploadIs() throws Exception {
        String api = read("app/src/main/java/com/overdrive/app/server/LogsApiHandler.java");
        int download = api.indexOf("private static void handleDownload(");
        int downloadAll = api.indexOf("private static void handleDownloadAll(");
        int upload = api.indexOf("private static void handleUpload(");
        assertTrue(download > 0 && downloadAll > download && upload > downloadAll);
        // The audit line may read isPublicMode(); the block may not come back.
        assertFalse("download blocks public mode again",
                api.substring(download, upload).contains("errors.update_disabled_in_public_mode"));
        assertTrue("upload no longer blocks public mode",
                api.substring(upload).contains("CameraDaemon.isPublicMode()"));
    }

    @Test
    public void grantedDownloadsAreLogged() throws Exception {
        String api = read("app/src/main/java/com/overdrive/app/server/LogsApiHandler.java");
        assertTrue(api.contains("Log download granted: daemon=\" + safeDaemon"));
        assertTrue(api.contains("Log download granted: daemon=all"));
    }

    @Test
    public void theStepUpPromptHasItsOwnText() throws Exception {
        JSONObject en = new JSONObject(read("app/src/main/assets/server-i18n/en.json"));
        assertTrue(en.getJSONObject("stepup").getString("download_logs").length() > 0);
        JSONObject pt = new JSONObject(read("app/src/main/assets/server-i18n/pt-BR.json"));
        assertTrue(pt.getJSONObject("stepup").getString("download_logs").length() > 0);
        // The web page's global fetch wrapper turns the 428 into the confirm sheet for GETs too.
        String auth = read("app/src/main/assets/web/shared/auth.js");
        assertTrue(auth.contains("if (status === 428 && code === 'step_up_required') {"));
        assertTrue("no sheet title for the logs gate", auth.contains("logs: 'Download daemon logs?'"));
    }

    @Test
    public void theConfirmSheetNamesTheDownloadInEveryLocaleThatHasStepUpText() throws Exception {
        Path dir = locate("app/src/main/assets/web/i18n");
        int checked = 0;
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                if (!p.toString().endsWith(".json")) continue;
                JSONObject stepup = new JSONObject(new String(Files.readAllBytes(p), StandardCharsets.UTF_8))
                        .optJSONObject("stepup");
                if (stepup == null || !stepup.has("confirm_backup")) continue;
                assertTrue(p.getFileName() + " has no stepup.confirm_logs",
                        stepup.optString("confirm_logs", "").length() > 0);
                checked++;
            }
        }
        assertTrue(checked > 1);
    }

    private static Path locate(String relativePath) {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 6 && current != null; depth++, current = current.getParent()) {
            Path candidate = current.resolve(relativePath);
            if (Files.exists(candidate)) return candidate;
        }
        throw new AssertionError("Missing " + relativePath);
    }

    private static String read(String relativePath) throws Exception {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 6 && current != null; depth++, current = current.getParent()) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relativePath);
    }
}
