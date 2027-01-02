package com.overdrive.launcher

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import com.overdrive.glasskit.card.CardStyle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

// ── Modes & theme choices (wire names follow OverDrive Launcher's stored config) ────────────────────────────

enum class DriveMode(val wire: String, val label: String) {
    PARK("park", "Estacionado"),
    DRIVE("drive", "Direção"),
    CHARGING("charging", "Carregando");

    companion object {
        fun fromWire(s: String?): DriveMode = entries.firstOrNull { it.wire == s } ?: PARK
    }
}

enum class Family(val wire: String, val label: String) {
    GLASS("glass", "Glass"),
    CLEAR("clear", "Clear")
}

enum class ThemeChoice(val wire: String, val label: String, val about: String) {
    GLASS("glass", "Glass", "Noite e dia · padrão"),
    GLASS_DAY("day", "Glass Day", "Porcelana · sempre claro"),
    CLEAR("clear", "Clear", "Mínimo · claro, foco na direção"),
    AUTO("auto", "Auto", "Noite / dia pelo carro")
}

enum class DayNightChoice(val wire: String, val label: String) {
    AUTO("auto", "Automático"), DAY("day", "Dia"), NIGHT("night", "Noite")
}

enum class FontChoice(val wire: String, val label: String, val about: String) {
    BARLOW("barlow", "Barlow", "Instrumento · padrão"),
    CONDENSED("condensed", "Barlow Cond.", "Números compactos"),
    ROUNDED("rounded", "Nunito", "Arredondado · interface suave")
}

enum class CornerChoice(val wire: String, val label: String, val scale: Float) {
    SHARP("sharp", "Sharp", 0.42f),
    SOFT("soft", "Soft", 1.0f),
    ROUND("round", "Round", 1.38f)
}

enum class MotionChoice(val wire: String, val label: String, val speed: Float) {
    CALM("calm", "Calmo", 1.3f),
    STANDARD("standard", "Padrão", 1.0f),
    LIVELY("lively", "Vivo", 0.82f)
}

enum class GlassStyle(val wire: String, val label: String) {
    FROSTED("frosted", "Frosted"), LENS("lens", "Lens")
}

enum class WallpaperChoice(val wire: String, val label: String, val about: String) {
    STUDIO("studio", "Studio", "Seu carro na plataforma giratória"),
    PHOTO("photo", "Sua foto", "Sua foto com vidro fosco"),
    ANIMATED("animated", "Animado", "Uma cena que se move devagar")
}

enum class AccentChoice(val wire: String, val label: String, val color: Int) {
    MINT("mint", "Menta", 0xFF5DDBB6.toInt()),
    SKY("sky", "Azul", 0xFF58B9FF.toInt()),
    AMBER("amber", "Âmbar", 0xFFFFB347.toInt()),
    CORAL("coral", "Coral", 0xFFFF7452.toInt()),
    VIOLET("violet", "Violeta", 0xFFB676FF.toInt()),
    SILVER("silver", "Prata", 0xFFE8E8EC.toInt()),
    PAINT("paint", "Cor do carro", 0xFFE8E8EC.toInt()),
    COLOUR("colour", "Personalizada", 0xFF5DDBB6.toInt())
}

// ── Layout model (12×6 grid, park / drive / charging per theme family) ──────────────────────────────────────

data class Cells(val col: Int, val row: Int, val w: Int, val h: Int) {
    val endCol: Int get() = col + w
    val endRow: Int get() = row + h
    fun valid(): Boolean = col >= 0 && row >= 0 && w >= 1 && h >= 1 && endCol <= 12 && endRow <= 6
    fun overlaps(o: Cells): Boolean = col < o.endCol && o.col < endCol && row < o.endRow && o.row < endRow
    fun span(): com.overdrive.glasskit.GlassSpan = com.overdrive.glasskit.GlassSpan(w, h)
    fun toJson(): JSONObject = JSONObject().put("c", col).put("y", row).put("w", w).put("h", h)
    companion object {
        fun fromJson(o: JSONObject) = Cells(o.optInt("c", -1), o.optInt("y", -1), o.optInt("w", 0), o.optInt("h", 0))
    }
}

data class Placement(
    val id: String,
    val ref: String,
    val cells: Cells,
    val config: Map<String, String> = emptyMap()
) {
    val isSpecial: Boolean get() = ref.startsWith("@")
    val isHero: Boolean get() = ref == "@hero" || ref == "@scene"
    val isPane: Boolean get() = ref.startsWith("@pane:")
    val isCardKind: Boolean get() = !isSpecial
    fun style(): CardStyle {
        val glass = config["glass"]?.let { it != "off" } ?: true
        val weight = when (config["weight"]) {
            "light" -> CardStyle.Weight.LIGHT
            "bold" -> CardStyle.Weight.BOLD
            else -> CardStyle.Weight.REGULAR
        }
        val align = when (config["align"]) {
            "centre", "center" -> CardStyle.Align.CENTRE
            "right" -> CardStyle.Align.RIGHT
            else -> CardStyle.Align.LEFT
        }
        return CardStyle(
            glass = glass,
            weight = weight,
            align = align,
            date = config["date"] != "hide",
            amPm = config["ampm"] != "hide",
            accent = config["colour"] == "accent"
        )
    }
    fun withStyle(style: CardStyle): Placement {
        val m = LinkedHashMap(config)
        m["glass"] = if (style.glass) "on" else "off"
        m["weight"] = when (style.weight) {
            CardStyle.Weight.LIGHT -> "light"; CardStyle.Weight.BOLD -> "bold"; else -> "regular"
        }
        m["align"] = when (style.align) {
            CardStyle.Align.CENTRE -> "centre"; CardStyle.Align.RIGHT -> "right"; else -> "left"
        }
        m["date"] = if (style.date) "show" else "hide"
        m["ampm"] = if (style.amPm) "show" else "hide"
        m["colour"] = if (style.accent) "accent" else "ink"
        return copy(config = m)
    }
    fun toJson(): JSONObject {
        val o = JSONObject().put("i", id).put("r", ref).put("c", cells.col).put("y", cells.row)
            .put("w", cells.w).put("h", cells.h)
        if (config.isNotEmpty()) o.put("cfg", JSONObject(config))
        return o
    }
    companion object {
        fun fromJson(o: JSONObject): Placement? {
            val ref = o.optString("r", "")
            if (ref.isEmpty()) return null
            val id = o.optString("i", "").ifEmpty { "cv" }
            val cells = Cells.fromJson(o)
            if (!cells.valid()) return null
            val cfg = LinkedHashMap<String, String>()
            o.optJSONObject("cfg")?.let { j ->
                val keys = j.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    cfg[k] = j.optString(k)
                }
            }
            return Placement(id, ref, cells, cfg)
        }
    }
}

