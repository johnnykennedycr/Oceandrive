package com.overdrive.launcher

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.util.Calendar
import java.util.Locale

class CustomiseOverlay(
    context: Context,
    private var look: ResolvedLook,
    private val prefs: LauncherPrefs,
    private val layoutStore: LayoutStore,
    private val resolveLook: () -> ResolvedLook,
    private val currentModeProvider: () -> DriveMode,
    private val carInfo: () -> Pair<String?, Int>,
    private val summaryProvider: () -> org.json.JSONObject?,
    private val onChanged: () -> Unit,
    private val onClose: () -> Unit,
    private val onOpenEdit: () -> Unit,
    private val onPickPhoto: (DriveMode?) -> Unit,
    private val onOpenBarEditor: () -> Unit,
    private val onOpenOverDrive: () -> Unit,
    initialSection: String = "theme"
) : FrameLayout(context) {

    private var cfg: LookConfig = prefs.loadLook()
    private var bar: BarConfig = prefs.loadBar()
    private var section = initialSection
    private lateinit var navList: LinearLayout
    private lateinit var bodyScroll: ScrollView
    private lateinit var body: LinearLayout
    private var layoutMode: DriveMode = currentModeProvider()
    private var wallpaperSlot: DriveMode? = null // null = all
    private var presetOnlyMode = false

    private val sections = listOf(
        "theme" to "Tema & cores",
        "wallpaper" to "Papel de parede",
        "car" to "Meu carro",
        "layouts" to "Layouts & painéis",
        "widgets" to "Widgets",
        "strip" to "Faixa superior",
        "bar" to "Barra & dock",
        "units" to "Unidades & relógio",
        "behaviour" to "Comportamento"
    )

    init {
        setBackgroundColor(if (look.isLight) 0xF4EEF2F0.toInt() else 0xF4030807.toInt())
        isClickable = true
        build()
        select(section)
    }

    fun refreshLook(newLook: ResolvedLook) {
        look = newLook
        cfg = prefs.loadLook()
        bar = prefs.loadBar()
        select(section)
    }

    private fun build() {
        val root = context.horizontalRow()
        root.gravity = Gravity.TOP
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // sidebar
        val side = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(18), context.dp(14), context.dp(14))
            background = gradientBg(if (look.isLight) 0xFFF9FBFA.toInt() else 0xFF07120F.toInt(), 0f, look.panelStroke, 1f, context)
        }
        side.addView(context.textView("Personalizar", 22f, look.text, bold = true))
        side.addView(context.textView("Ajuste o visual, os modos e a Home", 11f, look.textMuted).apply {
            setPadding(0, context.dp(3), 0, context.dp(4))
        })
        val versionLabel = try {
            val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
            "OceanLauncher ${pkg.versionName ?: pkg.longVersionCode.toString()} (${pkg.longVersionCode})"
        } catch (_: Throwable) { "OceanLauncher" }
        side.addView(context.textView(versionLabel, 10f, look.textMuted).apply {
            setPadding(0, 0, 0, context.dp(14))
        })
        navList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val navScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(navList, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        side.addView(navScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val close = context.actionButton("Fechar", look) { onClose() }
        side.addView(close, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(8)
        })
        root.addView(side, LinearLayout.LayoutParams(context.dp(196), LayoutParams.MATCH_PARENT))
        // body
        bodyScroll = ScrollView(context).apply { isFillViewport = true }
        body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(24), context.dp(18), context.dp(26), context.dp(24))
        }
        bodyScroll.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        root.addView(bodyScroll, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    private fun rebuildNav() {
        navList.removeAllViews()
        for ((id, label) in sections) {
            val selected = id == section
            val tv = context.textView(label, 13f, if (selected) look.accent else look.text, bold = selected)
            tv.gravity = Gravity.CENTER_VERTICAL
            tv.setPadding(context.dp(12), context.dp(11), context.dp(10), context.dp(11))
            tv.background = gradientBg(
                if (selected) LookResolver.withAlpha(look.accent, 0.14f) else 0x00000000,
                12f, if (selected) LookResolver.withAlpha(look.accent, 0.25f) else null, 1f, context
            )
            tv.setOnClickListener { select(id) }
            navList.addView(tv, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(3)
            })
        }
    }

    private fun select(id: String) {
        section = id
        rebuildNav()
        body.removeAllViews()
        val scrollY = bodyScroll.scrollY
        when (id) {
            "theme" -> buildTheme()
            "wallpaper" -> buildWallpaper()
            "car" -> buildCar()
            "layouts" -> buildLayouts()
            "widgets" -> buildWidgets()
            "strip" -> buildStrip()
            "bar" -> buildBar()
            "units" -> buildUnits()
            "behaviour" -> buildBehaviour()
        }
        bodyScroll.post { bodyScroll.scrollTo(0, scrollY) }
    }

    private fun applyConfig(change: (LookConfig) -> LookConfig = { it }, block: (() -> Unit)? = null) {
        cfg = change(cfg)
        prefs.saveLook(cfg)
        look = resolveLook()
        onChanged()
        block?.invoke()
    }

    private fun applyBar(change: (BarConfig) -> BarConfig) {
        bar = change(bar)
        prefs.saveBar(bar)
        look = resolveLook()
        onChanged()
        select(section)
    }

    private fun header(title: String, subtitle: String) {
        body.addView(context.textView(title, 20f, look.text, bold = true))
        if (subtitle.isNotEmpty()) {
            body.addView(context.textView(subtitle, 12f, look.textMuted).apply {
                setPadding(0, context.dp(4), 0, context.dp(10))
            })
        }
    }

    private fun sectionTitle(t: String) = body.addView(context.sectionLabel(t, look.textMuted))

    private fun horizontalCards(items: List<Triple<String, String, Boolean>>, onPick: (Int) -> Unit) {
        val row = context.horizontalRow()
        row.gravity = Gravity.TOP
        for ((i, item) in items.withIndex()) {
            val (title, sub, selected) = item
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                background = gradientBg(
                    if (selected) LookResolver.withAlpha(look.accent, if (look.isLight) 0.12f else 0.16f) else look.chipBg,
                    16f,
                    if (selected) look.accent else LookResolver.withAlpha(look.text, 0.10f),
                    if (selected) 1.8f else 1f, context
                )
                isClickable = true
                setOnClickListener { onPick(i) }
            }
            val titleRow = context.horizontalRow()
            val dot = View(context).apply {
                background = gradientBg(if (selected) look.accent else look.textMuted, 10f, null, 1f, context)
            }
            titleRow.addView(dot, LinearLayout.LayoutParams(context.dp(8), context.dp(8)).apply { marginEnd = context.dp(7) })
            titleRow.addView(context.textView(title, 13f, look.text, bold = true))
            card.addView(titleRow)
            val s = context.textView(sub, 10.5f, look.textMuted)
            s.setPadding(0, context.dp(4), 0, 0)
            card.addView(s)
            row.addView(card, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = if (i < items.size - 1) context.dp(10) else 0
            })
        }
        body.addView(row)
    }

    private fun sliderRow(title: String, value: Float, min: Float, max: Float, format: (Float) -> String, onChange: (Float) -> Unit, onChangeFinished: (Float) -> Unit = {}) {
        val wrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, context.dp(5), 0, context.dp(4)) }
        val head = context.horizontalRow()
        head.addView(context.textView(title, 12.5f, look.text), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val valueTv = context.textView(format(value), 11.5f, look.textMuted, bold = true)
        head.addView(valueTv)
        wrap.addView(head)
        val sb = SeekBar(context)
        sb.max = 100
        sb.progress = (((value - min) / (max - min)) * 100f).toInt().coerceIn(0, 100)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val v = min + (max - min) * progress / 100f
                valueTv.text = format(v)
                onChange(v)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val v = min + (max - min) * (seekBar?.progress ?: 0) / 100f
                onChangeFinished(v)
            }
        })
        wrap.addView(sb, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(30)))
        body.addView(wrap)
    }

    // ── Theme & colours ──────────────────────────────────────────────────────────────────────────────────────

    private fun buildTheme() {
        header("Tema e cores", "Escolha o visual do OceanLauncher. Tudo aqui aparece na Home e nos cartões na hora.")
        body.addView(SwitchRow(context, "Liquid Glass", "Vidro claro de dia e mínimo escuro à noite, seguindo o dia/noite do carro. Desligado volta ao tema abaixo, sem mudar o layout.", cfg.liquidGlass, look) { on ->
            applyConfig({ it.copy(liquidGlass = on) })
            select(section)
        })
        body.addView(SwitchRow(context, "Carro 3D atrás dos cards", "O modelo 3D do carro no meio da Home, atrás dos widgets e desfocado. Desligado por padrão; ligar não muda o layout nem os toques.", cfg.car3dBackdrop, look) { on ->
            applyConfig({ it.copy(car3dBackdrop = on) })
            select(section)
        })
        body.addView(SwitchRow(context, "Pausar som ao ligar", "A central retoma sozinha o último som salvo no carro ao acordar. Ligado, o Ocean pausa essa reprodução quando a Home abre; o play que você apertar depois funciona normal.", cfg.pauseMediaOnWake, look) { on ->
            applyConfig({ it.copy(pauseMediaOnWake = on) })
        })
        sectionTitle("Tema")
        horizontalCards(listOf(
            Triple("Glass", "Noite e dia · padrão", cfg.theme == ThemeChoice.GLASS),
            Triple("Glass Day", "Porcelana · sempre claro", cfg.theme == ThemeChoice.GLASS_DAY),
            Triple("Clear", "Mínimo · foco na direção", cfg.theme == ThemeChoice.CLEAR),
            Triple("Auto", "Noite / dia pelo carro", cfg.theme == ThemeChoice.AUTO)
        )) { i ->
            applyConfig({ it.copy(theme = ThemeChoice.entries[i]) })
            select(section)
        }
        sectionTitle("Cor de destaque")
        val swatchRow = context.horizontalRow()
        val accents = AccentChoice.entries
        for (a in accents) {
            val color = when (a) {
                AccentChoice.PAINT -> carInfo().second.takeIf { it != 0 } ?: 0xFFE8E8EC.toInt()
                AccentChoice.COLOUR -> cfg.accentColour
                else -> a.color
            }
            val view = View(context).apply {
                background = gradientBg(color, 24f, if (cfg.accent == a) look.accent else LookResolver.withAlpha(look.text, 0.2f), if (cfg.accent == a) 2.4f else 1f, context)
                setOnClickListener {
                    applyConfig({ it.copy(accent = a) })
                    select(section)
                }
            }
            swatchRow.addView(view, LinearLayout.LayoutParams(context.dp(34), context.dp(34)).apply { marginEnd = context.dp(8) })
            if (a == AccentChoice.SILVER) {
                val label = context.textView("Cor do carro / sua cor", 10f, look.textMuted)
                swatchRow.addView(label, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = context.dp(2) })
            }
        }
        body.addView(swatchRow)
        if (cfg.accent == AccentChoice.COLOUR) {
            val row = context.horizontalRow()
            row.setPadding(0, context.dp(8), 0, 0)
            val hex = context.textView(String.format(Locale.US, "#%06X", cfg.accentColour and 0xFFFFFF), 12f, look.text, bold = true)
            hex.pillButton(look.chipBg, look.text, 10f, 12, 6, 12f, true)
            hex.setOnClickListener {
                val input = EditText(context).apply {
                    setText(String.format(Locale.US, "#%06X", cfg.accentColour and 0xFFFFFF))
                    hint = "#RRGGBB"
                }
                AlertDialog.Builder(context).setTitle("Cor personalizada").setView(input)
                    .setPositiveButton("Usar") { _, _ ->
                        val text = input.text.toString().trim().removePrefix("#")
                        val parsed = try { android.graphics.Color.parseColor("#$text") } catch (_: Throwable) { null }
                        if (parsed != null) {
                            applyConfig({ it.copy(accentColour = parsed or 0xFF000000.toInt()) })
                            select(section)
                        }
                    }.setNegativeButton("Cancelar", null).show()
            }
            row.addView(hex)
            body.addView(row)
        }
        body.addView(SwitchRow(context, "Seguir a luz ambiente do carro", "O destaque acompanha a luz interna do carro, ao vivo", cfg.accentMatchAmbient, look) { on ->
            applyConfig({ it.copy(accentMatchAmbient = on) })
        })
        body.addView(SwitchRow(context, "Cor do papel de parede", "Usa a cor dominante da sua foto como destaque", cfg.matchWallpaper, look) { on ->
            applyConfig({ it.copy(matchWallpaper = on) })
        })
        body.addView(SwitchRow(context, "Pace", "Verde dentro do limite, âmbar acima e vermelho no ponto escolhido", cfg.accentPace, look) { on ->
            applyConfig({ it.copy(accentPace = on) })
        })
        if (cfg.accentPace) {
            sliderRow("Vermelho acima do limite", (cfg.paceRedOver - 5).toFloat(), 0f, 15f,
                format = { f -> "${5 + f.toInt()}%" }, onChange = { _ -> }, onChangeFinished = { f ->
                    applyConfig({ c -> c.copy(paceRedOver = 5 + f.toInt()) })
                })
            sliderRow("Sem placa de limite (km/h)", cfg.paceNoLimit.toFloat(), 30f, 150f,
                format = { f -> "${f.toInt()} km/h" }, onChange = { _ -> }, onChangeFinished = { f ->
                    applyConfig({ c -> c.copy(paceNoLimit = f.toInt()) })
                })
        }
        sectionTitle("Tipografia")
        horizontalCards(FontChoice.entries.map { Triple(it.label, it.about, cfg.font == it) }) { i ->
            applyConfig({ it.copy(font = FontChoice.entries[i]) })
            select(section)
        }
        sectionTitle("Acabamento")
        body.addView(context.textView("Cantos", 12.5f, look.text).apply { setPadding(0, context.dp(6), 0, context.dp(4)) })
        val corners = SegmentedControl(context, CornerChoice.entries.map { it.label }, CornerChoice.entries.indexOf(cfg.corners), look) { i ->
            applyConfig({ it.copy(corners = CornerChoice.entries[i]) })
            select(section)
        }
        body.addView(corners)
        body.addView(context.textView("Estilo do vidro", 12.5f, look.text).apply { setPadding(0, context.dp(10), 0, context.dp(4)) })
        val style = SegmentedControl(context, GlassStyle.entries.map { it.label }, GlassStyle.entries.indexOf(cfg.glassStyle), look) { i ->
            applyConfig({ it.copy(glassStyle = GlassStyle.entries[i]) })
            select(section)
        }
        body.addView(style)
        sliderRow("Profundidade do vidro", cfg.glassDepth, 0f, 1f,
            format = { f -> "${(f * 100).toInt()}%" }, onChange = { _ -> }, onChangeFinished = { f ->
                applyConfig({ c -> c.copy(glassDepth = f) })
            })
        sliderRow("Transparência", cfg.transparency, 0f, 1f,
            format = { f -> "${(f * 100).toInt()}%" }, onChange = { _ -> }, onChangeFinished = { f ->
                applyConfig({ c -> c.copy(transparency = f) })
            })
        sliderRow("Desfoque", cfg.blur, 0f, 32f,
            format = { f -> "${f.toInt()}" }, onChange = { _ -> }, onChangeFinished = { f ->
                applyConfig({ c -> c.copy(blur = f) })
            })
        body.addView(context.textView("Movimento", 12.5f, look.text).apply { setPadding(0, context.dp(10), 0, context.dp(4)) })
        body.addView(SegmentedControl(context, MotionChoice.entries.map { it.label }, MotionChoice.entries.indexOf(cfg.motion), look) { i ->
            applyConfig({ it.copy(motion = MotionChoice.entries[i]) })
            select(section)
        })
        body.addView(context.textView("Dia / noite", 12.5f, look.text).apply { setPadding(0, context.dp(10), 0, context.dp(4)) })
        body.addView(SegmentedControl(context, DayNightChoice.entries.map { it.label }, DayNightChoice.entries.indexOf(cfg.dayNight), look) { i ->
            applyConfig({ it.copy(dayNight = DayNightChoice.entries[i]) })
            select(section)
        })
        body.addView(SwitchRow(context, "Reduzir movimento", "Segue Android quando ativo; pausa animações e transições", cfg.reduceMotion, look) { on ->
            applyConfig({ it.copy(reduceMotion = on) })
        })
        body.addView(SwitchRow(context, "Cluster segue dia / noite", "Os layouts do OverDrive no cluster acompanham o dia ou noite do launcher", cfg.clusterFollowsDayNight, look) { on ->
            applyConfig({ it.copy(clusterFollowsDayNight = on) })
        })
        body.addView(context.textView("Tamanho do texto: segue o tamanho de fonte do Android, até 125%.", 11.5f, look.textMuted).apply {
            setPadding(0, context.dp(10), 0, 0)
        })
    }

    // ── Wallpaper ────────────────────────────────────────────────────────────────────────────────────────────

    private fun buildWallpaper() {
        header("Papel de parede e cena", "Studio com o seu carro, sua foto em vidro fosco ou uma cena animada. Cada modo pode guardar o seu.")
        body.addView(SwitchRow(context, "Um papel de parede para cada modo", "Estacionado, Direção e Carregando guardam o próprio papel", cfg.wallpaperPerMode, look) { on ->
            if (on) {
                val all = cfg.wallpaperAll
                applyConfig({ c ->
                    c.copy(wallpaperPerMode = true, wallpapers = DriveMode.entries.associateWith { m -> c.wallpapers[m] ?: all })
                })
            } else {
                applyConfig({ it.copy(wallpaperPerMode = false) })
            }
            select(section)
        })
        if (cfg.wallpaperPerMode) {
            val slots = listOf<Pair<DriveMode?, String>>(null to "Todos") + DriveMode.entries.map { it to it.label }
            val slotLabels = slots.map { it.second }
            val idx = slots.indexOfFirst { it.first == wallpaperSlot }.let { if (it < 0) 0 else it }
            body.addView(context.textView("Editando o papel de", 12.5f, look.text).apply { setPadding(0, context.dp(10), 0, context.dp(4)) })
            body.addView(SegmentedControl(context, slotLabels, idx, look) { i ->
                wallpaperSlot = slots[i].first
                select(section)
            })
        }
        val slot = wallpaperSlot
        val current = if (cfg.wallpaperPerMode && slot != null) (cfg.wallpapers[slot] ?: cfg.wallpaperAll) else cfg.wallpaperAll
        val currentPhoto = if (cfg.wallpaperPerMode && slot != null) (cfg.photos[slot] ?: cfg.photoAll) else cfg.photoAll
        sectionTitle("Escolha")
        horizontalCards(WallpaperChoice.entries.map { Triple(it.label, it.about, current == it) }) { i ->
            val choice = WallpaperChoice.entries[i]
            if (cfg.wallpaperPerMode && slot != null) {
                applyConfig({ it.copy(wallpapers = it.wallpapers + (slot to choice)) })
            } else {
                applyConfig({ it.copy(wallpaperAll = choice) })
            }
            if (choice == WallpaperChoice.PHOTO && currentPhoto.isNullOrEmpty()) onPickPhoto(slot)
            select(section)
        }
        if (current == WallpaperChoice.PHOTO) {
            val photoRow = context.horizontalRow()
            photoRow.setPadding(0, context.dp(12), 0, 0)
            val preview = ImageView(context).apply {
                background = gradientBg(look.chipBg, 14f, LookResolver.withAlpha(look.text, 0.10f), 1f, context)
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
            }
            val bmp: Bitmap? = if (currentPhoto != null) WallpaperPhotos.load(currentPhoto, context.dp(220), context.dp(110)) else null
            if (bmp != null) preview.setImageBitmap(bmp)
            photoRow.addView(preview, LinearLayout.LayoutParams(context.dp(220), context.dp(110)).apply { marginEnd = context.dp(14) })
            val btnCol = context.verticalColumn()
            btnCol.addView(context.actionButton(if (currentPhoto.isNullOrEmpty()) "Escolher foto" else "Trocar foto", look, true) {
                onPickPhoto(slot)
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(8) })
            if (!currentPhoto.isNullOrEmpty()) {
                btnCol.addView(context.actionButton("Remover foto", look) {
                    prefs.setPhoto(slot, null)
                    cfg = prefs.loadLook()
                    look = resolveLook()
                    onChanged()
                    select(section)
                }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            }
            photoRow.addView(btnCol)
            body.addView(photoRow)
        }
        if (current == WallpaperChoice.ANIMATED) {
            val note = context.textView(
                "A cena animada pausa no Sentry, enquanto as câmeras gravam, com o aparelho quente, com pouca memória ou com Reduzir movimento ativo. No tema Clear o fundo é próprio; a cena aparece nos temas Glass.",
                11.5f, look.textMuted
            )
            note.setPadding(0, context.dp(10), 0, 0)
            body.addView(note)
        }
        sectionTitle("Cena")
        body.addView(SwitchRow(context, "Escurecer à noite", "À noite a foto escurece um pouco e fica mais quente", cfg.nightDarken, look) { on ->
            applyConfig({ it.copy(nightDarken = on) })
        })
        sliderRow("Escurecer ao dirigir", cfg.driveDim, 0f, 0.6f,
            format = { f -> "${(f * 100).toInt()}%" }, onChange = { _ -> }, onChangeFinished = { f ->
                applyConfig({ c -> c.copy(driveDim = f) })
            })
        body.addView(context.textView("Cartões somem quando ociosos", 12.5f, look.text).apply { setPadding(0, context.dp(10), 0, context.dp(4)) })
        val fadeOpts = listOf("off" to "Nunca", "10s" to "10 s", "30s" to "30 s")
        body.addView(SegmentedControl(context, fadeOpts.map { it.second }, fadeOpts.indexOfFirst { it.first == cfg.idleFade }.let { if (it < 0) 1 else it }, look) { i ->
            applyConfig({ it.copy(idleFade = fadeOpts[i].first) })
            select(section)
        })
        body.addView(context.textView("No estacionado ou carregando, em layouts que deixam metade da tela para o papel de parede. Um toque traz os cartões de volta.", 11f, look.textMuted).apply {
            setPadding(0, context.dp(4), 0, 0)
        })
        body.addView(SwitchRow(context, "Céu do clima em movimento ao dirigir", "O céu do cartão de clima continua se movendo devagar enquanto você dirige", cfg.weatherSkyDriving, look) { on ->
            applyConfig({ it.copy(weatherSkyDriving = on) })
        })
    }

    // ── My car ───────────────────────────────────────────────────────────────────────────────────────────────

    private fun buildCar() {
        header("Meu carro", "O modelo e a cor vêm do OverDrive e do carro; o carro ao vivo mostra portas, vidros, luzes e carregamento.")
        val (name, paint) = carInfo()
        val info = context.cardPanel(look.chipBg, LookResolver.withAlpha(look.text, 0.08f))
        val row = context.horizontalRow()
        val swatch = View(context).apply { background = gradientBg(if (paint != 0) paint else 0xFFE8E8EC.toInt(), 20f, null, 1f, context) }
        row.addView(swatch, LinearLayout.LayoutParams(context.dp(44), context.dp(44)).apply { marginEnd = context.dp(12) })
        val col = context.verticalColumn()
        col.addView(context.textView(name ?: "Modelo do carro", 15f, look.text, bold = true))
        col.addView(context.textView("Modelo e pintura definidos no OverDrive", 11f, look.textMuted))
        row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        info.addView(row)
        body.addView(info)
        body.addView(SwitchRow(context, "Animações do carro ao vivo", "Portas, porta-malas, capô, vidros (em passos de 5%), luzes, setas, teto solar e carregamento. Desligue para uma imagem parada que economiza recursos.", cfg.liveCar, look) { on ->
            applyConfig({ it.copy(liveCar = on) })
        })
        body.addView(SwitchRow(context, "Carro 3D em qualidade máxima", "Resolução nativa da tela, texturas mais nítidas, ambiente e reflexos em alta resolução e animação a 60 fps. Desligue se a central ficar lenta.", cfg.car3dMax, look) { on ->
            applyConfig({ it.copy(car3dMax = on) })
        })
        body.addView(context.textView("Nível de detalhe do carro na Home: Foco mostra tudo; Studio e Minimal mostram aberturas e luzes de lado; Clear mostra porta-malas, lanternas e setas.", 11.5f, look.textMuted).apply {
            setPadding(0, context.dp(10), 0, 0)
        })
        val open = context.actionButton("Abrir OverDrive", look, true) { onOpenOverDrive() }
        body.addView(open, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(12) })
    }

    // ── Layouts ──────────────────────────────────────────────────────────────────────────────────────────────

    private fun currentFamily(): Family = cfg.family()

    private fun buildLayouts() {
        header("Layouts e painéis", "Cada modo guarda o próprio layout. Escolha um preset, edite a Home no grid 12×6 ou salve até 6 layouts.")
        val family = currentFamily()
        val doc = layoutStore.doc
        val famDoc = doc.family(family)
        val mode = layoutMode
        val activeSet = famDoc.active
        val activeLayout = activeSet.get(mode)
        body.addView(context.textView("Família de tema: ${if (family == Family.CLEAR) "Clear" else "Glass"} · ${famDoc.presetId?.let { Presets.byId(it)?.label } ?: "Personalizado"}", 11.5f, look.textMuted))
        body.addView(context.textView("Modo para editar / aplicar", 12.5f, look.text).apply { setPadding(0, context.dp(10), 0, context.dp(4)) })
        body.addView(SegmentedControl(context, DriveMode.entries.map { it.label }, DriveMode.entries.indexOf(mode), look) { i ->
            layoutMode = DriveMode.entries[i]
            select(section)
        })
        body.addView(SwitchRow(context, "Aplicar preset só ao modo selecionado", "Desligado aplica o preset aos três modos (Estacionado, Direção, Carregando)", presetOnlyMode, look) { on ->
            presetOnlyMode = on
        })
        val modeRow = context.horizontalRow()
        modeRow.setPadding(0, context.dp(8), 0, 0)
        if (mode != DriveMode.PARK) {
            modeRow.addView(context.actionButton("Copiar do Estacionado", look) {
                val nextSet = activeSet.with(mode, activeSet.park.copy(cols = activeSet.get(mode).cols, rows = activeSet.get(mode).rows))
                layoutStore.save(doc.withFamily(family, famDoc.copy(active = nextSet, presetId = null)))
                onChanged()
                select(section)
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(8) })
        }
        modeRow.addView(context.actionButton("Editar Home", look, true) {
            onClose()
            onOpenEdit()
        })
        body.addView(modeRow)
        val resetRow = context.horizontalRow()
        resetRow.setPadding(0, context.dp(8), 0, 0)
        resetRow.addView(context.actionButton("Restaurar padrão (${Presets.defaultFor(family).label})", look) {
            val def = Presets.defaultFor(family)
            layoutStore.save(doc.withFamily(family, FamilyDoc(def.set, def.id, famDoc.saved)))
            onChanged()
            select(section)
        })
        body.addView(resetRow)

        sectionTitle("Presets")
        for (p in Presets.forFamily(family)) {
            val selected = famDoc.presetId == p.id && (famDoc.active.get(mode).items.map { it.ref to it.cells } == p.set.get(mode).items.map { it.ref to it.cells })
            val card = context.cardPanel(
                if (selected) LookResolver.withAlpha(look.accent, if (look.isLight) .10f else .15f) else look.chipBg,
                if (selected) look.accent else LookResolver.withAlpha(look.text, .08f), 16f
            )
            val row = context.horizontalRow()
            val texts = context.verticalColumn()
            texts.addView(context.textView(p.label, 14f, look.text, bold = true))
            texts.addView(context.textView(p.about, 11f, look.textMuted))
            row.addView(texts, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val apply = context.actionButton(if (selected) "Em uso" else "Aplicar", look, primary = !selected) {
                val nextSet = if (presetOnlyMode) activeSet.with(mode, p.set.get(mode)) else p.set
                layoutStore.save(doc.withFamily(family, famDoc.copy(active = nextSet, presetId = if (presetOnlyMode) null else p.id)))
                onChanged()
                select(section)
            }
            row.addView(apply)
            card.addView(row)
            body.addView(card, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(8)
            })
        }

        sectionTitle("Layouts salvos")
        val saveBtn = context.actionButton("Salvar layout atual", look, true) {
            promptSaveLayout(family, famDoc)
        }
        body.addView(saveBtn)
        if (famDoc.saved.isEmpty()) {
            body.addView(context.textView("Você ainda não tem layouts salvos. Salve um em Layouts para voltar a ele quando quiser (até 6).", 11.5f, look.textMuted).apply {
                setPadding(0, context.dp(8), 0, 0)
            })
        } else {
            for (s in famDoc.saved) {
                val card = context.cardPanel(look.chipBg, LookResolver.withAlpha(look.text, 0.08f), 15f)
                val row = context.horizontalRow()
                val texts = context.verticalColumn()
                texts.addView(context.textView(s.name, 13f, look.text, bold = true))
                val cal = Calendar.getInstance().apply { timeInMillis = s.at }
                texts.addView(context.textView(String.format(Locale.US, "Salvo em %02d/%02d %02d:%02d", cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE)), 10.5f, look.textMuted))
                row.addView(texts, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                val bApply = context.actionButton("Aplicar", look, true) {
                    layoutStore.save(doc.withFamily(family, famDoc.copy(active = s.set, presetId = null)))
                    onChanged()
                    select(section)
                }
                row.addView(bApply, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(6) })
                val bRename = context.actionButton("Renomear", look) {
                    promptRenameLayout(family, famDoc, s)
                }
                row.addView(bRename, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(6) })
                val bDel = context.actionButton("Excluir", look) {
                    layoutStore.save(doc.withFamily(family, famDoc.copy(saved = famDoc.saved.filter { it.id != s.id })))
                    onChanged()
                    select(section)
                }
                row.addView(bDel)
                card.addView(row)
                body.addView(card, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(8)
                })
            }
        }
        body.addView(context.textView("Modo atual: ${mode.label} · ${activeLayout.items.size} itens no grid 12×6. Layout vertical usa a mesma composição por enquanto.", 11f, look.textMuted).apply {
            setPadding(0, context.dp(12), 0, 0)
        })
    }

    private fun promptSaveLayout(family: Family, famDoc: FamilyDoc) {
        if (famDoc.saved.size >= 6) {
            AlertDialog.Builder(context).setTitle("Layouts salvos").setMessage("Seis layouts já estão salvos. Exclua um primeiro.")
                .setPositiveButton("Ok", null).show()
            return
        }
        val input = EditText(context).apply { hint = "Nome do layout"; setText("Meu layout ${famDoc.saved.size + 1}") }
        AlertDialog.Builder(context).setTitle("Salvar layout atual")
            .setMessage("Salva os layouts dos três modos (Estacionado, Direção e Carregando) para voltar quando quiser.")
            .setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "Layout ${famDoc.saved.size + 1}" }
                val doc = layoutStore.doc
                val id = "n${doc.nextId}"
                val saved = SavedLayout(id, name, System.currentTimeMillis(), famDoc.active)
                layoutStore.save(doc.copy(nextId = doc.nextId + 1).withFamily(family, famDoc.copy(saved = (famDoc.saved + saved).take(6))))
                onChanged()
                select(section)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun promptRenameLayout(family: Family, famDoc: FamilyDoc, s: SavedLayout) {
        val input = EditText(context).apply { setText(s.name); hint = "Nome do layout" }
        AlertDialog.Builder(context).setTitle("Renomear layout").setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val doc = layoutStore.doc
                val next = famDoc.saved.map { if (it.id == s.id) it.copy(name = name) else it }
                layoutStore.save(doc.withFamily(family, famDoc.copy(saved = next)))
                onChanged()
                select(section)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    // ── Widgets ──────────────────────────────────────────────────────────────────────────────────────────────

    private val widgetNames: Map<String, String> = mapOf(
        "@hero" to "Carro (Studio)", "@scene" to "Cena / carro ao vivo", "@pane:0" to "Painel de app / mapa",
        "battery" to "Bateria", "charging" to "Carregamento", "trip" to "Última viagem", "drive" to "Viagem ao vivo",
        "dynamics" to "Dinâmica", "roadsense" to "RoadSense", "power" to "Potência", "controls" to "Controles do carro",
        "shortcuts" to "Atalhos de automação", "seats" to "Assentos", "climate" to "Clima", "weather" to "Clima / tempo",
        "clock" to "Relógio", "music" to "Música", "phone" to "Telefone", "places" to "Para onde", "departure" to "Próxima partida",
        "sentry" to "Sentry", "speed" to "Velocidade", "session" to "Sessão de carga", "wait" to "Enquanto espera",
        "target" to "Alvo de carga", "lock" to "Trava", "trunk" to "Porta-malas", "windows" to "Vidros",
        "findcar" to "Encontrar carro", "tyres" to "Pneus", "drivepanel" to "Direção (velocidade, kW e botões)"
    )

    private fun buildWidgets() {
        header("Widgets", "Cerca de 25 widgets, dados ao vivo do carro, tiles de apps e widgets do Widget Builder. Edite, mova e redimensione na Home.")
        val family = currentFamily()
        val mode = layoutMode
        val famDoc = layoutStore.doc.family(family)
        val layout = famDoc.active.get(mode)
        val openBtn = context.actionButton("Abrir editor da Home", look, true) { onClose(); onOpenEdit() }
        body.addView(openBtn)
        body.addView(context.textView("No modo ${mode.label}", 12.5f, look.text).apply { setPadding(0, context.dp(14), 0, context.dp(4)) })
        if (layout.items.isEmpty()) body.addView(context.textView("Este layout não tem widgets.", 11.5f, look.textMuted))
        for (p in layout.items) {
            val card = context.cardPanel(look.chipBg, LookResolver.withAlpha(look.text, 0.08f), 14f)
            val row = context.horizontalRow()
            val label = if (p.ref.startsWith("app:")) "App · ${p.ref.removePrefix("app:")}"
            else if (p.ref.startsWith("custom:") || p.ref.startsWith("bundled:")) "Meu widget · ${p.ref}"
            else widgetNames[p.ref] ?: p.ref
            val col = context.verticalColumn()
            col.addView(context.textView(label, 13f, look.text, bold = true))
            col.addView(context.textView("${p.cells.w}×${p.cells.h} células · col ${p.cells.col + 1} linha ${p.cells.row + 1}", 10.5f, look.textMuted))
            row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val rm = context.actionButton("Remover", look) {
                val doc = layoutStore.doc
                val fd = doc.family(family)
                val nextSet = fd.active.with(mode, fd.active.get(mode).remove(p.id))
                layoutStore.save(doc.withFamily(family, fd.copy(active = nextSet, presetId = null)))
                onChanged()
                select(section)
            }
            row.addView(rm)
            card.addView(row)
            body.addView(card, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(6) })
        }
        body.addView(context.textView("Para adicionar widgets, tiles de apps ou Widget Builder, toque em Editar Home → Widgets a adicionar. Dê um toque longo num cartão para opções de estilo, tamanho e remoção.", 11.5f, look.textMuted).apply {
            setPadding(0, context.dp(12), 0, 0)
        })
    }

    // ── Top strip ────────────────────────────────────────────────────────────────────────────────────────────

    private fun buildStrip() {
        header("Faixa superior", "Escolha o que aparece na faixa de cima da Home. O relógio e a data sempre ficam.")
        body.addView(SwitchRow(context, "Mostrar faixa superior", "Bateria, conexões, marcha, localização, temperatura e qualidade do ar, na faixa de cima da Home", bar.topBar, look) { on ->
            prefs.setTopBar(on)
            bar = prefs.loadBar()
            onChanged()
        })
        body.addView(SwitchRow(context, "Faixa superior em todos os apps", "A nossa faixa também substitui a barra de status do BYD sobre qualquer app. Desligada, fica só na Home e não interfere na barra inferior. Requer \"Mostrar faixa superior\" ligada", bar.topGlobal, look) { on ->
            prefs.setTopGlobal(on)
            bar = prefs.loadBar()
            onChanged()
        })
        val items = listOf(
            0 to "Bateria e autonomia",
            1 to "Conexões (dados, Wi-Fi, Bluetooth)",
            2 to "Marcha",
            3 to "Saudação e lugar",
            4 to "O que vem a seguir ao dirigir / carregar",
            5 to "Temperatura externa",
            6 to "Qualidade do ar (PM2.5)"
        )
        sectionTitle("Itens da faixa")
        for ((bit, label) in items) {
            val hidden = (bar.stripHidden and (1 shl bit)) != 0
            body.addView(SwitchRow(context, label, null, !hidden, look) { on ->
                bar = bar.copy(stripHidden = prefs.toggleStripBit(bit, !on, bar.stripHidden))
                onChanged()
                select(section)
            })
        }
        sectionTitle("Relógio")
        val opts = listOf(-1 to "Android", 1 to "24 horas", 0 to "12 horas")
        body.addView(SegmentedControl(context, opts.map { it.second }, opts.indexOfFirst { it.first == cfg.clock24 }.let { if (it < 0) 0 else it }, look) { i ->
            applyConfig({ it.copy(clock24 = opts[i].first) })
            select(section)
        })
        body.addView(context.textView("Toque no relógio ou nas conexões da faixa para abrir atalhos. Itens sem espaço somem primeiro (conexões), depois temperatura e ar.", 11f, look.textMuted).apply {
            setPadding(0, context.dp(8), 0, 0)
        })
    }

    // ── Bar & dock ───────────────────────────────────────────────────────────────────────────────────────────

    private fun buildBar() {
        header("Barra e dock", "Apps do dock, atalhos do carro, teclas de clima e navegação. As mudanças aparecem na barra na hora.")
        body.addView(SwitchRow(context, "Barra do OceanLauncher", "Barra inferior com navegação, dock e clima", bar.enabled, look) { on ->
            prefs.setBarEnabled(on); bar = prefs.loadBar(); onChanged()
        })
        body.addView(SwitchRow(context, "Substituir a barra do BYD", "Nossa barra fica no lugar da original em todo o sistema, sobre qualquer app", bar.hideByd, look) { on ->
            prefs.setHideByd(on); bar = prefs.loadBar(); onChanged()
        })
        body.addView(SwitchRow(context, "Auto-ocultar em apps em tela cheia", "Vídeo, câmera, CarPlay", bar.autoHide, look) { on ->
            prefs.setAutoHide(on); bar = prefs.loadBar(); onChanged()
        })
        body.addView(SwitchRow(context, "Mapa sobre a Home ao estacionar", "O tile Mapas do dock abre o mapa ao vivo sobre os cartões; desligado, abre em tela cheia", bar.mapsOverHome, look) { on ->
            prefs.setMapsOverHome(on); bar = prefs.loadBar(); onChanged()
        })
        body.addView(SwitchRow(context, "Projeção de celular em painéis", "CarPlay e Android Auto em tela dividida e painéis largos, só em paisagem", bar.projectionPanes, look) { on ->
            prefs.setProjectionPanes(on); bar = prefs.loadBar(); onChanged()
        })
        body.addView(SwitchRow(context, "Segurar Home para editar", "Um toque longo na Home abre o editor de widgets", bar.longPressEdit, look) { on ->
            prefs.setLongPressEdit(on); bar = prefs.loadBar(); onChanged()
        })
        sectionTitle("Clima na barra")
        val climates = listOf("minimal" to "Minimal", "balanced" to "Balanced", "full" to "Full")
        body.addView(SegmentedControl(context, climates.map { it.second }, climates.indexOfFirst { it.first == bar.climate }.let { if (it < 0) 1 else it }, look) { i ->
            prefs.setBarClimate(climates[i].first); bar = prefs.loadBar(); onChanged(); select(section)
        })
        body.addView(context.textView("Minimal: temperatura do motorista e ventoinha.\nBalanced: as duas temperaturas, ventoinha e desembaçador.\nFull: Balanced, mais reciclagem de ar e desembaçador traseiro, conforme o espaço.", 11f, look.textMuted).apply {
            setPadding(0, context.dp(4), 0, 0)
        })
        sectionTitle("Lado da navegação")
        val sides = listOf("auto" to "Auto", "left" to "Esquerda", "right" to "Direita")
        body.addView(SegmentedControl(context, sides.map { it.second }, sides.indexOfFirst { it.first == bar.navSide }.let { if (it < 0) 0 else it }, look) { i ->
            prefs.setNavSide(sides[i].first); bar = prefs.loadBar(); onChanged(); select(section)
        })
        sectionTitle("Tamanho das teclas")
        val sizes = listOf("s" to "Pequeno", "m" to "Padrão", "l" to "Grande")
        body.addView(SegmentedControl(context, sizes.map { it.second }, sizes.indexOfFirst { it.first == bar.size }.let { if (it < 0) 1 else it }, look) { i ->
            prefs.setBarSize(sizes[i].first); bar = prefs.loadBar(); onChanged(); select(section)
        })
        sectionTitle("Zonas de clima")
        val zones = listOf("auto" to "Auto (carro)", "single" to "Uma zona", "dual" to "Motorista e passageiro")
        body.addView(SegmentedControl(context, zones.map { it.second }, zones.indexOfFirst { it.first == bar.zones }.let { if (it < 0) 0 else it }, look) { i ->
            prefs.setZones(zones[i].first); bar = prefs.loadBar(); onChanged(); select(section)
        })
        val editBtn = context.actionButton("Editar apps do dock e teclas", look, true) { onOpenBarEditor() }
        body.addView(editBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(14) })
        val dockNames = bar.dock.map { e ->
            when (e) {
                "role:maps" -> "Mapas"
                "role:media" -> "Mídia"
                "role:phone" -> "Telefone"
                "role:cameras" -> "Câmeras"
                "od" -> "OverDrive"
                "drawer" -> "Apps"
                else -> e.removePrefix("app:").substringAfterLast('.')
            }
        }
        body.addView(context.textView("Dock atual: ${dockNames.joinToString(" · ")}", 11f, look.textMuted).apply {
            setPadding(0, context.dp(8), 0, 0)
        })
    }

    // ── Units & clock ────────────────────────────────────────────────────────────────────────────────────────

    private fun buildUnits() {
        header("Unidades e relógio", "As leituras seguem o OverDrive para distância e pressão dos pneus, e o carro para temperatura.")
        sectionTitle("Relógio")
        val clk = listOf(-1 to "Android", 1 to "24 horas", 0 to "12 horas")
        body.addView(SegmentedControl(context, clk.map { it.second }, clk.indexOfFirst { it.first == cfg.clock24 }.let { if (it < 0) 0 else it }, look) { i ->
            applyConfig({ it.copy(clock24 = clk[i].first) })
            select(section)
        })
        sectionTitle("Distância e velocidade")
        val dist = listOf("km" to "Quilômetros e km/h", "mi" to "Milhas e mph")
        body.addView(SegmentedControl(context, dist.map { it.second }, if (cfg.distanceUnit == "mi") 1 else 0, look) { i ->
            applyConfig({ it.copy(distanceUnit = dist[i].first) })
            select(section)
        })
        sectionTitle("Pressão dos pneus")
        val tyre = listOf("bar" to "bar", "psi" to "psi", "kpa" to "kPa")
        body.addView(SegmentedControl(context, tyre.map { it.second }, tyre.indexOfFirst { it.first == cfg.tyreUnit }.let { if (it < 0) 0 else it }, look) { i ->
            applyConfig({ it.copy(tyreUnit = tyre[i].first) })
            select(section)
        })
        body.addView(context.textView("Temperaturas seguem a unidade do carro (°C ou °F). A velocidade e o consumo dos cartões usam a unidade escolhida aqui e no OverDrive.", 11.5f, look.textMuted).apply {
            setPadding(0, context.dp(12), 0, 0)
        })
    }

    // ── Behaviour ────────────────────────────────────────────────────────────────────────────────────────────

    private fun buildBehaviour() {
        header("Comportamento", "Movimento, carro ao vivo, cenas e atalhos da Home.")
        body.addView(SwitchRow(context, "Reduzir movimento", "Segue o ajuste do Android quando ativo e pausa animações", cfg.reduceMotion, look) { on ->
            applyConfig({ it.copy(reduceMotion = on) })
        })
        body.addView(context.textView("Movimento", 12.5f, look.text).apply { setPadding(0, context.dp(8), 0, context.dp(4)) })
        body.addView(SegmentedControl(context, MotionChoice.entries.map { it.label }, MotionChoice.entries.indexOf(cfg.motion), look) { i ->
            applyConfig({ it.copy(motion = MotionChoice.entries[i]) })
            select(section)
        })
        body.addView(SwitchRow(context, "Animações do carro ao vivo", "Imagem viva do carro na Home; desligado mostra uma imagem parada", cfg.liveCar, look) { on ->
            applyConfig({ it.copy(liveCar = on) })
        })
        body.addView(SwitchRow(context, "Carro 3D em qualidade máxima", "Resolução nativa, texturas e reflexos em alta resolução e animação a 60 fps; pode pesar mais na central", cfg.car3dMax, look) { on ->
            applyConfig({ it.copy(car3dMax = on) })
        })
        body.addView(SwitchRow(context, "Céu do clima em movimento ao dirigir", "O céu do cartão de clima continua se movendo devagar ao dirigir", cfg.weatherSkyDriving, look) { on ->
            applyConfig({ it.copy(weatherSkyDriving = on) })
        })
        body.addView(SwitchRow(context, "Escurecer foto à noite", "No visual noturno a foto escurece e fica mais quente", cfg.nightDarken, look) { on ->
            applyConfig({ it.copy(nightDarken = on) })
        })
        body.addView(SwitchRow(context, "Pressionar e segurar a Home para editar", "Abrir o editor de widgets com um toque longo na Home", bar.longPressEdit, look) { on ->
            prefs.setLongPressEdit(on); bar = prefs.loadBar(); onChanged()
        })
        body.addView(SwitchRow(context, "Projeção de celular em painéis", "CarPlay e Android Auto em tela dividida e painéis largos", bar.projectionPanes, look) { on ->
            prefs.setProjectionPanes(on); bar = prefs.loadBar(); onChanged()
        })
        body.addView(SwitchRow(context, "Mapa sobre a Home ao estacionar", "O tile Mapas abre o mapa ao vivo sobre os cartões quando estacionado", bar.mapsOverHome, look) { on ->
            prefs.setMapsOverHome(on); bar = prefs.loadBar(); onChanged()
        })
        sectionTitle("Redefinir")
        val row = context.horizontalRow()
        row.addView(context.actionButton("Redefinir aparência", look) {
            val keepWall = cfg.wallpaperAll
            val keepPerMode = cfg.wallpaperPerMode
            cfg = LookConfig(wallpaperAll = keepWall, wallpaperPerMode = keepPerMode, wallpapers = cfg.wallpapers, photos = cfg.photos, photoAll = cfg.photoAll)
            prefs.saveLook(cfg)
            look = resolveLook()
            onChanged()
            select(section)
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(8) })
        row.addView(context.actionButton("Redefinir layout", look) {
            val family = currentFamily()
            val doc = layoutStore.doc
            val def = Presets.defaultFor(family)
            layoutStore.save(doc.withFamily(family, FamilyDoc(def.set, def.id, doc.family(family).saved)))
            onChanged()
            select(section)
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(8) })
        row.addView(context.actionButton("Redefinir tudo", look) {
            AlertDialog.Builder(context).setTitle("Redefinir tudo").setMessage("Tema, barra, papel de parede e layouts voltam ao padrão. Seus apps e fotos não são apagados.")
                .setPositiveButton("Redefinir") { _, _ ->
                    cfg = LookConfig()
                    prefs.saveLook(cfg)
                    bar = BarConfig()
                    prefs.saveBar(bar)
                    layoutStore.save(LayoutDoc.fromJson(null))
                    look = resolveLook()
                    onChanged()
                    select(section)
                }.setNegativeButton("Cancelar", null).show()
        })
        body.addView(row)
    }
}
