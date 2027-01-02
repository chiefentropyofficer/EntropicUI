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
enum class AudioRoutingMode { WIRELESS_PROJECTION, USER_ROUTES }
enum class AudioSink { TV, BT, PC }
enum class ScaleProfileMode { PHONE, TV }
enum class BackdropType { THEME_SURFACE, SOLID_COLOR, GRADIENT, IMAGE_FILE, TRANSPARENT }
enum class AppDrawerStyle { START_MENU, UBUNTU_GRID }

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
    val name: String = "Datum Graphite",
    val canvasBg: String = DatumTokens.HEX_GROUND,
    val canvasBgEnd: String = DatumTokens.HEX_GROUND,
    val canvasImageFile: String = "",
    val canvasDimAlpha: Int = 110,
    val surfaceBg: String = DatumTokens.HEX_PLATE,
    val surfaceAlpha: Int = 255,
    val accent: String = DatumTokens.HEX_SIGNAL,
    val accentSecondary: String = DatumTokens.HEX_CAUTION,
    val textPrimary: String = DatumTokens.HEX_INK,
    val textMuted: String = DatumTokens.HEX_INK_SECONDARY,
    val border: String = DatumTokens.HEX_RULE,
    val dockBg: String = DatumTokens.HEX_GROUND,
    val dockAlpha: Int = 255,
    val capsuleBg: String = DatumTokens.HEX_WELL,
    val capsuleAlpha: Int = 255,
    val heroCornerDp: Int = 0,
    val quadrantCornerDp: Int = 0,
    val dockCornerDp: Int = 0,
    val capsuleCornerDp: Int = 2,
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
            name = o.optString("name", "Datum Graphite").trim().take(40).ifBlank { "Custom" },
            canvasBg = validHexOr(o.optString("canvasBg"), DatumTokens.HEX_GROUND),
            canvasBgEnd = validHexOr(o.optString("canvasBgEnd"), DatumTokens.HEX_GROUND),
            canvasImageFile = o.optString("canvasImageFile", ""),
            canvasDimAlpha = o.optInt("canvasDimAlpha", 110).coerceIn(0, 235),
            surfaceBg = validHexOr(o.optString("surfaceBg"), DatumTokens.HEX_PLATE),
            surfaceAlpha = o.optInt("surfaceAlpha", 255).coerceIn(0, 255),
            accent = validHexOr(o.optString("accent"), DatumTokens.HEX_SIGNAL),
            accentSecondary = validHexOr(o.optString("accentSecondary"), DatumTokens.HEX_CAUTION),
            textPrimary = validHexOr(o.optString("textPrimary"), DatumTokens.HEX_INK),
            textMuted = validHexOr(o.optString("textMuted"), DatumTokens.HEX_INK_SECONDARY),
            border = validHexOr(o.optString("border"), DatumTokens.HEX_RULE),
            dockBg = validHexOr(o.optString("dockBg"), DatumTokens.HEX_GROUND),
            dockAlpha = o.optInt("dockAlpha", 255).coerceIn(0, 255),
            capsuleBg = validHexOr(o.optString("capsuleBg"), DatumTokens.HEX_WELL),
            capsuleAlpha = o.optInt("capsuleAlpha", 255).coerceIn(0, 255),
            heroCornerDp = o.optInt("heroCornerDp", 0).coerceIn(0, 36),
            quadrantCornerDp = o.optInt("quadrantCornerDp", 0).coerceIn(0, 28),
            dockCornerDp = o.optInt("dockCornerDp", 0).coerceIn(0, 42),
            capsuleCornerDp = o.optInt("capsuleCornerDp", 2).coerceIn(0, 36),
            scrimStrength = o.optInt("scrimStrength", 128).coerceIn(0, 230)
        )
    }
}