data class Layout(
    val items: List<Placement>,
    val cols: FloatArray? = null,
    val rows: FloatArray? = null
) {
    fun canPlace(cells: Cells, ignoreId: String? = null): Boolean {
        if (!cells.valid()) return false
        for (p in items) {
            if (ignoreId != null && p.id == ignoreId) continue
            if (p.cells.overlaps(cells)) return false
        }
        return true
    }

    /** First free spot scanning rows then columns, with an optional preferred span. */
    fun firstFree(w: Int, h: Int): Cells? {
        val ww = w.coerceIn(1, 12)
        val hh = h.coerceIn(1, 6)
        for (r in 0..(6 - hh)) for (c in 0..(12 - ww)) {
            val cell = Cells(c, r, ww, hh)
            if (canPlace(cell)) return cell
        }
        return null
    }

    /** Best free spot for adding a widget, shrinking its span if the full one does not fit. */
    fun bestFree(preferredW: Int, preferredH: Int): Cells? {
        for (h in preferredH downTo 2) for (w in preferredW downTo 2) {
            firstFree(w, h)?.let { return it }
        }
        return null
    }

    fun hasRef(ref: String): Boolean = items.any { it.ref == ref }

    fun with(item: Placement): Layout {
        val next = items.filterNot { it.id == item.id } + item
        return copy(items = next)
    }

    fun replace(item: Placement): Layout = copy(items = items.map { if (it.id == item.id) item else it })

    fun remove(id: String): Layout = copy(items = items.filterNot { it.id == id })

    fun find(id: String): Placement? = items.firstOrNull { it.id == id }

    fun toJson(): JSONObject {
        val o = JSONObject()
        val arr = JSONArray()
        for (p in items) arr.put(p.toJson())
        o.put("items", arr)
        cols?.let { a -> o.put("cols", JSONArray().also { j -> a.forEach { j.put(it.toDouble()) } }) }
        rows?.let { a -> o.put("rows", JSONArray().also { j -> a.forEach { j.put(it.toDouble()) } }) }
        return o
    }

    companion object {
        val EMPTY = Layout(emptyList())
        fun fromJson(o: JSONObject?): Layout {
            if (o == null) return EMPTY
            val arr = o.optJSONArray("items") ?: JSONArray()
            val items = ArrayList<Placement>(arr.length())
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { p -> Placement.fromJson(p)?.let { items.add(it) } }
            val cols = floatArray(o.optJSONArray("cols"))
            val rows = floatArray(o.optJSONArray("rows"))
            return Layout(items, cols, rows)
        }
        private fun floatArray(a: JSONArray?): FloatArray? {
            if (a == null || a.length() == 0) return null
            val out = FloatArray(a.length()) { i ->
                val v = a.optDouble(i, 1.0).toFloat()
                if (v > 0f && !v.isNaN() && !v.isInfinite()) v else 1f
            }
            return if (out.all { it == out[0] }) null else out
        }
    }
}

data class LayoutSet(val park: Layout, val drive: Layout, val charging: Layout) {
    fun get(mode: DriveMode): Layout = when (mode) {
        DriveMode.PARK -> park; DriveMode.DRIVE -> drive; DriveMode.CHARGING -> charging
    }
    fun with(mode: DriveMode, layout: Layout): LayoutSet = when (mode) {
        DriveMode.PARK -> copy(park = layout)
        DriveMode.DRIVE -> copy(drive = layout)
        DriveMode.CHARGING -> copy(charging = layout)
    }
    fun toJson(): JSONObject = JSONObject()
        .put("park", park.toJson()).put("drive", drive.toJson()).put("charging", charging.toJson())
    companion object {
        fun fromJson(o: JSONObject?): LayoutSet {
            if (o == null) return Presets.defaultSet(Family.GLASS)
            return LayoutSet(
                Layout.fromJson(o.optJSONObject("park")),
                Layout.fromJson(o.optJSONObject("drive")),
                Layout.fromJson(o.optJSONObject("charging"))
            )
        }
    }
}

data class SavedLayout(val id: String, val name: String, val at: Long, val set: LayoutSet) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("at", at).put("set", set.toJson())
    companion object {
        fun fromJson(o: JSONObject): SavedLayout? {
            val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
            val set = o.optJSONObject("set") ?: return null
            return SavedLayout(id, o.optString("name", id), o.optLong("at", 0L), LayoutSet.fromJson(set))
        }
    }
}

data class FamilyDoc(
    val active: LayoutSet,
    val presetId: String?,
    val saved: List<SavedLayout> = emptyList()
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("preset", presetId ?: JSONObject.NULL)
        o.put("active", active.toJson())
        val arr = JSONArray()
        for (s in saved) arr.put(s.toJson())
        o.put("saved", arr)
        return o
    }
    companion object {
        fun fromJson(o: JSONObject?, family: Family): FamilyDoc {
            val def = Presets.defaultFor(family)
            if (o == null) return FamilyDoc(def.set, def.id)
            val preset = if (o.isNull("preset")) null else o.optString("preset").takeIf { it.isNotEmpty() }
            val active = o.optJSONObject("active")?.let { LayoutSet.fromJson(it) } ?: def.set
            val saved = ArrayList<SavedLayout>()
            o.optJSONArray("saved")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { SavedLayout.fromJson(it)?.let { s -> if (saved.size < 6) saved.add(s) } }
                }
            }
            return FamilyDoc(active, preset, saved)
        }
    }
}

