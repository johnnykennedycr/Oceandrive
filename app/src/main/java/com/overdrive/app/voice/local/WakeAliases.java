package com.overdrive.app.voice.local;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Extra wake phrases besides "OverDrive". Each phrase is already tokenised with the English phone
 * set the bundled sherpa-onnx KWS model uses, so the engine can stream the lines while armed and
 * wake on them without a second acoustic model. Pure Java so the catalogue and line format can be
 * checked on the JVM.
 */
public final class WakeAliases {

    /** Keyword line tag; the engine treats a hit on this tag as a wake word. */
    public static final String TAG = "overdrive_a";
    public static final int MAX_SELECTED = 4;

    private static final String[][] ALIASES = {
            // id, label, ARPAbet phones (every token exists in assets/voice/kws/tokens.txt)
            {"ei_overdrive", "Ei / Hey OverDrive", "EY1 OW1 V ER0 D R AY1 V"},
            {"oi_overdrive", "Oi OverDrive", "OY1 OW1 V ER0 D R AY1 V"},
            {"ola_overdrive", "Ol\u00e1 OverDrive", "OW0 L AA1 OW1 V ER0 D R AY1 V"},
            {"ok_overdrive", "OK OverDrive", "OW2 K EY1 OW1 V ER0 D R AY1 V"},
            {"ei_assistente", "Ei Assistente", "EY1 AH0 S IY0 S T EH1 N CH IY0"},
            {"oi_assistente", "Oi Assistente", "OY1 AH0 S IY0 S T EH1 N CH IY0"},
            {"ei_ocean", "Ei Ocean", "EY1 OW1 SH AH0 N"},
            {"oi_ocean", "Oi Ocean", "OY1 OW1 SH AH0 N"},
            {"ei_carro", "Ei Carro", "EY1 K AA1 R OW0"},
            {"oi_carro", "Oi Carro", "OY1 K AA1 R OW0"},
            {"ei_jarvis", "Ei Jarvis", "EY1 JH AA1 R V IH0 S"},
            {"oi_jarvis", "Oi Jarvis", "OY1 JH AA1 R V IH0 S"},
    };

    private WakeAliases() {
    }

    public static List<String> ids() {
        List<String> out = new ArrayList<>(ALIASES.length);
        for (String[] alias : ALIASES) out.add(alias[0]);
        return Collections.unmodifiableList(out);
    }

    public static String label(String id) {
        int index = indexOf(id);
        return index < 0 ? "" : ALIASES[index][1];
    }

    public static boolean isId(String id) {
        return indexOf(id) >= 0;
    }

    private static int indexOf(String id) {
        if (id == null) return -1;
        for (int i = 0; i < ALIASES.length; i++) {
            if (ALIASES[i][0].equals(id)) return i;
        }
        return -1;
    }

    /** The selected ids in catalogue order, unknown ids dropped and duplicates collapsed. */
    public static List<String> clean(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return Collections.unmodifiableList(out);
        for (String[] alias : ALIASES) {
            if (out.size() >= MAX_SELECTED) break;
            if (raw.contains(alias[0])) out.add(alias[0]);
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Keyword lines ('/'-joined) for {@link LocalCommandSpotter}. Empty when no alias is selected.
     * Thresholds follow the catalog generator: short phrases need more evidence than long ones.
     */
    public static String keywordLines(List<String> selected) {
        List<String> clean = clean(selected);
        if (clean.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (String id : clean) {
            int index = indexOf(id);
            if (index < 0) continue;
            String tokens = ALIASES[index][2];
            int count = tokens.split("\\s+").length;
            float threshold = count <= 5 ? 0.30f : (count <= 9 ? 0.25f : 0.20f);
            if (out.length() > 0) out.append('/');
            out.append(tokens)
                    .append(" :2.0 #")
                    .append(String.format(Locale.US, "%.2f", threshold))
                    .append(" @")
                    .append(TAG);
        }
        return out.toString();
    }
}
