package com.entropic.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.widget.Toast
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Coexistence bridge between standalone EntropicUI and EntropicLinux (`com.entropic.linux`).
 *
 * Design invariant:
 * - Zero hard coupling: when EntropicLinux is not installed, `isInstalled()` returns false via PackageManager
 *   and zero Linux UI chrome is rendered.
 * - When installed together, EntropicUI discovers all deployed distros via `DistroContentProvider`,
 *   reconciles them cleanly with enabled `<activity-alias>` launcher icons (zero duplicates),
 *   observes live state updates, and provides 1-click desktop launch & control hooks.
 */
data class EntropicDistroEntry(
    val id: String,
    val displayName: String,
    val tier: String = "",
    val deFlavor: String = "",
    val isDeployed: Boolean = false,
    val runtimeEngine: String = "",
    val gpuBackend: String = "",
    val launchPackage: String = EntropicLinuxBridge.PACKAGE_NAME,
    val launchComponent: String = "",
    val summary: String = "",
    // Forward-compatible EntropicLinux v1.0.0 live telemetry columns (default gracefully on older builds)
    val isRunning: Boolean = false,
    val sessionPhase: String = "",
    val guiTier: String = "",
    val displaySlot: Int = -1,
    val adapterScore: Int = -1,
    val customLabel: String = "",
    val customIconUri: String = "",
    val drawerPinned: Boolean = false,
    val pidCount: Int = 0,
    val rssMb: Int = 0
) {
    val effectiveLabel: String
        get() = customLabel.ifBlank { displayName }

    val launchKey: String
        get() = "${EntropicLinuxBridge.DISTRO_KEY_PREFIX}$id"

    val statusBadge: String
        get() = when {
            isRunning -> "Live"
            guiTier.equals("entropic", ignoreCase = true) -> "Entropic"
            guiTier.equals("fat", ignoreCase = true) -> "Fat"
            guiTier.equals("thin", ignoreCase = true) -> "Thin"
            isDeployed -> "Ready"
            else -> ""
        }
}

data class EntropicLinuxSnapshot(
    val installed: Boolean = false,
    // Round-14 L-7: the cast bridge's readFailed contract (round-13 L-5) applied to
    // the Linux twin — true when the provider is installed but the distros READ failed
    // (query threw / null cursor). Callers keep their last-good state; latestSnapshot
    // keeps the last GOOD read. A successful query with zero rows is a legitimate
    // "no distros deployed" and is NOT a read failure.
    val readFailed: Boolean = false,
    val versionName: String = "",
    val distros: List<EntropicDistroEntry> = emptyList()
) {
    val deployedDistros: List<EntropicDistroEntry>
        get() = distros.filter { it.isDeployed }

    val runningDistros: List<EntropicDistroEntry>
        get() = distros.filter { it.isRunning }

    val signature: String
        get() = buildString {
            append(installed).append('|').append(versionName).append('|')
            deployedDistros.forEach { d ->
                append(d.id).append(':').append(d.isRunning).append(':')
                    .append(d.guiTier).append(':').append(d.effectiveLabel)
                    .append(':').append(d.customIconUri)
                    .append(':').append(d.gpuBackend)
                    .append(':').append(d.deFlavor)
                    .append(':').append(d.launchComponent).append(';')
            }
        }

    /** Includes volatile live-session metrics (e.g. rssMb) that update the Systems
     *  popover without requiring an AppCatalog reload or VectorMaskHelper flush. */
    val telemetrySignature: String
        get() = buildString {
            append(signature)
            deployedDistros.forEach { d ->
                append(d.id).append('=').append(d.rssMb).append(';')
            }
        }
}

object EntropicLinuxBridge {

    const val PACKAGE_NAME = "com.entropic.linux"
    const val PROVIDER_AUTHORITY = "com.entropic.linux.provider"
    val PROVIDER_DISTROS_URI: Uri = Uri.parse("content://$PROVIDER_AUTHORITY/distros")

