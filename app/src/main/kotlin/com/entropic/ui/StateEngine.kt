package com.entropic.ui

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class DockPosition { BOTTOM, LEFT, RIGHT }
enum class SearchCapsuleMode { PILL, ICON_ONLY }
enum class SearchPlacement { FLOATING, TOP_BAR, HIDDEN }
enum class AudioRoutingMode { WIRELESS_PROJECTION, USER_ROUTES }
enum class AudioSink { TV, BT, PC }
enum class ScaleProfileMode { PHONE, TV }
enum class BackdropType { THEME_SURFACE, SOLID_COLOR, GRADIENT, IMAGE_FILE, TRANSPARENT }
enum class AppDrawerStyle { INDEX, GRID }

enum class TrayItemId(val displayName: String) {
    VOLUME("Volume & Audio"),
    BLUETOOTH("Bluetooth"),
    WIFI("Wi-Fi"),
    BATTERY("Battery & Thermal"),
    CLOCK("Clock"),
    SETTINGS("Settings Gear"),
    POWER("Power")
}

data class TrayItemConfig(
    val id: TrayItemId,
    val enabled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id.name)
        put("enabled", enabled)
    }

    companion object {
        fun defaults(): List<TrayItemConfig> = TrayItemId.values().map { TrayItemConfig(it, true) }

        fun fromJsonArray(arr: JSONArray?): List<TrayItemConfig> {
            val result = ArrayList<TrayItemConfig>()
            val seen = HashSet<TrayItemId>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = runCatching { TrayItemId.valueOf(obj.optString("id", "")) }.getOrNull() ?: continue
                    if (seen.add(id)) {
                        result.add(TrayItemConfig(id, obj.optBoolean("enabled", true)))
                    }
                }
            }
            for (id in TrayItemId.values()) {
                if (seen.add(id)) {
                    result.add(TrayItemConfig(id, true))
                }
            }
            return result
        }
    }
}

enum class HighlightTarget {
    NONE,
    CLOCK,
    TRAY_ICONS,
    SETTINGS_GEAR,
    HERO_TILES,
    QUADRANT_TILES,
    DOCK,
    SEARCH_CAPSULE,
    WORKSPACE_FRAME
}

data class ThemeState(
    val name: String = "Obsidian",
    val canvasBg: String = "#090D12",
    val canvasBgEnd: String = "#0E1621",
    val canvasImageFile: String = "",
    val canvasDimAlpha: Int = 110,
    val surfaceBg: String = "#131B26",
    val surfaceAlpha: Int = 224,
    val accent: String = "#00E5FF",
    val accentSecondary: String = "#FFA726",
    val textPrimary: String = "#F1F5F9",
    val textMuted: String = "#8A9AB0",
    val border: String = "#253345",
    val dockBg: String = "#0E151E",
    val dockAlpha: Int = 226,
    val capsuleBg: String = "#111923",
    val capsuleAlpha: Int = 232,
    val heroCornerDp: Int = 18,
    val quadrantCornerDp: Int = 8,
    val dockCornerDp: Int = 24,
    val capsuleCornerDp: Int = 22,
    val scrimStrength: Int = 128
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schema", "entropic_theme_v1")
        put("name", name)
        put("canvasBg", canvasBg)
        put("canvasBgEnd", canvasBgEnd)
        put("canvasImageFile", canvasImageFile)
        put("canvasDimAlpha", canvasDimAlpha)
        put("surfaceBg", surfaceBg)
        put("surfaceAlpha", surfaceAlpha)
        put("accent", accent)
        put("accentSecondary", accentSecondary)
        put("textPrimary", textPrimary)
        put("textMuted", textMuted)
        put("border", border)
        put("dockBg", dockBg)
        put("dockAlpha", dockAlpha)
        put("capsuleBg", capsuleBg)
        put("capsuleAlpha", capsuleAlpha)
        put("heroCornerDp", heroCornerDp)
        put("quadrantCornerDp", quadrantCornerDp)
        put("dockCornerDp", dockCornerDp)
        put("capsuleCornerDp", capsuleCornerDp)
        put("scrimStrength", scrimStrength)
    }

    companion object {
        fun fromJson(o: JSONObject): ThemeState = ThemeState(
            name = o.optString("name", "Obsidian").take(40).ifBlank { "Custom" },
            canvasBg = validHexOr(o.optString("canvasBg"), "#090D12"),
            canvasBgEnd = validHexOr(o.optString("canvasBgEnd"), "#0E1621"),
            canvasImageFile = o.optString("canvasImageFile", ""),
            canvasDimAlpha = o.optInt("canvasDimAlpha", 110).coerceIn(0, 235),
            surfaceBg = validHexOr(o.optString("surfaceBg"), "#131B26"),
            surfaceAlpha = o.optInt("surfaceAlpha", 224).coerceIn(0, 255),
            accent = validHexOr(o.optString("accent"), "#00E5FF"),
            accentSecondary = validHexOr(o.optString("accentSecondary"), "#FFA726"),
            textPrimary = validHexOr(o.optString("textPrimary"), "#F1F5F9"),
            textMuted = validHexOr(o.optString("textMuted"), "#8A9AB0"),
            border = validHexOr(o.optString("border"), "#253345"),
            dockBg = validHexOr(o.optString("dockBg"), "#0E151E"),
            dockAlpha = o.optInt("dockAlpha", 226).coerceIn(0, 255),
            capsuleBg = validHexOr(o.optString("capsuleBg"), "#111923"),
            capsuleAlpha = o.optInt("capsuleAlpha", 232).coerceIn(0, 255),
            heroCornerDp = o.optInt("heroCornerDp", 18).coerceIn(0, 36),
            quadrantCornerDp = o.optInt("quadrantCornerDp", 8).coerceIn(0, 28),
            dockCornerDp = o.optInt("dockCornerDp", 24).coerceIn(0, 42),
            capsuleCornerDp = o.optInt("capsuleCornerDp", 22).coerceIn(0, 36),
            scrimStrength = o.optInt("scrimStrength", 128).coerceIn(0, 230)
        )
    }
}

