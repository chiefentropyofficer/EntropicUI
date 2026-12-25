package com.entropic.ui

import android.content.Context

/**
 * Single canonical registry of every EntropicUI setting & system action.
 * Consumed directly by BOTH the Desktop Search Capsule and the Settings Inspector header search
 * so the two surfaces can never drift apart.
 */
data class SettingRegistryItem(
    val id: String,
    val title: String,
    val sectionId: String,
    val sectionTitle: String,
    val keywords: List<String>,
    val isToggle: Boolean = false,
    val stateSummary: (EntropicStore, RuntimeState) -> String,
    val requiresLinux: Boolean = false,
    val directAction: ((Context, EntropicStore, HardwareBridge, SettingsCallbacks) -> Unit)? = null
)

data class SettingsCallbacks(
    val openSection: (String) -> Unit,
    val openThemeStudio: () -> Unit,
    val openAudioWizard: () -> Unit,
    val pickCanvasImage: () -> Unit = {},
    val pickSearchIcon: () -> Unit = {},
    val pickDropFolder: () -> Unit = {}
)

object SettingsRegistry {

    fun allItems(linuxInstalled: Boolean): List<SettingRegistryItem> =
        BASE_ITEMS.filter { !it.requiresLinux || linuxInstalled }

    fun search(query: String, linuxInstalled: Boolean): List<SettingRegistryItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val items = allItems(linuxInstalled)
        val scored = ArrayList<Pair<SettingRegistryItem, Int>>()
        for (item in items) {
            val titleL = item.title.lowercase()
            val secL = item.sectionTitle.lowercase()
            val score = when {
                titleL == q -> 100
                titleL.startsWith(q) -> 85
                titleL.contains(q) -> 70
                item.keywords.any { it == q } -> 80
                item.keywords.any { it.startsWith(q) } -> 65
                item.keywords.any { it.contains(q) } -> 52
                secL.contains(q) -> 40
                else -> 0
            }
            if (score > 0) scored.add(item to score)
        }
        return scored.sortedWith(
            compareByDescending<Pair<SettingRegistryItem, Int>> { it.second }
                .thenBy { it.first.title.lowercase() }
        ).map { it.first }
    }

    private val BASE_ITEMS: List<SettingRegistryItem> = listOf(
        // Chrome visibility toggles (execute directly in place from Search Capsule)
        SettingRegistryItem(
            id = "toggle_tray",
            title = "Status Tray",
            sectionId = "workspace",
            sectionTitle = "Workspace",
            keywords = listOf("status", "tray", "top bar", "topbar", "bar", "clock", "battery"),
            isToggle = true,
            stateSummary = { s, _ -> if (s.layout.trayEnabled) "On" else "Off" },
            directAction = { _, s, _, _ -> s.updateLayout { it.copy(trayEnabled = !it.trayEnabled) } }
        ),
        SettingRegistryItem(
            id = "toggle_dock",
            title = "Floating Dock",
            sectionId = "dock",
            sectionTitle = "Dock & Bar",
            keywords = listOf("dock", "taskbar", "panel", "bar", "pins"),
            isToggle = true,
            stateSummary = { s, _ -> if (s.layout.dockEnabled) "On" else "Off" },
            directAction = { _, s, _, _ -> s.updateLayout { it.copy(dockEnabled = !it.dockEnabled) } }
        ),
        SettingRegistryItem(
            id = "toggle_search",
            title = "Search Capsule",
            sectionId = "search",
            sectionTitle = "Search & Drawer",
            keywords = listOf("search", "capsule", "command", "spotlight", "finder"),
            isToggle = true,
            stateSummary = { s, _ ->
                when (s.layout.searchPlacement) {
                    SearchPlacement.FLOATING -> "Floating"
                    SearchPlacement.TOP_BAR -> "Top Bar"
                    SearchPlacement.HIDDEN -> "Hidden"
                }
            },
            directAction = { _, s, _, _ ->
                s.updateLayout {
                    val next = when (it.searchPlacement) {
                        SearchPlacement.FLOATING -> SearchPlacement.TOP_BAR
                        SearchPlacement.TOP_BAR -> SearchPlacement.HIDDEN
                        SearchPlacement.HIDDEN -> SearchPlacement.FLOATING
                    }
                    it.copy(searchPlacement = next, searchEnabled = next != SearchPlacement.HIDDEN)
                }
            }
        ),
        SettingRegistryItem(
            id = "toggle_drawer",
            title = "Corner App Drawer",
            sectionId = "search",
            sectionTitle = "Search & Drawer",
            keywords = listOf("apps", "drawer", "menu", "launcher", "corner", "start"),
            isToggle = true,
            stateSummary = { s, _ -> if (s.layout.appDrawerEnabled) "On" else "Off" },
            directAction = { _, s, _, _ -> s.updateLayout { it.copy(appDrawerEnabled = !it.appDrawerEnabled) } }
        ),
        SettingRegistryItem(
            id = "toggle_drawer_mode",
            title = "App Drawer Layout Mode",
            sectionId = "search",
            sectionTitle = "Search & Drawer",
            keywords = listOf("index", "grid", "drawer", "layout", "apps", "list", "atlas"),
            isToggle = true,
            stateSummary = { s, _ -> if (s.layout.appDrawerStyle == AppDrawerStyle.INDEX) "Index" else "Grid" },
            directAction = { _, s, _, _ ->
                s.updateLayout {
                    val next = if (it.appDrawerStyle == AppDrawerStyle.INDEX) AppDrawerStyle.GRID else AppDrawerStyle.INDEX
                    it.copy(appDrawerStyle = next)
                }
            }
        ),
        SettingRegistryItem(
            id = "toggle_24h_clock",
            title = "24-Hour Clock",
            sectionId = "dock",
            sectionTitle = "Dock & Bar",
            keywords = listOf("clock", "time", "24h", "12h", "am", "pm"),
            isToggle = true,
            stateSummary = { s, _ -> if (s.layout.use24HourClock) "24h" else "12h" },
            directAction = { _, s, _, _ -> s.updateLayout { it.copy(use24HourClock = !it.use24HourClock) } }
        ),
        SettingRegistryItem(
            id = "toggle_clock_date",
            title = "Show Date in Clock",
            sectionId = "dock",
            sectionTitle = "Dock & Bar",
            keywords = listOf("date", "clock", "day", "calendar", "top bar"),
            isToggle = true,
            stateSummary = { s, _ -> if (s.layout.showDateInClock) "Shown" else "Hidden" },
            directAction = { _, s, _, _ -> s.updateLayout { it.copy(showDateInClock = !it.showDateInClock) } }
        ),
        SettingRegistryItem(
            id = "toggle_dock_labels",
            title = "Dock Hover Labels",
            sectionId = "dock",
            sectionTitle = "Dock & Bar",
            keywords = listOf("dock", "labels", "tooltip", "hover"),
            isToggle = true,
            stateSummary = { s, _ -> if (s.layout.dockShowLabelsOnHover) "On" else "Off" },
            directAction = { _, s, _, _ -> s.updateLayout { it.copy(dockShowLabelsOnHover = !it.dockShowLabelsOnHover) } }
        ),
        SettingRegistryItem(
            id = "toggle_auto_profile",
            title = "Auto-Switch Display Profile",
            sectionId = "display",
            sectionTitle = "Display & Audio",
            keywords = listOf("auto", "cast", "tv", "phone", "profile", "display", "miracast", "hdmi"),
            isToggle = true,
            stateSummary = { s, _ -> if (s.layout.autoSwitchProfiles) "Auto" else "Manual" },
            directAction = { _, s, _, _ -> s.updateLayout { it.copy(autoSwitchProfiles = !it.autoSwitchProfiles) } }
        ),
        SettingRegistryItem(
            id = "toggle_edit_layout",
            title = "Edit Layout Mode",
            sectionId = "grid",
            sectionTitle = "Grid & Tiles",
            keywords = listOf("edit", "layout", "reorder", "tile", "numbers", "badges", "touch"),
            isToggle = true,
            stateSummary = { _, rt -> if (rt.touchEditMode) "Active" else "Off" },
            directAction = { _, s, _, _ -> s.updateRuntime { it.copy(touchEditMode = !it.touchEditMode) } }
        ),
        // Jump-to-section & slider/modal entries
        SettingRegistryItem(
            id = "global_scale",
            title = "Global UI Scale",
            sectionId = "workspace",
            sectionTitle = "Workspace",
            keywords = listOf("scale", "zoom", "size", "dpi", "optical", "shrink", "larger", "smaller"),
            stateSummary = { s, _ -> "${s.layout.scales.globalScalePct}%" }
        ),
        SettingRegistryItem(
            id = "dock_size",
            title = "Dock Icon Size",
            sectionId = "dock",
            sectionTitle = "Dock & Bar",
            keywords = listOf("dock", "size", "icon", "padding", "edge"),
            stateSummary = { s, _ -> "${s.layout.scales.dockIconDp}dp" }
        ),
        SettingRegistryItem(
            id = "dock_position",
            title = "Dock Position",
            sectionId = "dock",
            sectionTitle = "Dock & Bar",
            keywords = listOf("dock", "position", "bottom", "left", "right", "edge"),
            stateSummary = { s, _ -> s.layout.dockPosition.name.lowercase().replaceFirstChar { it.uppercase() } }
        ),
        SettingRegistryItem(
            id = "workspace_presets",
            title = "Workspace Presets",
            sectionId = "workspace",
            sectionTitle = "Workspace",
            keywords = listOf("preset", "workstation", "tv cast", "left rail", "dense", "clean", "layout"),
            stateSummary = { s, _ -> "${s.layout.grid.rows}×${s.layout.grid.cols}" }
        ),
        SettingRegistryItem(
            id = "grid_rows_cols",
            title = "Grid Dimensions & Tile Spacing",
            sectionId = "grid",
            sectionTitle = "Grid & Tiles",
            keywords = listOf("grid", "tiles", "rows", "columns", "gap", "padding", "inset", "subdivide"),
            stateSummary = { s, _ -> "${s.layout.grid.rows}×${s.layout.grid.cols}" }
        ),
        SettingRegistryItem(
            id = "search_placement",
            title = "Search Placement (Floating / Top Bar / Hidden)",
            sectionId = "search",
            sectionTitle = "Search & Drawer",
            keywords = listOf("search", "placement", "floating", "top bar", "hidden", "move", "capsule"),
            stateSummary = { s, _ ->
                when (s.layout.searchPlacement) {
                    SearchPlacement.FLOATING -> "Floating"
                    SearchPlacement.TOP_BAR -> "Top Bar"
                    SearchPlacement.HIDDEN -> "Hidden"
                }
            }
        ),
        SettingRegistryItem(
            id = "theme_studio",
            title = "Theme Studio",
            sectionId = "appearance",
            sectionTitle = "Appearance",
            keywords = listOf("theme", "color", "accent", "studio", "palette", "dark", "light", "obsidian"),
            stateSummary = { s, _ -> s.theme.name },
            directAction = { _, _, _, cb -> cb.openThemeStudio() }
        ),
        SettingRegistryItem(
            id = "wallpaper",
            title = "Desktop Wallpaper",
            sectionId = "appearance",
            sectionTitle = "Appearance",
            keywords = listOf("wallpaper", "background", "image", "wallhaven", "dim", "canvas"),
            stateSummary = { s, _ -> if (s.theme.canvasImageFile.isNotBlank()) "Image" else "Gradient" },
            directAction = { _, _, _, cb -> cb.pickCanvasImage() }
        ),
        SettingRegistryItem(
            id = "display_profile",
            title = "Display Profile (Phone / TV)",
            sectionId = "display",
            sectionTitle = "Display & Audio",
            keywords = listOf("display", "profile", "phone", "tv", "cast", "miracast", "hdmi", "projection"),
            stateSummary = { s, _ -> if (s.layout.activeProfile == ScaleProfileMode.TV) "TV" else "Phone" }
        ),
        SettingRegistryItem(
            id = "audio_routing",
            title = "Audio Routing Setup",
            sectionId = "display",
            sectionTitle = "Display & Audio",
            keywords = listOf("audio", "sound", "volume", "tv", "bluetooth", "speaker", "shizuku", "routing"),
            stateSummary = { s, _ -> if (s.layout.audioMode == AudioRoutingMode.USER_ROUTES) "User Routes" else "TV-First" },
            directAction = { _, _, _, cb -> cb.openAudioWizard() }
        ),
        SettingRegistryItem(
            id = "accessibility_actions",
            title = "Accessibility & Power Actions",
            sectionId = "system",
            sectionTitle = "System",
            keywords = listOf("accessibility", "sleep", "lock", "power", "recents", "system"),
            stateSummary = { _, rt -> if (rt.accessibilityActive) "Active" else "Off" }
        ),
        SettingRegistryItem(
            id = "drop_folder",
            title = "Drop Folder (APK Watcher)",
            sectionId = "system",
            sectionTitle = "System",
            keywords = listOf("drop", "apk", "folder", "install", "saf", "watch"),
            stateSummary = { s, _ -> if (s.layout.dropFolderUri.isNotBlank()) "Linked" else "Unset" },
            directAction = { _, _, _, cb -> cb.pickDropFolder() }
        ),
        SettingRegistryItem(
            id = "reload_sync",
            title = "Reload Apps & Sync",
            sectionId = "system",
            sectionTitle = "System",
            keywords = listOf("reload", "refresh", "sync", "apps", "catalog", "rescan"),
            stateSummary = { _, _ -> "Run now" },
            directAction = { _, _, hw, _ -> hw.refreshCatalogAndLinuxAsync() }
        ),
        SettingRegistryItem(
            id = "linux_sync",
            title = "Sync EntropicLinux Systems",
            sectionId = "linux",
            sectionTitle = "Linux",
            keywords = listOf("linux", "entropiclinux", "distro", "ubuntu", "devuan", "debian", "sync", "console"),
            requiresLinux = true,
            stateSummary = { _, rt ->
                if (rt.runningDistroCount > 0) "${rt.runningDistroCount} Live" else "${rt.entropicDistros.size} deployed"
            },
            directAction = { _, _, hw, _ -> hw.refreshCatalogAndLinuxAsync() }
        ),
        SettingRegistryItem(
            id = "linux_console",
            title = "Open EntropicLinux Console",
            sectionId = "linux",
            sectionTitle = "Linux",
            keywords = listOf("linux", "console", "terminal", "entropiclinux", "distro", "hypervisor"),
            requiresLinux = true,
            stateSummary = { _, rt -> rt.entropicLinuxVersion.ifBlank { "Open" } },
            directAction = { ctx, _, _, _ -> EntropicLinuxBridge.openConsole(ctx) }
        )
    )
}
