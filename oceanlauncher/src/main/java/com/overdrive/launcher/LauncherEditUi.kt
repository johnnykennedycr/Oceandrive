package com.overdrive.launcher

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.overdrive.glasskit.GlassSpan
import com.overdrive.glasskit.card.CardCatalog

class EditBar(
    context: Context,
    private var look: ResolvedLook,
    private val callbacks: Callbacks
) : LinearLayout(context) {
    interface Callbacks {
        fun editDone()
        fun editUndo()
        fun editMode(mode: DriveMode)
        fun editOpenAdd()
        fun editPreset()
        fun editSelectedResize(dw: Int, dh: Int)
        fun editSelectedOptions()
        fun editSelectedRemove()
        fun editSelectedChangeApp()
        fun editDeselect()
    }
    private var mode = DriveMode.PARK
    private var selected: Placement? = null
    private var canUndo = false

    fun update(look: ResolvedLook, mode: DriveMode, selected: Placement?, canUndo: Boolean) {
        this.look = look; this.mode = mode; this.selected = selected; this.canUndo = canUndo
        rebuild()
    }

    private fun rebuild() {
        removeAllViews()
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(10), context.dp(7), context.dp(10), context.dp(7))
        // (LayoutParams resolves to LinearLayout.LayoutParams here)
        background = gradientBg(look.panel, 20f, LookResolver.withAlpha(look.accent, 0.35f), 1f, context)

        // mode tabs
        for (m in DriveMode.entries) {
            val sel = m == mode
            val b = context.textView(m.label, 11f, if (sel) look.onAccent else look.text, bold = sel)
            b.pillButton(if (sel) look.accent else look.chipBg, if (sel) look.onAccent else look.text, 10f, 10, 6, 11f, sel)
            b.setOnClickListener { callbacks.editMode(m) }
            addView(b, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(5) })
        }
        addView(View(context), LayoutParams(context.dp(1), context.dp(26)).apply { marginStart = context.dp(4); marginEnd = context.dp(8); setBackgroundColor(LookResolver.withAlpha(look.text, .15f)) })

        val sel = selected
        if (sel != null) {
            val label = when {
                sel.ref.startsWith("app:") -> "App"
                sel.ref.startsWith("custom:") || sel.ref.startsWith("bundled:") -> "Meu widget"
                else -> widgetName(sel.ref)
            }
            addView(context.textView(label, 11.5f, look.text, bold = true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(7) })
            fun btn(text: String, primary: Boolean = false, action: () -> Unit) {
                val b = context.textView(text, 11.5f, if (primary) look.onAccent else look.text, bold = primary)
                b.pillButton(if (primary) look.accent else look.chipBg, if (primary) look.onAccent else look.text, 11f, 8, 5, 11.5f, primary,
                    if (primary) null else LookResolver.withAlpha(look.text, 0.10f))
                b.setOnClickListener { action() }
                addView(b, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(4) })
            }
            if (!sel.isHero && !sel.isPane) {
                btn("\u2212") { callbacks.editSelectedResize(-1, 0) }
                btn("+") { callbacks.editSelectedResize(1, 0) }
                btn("Alt \u2212") { callbacks.editSelectedResize(0, -1) }
                btn("Alt +") { callbacks.editSelectedResize(0, 1) }
                btn("Opções") { callbacks.editSelectedOptions() }
                if (sel.ref.startsWith("app:")) btn("Trocar app") { callbacks.editSelectedChangeApp() }
                btn("Remover") { callbacks.editSelectedRemove() }
            } else {
                if (sel.isPane) btn("Trocar app") { callbacks.editSelectedChangeApp() }
                else addView(context.textView("Fixo neste layout", 11f, look.textMuted), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(8) })
            }
            btn("Desselecionar") { callbacks.editDeselect() }
        } else {
            val hint = context.textView("Arraste cartões para mover · toque para selecionar · toque longo para opções", 11f, look.textMuted).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            addView(hint, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(6) })
        }
        // right actions
        fun right(text: String, primary: Boolean = false, action: () -> Unit): TextView {
            val b = context.textView(text, 11.5f, if (primary) look.onAccent else look.text, bold = primary)
            b.pillButton(if (primary) look.accent else look.chipBg, if (primary) look.onAccent else look.text, 11f, 9, 5, 11.5f, primary,
                if (primary) null else LookResolver.withAlpha(look.text, 0.10f))
            b.setOnClickListener { action() }
            return b
        }
        val undo = right("Desfazer") { if (canUndo) callbacks.editUndo() }
        undo.alpha = if (canUndo) 1f else 0.4f
        addView(undo, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(4) })
        addView(right("Presets") { callbacks.editPreset() }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(4) })
        addView(right("+ Widget", primary = true) { callbacks.editOpenAdd() }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(4) })
        addView(right("Concluído", primary = true) { callbacks.editDone() }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    companion object {
        val NAMES = mapOf(
            "@hero" to "Carro (Studio)", "@scene" to "Cena / carro ao vivo", "@pane:0" to "Painel de app / mapa",
            "battery" to "Bateria", "charging" to "Carregamento", "trip" to "Última viagem", "drive" to "Viagem ao vivo",
            "dynamics" to "Dinâmica", "roadsense" to "RoadSense", "power" to "Potência", "controls" to "Controles do carro",
            "shortcuts" to "Atalhos", "seats" to "Assentos", "climate" to "Clima", "weather" to "Tempo",
            "clock" to "Relógio", "music" to "Música", "phone" to "Telefone", "places" to "Para onde", "departure" to "Próxima partida",
            "sentry" to "Sentry", "speed" to "Velocidade", "session" to "Sessão de carga", "wait" to "Enquanto espera",
            "target" to "Alvo de carga", "lock" to "Trava", "trunk" to "Porta-malas", "windows" to "Vidros",
            "findcar" to "Encontrar carro", "tyres" to "Pneus", "drivepanel" to "Direção (velocidade, kW e botões)"
        )
        fun widgetName(ref: String): String = NAMES[ref] ?: when {
            ref.startsWith("@pane:") -> "Painel de app"
            ref.startsWith("app:") -> ref.removePrefix("app:")
            ref.startsWith("custom:") || ref.startsWith("bundled:") -> "Meu widget"
            else -> ref
        }
    }
}