object ThemePresets {
    val all: List<ThemeState> = listOf(
        ThemeState(name = "Obsidian"),
        ThemeState(
            name = "Warm Paper",
            canvasBg = "#ECE8DF",
            canvasBgEnd = "#DFD9CC",
            surfaceBg = "#FAF7F0",
            surfaceAlpha = 242,
            accent = "#D4571E",
            accentSecondary = "#2B6CB0",
            textPrimary = "#191C21",
            textMuted = "#5B6470",
            border = "#CFC8BA",
            dockBg = "#F5F1E8",
            dockAlpha = 238,
            capsuleBg = "#F7F4EC",
            capsuleAlpha = 242,
            scrimStrength = 96
        ),
        ThemeState(
            name = "Nord Slate",
            canvasBg = "#20252F",
            canvasBgEnd = "#2A313E",
            surfaceBg = "#2E3440",
            surfaceAlpha = 236,
            accent = "#88C0D0",
            accentSecondary = "#EBCB8B",
            textPrimary = "#ECEFF4",
            textMuted = "#9AA7BC",
            border = "#434C5E",
            dockBg = "#252B36",
            dockAlpha = 232,
            capsuleBg = "#29303C",
            capsuleAlpha = 236
        ),
        ThemeState(
            name = "Frosted Midnight",
            canvasBg = "#0A0B18",
            canvasBgEnd = "#151936",
            surfaceBg = "#171C33",
            surfaceAlpha = 204,
            accent = "#7C9CFF",
            accentSecondary = "#38BDF8",
            textPrimary = "#F4F6FF",
            textMuted = "#8E9AC2",
            border = "#2E3861",
            dockBg = "#12162B",
            dockAlpha = 208,
            capsuleBg = "#141930",
            capsuleAlpha = 216
        ),
        ThemeState(
            name = "Graphite Ember",
            canvasBg = "#111113",
            canvasBgEnd = "#1B1816",
            surfaceBg = "#1D1C1E",
            surfaceAlpha = 236,
            accent = "#FF8A2B",
            accentSecondary = "#FFB86C",
            textPrimary = "#F6F3EE",
            textMuted = "#9B938B",
            border = "#35312E",
            dockBg = "#171618",
            dockAlpha = 234,
            capsuleBg = "#1B1A1C",
            capsuleAlpha = 238,
            heroCornerDp = 14,
            quadrantCornerDp = 6
        ),
        ThemeState(
            name = "Retro Terminal",
            canvasBg = "#040A05",
            canvasBgEnd = "#081409",
            surfaceBg = "#0B170D",
            surfaceAlpha = 240,
            accent = "#39FF14",
            accentSecondary = "#00D084",
            textPrimary = "#D8FFCF",
            textMuted = "#60A859",
            border = "#1D4A22",
            dockBg = "#081209",
            dockAlpha = 240,
            capsuleBg = "#09150B",
            capsuleAlpha = 242,
            heroCornerDp = 4,
            quadrantCornerDp = 2,
            dockCornerDp = 6,
            capsuleCornerDp = 6
        )
    )
}

data class TileSpec(
    val packageName: String = "",
    val title: String = "",
    val showTitle: Boolean = true,
    val iconKey: String = "",
    val iconTintHex: String = "",
    val backdropType: BackdropType = BackdropType.GRADIENT,
    val bgHexStart: String = "",
    val bgHexEnd: String = "",
    val bgImageFile: String = "",
    val backdropDim: Int = 115,
    val showBorderWhenTransparent: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("title", title)
        put("showTitle", showTitle)
        put("iconKey", iconKey)
        put("iconTintHex", iconTintHex)
        put("backdropType", backdropType.name)
        put("bgHexStart", bgHexStart)
        put("bgHexEnd", bgHexEnd)
        put("bgImageFile", bgImageFile)
        put("backdropDim", backdropDim)
        put("showBorderWhenTransparent", showBorderWhenTransparent)
    }

    companion object {
        fun fromJson(o: JSONObject): TileSpec = TileSpec(
            packageName = o.optString("packageName", ""),
            title = o.optString("title", ""),
            showTitle = o.optBoolean("showTitle", true),
            iconKey = o.optString("iconKey", ""),
            iconTintHex = validOptionalHex(o.optString("iconTintHex", "")),
            backdropType = runCatching {
                BackdropType.valueOf(o.optString("backdropType", "GRADIENT"))
            }.getOrDefault(BackdropType.GRADIENT),
            bgHexStart = validOptionalHex(o.optString("bgHexStart", "")),
            bgHexEnd = validOptionalHex(o.optString("bgHexEnd", "")),
            bgImageFile = o.optString("bgImageFile", ""),
            backdropDim = o.optInt("backdropDim", 115).coerceIn(0, 230),
            showBorderWhenTransparent = o.optBoolean("showBorderWhenTransparent", false)
        )
    }
}

data class GridCellSpec(
    val subRows: Int = 1,
    val subCols: Int = 1,
    val hero: TileSpec = TileSpec(),
    val subTiles: Map<String, TileSpec> = emptyMap()
) {
    val isSubdivided: Boolean
        get() = subRows > 1 || subCols > 1

    fun tileAt(sr: Int, sc: Int): TileSpec = subTiles["$sr,$sc"] ?: TileSpec()

    fun withTileAt(sr: Int, sc: Int, tile: TileSpec): GridCellSpec {
        val next = LinkedHashMap(subTiles)
        next["$sr,$sc"] = tile
        return copy(subTiles = next)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("subRows", subRows)
        put("subCols", subCols)
        put("hero", hero.toJson())
        put("subTiles", JSONObject().apply {
            subTiles.forEach { (k, v) -> put(k, v.toJson()) }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): GridCellSpec {
            val sr = o.optInt("subRows", 1).coerceIn(1, 4)
            val sc = o.optInt("subCols", 1).coerceIn(1, 4)
            val hero = o.optJSONObject("hero")?.let { TileSpec.fromJson(it) } ?: TileSpec()
            val map = LinkedHashMap<String, TileSpec>()
            val subObj = o.optJSONObject("subTiles")
            if (subObj != null) {
                val keys = subObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    subObj.optJSONObject(k)?.let { map[k] = TileSpec.fromJson(it) }
                }
            }
            return GridCellSpec(sr, sc, hero, map)
        }
    }
}

