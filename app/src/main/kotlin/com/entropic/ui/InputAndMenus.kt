package com.entropic.ui

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class AppCategory(val label: String) {
    LINUX("Linux"),
    MEDIA("Media"),
    WEB("Web & Social"),
    TOOLS("Tools"),
    GAMES("Games"),
    SYSTEM("System"),
    OTHER("Apps")
}

data class InstalledApp(
    val label: String,
    val packageName: String,
    val icon: Drawable?,
    val activityName: String = "",
    val launchKey: String = packageName,
    val distroId: String = "",
    val isEntropicDistro: Boolean = false,
    val isRunning: Boolean = false,
    val badgeText: String = "",
    val category: AppCategory = AppCategory.OTHER
)

object AppCatalog {
    private const val RECENT_PREFS = "entropic_recent_apps"
    private const val RECENT_KEY = "recent_launch_keys"
    private const val MAX_RECENT = 16

    @Volatile
    private var cachedApps: List<InstalledApp>? = null
    private val appByKey = ConcurrentHashMap<String, InstalledApp>()

    fun invalidate() {
        cachedApps = null
        appByKey.clear()
    }

    /**
     * Component-aware Home Launcher catalog.
     *
     * Key fixes:
     * 1. Enumerates via `LauncherApps.getActivityList` (with `queryIntentActivities` fallback)
     *    and deduplicates by `ComponentName` (`pkg/cls`) instead of `packageName`, so ALL
     *    enabled EntropicLinux `<activity-alias>` distro icons appear with their own label & icon.
     * 2. Merges deployed EntropicLinux distros from `EntropicLinuxBridge` without creating
     *    duplicates when an alias is already enabled, unlocking all 22 distros cleanly.
     */
    fun loadLaunchableApps(context: Context, forceReload: Boolean = false): List<InstalledApp> {
        if (!forceReload) {
            cachedApps?.let { return it }
        }
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val rawEntries = ArrayList<RawActivityEntry>()
        val seenComponents = HashSet<String>()

        // Primary: official LauncherApps API (accurately surfaces enabled <activity-alias> items)
        val la = appCtx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        val laList = runCatching { la?.getActivityList(null, Process.myUserHandle()) }.getOrNull()
        if (!laList.isNullOrEmpty()) {
            for (info in laList) {
                val cn = info.componentName
                val pkg = cn.packageName
                val cls = cn.className
                if (pkg == appCtx.packageName) continue
                val compKey = "$pkg/$cls"
                if (!seenComponents.add(compKey)) continue
                rawEntries.add(
                    RawActivityEntry(
                        label = info.label?.toString()?.ifBlank { pkg } ?: pkg,
                        packageName = pkg,
                        activityName = cls,
                        icon = runCatching { info.getBadgedIcon(0) }.getOrNull()
                            ?: runCatching { info.getIcon(0) }.getOrNull(),
                        appInfo = info.applicationInfo
                    )
                )
            }
        } else {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
            for (info in resolved) {
                val ai = info.activityInfo ?: continue
                val pkg = ai.packageName
                val cls = ai.name
                if (pkg == appCtx.packageName) continue
                val compKey = "$pkg/$cls"
                if (!seenComponents.add(compKey)) continue
                rawEntries.add(
                    RawActivityEntry(
                        label = info.loadLabel(pm)?.toString()?.ifBlank { pkg } ?: pkg,
                        packageName = pkg,
                        activityName = cls,
                        icon = runCatching { info.loadIcon(pm) }.getOrNull(),
                        appInfo = ai.applicationInfo
                    )
                )
            }
        }

        // Count how many launcher entries belong to each package so single-activity apps keep
        // clean backward-compatible `packageName` launch keys while aliases use `pkg/cls`.
        val countByPkg = HashMap<String, Int>()
        rawEntries.forEach { e -> countByPkg[e.packageName] = (countByPkg[e.packageName] ?: 0) + 1 }

        val linuxSnap = EntropicLinuxBridge.latestSnapshot
        val distroById = linuxSnap.distros.associateBy { it.id }
        val coveredDistroIds = HashSet<String>()

        val result = ArrayList<InstalledApp>(rawEntries.size + linuxSnap.deployedDistros.size)
        val keyMap = HashMap<String, InstalledApp>()

        for (e in rawEntries) {
            val multiEntryPkg = (countByPkg[e.packageName] ?: 1) > 1
            val resolvedDistroId = EntropicLinuxBridge.resolveDistroIdForComponent(
                appCtx, e.packageName, e.activityName
            ).orEmpty()
            val isDistroAlias = resolvedDistroId.isNotBlank()
            val matchedDistro = if (isDistroAlias) distroById[resolvedDistroId] else null

            val launchKey = if (multiEntryPkg || isDistroAlias) {
                "${e.packageName}/${e.activityName}"
            } else {
                e.packageName
            }

            val isRunning = matchedDistro?.isRunning == true
            val badge = when {
                isDistroAlias && isRunning -> "LIVE"
                isDistroAlias -> "LINUX"
                e.packageName == EntropicLinuxBridge.PACKAGE_NAME -> "HYPERVISOR"
                multiEntryPkg -> "ALT"
                else -> ""
            }
            val effectiveLabel = if (isDistroAlias && matchedDistro != null && matchedDistro.customLabel.isNotBlank()) {
                matchedDistro.customLabel
            } else {
                e.label
            }
            val category = when {
                isDistroAlias || e.packageName == EntropicLinuxBridge.PACKAGE_NAME -> AppCategory.LINUX
                else -> classifyApp(e.packageName, e.appInfo)
            }

            val item = InstalledApp(
                label = effectiveLabel,
                packageName = e.packageName,
                icon = e.icon,
                activityName = e.activityName,
                launchKey = launchKey,
                distroId = resolvedDistroId,
                isEntropicDistro = isDistroAlias,
                isRunning = isRunning,
                badgeText = badge,
                category = category
            )
            result.add(item)
            keyMap[launchKey] = item
            keyMap["${e.packageName}/${e.activityName}"] = item
            if (!isDistroAlias && !keyMap.containsKey(e.packageName)) {
                keyMap[e.packageName] = item
            }
            if (isDistroAlias) {
                coveredDistroIds.add(resolvedDistroId)
                keyMap["${EntropicLinuxBridge.DISTRO_KEY_PREFIX}$resolvedDistroId"] = item
            }
        }

        // Merge any additional deployed EntropicLinux distros (including the 16 distros without
        // static manifest <activity-alias> declarations) without duplicating active aliases.
        if (linuxSnap.installed) {
            for (distro in linuxSnap.deployedDistros) {
                if (coveredDistroIds.contains(distro.id)) continue
                val icon = EntropicLinuxBridge.loadDistroIcon(appCtx, distro)
                val item = InstalledApp(
                    label = distro.effectiveLabel,
                    packageName = EntropicLinuxBridge.PACKAGE_NAME,
                    icon = icon,
                    activityName = distro.launchComponent,
                    launchKey = distro.launchKey,
                    distroId = distro.id,
                    isEntropicDistro = true,
                    isRunning = distro.isRunning,
                    badgeText = if (distro.isRunning) "LIVE" else "LINUX",
                    category = AppCategory.LINUX
                )
                result.add(item)
                keyMap[distro.launchKey] = item
                if (distro.launchComponent.isNotBlank()) {
                    keyMap["${EntropicLinuxBridge.PACKAGE_NAME}/${distro.launchComponent}"] = item
                }
            }
        }

        result.sortWith(
            compareByDescending<InstalledApp> { it.isRunning }
                .thenBy { it.label.lowercase(Locale.getDefault()) }
        )

        cachedApps = result
        appByKey.clear()
        appByKey.putAll(keyMap)
        return result
    }