object ThemePresets {
    val all: List<ThemeState> = listOf(
        ThemeState(name = "Datum Graphite"),
        ThemeState(
            name = "Drafting Paper",
            canvasBg = DatumTokens.HEX_PAPER_GROUND,
            canvasBgEnd = DatumTokens.HEX_PAPER_GROUND,
            surfaceBg = DatumTokens.HEX_PAPER_PLATE,
            surfaceAlpha = 255,
            accent = DatumTokens.HEX_PAPER_SIGNAL,
            accentSecondary = DatumTokens.HEX_PAPER_CAUTION,
            textPrimary = DatumTokens.HEX_PAPER_INK,
            textMuted = DatumTokens.HEX_PAPER_INK_SECONDARY,
            border = DatumTokens.HEX_PAPER_RULE,
            dockBg = DatumTokens.HEX_PAPER_GROUND,
            dockAlpha = 255,
            capsuleBg = DatumTokens.HEX_PAPER_WELL,
            capsuleAlpha = 255,
            heroCornerDp = 0,
            quadrantCornerDp = 0,
            dockCornerDp = 0,
            capsuleCornerDp = 2,
            scrimStrength = 96
        ),
        ThemeState(
            name = "Datum Brass",
            canvasBg = DatumTokens.HEX_GROUND,
            canvasBgEnd = DatumTokens.HEX_GROUND,
            surfaceBg = DatumTokens.HEX_PLATE,
            surfaceAlpha = 255,
            accent = "#C99738",
            accentSecondary = DatumTokens.HEX_CAUTION,
            textPrimary = DatumTokens.HEX_INK,
            textMuted = DatumTokens.HEX_INK_SECONDARY,
            border = DatumTokens.HEX_RULE,
            dockBg = DatumTokens.HEX_GROUND,
            dockAlpha = 255,
            capsuleBg = DatumTokens.HEX_WELL,
            capsuleAlpha = 255,
            heroCornerDp = 0,
            quadrantCornerDp = 0,
            dockCornerDp = 0,
            capsuleCornerDp = 2
        ),
        ThemeState(
            name = "Datum Cobalt",
            canvasBg = DatumTokens.HEX_GROUND,
            canvasBgEnd = DatumTokens.HEX_GROUND,
            surfaceBg = DatumTokens.HEX_PLATE,
            surfaceAlpha = 255,
            accent = "#4A7FB5",
            accentSecondary = DatumTokens.HEX_CAUTION,
            textPrimary = DatumTokens.HEX_INK,
            textMuted = DatumTokens.HEX_INK_SECONDARY,
            border = DatumTokens.HEX_RULE,
            dockBg = DatumTokens.HEX_GROUND,
            dockAlpha = 255,
            capsuleBg = DatumTokens.HEX_WELL,
            capsuleAlpha = 255,
            heroCornerDp = 0,
            quadrantCornerDp = 0,
            dockCornerDp = 0,
            capsuleCornerDp = 2
        )
    )
}

data class TileSpec(
    val packageName: String = "",
    val title: String = "",
    val showTitle: Boolean = true,
    val iconKey: String = "",
    val iconTintHex: String = "",
    val backdropType: BackdropType = BackdropType.THEME_SURFACE,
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
                BackdropType.valueOf(o.optString("backdropType", "THEME_SURFACE"))
            }.getOrDefault(BackdropType.THEME_SURFACE),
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

    /** Drops sub-tiles that fall outside the current subRows×subCols bounds (subdivision shrink orphans). */
    fun pruned(): GridCellSpec {
        if (subTiles.isEmpty()) return this
        val kept = LinkedHashMap<String, TileSpec>()
        for (sr in 0 until subRows) {
            for (sc in 0 until subCols) {
                subTiles["$sr,$sc"]?.let { kept["$sr,$sc"] = it }
            }
        }
        return if (kept.size == subTiles.size) this else copy(subTiles = kept)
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
            return GridCellSpec(sr, sc, hero, map).pruned()
        }
    }
}

data class WorkspaceGridConfig(
    val rows: Int = 1,
    val cols: Int = 2,
    val cells: Map<String, GridCellSpec> = mapOf("0,1" to GridCellSpec(subRows = 2, subCols = 1))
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

    /**
     * Drops persisted cells whose "r,c" key falls outside the current rows×cols bounds.
     * Shrinking the grid otherwise strands entries (e.g. "3,5") in LayoutState.json forever —
     * invisible at render time but bloating every save and structural comparison.
     */
    fun pruned(): WorkspaceGridConfig {
        if (cells.isEmpty()) return this
        val kept = LinkedHashMap<String, GridCellSpec>()
        var changed = false
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                cells["$r,$c"]?.let { cell ->
                    val prunedCell = cell.pruned()
                    if (prunedCell !== cell) changed = true
                    kept["$r,$c"] = prunedCell
                }
            }
        }
        if (kept.size != cells.size) changed = true
        return if (!changed) this else copy(cells = kept)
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
            return WorkspaceGridConfig(r, c, map).pruned()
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
            return WorkspaceGridConfig(rows = 1, cols = cols, cells = map).pruned()
        }
    }
}

data class SearchCapsuleConfig(
    val mode: SearchCapsuleMode = SearchCapsuleMode.PILL,
    val iconKey: String = "",
    val widthDp: Int = 224,
    val iconDp: Int = 20,
    val textSp: Int = 14,
    val expandLeftOnRight: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mode", mode.name)
        put("iconKey", iconKey)
        put("widthDp", widthDp)
        put("iconDp", iconDp)
        put("textSp", textSp)
        put("expandLeftOnRight", expandLeftOnRight)
    }

    companion object {
        fun fromJson(o: JSONObject): SearchCapsuleConfig {
            val mode = runCatching { SearchCapsuleMode.valueOf(o.optString("mode", "PILL")) }
                .getOrDefault(SearchCapsuleMode.PILL)
            val expandLeft = if (o.has("expandLeftOnRight")) {
                o.optBoolean("expandLeftOnRight", true)
            } else {
                o.optBoolean("mirrorOnRightSide", true)
            }
            return SearchCapsuleConfig(
                mode = mode,
                iconKey = o.optString("iconKey", ""),
                widthDp = o.optInt("widthDp", 224).coerceIn(130, 560),
                iconDp = o.optInt("iconDp", 20).coerceIn(14, 42),
                textSp = o.optInt("textSp", 14).coerceIn(11, 24),
                expandLeftOnRight = expandLeft
            )
        }
    }
}