data class WorkspaceGridConfig(
    val rows: Int = 1,
    val cols: Int = 2,
    val cells: Map<String, GridCellSpec> = emptyMap()
) {
    fun cellAt(r: Int, c: Int): GridCellSpec = cells["$r,$c"] ?: GridCellSpec()

    fun withCellAt(r: Int, c: Int, cell: GridCellSpec): WorkspaceGridConfig {
        val next = LinkedHashMap(cells)
        next["$r,$c"] = cell
        return copy(cells = next)
    }

    fun updateTile(
        r: Int,
        c: Int,
        sr: Int?,
        sc: Int?,
        transform: (TileSpec) -> TileSpec
    ): WorkspaceGridConfig {
        val currentCell = cellAt(r, c)
        val updatedCell = if (sr == null || sc == null) {
            currentCell.copy(hero = transform(currentCell.hero))
        } else {
            currentCell.withTileAt(sr, sc, transform(currentCell.tileAt(sr, sc)))
        }
        return withCellAt(r, c, updatedCell)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("rows", rows)
        put("cols", cols)
        put("cells", JSONObject().apply {
            cells.forEach { (k, v) -> put(k, v.toJson()) }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): WorkspaceGridConfig {
            val r = o.optInt("rows", 1).coerceIn(1, 4)
            val c = o.optInt("cols", 2).coerceIn(1, 8)
            val map = LinkedHashMap<String, GridCellSpec>()
            val cellsObj = o.optJSONObject("cells")
            if (cellsObj != null) {
                val keys = cellsObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    cellsObj.optJSONObject(k)?.let { map[k] = GridCellSpec.fromJson(it) }
                }
            }
            return WorkspaceGridConfig(r, c, map)
        }

        fun migrateLegacyColumns(splitCount: Int, colArr: JSONArray?): WorkspaceGridConfig {
            val cols = splitCount.coerceIn(1, 8)
            val map = LinkedHashMap<String, GridCellSpec>()
            if (colArr != null) {
                for (i in 0 until colArr.length()) {
                    val colObj = colArr.optJSONObject(i) ?: continue
                    val isQuad = colObj.optString("mode", "FULL_HERO") == "QUADRANTS_2X2"
                    val hero = colObj.optJSONObject("hero")?.let { TileSpec.fromJson(it) } ?: TileSpec()
                    val subMap = LinkedHashMap<String, TileSpec>()
                    val qArr = colObj.optJSONArray("quadrants")
                    if (qArr != null) {
                        for (q in 0 until minOf(4, qArr.length())) {
                            val sr = q / 2
                            val sc = q % 2
                            qArr.optJSONObject(q)?.let { subMap["$sr,$sc"] = TileSpec.fromJson(it) }
                        }
                    }
                    map["0,$i"] = GridCellSpec(
                        subRows = if (isQuad) 2 else 1,
                        subCols = if (isQuad) 2 else 1,
                        hero = hero,
                        subTiles = subMap
                    )
                }
            }
            return WorkspaceGridConfig(rows = 1, cols = cols, cells = map)
        }
    }
}

data class SearchCapsuleConfig(
    val mode: SearchCapsuleMode = SearchCapsuleMode.PILL,
    val iconKey: String = "",
    val widthDp: Int = 260,
    val iconDp: Int = 15,
    val textSp: Int = 12,
    val pinnedAboveDockLeft: Boolean = false,
    val expandLeftOnRight: Boolean = true,
    val xFrac: Float = 0.50f,
    val yFrac: Float = 0.84f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mode", mode.name)
        put("iconKey", iconKey)
        put("widthDp", widthDp)
        put("iconDp", iconDp)
        put("textSp", textSp)
        put("pinnedAboveDockLeft", pinnedAboveDockLeft)
        put("expandLeftOnRight", expandLeftOnRight)
        put("xFrac", xFrac.toDouble())
        put("yFrac", yFrac.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject): SearchCapsuleConfig {
            val mode = runCatching { SearchCapsuleMode.valueOf(o.optString("mode", "PILL")) }
                .getOrDefault(SearchCapsuleMode.PILL)
            val xf = o.optDouble("xFrac", 0.50).toFloat()
            val yf = o.optDouble("yFrac", 0.84).toFloat()
            val expandLeft = if (o.has("expandLeftOnRight")) {
                o.optBoolean("expandLeftOnRight", true)
            } else {
                o.optBoolean("mirrorOnRightSide", true)
            }
            return SearchCapsuleConfig(
                mode = mode,
                iconKey = o.optString("iconKey", ""),
                widthDp = o.optInt("widthDp", 260).coerceIn(130, 560),
                iconDp = o.optInt("iconDp", 15).coerceIn(12, 36),
                textSp = o.optInt("textSp", 12).coerceIn(10, 22),
                pinnedAboveDockLeft = o.optBoolean("pinnedAboveDockLeft", false),
                expandLeftOnRight = expandLeft,
                xFrac = if (xf.isFinite()) xf.coerceIn(0f, 1f) else 0.50f,
                yFrac = if (yf.isFinite()) yf.coerceIn(0f, 1f) else 0.84f
            )
        }
    }
}