data class LayoutDoc(
    val glass: FamilyDoc,
    val clear: FamilyDoc,
    val nextId: Int = 1,
    /** The 3D hero gave its home place to the Drive panel once; re-adding it by hand sticks. */
    val heroToDrive: Boolean = true
) {
    fun family(f: Family): FamilyDoc = if (f == Family.CLEAR) clear else glass
    fun withFamily(f: Family, doc: FamilyDoc): LayoutDoc =
        if (f == Family.CLEAR) copy(clear = doc) else copy(glass = doc)
    fun toJson(): JSONObject = JSONObject()
        .put("v", 4).put("glass", glass.toJson()).put("clear", clear.toJson())
        .put("migratedV1", true).put("next", nextId).put("heroToDrive", heroToDrive)
    companion object {
        fun fromJson(o: JSONObject?): LayoutDoc {
            if (o == null) return LayoutDoc(FamilyDoc.fromJson(null, Family.GLASS), FamilyDoc.fromJson(null, Family.CLEAR))
            val migrated = o.optBoolean("heroToDrive", false)
            fun fam(f: Family): FamilyDoc {
                val doc = FamilyDoc.fromJson(o.optJSONObject(if (f == Family.CLEAR) "clear" else "glass"), f)
                return if (migrated) doc else doc.copy(
                    active = heroToDrive(doc.active),
                    saved = doc.saved.map { it.copy(set = heroToDrive(it.set)) }
                )
            }
            return LayoutDoc(fam(Family.GLASS), fam(Family.CLEAR), o.optInt("next", 1).coerceAtLeast(1), heroToDrive = true)
        }

        /** Every 3D hero/scene placement becomes the Drive panel in the same cells. */
        private fun heroToDrive(set: LayoutSet): LayoutSet {
            fun layout(l: Layout) = l.copy(items = l.items.map {
                if (it.isHero) it.copy(ref = "drivepanel") else it
            })
            return LayoutSet(layout(set.park), layout(set.drive), layout(set.charging))
        }
    }
}

/** Persists layout.json (v4, compatible with OverDrive Launcher's schema) in the app files dir. */
class LayoutStore(private val context: Context) {
    private val file = File(context.filesDir, "layout.json")
    var doc: LayoutDoc = load()
        private set

    fun load(): LayoutDoc {
        return try {
            if (!file.isFile) return LayoutDoc.fromJson(null)
            LayoutDoc.fromJson(JSONObject(file.readText(Charsets.UTF_8)))
        } catch (t: Throwable) {
            try {
                if (file.isFile) file.copyTo(File(context.filesDir, "layout.json.corrupt"), overwrite = true)
            } catch (_: Throwable) {}
            LayoutDoc.fromJson(null)
        }
    }

    fun save(next: LayoutDoc = doc) {
        doc = next
        val bytes = next.toJson().toString().toByteArray(Charsets.UTF_8)
        val tmp = File(context.filesDir, "layout.json.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
        } catch (t: Throwable) {
            try { file.writeBytes(bytes) } catch (_: Throwable) {}
        }
    }
}

// ── Presets: exact 12×6 placements and track proportions recovered from OverDrive Launcher ─────────────────

object Presets {
    data class Preset(val id: String, val family: Family, val label: String, val about: String, val set: LayoutSet) {
        fun toSet(): LayoutSet = set
    }

    private fun p(id: String, ref: String, c: Int, r: Int, w: Int, h: Int, cfg: Map<String, String> = emptyMap()) =
        Placement(id, ref, Cells(c, r, w, h), cfg)

    private fun track(vararg groups: Pair<Int, Float>): FloatArray {
        val out = ArrayList<Float>(12)
        for ((count, v) in groups) repeat(count) { out.add(v) }
        return out.toFloatArray()
    }

    private val T_DEFAULT_C = track(12 to 1f)
    private val T_DEFAULT_R = track(6 to 1f)
    private val T_STUDIO_PARK_C = track(5 to 112f, 3 to 140f, 4 to 152.5f)
    private val T_STUDIO_PARK_R = track(4 to 140f, 2 to 92f)
    private val T_STUDIO_DRIVE_C = track(8 to 112.25f, 4 to 180.5f)
    private val T_STUDIO_DRIVE_R = track(4 to 115f, 2 to 143f)
    private val T_STUDIO_CHARGE_C = track(8 to 122.5f, 4 to 152.5f)
    private val T_STUDIO_CHARGE_R = track(2 to 155f, 2 to 125f, 2 to 92f)
    private val T_FOCUS_C = track(8 to 122.5f, 4 to 152.5f)
    private val T_CLEAR_C = track(6 to 116f, 6 to 154.67f)
    private val T_CLEAR_R = track(4 to 138f, 2 to 136f)

    private fun layout(vararg items: Placement, cols: FloatArray? = null, rows: FloatArray? = null) =
        Layout(items.toList(), cols, rows)

    private fun cfg(app: String) = mapOf("app" to app)

    // placement helpers matching the recovered preset coordinates
    private fun studioPark() = layout(
        p("p1", "drivepanel", 0, 0, 8, 4),
        p("p2", "battery", 8, 0, 4, 2),
        p("p3", "climate", 8, 2, 2, 2),
        p("p4", "music", 10, 2, 2, 2),
        p("p5", "sentry", 0, 4, 5, 2),
        p("p6", "departure", 5, 4, 3, 2),
        p("p7", "trip", 8, 4, 4, 2),
        cols = T_STUDIO_PARK_C, rows = T_STUDIO_PARK_R
    )

    private fun studioDrive() = layout(
        p("p1", "@pane:0", 0, 0, 8, 6),
        p("p2", "drivepanel", 8, 0, 4, 4),
        p("p3", "speed", 8, 4, 2, 2),
        p("p4", "power", 10, 4, 2, 2),
        cols = T_STUDIO_DRIVE_C, rows = T_STUDIO_DRIVE_R
    )

