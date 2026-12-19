package com.overdrive.app.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.overdrive.app.voice.local.WakeAliases;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public class WakeAliasesTest {

    @Test
    public void everyAliasTokenExistsInTheKwsModel() throws Exception {
        Path tokens = locate("src/main/assets/voice/kws/tokens.txt");
        Set<String> known = new HashSet<>();
        for (String line : Files.readAllLines(tokens, StandardCharsets.UTF_8)) {
            int space = line.lastIndexOf(' ');
            if (space > 0) known.add(line.substring(0, space).trim());
        }
        for (String id : WakeAliases.ids()) {
            String lines = WakeAliases.keywordLines(Collections.singletonList(id));
            assertFalse(id, lines.isEmpty());
            String tokensPart = lines.substring(0, lines.indexOf(" :")).trim();
            for (String token : tokensPart.split("\\s+")) {
                assertTrue(id + " token " + token, known.contains(token));
            }
            assertTrue(id, lines.endsWith(" @" + WakeAliases.TAG));
        }
    }

    @Test
    public void cleanKeepsCatalogueOrderAndCapsTheSelection() {
        assertEquals(Arrays.asList("ei_overdrive", "oi_overdrive"),
                WakeAliases.clean(Arrays.asList("oi_overdrive", "unknown", "ei_overdrive")));
        assertEquals(WakeAliases.MAX_SELECTED, WakeAliases.clean(WakeAliases.ids()).size());
        assertTrue(WakeAliases.keywordLines(Collections.<String>emptyList()).isEmpty());
    }

    @Test
    public void configRoundTripsAndValidatesAliases() throws Exception {
        JSONObject patch = new JSONObject().put("wakeAliases",
                new JSONArray().put("ei_overdrive").put("oi_assistente"));
        JSONObject clean = VoiceAssistantConfig.validatedPatch(patch);
        VoiceAssistantConfig cfg = VoiceAssistantConfig.from(clean);
        assertEquals(Arrays.asList("ei_overdrive", "oi_assistente"), cfg.wakeAliases);
        assertEquals(cfg.wakeAliases, VoiceAssistantConfig.from(cfg.toJson()).wakeAliases);
        assertFalse(VoiceAssistantConfig.from(new JSONObject()).sameRuntimeShape(cfg));
        try {
            VoiceAssistantConfig.validatedPatch(new JSONObject().put("wakeAliases",
                    new JSONArray().put("not_a_wake_phrase")));
            fail("unknown phrase must be refused");
        } catch (IllegalArgumentException expected) {
        }
    }

    private static Path locate(String relative) {
        Path current = Paths.get("").toAbsolutePath();
        Path direct = current.resolve(relative);
        if (Files.exists(direct)) return direct;
        Path prefixed = current.resolve("app").resolve(relative);
        if (Files.exists(prefixed)) return prefixed;
        Path inside = current.resolve("src").resolve(relative.replaceFirst("^src/", ""));
        if (Files.exists(inside)) return inside;
        throw new AssertionError("Could not locate " + relative);
    }
}