data class ScaleConfig(
    val globalScalePct: Int = 80,
    val tvSafeMarginDp: Int = 10,
    val splitGapDp: Int = 12,
    val quadrantGapDp: Int = 6,
    val clockScaleSp: Int = 12,
    val trayIconDp: Int = 16,
    val traySpacingDp: Int = 5,
    val settingsGearDp: Int = 17,
    val heroIconDp: Int = 42,
    val heroTextSp: Int = 15,
    val heroPaddingDp: Int = 12,
    val tileInsetDp: Int = 10,
    val quadrantIconDp: Int = 26,
    val quadrantTextSp: Int = 11,
    val dockIconDp: Int = 32,
    val dockHoverScalePct: Int = 116,
    val dockEdgeOffsetDp: Int = 8,
    val dockPaddingDp: Int = 6
) {
    val scaleFactor: Float
        get() = (globalScalePct.coerceIn(65, 115)) / 100f

    fun toJson(): JSONObject = JSONObject().apply {
        put("globalScalePct", globalScalePct)
        put("tvSafeMarginDp", tvSafeMarginDp)
        put("splitGapDp", splitGapDp)
        put("quadrantGapDp", quadrantGapDp)
        put("clockScaleSp", clockScaleSp)
        put("trayIconDp", trayIconDp)
        put("traySpacingDp", traySpacingDp)
        put("settingsGearDp", settingsGearDp)
        put("heroIconDp", heroIconDp)
        put("heroTextSp", heroTextSp)
        put("heroPaddingDp", heroPaddingDp)
        put("tileInsetDp", tileInsetDp)
        put("quadrantIconDp", quadrantIconDp)
        put("quadrantTextSp", quadrantTextSp)
        put("dockIconDp", dockIconDp)
        put("dockHoverScalePct", dockHoverScalePct)
        put("dockEdgeOffsetDp", dockEdgeOffsetDp)
        put("dockPaddingDp", dockPaddingDp)
    }

    companion object {
        fun defaultPhone(): ScaleConfig = ScaleConfig()

        fun defaultTv(): ScaleConfig = ScaleConfig(
            globalScalePct = 88,
            tvSafeMarginDp = 18,
            splitGapDp = 14,
            quadrantGapDp = 8,
            clockScaleSp = 13,
            trayIconDp = 18,
            traySpacingDp = 6,
            settingsGearDp = 19,
            heroIconDp = 48,
            heroTextSp = 17,
            heroPaddingDp = 14,
            tileInsetDp = 12,
            quadrantIconDp = 30,
            quadrantTextSp = 12,
            dockIconDp = 36,
            dockHoverScalePct = 118,
            dockEdgeOffsetDp = 10,
            dockPaddingDp = 7
        )

        fun fromJson(o: JSONObject): ScaleConfig = ScaleConfig(
            globalScalePct = o.optInt("globalScalePct", 80).coerceIn(65, 115),
            tvSafeMarginDp = o.optInt("tvSafeMarginDp", 10).coerceIn(0, 64),
            splitGapDp = o.optInt("splitGapDp", 12).coerceIn(2, 36),
            quadrantGapDp = o.optInt("quadrantGapDp", 6).coerceIn(2, 24),
            clockScaleSp = o.optInt("clockScaleSp", 12).coerceIn(10, 34),
            trayIconDp = o.optInt("trayIconDp", 16).coerceIn(12, 40),
            traySpacingDp = o.optInt("traySpacingDp", 5).coerceIn(2, 22),
            settingsGearDp = o.optInt("settingsGearDp", 17).coerceIn(12, 44),
            heroIconDp = o.optInt("heroIconDp", 42).coerceIn(24, 148),
            heroTextSp = o.optInt("heroTextSp", 15).coerceIn(11, 44),
            heroPaddingDp = o.optInt("heroPaddingDp", 12).coerceIn(0, 44),
            tileInsetDp = o.optInt("tileInsetDp", 10).coerceIn(2, 36),
            quadrantIconDp = o.optInt("quadrantIconDp", 26).coerceIn(16, 86),
            quadrantTextSp = o.optInt("quadrantTextSp", 11).coerceIn(9, 26),
            dockIconDp = o.optInt("dockIconDp", 32).coerceIn(24, 80),
            dockHoverScalePct = o.optInt("dockHoverScalePct", 116).coerceIn(100, 145),
            dockEdgeOffsetDp = o.optInt("dockEdgeOffsetDp", 8).coerceIn(0, 36),
            dockPaddingDp = o.optInt("dockPaddingDp", 6).coerceIn(4, 28)
        )
    }
}