    private fun studioCharge() = layout(
        p("p1", "charging", 0, 0, 8, 2),
        p("p2", "drivepanel", 0, 2, 8, 2),
        p("p3", "session", 0, 4, 8, 2),
        p("p4", "music", 8, 0, 4, 2),
        p("p5", "wait", 8, 2, 4, 2),
        p("p6", "target", 8, 4, 4, 2),
        cols = T_STUDIO_CHARGE_C, rows = T_STUDIO_CHARGE_R
    )

    private fun focusPark() = layout(
        p("p1", "drivepanel", 0, 0, 8, 6),
        p("p2", "battery", 8, 0, 4, 2),
        p("p3", "climate", 8, 2, 4, 2),
        p("p4", "music", 8, 4, 4, 2),
        cols = T_FOCUS_C, rows = T_DEFAULT_R
    )

    private fun focusDrive() = layout(
        p("p1", "drivepanel", 0, 0, 7, 6),
        p("p2", "@pane:0", 7, 0, 5, 4),
        p("p3", "speed", 7, 4, 2, 2),
        p("p4", "power", 9, 4, 3, 2),
        cols = T_DEFAULT_C, rows = T_DEFAULT_R
    )

    private fun focusCharge() = layout(
        p("p1", "drivepanel", 0, 0, 8, 4),
        p("p2", "charging", 0, 4, 8, 2),
        p("p3", "music", 8, 0, 4, 2),
        p("p4", "target", 8, 2, 4, 2),
        p("p5", "session", 8, 4, 4, 2),
        cols = T_FOCUS_C, rows = T_DEFAULT_R
    )

    private fun dashboardPark() = layout(
        p("p1", "battery", 0, 0, 4, 3), p("p2", "climate", 4, 0, 4, 3), p("p3", "music", 8, 0, 4, 3),
        p("p4", "sentry", 0, 3, 4, 3), p("p5", "departure", 4, 3, 4, 3), p("p6", "trip", 8, 3, 4, 3)
    )

    private fun dashboardDrive() = layout(
        p("p1", "@pane:0", 0, 0, 6, 6), p("p2", "speed", 6, 0, 3, 3), p("p3", "power", 9, 0, 3, 3),
        p("p4", "music", 6, 3, 6, 3)
    )

    private fun dashboardCharge() = layout(
        p("p1", "charging", 0, 0, 8, 3), p("p2", "music", 8, 0, 4, 3),
        p("p3", "session", 0, 3, 8, 3), p("p4", "target", 8, 3, 4, 3)
    )

    private fun mediaPark() = layout(
        p("p1", "drivepanel", 0, 0, 6, 4), p("p2", "music", 6, 0, 6, 4),
        p("p3", "battery", 0, 4, 4, 2), p("p4", "climate", 4, 4, 4, 2), p("p5", "departure", 8, 4, 4, 2)
    )

    private fun mediaDrive() = layout(
        p("p1", "@pane:0", 0, 0, 7, 6), p("p2", "music", 7, 0, 5, 3),
        p("p3", "speed", 7, 3, 2, 3), p("p4", "power", 9, 3, 3, 3)
    )

    private fun mediaCharge() = layout(
        p("p1", "music", 0, 0, 6, 4), p("p2", "charging", 6, 0, 6, 2), p("p3", "target", 6, 2, 6, 2),
        p("p4", "session", 0, 4, 6, 2), p("p5", "wait", 6, 4, 6, 2)
    )

    private fun minimalPark() = layout(
        p("p1", "drivepanel", 0, 0, 12, 4), p("p2", "battery", 0, 4, 6, 2), p("p3", "climate", 6, 4, 6, 2)
    )

    private fun minimalDrive() = layout(
        p("p1", "@pane:0", 0, 0, 9, 6), p("p2", "speed", 9, 0, 3, 3), p("p3", "power", 9, 3, 3, 3)
    )

    private fun minimalCharge() = layout(
        p("p1", "drivepanel", 0, 0, 12, 4), p("p2", "charging", 0, 4, 12, 2)
    )

    private fun showcasePark() = layout(
        p("p1", "clock", 0, 0, 6, 2, mapOf("glass" to "off")),
        p("p2", "music", 0, 4, 4, 2), p("p3", "battery", 4, 4, 4, 2), p("p4", "climate", 8, 4, 4, 2)
    )

    private fun showcaseDrive() = layout(
        p("p1", "@pane:0", 0, 0, 8, 6), p("p2", "speed", 8, 0, 4, 3), p("p3", "music", 8, 3, 4, 3)
    )

    private fun showcaseCharge() = layout(
        p("p1", "charging", 0, 0, 6, 2), p("p2", "session", 0, 4, 6, 2), p("p3", "music", 6, 4, 6, 2)
    )

    private fun clearPark() = layout(
        p("p1", "drivepanel", 0, 0, 6, 6), p("p2", "climate", 6, 0, 3, 2), p("p3", "battery", 9, 0, 3, 2),
        p("p4", "music", 6, 2, 6, 2), p("p5", "sentry", 6, 4, 3, 2), p("p6", "departure", 9, 4, 3, 2),
        cols = T_CLEAR_C, rows = T_CLEAR_R
    )

    private fun clearDrive() = layout(
        p("p1", "drivepanel", 0, 0, 6, 6), p("p2", "@pane:0", 6, 0, 6, 5), p("p3", "music", 6, 5, 6, 1),
        cols = T_CLEAR_C, rows = T_CLEAR_R
    )

    private fun clearCharge() = layout(
        p("p1", "drivepanel", 0, 0, 6, 6), p("p2", "charging", 6, 0, 6, 2), p("p3", "music", 6, 2, 3, 2),
        p("p4", "target", 9, 2, 3, 2), p("p5", "session", 6, 4, 6, 2),
        cols = T_CLEAR_C, rows = T_CLEAR_R
    )