class AddWidgetSheet(
    context: Context,
    look: ResolvedLook,
    private val apps: List<AppEntry>,
    private val customDocs: Map<String, String>, // id -> label
    private val onAdd: (ref: String, span: GlassSpan) -> Unit,
    private val onClose: () -> Unit
) : FrameLayout(context) {
    private val look = look
    private var tab = "widgets"
    private var query = ""
    private lateinit var body: LinearLayout
    private lateinit var tabsRow: LinearLayout

    init {
        setBackgroundColor(if (look.isLight) 0xCCEEF2F0.toInt() else 0xCC030807.toInt())
        isClickable = true
        setOnClickListener { onClose() }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18), context.dp(14), context.dp(18), context.dp(12))
            background = gradientBg(look.panel, 22f, look.panelStroke, 1f, context)
            isClickable = true
        }
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(context.dp(26), context.dp(20), context.dp(26), context.dp(20))
        })
        val header = context.horizontalRow()
        header.addView(context.textView("Widgets para adicionar", 16f, look.text, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(context.actionButton("Fechar", look) { onClose() })
        panel.addView(header)
        tabsRow = context.horizontalRow()
        tabsRow.setPadding(0, context.dp(10), 0, context.dp(8))
        panel.addView(tabsRow)
        val search = EditText(context).apply {
            hint = "Buscar widget ou app"
            setTextColor(look.text); setHintTextColor(look.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            background = gradientBg(look.chipBg, 12f, LookResolver.withAlpha(look.text, .10f), 1f, context)
            setPadding(context.dp(12), context.dp(7), context.dp(12), context.dp(7))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { query = s?.toString()?.trim().orEmpty().lowercase(); rebuild() }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        panel.addView(search, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(context).apply { isFillViewport = true }
        body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, context.dp(8), 0, 0) }
        scroll.addView(body, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
        panel.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        rebuild()
    }

    private fun rebuild() {
        tabsRow.removeAllViews()
        val tabs = listOf("widgets" to "Widgets", "apps" to "Apps", "mine" to "Meus widgets")
        for ((id, label) in tabs) {
            val sel = tab == id
            val b = context.textView(label, 11.5f, if (sel) look.onAccent else look.textMuted, bold = sel)
            b.pillButton(if (sel) look.accent else look.chipBg, if (sel) look.onAccent else look.textMuted, 11f, 12, 6, 11.5f, sel)
            b.setOnClickListener { tab = id; rebuild() }
            tabsRow.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(6) })
        }
        body.removeAllViews()
        when (tab) {
            "widgets" -> {
                val kinds = CardCatalog.KINDS.filter { it.group == CardCatalog.Group.NEW || it.group == CardCatalog.Group.GLASS }
                val grid = GridLayoutBuilder(context, 3).also {
                    it.lookBg = { look.panelAlt }; it.lookText = { look.text }; it.lookMuted = { look.textMuted }
                }
                for (kind in kinds) {
                    val label = try { context.getString(kind.labelRes) } catch (_: Throwable) { kind.id }
                    if (query.isNotEmpty() && !label.lowercase().contains(query) && !kind.id.contains(query)) continue
                    grid.addTile(label, kind.id) {
                        onAdd(kind.id, kind.preferred)
                        onClose()
                    }
                }
                body.addView(grid.view)
                val special = context.horizontalRow()
                special.setPadding(0, context.dp(10), 0, 0)
                for ((ref, label, span) in listOf(
                    Triple("@hero", "Carro / Studio", GlassSpan(7, 4)),
                    Triple("@scene", "Cena ao vivo", GlassSpan(6, 4)),
                    Triple("@pane:0", "Painel de app / mapa", GlassSpan(7, 5))
                )) {
                    if (query.isNotEmpty() && !label.lowercase().contains(query)) continue
                    val b = context.actionButton("+ $label", look) { onAdd(ref, span); onClose() }
                    special.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(6) })
                }
                body.addView(special)
            }
            "apps" -> {
                val grid = GridLayoutBuilder(context, 4).also {
                    it.lookBg = { look.panelAlt }; it.lookText = { look.text }; it.lookMuted = { look.textMuted }
                }
                for (a in apps) {
                    if (query.isNotEmpty() && !a.label.lowercase().contains(query) && !a.pkg.lowercase().contains(query)) continue
                    grid.addAppTile(a) {
                        onAdd("app:${a.pkg}", GlassSpan(2, 2))
                        onClose()
                    }
                }
                body.addView(grid.view)
            }
            "mine" -> {
                if (customDocs.isEmpty()) {
                    body.addView(context.textView("Nenhum widget próprio ainda. Crie um no Widget Builder do OverDrive.", 12f, look.textMuted).apply {
                        setPadding(0, context.dp(8), 0, 0)
                    })
                } else {
                    for ((id, label) in customDocs) {
                        if (query.isNotEmpty() && !label.lowercase().contains(query)) continue
                        val b = context.actionButton("+ $label", look) { onAdd(id, GlassSpan(3, 2)); onClose() }
                        body.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = context.dp(6)
                        })
                    }
                }
            }
        }
    }
}