data class LayoutState(
    val firstLaunchDone: Boolean = false,
    val grid: WorkspaceGridConfig = WorkspaceGridConfig(),
    val trayEnabled: Boolean = true,
    val trayItems: List<TrayItemConfig> = TrayItemConfig.defaults(),
    val dockEnabled: Boolean = true,
    val searchEnabled: Boolean = true,
    val searchPlacement: SearchPlacement = SearchPlacement.FLOATING,
    val dockPosition: DockPosition = DockPosition.BOTTOM,
    val dockPackages: List<String> = emptyList(),
    val dockShowLabelsOnHover: Boolean = true,
    val dockSizeCustomized: Boolean = false,
    val search: SearchCapsuleConfig = SearchCapsuleConfig(),
    val audioMode: AudioRoutingMode = AudioRoutingMode.WIRELESS_PROJECTION,
    val use24HourClock: Boolean = true,
    val showDateInClock: Boolean = false,
    val autoSwitchProfiles: Boolean = true,
    val activeProfile: ScaleProfileMode = ScaleProfileMode.PHONE,
    val phoneScales: ScaleConfig = ScaleConfig.defaultPhone(),
    val tvScales: ScaleConfig = ScaleConfig.defaultTv(),
    val dropFolderUri: String = "",
    val appDrawerEnabled: Boolean = true,
    val appDrawerStyle: AppDrawerStyle = AppDrawerStyle.INDEX
) {
    val scales: ScaleConfig
        get() = if (activeProfile == ScaleProfileMode.TV) tvScales else phoneScales

    fun withScales(transform: (ScaleConfig) -> ScaleConfig): LayoutState =
        if (activeProfile == ScaleProfileMode.TV) {
            copy(tvScales = transform(tvScales))
        } else {
            copy(phoneScales = transform(phoneScales))
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("schema", "entropic_layout_v3")
        put("firstLaunchDone", firstLaunchDone)
        put("grid", grid.toJson())
        put("trayEnabled", trayEnabled)
        put("trayItems", JSONArray().apply { trayItems.forEach { put(it.toJson()) } })
        put("dockEnabled", dockEnabled)
        put("searchEnabled", searchPlacement != SearchPlacement.HIDDEN)
        put("searchPlacement", searchPlacement.name)
        put("dockPosition", dockPosition.name)
        put("dockPackages", JSONArray().apply { dockPackages.forEach { put(it) } })
        put("dockShowLabelsOnHover", dockShowLabelsOnHover)
        put("dockSizeCustomized", dockSizeCustomized)
        put("search", search.toJson())
        put("audioMode", audioMode.name)
        put("use24HourClock", use24HourClock)
        put("showDateInClock", showDateInClock)
        put("autoSwitchProfiles", autoSwitchProfiles)
        put("activeProfile", activeProfile.name)
        put("phoneScales", phoneScales.toJson())
        put("tvScales", tvScales.toJson())
        put("dropFolderUri", dropFolderUri)
        put("appDrawerEnabled", appDrawerEnabled)
        put("appDrawerStyle", appDrawerStyle.name)
    }

    companion object {
        private fun migrateAppDrawerStyle(raw: String): AppDrawerStyle =
            when (raw.trim().uppercase()) {
                "INDEX", "START_MENU", "START" -> AppDrawerStyle.INDEX
                "GRID", "UBUNTU_GRID", "UBUNTU" -> AppDrawerStyle.GRID
                else -> AppDrawerStyle.INDEX
            }

        fun fromJson(o: JSONObject): LayoutState {
            val schema = o.optString("schema", "entropic_layout_v2")
            val isLegacyV2 = schema != "entropic_layout_v3"
            val grid = if (o.has("grid") && o.optJSONObject("grid") != null) {
                WorkspaceGridConfig.fromJson(o.getJSONObject("grid"))
            } else if (o.has("columns")) {
                WorkspaceGridConfig.migrateLegacyColumns(
                    o.optInt("splitCount", 2),
                    o.optJSONArray("columns")
                )
            } else {
                WorkspaceGridConfig()
            }

            val trayItems = TrayItemConfig.fromJsonArray(o.optJSONArray("trayItems"))
            val pos = runCatching { DockPosition.valueOf(o.optString("dockPosition", "BOTTOM")) }
                .getOrDefault(DockPosition.BOTTOM)
            val dockArr = o.optJSONArray("dockPackages")
            val pkgs = buildList {
                if (dockArr != null) {
                    for (i in 0 until dockArr.length()) {
                        val p = dockArr.optString(i, "")
                        if (p.isNotBlank() && !contains(p)) add(p)
                    }
                }
            }
            val searchCfg = o.optJSONObject("search")?.let { SearchCapsuleConfig.fromJson(it) }
                ?: SearchCapsuleConfig()
            val legacySearchEnabled = o.optBoolean("searchEnabled", true)
            val searchPlacement = if (o.has("searchPlacement")) {
                runCatching { SearchPlacement.valueOf(o.optString("searchPlacement", "FLOATING")) }
                    .getOrDefault(if (legacySearchEnabled) SearchPlacement.FLOATING else SearchPlacement.HIDDEN)
            } else {
                if (legacySearchEnabled) SearchPlacement.FLOATING else SearchPlacement.HIDDEN
            }
            val audioMode = runCatching {
                AudioRoutingMode.valueOf(o.optString("audioMode", "WIRELESS_PROJECTION"))
            }.getOrDefault(AudioRoutingMode.WIRELESS_PROJECTION)
            val activeProf = runCatching {
                ScaleProfileMode.valueOf(o.optString("activeProfile", "PHONE"))
            }.getOrDefault(ScaleProfileMode.PHONE)
            val legacyScales = o.optJSONObject("scales")?.let { ScaleConfig.fromJson(it) }
            val dockCustomized = o.optBoolean("dockSizeCustomized", false)
            var pScales = o.optJSONObject("phoneScales")?.let { ScaleConfig.fromJson(it) }
                ?: legacyScales ?: ScaleConfig.defaultPhone()
            var tScales = o.optJSONObject("tvScales")?.let { ScaleConfig.fromJson(it) }
                ?: ScaleConfig.defaultTv()

            // Cleanly migrate uncustomized v2 dock & global scale defaults to desktop-first baseline
            if (isLegacyV2 && !dockCustomized) {
                if (pScales.dockIconDp == 44) {
                    pScales = pScales.copy(dockIconDp = 32, dockPaddingDp = 6, dockEdgeOffsetDp = 8)
                }
                if (tScales.dockIconDp == 50) {
                    tScales = tScales.copy(dockIconDp = 36, dockPaddingDp = 7, dockEdgeOffsetDp = 10)
                }
            }
            val drawerStyle = migrateAppDrawerStyle(o.optString("appDrawerStyle", "INDEX"))

            return LayoutState(
                firstLaunchDone = o.optBoolean("firstLaunchDone", false),
                grid = grid,
                trayEnabled = o.optBoolean("trayEnabled", true),
                trayItems = trayItems,
                dockEnabled = o.optBoolean("dockEnabled", true),
                searchEnabled = searchPlacement != SearchPlacement.HIDDEN,
                searchPlacement = searchPlacement,
                dockPosition = pos,
                dockPackages = pkgs,
                dockShowLabelsOnHover = o.optBoolean("dockShowLabelsOnHover", true),
                dockSizeCustomized = dockCustomized,
                search = searchCfg,
                audioMode = audioMode,
                use24HourClock = o.optBoolean("use24HourClock", true),
                showDateInClock = o.optBoolean("showDateInClock", false),
                autoSwitchProfiles = o.optBoolean("autoSwitchProfiles", true),
                activeProfile = activeProf,
                phoneScales = pScales,
                tvScales = tScales,
                dropFolderUri = o.optString("dropFolderUri", ""),
                appDrawerEnabled = o.optBoolean("appDrawerEnabled", true),
                appDrawerStyle = drawerStyle
            )
        }
    }
}