    fun getApp(context: Context, key: String): InstalledApp? {
        if (key.isBlank()) return null
        appByKey[key]?.let { return it }

        // Handle EntropicLinux provider distro launch keys (`entropic-distro:<id>`)
        if (EntropicLinuxBridge.isDistroLaunchKey(key)) {
            val id = EntropicLinuxBridge.extractDistroId(key)
            val distro = EntropicLinuxBridge.findDistro(id) ?: return null
            return InstalledApp(
                label = distro.effectiveLabel,
                packageName = EntropicLinuxBridge.PACKAGE_NAME,
                icon = EntropicLinuxBridge.loadDistroIcon(context, distro),
                activityName = distro.launchComponent,
                launchKey = distro.launchKey,
                distroId = distro.id,
                isEntropicDistro = true,
                isRunning = distro.isRunning,
                badgeText = if (distro.isRunning) "LIVE" else "LINUX",
                category = AppCategory.LINUX
            ).also { appByKey[key] = it }
        }

        val pm = context.packageManager
        // Handle explicit component keys (`packageName/activityName`, including <activity-alias>)
        if (key.contains("/")) {
            val cn = ComponentName.unflattenFromString(key)
            if (cn != null) {
                val resolvedDistroId = EntropicLinuxBridge.resolveDistroIdForComponent(
                    context, cn.packageName, cn.className
                ).orEmpty()
                val ai = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getActivityInfo(cn, PackageManager.ComponentInfoFlags.of(0L))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getActivityInfo(cn, 0)
                    }
                }.getOrNull()
                if (ai != null) {
                    val distro = if (resolvedDistroId.isNotBlank()) EntropicLinuxBridge.findDistro(resolvedDistroId) else null
                    return InstalledApp(
                        label = distro?.customLabel?.ifBlank { ai.loadLabel(pm).toString() }
                            ?: ai.loadLabel(pm).toString(),
                        packageName = cn.packageName,
                        icon = runCatching { ai.loadIcon(pm) }.getOrNull(),
                        activityName = cn.className,
                        launchKey = key,
                        distroId = resolvedDistroId,
                        isEntropicDistro = resolvedDistroId.isNotBlank(),
                        isRunning = distro?.isRunning == true,
                        badgeText = when {
                            distro?.isRunning == true -> "LIVE"
                            resolvedDistroId.isNotBlank() -> "LINUX"
                            else -> "ALT"
                        },
                        category = if (resolvedDistroId.isNotBlank()) AppCategory.LINUX else classifyApp(cn.packageName, ai.applicationInfo)
                    ).also { appByKey[key] = it }
                }
                // Fallback: if alias was disabled but maps to a deployed EntropicLinux distro
                if (resolvedDistroId.isNotBlank()) {
                    return getApp(context, "${EntropicLinuxBridge.DISTRO_KEY_PREFIX}$resolvedDistroId")
                }
            }
        }

        val pkg = key.substringBefore("/")
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            InstalledApp(
                label = pm.getApplicationLabel(info).toString(),
                packageName = pkg,
                icon = pm.getApplicationIcon(info),
                launchKey = pkg,
                category = classifyApp(pkg, info)
            ).also { appByKey[key] = it }
        }.getOrNull()
    }

    fun launch(context: Context, launchKey: String) {
        if (launchKey.isBlank()) return
        recordRecent(context, launchKey)

        // 1. Direct EntropicLinux distro launch key
        if (EntropicLinuxBridge.isDistroLaunchKey(launchKey)) {
            EntropicLinuxBridge.launchDistro(context, EntropicLinuxBridge.extractDistroId(launchKey))
            return
        }

        // 2. Explicit component launch (e.g. EntropicLinux <activity-alias> or secondary launcher activity)
        if (launchKey.contains("/")) {
            val cn = ComponentName.unflattenFromString(launchKey)
            if (cn != null) {
                val explicit = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = cn
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                }
                val launched = runCatching { context.startActivity(explicit); true }.getOrDefault(false)
                if (launched) return

                // If an EntropicLinux alias was toggled off, still launch via trampoline seamlessly
                val distroId = EntropicLinuxBridge.resolveDistroIdForComponent(
                    context, cn.packageName, cn.className
                )
                if (!distroId.isNullOrBlank()) {
                    EntropicLinuxBridge.launchDistro(context, distroId)
                    return
                }
            }
        }

        // 3. Standard single-launcher package launch
        val pkg = launchKey.substringBefore("/")
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(launchIntent) }.onFailure {
                Toast.makeText(context, "Unable to launch $pkg", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, "App unavailable: $pkg", Toast.LENGTH_SHORT).show()
        }
    }

    fun openAppInfo(context: Context, launchKey: String) {
        if (launchKey.isBlank()) return
        val pkg = when {
            EntropicLinuxBridge.isDistroLaunchKey(launchKey) -> EntropicLinuxBridge.PACKAGE_NAME
            launchKey.contains("/") -> launchKey.substringBefore("/")
            else -> launchKey
        }
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$pkg")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun recordRecent(context: Context, launchKey: String) {
        if (launchKey.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(RECENT_PREFS, Context.MODE_PRIVATE)
        val current = getRecentKeys(context).toMutableList()
        current.remove(launchKey)
        current.add(0, launchKey)
        val trimmed = current.take(MAX_RECENT)
        prefs.edit().putString(RECENT_KEY, trimmed.joinToString("\n")).apply()
    }

    fun getRecentKeys(context: Context): List<String> {
        val prefs = context.applicationContext.getSharedPreferences(RECENT_PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(RECENT_KEY, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split('\n').filter { it.isNotBlank() }
    }

    private fun classifyApp(pkg: String, appInfo: ApplicationInfo?): AppCategory {
        val p = pkg.lowercase(Locale.getDefault())
        if (p == EntropicLinuxBridge.PACKAGE_NAME || p.contains("termux") || p.contains("linux")) {
            return AppCategory.LINUX
        }
        if (appInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            when (appInfo.category) {
                ApplicationInfo.CATEGORY_GAME -> return AppCategory.GAMES
                ApplicationInfo.CATEGORY_AUDIO,
                ApplicationInfo.CATEGORY_VIDEO,
                ApplicationInfo.CATEGORY_IMAGE -> return AppCategory.MEDIA
                ApplicationInfo.CATEGORY_SOCIAL,
                ApplicationInfo.CATEGORY_NEWS -> return AppCategory.WEB
                ApplicationInfo.CATEGORY_PRODUCTIVITY -> return AppCategory.TOOLS
            }
        }
        return when {
            p.contains("chrome") || p.contains("firefox") || p.contains("browser") ||
                p.contains("brave") || p.contains("edge") || p.contains("telegram") ||
                p.contains("whatsapp") || p.contains("discord") || p.contains("reddit") -> AppCategory.WEB
            p.contains("youtube") || p.contains("spotify") || p.contains("vlc") ||
                p.contains("plex") || p.contains("netflix") || p.contains("kodi") ||
                p.contains("music") || p.contains("video") || p.contains("gallery") ||
                p.contains("camera") || p.contains("photos") -> AppCategory.MEDIA
            p.contains("settings") || p.contains("android.providers") ||
                p.contains("systemui") || p.contains("vending") || p.contains("packageinstaller") -> AppCategory.SYSTEM
            p.contains("file") || p.contains("code") || p.contains("editor") ||
                p.contains("notes") || p.contains("calc") || p.contains("clock") ||
                p.contains("shizuku") || p.contains("shell") || p.contains("ssh") -> AppCategory.TOOLS
            else -> AppCategory.OTHER
        }
    }

    private data class RawActivityEntry(
        val label: String,
        val packageName: String,
        val activityName: String,
        val icon: Drawable?,
        val appInfo: ApplicationInfo?
    )
}

/**
 * Intercepts Bluetooth mouse right-click AND clean touch long-press so desktop customization
 * works effortlessly with either pointer or finger without hunting for hidden edit switches.
 */
fun View.attachDesktopContextMenu(onRightClick: (rawX: Float, rawY: Float) -> Unit) {
    var lastTouchX = 0f
    var lastTouchY = 0f
    var hasTouchPoint = false

    isLongClickable = true
    setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
            lastTouchX = event.rawX
            lastTouchY = event.rawY
            hasTouchPoint = true
        }
        false
    }
    setOnLongClickListener { v ->
        if (hasTouchPoint) {
            onRightClick(lastTouchX, lastTouchY)
        } else {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            onRightClick(loc[0] + v.width / 2f, loc[1] + v.height / 2f)
        }
        true
    }
    setOnGenericMotionListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
            event.actionButton == MotionEvent.BUTTON_SECONDARY
        ) {
            onRightClick(event.rawX, event.rawY)
            true
        } else {
            false
        }
    }
    setOnContextClickListener { v ->
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        onRightClick(loc[0] + v.width / 2f, loc[1] + v.height / 2f)
        true
    }
}