data class ScaleConfig(
    val tvSafeMarginDp: Int = 18,
    val splitGapDp: Int = 14,
    val quadrantGapDp: Int = 8,
    val clockScaleSp: Int = 16,
    val trayIconDp: Int = 20,
    val traySpacingDp: Int = 8,
    val settingsGearDp: Int = 22,
    val heroIconDp: Int = 68,
    val heroTextSp: Int = 22,
    val heroPaddingDp: Int = 16,
    val tileInsetDp: Int = 12,
    val quadrantIconDp: Int = 34,
    val quadrantTextSp: Int = 13,
    val dockIconDp: Int = 44,
    val dockHoverScalePct: Int = 118,
    val dockEdgeOffsetDp: Int = 12,
    val dockPaddingDp: Int = 12
) {
    fun toJson(): JSONObject = JSONObject().apply {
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
            tvSafeMarginDp = 24,
            splitGapDp = 16,
            quadrantGapDp = 10,
            clockScaleSp = 19,
            trayIconDp = 23,
            traySpacingDp = 10,
            settingsGearDp = 25,
            heroIconDp = 82,
            heroTextSp = 26,
            heroPaddingDp = 20,
            tileInsetDp = 14,
            quadrantIconDp = 42,
            quadrantTextSp = 15,
            dockIconDp = 50,
            dockHoverScalePct = 120,
            dockEdgeOffsetDp = 14,
            dockPaddingDp = 14
        )

        fun fromJson(o: JSONObject): ScaleConfig = ScaleConfig(
            tvSafeMarginDp = o.optInt("tvSafeMarginDp", 18).coerceIn(0, 64),
            splitGapDp = o.optInt("splitGapDp", 14).coerceIn(2, 36),
            quadrantGapDp = o.optInt("quadrantGapDp", 8).coerceIn(2, 24),
            clockScaleSp = o.optInt("clockScaleSp", 16).coerceIn(11, 34),
            trayIconDp = o.optInt("trayIconDp", 20).coerceIn(14, 40),
            traySpacingDp = o.optInt("traySpacingDp", 8).coerceIn(2, 22),
            settingsGearDp = o.optInt("settingsGearDp", 22).coerceIn(14, 44),
            heroIconDp = o.optInt("heroIconDp", 68).coerceIn(28, 148),
            heroTextSp = o.optInt("heroTextSp", 22).coerceIn(12, 44),
            heroPaddingDp = o.optInt("heroPaddingDp", 16).coerceIn(0, 44),
            tileInsetDp = o.optInt("tileInsetDp", 12).coerceIn(2, 36),
            quadrantIconDp = o.optInt("quadrantIconDp", 34).coerceIn(16, 86),
            quadrantTextSp = o.optInt("quadrantTextSp", 13).coerceIn(9, 26),
            dockIconDp = o.optInt("dockIconDp", 44).coerceIn(24, 80),
            dockHoverScalePct = o.optInt("dockHoverScalePct", 118).coerceIn(100, 145),
            dockEdgeOffsetDp = o.optInt("dockEdgeOffsetDp", 12).coerceIn(0, 36),
            dockPaddingDp = o.optInt("dockPaddingDp", 12).coerceIn(4, 28)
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
    val dockPosition: DockPosition = DockPosition.BOTTOM,
    val dockPackages: List<String> = emptyList(),
    val dockShowLabelsOnHover: Boolean = true,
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
    val appDrawerStyle: AppDrawerStyle = AppDrawerStyle.START_MENU,
    // Round-20 M-1: persisted external-display memory. The bridge's instance
    // flags (round-18 L-2's seenProjectingForCurrentDisplay, round-19 M-1's
    // hadExternalDisplay) died with the process and with the bridge on config
    // recreation, so both isInitial doors in refreshDisplays re-applied
    // TV-first/demote over an explicit user choice on every restart — a
    // dongle-less device's manual TV choice reset on every process start, and a
    // manual PHONE choice made while projecting was lost to any LMK kill.
    // Presence: an external display was observed attached (any state — standby
    // counts as present). SeenProjecting: the current display was observed
    // actually projecting. Telemetry memory, not a render input — deliberately
    // absent from every render signature; written via updateLayout(recordUndo =
    // false), whose equality skip keeps display-event churn (brightness ticks
    // etc.) from notifying listeners or scheduling saves.
    val externalDisplayPresent: Boolean = false,
    val externalDisplaySeenProjecting: Boolean = false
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
        put("schema", "entropic_layout_v2")
        put("firstLaunchDone", firstLaunchDone)
        put("grid", grid.toJson())
        put("trayEnabled", trayEnabled)
        put("trayItems", JSONArray().apply { trayItems.forEach { put(it.toJson()) } })
        put("dockEnabled", dockEnabled)
        put("searchEnabled", searchEnabled)
        put("dockPosition", dockPosition.name)
        put("dockPackages", JSONArray().apply { dockPackages.forEach { put(it) } })
        put("dockShowLabelsOnHover", dockShowLabelsOnHover)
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
        put("externalDisplayPresent", externalDisplayPresent)
        put("externalDisplaySeenProjecting", externalDisplaySeenProjecting)
    }

    companion object {
        fun fromJson(o: JSONObject): LayoutState {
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
            val audioMode = runCatching {
                AudioRoutingMode.valueOf(o.optString("audioMode", "WIRELESS_PROJECTION"))
            }.getOrDefault(AudioRoutingMode.WIRELESS_PROJECTION)
            val activeProf = runCatching {
                ScaleProfileMode.valueOf(o.optString("activeProfile", "PHONE"))
            }.getOrDefault(ScaleProfileMode.PHONE)
            val legacyScales = o.optJSONObject("scales")?.let { ScaleConfig.fromJson(it) }
            val pScales = o.optJSONObject("phoneScales")?.let { ScaleConfig.fromJson(it) }
                ?: legacyScales ?: ScaleConfig.defaultPhone()
            val tScales = o.optJSONObject("tvScales")?.let { ScaleConfig.fromJson(it) }
                ?: ScaleConfig.defaultTv()
            val drawerStyle = runCatching {
                AppDrawerStyle.valueOf(o.optString("appDrawerStyle", "START_MENU"))
            }.getOrDefault(AppDrawerStyle.START_MENU)

            return LayoutState(
                firstLaunchDone = o.optBoolean("firstLaunchDone", false),
                grid = grid,
                trayEnabled = o.optBoolean("trayEnabled", true),
                trayItems = trayItems,
                dockEnabled = o.optBoolean("dockEnabled", true),
                searchEnabled = o.optBoolean("searchEnabled", true),
                dockPosition = pos,
                dockPackages = pkgs,
                dockShowLabelsOnHover = o.optBoolean("dockShowLabelsOnHover", true),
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
                appDrawerStyle = drawerStyle,
                externalDisplayPresent = o.optBoolean("externalDisplayPresent", false),
                externalDisplaySeenProjecting = o.optBoolean("externalDisplaySeenProjecting", false)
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
    // Round-16 F1: bonded (paired) Bluetooth device names — enumerated on HardwareBridge's
    // ioPool (the Bluetooth-stack binder round-trip no longer runs on the UI thread per
    // tray click) and rendered by the Bluetooth popover from the store, like every
    // other telemetry consumer.
    val pairedBtDevices: List<String> = emptyList(),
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
    // Round-13 M-8: Shizuku APP presence (a PackageManager query) — probed on ioPool
    // by refreshPrivilegesAsync and consumed by the audio wizard's step cards, which
    // used to call findInstalledShizukuPackage() inline on every renderBody (UI thread
    // binder round-trip, contradicting the file's own round-7 L-3 contract).
    val shizukuInstalled: Boolean = false,
    val accessibilityActive: Boolean = false,
    val latestDropApkName: String = "",
    val latestDropApkUri: String = "",
    val highlightTarget: HighlightTarget = HighlightTarget.NONE,
    val highlightBadgeText: String = "",
    val touchEditMode: Boolean = false,
    val appCatalogVersion: Int = 0,
    val entropicLinuxInstalled: Boolean = false,
    val entropicLinuxVersion: String = "",
    val entropicDistros: List<EntropicDistroEntry> = emptyList(),
    val runningDistroCount: Int = 0,
    val entropicDistroSignature: String = "",
    val entropicCastInstalled: Boolean = false,
    val castPhase: String = EntropicCastBridge.PHASE_IDLE,
    val castTargetName: String = "",
    val castSealed: Boolean = false,
    val castSignature: String = "",
    val clockTickEpochMin: Long = 0L
)

/**
 * Process-wide snapshot of the active scale profile, maintained by [EntropicStore].
 * Dialog helpers without a store reference (the anchorDialogBelowSpine call sites)
 * read this so sheets anchor against the ACTUAL Band 1 rail (40dp phone / 54dp TV)
 * instead of always assuming the phone rail and overlapping the spine in TV mode.
 */
object ActiveProfileCache {
    @Volatile
    var active: ScaleProfileMode = ScaleProfileMode.PHONE
}

class EntropicStore(context: Context) {
    private val context: Context = context.applicationContext
    private val themeFile = File(this.context.filesDir, "ThemeState.json")
    private val layoutFile = File(this.context.filesDir, "LayoutState.json")
    private val customThemesFile = File(this.context.filesDir, "CustomThemes.json")
    private val studioRevertFile = File(this.context.filesDir, "ThemeStudioRevert.json")
    private val handler = Handler(Looper.getMainLooper())
    private val undoStack = ArrayDeque<Pair<ThemeState, LayoutState>>()
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    // Round-7 M-3: HardwareBridge's ioPool refresh tasks read these fields across
    // threads (signature gating in refreshLinuxBridgeAsync / refreshCastBridgeAsync
    // compares against the APPLIED store state). Without volatile publication those
    // reads have no happens-before edge and can act on arbitrarily stale values —
    // nondeterministically resurrecting the exact "rail misses a live transition"
    // bug class the r5/r6 signature gating was built to fix. All values are immutable
    // data classes, so volatile reference publication is sufficient.
    @Volatile
    var theme: ThemeState = loadTheme()
        private set
    @Volatile
    var layout: LayoutState = loadLayout()
        private set
    @Volatile
    var customThemes: List<ThemeState> = loadCustomThemes()
        private set
    @Volatile
    var runtime: RuntimeState = RuntimeState()
        private set

    // Round-8 L-5: steady-state saves must not do file I/O on the main thread. JSON is
    // serialized on the caller (pure CPU, sub-millisecond); only the tmp+rename write
    // moves to this dedicated writer thread. Teardown (flushNow) stays SYNCHRONOUS —
    // the write must land before the process can die — and invalidates any queued
    // async save via the sequence counter so a stale queued write can never overwrite
    // a newer flush (the seq re-check happens inside the same store lock as the write).
    private val ioWriter = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "entropic-store-io").apply { isDaemon = true }
    }
    @Volatile
    private var writerShutdown = false
    private val saveSeq = java.util.concurrent.atomic.AtomicLong(0L)

    private val saveRunnable = Runnable { saveAsync() }

    private fun saveAsync() {
        if (writerShutdown) return
        val seq = saveSeq.incrementAndGet()
        val themeJson = theme.toJson().toString(2)
        val layoutJson = layout.toJson().toString(2)
        runCatching { ioWriter.execute { writeIfCurrent(seq, themeJson, layoutJson) } }
    }

    fun shutdown() {
        writerShutdown = true
        flushNow()
        ioWriter.shutdown()
    }

    @Synchronized
    private fun writeIfCurrent(seq: Long, themeJson: String, layoutJson: String) {
        // Superseded by a newer save or ANY synchronous write (flush/import — see
        // writeAtomicNow): abort instead of regressing the newer state on disk.
        if (seq != saveSeq.get()) return
        atomicWrite(themeFile, themeJson)
        atomicWrite(layoutFile, layoutJson)
    }

    init {
        ActiveProfileCache.active = layout.activeProfile
        restorePendingThemeStudioRevert()
    }

    /**
     * Round-7 H-1: while the Theme Studio is open its live-preview edits write straight
     * through to ThemeState.json (updateTheme → scheduleSave), and the studio's
     * in-memory dismiss-revert can never run when the process dies or the task is
     * removed with the dialog showing — the window is torn down without invoking the
     * dismiss listener, so the never-applied draft would become the persisted theme on
     * the next launch. The studio therefore captures a DURABLE revert point next to
     * its live writes; THIS construction finds it, restores it, and writes it through
     * BEFORE deleting the marker (write-then-delete, so a second crash mid-restore can
     * never strand the draft either).
     */
    private fun restorePendingThemeStudioRevert() {
        if (!studioRevertFile.exists()) return
        val restored = runCatching {
            ThemeState.fromJson(JSONObject(studioRevertFile.readText()))
        }.getOrNull()
        if (restored != null && restored != theme) {
            theme = restored
            writeAtomicNow()
        }
        // A parse failure means the revert point is worthless — delete regardless so a
        // corrupt marker can't wedge every future launch into the restore path.
        runCatching { studioRevertFile.delete() }
    }

    /** Captures [revertPoint] as the durable pre-studio theme (see [restorePendingThemeStudioRevert]). */
    fun markThemeStudioRevertPoint(revertPoint: ThemeState) {
        atomicWrite(studioRevertFile, revertPoint.toJson().toString(2))
    }

    /** Drops the durable revert point once the studio session resolved in-memory (applied or reverted). */
    fun clearThemeStudioRevertPoint() {
        runCatching { studioRevertFile.delete() }
    }

    /** Single assignment point for [layout]; keeps the process-wide profile cache fresh. */
    private fun publishLayout(next: LayoutState) {
        layout = next
        ActiveProfileCache.active = next.activeProfile
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.toList().forEach { it.invoke() }
    }

    private fun backupCorruptFile(file: File) {
        if (!file.exists()) return
        runCatching {
            val bak = File(file.parentFile, "${file.name}.bak")
            if (bak.exists()) bak.delete()
            file.renameTo(bak)
        }
    }

    private fun loadTheme(): ThemeState = runCatching {
        if (themeFile.exists()) ThemeState.fromJson(JSONObject(themeFile.readText())) else ThemeState()
    }.onFailure {
        backupCorruptFile(themeFile)
    }.getOrDefault(ThemeState())

    private fun loadLayout(): LayoutState = runCatching {
        if (layoutFile.exists()) LayoutState.fromJson(JSONObject(layoutFile.readText())) else LayoutState()
    }.onFailure {
        backupCorruptFile(layoutFile)
    }.getOrDefault(LayoutState())

    private fun loadCustomThemes(): List<ThemeState> = runCatching {
        if (!customThemesFile.exists()) return@runCatching emptyList()
        val arr = JSONArray(customThemesFile.readText())
        buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(ThemeState.fromJson(it)) }
            }
        }
    }.onFailure {
        backupCorruptFile(customThemesFile)
    }.getOrDefault(emptyList())

    fun allAvailableThemes(): List<ThemeState> = ThemePresets.all + customThemes

    /** Saves [candidate]; returns the NORMALIZED theme actually stored (name de-collided). */
    fun saveCustomTheme(candidate: ThemeState): ThemeState {
        val baseName = candidate.name.trim().take(40).ifBlank { "Custom ${customThemes.size + 1}" }
        // Never allow a custom theme to shadow a built-in preset's name: Theme Studio's
        // Library classifies rows as custom by name, so a custom saved as "Datum
        // Graphite" would list twice with no delete affordance on either row.
        val cleanName = if (ThemePresets.all.any { it.name.equals(baseName, ignoreCase = true) }) {
            "$baseName (Custom)".take(40)
        } else baseName
        val normalized = candidate.copy(name = cleanName)
        val next = customThemes.filterNot { it.name.equals(cleanName, ignoreCase = true) } + normalized
        customThemes = next
        writeCustomThemesNow()
        notifyListeners()
        return normalized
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
        synchronized(undoStack) {
            if (undoStack.size >= 24) undoStack.removeFirst()
            undoStack.addLast(theme to layout)
        }
    }

    fun updateLayout(recordUndo: Boolean = true, transform: (LayoutState) -> LayoutState) {
        val prev = layout
        var next = transform(prev)
        // Resize paths (Settings sliders, context-menu presets) must not strand cells
        // outside the new rows×cols bounds in LayoutState.json forever.
        if (next.grid.rows != prev.grid.rows || next.grid.cols != prev.grid.cols) {
            next = next.copy(grid = next.grid.pruned())
        }
        if (next != prev) {
            if (recordUndo) pushUndoSnapshot()
            publishLayout(next)
            notifyListeners()
            scheduleSave()
        }
    }

    fun updateTheme(recordUndo: Boolean = true, transform: (ThemeState) -> ThemeState) {
        val next = transform(theme)
        if (next != theme) {
            if (recordUndo) pushUndoSnapshot()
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

    /**
     * Round-17 L-1: pure re-render poke. The settings drawer's open()/close() change
     * no store fields (drawer visibility is view state), so nothing notified
     * listeners — the top-bar gear's active bit (a buildTopBarSignature member since
     * r11 L-1) only re-evaluated on the next unrelated store write (a telemetry
     * change, or close()'s clearHighlight when a slider highlight happened to be
     * armed). open()/close() now poke the render loop directly; no state changes,
     * no save is scheduled.
     */
    fun requestRender() {
        notifyListeners()
    }

    fun clearHighlight() {
        if (runtime.highlightTarget != HighlightTarget.NONE) {
            updateRuntime { it.copy(highlightTarget = HighlightTarget.NONE, highlightBadgeText = "") }
        }
    }

    fun canUndo(): Boolean = synchronized(undoStack) { undoStack.isNotEmpty() }

    fun undo() {
        val prev = synchronized(undoStack) {
            if (undoStack.isEmpty()) return
            undoStack.removeLast()
        }
        val cur = layout
        theme = prev.first
        publishLayout(
            prev.second.copy(
                externalDisplayPresent = cur.externalDisplayPresent,
                externalDisplaySeenProjecting = cur.externalDisplaySeenProjecting
            )
        )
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
                    appDrawerEnabled = true,
                    appDrawerStyle = AppDrawerStyle.START_MENU
                ).withScales { it.copy(heroPaddingDp = 12, splitGapDp = 12, tileInsetDp = 10) }
                "tv_cast" -> st.copy(
                    grid = st.grid.copy(rows = 1, cols = 2),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.BOTTOM,
                    searchEnabled = true,
                    appDrawerEnabled = true,
                    appDrawerStyle = AppDrawerStyle.UBUNTU_GRID
                ).withScales { it.copy(tvSafeMarginDp = 24, heroPaddingDp = 16, splitGapDp = 16) }
                "ubuntu_deck" -> st.copy(
                    grid = st.grid.copy(rows = 2, cols = 4),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.LEFT,
                    searchEnabled = true,
                    appDrawerEnabled = true,
                    appDrawerStyle = AppDrawerStyle.UBUNTU_GRID
                ).withScales { it.copy(heroPaddingDp = 10, splitGapDp = 10, tileInsetDp = 8) }
                "dense" -> st.copy(
                    grid = st.grid.copy(rows = 3, cols = 6),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.BOTTOM,
                    searchEnabled = true,
                    appDrawerEnabled = true
                ).withScales { it.copy(heroPaddingDp = 8, splitGapDp = 8, tileInsetDp = 6) }
                "clean" -> st.copy(
                    grid = st.grid.copy(rows = 1, cols = 1),
                    trayEnabled = true,
                    dockEnabled = true,
                    dockPosition = DockPosition.BOTTOM,
                    searchEnabled = false,
                    appDrawerEnabled = true
                ).withScales { it.copy(heroPaddingDp = 24, splitGapDp = 16) }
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
                        VectorMaskHelper.autoResolveVectorIconForTile(context, this, r, c, null, null, launchKey, label)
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
                                VectorMaskHelper.autoResolveVectorIconForTile(context, this, r, c, sr, sc, launchKey, label)
                                return true
                            }
                        }
                    }
                }
            }
        }
        return false
    }

    /**
     * Round-20 M-6: identity of a dock key's RESOLVED app — the store-side twin
     * of the drawer's resolvedAppIdentity, lifted here so the MUTATION layer
     * (toggleDockPin, dock context menus) speaks the same identity as the render
     * layer. The round-17 M-5 canonicalization is identity-preserving for PLAIN
     * keys, and loadLaunchableApps flips a plain app's launchKey between `pkg`
     * and `pkg/cls` when an app update changes its launcher-activity count — so
     * key-form comparisons admitted both forms of one app into persisted dock
     * state. Identity: the resolved app's package/activity for plain apps
     * (stable across the flip — both key forms resolve to the same catalog
     * entry), the canonical distro key for distros. Unresolved keys (no
     * snapshot / unknown key) fall back to the legacy canonical form.
     */
    fun resolvedDockIdentity(key: String): String {
        val app = if (AppCatalog.hasSnapshot()) AppCatalog.getApp(context, key) else null
        return when {
            app == null -> EntropicLinuxBridge.canonicalDockKey(key)
            app.isEntropicDistro -> if (app.distroId.isNotBlank()) {
                "${EntropicLinuxBridge.DISTRO_KEY_PREFIX}${app.distroId}"
            } else {
                EntropicLinuxBridge.canonicalDockKey(key)
            }
            else -> "${app.packageName}/${app.activityName}"
        }
    }

    /**
     * Pins/unpins [launchKey] from the dock. Distro keys are CANONICALIZED first:
     * a distro can be referred to by its `entropic-distro:<id>` key or by an
     * enumerated alias component key (`pkg/cls`), and different entry points
     * historically stored different forms — pinning one form while the other is
     * present produced two dock tiles for the same distro. Toggling removes
     * EVERY key form that resolves to the same app before applying the requested
     * state. Round-20 M-6 extended the same guarantee from distros to PLAIN
     * apps, whose launchKey flips `pkg` ↔ `pkg/cls` across app updates — the
     * comparison keys on [resolvedDockIdentity], not the raw key form.
     */
    fun toggleDockPin(launchKey: String): Boolean {
        // Round-20 M-6: resolved-app identity, not key-form canonicalization.
        // Pinning the post-update key form of an already-pinned plain app used
        // to store a SECOND form (canonicalDockKey returns plain keys
        // unchanged), rendering two identical dock slots and mislabeling the
        // context-menu action "Pin to Dock" for an already-pinned app. The
        // toggle now removes EVERY key form that resolves to the same app, and
        // the added key is the identity string itself — a valid, resolvable key
        // form for both flavors (pkg/activity for plain apps, the canonical
        // entropic-distro:<id> for distros).
        val canon = resolvedDockIdentity(launchKey)
        var pinnedNow = false
        updateLayout(recordUndo = true) { st ->
            val identities = st.dockPackages.map { resolvedDockIdentity(it) }
            val currentlyPinned = identities.contains(canon)
            val next = st.dockPackages.filterIndexed { idx, _ -> identities[idx] != canon }.toMutableList()
            if (!currentlyPinned) next.add(canon)
            pinnedNow = !currentlyPinned
            st.copy(dockPackages = next, dockEnabled = if (pinnedNow) true else st.dockEnabled)
        }
        return pinnedNow
    }

    /**
     * Resets the controls shown by the named Settings drawer section — both the
     * layout-scale sliders and the theme-token sliders that live in the same section.
     * Both halves run as guarded no-undo updates behind exactly ONE up-front snapshot
     * (pushed only when at least one half will actually change), so a single Undo
     * reverts the whole section reset and a no-op reset consumes no undo slot.
     */
    fun resetSectionScales(section: String) {
        val defaults = if (layout.activeProfile == ScaleProfileMode.TV) {
            ScaleConfig.defaultTv()
        } else {
            ScaleConfig.defaultPhone()
        }
        fun newLayout(st: LayoutState): LayoutState = when (section) {
            // "tray" also restores item order/enabled set (what resetTrayItems did), so
            // the section Reset is one atomic change behind the single snapshot below.
            // Round-15 P5: r11 L-13's doctrine applied to this branch — reset ONLY the
            // controls the tray section itself renders. trayEnabled's toggle lives in
            // the "Workspace chrome" section and is NOT force-restored here anymore;
            // the 24-hour clock / show-date switches the tray section DOES render are
            // now included (to their LayoutState defaults: true / false).
            "tray" -> st.copy(
                trayItems = TrayItemConfig.defaults(),
                use24HourClock = true,
                showDateInClock = false
            ).withScales {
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
            // r11 L-13: reset ONLY the controls this section shows (enable toggle,
            // pill width, the icon) — the whole-config reset silently reverted mode/
            // iconDp/textSp/expandLeftOnRight, which the section does not own.
            "search" -> st.copy(
                search = st.search.copy(widthDp = 224, iconKey = ""),
                searchEnabled = true
            )
            "system" -> st.withScales {
                it.copy(tvSafeMarginDp = defaults.tvSafeMarginDp)
            }
            else -> st
        }
        fun newTheme(th: ThemeState): ThemeState = when (section) {
            // Theme defaults mirror ThemeState()'s built-in token values.
            // r11 L-16: the section's Corner Radius slider writes quadrantCornerDp too
            // (v/2) — the reset must restore it or sub-grid tiles keep their rounding
            // while hero tiles go sharp (a visibly half-reset section with no other
            // control able to fix the remainder).
            "grid" -> th.copy(
                heroCornerDp = 0,
                quadrantCornerDp = 0,
                scrimStrength = if (DatumTokens.isLightTheme(th)) 96 else 128
            )
            "dock" -> th.copy(dockAlpha = 255, dockCornerDp = 0)
            "system" -> th.copy(canvasDimAlpha = 110, surfaceAlpha = 255)
            else -> th
        }

        if (newLayout(layout) != layout || newTheme(theme) != theme) {
            pushUndoSnapshot()
        }
        updateLayout(recordUndo = false) { newLayout(it) }
        updateTheme(recordUndo = false) { newTheme(it) }
    }

    fun exportThemeJson(): String = theme.toJson().toString(2)

    fun exportLayoutJson(): String = layout.toJson().toString(2)

    fun importThemeJson(raw: String): Result<ThemeState> = runCatching {
        val obj = JSONObject(raw.trim())
        val schema = obj.optString("schema", "")
        require(schema == "entropic_theme_v1") {
            "Expected schema 'entropic_theme_v1', got '${schema.ifBlank { "<missing>" }}'"
        }
        val parsed = ThemeState.fromJson(obj)
        val prev = theme
        theme = parsed
        if (!writeAtomicNow()) {
            theme = prev
            error("Failed to persist imported theme to disk")
        }
        synchronized(undoStack) {
            if (undoStack.size >= 24) undoStack.removeFirst()
            undoStack.addLast(prev to layout)
        }
        notifyListeners()
        parsed
    }

    fun importLayoutJson(raw: String): Result<LayoutState> = runCatching {
        val obj = JSONObject(raw.trim())
        val schema = obj.optString("schema", "")
        require(schema == "entropic_layout_v2") {
            "Expected schema 'entropic_layout_v2', got '${schema.ifBlank { "<missing>" }}'"
        }
        val prev = layout
        val parsed = LayoutState.fromJson(obj).copy(
            externalDisplayPresent = prev.externalDisplayPresent,
            externalDisplaySeenProjecting = prev.externalDisplaySeenProjecting
        )
        publishLayout(parsed)
        if (!writeAtomicNow()) {
            publishLayout(prev)
            error("Failed to persist imported layout to disk")
        }
        synchronized(undoStack) {
            if (undoStack.size >= 24) undoStack.removeFirst()
            undoStack.addLast(theme to prev)
        }
        notifyListeners()
        parsed
    }

    private fun scheduleSave() {
        handler.removeCallbacks(saveRunnable)
        handler.postDelayed(saveRunnable, 240L)
    }

    fun flushNow() {
        handler.removeCallbacks(saveRunnable)
        // writeAtomicNow bumps the save sequence (round-9 M-1), so any queued async
        // save aborts at its staleness re-check and can never regress state after
        // this flush.
        writeAtomicNow()
    }

    @Synchronized
    private fun writeAtomicNow(): Boolean {
        // Round-9 M-1: bump FIRST so EVERY synchronous write — JSON imports, teardown
        // flushes, the studio-revert restore — invalidates queued async saves: a task
        // enqueued before this write fails its seq re-check in writeIfCurrent and
        // aborts instead of regressing the just-persisted state. Holding the store
        // monitor across the whole document pair ensures ThemeState.json and
        // LayoutState.json never interleave with another writer.
        saveSeq.incrementAndGet()
        val okTheme = atomicWrite(themeFile, theme.toJson().toString(2))
        val okLayout = atomicWrite(layoutFile, layout.toJson().toString(2))
        return okTheme && okLayout
    }

    private fun writeCustomThemesNow() {
        val arr = JSONArray().apply { customThemes.forEach { put(it.toJson()) } }
        atomicWrite(customThemesFile, arr.toString(2))
    }

    @Synchronized
    private fun atomicWrite(target: File, content: String): Boolean = runCatching {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            runCatching {
                try {
                    java.nio.file.Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    java.nio.file.Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING
                    )
                }
            }.getOrElse {
                tmp.delete()
                throw it
            }
        }
        true
    }.onFailure { err ->
        android.util.Log.w("EntropicStore", "atomicWrite failed for ${target.name}: ${err.message}")
    }.getOrDefault(false)
}

private fun validHexOr(raw: String?, fallback: String): String {
    if (raw.isNullOrBlank()) return fallback
    val parsed = runCatching { Color.parseColor(raw.trim()) }.getOrNull() ?: return fallback
    return colorToHex(parsed)
}

private fun validOptionalHex(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val parsed = runCatching { Color.parseColor(raw.trim()) }.getOrNull() ?: return ""
    return colorToHex(parsed)
}

fun safeColor(hex: String, fallback: Int = Color.DKGRAY): Int {
    val trimmed = hex.trim()
    if (trimmed.isEmpty()) return fallback
    return runCatching { Color.parseColor(trimmed) }.getOrDefault(fallback)
}

fun colorToHex(color: Int): String = String.format(java.util.Locale.ROOT, "#%06X", 0xFFFFFF and color)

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

fun Context.dp(value: Int): Int = kotlin.math.round(value * resources.displayMetrics.density).toInt()
fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density
fun Context.spF(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