data class RuntimeState(
    val isProjecting: Boolean = false,
    val externalDisplayName: String = "",
    val wifiConnected: Boolean = false,
    val wifiSsid: String = "",
    val wifiLevel: Int = 0,
    val bluetoothEnabled: Boolean = false,
    val connectedBtDevices: List<String> = emptyList(),
    val hasMouse: Boolean = false,
    val hasKeyboard: Boolean = false,
    val batteryPct: Int = 100,
    val isCharging: Boolean = false,
    val batteryTempC: Float = 0f,
    val volumePct: Int = 50,
    val isMuted: Boolean = false,
    val activeAudioSink: AudioSink = AudioSink.PC,
    val userAudioGranted: Boolean = false,
    val audioFailSafeTriggered: Boolean = false,
    val shizukuRunning: Boolean = false,
    val accessibilityActive: Boolean = false,
    val latestDropApkName: String = "",
    val latestDropApkUri: String = "",
    val highlightTarget: HighlightTarget = HighlightTarget.NONE,
    val highlightBadgeText: String = "",
    val capsuleMoveMode: Boolean = false,
    val touchEditMode: Boolean = false,
    val appCatalogVersion: Int = 0,
    val entropicLinuxInstalled: Boolean = false,
    val entropicLinuxVersion: String = "",
    val entropicDistros: List<EntropicDistroEntry> = emptyList(),
    val runningDistroCount: Int = 0,
    val entropicDistroSignature: String = "",
    val clockTickEpochMin: Long = 0L
)

class EntropicStore(context: Context) {
    private val themeFile = File(context.filesDir, "ThemeState.json")
    private val layoutFile = File(context.filesDir, "LayoutState.json")
    private val customThemesFile = File(context.filesDir, "CustomThemes.json")
    private val handler = Handler(Looper.getMainLooper())
    private val undoStack = ArrayDeque<Pair<ThemeState, LayoutState>>()
    private val listeners = LinkedHashSet<() -> Unit>()

    var theme: ThemeState = loadTheme()
        private set
    var layout: LayoutState = loadLayout()
        private set
    var customThemes: List<ThemeState> = loadCustomThemes()
        private set
    var runtime: RuntimeState = RuntimeState()
        private set