    private fun clearCardsPark() = layout(
        p("p1", "climate", 0, 0, 4, 3), p("p2", "battery", 4, 0, 4, 3), p("p3", "music", 8, 0, 4, 3),
        p("p4", "sentry", 0, 3, 4, 3), p("p5", "departure", 4, 3, 4, 3), p("p6", "trip", 8, 3, 4, 3)
    )

    private fun clearCardsDrive() = layout(
        p("p1", "@pane:0", 0, 0, 9, 6), p("p2", "speed", 9, 0, 3, 3), p("p3", "power", 9, 3, 3, 3)
    )

    private fun clearCardsCharge() = layout(
        p("p1", "charging", 0, 0, 8, 3), p("p2", "music", 8, 0, 4, 3),
        p("p3", "session", 0, 3, 8, 3), p("p4", "target", 8, 3, 4, 3)
    )

    private fun clearMapPark() = layout(
        p("p1", "drivepanel", 0, 0, 6, 6), p("p2", "battery", 6, 0, 6, 2),
        p("p3", "climate", 6, 2, 6, 2), p("p4", "music", 6, 4, 6, 2),
        cols = T_CLEAR_C, rows = T_CLEAR_R
    )

    private fun clearMapDrive() = layout(
        p("p1", "@pane:0", 0, 0, 7, 6, cfg("com.overdrive.app.map")), p("p2", "drivepanel", 7, 0, 5, 6),
        cols = T_CLEAR_C, rows = T_CLEAR_R
    )

    private fun clearMapCharge() = layout(
        p("p1", "drivepanel", 0, 0, 6, 6), p("p2", "charging", 6, 0, 6, 3), p("p3", "session", 6, 3, 6, 3),
        cols = T_CLEAR_C, rows = T_CLEAR_R
    )

    val GLASS_PRESETS: List<Preset> = listOf(
        Preset("studio", Family.GLASS, "Studio", "Direção e botões do carro, todos os cartões", LayoutSet(studioPark(), studioDrive(), studioCharge())),
        Preset("focus", Family.GLASS, "Focus", "Direção maior, só o essencial", LayoutSet(focusPark(), focusDrive(), focusCharge())),
        Preset("dashboard", Family.GLASS, "Dashboard", "Sem carro, todos os cartões", LayoutSet(dashboardPark(), dashboardDrive(), dashboardCharge())),
        Preset("media", Family.GLASS, "Media", "Música em primeiro plano", LayoutSet(mediaPark(), mediaDrive(), mediaCharge())),
        Preset("minimal", Family.GLASS, "Minimal", "Direção e dois cartões", LayoutSet(minimalPark(), minimalDrive(), minimalCharge())),
        Preset("showcase", Family.GLASS, "Showcase", "Seu papel de parede em primeiro plano: relógio grande e três cartões", LayoutSet(showcasePark(), showcaseDrive(), showcaseCharge())),
    )

    val CLEAR_PRESETS: List<Preset> = listOf(
        Preset("clear", Family.CLEAR, "Clear", "Direção e botões do carro, visual limpo", LayoutSet(clearPark(), clearDrive(), clearCharge())),
        Preset("clear-cards", Family.CLEAR, "Clear Cards", "Cartões grandes e simples", LayoutSet(clearCardsPark(), clearCardsDrive(), clearCardsCharge())),
        Preset("clear-map", Family.CLEAR, "Clear Map", "O mapa na frente, a direção ao lado", LayoutSet(clearMapPark(), clearMapDrive(), clearMapCharge())),
    )

    val ALL: List<Preset> = GLASS_PRESETS + CLEAR_PRESETS

    fun forFamily(f: Family): List<Preset> = if (f == Family.CLEAR) CLEAR_PRESETS else GLASS_PRESETS
    fun byId(id: String?): Preset? = ALL.firstOrNull { it.id == id }
    fun defaultFor(f: Family): Preset = if (f == Family.CLEAR) CLEAR_PRESETS[0] else GLASS_PRESETS[0]
    fun defaultSet(f: Family): LayoutSet = defaultFor(f).set
}

// ── Settings & bar config ──────────────────────────────────────────────────────────────────────────────────

data class LookConfig(
    val theme: ThemeChoice = ThemeChoice.AUTO,
    // Liquid Glass palette over the chosen theme (on unless switched off in Tema e cores).
    val liquidGlass: Boolean = true,
    val accent: AccentChoice = AccentChoice.MINT,
    val accentPaint: Int = 0,
    val accentColour: Int = 0xFF5DDBB6.toInt(),
    val accentMatchAmbient: Boolean = false,
    val accentPace: Boolean = false,
    val matchWallpaper: Boolean = false,
    val paceRedOver: Int = 10,
    val paceNoLimit: Int = 100,
    val font: FontChoice = FontChoice.BARLOW,
    val corners: CornerChoice = CornerChoice.SOFT,
    val glassDepth: Float = 0.6f,
    val motion: MotionChoice = MotionChoice.STANDARD,
    val glassStyle: GlassStyle = GlassStyle.FROSTED,
    val transparency: Float = 0.5f,
    val blur: Float = 26f,
    val dayNight: DayNightChoice = DayNightChoice.AUTO,
    val nightDarken: Boolean = true,
    val reduceMotion: Boolean = false,
    val liveCar: Boolean = true,
    val car3dMax: Boolean = true,
    /** The 3D car blurred behind the home cards, centred (off unless switched on in Tema e cores). */
    val car3dBackdrop: Boolean = false,
    val weatherSkyDriving: Boolean = true,
    val driveDim: Float = 0.35f,
    val idleFade: String = "10s",
    val wallpaperPerMode: Boolean = false,
    val wallpaperAll: WallpaperChoice = WallpaperChoice.STUDIO,
    val wallpapers: Map<DriveMode, WallpaperChoice> = emptyMap(),
    val photoAll: String? = null,
    val photos: Map<DriveMode, String> = emptyMap(),
    val clock24: Int = -1,
    val distanceUnit: String = "km",
    val tyreUnit: String = "bar",
    val textScale: Float = 1f,
    val weatherClockMain: Boolean = true,
    val clusterFollowsDayNight: Boolean = true,
    /** Pause a media session that autoplays as the home wakes (off unless switched on). */
    val pauseMediaOnWake: Boolean = false
) {
    fun wallpaperFor(mode: DriveMode): WallpaperChoice =
        if (wallpaperPerMode) wallpapers[mode] ?: wallpaperAll else wallpaperAll
    fun photoFor(mode: DriveMode): String? =
        if (wallpaperPerMode) photos[mode] ?: photoAll else photoAll
    fun family(): Family = if (theme == ThemeChoice.CLEAR) Family.CLEAR else Family.GLASS
}