data class ContextAction(
    val label: String,
    val destructive: Boolean = false,
    val dividerAbove: Boolean = false,
    val onClick: () -> Unit
)

object DesktopContextMenu {
    private var activePopup: PopupWindow? = null

    fun dismiss() {
        activePopup?.dismiss()
        activePopup = null
    }

    fun isShowing(): Boolean = activePopup?.isShowing == true

    fun show(
        context: Context,
        anchorRoot: View,
        theme: ThemeState,
        rawX: Float,
        rawY: Float,
        actions: List<ContextAction>
    ) {
        DesktopPopovers.dismiss()
        dismiss()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(6)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(withAlpha(safeColor(theme.surfaceBg), 248))
                cornerRadius = context.dpF(12f)
                setStroke(context.dp(1), safeColor(theme.border))
            }
            elevation = context.dpF(14f)
        }

        val textColor = safeColor(theme.textPrimary)
        val accentColor = safeColor(theme.accent)
        val borderColor = withAlpha(safeColor(theme.border), 150)
        val dangerColor = Color.parseColor("#FF5C6C")

        actions.forEach { action ->
            if (action.dividerAbove) {
                container.addView(View(context).apply {
                    setBackgroundColor(borderColor)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1)
                    ).apply {
                        topMargin = context.dp(4)
                        bottomMargin = context.dp(4)
                    }
                })
            }
            val item = TextView(context).apply {
                text = action.label
                textSize = 13.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (action.destructive) dangerColor else textColor)
                setPadding(context.dp(14), context.dp(8), context.dp(18), context.dp(8))
                val normalBg = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    cornerRadius = context.dpF(8f)
                }
                val hoverBg = GradientDrawable().apply {
                    setColor(withAlpha(if (action.destructive) dangerColor else accentColor, 42))
                    cornerRadius = context.dpF(8f)
                }
                background = normalBg
                setOnHoverListener { _, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = normalBg
                    }
                    false
                }
                setOnClickListener {
                    dismiss()
                    action.onClick()
                }
            }
            container.addView(item)
        }

        container.measure(
            View.MeasureSpec.makeMeasureSpec(context.dp(250), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(context.dp(540), View.MeasureSpec.AT_MOST)
        )

        val popupWidth = container.measuredWidth.coerceAtLeast(context.dp(176))
        val popupHeight = container.measuredHeight
        val maxX = (anchorRoot.width - popupWidth - context.dp(10)).coerceAtLeast(context.dp(8))
        val maxY = (anchorRoot.height - popupHeight - context.dp(10)).coerceAtLeast(context.dp(8))
        val x = rawX.toInt().coerceIn(context.dp(8), maxX)
        val y = rawY.toInt().coerceIn(context.dp(8), maxY)

        activePopup = PopupWindow(container, popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            showAtLocation(anchorRoot, Gravity.NO_GRAVITY, x, y)
        }
    }
}

// ============================================================================
// TOP-BAR DESKTOP POPOVERS (VOLUME/AUDIO, POWER, BLUETOOTH, CLOCK, SESSION)
// ============================================================================

object DesktopPopovers {
    private var activePopup: PopupWindow? = null

    fun dismiss() {
        activePopup?.dismiss()
        activePopup = null
    }

    fun isShowing(): Boolean = activePopup?.isShowing == true