    private val saveRunnable = Runnable { writeAtomicNow() }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.toList().forEach { it.invoke() }
    }

    private fun loadTheme(): ThemeState = runCatching {
        if (themeFile.exists()) ThemeState.fromJson(JSONObject(themeFile.readText())) else ThemeState()
    }.getOrDefault(ThemeState())

    private fun loadLayout(): LayoutState = runCatching {
        if (layoutFile.exists()) LayoutState.fromJson(JSONObject(layoutFile.readText())) else LayoutState()
    }.getOrDefault(LayoutState())

    private fun loadCustomThemes(): List<ThemeState> = runCatching {
        if (!customThemesFile.exists()) return@runCatching emptyList()
        val arr = JSONArray(customThemesFile.readText())
        buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(ThemeState.fromJson(it)) }
            }
        }
    }.getOrDefault(emptyList())

    fun allAvailableThemes(): List<ThemeState> = ThemePresets.all + customThemes

    fun saveCustomTheme(candidate: ThemeState) {
        val cleanName = candidate.name.trim().take(40).ifBlank { "Custom ${customThemes.size + 1}" }
        val normalized = candidate.copy(name = cleanName)
        val next = customThemes.filterNot { it.name.equals(cleanName, ignoreCase = true) } + normalized
        customThemes = next
        writeCustomThemesNow()
        notifyListeners()
    }

    fun deleteCustomTheme(name: String) {
        val next = customThemes.filterNot { it.name.equals(name, ignoreCase = true) }
        if (next.size != customThemes.size) {
            customThemes = next
            writeCustomThemesNow()
            notifyListeners()
        }
    }

    fun pushUndoSnapshot() {
        if (undoStack.size >= 24) undoStack.removeFirst()
        undoStack.addLast(theme to layout)
    }

    fun updateLayout(recordUndo: Boolean = true, transform: (LayoutState) -> LayoutState) {
        if (recordUndo) pushUndoSnapshot()
        val next = transform(layout)
        if (next != layout) {
            layout = next
            notifyListeners()
            scheduleSave()
        }
    }

    fun updateTheme(recordUndo: Boolean = true, transform: (ThemeState) -> ThemeState) {
        if (recordUndo) pushUndoSnapshot()
        val next = transform(theme)
        if (next != theme) {
            theme = next
            notifyListeners()
            scheduleSave()
        }
    }

    fun updateRuntime(transform: (RuntimeState) -> RuntimeState) {
        val next = transform(runtime)
        if (next != runtime) {
            runtime = next
            notifyListeners()
        }
    }

    fun setHighlight(target: HighlightTarget, badgeText: String = "") {
        updateRuntime { it.copy(highlightTarget = target, highlightBadgeText = badgeText) }
    }

    fun clearHighlight() {
        if (runtime.highlightTarget != HighlightTarget.NONE) {
            updateRuntime { it.copy(highlightTarget = HighlightTarget.NONE, highlightBadgeText = "") }
        }
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    fun undo() {
        if (undoStack.isEmpty()) return
        val prev = undoStack.removeLast()
        theme = prev.first
        layout = prev.second
        notifyListeners()
        scheduleSave()
    }

    fun moveTrayItem(id: TrayItemId, delta: Int) {
        updateLayout { st ->
            val list = st.trayItems.toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) return@updateLayout st
            val target = (idx + delta).coerceIn(0, list.lastIndex)
            if (target == idx) return@updateLayout st
            val item = list.removeAt(idx)
            list.add(target, item)
            st.copy(trayItems = list)
        }
    }

    fun toggleTrayItem(id: TrayItemId, enabled: Boolean) {
        updateLayout { st ->
            st.copy(trayItems = st.trayItems.map { if (it.id == id) it.copy(enabled = enabled) else it })
        }
    }

    fun resetTrayItems() {
        updateLayout { it.copy(trayEnabled = true, trayItems = TrayItemConfig.defaults()) }
    }

    /**
     * 1-click desktop workspace presets so customization takes one tap instead of tweaking 15 sliders.
     * Always pushes an undo snapshot so users can experiment fearlessly.
     */
    fun applyWorkspacePreset(presetId: String) {
        updateLayout(recordUndo = true) { st ->
            when (presetId) {
                "workstation" -> st.copy(
                    grid = st.grid.copy(rows = 2, cols = 3),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.BOTTOM,
                    searchEnabled = true,
                    searchPlacement = SearchPlacement.FLOATING,
                    appDrawerEnabled = true,
                    appDrawerStyle = AppDrawerStyle.INDEX
                ).withScales { it.copy(heroPaddingDp = 10, splitGapDp = 10, tileInsetDp = 8) }
                "tv_cast" -> st.copy(
                    grid = st.grid.copy(rows = 1, cols = 2),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.BOTTOM,
                    searchEnabled = true,
                    searchPlacement = SearchPlacement.TOP_BAR,
                    appDrawerEnabled = true,
                    appDrawerStyle = AppDrawerStyle.GRID
                ).withScales { it.copy(tvSafeMarginDp = 18, heroPaddingDp = 14, splitGapDp = 14) }
                "left_rail", "ubuntu_deck" -> st.copy(
                    grid = st.grid.copy(rows = 2, cols = 4),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.LEFT,
                    searchEnabled = true,
                    searchPlacement = SearchPlacement.TOP_BAR,
                    appDrawerEnabled = true,
                    appDrawerStyle = AppDrawerStyle.INDEX
                ).withScales { it.copy(heroPaddingDp = 8, splitGapDp = 8, tileInsetDp = 6) }
                "dense" -> st.copy(
                    grid = st.grid.copy(rows = 3, cols = 6),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.BOTTOM,
                    searchEnabled = true,
                    searchPlacement = SearchPlacement.TOP_BAR,
                    appDrawerEnabled = true
                ).withScales { it.copy(heroPaddingDp = 6, splitGapDp = 6, tileInsetDp = 5) }
                "clean" -> st.copy(
                    grid = st.grid.copy(rows = 1, cols = 1),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.BOTTOM,
                    searchEnabled = false,
                    searchPlacement = SearchPlacement.HIDDEN,
                    appDrawerEnabled = true
                ).withScales { it.copy(heroPaddingDp = 18, splitGapDp = 14) }
                else -> st
            }
        }
    }

    /**
     * Finds the first unbound slot in the active workspace grid and binds [launchKey].
     * Returns true if a free slot was assigned, false if every tile is already occupied.
     */
    fun assignToFirstEmptySlot(launchKey: String, label: String): Boolean {
        val g = layout.grid
        for (r in 0 until g.rows) {
            for (c in 0 until g.cols) {
                val cell = g.cellAt(r, c)
                if (!cell.isSubdivided) {
                    if (cell.hero.packageName.isBlank()) {
                        updateLayout(recordUndo = true) { st ->
                            st.copy(grid = st.grid.updateTile(r, c, null, null) {
                                it.copy(packageName = launchKey, title = label)
                            })
                        }
                        return true
                    }
                } else {
                    for (sr in 0 until cell.subRows) {
                        for (sc in 0 until cell.subCols) {
                            if (cell.tileAt(sr, sc).packageName.isBlank()) {
                                updateLayout(recordUndo = true) { st ->
                                    st.copy(grid = st.grid.updateTile(r, c, sr, sc) {
                                        it.copy(packageName = launchKey, title = label)
                                    })
                                }
                                return true
                            }
                        }
                    }
                }
            }
        }
        return false
    }

    fun toggleDockPin(launchKey: String): Boolean {
        val currentlyPinned = layout.dockPackages.contains(launchKey)
        updateLayout(recordUndo = true) { st ->
            val next = st.dockPackages.toMutableList()
            if (currentlyPinned) next.remove(launchKey) else next.add(launchKey)
            st.copy(dockPackages = next, dockEnabled = true)
        }
        return !currentlyPinned
    }

    fun resetSectionScales(section: String) {
        val defaults = if (layout.activeProfile == ScaleProfileMode.TV) {
            ScaleConfig.defaultTv()
        } else {
            ScaleConfig.defaultPhone()
        }
        updateLayout(recordUndo = true) { st ->
            when (section) {
                "tray" -> st.withScales {
                    it.copy(
                        clockScaleSp = defaults.clockScaleSp,
                        trayIconDp = defaults.trayIconDp,
                        traySpacingDp = defaults.traySpacingDp,
                        settingsGearDp = defaults.settingsGearDp
                    )
                }
                "grid" -> st.withScales {
                    it.copy(
                        heroIconDp = defaults.heroIconDp,
                        heroTextSp = defaults.heroTextSp,
                        heroPaddingDp = defaults.heroPaddingDp,
                        tileInsetDp = defaults.tileInsetDp,
                        quadrantIconDp = defaults.quadrantIconDp,
                        quadrantTextSp = defaults.quadrantTextSp,
                        quadrantGapDp = defaults.quadrantGapDp,
                        splitGapDp = defaults.splitGapDp
                    )
                }
                "dock" -> st.withScales {
                    it.copy(
                        dockIconDp = defaults.dockIconDp,
                        dockHoverScalePct = defaults.dockHoverScalePct,
                        dockEdgeOffsetDp = defaults.dockEdgeOffsetDp,
                        dockPaddingDp = defaults.dockPaddingDp
                    )
                }
                "search" -> st.copy(search = SearchCapsuleConfig())
                "theme" -> st.withScales {
                    it.copy(tvSafeMarginDp = defaults.tvSafeMarginDp)
                }
                else -> st
            }
        }
    }

    fun exportThemeJson(): String = theme.toJson().toString(2)

    fun exportLayoutJson(): String = layout.toJson().toString(2)

    fun importThemeJson(raw: String): Result<ThemeState> = runCatching {
        val parsed = ThemeState.fromJson(JSONObject(raw.trim()))
        pushUndoSnapshot()
        theme = parsed
        notifyListeners()
        writeAtomicNow()
        parsed
    }

    fun importLayoutJson(raw: String): Result<LayoutState> = runCatching {
        val parsed = LayoutState.fromJson(JSONObject(raw.trim()))
        pushUndoSnapshot()
        layout = parsed
        notifyListeners()
        writeAtomicNow()
        parsed
    }

    private fun scheduleSave() {
        handler.removeCallbacks(saveRunnable)
        handler.postDelayed(saveRunnable, 240L)
    }

    fun flushNow() {
        handler.removeCallbacks(saveRunnable)
        writeAtomicNow()
    }

    private fun writeAtomicNow() {
        atomicWrite(themeFile, theme.toJson().toString(2))
        atomicWrite(layoutFile, layout.toJson().toString(2))
    }

    private fun writeCustomThemesNow() {
        val arr = JSONArray().apply { customThemes.forEach { put(it.toJson()) } }
        atomicWrite(customThemesFile, arr.toString(2))
    }

    private fun atomicWrite(target: File, content: String) {
        runCatching {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        }
    }
}