data class BarConfig(
    val enabled: Boolean = true,
    val topBar: Boolean = true,
    val climate: String = "balanced",
    val navSide: String = "auto",
    val seatKeys: String = "auto",
    val size: String = "m",
    val zones: String = "auto",
    val hideByd: Boolean = true,
    val autoHide: Boolean = true,
    val mapsOverHome: Boolean = true,
    val projectionPanes: Boolean = true,
    val longPressEdit: Boolean = true,
    val dock: List<String> = DEFAULT_DOCK,
    val nav: List<String> = DEFAULT_NAV,
    val seatCaps: String = "",
    val fanTop: Int = 0,
    val stripHidden: Int = 0,
    // Faixa superior global (sobre todos os apps), separada da faixa da Home (topBar).
    // Default ligado; quem desligou no switch tem top_global=false gravado e continua
    // desligado. A protecao do daemon impede a faixa global de derrubar a barra inferior.
    val topGlobal: Boolean = true
) {
    companion object {
        val DEFAULT_NAV = listOf("back", "home", "recents", "split", "drawer")
        val DEFAULT_DOCK = listOf("role:maps", "role:media", "role:phone", "role:cameras", "od")
    }
}

class LauncherPrefs(context: Context) {
    private val app: Context = context.applicationContext
    private val shell: SharedPreferences = app.getSharedPreferences("shell", Context.MODE_PRIVATE)
    private val bar: SharedPreferences = app.getSharedPreferences("bar", Context.MODE_PRIVATE)
    private val drawer: SharedPreferences = app.getSharedPreferences("launcher_drawer", Context.MODE_PRIVATE)
    private val drive: SharedPreferences = app.getSharedPreferences("drive", Context.MODE_PRIVATE)
    private val legacy: SharedPreferences = app.getSharedPreferences("ocean_launcher", Context.MODE_PRIVATE)