    const val TRAMPOLINE_CLASS = "com.entropic.linux.ui.trampoline.DistroLaunchTrampolineActivity"
    const val CONTROL_TRAMPOLINE_CLASS = "com.entropic.linux.ui.trampoline.DistroControlTrampolineActivity"
    const val EXTRA_DISTRO_ID = "com.entropic.linux.DISTRO_ID"
    const val EXTRA_SAFE_GRAPHICS = "com.entropic.linux.SAFE_GRAPHICS"
    const val EXTRA_UI_ACTION = "com.entropic.linux.UI_ACTION"
    const val META_DISTRO_ID = "com.entropic.linux.DISTRO_ID"
    const val DISTRO_KEY_PREFIX = "entropic-distro:"

    const val UI_ACTION_LAUNCH = "LAUNCH"
    const val UI_ACTION_SAFE_2D = "SAFE_2D"
    const val UI_ACTION_SUSPEND = "SUSPEND"
    const val UI_ACTION_STOP = "STOP"
    const val UI_ACTION_OPEN_CONSOLE = "OPEN_CONSOLE"

    // Intentionally scoped to the 6 pre-v1.0.0 legacy aliases; newer distros (22+ rows)
    // are resolved dynamically from the live DistroContentProvider snapshot.
    private val knownAliasToDistroId = mapOf(
        "com.entropic.linux.alias.DevuanExcaliburAlias" to "devuan_excalibur",
        "com.entropic.linux.alias.DebianTrixieAlias" to "debian_trixie",
        "com.entropic.linux.alias.UbuntuLtsAlias" to "ubuntu_lts",
        "com.entropic.linux.alias.DebianTestingAlias" to "debian_testing",
        "com.entropic.linux.alias.KaliArm64Alias" to "kali_arm64",
        "com.entropic.linux.alias.UbuntuRollingAlias" to "ubuntu_rolling"
    )

    private val knownDistroIdToAlias = knownAliasToDistroId.entries.associate { (k, v) -> v to k }

    @Volatile
    var latestSnapshot: EntropicLinuxSnapshot = EntropicLinuxSnapshot()
        private set