/** Small helper laying out equally-sized cells in rows (GridLayout column widths need fixed px cells). */
class GridLayoutBuilder(private val context: Context, private val columns: Int) {
    val view = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var row: LinearLayout? = null
    private var count = 0
    private val cellWidth = ((context.resources.displayMetrics.widthPixels - context.dp(110)) / columns).coerceAtLeast(context.dp(120))

    private fun ensureRow() {
        if (row == null || count >= columns) {
            row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
            view.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            count = 0
        }
    }

    fun addTile(label: String, sub: String, onClick: () -> Unit) {
        ensureRow()
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(6), context.dp(6), context.dp(6), context.dp(6))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(10), context.dp(9), context.dp(10), context.dp(9))
            background = gradientBg(context.let { lookBg() }, 13f, context.let { LookResolver.withAlpha(0xFFFFFFFF.toInt(), 0.12f) }, 1f, context)
        }
        card.addView(context.textView(label, 12f, context.let { lookText() }, bold = true))
        val s = context.textView(sub, 10f, context.let { lookMuted() })
        s.setPadding(0, context.dp(3), 0, 0)
        card.addView(s)
        cell.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        row!!.addView(cell, LinearLayout.LayoutParams(cellWidth, LinearLayout.LayoutParams.WRAP_CONTENT))
        count++
    }

    fun addAppTile(app: AppEntry, onClick: () -> Unit) {
        ensureRow()
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(context.dp(5), context.dp(7), context.dp(5), context.dp(7))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val iv = ImageView(context).apply { setImageDrawable(app.icon) }
        cell.addView(iv, LinearLayout.LayoutParams(context.dp(40), context.dp(40)))
        val name = context.textView(app.label, 10.5f, context.let { lookText() }).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, context.dp(4), 0, 0)
        }
        cell.addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        row!!.addView(cell, LinearLayout.LayoutParams(cellWidth, LinearLayout.LayoutParams.WRAP_CONTENT))
        count++
    }

    // Set by AddWidgetSheet before adding items so tiles use the active theme colours.
    var lookBg: () -> Int = { 0xFF0C1B17.toInt() }
    var lookText: () -> Int = { 0xFFE7F2ED.toInt() }
    var lookMuted: () -> Int = { 0xA8E7F2ED.toInt() }
}
