package com.overdrive.launcher

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class AppDrawerOverlay(
    context: Context,
    private val look: ResolvedLook,
    private val apps: List<AppEntry>,
    private val prefs: LauncherPrefs,
    private val onLaunch: (AppEntry) -> Unit,
    private val onClose: () -> Unit,
    private val onOpenInPane: ((String) -> Unit)? = null
) : FrameLayout(context) {

    private var query = ""
    private var category = "all"
    private var sort = "az"
    private var showHidden = false
    private var favorites = prefs.favorites().toMutableList()
    private var hidden = prefs.hiddenApps().toMutableSet()
    private lateinit var grid: GridLayout
    private lateinit var gridScroll: ScrollView
    private lateinit var emptyView: TextView
    private lateinit var hiddenToggle: TextView
    private lateinit var search: EditText

    init {
        setBackgroundColor(if (look.isLight) 0xDDEEF2F0.toInt() else 0xDD030807.toInt())
        isClickable = true
        setOnClickListener { onClose() }
        build()
    }

    private fun build() {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18), context.dp(14), context.dp(18), context.dp(14))
            background = gradientBg(look.panel, 22f, look.panelStroke, 1f, context)
            isClickable = true
        }
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(context.dp(22), context.dp(18), context.dp(22), context.dp(18))
        })
        // header
        val header = context.horizontalRow()
        val title = context.textView("APLICATIVOS", 15f, look.text, bold = true).apply { letterSpacing = 0.1f }
        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val hiddenCount = hidden.size
        hiddenToggle = context.textView(
            if (hiddenCount > 0) (if (showHidden) "Ocultos · ${hiddenCount} · Ocultar" else "Ocultos · $hiddenCount · Mostrar")
            else "Ocultos · 0",
            11f, if (showHidden) look.accent else look.textMuted, bold = true
        )
        hiddenToggle.pillButton(look.chipBg, if (showHidden) look.accent else look.textMuted, 11f, 10, 6, 11f, true)
        hiddenToggle.setOnClickListener {
            if (hidden.isEmpty()) return@setOnClickListener
            showHidden = !showHidden
            refreshHeaderAndGrid()
        }
        header.addView(hiddenToggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = context.dp(8)
        })
        val close = context.textView("Fechar", 12f, look.textMuted, bold = true)
        close.pillButton(look.chipBg, look.textMuted, 11f, 12, 6, 12f, true)
        close.setOnClickListener { onClose() }
        header.addView(close)
        panel.addView(header)

        // search row
        val searchRow = context.horizontalRow()
        searchRow.setPadding(0, context.dp(10), 0, context.dp(8))
        search = EditText(context).apply {
            hint = "Buscar apps, ajustes e controles do carro"
            setTextColor(look.text)
            setHintTextColor(look.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setSingleLine(true)
            background = gradientBg(look.chipBg, 13f, LookResolver.withAlpha(look.text, 0.10f), 1f, context)
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s?.toString()?.trim().orEmpty().lowercase()
                    refreshGrid()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        searchRow.addView(search, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sortBtn = context.textView(sortLabel(), 11f, look.textMuted, bold = true).apply {
            pillButton(look.chipBg, look.textMuted, 11f, 10, 7, 11f)
            setOnClickListener {
                sort = when (sort) { "az" -> "recent"; "recent" -> "used"; else -> "az" }
                text = sortLabel()
                refreshGrid()
            }
        }
        searchRow.addView(sortBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8)
        })
        panel.addView(searchRow)

        // category tabs
        val tabs = context.horizontalRow()
        val cats = listOf("all" to "Todos", "fav" to "Favoritos", "car" to "Carro", "media" to "Mídia", "nav" to "Navegação", "tools" to "Ferramentas")
        for ((id, label) in cats) {
            val tv = context.textView(label, 11.5f, if (category == id) look.onAccent else look.textMuted, bold = category == id)
            tv.pillButton(if (category == id) look.accent else look.chipBg, if (category == id) look.onAccent else look.textMuted, 12f, 11, 6, 11.5f, category == id)
            tv.setOnClickListener { category = id; refreshGrid() }
            tabs.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = context.dp(6)
            })
        }
        val allRow = ScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }
        panel.addView(allRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // hidden apps row
        // grid in scroll
        gridScroll = ScrollView(context).apply { isFillViewport = true }
        val gridWrap = FrameLayout(context)
        grid = GridLayout(context).apply {
            columnCount = 6
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }
        emptyView = context.textView("Nada encontrado. Tente outra palavra.", 12f, look.textMuted).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        gridWrap.addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        gridWrap.addView(emptyView, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(80), Gravity.CENTER))
        gridScroll.addView(gridWrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        panel.addView(gridScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = context.dp(8) })
        refreshGrid()
    }

    private fun sortLabel(): String = when (sort) {
        "recent" -> "Recentes"; "used" -> "Mais usados"; else -> "A–Z"
    }

    private fun hiddenListLabel(): String {
        val n = hidden.size
        return if (n == 0) "Ocultos · 0"
        else if (showHidden) "Ocultos · $n · Ocultar" else "Ocultos · $n · Mostrar"
    }

    private fun refreshHeaderAndGrid() {
        hiddenToggle.text = hiddenListLabel()
        hiddenToggle.pillButton(look.chipBg, if (showHidden) look.accent else look.textMuted, 11f, 10, 6, 11f, true)
        refreshGrid()
    }

    private fun matchesCategory(a: AppEntry): Boolean {
        if (category == "all") return true
        if (category == "fav") return favorites.contains(a.pkg)
        val l = (a.label + " " + a.pkg).lowercase()
        return when (category) {
            "car" -> a.pkg.startsWith("com.byd") || a.pkg == "com.overdrive.app" || l.contains("carro") || l.contains("vehicle") || l.contains("camera") || l.contains("park")
            "media" -> l.contains("music") || l.contains("música") || l.contains("spotify") || l.contains("radio") || l.contains("podcast") || l.contains("player") || l.contains("video") || l.contains("youtube") || l.contains("sound")
            "nav" -> l.contains("map") || l.contains("waze") || l.contains("nav") || l.contains("gps") || l.contains("amap") || l.contains("baidu")
            "tools" -> l.contains("setting") || l.contains("config") || l.contains("file") || l.contains("clock") || l.contains("calendar") || l.contains("calc") || l.contains("browser") || l.contains("chrome")
            else -> true
        }
    }

    private fun refreshGrid() {
        grid.removeAllViews()
        var list = apps.filter { a ->
            (if (showHidden) hidden.contains(a.pkg) else !hidden.contains(a.pkg)) &&
                matchesCategory(a) &&
                (query.isEmpty() || a.label.lowercase().contains(query) || a.pkg.lowercase().contains(query))
        }
        when (sort) {
            "recent" -> list = list.sortedByDescending { prefs.appUsage(it.pkg) }
            "used" -> list = list.sortedByDescending { prefs.appUsage(it.pkg) }
            else -> list = list.sortedBy { it.label.lowercase() }
        }
        if (category == "fav" && query.isEmpty()) {
            list = list.sortedBy { favorites.indexOf(it.pkg).let { i -> if (i < 0) 99 else i } }
        }
        emptyView.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        val avail = (resources.displayMetrics.widthPixels - context.dp(120)).coerceAtLeast(context.dp(480))
        val cellW = avail / 6
        for (a in list) {
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(context.dp(4), context.dp(8), context.dp(4), context.dp(8))
                isClickable = true
                setOnClickListener {
                    prefs.bumpAppUsage(a.pkg)
                    onLaunch(a)
                }
                setOnLongClickListener {
                    showAppMenu(a)
                    true
                }
            }
            val iv = ImageView(context).apply { setImageDrawable(a.icon) }
            cell.addView(iv, LinearLayout.LayoutParams(context.dp(46), context.dp(46)))
            val name = context.textView(a.label, 11f, look.text).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, context.dp(5), 0, 0)
            }
            cell.addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (favorites.contains(a.pkg)) {
                val star = context.textView("\u2605", 9f, look.accent)
                cell.addView(star)
            }
            grid.addView(cell, GridLayout.LayoutParams().apply {
                width = cellW
                height = LinearLayout.LayoutParams.WRAP_CONTENT
            })
        }
    }

    private fun showAppMenu(a: AppEntry) {
        val isFav = favorites.contains(a.pkg)
        val isHidden = hidden.contains(a.pkg)
        val options = ArrayList<Pair<String, () -> Unit>>()
        options.add((if (isFav) "Remover dos favoritos" else "Adicionar aos favoritos") to {
            if (isFav) favorites.remove(a.pkg) else if (!favorites.contains(a.pkg)) favorites.add(a.pkg)
            prefs.setFavorites(favorites)
            refreshGrid()
        })
        options.add((if (isHidden) "Mostrar app" else "Ocultar app") to {
            if (isHidden) hidden.remove(a.pkg) else hidden.add(a.pkg)
            prefs.setHiddenApps(hidden)
            refreshHeaderAndGrid()
        })
        if (onOpenInPane != null) options.add("Abrir em painel" to {
            hidden.remove(a.pkg); prefs.setHiddenApps(hidden)
            onOpenInPane.invoke(a.pkg)
            onClose()
        })
        options.add("Informações do app" to {
            try {
                context.startActivity(android.content.Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", a.pkg, null)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Throwable) {}
        })
        val labels = options.map { it.first }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle(a.label)
            .setItems(labels) { _, which -> options.getOrNull(which)?.second?.invoke() }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