    // Bounded (unlike the old unbounded ConcurrentHashMap): if the provider mints a new
    // document URI per icon change, every distinct URI decodes a new bitmap for the
    // process lifetime — LRU eviction keeps the memory footprint capped instead.
    private val customIconCache = object : android.util.LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.byteCount / 1024)
    }

    // Round-7 M-2: cache misses observed on the main thread are warmed from here —
    // openInputStream into another package's provider + BitmapFactory.decodeStream can
    // neither run on (nor ANR) the UI thread.
    private val iconWarmPool = java.util.concurrent.ThreadPoolExecutor(
        2,
        2,
        30L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>(32),
        { r -> Thread(r, "entropic-linux-icons").apply { isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    // Round-8 M-2: the ALIAS branch of loadDistroIcon resolves via
    // PackageManager.getActivityIcon — a binder round-trip the r7 fix left uncached, so
    // the drawer's Linux strip (rebuilt on every search keystroke) made one call per
    // distro chip per keystroke. Entries store ConstantState and binds hand out fresh
    // drawables, so a shared instance can never be mutated underneath two views.
    // Count-bounded (entries are lightweight constant states, not bitmaps).
    private val aliasIconCache = object : android.util.LruCache<String, android.graphics.drawable.Drawable.ConstantState>(64) {}

    private fun aliasCacheKey(launchPkg: String, aliasClass: String) = "$launchPkg|$aliasClass"

    /** Resolves the alias launcher icon, serving from (and filling) [aliasIconCache]. Background-thread safe. */
    private fun decodeAliasIconIntoCache(appCtx: Context, launchPkg: String, aliasClass: String): Drawable? {
        val key = aliasCacheKey(launchPkg, aliasClass)
        aliasIconCache.get(key)?.let { return it.newDrawable(appCtx.resources) }
        val resolved = runCatching {
            appCtx.packageManager.getActivityIcon(ComponentName(launchPkg, aliasClass))
        }.getOrNull() ?: return null
        resolved.constantState?.let { aliasIconCache.put(key, it) }
        return resolved
    }

    private fun scheduleAliasIconWarm(appCtx: Context, launchPkg: String, aliasClass: String) {
        iconWarmPool.execute { decodeAliasIconIntoCache(appCtx, launchPkg, aliasClass) }
    }

    fun isDistroLaunchKey(key: String): Boolean = key.startsWith(DISTRO_KEY_PREFIX)

    fun extractDistroId(key: String): String =
        if (key.startsWith(DISTRO_KEY_PREFIX)) key.removePrefix(DISTRO_KEY_PREFIX) else ""

    fun isInstalled(context: Context): Boolean = getVersionName(context) != null

    fun getVersionName(context: Context): String? = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(PACKAGE_NAME, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(PACKAGE_NAME, 0)
        }
        info.versionName ?: "installed"
    }.getOrNull()

    /**
     * Resolves an EntropicLinux `<activity-alias>` class name to its canonical `distro_id`.
     * The live `DistroContentProvider` snapshot is the source of truth (it tracks re-mapped
     * aliases); the compiled-in known-alias map and ActivityInfo meta-data are fallbacks
     * for pre-v1.0.0 providers.
     */
    fun resolveDistroIdForComponent(context: Context, packageName: String, activityName: String): String? {
        if (activityName.isBlank()) return null
        val normalized = if (activityName.startsWith(".")) "$packageName$activityName" else activityName

        latestSnapshot.distros.firstOrNull { d ->
            (packageName == PACKAGE_NAME || d.launchPackage == packageName) &&
                d.launchComponent.isNotBlank() &&
                d.launchComponent == normalized
        }?.let { return it.id }

        if (packageName != PACKAGE_NAME) return null
        knownAliasToDistroId[normalized]?.let { return it }

        // Read manifest <meta-data android:name="com.entropic.linux.DISTRO_ID" /> defensively
        val metaId = runCatching {
            val pm = context.packageManager
            val cn = ComponentName(packageName, normalized)
            val ai = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getActivityInfo(cn, PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getActivityInfo(cn, PackageManager.GET_META_DATA)
            }
            ai.metaData?.getString(META_DISTRO_ID)
        }.getOrNull()
        if (!metaId.isNullOrBlank()) return metaId

        return null
    }

    /**
     * Queries `content://com.entropic.linux.provider/distros` safely on a background thread.
     * Supports both current EntropicLinux schema and extended v1.0.0 live telemetry columns.
     */
    fun probeSnapshot(context: Context): EntropicLinuxSnapshot {
        val version = getVersionName(context)
        if (version == null) {
            val empty = EntropicLinuxSnapshot(installed = false)
            latestSnapshot = empty
            return empty
        }

        val entries = ArrayList<EntropicDistroEntry>()
        // Round-14 L-7: a failed read must not publish a partial/empty snapshot to
        // latestSnapshot and the store (rail dropping to bare "Systems", empty drawer
        // strip, canonicalDockKey degrading to the compiled alias map). readOk is set
        // only when the query returned a usable cursor; the failed path returns a
        // marked snapshot WITHOUT touching latestSnapshot.
        // Round-15 R1: readOk is set only AFTER every row has been consumed. A
        // DeadObjectException out of moveToNext()/column reads (CursorWindow refill
        // is a binder round-trip; 22 distro rows span windows) previously escaped
        // with readOk=true, publishing a TRUNCATED list as a good snapshot — the
        // exact failure L-7 was written to prevent. A successful empty read (zero
        // rows) still sets it: that is a legitimate "no distros deployed".
        var readOk = false
        runCatching {
            context.contentResolver.query(PROVIDER_DISTROS_URI, null, null, null, null)?.use { c ->
                val idxId = c.getColumnIndex("distro_id")
                val idxName = c.getColumnIndex("display_name")
                val idxTier = c.getColumnIndex("tier")
                val idxDe = c.getColumnIndex("de_flavor")
                val idxDeployed = c.getColumnIndex("is_deployed")
                val idxEngine = c.getColumnIndex("runtime_engine")
                val idxGpu = c.getColumnIndex("gpu_backend")
                val idxPkg = c.getColumnIndex("launch_package")
                val idxComp = c.getColumnIndex("launch_component")
                val idxSummary = c.getColumnIndex("summary")
                // Extended EntropicLinux v1.0.0 optional columns
                val idxRunning = c.getColumnIndex("is_running")
                val idxPhase = c.getColumnIndex("session_phase")
                val idxGuiTier = c.getColumnIndex("gui_tier")
                val idxSlot = c.getColumnIndex("display_slot")
                val idxScore = c.getColumnIndex("adapter_score")
                val idxCustomLabel = c.getColumnIndex("custom_label")
                val idxCustomIcon = c.getColumnIndex("custom_icon_uri")
                val idxDrawerPinned = c.getColumnIndex("drawer_pinned")
                val idxPidCount = c.getColumnIndex("pid_count")
                val idxRssMb = c.getColumnIndex("rss_mb")

                while (c.moveToNext()) {
                    val id = c.optStr(idxId)
                    if (id.isBlank()) continue
                    // launch_package first: a RELATIVE launch_component (".GentooAlias")
                    // belongs to the row's own launch package, not always to
                    // com.entropic.linux — expanding against the wrong package breaks
                    // alias matching, icons, and the launch fallback for forward-compat
                    // providers that declare one.
                    val launchPkg = c.optStr(idxPkg).ifBlank { PACKAGE_NAME }
                    val rawComp = c.optStr(idxComp)
                    val fullComp = when {
                        rawComp.isBlank() -> if (launchPkg == PACKAGE_NAME) knownDistroIdToAlias[id].orEmpty() else ""
                        rawComp.startsWith(".") -> "$launchPkg$rawComp"
                        else -> rawComp
                    }
                    val phase = c.optStr(idxPhase)
                    val running = c.optBool(idxRunning) ||
                        phase.equals("RUNNING", ignoreCase = true) ||
                        phase.equals("LIVE", ignoreCase = true)

                    entries.add(
                        EntropicDistroEntry(
                            id = id,
                            displayName = c.optStr(idxName).ifBlank { id },
                            tier = c.optStr(idxTier),
                            deFlavor = c.optStr(idxDe),
                            isDeployed = c.optBool(idxDeployed),
                            runtimeEngine = c.optStr(idxEngine),
                            gpuBackend = c.optStr(idxGpu),
                            launchPackage = launchPkg,
                            launchComponent = fullComp,
                            summary = c.optStr(idxSummary),
                            isRunning = running,
                            sessionPhase = phase,
                            guiTier = c.optStr(idxGuiTier),
                            displaySlot = c.optInt(idxSlot, -1),
                            adapterScore = c.optInt(idxScore, -1),
                            customLabel = c.optStr(idxCustomLabel),
                            customIconUri = c.optStr(idxCustomIcon),
                            drawerPinned = c.optBool(idxDrawerPinned),
                            pidCount = c.optInt(idxPidCount, 0),
                            rssMb = c.optInt(idxRssMb, 0)
                        )
                    )
                }
                // Round-15 R1: the whole row set was consumed without throwing —
                // only now is this a GOOD read.
                readOk = true
            }
        }

        if (!readOk) {
            // Provider installed but its rows could not be read (throw / null cursor).
            // Marker only — latestSnapshot keeps the last GOOD read.
            return EntropicLinuxSnapshot(installed = true, versionName = version, readFailed = true)
        }

        val snap = EntropicLinuxSnapshot(
            installed = true,
            versionName = version,
            distros = entries
        )
        latestSnapshot = snap
        return snap
    }

    fun findDistro(distroId: String): EntropicDistroEntry? =
        latestSnapshot.distros.firstOrNull { it.id == distroId }

    /**
     * Canonical dock-pin key for any launch key that refers to a distro:
     * `entropic-distro:<id>` in every case — distro launch keys already are that form,
     * and enumerated `<activity-alias>` component keys (`pkg/cls`) resolve through
     * the provider snapshot. Non-distro keys return unchanged. Without this, the same
     * distro could be pinned under BOTH forms by different entry points (dock picker
     * stores the alias key, the Systems popover stores the distro key) and render
     * twice in the dock.
     */
    fun canonicalDockKey(key: String): String {
        if (isDistroLaunchKey(key)) return key
        if (!key.contains("/")) return key
        val cn = ComponentName.unflattenFromString(key) ?: return key
        val fullClass = if (cn.className.startsWith(".")) "${cn.packageName}${cn.className}" else cn.className
        if (cn.packageName != PACKAGE_NAME) {
            // Forward-compat providers may host aliases in another package; the
            // snapshot match is in-memory (no binder) and covers those.
            latestSnapshot.distros.firstOrNull { d ->
                d.launchPackage == cn.packageName &&
                    d.launchComponent.isNotBlank() &&
                    d.launchComponent == fullClass
            }?.let { return DISTRO_KEY_PREFIX + it.id }
            return key
        }
        val distroId = latestSnapshot.distros.firstOrNull { d ->
            d.launchPackage == PACKAGE_NAME &&
                d.launchComponent.isNotBlank() &&
                d.launchComponent == fullClass
        }?.id ?: knownAliasToDistroId[fullClass] ?: return key
        return DISTRO_KEY_PREFIX + distroId
    }

    /**
     * Human-readable fallback label for a raw dock key when the catalog cannot resolve
     * it (round-9 L-1 — primarily the cold-start prewarm window): plain package names
     * shorten to their last segment, distro keys (`entropic-distro:<id>`) strip the
     * prefix and prettify the id, and everything else (legacy alias component keys
     * included) keeps the old last-dot-segment behavior.
     */
    fun fallbackDockLabel(key: String): String = when {
        isDistroLaunchKey(key) ->
            extractDistroId(key).replace('_', ' ')
                .replaceFirstChar { it.uppercaseChar() }
                .ifBlank { key }
        key.contains('.') -> key.substringAfterLast('.')
        else -> key
    }

    private val iconDecodeLocks = Array(16) { Any() }

    /**
     * Decodes [uriStr] into [customIconCache] unless already cached. Returns the
     * (cached or freshly decoded) bitmap, or null when the provider read/decode fails.
     * Round-7 M-2: extracted so EVERY decode site is explicitly background — main-thread
     * callers of [loadDistroIcon] get a cache-only path plus a scheduled warm instead.
     */
    private fun decodeCustomIconIntoCache(appCtx: Context, uriStr: String): Bitmap? {
        customIconCache.get(uriStr)?.let { if (!it.isRecycled) return it }
        val lock = iconDecodeLocks[(uriStr.hashCode() and 0x7FFFFFFF) % iconDecodeLocks.size]
        synchronized(lock) {
            customIconCache.get(uriStr)?.let { if (!it.isRecycled) return it }
            val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return null
            if (uri.scheme != "content") return null
            val maxBytes = 4 * 1024 * 1024
            val decoded = runCatching {
                val bytes = appCtx.contentResolver.openInputStream(uri)?.use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) return@runCatching null
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 256) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }.getOrNull() ?: return null
            if (decoded.isRecycled) return null
            customIconCache.put(uriStr, decoded)
            VectorMaskHelper.clearCache()
            return decoded
        }
    }

    private fun scheduleCustomIconWarm(appCtx: Context, uriStr: String) {
        iconWarmPool.execute { decodeCustomIconIntoCache(appCtx, uriStr) }
    }

    /**
     * Warms every deployed distro's display icon — custom provider bitmaps AND alias
     * launcher icons (round-8 M-2) — into their caches.
     *
     * Round-8 L-3: this MUST run on the dedicated [iconWarmPool], never on the caller's
     * thread. HardwareBridge's ioPool is single-threaded and shared by every telemetry/
     * catalog task (4s pulse probes, drop-folder scans, cast probes), and
     * ContentResolver/PackageManager reads are unbounded — a hung EntropicLinux provider
     * process must only ever stall icons, never the whole bridge. The main-thread binds
     * are already cache-only with alias/monogram fallback, so losing the
     * warm-before-store-bump ordering costs at most one placeholder render.
     */
    fun prewarmDistroIcons(context: Context, distros: List<EntropicDistroEntry>) {
        val appCtx = context.applicationContext
        iconWarmPool.execute {
            distros.forEach { d ->
                if (d.customIconUri.isNotBlank()) decodeCustomIconIntoCache(appCtx, d.customIconUri)
                val aliasClass = d.launchComponent.ifBlank {
                    if (d.launchPackage == PACKAGE_NAME) knownDistroIdToAlias[d.id].orEmpty() else ""
                }
                if (aliasClass.isNotBlank()) decodeAliasIconIntoCache(appCtx, d.launchPackage, aliasClass)
            }
        }
    }

    /**
     * Resolves the distro's display icon: custom provider icon (cache-only on the main
     * thread) → exact <activity-alias> launcher icon → themed monogram.
     *
     * [allowBlockingDecode] is for BACKGROUND callers only (the catalog build runs on
     * the prewarm/refresh pools): they may decode a cold custom icon inline so the
     * snapshot's InstalledApp.icon is accurate. Main-thread callers (drawer keystroke
     * re-renders, Systems popover, dock/tile binds) pass the default false — a miss
     * schedules the warm and falls through to the alias/monogram chain for this
     * render; the next re-render (catalog bump / signature change) picks the warmed
     * bitmap up.
     */
    fun loadDistroIcon(
        context: Context,
        distro: EntropicDistroEntry,
        allowBlockingDecode: Boolean = false,
        groundColor: Int = DatumTokens.GROUND,
        provenColor: Int = DatumTokens.PROVEN
    ): Drawable {
        // 1. Custom icon URI served by EntropicLinux v1.0.0 provider (if configured)
        if (distro.customIconUri.isNotBlank()) {
            customIconCache[distro.customIconUri]?.let { bmp ->
                if (!bmp.isRecycled) return BitmapDrawable(context.resources, bmp)
            }
            if (allowBlockingDecode) {
                decodeCustomIconIntoCache(context.applicationContext, distro.customIconUri)?.let {
                    return BitmapDrawable(context.resources, it)
                }
            } else {
                scheduleCustomIconWarm(context.applicationContext, distro.customIconUri)
            }
        }

        // 2. Exact `<activity-alias>` launcher icon if this distro has one declared in its
        //    launch package (provider `launch_package` column; defaults to EntropicLinux).
        //    Round-8 M-2: getActivityIcon is a binder round-trip — the main-thread path is
        //    cache-only (a miss schedules a warm and falls through to the monogram for
        //    this render; the next catalog bump picks the warmed icon up).
        val aliasClass = distro.launchComponent.ifBlank {
            if (distro.launchPackage == PACKAGE_NAME) knownDistroIdToAlias[distro.id].orEmpty() else ""
        }
        if (aliasClass.isNotBlank()) {
            if (allowBlockingDecode) {
                decodeAliasIconIntoCache(context.applicationContext, distro.launchPackage, aliasClass)?.let {
                    return it
                }
            } else {
                aliasIconCache.get(aliasCacheKey(distro.launchPackage, aliasClass))?.let {
                    return it.newDrawable(context.resources)
                }
                scheduleAliasIconWarm(context.applicationContext, distro.launchPackage, aliasClass)
            }
        }

        // 3. Crisp custom monogram badge themed to the Linux distribution family
        return DistroMonogramDrawable(
            distro.id,
            distro.effectiveLabel,
            distro.isRunning,
            groundColor = groundColor,
            provenColor = provenColor
        )
    }

    fun launchDistro(context: Context, distroId: String, safe2d: Boolean = false) {
        if (distroId.isBlank()) {
            openConsole(context)
            return
        }
        val targetClasses = if (safe2d) {
            // Round-10 L-3: UI_ACTION_SAFE_2D is a control action — sendDistroAction's
            // doctrine sends it exclusively through the control trampoline, and this
            // list used to disagree by also retrying the LAUNCH trampoline on failure.
            // A legacy EntropicLinux (predating DistroControlTrampolineActivity) ignores
            // the unrecognized UI_ACTION extra and treats the start as a plain launch:
            // the user's explicit "Launch in Safe 2D" silently became a full session —
            // the one outcome the mode exists to prevent on GPUs that cannot survive it.
            // Control trampoline only; failure falls through to the alias/Console tail
            // below, exactly the degradation sendDistroAction prescribes.
            listOf(CONTROL_TRAMPOLINE_CLASS)
        } else {
            listOf(TRAMPOLINE_CLASS)
        }
        for (cls in targetClasses) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                component = ComponentName(PACKAGE_NAME, cls)
                putExtra(EXTRA_DISTRO_ID, distroId)
                putExtra(EXTRA_SAFE_GRAPHICS, safe2d)
                putExtra(EXTRA_UI_ACTION, if (safe2d) UI_ACTION_SAFE_2D else UI_ACTION_LAUNCH)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val started = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (started) return
        }

        // Fallback: try launching via enabled activity-alias if trampoline direct call failed.
        // The alias lives in the distro's own launch package (provider `launch_package`).
        // r11 M-3: NOT for safe-2D — an alias launch is a plain CATEGORY_LAUNCHER start
        // carrying no UI_ACTION/SAFE_GRAPHICS extras, i.e. the full-session outcome the
        // mode exists to prevent, on exactly the legacy builds that lack the control
        // trampoline. Safe-2D degrades straight to a focused Console instead — the
        // degradation sendDistroAction's doctrine prescribes.
        if (!safe2d) {
            val distro = findDistro(distroId)
            val aliasPackage = distro?.launchPackage?.ifBlank { null } ?: PACKAGE_NAME
            val aliasClass = distro?.launchComponent?.ifBlank {
                if (aliasPackage == PACKAGE_NAME) knownDistroIdToAlias[distroId].orEmpty() else ""
            } ?: if (aliasPackage == PACKAGE_NAME) knownDistroIdToAlias[distroId].orEmpty() else ""
            if (aliasClass.isNotBlank()) {
                val aliasIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = ComponentName(aliasPackage, aliasClass)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(aliasIntent); true }.getOrDefault(false)) return
            }
        }

        openConsole(context, focusDistroId = if (safe2d) distroId else null)
    }

    fun sendDistroAction(context: Context, distroId: String, action: String) {
        // Control actions (SUSPEND / STOP / UI_ACTION_SAFE_2D) go exclusively through the
        // control trampoline. Falling back to the LAUNCH trampoline would make a legacy
        // EntropicLinux (one predating DistroControlTrampolineActivity) treat the
        // unrecognized UI_ACTION extra as a plain launch — "Stop Session" would start or
        // foreground the distro instead of stopping it. On failure, degrade to Console.
        val intent = Intent(Intent.ACTION_VIEW).apply {
            component = ComponentName(PACKAGE_NAME, CONTROL_TRAMPOLINE_CLASS)
            putExtra(EXTRA_DISTRO_ID, distroId)
            putExtra(EXTRA_UI_ACTION, action)
            if (action == UI_ACTION_SAFE_2D) {
                putExtra(EXTRA_SAFE_GRAPHICS, true)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val started = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!started) {
            openConsole(context, focusDistroId = distroId)
        }
    }

    fun openConsole(context: Context, focusDistroId: String? = null) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(PACKAGE_NAME)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!focusDistroId.isNullOrBlank()) {
                launchIntent.putExtra(EXTRA_DISTRO_ID, focusDistroId)
                launchIntent.putExtra(EXTRA_UI_ACTION, UI_ACTION_OPEN_CONSOLE)
            }
            runCatching { context.startActivity(launchIntent) }.onFailure {
                Toast.makeText(context, "Unable to open EntropicLinux", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, "EntropicLinux is not installed", Toast.LENGTH_SHORT).show()
        }
    }

    fun openAndroidApp(context: Context, targetPackage: String): Boolean {
        if (targetPackage.isBlank()) return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(targetPackage) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }

    fun clearIconCache() {
        customIconCache.evictAll()
        aliasIconCache.evictAll()
    }

    // Round-17 L-5: these deliberately DO NOT swallow read failures. Round-15 R1's
    // contract is "readOk only after every row/column is consumed" — but the old
    // runCatching bodies converted a column-read exception (e.g. a CursorWindow
    // refill on an oversized summary blob) into a fallback value, so the row was
    // silently dropped or defaulted and the truncated list still published as a
    // GOOD snapshot, forever. A throw here now escapes to the read loop's outer
    // runCatching → readFailed=true → last-good kept and retried — mirroring the
    // cast bridge's strCol/intCol/floatCol, which never swallowed.
    private fun Cursor.optStr(idx: Int): String =
        if (idx >= 0 && !isNull(idx)) getString(idx) ?: "" else ""

    private fun Cursor.optInt(idx: Int, fallback: Int): Int =
        if (idx >= 0 && !isNull(idx)) getInt(idx) else fallback

    private fun Cursor.optBool(idx: Int): Boolean =
        if (idx >= 0 && !isNull(idx)) getInt(idx) != 0 else false
}