    // migration of the fork's v0.4 favourites
    init {
        if (!bar.contains("dock") && legacy.contains("favorites")) {
            try {
                val arr = JSONArray(legacy.getString("favorites", "[]"))
                val pkgs = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val comp = arr.optString(i)
                    if (comp.isNotEmpty()) pkgs.add(comp.substringBefore('/'))
                }
                if (pkgs.isNotEmpty()) {
                    val dock = LinkedHashSet<String>(BarConfig.DEFAULT_DOCK)
                    pkgs.forEach { dock.add("app:$it") }
                    bar.edit().putString("dock", dock.joinToString("|")).apply()
                }
            } catch (_: Throwable) {}
        }
    }

    private fun <T> pick(list: List<T>, wire: String?, fallback: T, wireOf: (T) -> String): T =
        list.firstOrNull { wireOf(it) == wire } ?: fallback

    fun loadLook(): LookConfig {
        // keep the stored shape; defaults mirror OverDrive Launcher's own keys
        val theme = pick(ThemeChoice.entries.toList(), shell.getString("theme", null), ThemeChoice.AUTO) { it.wire }
        val accent = pick(AccentChoice.entries.toList(), shell.getString("accent", null), AccentChoice.MINT) { it.wire }
        val font = pick(FontChoice.entries.toList(), shell.getString("font", null), FontChoice.BARLOW) { it.wire }
        val corners = pick(CornerChoice.entries.toList(), shell.getString("corners", null), CornerChoice.SOFT) { it.wire }
        val motion = pick(MotionChoice.entries.toList(), shell.getString("motion", null), MotionChoice.STANDARD) { it.wire }
        val glassStyle = pick(GlassStyle.entries.toList(), shell.getString("glass", null), GlassStyle.FROSTED) { it.wire }
        val dayNight = pick(DayNightChoice.entries.toList(), shell.getString("day_night", null), DayNightChoice.AUTO) { it.wire }
        val wAll = pick(WallpaperChoice.entries.toList(), shell.getString("wallpaper", null), WallpaperChoice.STUDIO) { it.wire }
        val perMode = shell.getBoolean("wallpaper_per_mode", false)
        val wByMode = DriveMode.entries.associateWith { m ->
            val saved = shell.getString("wallpaper_${m.wire}", null)
            if (saved == null) wAll else pick(WallpaperChoice.entries.toList(), saved, wAll) { it.wire }
        }
        val photoAll = shell.getString("wallpaper_photo_all", null)
        val photos = DriveMode.entries.mapNotNull { m ->
            shell.getString("wallpaper_photo_${m.wire}", null)?.let { m to it }
        }.toMap()
        val clock24 = shell.getInt("clock_24", -1)
        val idle = shell.getString("idle_fade", "10s") ?: "10s"
        return LookConfig(
            theme = theme, liquidGlass = shell.getBoolean("liquid_glass", true), accent = accent,
            accentPaint = shell.getInt("accent_paint", 0),
            accentColour = shell.getInt("accent_colour", 0xFF5DDBB6.toInt()),
            accentMatchAmbient = shell.getBoolean("accent_match_ambient", false),
            accentPace = shell.getBoolean("accent_pace", false),
            matchWallpaper = shell.getBoolean("match_wallpaper", false),
            paceRedOver = shell.getInt("pace_red_over", 10).coerceIn(5, 20),
            paceNoLimit = shell.getInt("pace_no_limit", 100).coerceIn(30, 150),
            font = font, corners = corners,
            glassDepth = shell.getFloat("glass_depth", 0.6f).coerceIn(0f, 1f),
            motion = motion, glassStyle = glassStyle,
            transparency = shell.getFloat("glass_transparency", 0.5f).coerceIn(0f, 1f),
            blur = shell.getFloat("glass_blur", 26f).coerceIn(0f, 32f),
            dayNight = dayNight,
            nightDarken = shell.getBoolean("night_darken", true),
            reduceMotion = shell.getBoolean("reduce_motion", false),
            liveCar = shell.getBoolean("live_car", true),
            car3dMax = shell.getBoolean("car3d_max", true),
            car3dBackdrop = shell.getBoolean("car3d_backdrop", false),
            weatherSkyDriving = shell.getBoolean("weather_sky_driving", true),
            driveDim = shell.getFloat("drive_dim", 0.35f).coerceIn(0f, 0.6f),
            idleFade = if (idle == "off" || idle == "30s") idle else "10s",
            wallpaperPerMode = perMode, wallpaperAll = wAll, wallpapers = wByMode,
            photoAll = photoAll, photos = photos,
            clock24 = clock24, distanceUnit = shell.getString("distance_unit", "km") ?: "km",
            tyreUnit = shell.getString("tyre_unit", "bar") ?: "bar",
            textScale = shell.getFloat("text_scale", 1f).coerceIn(1f, 1.25f),
            weatherClockMain = shell.getBoolean("weather_clock_main", true),
            clusterFollowsDayNight = shell.getBoolean("cluster_follows_day_night", true),
            pauseMediaOnWake = shell.getBoolean("pause_media_on_wake", false)
        )
    }

    fun saveLook(c: LookConfig) {
        val e = shell.edit()
            .putString("theme", c.theme.wire)
            .putBoolean("liquid_glass", c.liquidGlass)
            .putString("accent", c.accent.wire)
            .putInt("accent_paint", c.accentPaint)
            .putInt("accent_colour", c.accentColour)
            .putBoolean("accent_match_ambient", c.accentMatchAmbient)
            .putBoolean("accent_pace", c.accentPace)
            .putBoolean("match_wallpaper", c.matchWallpaper)
            .putInt("pace_red_over", c.paceRedOver)
            .putInt("pace_no_limit", c.paceNoLimit)
            .putString("font", c.font.wire)
            .putString("corners", c.corners.wire)
            .putFloat("glass_depth", c.glassDepth)
            .putString("motion", c.motion.wire)
            .putString("glass", c.glassStyle.wire)
            .putFloat("glass_transparency", c.transparency)
            .putFloat("glass_blur", c.blur)
            .putString("day_night", c.dayNight.wire)
            .putBoolean("night_darken", c.nightDarken)
            .putBoolean("reduce_motion", c.reduceMotion)
            .putBoolean("live_car", c.liveCar)
            .putBoolean("car3d_max", c.car3dMax)
            .putBoolean("car3d_backdrop", c.car3dBackdrop)
            .putBoolean("weather_sky_driving", c.weatherSkyDriving)
            .putFloat("drive_dim", c.driveDim)
            .putString("idle_fade", c.idleFade)
            .putBoolean("wallpaper_per_mode", c.wallpaperPerMode)
            .putString("wallpaper", c.wallpaperAll.wire)
            .putString("wallpaper_photo_all", c.photoAll)
            .putInt("clock_24", c.clock24)
            .putString("distance_unit", c.distanceUnit)
            .putString("tyre_unit", c.tyreUnit)
            .putFloat("text_scale", c.textScale)
            .putBoolean("weather_clock_main", c.weatherClockMain)
            .putBoolean("cluster_follows_day_night", c.clusterFollowsDayNight)
            .putBoolean("pause_media_on_wake", c.pauseMediaOnWake)
        for (m in DriveMode.entries) {
            c.wallpapers[m]?.let { e.putString("wallpaper_${m.wire}", it.wire) }
            c.photos[m]?.let { e.putString("wallpaper_photo_${m.wire}", it) }
        }
        e.apply()
    }

    fun setWallpaper(mode: DriveMode?, choice: WallpaperChoice) {
        val e = shell.edit()
        if (mode == null) e.putString("wallpaper", choice.wire) else e.putString("wallpaper_${mode.wire}", choice.wire)
        e.apply()
    }

    fun setPhoto(mode: DriveMode?, path: String?) {
        val e = shell.edit()
        val key = if (mode == null) "wallpaper_photo_all" else "wallpaper_photo_${mode.wire}"
        if (path == null) e.remove(key) else e.putString(key, path)
        e.apply()
    }

    fun setWallpaperPerMode(on: Boolean) { shell.edit().putBoolean("wallpaper_per_mode", on).apply() }
    fun setClock24(v: Int) { shell.edit().putInt("clock_24", v).apply() }
    fun setDistanceUnit(u: String) { shell.edit().putString("distance_unit", u).apply() }
    fun setTyreUnit(u: String) { shell.edit().putString("tyre_unit", u).apply() }
    fun setLiveCar(on: Boolean) { shell.edit().putBoolean("live_car", on).apply() }
    fun toggleStripBit(bit: Int, hidden: Boolean, current: Int): Int {
        val next = if (hidden) current or (1 shl bit) else current and (1 shl bit).inv()
        shell.edit().putInt("strip_hidden", next).apply()
        return next
    }

    private fun normalizeDockEntry(e: String): String = when (e) {
        "maps" -> "role:maps"
        "music" -> "role:media"
        "camera" -> "role:cameras"
        "phone" -> "role:phone"
        "overdrive" -> "od"
        else -> e
    }

    fun loadBar(): BarConfig {
        val dockRaw = bar.getString("dock", null)
        val dock = if (dockRaw == null) BarConfig.DEFAULT_DOCK
        else dockRaw.split('|').filter { it.isNotEmpty() }.map { normalizeDockEntry(it) }.distinct().take(10)
        val navRaw = bar.getString("nav", null)
        val nav = if (navRaw == null) BarConfig.DEFAULT_NAV
        else navRaw.split(',').filter { it.isNotEmpty() }.map {
            when (it) {
                "apps" -> "drawer"
                "screenoff" -> "screen_off"
                else -> it
            }
        }.distinct()
        val mapsOver = bar.getBoolean("maps_over_home", true)
        val stripHidden = shell.getInt("strip_hidden", 0)
        val seatKeys = when (val v = bar.getString("seat_keys", "auto") ?: "auto") {
            "heat" -> "heating"
            "vent" -> "ventilation"
            "none" -> "off"
            else -> v
        }
        val size = when (val v = bar.getString("size", "m") ?: "m") {
            "standard" -> "m"
            "big" -> "l"
            "small" -> "s"
            else -> v
        }
        return BarConfig(
            enabled = bar.getBoolean("enabled", true),
            topBar = bar.getBoolean("top_bar", shell.getBoolean("top_bar", true)),
            climate = bar.getString("climate", "balanced") ?: "balanced",
            navSide = bar.getString("nav_side", "auto") ?: "auto",
            seatKeys = seatKeys,
            size = size,
            zones = bar.getString("zones", "auto") ?: "auto",
            hideByd = bar.getBoolean("hide_byd", true),
            autoHide = bar.getBoolean("auto_hide", true),
            mapsOverHome = mapsOver,
            projectionPanes = shell.getBoolean("projection_panes", true),
            longPressEdit = shell.getBoolean("long_press_edit", true),
            dock = dock, nav = nav,
            seatCaps = bar.getString("seat_caps", "") ?: "",
            fanTop = bar.getInt("fan_top", 0),
            stripHidden = stripHidden,
            topGlobal = bar.getBoolean("top_global", true)
        )
    }

    fun saveBar(c: BarConfig) {
        bar.edit()
            .putBoolean("enabled", c.enabled)
            .putBoolean("top_bar", c.topBar)
            .putString("climate", c.climate)
            .putString("nav", c.nav.joinToString(","))
            .putString("nav_side", c.navSide)
            .putString("seat_keys", c.seatKeys)
            .putString("size", c.size)
            .putString("zones", c.zones)
            .putBoolean("hide_byd", c.hideByd)
            .putBoolean("auto_hide", c.autoHide)
            .putBoolean("maps_over_home", c.mapsOverHome)
            .putString("dock", c.dock.joinToString("|"))
            .putString("seat_caps", c.seatCaps)
            .putInt("fan_top", c.fanTop)
            .putBoolean("top_global", c.topGlobal)
            .apply()
        shell.edit().putBoolean("top_bar", c.topBar)
            .putBoolean("projection_panes", c.projectionPanes)
            .putBoolean("long_press_edit", c.longPressEdit)
            .putInt("strip_hidden", c.stripHidden)
            .apply()
    }

    fun setBarEnabled(on: Boolean) { bar.edit().putBoolean("enabled", on).apply() }
    fun setBarClimate(v: String) { bar.edit().putString("climate", v).apply() }
    fun setNavSide(v: String) { bar.edit().putString("nav_side", v).apply() }
    fun setSeatKeys(v: String) { bar.edit().putString("seat_keys", v).apply() }
    fun setBarSize(v: String) { bar.edit().putString("size", v).apply() }
    fun setZones(v: String) { bar.edit().putString("zones", v).apply() }
    fun setDock(list: List<String>) { bar.edit().putString("dock", list.take(10).joinToString("|")).apply() }
    fun setNav(list: List<String>) { bar.edit().putString("nav", list.joinToString(",")).apply() }
    fun setMapsOverHome(on: Boolean) { bar.edit().putBoolean("maps_over_home", on).apply() }
    fun setMaybe(key: String, value: Boolean) { bar.edit().putBoolean(key, value).apply() }
    fun setProjectionPanes(on: Boolean) { shell.edit().putBoolean("projection_panes", on).apply() }
    fun setLongPressEdit(on: Boolean) { shell.edit().putBoolean("long_press_edit", on).apply() }
    fun setTopBar(on: Boolean) {
        bar.edit().putBoolean("top_bar", on).apply()
        shell.edit().putBoolean("top_bar", on).apply()
    }
    fun setTopGlobal(on: Boolean) { bar.edit().putBoolean("top_global", on).apply() }
    fun setHideByd(on: Boolean) { bar.edit().putBoolean("hide_byd", on).apply() }
    fun setAutoHide(on: Boolean) { bar.edit().putBoolean("auto_hide", on).apply() }

    // hidden apps & favourites in drawer
    fun hiddenApps(): Set<String> = drawer.getStringSet("hidden", emptySet()) ?: emptySet()
    fun setHiddenApps(set: Set<String>) { drawer.edit().putStringSet("hidden", set).apply() }

    fun favorites(): List<String> {
        val raw = drawer.getString("favourites_ordered", null) ?: return emptyList()
        return raw.split('|').filter { it.isNotEmpty() }
    }
    fun setFavorites(list: List<String>) { drawer.edit().putString("favourites_ordered", list.joinToString("|")).apply() }

    fun appUsage(pkg: String): Int = drawer.getInt("uses_$pkg", 0)
    fun bumpAppUsage(pkg: String) {
        drawer.edit().putInt("uses_$pkg", appUsage(pkg) + 1).apply()
    }

    fun lastMode(): DriveMode = DriveMode.fromWire(bar.getString("last_mode", null))
    fun setLastMode(m: DriveMode) { bar.edit().putString("last_mode", m.wire).apply() }

    // backup for legacy prefs (used to keep old sidebar setting not required any more)
    fun saveLegacyDock(list: List<String>) { legacy.edit().putString("dock", list.joinToString("|")).apply() }
    fun legacyMediaApp(): String? = legacy.getString("media_app", null)
    fun legacyBlindSpot(): Boolean = legacy.getBoolean("blind_spot", false)
}