    private fun showAnchored(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        theme: ThemeState,
        widthDp: Int,
        content: View
    ) {
        DesktopContextMenu.dismiss()
        dismiss()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(14)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(withAlpha(safeColor(theme.surfaceBg), 248))
                cornerRadius = context.dpF(14f)
                setStroke(context.dp(1), safeColor(theme.border))
            }
            elevation = context.dpF(16f)
            addView(content)
        }

        val widthPx = context.dp(widthDp).coerceAtMost((anchorRoot.width * 0.92f).toInt())
        card.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((anchorRoot.height * 0.82f).toInt(), View.MeasureSpec.AT_MOST)
        )

        val loc = IntArray(2)
        anchorView.getLocationOnScreen(loc)
        val rootLoc = IntArray(2)
        anchorRoot.getLocationOnScreen(rootLoc)

        val relLeft = loc[0] - rootLoc[0]
        val relBottom = (loc[1] - rootLoc[1]) + anchorView.height + context.dp(8)
        val preferRightAligned = relLeft > anchorRoot.width / 2

        val rawX = if (preferRightAligned) {
            relLeft + anchorView.width - widthPx
        } else {
            relLeft
        }
        val maxX = (anchorRoot.width - widthPx - context.dp(10)).coerceAtLeast(context.dp(8))
        val clampedX = rawX.coerceIn(context.dp(8), maxX)
        val maxY = (anchorRoot.height - card.measuredHeight - context.dp(10)).coerceAtLeast(context.dp(8))
        val clampedY = relBottom.coerceIn(context.dp(8), maxY)

        activePopup = PopupWindow(card, widthPx, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            showAtLocation(anchorRoot, Gravity.NO_GRAVITY, clampedX, clampedY)
        }
    }

    fun showVolumePopover(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        store: EntropicStore,
        hardware: HardwareBridge,
        onOpenAudioWizard: () -> Unit
    ) {
        hardware.refreshPrivileges()
        hardware.refreshAudioState()
        val theme = store.theme
        val rt = store.runtime
        val mode = store.layout.audioMode
        val badge = hardware.currentAudioBadge()
        val canRoute = mode == AudioRoutingMode.USER_ROUTES && rt.userAudioGranted

        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        // Header + Mute button
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleStack.addView(TextView(context).apply {
            text = "Audio & Output"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
        })
        titleStack.addView(TextView(context).apply {
            text = if (mode == AudioRoutingMode.USER_ROUTES) {
                "User Routes Audio"
            } else {
                "Wireless Projection Routes Audio"
            }
            textSize = 11f
            setTextColor(
                if (badge == AudioBadgeState.GREEN_ACTIVE) Color.parseColor("#22C55E")
                else Color.parseColor("#FF5C6C")
            )
        })
        header.addView(titleStack)
        header.addView(makeChipBtn(context, theme, if (rt.isMuted) "Unmute" else "Mute", accent = rt.isMuted) {
            hardware.toggleMute()
            dismiss()
            showVolumePopover(context, anchorRoot, anchorView, store, hardware, onOpenAudioWizard)
        })
        box.addView(header)

        // Volume Slider
        val slider = EntropicSlider(
            context = context,
            theme = theme,
            label = "Media Volume",
            minVal = 0,
            maxVal = 100,
            initialVal = rt.volumePct,
            unit = "%",
            onValueChanged = { v -> hardware.setVolumePct(v) }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(10) }
        }
        box.addView(slider)

        // Output Sinks: TV | BT | PC
        box.addView(TextView(context).apply {
            text = if (canRoute) "OUTPUT ROUTE" else "OUTPUT ROUTE (LOCKED)"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textMuted))
            setPadding(0, context.dp(10), 0, context.dp(6))
        })

        val sinkRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val sinks = listOf(AudioSink.TV to "TV", AudioSink.BT to "BT", AudioSink.PC to "PC")
        sinks.forEachIndexed { idx, (sink, label) ->
            val selected = rt.activeAudioSink == sink
            val btn = makeChipBtn(context, theme, label, accent = selected) {
                if (canRoute) {
                    hardware.selectAudioSink(sink)
                    dismiss()
                } else {
                    dismiss()
                    onOpenAudioWizard()
                }
            }.apply {
                gravity = Gravity.CENTER
                alpha = if (canRoute || selected) 1f else 0.55f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.dp(8)
                }
            }
            sinkRow.addView(btn)
        }
        box.addView(sinkRow)

        // Utility Footer
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(12) }
        }
        footer.addView(makeChipBtn(context, theme, "Reset Route", accent = false) {
            hardware.resetAudioRoute()
            dismiss()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        footer.addView(makeChipBtn(context, theme, "Audio Setup", accent = !canRoute) {
            dismiss()
            onOpenAudioWizard()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(8)
            }
        })
        box.addView(footer)

        showAnchored(context, anchorRoot, anchorView, theme, widthDp = 300, content = box)
    }

    fun showEntropicLinuxPopover(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        store: EntropicStore,
        hardware: HardwareBridge
    ) {
        val theme = store.theme
        val rt = store.runtime
        val sf = store.layout.scales.scaleFactor
        val accentCol = safeColor(theme.accent)
        val greenCol = Color.parseColor("#22C55E")
        val amberCol = Color.parseColor("#F59E0B")
        val dangerCol = Color.parseColor("#FF5C6C")
        val mutedCol = safeColor(theme.textMuted)
        val distros = rt.entropicDistros

        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "EntropicLinux Systems"
            textSize = context.ssp(13.5f, sf)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
        })
        titleCol.addView(TextView(context).apply {
            val ver = if (rt.entropicLinuxVersion.isNotBlank()) "v${rt.entropicLinuxVersion}" else "Connected"
            val livePart = if (rt.runningDistroCount > 0) " · ${rt.runningDistroCount} Live" else ""
            text = "$ver · ${distros.size} deployed$livePart"
            textSize = context.ssp(10.5f, sf)
            setTextColor(if (rt.runningDistroCount > 0) greenCol else mutedCol)
        })
        header.addView(titleCol)
        header.addView(TextView(context).apply {
            text = "Sync"
            textSize = context.ssp(10.5f, sf)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(mutedCol)
            setPadding(context.sdp(8, sf), context.sdp(4, sf), context.sdp(8, sf), context.sdp(4, sf))
            val idle = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = context.sdpF(6f, sf) }
            val hover = GradientDrawable().apply { setColor(withAlpha(accentCol, 28)); cornerRadius = context.sdpF(6f, sf) }
            background = idle
            isClickable = true
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hover
                    MotionEvent.ACTION_HOVER_EXIT -> background = idle
                }
                false
            }
            setOnClickListener {
                hardware.refreshCatalogAndLinuxAsync()
                Toast.makeText(context, "Syncing EntropicLinux…", Toast.LENGTH_SHORT).show()
                dismiss()
            }
        })
        box.addView(header)

        if (distros.isEmpty()) {
            box.addView(TextView(context).apply {
                text = "No deployed Linux distributions detected yet."
                textSize = context.ssp(11.5f, sf)
                setTextColor(mutedCol)
                setPadding(0, context.sdp(10, sf), 0, context.sdp(8, sf))
            })
        } else {
            val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            distros.forEach { d ->
                val isPaused = d.sessionPhase.equals("PAUSED", ignoreCase = true) ||
                    d.sessionPhase.equals("SUSPENDED", ignoreCase = true)
                val statusLabel = when {
                    d.isRunning -> "LIVE"
                    isPaused -> "PAUSED"
                    d.isDeployed -> "STOPPED"
                    else -> ""
                }
                val statusColor = when {
                    d.isRunning -> greenCol
                    isPaused -> amberCol
                    else -> mutedCol
                }

                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(context.sdp(9, sf), context.sdp(7, sf), context.sdp(9, sf), context.sdp(7, sf))
                    val idleBg = GradientDrawable().apply {
                        setColor(withAlpha(safeColor(theme.canvasBg), 130))
                        cornerRadius = context.sdpF(9f, sf)
                        setStroke(1, if (d.isRunning) withAlpha(greenCol, 150) else withAlpha(safeColor(theme.border), 120))
                    }
                    val hoverBg = GradientDrawable().apply {
                        setColor(withAlpha(accentCol, 26))
                        cornerRadius = context.sdpF(9f, sf)
                        setStroke(1, withAlpha(accentCol, 150))
                    }
                    background = idleBg
                    setOnHoverListener { _, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                            MotionEvent.ACTION_HOVER_EXIT -> background = idleBg
                        }
                        false
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = context.sdp(6, sf) }
                    setOnClickListener {
                        dismiss()
                        EntropicLinuxBridge.launchDistro(context, d.id)
                    }
                }

                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(ImageView(context).apply {
                    setImageDrawable(EntropicLinuxBridge.loadDistroIcon(context, d))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(context.sdp(26, sf), context.sdp(26, sf)).apply {
                        marginEnd = context.sdp(9, sf)
                    }
                })

                val infoCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val nameRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                nameRow.addView(TextView(context).apply {
                    text = d.effectiveLabel
                    textSize = context.ssp(12f, sf)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(safeColor(theme.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (statusLabel.isNotBlank()) {
                    nameRow.addView(TextView(context).apply {
                        text = statusLabel
                        textSize = context.ssp(8.5f, sf)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(statusColor)
                        setPadding(context.sdp(5, sf), context.sdp(1, sf), context.sdp(5, sf), context.sdp(1, sf))
                        background = GradientDrawable().apply {
                            setColor(withAlpha(statusColor, 28))
                            cornerRadius = context.sdpF(4f, sf)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = context.sdp(6, sf) }
                    })
                }
                infoCol.addView(nameRow)

                val subParts = buildList {
                    if (d.guiTier.isNotBlank()) add(d.guiTier.uppercase(Locale.getDefault()))
                    if (d.gpuBackend.isNotBlank()) add(d.gpuBackend)
                    if (d.deFlavor.isNotBlank()) add(d.deFlavor.uppercase(Locale.getDefault()))
                    if (d.adapterScore >= 0) add("score ${d.adapterScore}%")
                    if ((d.isRunning || isPaused) && d.rssMb > 0) add("${d.rssMb} MB")
                    if ((d.isRunning || isPaused) && d.pidCount > 0) add("${d.pidCount} PIDs")
                }
                infoCol.addView(TextView(context).apply {
                    text = if (subParts.isNotEmpty()) subParts.joinToString(" · ") else d.id
                    textSize = context.ssp(9.5f, sf)
                    setTextColor(mutedCol)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                topRow.addView(infoCol)
                card.addView(topRow)

                // Compact inline actions row (Launch/Resume, Safe 2D, Suspend/Stop when live, Pin)
                val actionsRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = context.sdp(5, sf) }
                }

                fun inlineAction(label: String, tint: Int, onTap: () -> Unit): TextView = TextView(context).apply {
                    text = label
                    textSize = context.ssp(10f, sf)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(tint)
                    isClickable = true
                    setPadding(context.sdp(7, sf), context.sdp(3, sf), context.sdp(7, sf), context.sdp(3, sf))
                    val idle = GradientDrawable().apply {
                        setColor(withAlpha(tint, 20))
                        cornerRadius = context.sdpF(5f, sf)
                    }
                    val hover = GradientDrawable().apply {
                        setColor(withAlpha(tint, 44))
                        cornerRadius = context.sdpF(5f, sf)
                    }
                    background = idle
                    setOnHoverListener { _, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_HOVER_ENTER -> background = hover
                            MotionEvent.ACTION_HOVER_EXIT -> background = idle
                        }
                        false
                    }
                    setOnClickListener { onTap() }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = context.sdp(5, sf) }
                }

                actionsRow.addView(inlineAction(if (d.isRunning) "Open" else if (isPaused) "Resume" else "Launch", accentCol) {
                    dismiss()
                    EntropicLinuxBridge.launchDistro(context, d.id)
                })
                actionsRow.addView(inlineAction("Safe 2D", mutedCol) {
                    dismiss()
                    EntropicLinuxBridge.launchDistro(context, d.id, safe2d = true)
                })
                if (d.isRunning) {
                    actionsRow.addView(inlineAction("Suspend", amberCol) {
                        dismiss()
                        EntropicLinuxBridge.sendDistroAction(context, d.id, EntropicLinuxBridge.UI_ACTION_SUSPEND)
                    })
                }
                if (d.isRunning || isPaused) {
                    actionsRow.addView(inlineAction("Stop", dangerCol) {
                        dismiss()
                        EntropicLinuxBridge.sendDistroAction(context, d.id, EntropicLinuxBridge.UI_ACTION_STOP)
                    })
                }
                actionsRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                val pinned = store.layout.dockPackages.contains(d.launchKey) ||
                    (d.launchComponent.isNotBlank() && store.layout.dockPackages.contains("${EntropicLinuxBridge.PACKAGE_NAME}/${d.launchComponent}"))
                actionsRow.addView(inlineAction(if (pinned) "Pinned" else "Pin", if (pinned) accentCol else mutedCol) {
                    val added = store.toggleDockPin(d.launchKey)
                    Toast.makeText(
                        context,
                        if (added) "${d.effectiveLabel} pinned to Dock" else "${d.effectiveLabel} unpinned",
                        Toast.LENGTH_SHORT
                    ).show()
                    dismiss()
                }.apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = 0 })

                card.addView(actionsRow)
                listCol.addView(card)
            }

            // Wrap content naturally (zero dead void); only cap height when many distros exist
            val maxSafeH = (context.resources.displayMetrics.heightPixels * 0.56f).toInt().coerceAtMost(context.dp(340))
            if (distros.size > 3) {
                val scroller = ScrollView(context).apply {
                    addView(listCol)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, maxSafeH
                    ).apply { topMargin = context.sdp(4, sf) }
                }
                box.addView(scroller)
            } else {
                box.addView(listCol, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.sdp(2, sf) })
            }
        }

        // Quiet hairline footer link instead of loud full-width cyan banner
        box.addView(View(context).apply {
            setBackgroundColor(withAlpha(safeColor(theme.border), 110))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = context.sdp(8, sf)
                bottomMargin = context.sdp(4, sf)
            }
        })
        box.addView(TextView(context).apply {
            text = "Open EntropicLinux Console ↗"
            textSize = context.ssp(11f, sf)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(withAlpha(accentCol, 220))
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(context.sdp(8, sf), context.sdp(5, sf), context.sdp(8, sf), context.sdp(4, sf))
            val idle = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = context.sdpF(6f, sf) }
            val hover = GradientDrawable().apply { setColor(withAlpha(accentCol, 28)); cornerRadius = context.sdpF(6f, sf) }
            background = idle
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hover
                    MotionEvent.ACTION_HOVER_EXIT -> background = idle
                }
                false
            }
            setOnClickListener {
                dismiss()
                EntropicLinuxBridge.openConsole(context)
            }
        })

        showAnchored(context, anchorRoot, anchorView, theme, widthDp = 350, content = box)
    }

    fun showPowerPopover(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        store: EntropicStore,
        hardware: HardwareBridge
    ) {
        val theme = store.theme
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        box.addView(TextView(context).apply {
            text = "Power"
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
            setPadding(context.dp(4), 0, 0, context.dp(8))
        })

        fun onNeedA11y() {
            DesktopDialogs.showAccessibilityPrompt(context, theme, hardware)
        }

        // Strict order: Sleep, Restart, Shutdown
        val items = listOf(
            Triple("Sleep", false) {
                hardware.executePower(PowerAction.SLEEP, ::onNeedA11y)
            },
            Triple("Restart", false) {
                DesktopDialogs.showConfirmModal(
                    context, theme, "Restart Device",
                    "Open the power menu to restart this device?",
                    confirmLabel = "Restart"
                ) {
                    hardware.executePower(PowerAction.RESTART, ::onNeedA11y)
                }
            },
            Triple("Shutdown", true) {
                DesktopDialogs.showConfirmModal(
                    context, theme, "Shutdown Device",
                    "Open the power menu to shut down this device?",
                    confirmLabel = "Shutdown",
                    destructive = true
                ) {
                    hardware.executePower(PowerAction.SHUTDOWN, ::onNeedA11y)
                }
            }
        )

        items.forEachIndexed { idx, (label, danger, action) ->
            val btn = makePopoverRow(context, theme, label, destructive = danger) {
                dismiss()
                action()
            }
            box.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (idx > 0) topMargin = context.dp(4) })
        }

        if (!EntropicAccessibilityService.isConnected()) {
            box.addView(TextView(context).apply {
                text = "Enable EntropicUI Accessibility once for direct Sleep & Power Menu."
                textSize = 11f
                setTextColor(safeColor(theme.textMuted))
                setPadding(context.dp(4), context.dp(8), context.dp(4), 0)
            })
        }

        showAnchored(context, anchorRoot, anchorView, theme, widthDp = 220, content = box)
    }

    fun showBluetoothPopover(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        store: EntropicStore,
        hardware: HardwareBridge
    ) {
        hardware.refreshAll()
        val theme = store.theme
        val rt = store.runtime
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        box.addView(TextView(context).apply {
            text = if (rt.bluetoothEnabled) "Bluetooth & Peripherals" else "Bluetooth Off"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
        })

        val hidLine = buildString {
            append(if (rt.hasMouse) "Mouse: Connected" else "Mouse: None")
            append("  •  ")
            append(if (rt.hasKeyboard) "Keyboard: Connected" else "Keyboard: None")
        }
        box.addView(TextView(context).apply {
            text = hidLine
            textSize = 11.5f
            setTextColor(safeColor(theme.accent))
            setPadding(0, context.dp(4), 0, context.dp(10))
        })

        val paired = hardware.getPairedBluetoothDevices()
        val activeList = rt.connectedBtDevices

        if (activeList.isNotEmpty()) {
            box.addView(TextView(context).apply {
                text = "ACTIVE"
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(safeColor(theme.textMuted))
                setPadding(0, 0, 0, context.dp(4))
            })
            activeList.take(5).forEach { name ->
                box.addView(TextView(context).apply {
                    text = "●  $name"
                    textSize = 12.5f
                    setTextColor(Color.parseColor("#22C55E"))
                    setPadding(context.dp(4), context.dp(3), 0, context.dp(3))
                })
            }
        }

        val otherPaired = paired.filter { !it.connected }
        if (otherPaired.isNotEmpty()) {
            box.addView(TextView(context).apply {
                text = "PAIRED"
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(safeColor(theme.textMuted))
                setPadding(0, context.dp(8), 0, context.dp(4))
            })
            otherPaired.take(5).forEach { dev ->
                box.addView(TextView(context).apply {
                    text = "○  ${dev.name}"
                    textSize = 12f
                    setTextColor(safeColor(theme.textMuted))
                    setPadding(context.dp(4), context.dp(2), 0, context.dp(2))
                })
            }
        }

        if (activeList.isEmpty() && otherPaired.isEmpty()) {
            box.addView(TextView(context).apply {
                text = "Open Bluetooth Settings to pair or connect devices."
                textSize = 12f
                setTextColor(safeColor(theme.textMuted))
                setPadding(0, context.dp(2), 0, context.dp(6))
            })
        }

        box.addView(makeChipBtn(context, theme, "Pair / Manage Devices", accent = true) {
            dismiss()
            hardware.openBluetoothSettings()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(10) }
        })

        showAnchored(context, anchorRoot, anchorView, theme, widthDp = 280, content = box)
    }

    fun showClockPopover(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        store: EntropicStore
    ) {
        val theme = store.theme
        val now = Date()
        val timeFmt = if (store.layout.use24HourClock) "HH:mm" else "h:mm a"
        val dateFmt = "EEEE, d MMMM yyyy"

        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(context).apply {
            text = SimpleDateFormat(timeFmt, Locale.getDefault()).format(now)
            textSize = 28f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(safeColor(theme.textPrimary))
        })
        box.addView(TextView(context).apply {
            text = SimpleDateFormat(dateFmt, Locale.getDefault()).format(now)
            textSize = 13f
            setTextColor(safeColor(theme.accent))
            setPadding(0, context.dp(2), 0, context.dp(10))
        })

        box.addView(EntropicSwitch(context, theme, "24-Hour Clock", store.layout.use24HourClock) { checked ->
            store.updateLayout { it.copy(use24HourClock = checked) }
        })
        box.addView(EntropicSwitch(context, theme, "Show Date in Tray", store.layout.showDateInClock) { checked ->
            store.updateLayout { it.copy(showDateInClock = checked) }
        })

        box.addView(makeChipBtn(context, theme, "Date & Time Settings", accent = false) {
            dismiss()
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_DATE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(8) }
        })

        showAnchored(context, anchorRoot, anchorView, theme, widthDp = 260, content = box)
    }

    fun showSessionPopover(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        store: EntropicStore,
        hardware: HardwareBridge,
        onOpenAllApps: () -> Unit,
        onOpenAudioWizard: () -> Unit
    ) {
        val theme = store.theme
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val rows = listOf(
            "Recents" to {
                hardware.openRecents { DesktopDialogs.showAccessibilityPrompt(context, theme, hardware) }
            },
            (if (store.runtime.touchEditMode) "Done Editing Layout" else "Edit Layout") to {
                store.updateRuntime { it.copy(touchEditMode = !it.touchEditMode) }
            },
            "Audio Setup" to { onOpenAudioWizard() },
            "Default Home" to { hardware.openHomeSettings() },
            "Reload Apps & Sync" to {
                hardware.refreshCatalogAndLinuxAsync()
                Toast.makeText(context, "Refreshing apps & telemetry…", Toast.LENGTH_SHORT).show()
            }
        )

        rows.forEachIndexed { idx, (label, action) ->
            box.addView(makePopoverRow(context, theme, label) {
                dismiss()
                action()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (idx > 0) topMargin = context.dp(1) })
        }

        showAnchored(context, anchorRoot, anchorView, theme, widthDp = 210, content = box)
    }

    private fun makePopoverRow(
        context: Context,
        theme: ThemeState,
        label: String,
        destructive: Boolean = false,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val danger = Color.parseColor("#FF5C6C")
        val accent = safeColor(theme.accent)
        minimumHeight = context.dp(30)
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(if (destructive) danger else safeColor(theme.textPrimary))
        setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
        val idleBg = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = context.dpF(7f)
        }
        val hoverBg = GradientDrawable().apply {
            setColor(withAlpha(if (destructive) danger else accent, 32))
            cornerRadius = context.dpF(7f)
        }
        background = idleBg
        setOnHoverListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                MotionEvent.ACTION_HOVER_EXIT -> background = idleBg
            }
            false
        }
        setOnClickListener { onClick() }
    }
}

