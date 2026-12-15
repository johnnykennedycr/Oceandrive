package com.overdrive.launcher

import android.graphics.Color

/** Colors for one day/night dashboard theme (Tesla-inspired minimal look, original OceanLauncher design). */
data class DashboardPalette(
    val night: Boolean,
    val bg: Int,
    val panel: Int,
    val panelAlt: Int,
    val panelStroke: Int,
    val dock: Int,
    val dockButton: Int,
    val chipBg: Int,
    val text: Int,
    val textMuted: Int,
    val accent: Int,
    val accentOn: Int,
    val warn: Int,
    val danger: Int,
    val road: Int,
    val lane: Int,
    val mapBg: Int,
    val mapRoad: Int,
    val mapRoadEdge: Int,
    val mapPark: Int,
    val mapWater: Int,
    val carBody: Int,
    val carBodyShade: Int,
    val carGlass: Int,
    val carLight: Int,
    val carTail: Int,
    val wheel: Int
)

object DashPalettes {
    private fun c(hex: String): Int = Color.parseColor(hex)

    val night = DashboardPalette(
        night = true,
        bg = c("#07090D"),
        panel = c("#14171D"),
        panelAlt = c("#1B2029"),
        panelStroke = c("#252B36"),
        dock = c("#14181F"),
        dockButton = c("#222834"),
        chipBg = c("#222834"),
        text = c("#F5F7FA"),
        textMuted = c("#8B95A5"),
        accent = c("#3E6AE1"),
        accentOn = c("#FFFFFF"),
        warn = c("#F5A524"),
        danger = c("#EF4444"),
        road = c("#1B212C"),
        lane = c("#3D4759"),
        mapBg = c("#0E1218"),
        mapRoad = c("#283140"),
        mapRoadEdge = c("#374457"),
        mapPark = c("#14241D"),
        mapWater = c("#122338"),
        carBody = c("#E6EAF1"),
        carBodyShade = c("#AEB7C6"),
        carGlass = c("#1A222E"),
        carLight = c("#FFF3C4"),
        carTail = c("#E5484D"),
        wheel = c("#0C0E12")
    )

    val day = DashboardPalette(
        night = false,
        bg = c("#EDF0F4"),
        panel = c("#FFFFFF"),
        panelAlt = c("#F3F5F8"),
        panelStroke = c("#DCE1E9"),
        dock = c("#FFFFFF"),
        dockButton = c("#E9EDF4"),
        chipBg = c("#E9EDF4"),
        text = c("#0F172A"),
        textMuted = c("#64748B"),
        accent = c("#3E6AE1"),
        accentOn = c("#FFFFFF"),
        warn = c("#D97706"),
        danger = c("#DC2626"),
        road = c("#DCE2EA"),
        lane = c("#AEB9C8"),
        mapBg = c("#E7ECF0"),
        mapRoad = c("#FFFFFF"),
        mapRoadEdge = c("#C8D2DF"),
        mapPark = c("#D3EAD9"),
        mapWater = c("#C5DEF3"),
        carBody = c("#44546E"),
        carBodyShade = c("#2C3850"),
        carGlass = c("#C9D6E8"),
        carLight = c("#FFE08A"),
        carTail = c("#DC2626"),
        wheel = c("#0F172A")
    )
}