private fun validHexOr(raw: String?, fallback: String): String {
    if (raw.isNullOrBlank()) return fallback
    return if (runCatching { Color.parseColor(raw.trim()) }.isSuccess) raw.trim() else fallback
}

private fun validOptionalHex(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return if (runCatching { Color.parseColor(raw.trim()) }.isSuccess) raw.trim() else ""
}

fun safeColor(hex: String, fallback: Int = Color.DKGRAY): Int {
    if (hex.isBlank()) return fallback
    return runCatching { Color.parseColor(hex) }.getOrDefault(fallback)
}

fun colorToHex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

fun withAlpha(color: Int, alpha: Int): Int =
    Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

fun blendColors(c1: Int, c2: Int, ratio: Float): Int {
    val r = ratio.coerceIn(0f, 1f)
    val inv = 1f - r
    val a = (Color.alpha(c1) * inv + Color.alpha(c2) * r).toInt()
    val red = (Color.red(c1) * inv + Color.red(c2) * r).toInt()
    val green = (Color.green(c1) * inv + Color.green(c2) * r).toInt()
    val blue = (Color.blue(c1) * inv + Color.blue(c2) * r).toInt()
    return Color.argb(a, red, green, blue)
}

fun isLightColor(color: Int): Boolean {
    val lum = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
    return lum > 150.0
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density
fun Context.spF(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

fun Context.sdp(value: Int, scaleFactor: Float): Int =
    (value * scaleFactor.coerceIn(0.65f, 1.15f) * resources.displayMetrics.density).toInt().coerceAtLeast(if (value > 0) 1 else 0)

fun Context.sdpF(value: Float, scaleFactor: Float): Float =
    value * scaleFactor.coerceIn(0.65f, 1.15f) * resources.displayMetrics.density

fun Context.ssp(value: Float, scaleFactor: Float): Float =
    (value * scaleFactor.coerceIn(0.65f, 1.15f)).coerceAtLeast(8.5f)

/**
 * Single canonical safe-viewport frame shared by App Drawer, Settings Inspector,
 * EntropicLinux Systems Popover, Session Menu, and Search Results.
 * Guarantees no floating surface ever collides with the Top Bar or Dock.
 */
object ViewportLayoutSolver {
    fun computeSafeFrame(
        viewportW: Int,
        viewportH: Int,
        marginPx: Int,
        topBarRect: android.graphics.Rect?,
        dockRect: android.graphics.Rect?,
        dockEnabled: Boolean,
        dockPosition: DockPosition,
        gapPx: Int
    ): android.graphics.Rect {
        val left = marginPx.coerceAtLeast(0)
        val top = if (topBarRect != null && !topBarRect.isEmpty && topBarRect.bottom > 0) {
            kotlin.math.max(marginPx, topBarRect.bottom + gapPx)
        } else {
            marginPx
        }
        val right = kotlin.math.max(left + 120, viewportW - marginPx)
        val bottom = kotlin.math.max(top + 120, viewportH - marginPx)
        val safe = android.graphics.Rect(left, top, right, bottom)

        if (dockEnabled && dockRect != null && !dockRect.isEmpty) {
            when (dockPosition) {
                DockPosition.BOTTOM -> safe.bottom = kotlin.math.max(
                    safe.top + 80,
                    kotlin.math.min(safe.bottom, dockRect.top - gapPx)
                )
                DockPosition.LEFT -> safe.left = kotlin.math.min(
                    safe.right - 120,
                    kotlin.math.max(safe.left, dockRect.right + gapPx)
                )
                DockPosition.RIGHT -> safe.right = kotlin.math.max(
                    safe.left + 120,
                    kotlin.math.min(safe.right, dockRect.left - gapPx)
                )
            }
        }
        return safe
    }
}