// ============================================================================
// 5-STEP GUIDED SHIZUKU AUDIO SETUP WIZARD
// ============================================================================

object AudioSetupWizardModal {
    fun show(
        context: Context,
        store: EntropicStore,
        hardware: HardwareBridge,
        isFirstLaunch: Boolean = false,
        onDone: () -> Unit = {}
    ) {
        val dialog = Dialog(context, R.style.Theme_Entropic_Modal)
        val theme = store.theme

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(18)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(withAlpha(safeColor(theme.surfaceBg), 250))
                cornerRadius = context.dpF(18f)
                setStroke(context.dp(1), safeColor(theme.border))
            }
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = if (isFirstLaunch) "EntropicUI Setup — Audio Routing" else "Audio Routing Setup"
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(GlyphButtonView(
            context, theme,
            GlyphDrawable(TrayGlyph.CLOSE, safeColor(theme.textPrimary), safeColor(theme.accent)),
            iconSizeDp = 16, padDp = 6
        ).apply {
            setOnClickListener {
                dialog.dismiss()
                onDone()
            }
        })
        root.addView(header)

        val scrollContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scrollView = ScrollView(context).apply {
            addView(scrollContent)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(12)
            }
        }
        root.addView(scrollView)

        fun renderBody() {
            hardware.refreshPrivileges()
            scrollContent.removeAllViews()
            val mode = store.layout.audioMode
            val rt = store.runtime

            // Mode Selection Cards (exact parallel copy)
            val modeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }

            fun makeModeCard(
                title: String,
                subtitle: String,
                selected: Boolean,
                dotColor: Int,
                onPick: () -> Unit
            ): LinearLayout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                background = GradientDrawable().apply {
                    setColor(
                        if (selected) withAlpha(safeColor(theme.accent), 30)
                        else withAlpha(safeColor(theme.canvasBg), 185)
                    )
                    cornerRadius = context.dpF(12f)
                    setStroke(
                        context.dp(if (selected) 2 else 1),
                        if (selected) safeColor(theme.accent) else safeColor(theme.border)
                    )
                }
                addView(TextView(context).apply {
                    text = "●  $title"
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(if (selected) safeColor(theme.textPrimary) else safeColor(theme.textMuted))
                })
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = 11.5f
                    setTextColor(safeColor(theme.textMuted))
                    setPadding(0, context.dp(4), 0, 0)
                })
                addView(TextView(context).apply {
                    text = if (dotColor == Color.parseColor("#22C55E")) "Tray badge: Green Dot" else "Tray badge: Red Denied"
                    textSize = 10.5f
                    setTextColor(dotColor)
                    setPadding(0, context.dp(6), 0, 0)
                })
                setOnClickListener { onPick() }
            }

            val wpCard = makeModeCard(
                title = "Wireless Projection Routes Audio",
                subtitle = "MagicOS manages audio natively. Speaker icon controls volume and stays locked on TV.",
                selected = mode == AudioRoutingMode.WIRELESS_PROJECTION,
                dotColor = Color.parseColor("#FF3B4E")
            ) {
                store.updateLayout { it.copy(audioMode = AudioRoutingMode.WIRELESS_PROJECTION) }
                renderBody()
            }

            val userCard = makeModeCard(
                title = "User Routes Audio",
                subtitle = "Unlocks TV, BT, and PC output switching via one-time Shizuku grant with TV fail-safe.",
                selected = mode == AudioRoutingMode.USER_ROUTES,
                dotColor = Color.parseColor("#22C55E")
            ) {
                store.updateLayout { it.copy(audioMode = AudioRoutingMode.USER_ROUTES) }
                renderBody()
            }

            modeRow.addView(wpCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            modeRow.addView(userCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(10)
            })
            scrollContent.addView(modeRow)

            if (mode == AudioRoutingMode.USER_ROUTES) {
                // 5-Step Guided Walkthrough
                val shizukuInstalled = hardware.findInstalledShizukuPackage() != null
                val shizukuAlive = rt.shizukuRunning
                val granted = rt.userAudioGranted

                fun addStepCard(
                    stepLabel: String,
                    detail: String,
                    statusText: String,
                    statusGood: Boolean,
                    extraView: View? = null,
                    buttons: List<Pair<String, () -> Unit>>
                ) {
                    val card = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
                        background = GradientDrawable().apply {
                            setColor(withAlpha(safeColor(theme.canvasBg), 175))
                            cornerRadius = context.dpF(12f)
                            setStroke(context.dp(1), safeColor(theme.border))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = context.dp(10) }
                    }
                    val topRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topRow.addView(TextView(context).apply {
                        text = stepLabel
                        textSize = 13.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(safeColor(theme.textPrimary))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    topRow.addView(TextView(context).apply {
                        text = statusText
                        textSize = 11f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(if (statusGood) Color.parseColor("#22C55E") else safeColor(theme.accentSecondary))
                    })
                    card.addView(topRow)

                    card.addView(TextView(context).apply {
                        text = detail
                        textSize = 12f
                        setTextColor(safeColor(theme.textMuted))
                        setPadding(0, context.dp(4), 0, context.dp(8))
                    })

                    if (extraView != null) card.addView(extraView)

                    if (buttons.isNotEmpty()) {
                        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                        buttons.forEachIndexed { idx, (label, click) ->
                            btnRow.addView(makeChipBtn(context, theme, label, accent = idx == 0) { click() },
                                LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { if (idx > 0) marginStart = context.dp(8) })
                        }
                        card.addView(btnRow)
                    }
                    scrollContent.addView(card)
                }

                addStepCard(
                    stepLabel = "1. Shizuku",
                    detail = "Confirm Shizuku (v13.6+ recommended for Android 16) is installed.",
                    statusText = if (shizukuInstalled) "Installed" else "Not Detected",
                    statusGood = shizukuInstalled,
                    buttons = listOf(
                        "Open Shizuku" to {
                            if (!hardware.openShizukuApp()) {
                                Toast.makeText(context, "Shizuku not found on this device", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                )

                addStepCard(
                    stepLabel = "2. Wireless Debug & Pairing Code",
                    detail = "Enable Wireless Debugging and pair Shizuku with the 6-digit pairing code if not already paired.",
                    statusText = "System Settings",
                    statusGood = shizukuAlive,
                    buttons = listOf(
                        "Open Developer Settings" to { hardware.openDeveloperSettings() }
                    )
                )

                addStepCard(
                    stepLabel = "3. Start Service",
                    detail = "Open Shizuku and tap Start so the uid 2000 shell service is active.",
                    statusText = if (shizukuAlive) "Service Active" else "Stopped",
                    statusGood = shizukuAlive,
                    buttons = listOf(
                        "Open Shizuku" to { hardware.openShizukuApp() },
                        "Recheck" to { renderBody() }
                    )
                )

                // Step 4: Tap-to-copy code block
                val cmdText = hardware.grantCommandText()
                val codeBlock = TextView(context).apply {
                    text = cmdText
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setTextColor(safeColor(theme.accent))
                    setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#070B10"))
                        cornerRadius = context.dpF(8f)
                        setStroke(context.dp(1), safeColor(theme.accent))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(8) }
                    setOnClickListener {
                        hardware.copyGrantCommandToClipboard()
                        text = "$cmdText   [COPIED]"
                        Toast.makeText(context, "Grant command copied", Toast.LENGTH_SHORT).show()
                    }
                }

                addStepCard(
                    stepLabel = "4. Copy & Run in Shizuku Shell",
                    detail = "Tap the command block below to copy it, then paste and run once in Shizuku Shell / aShell / Termux.",
                    statusText = "Tap Block to Copy",
                    statusGood = granted,
                    extraView = codeBlock,
                    buttons = listOf(
                        "Copy Command" to {
                            hardware.copyGrantCommandToClipboard()
                            codeBlock.text = "$cmdText   [COPIED]"
                            Toast.makeText(context, "Grant command copied", Toast.LENGTH_SHORT).show()
                        },
                        "Open Shizuku Shell" to {
                            if (!hardware.openShellAppOrShizuku()) {
                                Toast.makeText(context, "Open your Shizuku shell app and paste", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                )

                addStepCard(
                    stepLabel = "5. Verify",
                    detail = "Confirm MEDIA_ROUTING_CONTROL is active. Grant persists across reboots.",
                    statusText = if (granted) "Verified — Green Dot Active" else "Pending Grant",
                    statusGood = granted,
                    buttons = listOf(
                        "Verify Grant" to {
                            hardware.refreshPrivileges()
                            renderBody()
                            val msg = if (store.runtime.userAudioGranted) {
                                "Verified — TV / BT / PC routing unlocked"
                            } else {
                                "Grant not active yet — run Step 4 in Shizuku Shell"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    )
                )
            } else {
                scrollContent.addView(TextView(context).apply {
                    text = "Wireless Projection maintains audio on TV natively. You can switch to User Routes Audio anytime from Settings or the speaker dropdown."
                    textSize = 12.5f
                    setTextColor(safeColor(theme.textMuted))
                    setPadding(context.dp(4), context.dp(14), context.dp(4), context.dp(6))
                })
            }
        }

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(12) }
        }
        footer.addView(makeChipBtn(context, theme, "Done", accent = true) {
            store.updateLayout(recordUndo = false) { it.copy(firstLaunchDone = true) }
            hardware.refreshPrivileges()
            hardware.refreshAudioState()
            dialog.dismiss()
            onDone()
        })
        root.addView(footer)

        renderBody()
        dialog.setContentView(root)
        val dm = context.resources.displayMetrics
        dialog.window?.setLayout((dm.widthPixels * 0.80f).toInt(), (dm.heightPixels * 0.86f).toInt())
        dialog.show()
    }
}

// ============================================================================
// THEMED DESKTOP MODALS (APP PICKERS, PROMPTS, JSON IMPORT/EXPORT, CONFIRMS)
// ============================================================================

object DesktopDialogs {

    fun showSingleAppPicker(
        context: Context,
        theme: ThemeState,
        title: String,
        onSelected: (InstalledApp) -> Unit
    ) {
        val dialog = Dialog(context, R.style.Theme_Entropic_Modal)
        val apps = AppCatalog.loadLaunchableApps(context)

        val root = makeModalShell(context, theme, title) { dialog.dismiss() }
        val searchBox = makeModalInput(context, theme, "Filter apps...")
        root.addView(searchBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(10) })

        val listLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            addView(listLayout)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(10)
            }
        }
        root.addView(scroll)

        fun render(query: String) {
            listLayout.removeAllViews()
            val q = query.trim().lowercase(Locale.getDefault())
            val filtered = if (q.isEmpty()) apps else apps.filter {
                it.label.lowercase(Locale.getDefault()).contains(q) ||
                    it.packageName.lowercase(Locale.getDefault()).contains(q) ||
                    it.distroId.lowercase(Locale.getDefault()).contains(q) ||
                    it.badgeText.lowercase(Locale.getDefault()).contains(q)
            }
            filtered.forEach { app ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                    val idle = GradientDrawable().apply {
                        setColor(Color.TRANSPARENT)
                        cornerRadius = context.dpF(10f)
                    }
                    val hover = GradientDrawable().apply {
                        setColor(withAlpha(safeColor(theme.accent), 36))
                        cornerRadius = context.dpF(10f)
                    }
                    background = idle
                    setOnHoverListener { _, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_HOVER_ENTER -> background = hover
                            MotionEvent.ACTION_HOVER_EXIT -> background = idle
                        }
                        false
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        onSelected(app)
                    }
                }
                val iv = ImageView(context).apply {
                    setImageDrawable(app.icon)
                    layoutParams = LinearLayout.LayoutParams(context.dp(32), context.dp(32)).apply {
                        marginEnd = context.dp(12)
                    }
                }
                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(context).apply {
                    text = app.label
                    textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(safeColor(theme.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                col.addView(TextView(context).apply {
                    text = if (app.isEntropicDistro) "EntropicLinux • ${app.distroId}" else app.packageName
                    textSize = 10.5f
                    setTextColor(safeColor(theme.textMuted))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(iv)
                row.addView(col)
                if (app.badgeText.isNotBlank()) {
                    val bCol = if (app.isRunning) Color.parseColor("#22C55E") else safeColor(theme.accent)
                    row.addView(TextView(context).apply {
                        text = app.badgeText
                        textSize = 10f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(bCol)
                        setPadding(context.dp(7), context.dp(2), context.dp(7), context.dp(2))
                        background = GradientDrawable().apply {
                            setColor(withAlpha(bCol, 34))
                            cornerRadius = context.dpF(6f)
                        }
                    })
                }
                listLayout.addView(row)
            }
        }

        render("")
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        dialog.setContentView(root)
        val dm = context.resources.displayMetrics
        dialog.window?.setLayout((dm.widthPixels * 0.62f).toInt(), (dm.heightPixels * 0.80f).toInt())
        dialog.show()
    }

    fun showDockMultiPicker(
        context: Context,
        theme: ThemeState,
        currentPackages: List<String>,
        onApply: (List<String>) -> Unit
    ) {
        val dialog = Dialog(context, R.style.Theme_Entropic_Modal)
        val apps = AppCatalog.loadLaunchableApps(context)
        val selected = currentPackages.toMutableList()

        val root = makeModalShell(context, theme, "Dock Apps") { dialog.dismiss() }
        val searchBox = makeModalInput(context, theme, "Filter apps...")
        root.addView(searchBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(10) })

        val listLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            addView(listLayout)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(10)
            }
        }
        root.addView(scroll)

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(12) }
        }
        footer.addView(makeChipBtn(context, theme, "Cancel", accent = false) { dialog.dismiss() })
        footer.addView(makeChipBtn(context, theme, "Apply", accent = true) {
            dialog.dismiss()
            onApply(selected.toList())
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        })
        root.addView(footer)

        fun render(query: String) {
            listLayout.removeAllViews()
            val q = query.trim().lowercase(Locale.getDefault())
            val filtered = if (q.isEmpty()) apps else apps.filter {
                it.label.lowercase(Locale.getDefault()).contains(q) ||
                    it.packageName.lowercase(Locale.getDefault()).contains(q) ||
                    it.distroId.lowercase(Locale.getDefault()).contains(q)
            }
            filtered.forEach { app ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(4), context.dp(2), context.dp(4), context.dp(2))
                }
                val iv = ImageView(context).apply {
                    setImageDrawable(app.icon)
                    layoutParams = LinearLayout.LayoutParams(context.dp(28), context.dp(28)).apply {
                        marginEnd = context.dp(8)
                    }
                }
                val displayLbl = if (app.badgeText.isNotBlank()) "${app.label} [${app.badgeText}]" else app.label
                val isChecked = selected.contains(app.launchKey) ||
                    (!app.isEntropicDistro && selected.contains(app.packageName))
                val sw = EntropicSwitch(
                    context = context,
                    theme = theme,
                    label = displayLbl,
                    initialChecked = isChecked
                ) { checked ->
                    if (checked) {
                        if (!selected.contains(app.launchKey)) selected.add(app.launchKey)
                    } else {
                        selected.remove(app.launchKey)
                        if (!app.isEntropicDistro) selected.remove(app.packageName)
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                row.addView(iv)
                row.addView(sw)
                listLayout.addView(row)
            }
        }

        render("")
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        dialog.setContentView(root)
        val dm = context.resources.displayMetrics
        dialog.window?.setLayout((dm.widthPixels * 0.64f).toInt(), (dm.heightPixels * 0.82f).toInt())
        dialog.show()
    }

    fun showTextPrompt(
        context: Context,
        theme: ThemeState,
        title: String,
        initial: String,
        hint: String,
        onConfirm: (String) -> Unit
    ) {
        val dialog = Dialog(context, R.style.Theme_Entropic_Modal)
        val root = makeModalShell(context, theme, title) { dialog.dismiss() }
        val input = makeModalInput(context, theme, hint).apply {
            setText(initial)
            setSelection(initial.length)
        }
        root.addView(input, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(12) })

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(14) }
        }
        footer.addView(makeChipBtn(context, theme, "Cancel", accent = false) { dialog.dismiss() })
        footer.addView(makeChipBtn(context, theme, "Save", accent = true) {
            dialog.dismiss()
            onConfirm(input.text.toString().trim())
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        })
        root.addView(footer)

        dialog.setContentView(root)
        val dm = context.resources.displayMetrics
        dialog.window?.setLayout((dm.widthPixels * 0.50f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    fun showJsonEditorModal(
        context: Context,
        theme: ThemeState,
        title: String,
        initialJson: String,
        onApply: (String) -> Result<*>
    ) {
        val dialog = Dialog(context, R.style.Theme_Entropic_Modal)
        val root = makeModalShell(context, theme, title) { dialog.dismiss() }

        val editor = EditText(context).apply {
            setText(initialJson)
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.TOP or Gravity.START
            setTextColor(safeColor(theme.textPrimary))
            setHintTextColor(safeColor(theme.textMuted))
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            background = GradientDrawable().apply {
                setColor(withAlpha(safeColor(theme.canvasBg), 220))
                cornerRadius = context.dpF(10f)
                setStroke(context.dp(1), safeColor(theme.border))
            }
        }
        val scroll = ScrollView(context).apply {
            addView(editor, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(10)
            }
        }
        root.addView(scroll)

        val statusTv = TextView(context).apply {
            text = "Copy to export, or paste valid JSON and tap Apply."
            textSize = 11.5f
            setTextColor(safeColor(theme.textMuted))
            setPadding(0, context.dp(8), 0, 0)
        }
        root.addView(statusTv)

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(10) }
        }
        footer.addView(makeChipBtn(context, theme, "Copy JSON", accent = false) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(title, editor.text.toString()))
            statusTv.text = "Copied to clipboard."
            statusTv.setTextColor(Color.parseColor("#22C55E"))
        })
        footer.addView(makeChipBtn(context, theme, "Paste", accent = false) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            if (!clip.isNullOrBlank()) {
                editor.setText(clip)
                statusTv.text = "Pasted from clipboard — tap Apply to validate."
                statusTv.setTextColor(safeColor(theme.accent))
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        })
        footer.addView(makeChipBtn(context, theme, "Apply", accent = true) {
            onApply(editor.text.toString()).onSuccess {
                Toast.makeText(context, "$title applied", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }.onFailure { err ->
                statusTv.text = "Invalid JSON: ${err.message}"
                statusTv.setTextColor(Color.parseColor("#FF5C6C"))
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        })
        root.addView(footer)

        dialog.setContentView(root)
        val dm = context.resources.displayMetrics
        dialog.window?.setLayout((dm.widthPixels * 0.76f).toInt(), (dm.heightPixels * 0.84f).toInt())
        dialog.show()
    }

    fun showConfirmModal(
        context: Context,
        theme: ThemeState,
        title: String,
        message: String,
        confirmLabel: String = "Confirm",
        destructive: Boolean = false,
        onConfirm: () -> Unit
    ) {
        val dialog = Dialog(context, R.style.Theme_Entropic_Modal)
        val root = makeModalShell(context, theme, title) { dialog.dismiss() }

        root.addView(TextView(context).apply {
            text = message
            textSize = 13.5f
            setTextColor(safeColor(theme.textMuted))
            setPadding(0, context.dp(10), 0, context.dp(14))
        })

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        footer.addView(makeChipBtn(context, theme, "Cancel", accent = false) { dialog.dismiss() })
        val confirmBtn = makeChipBtn(context, theme, confirmLabel, accent = !destructive) {
            dialog.dismiss()
            onConfirm()
        }.apply {
            if (destructive) {
                val danger = Color.parseColor("#FF5C6C")
                setTextColor(danger)
                background = GradientDrawable().apply {
                    setColor(withAlpha(danger, 36))
                    cornerRadius = context.dpF(10f)
                    setStroke(context.dp(1), danger)
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        }
        footer.addView(confirmBtn)
        root.addView(footer)

        dialog.setContentView(root)
        val dm = context.resources.displayMetrics
        dialog.window?.setLayout((dm.widthPixels * 0.46f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    fun showAccessibilityPrompt(context: Context, theme: ThemeState, hardware: HardwareBridge) {
        showConfirmModal(
            context = context,
            theme = theme,
            title = "Enable Power & Session Bridge",
            message = "Turn on 'EntropicUI Power & Session' in Android Accessibility Settings to enable Sleep, Power Menu, and Recents. Screen content reading is strictly disabled.",
            confirmLabel = "Open Accessibility"
        ) {
            hardware.openAccessibilitySettings()
        }
    }

    private fun makeModalShell(
        context: Context,
        theme: ThemeState,
        title: String,
        onClose: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = context.dp(16)
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.surfaceBg), 248))
            cornerRadius = context.dpF(16f)
            setStroke(context.dp(1), safeColor(theme.border))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = title
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(GlyphButtonView(
            context, theme,
            GlyphDrawable(TrayGlyph.CLOSE, safeColor(theme.textPrimary), safeColor(theme.accent)),
            iconSizeDp = 15, padDp = 6
        ).apply { setOnClickListener { onClose() } })
        addView(header)
    }

    private fun makeModalInput(context: Context, theme: ThemeState, hintText: String): EditText =
        EditText(context).apply {
            hint = hintText
            textSize = 14f
            setSingleLine(true)
            setTextColor(safeColor(theme.textPrimary))
            setHintTextColor(safeColor(theme.textMuted))
            setPadding(context.dp(12), context.dp(9), context.dp(12), context.dp(9))
            background = GradientDrawable().apply {
                setColor(withAlpha(safeColor(theme.canvasBg), 210))
                cornerRadius = context.dpF(10f)
                setStroke(context.dp(1), safeColor(theme.border))
            }
        }
}

fun makeChipBtn(
    context: Context,
    theme: ThemeState,
    label: String,
    accent: Boolean,
    onClick: () -> Unit
): TextView = TextView(context).apply {
    text = label
    textSize = 12.5f
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val accentCol = safeColor(theme.accent)
    val idleFill = if (accent) withAlpha(accentCol, 42) else withAlpha(safeColor(theme.canvasBg), 185)
    val hoverFill = if (accent) withAlpha(accentCol, 72) else withAlpha(accentCol, 34)
    val idleStroke = if (accent) accentCol else safeColor(theme.border)

    setTextColor(if (accent) accentCol else safeColor(theme.textPrimary))
    setPadding(context.dp(12), context.dp(7), context.dp(12), context.dp(7))

    val idleBg = GradientDrawable().apply {
        setColor(idleFill)
        cornerRadius = context.dpF(10f)
        setStroke(context.dp(1), idleStroke)
    }
    val hoverBg = GradientDrawable().apply {
        setColor(hoverFill)
        cornerRadius = context.dpF(10f)
        setStroke(context.dp(1), accentCol)
    }
    background = idleBg
    setOnHoverListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
            MotionEvent.ACTION_HOVER_EXIT -> background = idleBg
        }
        false
    }
    setOnClickListener { onClick() }
}
