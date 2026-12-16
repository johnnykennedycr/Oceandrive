package com.overdrive.launcher

import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class BarEditorOverlay(
    context: Context,
    private var look: ResolvedLook,
    private val apps: List<AppEntry>,
    private val prefs: LauncherPrefs,
    private val dockInfo: (String) -> Pair<Drawable?, String>,
    private val onChanged: () -> Unit,
    private val onClose: () -> Unit
) : FrameLayout(context) {

    private lateinit var content: LinearLayout
    private lateinit var dock: MutableList<String>
    private lateinit var nav: MutableList<String>
    private val navOptions = listOf(
        "back" to "Voltar", "home" to "Home", "recents" to "Recentes", "split" to "Dividir tela",
        "drawer" to "Gaveta de apps", "screen_off" to "Tela desligada", "rotate" to "Girar tela"
    )

    init {
        setBackgroundColor(if (look.isLight) 0xCCEEF2F0.toInt() else 0xCC030807.toInt())
        isClickable = true
        setOnClickListener { onClose() }
        dock = prefs.loadBar().dock.toMutableList()
        nav = prefs.loadBar().nav.toMutableList()
        val scroll = ScrollView(context).apply { isFillViewport = true; isClickable = true }
        content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(16), context.dp(20), context.dp(16))
            background = gradientBg(look.panel, 24f, look.panelStroke, 1f, context)
            isClickable = true
        }
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(context.dp(28), context.dp(22), context.dp(28), context.dp(22))
        })
        rebuild()
    }

    fun refreshLook(l: ResolvedLook) { look = l; rebuild() }

    private fun rebuild() {
        content.removeAllViews()
        content.addView(context.textView("Barra e dock", 20f, look.text, bold = true))
        val topRow = context.horizontalRow()
        topRow.addView(context.textView("Arraste itens no editor visual do tema; aqui você adiciona, reordena e remove. Toque num item para removê-lo.", 11.5f, look.textMuted),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val close = context.actionButton("Fechar", look, true) { onClose() }
        topRow.addView(close)
        content.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(4) })

        content.addView(context.sectionLabel("Apps do dock (${dock.size}/10)", look.textMuted))
        val dockCol = context.verticalColumn()
        for ((i, entry) in dock.withIndex()) {
            val (icon, label) = dockInfo(entry)
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(10), context.dp(7), context.dp(10), context.dp(7))
                background = gradientBg(look.chipBg, 12f, LookResolver.withAlpha(look.text, 0.08f), 1f, context)
            }
            val iv = ImageView(context).apply {
                if (icon != null) setImageDrawable(icon) else setImageResource(R.drawable.ic_apps)
                if (icon == null) setColorFilter(look.text)
            }
            card.addView(iv, LinearLayout.LayoutParams(context.dp(30), context.dp(30)).apply { marginEnd = context.dp(10) })
            card.addView(context.textView(label, 13f, look.text, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            fun small(text: String, action: () -> Unit) {
                val b = context.textView(text, 12f, look.text, bold = true)
                b.pillButton(look.chipBg, look.text, 9f, 9, 5, 12f, true)
                b.setOnClickListener { action() }
                card.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = context.dp(5) })
            }
            small("\u2191") { if (i > 0) { val t = dock[i]; dock[i] = dock[i - 1]; dock[i - 1] = t; save() } }
            small("\u2193") { if (i < dock.size - 1) { val t = dock[i]; dock[i] = dock[i + 1]; dock[i + 1] = t; save() } }
            small("Remover") { dock.removeAt(i); save() }
            dockCol.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(6) })
        }
        content.addView(dockCol)
        val addDock = context.actionButton("+ Adicionar app ao dock", look, true) { pickDockApp() }
        content.addView(addDock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(4) })

        content.addView(context.sectionLabel("Teclas de navegação", look.textMuted))
        val navWrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for ((id, label) in navOptions) {
            val checked = nav.contains(id)
            navWrap.addView(SwitchRow(context, label, null, checked, look) { on ->
                if (on) { if (!nav.contains(id)) nav.add(id) } else nav.remove(id)
                saveNav()
            })
        }
        content.addView(navWrap)
        val reset = context.actionButton("Restaurar barra padrão", look) {
            dock = BarConfig.DEFAULT_DOCK.toMutableList()
            nav = BarConfig.DEFAULT_NAV.toMutableList()
            save()
        }
        content.addView(reset, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(10) })
    }

    private fun save() {
        prefs.setDock(dock.toList())
        onChanged()
        rebuild()
    }

    private fun saveNav() {
        prefs.setNav(nav.toList())
        onChanged()
        rebuild()
    }

    private fun pickDockApp() {
        if (dock.size >= 10) {
            AlertDialog.Builder(context).setTitle("Dock cheio").setMessage("O dock já tem 10 apps. Remova um primeiro.").setPositiveButton("Ok", null).show()
            return
        }
        val roles = listOf(
            "role:maps" to "Mapas", "role:media" to "Mídia", "role:phone" to "Telefone",
            "role:cameras" to "Câmeras", "od" to "OverDrive", "drawer" to "Gaveta de apps"
        ).filter { it.first == "drawer" || dockInfo(it.first).second.isNotBlank() }
        val entries = ArrayList<Pair<String, String>>()
        for (r in roles) if (!dock.contains(r.first)) entries.add(r.first to r.second)
        for (a in apps) {
            val value = "app:${a.pkg}"
            if (!dock.contains(value)) entries.add(value to a.label)
        }
        val labels = entries.map { it.second }.toTypedArray()
        AlertDialog.Builder(context).setTitle("Adicionar ao dock")
            .setItems(labels) { _, which ->
                val value = entries.getOrNull(which)?.first ?: return@setItems
                if (!dock.contains(value)) dock.add(value)
                save()
            }.setNegativeButton("Cancelar", null).show()
    }
}
