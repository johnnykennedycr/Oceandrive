package com.overdrive.app.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The log-read token: only its hash is stored, regenerating revokes the old
 * one, revoking clears it, and with nothing configured nothing validates.
 */
public class LogReadTokenTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static String repeat(String ch) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 43; i++) sb.append(ch);
        return sb.toString();
    }

    private String savedFile;
    private LogReadToken.Chmod savedChmod;

    @Before
    public void setUp() {
        savedFile = LogReadToken.file;
        savedChmod = LogReadToken.chmod;
        LogReadToken.file = new File(tmp.getRoot(), "log_read_token.json").getPath();
        LogReadToken.chmod = path -> { };
        LogReadToken.resetForTest();
    }

    @After
    public void tearDown() {
        LogReadToken.file = savedFile;
        LogReadToken.chmod = savedChmod;
        LogReadToken.resetForTest();
    }

    @Test
    public void nothingConfiguredValidatesNothing() {
        assertFalse(LogReadToken.isConfigured());
        assertFalse(LogReadToken.validate("odlog_" + repeat("A")));
        assertFalse(LogReadToken.validate(null));
        assertFalse(LogReadToken.revoke());
        assertFalse(LogReadToken.status().optBoolean("configured", true));
    }

    @Test
    public void generatedTokenValidatesAndOnlyItsHashIsStored() throws Exception {
        String token = LogReadToken.generate();
        assertNotNull(token);
        assertTrue(token.startsWith("odlog_"));
        assertEquals(6 + 43, token.length());
        assertTrue(LogReadToken.looksLikeToken(token));
        assertTrue(LogReadToken.isConfigured());
        assertTrue(LogReadToken.validate(token));
        assertFalse(LogReadToken.validate(token + "x"));
        assertFalse(LogReadToken.validate("odlog_" + repeat("B")));

        String stored = new String(Files.readAllBytes(new File(LogReadToken.file).toPath()),
                StandardCharsets.UTF_8);
        assertFalse("the clear token is on disk", stored.contains(token));
        assertTrue(stored.contains(LogReadToken.hashOf(token)));
        assertNotEquals(token, LogReadToken.hashOf(token));
        // Status never carries the token or its hash.
        String status = LogReadToken.status().toString();
        assertFalse(status.contains(token));
        assertFalse(status.contains(LogReadToken.hashOf(token)));
    }

    @Test
    public void regeneratingRevokesThePreviousTokenAtOnce() {
        String first = LogReadToken.generate();
        String second = LogReadToken.generate();
        assertNotNull(first);
        assertNotNull(second);
        assertNotEquals(first, second);
        assertFalse(LogReadToken.validate(first));
        assertTrue(LogReadToken.validate(second));
    }

    @Test
    public void revokeClearsItAndSurvivesAReload() {
        String token = LogReadToken.generate();
        assertTrue(LogReadToken.validate(token));
        assertTrue(LogReadToken.revoke());
        assertFalse(LogReadToken.isConfigured());
        assertFalse(LogReadToken.validate(token));
        // A fresh process reads the same file: still revoked, not resurrected.
        LogReadToken.resetForTest();
        assertFalse(LogReadToken.isConfigured());
        assertFalse(LogReadToken.validate(token));
    }

    @Test
    public void matchesIsExactAndFailsClosed() {
        String token = "odlog_" + repeat("C");
        assertTrue(LogReadToken.matches(LogReadToken.hashOf(token), token));
        assertFalse(LogReadToken.matches(LogReadToken.hashOf(token), "odlog_" + repeat("D")));
        assertFalse(LogReadToken.matches(null, token));
        assertFalse(LogReadToken.matches("", token));
        assertFalse(LogReadToken.matches(LogReadToken.hashOf(token), null));
        assertFalse(LogReadToken.looksLikeToken("odlog_short"));
        assertFalse(LogReadToken.looksLikeToken("Bearer odlog_" + repeat("C")));
        assertFalse(LogReadToken.looksLikeToken(null));
    }

    @Test
    public void grantedReadsAreCappedPerHour() {
        long now = 1_000_000_000L;
        for (int i = 0; i < LogReadToken.MAX_READS_PER_HOUR; i++) {
            assertTrue(LogReadToken.tryAcquireRead(now + i));
        }
        assertFalse(LogReadToken.tryAcquireRead(now + LogReadToken.MAX_READS_PER_HOUR));
        // An hour after the first read, the window has room again.
        assertTrue(LogReadToken.tryAcquireRead(now + 60L * 60L * 1000L + 1L));
    }

    @Test
    public void generateFailsClosedWhenItCannotBeSaved() {
        LogReadToken.chmod = path -> { throw new Exception("nope"); };
        assertNull(LogReadToken.generate());
        assertFalse(LogReadToken.isConfigured());
    }
}