/**
 * Vector monogram fallback drawable for EntropicLinux distributions that do not declare a static
 * Android `<activity-alias>` icon resource. Renders cleanly at any tile/dock/drawer size.
 */
class DistroMonogramDrawable(
    distroId: String,
    label: String,
    private val isRunning: Boolean = false,
    private val groundColor: Int = DatumTokens.GROUND,
    private val provenColor: Int = DatumTokens.PROVEN
) : Drawable() {

    private val bgColor: Int = pickBgColor(distroId, label)
    private val monogram: String = buildMonogram(distroId, label)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()

    // Round-7 L-2: draw() re-assigns bg/ring/badge paint colors (replacing their alpha
    // byte) while textPaint kept its — so a direct setAlpha faded ONLY the monogram
    // text and never invalidated. Stored modulation, applied at every assignment.
    private var alphaMod = 255

    private fun applyColor(paint: Paint, color: Int) {
        paint.color = color
        if (alphaMod != 255) {
            paint.alpha = (alphaMod * Color.alpha(color)) / 255
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val size = min(b.width(), b.height()).toFloat()
        val ox = b.left + (b.width() - size) * 0.5f
        val oy = b.top + (b.height() - size) * 0.5f
        val pad = size * 0.05f
        rect.set(ox + pad, oy + pad, ox + size - pad, oy + size - pad)

        applyColor(bgPaint, bgColor)
        val corner = (size * 0.08f).coerceAtMost(6f)
        canvas.drawRoundRect(rect, corner, corner, bgPaint)

        applyColor(ringPaint, Color.argb(85, 255, 255, 255))
        ringPaint.strokeWidth = (size * 0.035f).coerceAtLeast(1.5f)
        canvas.drawRoundRect(rect, corner, corner, ringPaint)

        textPaint.textSize = size * 0.38f
        applyColor(textPaint, Color.WHITE)
        val fm = textPaint.fontMetrics
        val baseline = rect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(monogram, rect.centerX(), baseline, textPaint)

        if (isRunning) {
            val pip = size * 0.22f
            val border = size * 0.045f
            val right = rect.right - border
            val bottom = rect.bottom - border
            applyColor(badgePaint, groundColor)
            canvas.drawRect(right - pip - border, bottom - pip - border, right + border, bottom + border, badgePaint)
            applyColor(badgePaint, provenColor)
            canvas.drawRect(right - pip, bottom - pip, right, bottom, badgePaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        alphaMod = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        ringPaint.colorFilter = colorFilter
        textPaint.colorFilter = colorFilter
        badgePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private fun buildMonogram(id: String, label: String): String {
            val clean = label.trim()
            val words = clean.split(Regex("[\\s_-]+")).filter { it.isNotBlank() }
            return when {
                words.size >= 2 -> "${words[0].first()}${words[1].first()}".uppercase(Locale.ROOT)
                clean.length >= 2 -> clean.take(2).uppercase(Locale.ROOT)
                id.length >= 2 -> id.take(2).uppercase(Locale.ROOT)
                else -> "LX"
            }
        }

        private fun pickBgColor(id: String, label: String): Int {
            val key = "${id}_${label}".lowercase(Locale.ROOT).replace("aarch64", "")
            return when {
                key.contains("ubuntu") -> Color.parseColor("#E95420")
                key.contains("devuan") -> Color.parseColor("#3B5B8A")
                key.contains("debian") -> Color.parseColor("#D70A53")
                key.contains("kali") -> Color.parseColor("#268BEE")
                Regex("""(^|[^a-z])arch([^a-z]|$)""").containsMatchIn(key) || key.contains("archlinux") -> Color.parseColor("#1793D1")
                key.contains("fedora") -> Color.parseColor("#3C6EB4")
                key.contains("alpine") -> Color.parseColor("#0D597F")
                key.contains("mint") -> Color.parseColor("#69B53E")
                key.contains("suse") -> Color.parseColor("#73BA25")
                key.contains("void") -> Color.parseColor("#478061")
                key.contains("gentoo") -> Color.parseColor("#7A5FA8")
                key.contains("manjaro") -> Color.parseColor("#35BF5C")
                else -> Color.parseColor("#00B4D8")
            }
        }
    }
}
