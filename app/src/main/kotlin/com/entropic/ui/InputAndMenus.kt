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
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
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

    private data class CatalogSnapshot(
        val apps: List<InstalledApp>,
        val byKey: ConcurrentHashMap<String, InstalledApp>
    )

    @Volatile
    private var snapshot: CatalogSnapshot? = null

    private val backgroundLoadInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val onLoadedCallbacks = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Notified whenever a background-initiated catalog load lands a fresh snapshot. */
    fun addOnCatalogLoadedListener(listener: () -> Unit) {
        onLoadedCallbacks.add(listener)
    }

    /** Pairs with addOnCatalogLoadedListener so owners (e.g. HardwareBridge.stop()) can detach. */
    fun removeOnCatalogLoadedListener(listener: () -> Unit) {
        onLoadedCallbacks.remove(listener)
    }

    /** True once a snapshot has landed (cold-start prewarm or first background reload). */
    fun hasSnapshot(): Boolean = snapshot != null

    private fun notifyCatalogLoaded() {
        onLoadedCallbacks.forEach { it() }
    }

    private fun refreshInBackground(appCtx: Context) {
        if (!backgroundLoadInFlight.compareAndSet(false, true)) return
        prewarmPool.execute {
            try {
                EntropicLinuxBridge.probeSnapshot(appCtx)
                loadLaunchableApps(appCtx, forceReload = true)
                notifyCatalogLoaded()
            } finally {
                backgroundLoadInFlight.set(false)
            }
        }
    }

    private val catalogGen = java.util.concurrent.atomic.AtomicInteger(0)

    fun invalidate() {
        catalogGen.incrementAndGet()
        snapshot = null
    }

    // Round-13 M-4: keys proven absent (PackageManager.NameNotFoundException on the
    // getApp miss path). Un-installed-but-still-pinned dock keys and dead recent keys
    // re-ran that live binder call on EVERY drawer render — including every search
    // keystroke — because only the success path was cached. Entries are definitive
    // (the OS reports the package gone) and are cleared on every catalog reload,
    // which is exactly when an install can resurrect a key.
    private val knownMissingKeys = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )

    /**
     * Kicks the full launchable-app enumeration on a background thread immediately at
     * cold start, so the first UI-thread `loadLaunchableApps(context)` (app drawer, app
     * pickers, search) hits a warm snapshot instead of enumerating every launchable
     * activity and decoding icons on the main thread.
     *
     * Mirrors the probe → load sequence of HardwareBridge.refreshCatalogAndLinuxAsync()
     * so the resulting snapshot is authoritative (distro provider merge included) no
     * matter which of the two concurrent cold-start loads lands last.
     */
    fun prewarm(context: Context) {
        if (snapshot != null || !backgroundLoadInFlight.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        prewarmPool.execute {
            try {
                if (snapshot == null) {
                    EntropicLinuxBridge.probeSnapshot(appCtx)
                    loadLaunchableApps(appCtx, forceReload = true)
                    notifyCatalogLoaded()
                }
            } finally {
                backgroundLoadInFlight.set(false)
            }
        }
    }

    private val prewarmPool = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "entropic-catalog-prewarm").apply { isDaemon = true }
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
            snapshot?.apps?.let { return it }
            // Snapshot miss on the main thread: never enumerate + icon-decode every
            // launchable activity inline. Kick the background reload and let catalog
            // listeners (appCatalogVersion bump) re-render callers with the fresh snapshot.
            if (Looper.myLooper() == Looper.getMainLooper()) {
                refreshInBackground(context.applicationContext)
                return emptyList()
            }
        }
        val loadGen = catalogGen.get()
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
                // Background caller (prewarm/refresh pools): may decode a cold custom
                // icon inline so the snapshot's InstalledApp.icon is accurate (M-2).
                val icon = EntropicLinuxBridge.loadDistroIcon(appCtx, distro, allowBlockingDecode = true)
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
                    // Register under the distro's OWN launch package (forward-compat
                    // `launch_package` column), not a hardcoded EntropicUI-side guess.
                    keyMap["${distro.launchPackage}/${distro.launchComponent}"] = item
                }
            }
        }

        result.sortWith(
            compareByDescending<InstalledApp> { it.isRunning }
                .thenBy { it.label.lowercase(Locale.getDefault()) }
        )

        if (loadGen == catalogGen.get()) {
            val nextSnapshot = CatalogSnapshot(result, ConcurrentHashMap(keyMap))
            snapshot = nextSnapshot
            // A fresh enumeration is the one point where a previously-absent key can have
            // come back (install/enable/alias change) — drop the definitive-miss marks.
            knownMissingKeys.clear()
        }
        return result
    }

    fun getApp(context: Context, key: String): InstalledApp? {
        if (key.isBlank()) return null
        val snap = snapshot
        snap?.byKey?.get(key)?.let { return it }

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
            ).also { snap?.byKey?.put(key, it) }
        }

        val pm = context.packageManager
        // Round-13 M-4: skip the binder round-trip for keys the OS already reported
        // absent (see knownMissingKeys) — they cannot resolve until the next reload.
        if (key in knownMissingKeys) return null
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
                }.getOrElse { err ->
                    // Round-14 L-11 twin: a definitively dead component marks itself so
                    // repeated renders of the same dead alias stop re-querying — EXCEPT
                    // when it maps to a deployed EntropicLinux distro (which falls back below).
                    if (err is PackageManager.NameNotFoundException && resolvedDistroId.isBlank()) {
                        knownMissingKeys.add(key)
                    }
                    null
                }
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
                    ).also { snap?.byKey?.put(key, it) }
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
            ).also { snap?.byKey?.put(key, it) }
        }.getOrElse { err ->
            // Round-13 M-4: NameNotFoundException is definitive (package gone) —
            // mark it so per-keystroke renders stop re-querying the binder. Transient
            // failures (dead binder objects etc.) stay uncached and simply retry.
            // Round-14 L-11: mark BOTH key forms (the queried key and its bare-package
            // form) so each form stops costing its own binder round-trip before learning
            // the same absence.
            if (err is PackageManager.NameNotFoundException) {
                knownMissingKeys.add(key)
                knownMissingKeys.add(key.substringBefore("/"))
            }
            null
        }
    }

    fun launch(context: Context, launchKey: String) {
        if (launchKey.isBlank()) return

        // 1. Direct EntropicLinux distro launch key
        if (EntropicLinuxBridge.isDistroLaunchKey(launchKey)) {
            recordRecent(context, launchKey)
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
                if (launched) {
                    recordRecent(context, launchKey)
                    return
                }

                // If an EntropicLinux alias was toggled off, still launch via trampoline seamlessly
                val distroId = EntropicLinuxBridge.resolveDistroIdForComponent(
                    context, cn.packageName, cn.className
                )
                if (!distroId.isNullOrBlank()) {
                    recordRecent(context, launchKey)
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
            runCatching { context.startActivity(launchIntent) }
                .onSuccess { recordRecent(context, launchKey) }
                .onFailure {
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
        if (appInfo != null) {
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
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                hasTouchPoint = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                hasTouchPoint = false
            }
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

/**
 * Round-8 L-2: every themed modal Dialog is registered here at creation so
 * MainActivity.onDestroy can dismiss windows that survive a non-config activity
 * destroy (WindowLeaked) — and, more importantly, run their dismiss listeners, which
 * own critical cleanup: the pickers detach process-global AppCatalog listeners, the
 * audio wizard detaches its store listener, and the Theme Studio performs its
 * live-preview revert + revert-marker clear.
 *
 * Pruning rides the decor view's detach notification, which fires on BOTH a normal
 * dismiss and the teardown window removal — so the registry never needs to chain the
 * dialog's single setOnDismissListener slot (each dialog owns it for its own cleanup).
 */
object ModalDialogRegistry {
    private val activeDialogs = java.util.concurrent.CopyOnWriteArrayList<Dialog>()

    fun register(dialog: Dialog) {
        activeDialogs.addIfAbsent(dialog)
        dialog.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                activeDialogs.remove(dialog)
            }
        })
    }

    /** Dismisses every live modal (dismiss listeners run). Safe on not-showing dialogs. */
    fun dismissAll() {
        activeDialogs.toList().forEach { dlg -> runCatching { dlg.dismiss() } }
        activeDialogs.clear()
    }

    /**
     * Round-11 IME discipline: hide the software keyboard from any live modal's
     * focused editor (the hardware-keyboard-attach sweep — see HardwareBridge).
     * No-op when no modal is showing or none holds focus.
     */
    fun hideSoftInputEverywhere(imm: InputMethodManager) {
        activeDialogs.toList().forEach { dlg ->
            runCatching {
                dlg.window?.currentFocus?.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
            }
        }
    }
}

/**
 * r11 L-10: focusable PopupWindows intercept key events in their own window, so
 * MainActivity.dispatchKeyEvent (the universal Esc sheet-closer) never ran while a
 * popover or context menu owned focus — Esc did nothing; only outside-touch or Back
 * dismissed. Wrapping the popup's content in a dispatchKeyEvent interceptor gives
 * both popup factories Esc-to-dismiss parity with the modal dialogs (round-10 L-2).
 */
private fun escDismissibleContainer(popup: PopupWindow, content: View): ViewGroup =
    object : FrameLayout(content.context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                popup.dismiss()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }.apply {
        addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
    }

/**
 * Creates the themed modal Dialog — the one factory every modal site goes through —
 * and tracks it in [ModalDialogRegistry].
 *
 * Round-10 L-2: a focused Dialog intercepts key events in its own window, so
 * MainActivity.dispatchKeyEvent (the app's universal Esc sheet-closer) never runs
 * for it, and no dialog registered any key listener of its own — Esc was dead inside
 * every modal while Back dismissed via the dialog's default handling. The factory is
 * the single place to close that gap for all eleven modals at once. Esc is not a
 * text-entry key, so the JSON editor and pickers are unaffected; confirm modals with
 * destructive actions keep their explicit buttons.
 */
fun entropicModalDialog(context: Context): Dialog {
    val dialog = Dialog(context, R.style.Theme_Entropic_Modal) // L-2: tracked for teardown
    dialog.setOnKeyListener { _, keyCode, keyEvent ->
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && keyEvent?.action == KeyEvent.ACTION_DOWN) {
            dialog.dismiss()
            true
        } else {
            false
        }
    }
    ModalDialogRegistry.register(dialog)
    return dialog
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

    /** Round-11 IME: hide the software keyboard from this menu's focused editor (hardware-keyboard-attach sweep). */
    fun hideSoftInput(imm: InputMethodManager) {
        activePopup?.contentView?.findFocus()?.windowToken?.let {
            runCatching { imm.hideSoftInputFromWindow(it, 0) }
        }
    }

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
            setPadding(0, context.dp(2), 0, context.dp(2))
        }

        val textColor = DatumTokens.inkColor(theme)
        val signalColor = DatumTokens.signalColor(theme)
        val signalWash = DatumTokens.signalWashColor(theme)
        val ruleColor = DatumTokens.ruleColor(theme)
        val dangerColor = DatumTokens.stopColor(theme)

        actions.forEachIndexed { idx, action ->
            if (action.dividerAbove) {
                container.addView(View(context).apply {
                    setBackgroundColor(DatumTokens.ruleActiveColor(theme))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1)
                    )
                })
            }
            val isLast = idx == actions.lastIndex
            val item = TextView(context).apply {
                text = action.label
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (action.destructive) dangerColor else textColor)
                setPadding(context.dp(14), context.dp(9), context.dp(18), context.dp(9))
                val normalBg = DatumDrawables.hairlineBorder(
                    context = context,
                    bgColor = Color.TRANSPARENT,
                    bottom = !isLast,
                    ruleColor = ruleColor
                )
                val hoverBg = DatumDrawables.selectionRow(
                    context = context,
                    bgColor = DatumTokens.hoverPlateColor(theme),
                    signalWash = if (action.destructive) withAlpha(dangerColor, 32) else signalWash,
                    signalColor = if (action.destructive) dangerColor else signalColor,
                    bottomRuleColor = if (!isLast) ruleColor else Color.TRANSPARENT
                )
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

        val maxAllowedHeight = (anchorRoot.resources.displayMetrics.heightPixels - context.dp(16)).coerceAtLeast(context.dp(120))
        container.measure(
            View.MeasureSpec.makeMeasureSpec(context.dp(250), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val popupWidth = container.measuredWidth.coerceAtLeast(context.dp(176))
        val desiredHeight = container.measuredHeight
        val popupHeight = desiredHeight.coerceAtMost(maxAllowedHeight)

        val scrollWrapper = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isFillViewport = true
            background = DatumDrawables.flatPlate(
                context = context,
                bgColor = DatumTokens.plateColor(theme),
                strokeColor = DatumTokens.ruleActiveColor(theme),
                strokeDp = DatumTokens.RULE_STROKE_DP,
                radiusDp = DatumTokens.RADIUS_WELL_DP
            )
            elevation = 0f
            addView(
                container,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }

        // Round-13 M-7: rawX/rawY are screen-space (MotionEvent.getRaw*) and the
        // popup positions in the anchor's WINDOW — the edge-to-edge launcher window
        // makes the two spaces identical. Clamping against anchorRoot.height mixed
        // the origins: sub-overlay anchors (the drawer, the search capsule) live in
        // band2Stage below the top rail, so menus opened from their lower rows landed
        // one rail height (40dp phone / 54dp TV) above the press. Clamp against the
        // real window extent instead.
        val screenW = anchorRoot.resources.displayMetrics.widthPixels
        val screenH = anchorRoot.resources.displayMetrics.heightPixels
        val maxX = (screenW - popupWidth - context.dp(10)).coerceAtLeast(context.dp(8))
        val maxY = (screenH - popupHeight - context.dp(10)).coerceAtLeast(context.dp(8))
        val x = rawX.toInt().coerceIn(context.dp(8), maxX)
        val y = rawY.toInt().coerceIn(context.dp(8), maxY)

        val windowHeight = if (desiredHeight > maxAllowedHeight) popupHeight else ViewGroup.LayoutParams.WRAP_CONTENT
        // r11 L-10: Esc dismisses the menu — focusable popups intercept keys in their
        // own window, so the activity's Esc stack never ran while a menu is open.
        val popup = PopupWindow(popupWidth, windowHeight)
        popup.isFocusable = true
        popup.contentView = escDismissibleContainer(popup, scrollWrapper)
        popup.isOutsideTouchable = true
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }
        popup.showAtLocation(anchorRoot, Gravity.NO_GRAVITY, x, y)
        activePopup = popup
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

    /** Round-11 IME: hide the software keyboard from the live popover's focused editor (hardware-keyboard-attach sweep). */
    fun hideSoftInput(imm: InputMethodManager) {
        activePopup?.contentView?.findFocus()?.windowToken?.let {
            runCatching { imm.hideSoftInputFromWindow(it, 0) }
        }
    }

    internal fun showAnchored(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        theme: ThemeState,
        widthDp: Int,
        content: View
    ): PopupWindow {
        DesktopContextMenu.dismiss()
        dismiss()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(14)
            setPadding(pad, pad, pad, pad)
            // Welded flush under Band 1 (0dp top corners, 1dp side/bottom seams)
            background = DatumDrawables.hairlineBorder(
                context = context,
                bgColor = DatumTokens.plateColor(theme),
                top = false,
                bottom = true,
                left = true,
                right = true,
                ruleColor = DatumTokens.ruleActiveColor(theme),
                freeCornerBottomLeftDp = DatumTokens.RADIUS_WELL_DP,
                freeCornerBottomRightDp = DatumTokens.RADIUS_WELL_DP
            )
            elevation = 0f
            addView(content)
        }

        val rawMaxW = (anchorRoot.width * 0.92f).toInt()
        val widthPx = if (rawMaxW > 0) context.dp(widthDp).coerceAtMost(rawMaxW) else context.dp(widthDp)
        val rawMaxH = (anchorRoot.height * 0.85f).toInt()
        card.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(if (rawMaxH > 0) rawMaxH else context.resources.displayMetrics.heightPixels, View.MeasureSpec.AT_MOST)
        )

        val loc = IntArray(2)
        anchorView.getLocationOnScreen(loc)
        val rootLoc = IntArray(2)
        anchorRoot.getLocationOnScreen(rootLoc)

        val relLeft = loc[0] - rootLoc[0]
        // Welded 1dp below the ANCHOR VIEW's bottom edge — tray popovers hang off
        // their tray button, not Band 1's hairline (the 0dp-flush-below-the-spine
        // contract belongs to the Dialog sheets; see anchorDialogBelowSpine).
        val relBottom = (loc[1] - rootLoc[1]) + anchorView.height + context.dp(1)
        val preferRightAligned = relLeft > anchorRoot.width / 2

        val rawX = if (preferRightAligned) {
            relLeft + anchorView.width - widthPx
        } else {
            relLeft
        }
        val maxX = (anchorRoot.width - widthPx).coerceAtLeast(0)
        val clampedX = rawX.coerceIn(0, maxX)
        val maxY = (anchorRoot.height - card.measuredHeight).coerceAtLeast(0)
        val clampedY = relBottom.coerceIn(0, maxY)

        // r11 L-10: Esc dismisses the popover (see escDismissibleContainer).
        val popup = PopupWindow(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        popup.isFocusable = true
        popup.contentView = escDismissibleContainer(popup, card)
        popup.isOutsideTouchable = true
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }
        popup.showAtLocation(anchorRoot, Gravity.NO_GRAVITY, clampedX, clampedY)
        activePopup = popup
        return popup
    }

    fun showVolumePopover(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        store: EntropicStore,
        hardware: HardwareBridge,
        onOpenAudioWizard: () -> Unit
    ) {
        // Probe Shizuku off the UI thread (binder round-trip) instead of stalling the popover open.
        hardware.refreshPrivilegesAsync()
        hardware.refreshAudioState()
        val theme = store.theme
        val rt = store.runtime
        val mode = store.layout.audioMode
        val badge = hardware.currentAudioBadge()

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
        val badgeSubtitle = TextView(context).apply {
            text = if (mode == AudioRoutingMode.USER_ROUTES) {
                "User Routes Audio"
            } else {
                "Wireless Projection Routes Audio"
            }
            textSize = 11f
            setTextColor(
                if (badge == AudioBadgeState.GREEN_ACTIVE) DatumTokens.provenColor(theme)
                else DatumTokens.stopColor(theme)
            )
        }
        titleStack.addView(badgeSubtitle)
        header.addView(titleStack)
        var muteBtn: TextView? = null
        fun styleMuteBtn(muted: Boolean) {
            val th = store.theme
            val accentCol = safeColor(th.accent)
            muteBtn?.text = if (muted) "Unmute" else "Mute"
            muteBtn?.setTextColor(if (muted) accentCol else safeColor(th.textPrimary))
            muteBtn?.background = DatumDrawables.flatPlate(
                context = context,
                bgColor = if (muted) DatumTokens.signalWashFor(accentCol, DatumTokens.isLightTheme(th)) else DatumTokens.wellColor(th),
                strokeColor = if (muted) accentCol else DatumTokens.ruleColor(th),
                strokeDp = DatumTokens.RULE_STROKE_DP,
                radiusDp = DatumTokens.RADIUS_BUTTON_DP
            )
        }
        muteBtn = makeChipBtn(context, theme, if (rt.isMuted) "Unmute" else "Mute", accent = rt.isMuted) {
            hardware.toggleMute()
            styleMuteBtn(store.runtime.isMuted)
        }.apply {
            setOnHoverListener { v, event ->
                val th = store.theme
                val accentCol = safeColor(th.accent)
                val muted = store.runtime.isMuted
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> {
                        v.background = DatumDrawables.flatPlate(
                            context = context,
                            bgColor = if (muted) DatumTokens.signalWashFor(accentCol, DatumTokens.isLightTheme(th)) else DatumTokens.hoverPlateColor(th),
                            strokeColor = if (muted) accentCol else DatumTokens.ruleActiveColor(th),
                            strokeDp = DatumTokens.RULE_STROKE_DP,
                            radiusDp = DatumTokens.RADIUS_BUTTON_DP
                        )
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        styleMuteBtn(muted)
                    }
                }
                false
            }
        }
        header.addView(muteBtn)
        box.addView(header)

        // Volume Slider: apply the system volume once on gesture end. Applying per drag
        // tick round-trips setStreamVolume → VOLUME_CHANGED_ACTION → refreshAudioState →
        // full store re-render on every frame of the drag.
        val slider = EntropicSlider(
            context = context,
            theme = theme,
            label = "Media Volume",
            minVal = 0,
            maxVal = 100,
            initialVal = rt.volumePct,
            unit = "%",
            onValueChanged = { },
            onGestureEnd = { v -> hardware.setVolumePct(v) }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(10) }
        }
        box.addView(slider)

        // Output Sinks: TV | BT | PC
        val routeLabel = TextView(context).apply {
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textMuted))
            setPadding(0, context.dp(10), 0, context.dp(6))
        }

        // Round-20 L-3: sink chips re-derive their backgrounds from the LIVE sink
        // state. makeChipBtn's hover listener restores the drawables captured at
        // CREATION time (built with the then-current accent bit), so after a live
        // reroute — renderRouteState restyles the chips for the new active sink —
        // one hover cycle resurrected the stale active/idle styling, defeating
        // the r12 L-2 "accent follows the LIVE sink" restyle. The derivation
        // mirrors makeChipBtn exactly (idle: well/border, active: accent-42 fill
        // + accent stroke; hover: accent-72/34 fill + accent stroke).
        fun sinkChipBackground(sink: AudioSink, hovered: Boolean): GradientDrawable {
            val th = store.theme
            val accentCol = safeColor(th.accent)
            val accent = store.runtime.activeAudioSink == sink
            val fill = when {
                hovered && accent -> withAlpha(accentCol, 72)
                hovered -> withAlpha(accentCol, 34)
                accent -> withAlpha(accentCol, 42)
                else -> DatumTokens.wellColor(th)
            }
            val stroke = if (hovered || accent) accentCol else safeColor(th.border)
            return GradientDrawable().apply {
                setColor(fill)
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(context.dp(1), stroke)
            }
        }

        val sinkRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val sinks = listOf(AudioSink.TV to "TV", AudioSink.BT to "BT", AudioSink.PC to "PC")
        val sinkButtons = ArrayList<Pair<TextView, AudioSink>>()
        sinks.forEachIndexed { idx, (sink, label) ->
            val btn = makeChipBtn(context, theme, label, accent = rt.activeAudioSink == sink) {
                // Grant state is read live: the async refreshPrivilegesAsync() result can
                // land after the popover was built, and must never stay frozen in "locked".
                val canRouteNow = store.layout.audioMode == AudioRoutingMode.USER_ROUTES &&
                    store.runtime.userAudioGranted
                if (canRouteNow) {
                    hardware.selectAudioSink(sink)
                    dismiss()
                } else {
                    dismiss()
                    onOpenAudioWizard()
                }
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.dp(8)
                }
            }
            // Round-20 L-3: replace makeChipBtn's captured hover backgrounds with
            // live-recomputed ones (see sinkChipBackground).
            btn.setOnHoverListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> v.background = sinkChipBackground(sink, hovered = true)
                    MotionEvent.ACTION_HOVER_EXIT -> v.background = sinkChipBackground(sink, hovered = false)
                }
                false
            }
            sinkButtons.add(btn to sink)
            sinkRow.addView(btn)
        }
        box.addView(routeLabel)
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
        footer.addView(makeChipBtn(context, theme, "Audio Setup", accent = false) {
            dismiss()
            onOpenAudioWizard()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(8)
            }
        })
        box.addView(footer)

        // Grant-dependent visuals update live while the popover is open: the async
        // privilege probe lands after the UI is built, so a just-granted route must
        // clear "(LOCKED)" without requiring the user to reopen the popover.
        fun renderRouteState() {
            val liveRt = store.runtime
            val canRouteNow = store.layout.audioMode == AudioRoutingMode.USER_ROUTES &&
                liveRt.userAudioGranted
            badgeSubtitle.text = if (store.layout.audioMode == AudioRoutingMode.USER_ROUTES) {
                "User Routes Audio"
            } else {
                "Wireless Projection Routes Audio"
            }
            badgeSubtitle.setTextColor(
                if (hardware.currentAudioBadge() == AudioBadgeState.GREEN_ACTIVE) DatumTokens.provenColor(store.theme)
                else DatumTokens.stopColor(store.theme)
            )
            routeLabel.text = if (canRouteNow) "Output route" else "OUTPUT ROUTE (LOCKED)"
            // r12 L-2: the accent highlight follows the LIVE active sink — a system
            // reroute while the popover is open (BT headset powers on) used to leave the
            // highlight on the old chip until reopen, since only alpha was live-updated.
            // The chip styling mirrors makeChipBtn's idle appearance for both states.
            val chipTheme = store.theme
            val chipAccentCol = safeColor(chipTheme.accent)
            styleMuteBtn(liveRt.isMuted)
            sinkButtons.forEach { (btn, sink) ->
                val activeSink = liveRt.activeAudioSink == sink
                btn.alpha = if (canRouteNow || activeSink) 1f else 0.55f
                btn.background = sinkChipBackground(sink, hovered = btn.isHovered)
                btn.setTextColor(if (activeSink) chipAccentCol else safeColor(chipTheme.textPrimary))
            }
        }
        renderRouteState()

        val routeStateListener: () -> Unit = { renderRouteState() }
        store.addListener(routeStateListener)
        val popup = showAnchored(context, anchorRoot, anchorView, theme, widthDp = 300, content = box)
        popup.setOnDismissListener {
            if (activePopup === popup) activePopup = null
            store.removeListener(routeStateListener)
        }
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
        val accentCol = safeColor(theme.accent)
        val greenCol = DatumTokens.provenColor(theme)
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
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
        })
        titleCol.addView(TextView(context).apply {
            val ver = if (rt.entropicLinuxVersion.isNotBlank()) "v${rt.entropicLinuxVersion}" else "Connected"
            val livePart = if (rt.runningDistroCount > 0) " • ${rt.runningDistroCount} Live" else ""
            text = "$ver • ${distros.size} deployed$livePart"
            textSize = 11f
            setTextColor(if (rt.runningDistroCount > 0) greenCol else safeColor(theme.textMuted))
        })
        header.addView(titleCol)
        header.addView(makeChipBtn(context, theme, "Sync", accent = false) {
            hardware.refreshCatalogAndLinuxAsync()
            Toast.makeText(context, "Syncing EntropicLinux systems…", Toast.LENGTH_SHORT).show()
            dismiss()
        })
        box.addView(header)

        if (distros.isEmpty()) {
            box.addView(TextView(context).apply {
                text = "No deployed Linux distributions detected yet. Deploy a system inside EntropicLinux and it will appear here automatically."
                textSize = 12f
                setTextColor(safeColor(theme.textMuted))
                setPadding(0, context.dp(12), 0, context.dp(10))
            })
        } else {
            val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            distros.forEach { d ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(9), context.dp(8), context.dp(8), context.dp(8))
                    val ruleCol = DatumTokens.ruleColor(theme)
                    val idleBg = if (d.isRunning) {
                        DatumDrawables.selectionRow(
                            context = context,
                            bgColor = DatumTokens.wellColor(theme),
                            signalWash = Color.TRANSPARENT,
                            signalColor = greenCol,
                            bottomRuleColor = ruleCol
                        )
                    } else {
                        DatumDrawables.hairlineBorder(
                            context = context,
                            bgColor = Color.TRANSPARENT,
                            bottom = true,
                            ruleColor = ruleCol
                        )
                    }
                    val hoverBg = DatumDrawables.selectionRow(
                        context = context,
                        bgColor = DatumTokens.hoverPlateColor(theme),
                        signalWash = DatumTokens.signalWashColor(theme),
                        signalColor = accentCol,
                        bottomRuleColor = ruleCol
                    )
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
                    )
                    setOnClickListener {
                        dismiss()
                        EntropicLinuxBridge.launchDistro(context, d.id)
                    }
                }

                row.addView(ImageView(context).apply {
                    setImageDrawable(
                        EntropicLinuxBridge.loadDistroIcon(
                            context,
                            d,
                            groundColor = DatumTokens.groundColor(theme),
                            provenColor = DatumTokens.provenColor(theme)
                        )
                    )
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(context.dp(30), context.dp(30)).apply {
                        marginEnd = context.dp(10)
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
                    textSize = 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(safeColor(theme.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (d.statusBadge.isNotBlank()) {
                    val badgeCol = if (d.isRunning) greenCol else accentCol
                    nameRow.addView(TextView(context).apply {
                        text = d.statusBadge
                        textSize = 9.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(badgeCol)
                        setPadding(context.dp(5), context.dp(1), context.dp(5), context.dp(1))
                        background = GradientDrawable().apply {
                            setColor(withAlpha(badgeCol, 34))
                            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = context.dp(6) }
                    })
                }
                infoCol.addView(nameRow)
                val subParts = buildList {
                    if (d.gpuBackend.isNotBlank()) add(d.gpuBackend)
                    if (d.deFlavor.isNotBlank()) add(d.deFlavor)
                    if (d.isRunning && d.rssMb > 0) add("${d.rssMb} MB")
                }
                infoCol.addView(TextView(context).apply {
                    text = if (subParts.isNotEmpty()) subParts.joinToString(" • ") else d.id
                    textSize = 10.5f
                    setTextColor(safeColor(theme.textMuted))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(infoCol)

                // Canonical equivalence: dock pins are now stored as entropic-distro keys,
                // but legacy state may still hold alias component keys for the same
                // distro — both forms must count as "pinned" for display.
                val pinned = store.layout.dockPackages.any {
                    EntropicLinuxBridge.canonicalDockKey(it) == d.launchKey
                }
                row.addView(makeChipBtn(context, theme, if (pinned) "Pinned" else "Pin", accent = pinned) {
                    val added = store.toggleDockPin(d.launchKey)
                    Toast.makeText(
                        context,
                        if (added) "${d.effectiveLabel} pinned to Dock" else "${d.effectiveLabel} removed from Dock",
                        Toast.LENGTH_SHORT
                    ).show()
                    dismiss()
                }.apply {
                    textSize = 11f
                    setPadding(context.dp(8), context.dp(5), context.dp(8), context.dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = context.dp(6) }
                })

                row.addView(makeChipBtn(context, theme, if (d.isRunning) "Open" else "Launch", accent = true) {
                    dismiss()
                    EntropicLinuxBridge.launchDistro(context, d.id)
                }.apply {
                    textSize = 11f
                    setPadding(context.dp(9), context.dp(5), context.dp(9), context.dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = context.dp(5) }
                })

                listCol.addView(row)
            }
            val scroller = ScrollView(context).apply {
                addView(listCol)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (context.resources.displayMetrics.heightPixels * 0.44f).toInt().coerceAtMost(context.dp(320))
                ).apply { topMargin = context.dp(4) }
            }
            box.addView(scroller)
        }

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(12) }
        }
        footer.addView(makeChipBtn(context, theme, "Open EntropicLinux Console", accent = true) {
            dismiss()
            EntropicLinuxBridge.openConsole(context)
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        box.addView(footer)

        showAnchored(context, anchorRoot, anchorView, theme, widthDp = 360, content = box)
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
        // Round-16 F1: the refresh kicked here now enumerates the bonded set on
        // HardwareBridge's ioPool — the tray click no longer holds the UI thread on
        // the Bluetooth-stack binder round-trip (twice over, counting the deleted
        // getPairedBluetoothDevices call). The popover renders from the store and
        // re-renders its lists when the async result lands (the volume popover's
        // r12 L-2 listener pattern, signature-gated so telemetry ticks rebuild
        // nothing).
        hardware.refreshBluetooth()
        val theme = store.theme
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val titleTv = TextView(context).apply {
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
        }
        box.addView(titleTv)

        val hidTv = TextView(context).apply {
            textSize = 11.5f
            setTextColor(safeColor(theme.accent))
            setPadding(0, context.dp(4), 0, context.dp(10))
        }
        box.addView(hidTv)

        val listContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        box.addView(listContainer)

        fun renderBtState() {
            val rt = store.runtime
            titleTv.text = if (rt.bluetoothEnabled) "Bluetooth & Peripherals" else "Bluetooth Off"
            hidTv.text = buildString {
                append(if (rt.hasMouse) "Mouse: Connected" else "Mouse: None")
                append("  •  ")
                append(if (rt.hasKeyboard) "Keyboard: Connected" else "Keyboard: None")
            }
            listContainer.removeAllViews()
            val activeList = rt.connectedBtDevices
            if (activeList.isNotEmpty()) {
                listContainer.addView(TextView(context).apply {
                    text = "Active"
                    textSize = 10.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(safeColor(theme.textMuted))
                    setPadding(0, 0, 0, context.dp(4))
                })
                activeList.take(5).forEach { name ->
                    listContainer.addView(TextView(context).apply {
                        text = "●  $name"
                        textSize = 12.5f
                        setTextColor(DatumTokens.provenColor(theme))
                        setPadding(context.dp(4), context.dp(3), 0, context.dp(3))
                    })
                }
            }

            // Round-16 F1: the paired list comes from the store (bonded names
            // enumerated off the UI thread); connected matching is case-insensitive,
            // exactly as the deleted getPairedBluetoothDevices did it.
            val otherPaired = rt.pairedBtDevices.filter { p ->
                activeList.none { it.equals(p, ignoreCase = true) }
            }.sortedBy { it.lowercase(Locale.getDefault()) }
            if (otherPaired.isNotEmpty()) {
                listContainer.addView(TextView(context).apply {
                    text = "Paired"
                    textSize = 10.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(safeColor(theme.textMuted))
                    setPadding(0, context.dp(8), 0, context.dp(4))
                })
                otherPaired.take(5).forEach { name ->
                    listContainer.addView(TextView(context).apply {
                        text = "○  $name"
                        textSize = 12f
                        setTextColor(safeColor(theme.textMuted))
                        setPadding(context.dp(4), context.dp(2), 0, context.dp(2))
                    })
                }
            }

            if (activeList.isEmpty() && otherPaired.isEmpty()) {
                listContainer.addView(TextView(context).apply {
                    text = "Open Bluetooth Settings to pair or connect devices."
                    textSize = 12f
                    setTextColor(safeColor(theme.textMuted))
                    setPadding(0, context.dp(2), 0, context.dp(6))
                })
            }
        }

        // r12 L-2 discipline: store listeners fire on every telemetry tick while the
        // popover is open — gate the rebuild on the BT-relevant state actually changing.
        var lastBtSig = ""
        fun computeBtSig(): String {
            val rt = store.runtime
            return "${rt.bluetoothEnabled}|${rt.connectedBtDevices.joinToString(",")}" +
                "|${rt.pairedBtDevices.joinToString(",")}|${rt.hasMouse}|${rt.hasKeyboard}"
        }
        renderBtState()
        lastBtSig = computeBtSig()
        val btListener: () -> Unit = {
            val sig = computeBtSig()
            if (sig != lastBtSig) {
                lastBtSig = sig
                renderBtState()
            }
        }
        store.addListener(btListener)

        box.addView(makeChipBtn(context, theme, "Pair / Manage Devices", accent = true) {
            dismiss()
            hardware.openBluetoothSettings()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(10) }
        })

        val popup = showAnchored(context, anchorRoot, anchorView, theme, widthDp = 280, content = box)
        popup.setOnDismissListener {
            if (activePopup === popup) activePopup = null
            store.removeListener(btListener)
        }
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
        val timeTv = TextView(context).apply {
            text = SimpleDateFormat(timeFmt, Locale.getDefault()).format(now)
            textSize = 28f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(safeColor(theme.textPrimary))
        }
        box.addView(timeTv)
        box.addView(TextView(context).apply {
            text = SimpleDateFormat(dateFmt, Locale.getDefault()).format(now)
            textSize = 13f
            setTextColor(safeColor(theme.accent))
            setPadding(0, context.dp(2), 0, context.dp(10))
        })

        box.addView(EntropicSwitch(context, theme, "24-Hour Clock", store.layout.use24HourClock) { checked ->
            store.updateLayout { it.copy(use24HourClock = checked) }
            // r12 L-1: the popover's own face follows the toggle it just flipped — the
            // top-bar clock updates via the store; this static box didn't, so a 24-hour
            // toggle left "1:47 PM" on screen until reopen.
            timeTv.text = SimpleDateFormat(
                if (checked) "HH:mm" else "h:mm a",
                Locale.getDefault()
            ).format(Date())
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

        box.addView(TextView(context).apply {
            text = "Session"
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
            setPadding(context.dp(4), 0, 0, context.dp(6))
        })

        val rows = listOf(
            "App Drawer" to { onOpenAllApps() },
            "Recents" to {
                hardware.openRecents { DesktopDialogs.showAccessibilityPrompt(context, theme, hardware) }
            },
            "Audio Setup" to { onOpenAudioWizard() },
            "Default Home" to { hardware.openHomeSettings() },
            "Reload Apps & Linux Sync" to {
                hardware.refreshAll()
                Toast.makeText(context, "Refreshing apps & telemetry…", Toast.LENGTH_SHORT).show()
            }
        )

        rows.forEachIndexed { idx, (label, action) ->
            box.addView(makePopoverRow(context, theme, label) {
                dismiss()
                action()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (idx > 0) topMargin = context.dp(3) })
        }

        // Touch Edit toggle tucked inside Session for handheld A27 testing without cluttering Top Bar
        box.addView(View(context).apply {
            setBackgroundColor(withAlpha(safeColor(theme.border), 150))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1)
            ).apply { topMargin = context.dp(8); bottomMargin = context.dp(6) }
        })
        box.addView(EntropicSwitch(context, theme, "Touch Edit Mode", store.runtime.touchEditMode) { checked ->
            store.updateRuntime { it.copy(touchEditMode = checked) }
        })

        showAnchored(context, anchorRoot, anchorView, theme, widthDp = 240, content = box)
    }

    private fun makePopoverRow(
        context: Context,
        theme: ThemeState,
        label: String,
        destructive: Boolean = false,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        textSize = 13.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val danger = DatumTokens.stopColor(theme)
        val accent = safeColor(theme.accent)
        setTextColor(if (destructive) danger else safeColor(theme.textPrimary))
        setPadding(context.dp(12), context.dp(9), context.dp(12), context.dp(9))
        val idleBg = GradientDrawable().apply {
            setColor(DatumTokens.wellColor(theme))
            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            setStroke(context.dp(1), withAlpha(safeColor(theme.border), 120))
        }
        val hoverBg = GradientDrawable().apply {
            setColor(withAlpha(if (destructive) danger else accent, 42))
            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            setStroke(context.dp(1), if (destructive) danger else accent)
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
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
        val theme = store.theme

        var onDoneFired = false
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(18)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(DatumTokens.plateColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
            iconSizeDp = 16, padDp = 6,
            // Round-15 P2: label the icon-only close button for TalkBack.
            label = "Close"
        ).apply {
            setOnClickListener {
                dialog.dismiss()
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

        // Round-7 L-3: refreshPrivileges() runs isShizukuServiceAlive() — a synchronous
        // binder round-trip to the Shizuku provider — and the wizard invoked it on every
        // renderBody (open, Recheck, mode switch). A hung provider blocked the UI thread
        // toward ANR. All probes now go through refreshPrivilegesAsync(); the cards
        // render from current state and the privilegesListener below re-renders (and
        // delivers the Verify toast) when the result lands in the store.
        var pendingVerifyToast = false
        var lastPrivSig = ""
        fun computePrivSig(): String {
            val rt = store.runtime
            // Round-14 M-3: shizukuInstalled belongs here — the round-13 M-8 field is
            // rendered by Step 1 but was never in this gate, so a probe that changed
            // ONLY that bit (first-launch wizard, probe in flight, Shizuku installed
            // but not running) never re-rendered: Step 1 stuck on "Not Detected".
            return "${rt.userAudioGranted}|${rt.shizukuRunning}|${rt.shizukuInstalled}|${rt.accessibilityActive}"
        }

        fun renderBody() {
            lastPrivSig = computePrivSig()
            hardware.refreshPrivilegesAsync()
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
                        else DatumTokens.wellColor(theme)
                    )
                    cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
                    text = if (dotColor == DatumTokens.provenColor(theme)) "Tray badge: Green Dot" else "Tray badge: Red Denied"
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
                dotColor = DatumTokens.stopColor(theme)
            ) {
                store.updateLayout { it.copy(audioMode = AudioRoutingMode.WIRELESS_PROJECTION) }
                renderBody()
            }

            val userCard = makeModeCard(
                title = "User Routes Audio",
                subtitle = "Unlocks TV, BT, and PC output switching via one-time Shizuku grant with TV fail-safe.",
                selected = mode == AudioRoutingMode.USER_ROUTES,
                dotColor = DatumTokens.provenColor(theme)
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
                // Round-13 M-8: Shizuku presence reads the ioPool-probed runtime state
                // instead of calling findInstalledShizukuPackage() inline — the latter
                // is a synchronous PackageManager binder round-trip on every renderBody
                // (open, Recheck, mode switch), exactly the pattern the round-7 L-3
                // comment above bans. refreshPrivilegesAsync() is already kicked on
                // every render; the privilegesListener re-renders when it lands.
                val shizukuInstalled = rt.shizukuInstalled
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
                            setColor(DatumTokens.wellColor(theme))
                            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
                        setTextColor(if (statusGood) DatumTokens.provenColor(theme) else safeColor(theme.accentSecondary))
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
                        setColor(DatumTokens.wellColor(theme))
                        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                        setStroke(context.dp(1), safeColor(theme.accent))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(8) }
                    setOnClickListener {
                        hardware.copyGrantCommandToClipboard()
                        text = "$cmdText  · copied"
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
                            codeBlock.text = "$cmdText  · copied"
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
                            // Round-20 M-5: the toast is consumed by the probe's OWN
                            // result callback. The r11 L-9 store-listener path never
                            // fired when the probe returned UNCHANGED state
                            // (updateRuntime's equality skip skips notifyListeners) —
                            // the button looked dead on the exact common case it was
                            // written for (tapping Verify before the grant is
                            // active), and any unrelated store write in the window
                            // fired the listener and popped the toast with pre-probe
                            // state (a false "not active yet" after a real grant).
                            pendingVerifyToast = true
                            hardware.refreshPrivilegesAsync {
                                if (dialog.isShowing && pendingVerifyToast) {
                                    pendingVerifyToast = false
                                    val msg = if (store.runtime.userAudioGranted) {
                                        "Verified — TV / BT / PC routing unlocked"
                                    } else {
                                        "Grant not active yet — run Step 4 in Shizuku Shell"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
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

        // L-3: re-render ONLY when the privilege-relevant bits actually change — runtime
        // telemetry (volume ticks, minute clock bumps) fires this listener constantly
        // while the wizard is open, and rebuilding the scroll on every tick would reset
        // scroll position for nothing.
        val privilegesListener: () -> Unit = {
            if (dialog.isShowing) {
                val sig = computePrivSig()
                // Round-20 M-5: the pendingVerifyToast consumption moved to the
                // probe's own result callback (see the Verify button) — this
                // listener fires on ANY store change, so consuming here popped the
                // toast with whatever runtime state happened to be current
                // (pre-probe state on an unrelated notify — a false negative
                // after a real grant, and the r11 L-9 dead-button bug on no
                // notify at all).
                if (sig != lastPrivSig) {
                    lastPrivSig = sig
                    renderBody()
                }
            }
        }
        store.addListener(privilegesListener)
        dialog.setOnDismissListener {
            store.removeListener(privilegesListener)
            if (!onDoneFired) {
                onDoneFired = true
                onDone()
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
            // Async: the wizard is closing, so nothing needs the privilege result synchronously.
            hardware.refreshPrivilegesAsync()
            hardware.refreshAudioState()
            dialog.dismiss()
        })
        root.addView(footer)

        renderBody()
        dialog.setContentView(root)
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 1)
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
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown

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
            // Re-read on every render so a dialog opened during a catalog invalidation
            // window fills in on the next keystroke once the background reload lands.
            val apps = AppCatalog.loadLaunchableApps(context)
            val q = query.trim().lowercase(Locale.getDefault())
            val filtered = if (q.isEmpty()) apps else apps.filter {
                it.label.lowercase(Locale.getDefault()).contains(q) ||
                    it.packageName.lowercase(Locale.getDefault()).contains(q) ||
                    it.distroId.lowercase(Locale.getDefault()).contains(q) ||
                    it.badgeText.lowercase(Locale.getDefault()).contains(q)
            }
            if (filtered.isEmpty()) {
                listLayout.addView(TextView(context).apply {
                    text = if (apps.isEmpty()) "Loading apps…" else "No matching apps"
                    textSize = 12.5f
                    setTextColor(safeColor(theme.textMuted))
                    gravity = Gravity.CENTER
                    setPadding(context.dp(12), context.dp(20), context.dp(12), context.dp(20))
                })
            }
            filtered.forEach { app ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                    val ruleCol = DatumTokens.ruleColor(theme)
                    val idle = DatumDrawables.hairlineBorder(
                        context = context,
                        bgColor = Color.TRANSPARENT,
                        bottom = true,
                        ruleColor = ruleCol
                    )
                    val hover = DatumDrawables.selectionRow(
                        context = context,
                        bgColor = DatumTokens.hoverPlateColor(theme),
                        signalWash = DatumTokens.signalWashColor(theme),
                        signalColor = DatumTokens.signalColor(theme),
                        bottomRuleColor = ruleCol
                    )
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
                    if (app.icon != null) {
                        // Standardized monochrome vector icon (matches drawer grid, dock,
                        // and workspace tiles) instead of the raw full-color launcher icon.
                        setImageDrawable(
                            VectorMaskHelper.createMaskedDrawable(
                                context = context,
                                cacheKey = app.launchKey,
                                drawable = app.icon,
                                sizePx = context.dp(32),
                                tintColor = safeColor(theme.textPrimary)
                            )
                        )
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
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
                    val bCol = if (app.isRunning) DatumTokens.provenColor(theme) else safeColor(theme.accent)
                    row.addView(TextView(context).apply {
                        text = app.badgeText
                        textSize = 10f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(bCol)
                        setPadding(context.dp(7), context.dp(2), context.dp(7), context.dp(2))
                        background = GradientDrawable().apply {
                            setColor(withAlpha(bCol, 34))
                            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                        }
                    })
                }
                listLayout.addView(row)
            }
        }

        render("")
        // Self-recovery + live refresh, registered UNCONDITIONALLY (round-8 L-1): the
        // old hasSnapshot() gate re-checked state AFTER render()'s miss-path had already
        // kicked the background reload, so a snapshot landing in that window made the
        // gate read warm, registered nothing, and left the dialog stranded on
        // "Loading apps…" until the user typed. A warm-open listener is harmless — it
        // also live-refreshes the list when a package install/remove lands while the
        // picker is open. The background reload's completion (appCatalogVersion bump)
        // only reaches the activity's view tree — this Dialog has its own window.
        // (r11 L-11: the listener no longer self-detaches after its first fire — it
        // stays attached for the dialog's lifetime; the dismiss listener owns detach.)
        val catalogListener: () -> Unit = {
            // notifyCatalogLoaded() fires on background I/O threads (prewarm pool /
            // background reload) — exactly why HardwareBridge wraps its own listener
            // in mainHandler.post. Mutating dialog views or detaching from there
            // throws CalledFromWrongThreadException, so hop to the main thread
            // BEFORE touching isShowing/render/the listener list.
            searchBox.post {
                if (dialog.isShowing) render(searchBox.text?.toString().orEmpty())
            }
        }
        AppCatalog.addOnCatalogLoadedListener(catalogListener)
        dialog.setOnDismissListener { AppCatalog.removeOnCatalogLoadedListener(catalogListener) }
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        dialog.setContentView(root)
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 0, gravityHorizontal = Gravity.START)
        dialog.show()
    }

    fun showDockMultiPicker(
        context: Context,
        theme: ThemeState,
        currentPackages: List<String>,
        onApply: (List<String>) -> Unit
    ) {
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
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
            // Re-read on every render so a dialog opened during a catalog invalidation
            // window fills in on the next keystroke once the background reload lands.
            val apps = AppCatalog.loadLaunchableApps(context)
            val q = query.trim().lowercase(Locale.getDefault())
            val filtered = if (q.isEmpty()) apps else apps.filter {
                it.label.lowercase(Locale.getDefault()).contains(q) ||
                    it.packageName.lowercase(Locale.getDefault()).contains(q) ||
                    it.distroId.lowercase(Locale.getDefault()).contains(q)
            }
            if (filtered.isEmpty()) {
                listLayout.addView(TextView(context).apply {
                    text = if (apps.isEmpty()) "Loading apps…" else "No matching apps"
                    textSize = 12.5f
                    setTextColor(safeColor(theme.textMuted))
                    gravity = Gravity.CENTER
                    setPadding(context.dp(12), context.dp(20), context.dp(12), context.dp(20))
                })
            }
            filtered.forEach { app ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(4), context.dp(2), context.dp(4), context.dp(2))
                }
                val iv = ImageView(context).apply {
                    if (app.icon != null) {
                        // Standardized monochrome vector icon, same as every other surface.
                        setImageDrawable(
                            VectorMaskHelper.createMaskedDrawable(
                                context = context,
                                cacheKey = app.launchKey,
                                drawable = app.icon,
                                sizePx = context.dp(28),
                                tintColor = safeColor(theme.textPrimary)
                            )
                        )
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(context.dp(28), context.dp(28)).apply {
                        marginEnd = context.dp(8)
                    }
                }
                val displayLbl = if (app.badgeText.isNotBlank()) "${app.label} [${app.badgeText}]" else app.label
                // Dock pins store the CANONICAL key per distro (entropic-distro:<id>)
                // so alias-form and distro-form pins refer to the same slot; legacy
                // state is matched via canonicalDockKey.
                val rowKey = if (app.isEntropicDistro && app.distroId.isNotBlank()) {
                    "${EntropicLinuxBridge.DISTRO_KEY_PREFIX}${app.distroId}"
                } else app.launchKey
                val isChecked = selected.any { EntropicLinuxBridge.canonicalDockKey(it) == rowKey } ||
                    (!app.isEntropicDistro && selected.contains(app.packageName))
                // Round-13 M-9: a legacy bare-package pin ("pkg") of a multi-activity
                // app marks EVERY activity row checked through the shared clause above,
                // while static switches never re-read `selected` — toggling one row
                // used to leave siblings showing ON for a state that no longer exists
                // (and toggle-ON kept BOTH forms → duplicate dock pin after Apply).
                val legacyPinPresent = !app.isEntropicDistro &&
                    rowKey != app.packageName &&
                    selected.contains(app.packageName)
                val sw = EntropicSwitch(
                    context = context,
                    theme = theme,
                    label = displayLbl,
                    initialChecked = isChecked
                ) { checked ->
                    if (checked) {
                        if (selected.none { EntropicLinuxBridge.canonicalDockKey(it) == rowKey }) {
                            selected.add(rowKey)
                        }
                        // Normalize the legacy form to this row's component key — keeping
                        // both would pin the same app twice after Apply.
                        if (legacyPinPresent) selected.remove(app.packageName)
                    } else {
                        // Remove every stored form that resolves to this row's key.
                        selected.removeAll { EntropicLinuxBridge.canonicalDockKey(it) == rowKey }
                        if (!app.isEntropicDistro) selected.remove(app.packageName)
                    }
                    if (legacyPinPresent) {
                        // Sibling activity rows shared the legacy pin's checked state —
                        // re-render so every switch reflects the post-toggle selection.
                        render(searchBox.text?.toString().orEmpty())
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
        // Self-recovery + live refresh, registered UNCONDITIONALLY (round-8 L-1): the
        // old hasSnapshot() gate re-checked state AFTER render()'s miss-path had already
        // kicked the background reload, so a snapshot landing in that window made the
        // gate read warm, registered nothing, and left the dialog stranded on
        // "Loading apps…" until the user typed. A warm-open listener is harmless — it
        // also live-refreshes the list when a package install/remove lands while the
        // picker is open. The background reload's completion (appCatalogVersion bump)
        // only reaches the activity's view tree — this Dialog has its own window.
        // (r11 L-11: the listener no longer self-detaches after its first fire — it
        // stays attached for the dialog's lifetime; the dismiss listener owns detach.)
        val catalogListener: () -> Unit = {
            // notifyCatalogLoaded() fires on background I/O threads (prewarm pool /
            // background reload) — exactly why HardwareBridge wraps its own listener
            // in mainHandler.post. Mutating dialog views or detaching from there
            // throws CalledFromWrongThreadException, so hop to the main thread
            // BEFORE touching isShowing/render/the listener list.
            searchBox.post {
                if (dialog.isShowing) render(searchBox.text?.toString().orEmpty())
            }
        }
        AppCatalog.addOnCatalogLoadedListener(catalogListener)
        dialog.setOnDismissListener { AppCatalog.removeOnCatalogLoadedListener(catalogListener) }
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        dialog.setContentView(root)
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 0, gravityHorizontal = Gravity.CENTER_HORIZONTAL)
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
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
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
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 0, wrapHeight = true)
        dialog.show()
    }

    fun showJsonEditorModal(
        context: Context,
        theme: ThemeState,
        title: String,
        initialJson: String,
        onApply: (String) -> Result<*>
    ) {
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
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
                setColor(DatumTokens.wellColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
            statusTv.setTextColor(DatumTokens.provenColor(theme))
        })
        footer.addView(makeChipBtn(context, theme, "Paste", accent = false) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipData = cm?.primaryClip
            val clip = if (clipData != null && clipData.itemCount > 0) {
                clipData.getItemAt(0)?.coerceToText(context)?.toString()
            } else {
                null
            }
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
                statusTv.setTextColor(DatumTokens.stopColor(theme))
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        })
        root.addView(footer)

        dialog.setContentView(root)
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 1)
        // Round-14 M-4: this full-height sheet is the one round-12 H-1 exception whose
        // rationale does not hold — the editor is a full-height EditText with the
        // Paste/Apply footer at the window's bottom edge, so adjustNothing lets the IME
        // cover the footer mid-edit. Pan this window like the wrap-height text modals;
        // the OTHER full-height sheets (audio wizard, studio) keep adjustNothing because
        // their inputs sit above the keyboard.
        dialog.window?.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        )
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
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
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
                val danger = DatumTokens.stopColor(theme)
                val idleDangerBg = GradientDrawable().apply {
                    setColor(withAlpha(danger, 36))
                    cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                    setStroke(context.dp(1), danger)
                }
                val hoverDangerBg = GradientDrawable().apply {
                    setColor(withAlpha(danger, 72))
                    cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                    setStroke(context.dp(1), danger)
                }
                setTextColor(danger)
                background = idleDangerBg
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hoverDangerBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = idleDangerBg
                    }
                    false
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        }
        footer.addView(confirmBtn)
        root.addView(footer)

        dialog.setContentView(root)
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 0, wrapHeight = true)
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
            setColor(DatumTokens.plateColor(theme))
            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
            iconSizeDp = 15, padDp = 6,
            // Round-15 P2: label the icon-only close button for TalkBack.
            label = "Close"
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
                setColor(DatumTokens.wellColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
    val idleFill = if (accent) withAlpha(accentCol, 42) else DatumTokens.wellColor(theme)
    val hoverFill = if (accent) withAlpha(accentCol, 72) else withAlpha(accentCol, 34)
    val idleStroke = if (accent) accentCol else safeColor(theme.border)

    setTextColor(if (accent) accentCol else safeColor(theme.textPrimary))
    setPadding(context.dp(12), context.dp(7), context.dp(12), context.dp(7))

    val idleBg = GradientDrawable().apply {
        setColor(idleFill)
        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
        setStroke(context.dp(1), idleStroke)
    }
    val hoverBg = GradientDrawable().apply {
        setColor(hoverFill)
        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
