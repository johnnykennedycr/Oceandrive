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
 * The log-read token reaches only the two redacted-log downloads, by Bearer
 * header; managing it needs a real session plus the step-up lock, and the
 * session path keeps its step-up when no token is presented.
 */
public class LogReadTokenRoutesTest {

    @Test
    public void onlyTheLogDownloadsAcceptTheToken() {
        assertTrue(AuthMiddleware.isLogReadRoute("GET", "/api/logs/download"));
        assertTrue(AuthMiddleware.isLogReadRoute("GET", "/api/logs/download-all"));
        assertFalse(AuthMiddleware.isLogReadRoute("POST", "/api/logs/download"));
        assertFalse(AuthMiddleware.isLogReadRoute("GET", "/api/logs/download/"));
        assertFalse(AuthMiddleware.isLogReadRoute("GET", "/api/logs/available"));
        assertFalse(AuthMiddleware.isLogReadRoute("POST", "/api/logs/upload"));
        assertFalse(AuthMiddleware.isLogReadRoute("GET", "/api/logs/level"));
        assertFalse(AuthMiddleware.isLogReadRoute("POST", "/api/logs/level"));
        assertFalse(AuthMiddleware.isLogReadRoute("GET", "/api/logs/read-token"));
        assertFalse(AuthMiddleware.isLogReadRoute("POST", "/api/logs/read-token/generate"));
        assertFalse(AuthMiddleware.isLogReadRoute("POST", "/api/logs/read-token/revoke"));
        assertFalse(AuthMiddleware.isLogReadRoute("GET", "/status"));
        assertFalse(AuthMiddleware.isLogReadRoute(null, "/api/logs/download"));
        // No Bearer header, a query-string token, or a non-token bearer never authorizes.
        assertFalse(AuthMiddleware.isLogTokenAuthorized("GET", "/api/logs/download", null));
        assertFalse(AuthMiddleware.isLogTokenAuthorized("GET", "/api/logs/download", "odlog_abc"));
        assertFalse(AuthMiddleware.isLogTokenAuthorized("GET", "/api/logs/download", "Bearer abc.def.ghi"));
        assertFalse(AuthMiddleware.isLogTokenAuthorized("POST", "/api/logs/upload",
                "Bearer odlog_" + "A" + "A"));
    }

    @Test
    public void wiringKeepsManagementBehindASessionAndStepUp() throws Exception {
        String server = read("app/src/main/java/com/overdrive/app/server/HttpServer.java");
        assertTrue(server.contains(
                "boolean logTokenAuthorized = AuthMiddleware.isLogTokenAuthorized(method, pathOnly, authHeader);"));
        assertTrue(server.contains("|| AuthMiddleware.isLogTokenAuthorized(method, pathOnly, authHeader)"));
        // Management is in the JWT-only set, so the token can't manage itself
        // and loopback alone is not enough either.
        assertTrue(server.contains("|| pathOnly.equals(\"/api/logs/read-token\")"));
        assertTrue(server.contains("|| pathOnly.startsWith(\"/api/logs/read-token/\");"));

        String api = read("app/src/main/java/com/overdrive/app/server/LogsApiHandler.java");
        assertTrue(api.contains(
                "StepUpGate.requireWhenEnabled(\"logs\", Messages.get(\"stepup.create_log_read_token\"), out)"));
        assertTrue(api.contains(
                "StepUpGate.requireWhenEnabled(\"logs\", Messages.get(\"stepup.revoke_log_read_token\"), out)"));
        // Token reads are rate-capped and audited distinctly; the token is never logged.
        assertTrue(api.contains("LogReadToken.tryAcquireRead()"));
        assertTrue(api.contains("\" via=\" + (viaToken ? \"log-token\" : \"session\")"));
        assertFalse(api.contains("log(token"));
        assertFalse(api.contains("log(\"Log read token \" + token"));
    }

    @Test
    public void sessionDownloadsKeepTheirStepUp() throws Exception {
        String api = read("app/src/main/java/com/overdrive/app/server/LogsApiHandler.java");
        // The step-up is skipped only on the token branch, never removed.
        assertTrue(api.contains(
                "} else if (!StepUpGate.requireWhenEnabled(\"logs\", Messages.get(\"stepup.download_logs\"), out)) return;"));
    }

    @Test
    public void theStepUpPromptsHaveTheirOwnText() throws Exception {
        JSONObject en = new JSONObject(read("app/src/main/assets/server-i18n/en.json"));
        assertTrue(en.getJSONObject("stepup").getString("create_log_read_token").length() > 0);
        assertTrue(en.getJSONObject("stepup").getString("revoke_log_read_token").length() > 0);
        assertTrue(en.getJSONObject("errors").getString("log_read_token_unavailable").length() > 0);
        JSONObject pt = new JSONObject(read("app/src/main/assets/server-i18n/pt-BR.json"));
        assertTrue(pt.getJSONObject("stepup").getString("create_log_read_token").length() > 0);
        assertTrue(pt.getJSONObject("stepup").getString("revoke_log_read_token").length() > 0);
    }

    @Test
    public void theDiagnosticsUiOffersTheToken() throws Exception {
        String about = read("app/src/main/assets/web/local/about.html");
        assertTrue(about.contains("id=\"diagReadToken\""));
        assertTrue(about.contains("send-logs.js?v=11"));
        String js = read("app/src/main/assets/web/shared/send-logs.js");
        assertTrue(js.contains("/api/logs/read-token/' + action"));
        JSONObject en = new JSONObject(read("app/src/main/assets/web/i18n/en.json"));
        assertTrue(en.getJSONObject("logs").getString("read_token_title").length() > 0);
        JSONObject pt = new JSONObject(read("app/src/main/assets/web/i18n/pt-BR.json"));
        assertTrue(pt.getJSONObject("logs").getString("read_token_title").length() > 0);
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
