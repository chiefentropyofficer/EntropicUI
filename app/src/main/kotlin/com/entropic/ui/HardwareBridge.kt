package com.entropic.ui

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AppOpsManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRoute2Info
import android.media.MediaRouter2
import android.media.RouteDiscoveryPreference
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.Display
import android.view.InputDevice
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

enum class PowerAction {
    SLEEP,
    RESTART,
    SHUTDOWN
}

/**
 * Privacy-locked optional AccessibilityService enabling single-click Sleep,
 * native Power Dialog fallback, and MagicOS Recents trigger without Shizuku.
 */
class EntropicAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        onConnectionChanged?.invoke(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: window content retrieval is disabled in XML config.
    }

    override fun onInterrupt() {
        // No continuous feedback active.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        onConnectionChanged?.invoke(false)
        // Returning true keeps onRebind() armed so the system reattaches this
        // long-lived bridge service when the next client binds again.
        return true
    }

    override fun onRebind(intent: Intent?) {
        super.onRebind(intent)
        instance = this
        onConnectionChanged?.invoke(true)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        onConnectionChanged?.invoke(false)
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instance: EntropicAccessibilityService? = null

        var onConnectionChanged: ((Boolean) -> Unit)? = null

        fun isConnected(): Boolean = instance != null

        fun performSleep(): Boolean =
            instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) == true

        fun performPowerDialog(): Boolean =
            instance?.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG) == true

        fun performRecents(): Boolean =
            instance?.performGlobalAction(GLOBAL_ACTION_RECENTS) == true
    }
}

// Round-20 M-3: the GuardedDaemonPool watchdog line. Generous vs. the popover's
// 12s read budget on purpose: these are background telemetry probes (not
// user-blocking actions), so recovery latency matters less than a false swap of
// a merely slow probe — 30s is >2x any healthy provider read this bridge makes.
private const val PROBE_POISON_MS = 30_000L

class HardwareBridge(
    private val context: Context,
    private val store: EntropicStore
) {
    private val appCtx = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    // Round-14 L-9: daemon worker — this bridge is per-activity (recreated on config
    // recreations; locale is not covered by the manifest's configChanges) and stop()
    // unregisters listeners but never shuts the pool down, so a default non-daemon
    // thread would pin each dead bridge inside the long-lived launcher process.
    // Round-20 M-4: ioPool's tenants are now Bluetooth bonded-set enumeration and
    // the guarded catalog fallback ONLY — every timeout-less third-party binder
    // read that used to share it has its own GuardedDaemonPool (Linux/Cast/Shizuku
    // providers via round-17 M-5 + round-19 M-3; the drop-shelf SAF scan below).
    private val ioPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "entropic-hw-io").apply { isDaemon = true }
    }

    // Round-20 M-4: the drop-shelf scan's own guarded pool. The SAF scan is a
    // contentResolver.query into a USER-CHOSEN DocumentsProvider tree — a
    // timeout-less binder read into arbitrary third-party/cloud code (Drive,
    // Nextcloud) — and it used to run on the shared single-thread ioPool with no
    // in-flight guard: a hung (or merely slower-than-12s cloud) provider wedged
    // every ioPool tenant behind it (Bluetooth enumeration froze at last-good —
    // a disconnected headset showed connected indefinitely; the catalog fallback
    // stalled) while the 12s pulse piled a new scan behind the hang every cycle
    // — the exact pile-behind-a-hang threat round-17 M-5's guards eliminated for
    // the provider pools. The round-19 M-3 comment even named "the drop shelf's
    // SAF scan (no APK discovery)" as a casualty class of the ioPool wedge, yet
    // the scan stayed on ioPool as both an unguarded victim and an unguarded
    // cause. Guard + watchdog, like the three provider probes. A scan arriving
    // while one is in flight skips (the pulse re-issues within 12s; a folder
    // just linked in Settings surfaces its shelf within one pulse worst-case).
    private val dropScanPool = GuardedDaemonPool("entropic-hw-dropscan")

    // Round-17 M-5: provider probes (EntropicLinux/EntropicCast ContentResolver
    // queries) are binder reads with NO timeout — a hung-but-alive provider process
    // blocks its calling thread indefinitely. They used to share ioPool with BT
    // enumeration, the Shizuku probe, and the drop-folder scan, so one wedged
    // provider silently stalled ALL telemetry. Each peer now owns a dedicated
    // daemon thread (a hung Linux provider can never stall the cast pill or vice
    // versa), and the guarded enqueue below means the 4s pulse can never pile
    // tasks behind a hang (unbounded queue growth).
    private val linuxProviderPool = GuardedDaemonPool("entropic-hw-linux")
    private val castProviderPool = GuardedDaemonPool("entropic-hw-cast")
    // Round-19 M-3 moved the Shizuku liveness probe (a timeout-less
    // contentResolver.call into the Shizuku provider) off the shared ioPool onto
    // its own thread; round-20 M-3 gives that pool (and its Linux/Cast siblings)
    // hang recovery — see GuardedDaemonPool.
    private val shizukuProbePool = GuardedDaemonPool(
        "entropic-hw-shizuku",
        onPoisoned = { drainPrivilegesResultCallbacks() }
    )

    /**
     * Round-20 M-3: a guarded single-thread daemon pool WITH hang recovery — the
     * missing half of the round-17 M-5 / round-19 M-3 isolation. The in-flight
     * guard alone converted a hung provider read into a PERMANENT skip: the busy
     * flag was cleared only in the pool task's finally, so a binder read that
     * never returned (the pools' own documented threat model) latched the flag
     * true for the process lifetime — every caller starved forever while the
     * comments claimed a skipped probe "self-heals on the next pulse" (true only
     * if the read eventually RETURNED). Each probe now arms a main-thread
     * watchdog at [PROBE_POISON_MS]: a task still running past the line is
     * treated as hung — the executor is swapped (the wedged daemon thread is
     * left blocked on its binder read, exactly the round-18 L-5 popover
     * discipline) and the guard is released, so the next pulse genuinely
     * retries. The generation token gives the abandoned task's late finally the
     * round-19 M-5 compare-and-clear semantics — it can never release a LATER
     * probe's guard. Drained queue entries are NOT re-dispatched (unlike the
     * popover's round-19 M-6): these are pulse-driven telemetry probes whose
     * next pulse re-issues them, and user-initiated probes (audio-sink taps)
     * are rejected by the guard, never queued.
     *
     * tryBegin(): main-thread only — every caller is a pulse tick, an observer
     * post, or a UI tap. Returns the generation token for execute(), or null
     * while a probe is in flight (callers skip or take their fallback path).
     */
    private inner class GuardedDaemonPool(
        private val threadName: String,
        private val onPoisoned: (() -> Unit)? = null
    ) {
        private var executor: ExecutorService = newExecutor()
        // Main-thread writers (tryBegin / watchdog), pool-thread reader (finally) —
        // @Volatile for cross-thread visibility.
        @Volatile var busy = false
        @Volatile private var isShutdown = false
        @Volatile private var generation = 0
        @Volatile private var activeWatchdog: Runnable? = null

        private fun newExecutor(): ExecutorService =
            Executors.newSingleThreadExecutor { r ->
                Thread(r, threadName).apply { isDaemon = true }
            }

        private var lastPoisonedGen = 0

        fun tryBegin(): Int? {
            return synchronized(this@GuardedDaemonPool) {
                if (isShutdown || busy) return null
                busy = true
                val gen = ++generation
                activeWatchdog?.let { mainHandler.removeCallbacks(it) }
                val watchdog = Runnable {
                    val poisoned = synchronized(this@GuardedDaemonPool) {
                        if (!isShutdown && busy && generation == gen) {
                            // Poisoned: swap the executor and release the guard. The
                            // generation bump invalidates the abandoned task's finally.
                            runCatching { executor.shutdownNow() }
                            executor = newExecutor()
                            lastPoisonedGen = gen
                            generation++
                            busy = false
                            activeWatchdog = null
                            true
                        } else {
                            false
                        }
                    }
                    if (poisoned) {
                        // Round-20 M-5: a poisoned probe's result post never lands,
                        // so anything waiting on it (the wizard's Verify callbacks)
                        // would strand — release the waiters here instead, with the
                        // caveat that they observe pre-probe state.
                        onPoisoned?.invoke()
                    }
                }
                activeWatchdog = watchdog
                mainHandler.postDelayed(watchdog, PROBE_POISON_MS)
                gen
            }
        }

        fun execute(token: Int, task: () -> Unit) {
            val submitted = synchronized(this@GuardedDaemonPool) {
                if (isShutdown || generation != token) return
                runCatching {
                    executor.execute {
                        try {
                            task()
                        } finally {
                            synchronized(this@GuardedDaemonPool) {
                                if (generation == token) {
                                    activeWatchdog?.let { mainHandler.removeCallbacks(it) }
                                    activeWatchdog = null
                                    busy = false
                                }
                            }
                        }
                    }
                }.isSuccess
            }
            if (!submitted) {
                synchronized(this@GuardedDaemonPool) {
                    if (generation == token) {
                        activeWatchdog?.let { mainHandler.removeCallbacks(it) }
                        activeWatchdog = null
                        busy = false
                    }
                }
            }
        }

        fun isTokenValid(token: Int): Boolean = synchronized(this@GuardedDaemonPool) {
            !isShutdown && token > lastPoisonedGen
        }

        fun shutdown() {
            synchronized(this@GuardedDaemonPool) {
                isShutdown = true
                activeWatchdog?.let { mainHandler.removeCallbacks(it) }
                activeWatchdog = null
                generation++
                busy = false
                runCatching { executor.shutdownNow() }
            }
        }
    }

    private val displayManager = appCtx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val inputManager = appCtx.getSystemService(Context.INPUT_SERVICE) as InputManager
    private val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val connectivityManager = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val bluetoothManager = appCtx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val launcherApps = appCtx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
    private val mediaRouter2: MediaRouter2? = runCatching { MediaRouter2.getInstance(appCtx) }.getOrNull()

    private var started = false
    private var destroyed = false
    private var skipNextResumeRefresh = false
    private var foregroundActive = false
    private var pulseTickCount = 0

    // Written on the main thread (dismissCurrentDrop), read on the drop-scan pool
    // (scan task — round-20 M-4 moved it off ioPool) — @Volatile so the scan never
    // acts on a stale dismissal. Suppression matches the
    // dismissed DOCUMENT (name + tree URI) with an mtime guard: a new drop mints a
    // different document ID (re-shows regardless of mtime granularity/clock skew), an
    // in-place replacement of the same document gets a newer mtime (re-shows), and
    // only the unchanged dismissed document itself stays suppressed.
    @Volatile private var dismissedDropName: String = ""
    @Volatile private var dismissedDropUri: String = ""
    @Volatile private var dismissedDropAtMs: Long = 0L
    @Volatile private var latestFoundDropMtimeMs: Long = 0L
    private val pendingAudioRefreshRunnable = Runnable { if (!destroyed) refreshAudioState() }
    private val pendingCastRefreshRunnable = Runnable { if (!destroyed) refreshCastBridgeAsync() }
    private var linuxObserverRegistered = false
    private var castObserverRegistered = false
    // Round-17 M-4: true while the sensing stack (receivers, listeners, provider
    // observers) is registered — set by registerSensors(), cleared by
    // unregisterSensors(); main-thread only.
    private var sensorsRegistered = false

    // Round-20 M-1: the external-display memory (presence + seen-projecting)
    // lives in LayoutState now, not bridge fields — see refreshDisplays. The
    // round-18 L-2 / round-19 M-1 instance flags held only within one bridge
    // lifetime, so every process start or config recreation arrived with blank
    // memory and the isInitial doors re-applied promote/demote over an explicit
    // user choice (manual TV reset on every dongle-less start; manual PHONE
    // lost to any LMK kill while projecting).

    // Held so stop() only clears the static hook when THIS bridge still owns it — an
    // unconditional null would wipe a replacement bridge's freshly installed callback
    // if teardown ordering ever interleaves (defensive; standard recreation is
    // destroy-then-create).
    private val accessibilityCallback: (Boolean) -> Unit = { active ->
        mainHandler.post {
            if (destroyed) return@post
            store.updateRuntime { it.copy(accessibilityActive = active) }
        }
    }

    private val catalogRefreshRunnable = Runnable { refreshCatalogAndLinuxAsync() }

    private val foregroundPulseRunnable = object : Runnable {
        override fun run() {
            if (!foregroundActive || !started) return
            pulseTickCount++
            refreshWifi()
            refreshBatterySticky()
            refreshAudioState()
            refreshLinuxBridgeAsync(forceCatalogRefresh = false)
            refreshCastBridgeAsync()
            if (pulseTickCount % 3 == 0) {
                scanIncomingDropFolder()
                // Round-20 M-3: the privilege probe re-arms at the same 12s cadence.
                // The round-19 M-3 comment claimed "the next pulse retries" a skipped
                // probe, but the pulse never called it — after the user ran the grant
                // command, userAudioGranted stayed frozen at its pre-grant value (and
                // the audio badge RED_DENIED) until a popover open or resume sweep
                // happened to probe again.
                refreshPrivilegesAsync()
            }
            mainHandler.postDelayed(this, LIVE_PULSE_MS)
        }
    }

    private val launcherAppsCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String?, user: UserHandle?) {
            scheduleCatalogRefresh()
        }

        override fun onPackageAdded(packageName: String?, user: UserHandle?) {
            scheduleCatalogRefresh()
        }

        override fun onPackageChanged(packageName: String?, user: UserHandle?) {
            scheduleCatalogRefresh()
        }

        override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) {
            scheduleCatalogRefresh()
        }

        override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) {
            scheduleCatalogRefresh()
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_PACKAGE_ADDED,
                Intent.ACTION_PACKAGE_REMOVED,
                Intent.ACTION_PACKAGE_CHANGED,
                Intent.ACTION_PACKAGE_REPLACED -> {
                    scheduleCatalogRefresh()
                }
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            mainHandler.post {
                if (destroyed) return@post
                refreshAudioState()
                refreshBluetooth()
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            mainHandler.post {
                if (destroyed) return@post
                refreshAudioState()
                refreshBluetooth()
            }
        }
    }

    private val volumeSettingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (destroyed) return
            refreshAudioState()
        }
    }

    private val linuxProviderObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (destroyed) return
            refreshLinuxBridgeAsync(forceCatalogRefresh = true)
        }
    }

    private val castProviderObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (destroyed) return
            refreshCastBridgeAsync()
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            mainHandler.post {
                if (destroyed) return@post
                refreshDisplays(justAttached = true)
            }
        }

        override fun onDisplayRemoved(displayId: Int) {
            mainHandler.post {
                if (destroyed) return@post
                refreshDisplays(justDetached = true)
            }
        }

        override fun onDisplayChanged(displayId: Int) {
            mainHandler.post {
                if (destroyed) return@post
                refreshDisplays()
            }
        }
    }

    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            mainHandler.post {
                if (destroyed) return@post
                refreshPeripherals()
            }
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            mainHandler.post {
                if (destroyed) return@post
                refreshPeripherals()
            }
        }

        override fun onInputDeviceChanged(deviceId: Int) {
            mainHandler.post {
                if (destroyed) return@post
                refreshPeripherals()
            }
        }
    }

    @Volatile
    private var lastCallbackWifiInfo: android.net.wifi.WifiInfo? = null

    private val networkCallback: ConnectivityManager.NetworkCallback =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (destroyed) return@post
                        refreshWifi()
                    }
                }

                override fun onLost(network: Network) {
                    lastCallbackWifiInfo = null
                    mainHandler.post {
                        if (destroyed) return@post
                        refreshWifi()
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        lastCallbackWifiInfo = caps.transportInfo as? android.net.wifi.WifiInfo
                    } else {
                        lastCallbackWifiInfo = null
                    }
                    mainHandler.post {
                        if (destroyed) return@post
                        refreshWifi(caps)
                    }
                }
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (destroyed) return@post
                        refreshWifi()
                    }
                }

                override fun onLost(network: Network) {
                    lastCallbackWifiInfo = null
                    mainHandler.post {
                        if (destroyed) return@post
                        refreshWifi()
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    mainHandler.post {
                        if (destroyed) return@post
                        refreshWifi(caps)
                    }
                }
            }
        }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (destroyed) return
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> parseBatteryIntent(intent)
                BluetoothAdapter.ACTION_STATE_CHANGED,
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    refreshBluetooth()
                    refreshAudioState()
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    refreshBluetooth()
                    handleBluetoothDropped()
                }
                "android.media.VOLUME_CHANGED_ACTION",
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    refreshAudioState()
                }
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> {
                    store.updateRuntime {
                        it.copy(clockTickEpochMin = System.currentTimeMillis() / 60_000L)
                    }
                }
            }
        }
    }

    private val mediaRouteCallback = object : MediaRouter2.RouteCallback() {
        override fun onRoutesAdded(routes: MutableList<MediaRoute2Info>) {
            mainHandler.post {
                if (destroyed) return@post
                refreshAudioState()
            }
        }

        override fun onRoutesRemoved(routes: MutableList<MediaRoute2Info>) {
            mainHandler.post {
                if (destroyed) return@post
                refreshAudioState()
            }
        }

        override fun onRoutesChanged(routes: MutableList<MediaRoute2Info>) {
            mainHandler.post {
                if (destroyed) return@post
                refreshAudioState()
            }
        }
    }

    // Held so stop() can detach it: AppCatalog's listener list is global and outlives
    // activity recreation (locale/layoutDirection config changes rebuild the whole
    // bridge), and an un-removed capture of store+mainHandler would both leak and keep
    // posting catalog bumps into a store with no listeners.
    private val catalogLoadedListener: () -> Unit = {
        mainHandler.post {
            if (destroyed) return@post
            store.updateRuntime { it.copy(appCatalogVersion = it.appCatalogVersion + 1) }
        }
    }

    init {
        // AppCatalog self-initiated background reloads (cold-start prewarm and the
        // main-thread snapshot miss-path) land through here so open sheets re-render
        // with the fresh snapshot instead of staying on a stale/empty catalog.
        AppCatalog.addOnCatalogLoadedListener(catalogLoadedListener)
    }

    fun start() {
        if (destroyed || started) return
        started = true

        EntropicAccessibilityService.onConnectionChanged = accessibilityCallback

        registerSensors()
        refreshAll(isInitial = true)
        skipNextResumeRefresh = true
    }

    // Round-17 M-4: the documented contract is that onForegroundResume()/
    // onForegroundPause() scope the pulse AND the observers to the foreground.
    // Pause used to stop only the 4s pulse: every observer stayed registered, so
    // a HOME launcher — paused most of its life — kept running full app-catalog
    // re-enumerations (with per-entry icon loads) on every Linux provider
    // notifyChange while fully hidden. All sensors now unstack on pause and
    // re-register on resume; the single refresh on resume resyncs whatever
    // changed while hidden.
    private fun registerSensors() {
        if (sensorsRegistered) return
        sensorsRegistered = true

        displayManager.registerDisplayListener(displayListener, mainHandler)
        inputManager.registerInputDeviceListener(inputListener, mainHandler)
        runCatching { connectivityManager.registerDefaultNetworkCallback(networkCallback) }
        runCatching { launcherApps?.registerCallback(launcherAppsCallback, mainHandler) }
        runCatching { audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler) }
        runCatching {
            val pref = RouteDiscoveryPreference.Builder(
                listOf(MediaRoute2Info.FEATURE_LIVE_AUDIO),
                false
            ).build()
            mediaRouter2?.registerRouteCallback({ r -> mainHandler.post(r) }, mediaRouteCallback, pref)
        }
        runCatching {
            val volUri = Settings.System.getUriFor("volume_music")
            if (volUri != null) {
                appCtx.contentResolver.registerContentObserver(
                    volUri,
                    false,
                    volumeSettingsObserver
                )
            }
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        registerSafeReceiver(systemReceiver, filter, exported = false)

        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        registerSafeReceiver(packageReceiver, pkgFilter, exported = false)

        ensureLinuxProviderObserver()
        ensureCastProviderObserver()
    }

    private fun unregisterSensors() {
        if (!sensorsRegistered) return
        sensorsRegistered = false

        runCatching { displayManager.unregisterDisplayListener(displayListener) }
        runCatching { inputManager.unregisterInputDeviceListener(inputListener) }
        runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
        lastCallbackWifiInfo = null
        runCatching { launcherApps?.unregisterCallback(launcherAppsCallback) }
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        runCatching { mediaRouter2?.unregisterRouteCallback(mediaRouteCallback) }
        runCatching { appCtx.contentResolver.unregisterContentObserver(volumeSettingsObserver) }
        if (linuxObserverRegistered) {
            runCatching { appCtx.contentResolver.unregisterContentObserver(linuxProviderObserver) }
            linuxObserverRegistered = false
        }
        if (castObserverRegistered) {
            runCatching { appCtx.contentResolver.unregisterContentObserver(castProviderObserver) }
            castObserverRegistered = false
        }
        runCatching { appCtx.unregisterReceiver(systemReceiver) }
        runCatching { appCtx.unregisterReceiver(packageReceiver) }
    }

    fun onForegroundResume() {
        if (destroyed) return
        if (!started) {
            start()
            skipNextResumeRefresh = false
        } else if (skipNextResumeRefresh) {
            skipNextResumeRefresh = false
        } else {
            registerSensors()
            refreshAll(isInitial = false)
        }
        foregroundActive = true
        mainHandler.removeCallbacks(foregroundPulseRunnable)
        mainHandler.postDelayed(foregroundPulseRunnable, LIVE_PULSE_MS)
    }

    fun onForegroundPause() {
        foregroundActive = false
        mainHandler.removeCallbacks(foregroundPulseRunnable)
        // Round-18 L-3: a package event that raced the pause must not fire its
        // 180ms deferred catalog re-enumeration (probe + full icon-load reload)
        // while fully hidden — the exact work class round-17 M-4 eliminates.
        // Anything dropped here is re-covered by the resume refresh.
        mainHandler.removeCallbacks(catalogRefreshRunnable)
        unregisterSensors()
    }

    fun stop() {
        if (destroyed) return
        destroyed = true
        val wasStarted = started
        started = false
        skipNextResumeRefresh = false
        foregroundActive = false
        mainHandler.removeCallbacks(foregroundPulseRunnable)
        mainHandler.removeCallbacks(catalogRefreshRunnable)
        mainHandler.removeCallbacks(pendingAudioRefreshRunnable)
        mainHandler.removeCallbacks(pendingCastRefreshRunnable)
        AppCatalog.removeOnCatalogLoadedListener(catalogLoadedListener)
        if (EntropicAccessibilityService.onConnectionChanged === accessibilityCallback) {
            EntropicAccessibilityService.onConnectionChanged = null
        }
        if (wasStarted) {
            unregisterSensors()
        }
        synchronized(pendingPrivilegesResults) { pendingPrivilegesResults.clear() }
        runCatching { ioPool.shutdownNow() }
        dropScanPool.shutdown()
        linuxProviderPool.shutdown()
        castProviderPool.shutdown()
        shizukuProbePool.shutdown()
    }

    fun refreshAll(isInitial: Boolean = false) {
        refreshDisplays(isInitial = isInitial)
        refreshPeripherals()
        refreshWifi()
        refreshBluetooth()
        refreshBatterySticky()
        refreshPrivilegesAsync()
        refreshAudioState()
        scanIncomingDropFolder()
        refreshCatalogAndLinuxAsync()
        refreshCastBridgeAsync()
    }

    fun scheduleCatalogRefresh() {
        mainHandler.removeCallbacks(catalogRefreshRunnable)
        mainHandler.postDelayed(catalogRefreshRunnable, 180L)
    }

    fun refreshCatalogAndLinuxAsync() {
        if (destroyed) return
        // Round-17 M-5: the Linux probe runs on the dedicated provider pool and is
        // guarded — when one is still in flight, the catalog load still runs:
        // package events must land regardless of provider health. Round-20 M-3:
        // "in flight" is now bounded by the pool's watchdog (a hung read releases
        // the guard within PROBE_POISON_MS and the executor is swapped), so the
        // fallback path below is a transient state, not a process-lifetime one.
        val linuxToken = linuxProviderPool.tryBegin()
        if (linuxToken == null) {
            runCatching {
                ioPool.execute {
                    // The readFailed tail of the probe path below, minus the probe: the
                    // catalog merges distros from latestSnapshot (last GOOD read) and
                    // bumps the version so open sheets re-render; the store's Linux
                    // fields keep last-good until the in-flight probe completes.
                    AppCatalog.loadLaunchableApps(appCtx, forceReload = true)
                    mainHandler.post {
                        if (!destroyed) {
                            store.updateRuntime { it.copy(appCatalogVersion = it.appCatalogVersion + 1) }
                        }
                    }
                }
            }
            return
        }
        linuxProviderPool.execute(linuxToken) {
            val snap = EntropicLinuxBridge.probeSnapshot(appCtx)
            if (!linuxProviderPool.isTokenValid(linuxToken)) return@execute
            if (snap.installed && !snap.readFailed) {
                // M-2/L-3: schedule the custom+alias icon warm on the dedicated icon
                // pool (never a shared pool — provider reads are unbounded); the
                // store bump below re-renders on the main thread with cache-only binds.
                EntropicLinuxBridge.prewarmDistroIcons(appCtx, snap.deployedDistros)
            }
            if (snap.installed) {
                mainHandler.post {
                    if (destroyed) return@post
                    ensureLinuxProviderObserver()
                }
            }
            // Round-14 L-7: app installs/removals must still land even when the Linux
            // provider read failed — loadLaunchableApps merges distros from
            // latestSnapshot, which a failed probe deliberately left at the last GOOD
            // read, so the catalog side is correct. Only the store's Linux fields keep
            // their last-good values instead of the failed snapshot's empty ones.
            AppCatalog.loadLaunchableApps(appCtx, forceReload = true)
            if (snap.readFailed) {
                // Round-15 R2: the forced reload above already replaced the catalog
                // snapshot (and cleared the negative cache) — an app install/remove
                // that triggered this task must still bump appCatalogVersion so the
                // drawer, search capsule, and workspace signatures re-render. The
                // cold-start prewarm bumps via its listener even on a failed probe;
                // this direct path used to skip it, making "Sync Distros" appear to
                // do nothing while the drawer was open. Only the Linux fields keep
                // their last-good values (unchanged below).
                mainHandler.post {
                    if (destroyed || !linuxProviderPool.isTokenValid(linuxToken)) return@post
                    store.updateRuntime { it.copy(appCatalogVersion = it.appCatalogVersion + 1) }
                }
                return@execute
            }
            mainHandler.post {
                if (destroyed || !linuxProviderPool.isTokenValid(linuxToken)) return@post
                if (store.runtime.entropicDistroSignature != snap.signature) {
                    VectorMaskHelper.clearCache()
                }
                lastLinuxTelemetrySig = snap.telemetrySignature
                store.updateRuntime {
                    it.copy(
                        appCatalogVersion = it.appCatalogVersion + 1,
                        entropicLinuxInstalled = snap.installed,
                        entropicLinuxVersion = snap.versionName,
                        entropicDistros = snap.deployedDistros,
                        runningDistroCount = snap.runningDistros.size,
                        entropicDistroSignature = snap.signature
                    )
                }
            }
        }
    }

    @Volatile
    private var lastLinuxTelemetrySig: String = ""

    fun refreshLinuxBridgeAsync(forceCatalogRefresh: Boolean = false) {
        if (destroyed) return
        // Round-17 M-5: dedicated provider pool + in-flight guard — the pulse fires
        // this every 4s and a hung provider would otherwise pile tasks behind the
        // blocked read. A skipped probe self-heals on the next pulse (or the
        // provider observer, which fires again on the next real change) — and
        // since round-20 M-3 the "in flight" itself is bounded: the pool's
        // watchdog swaps a probe that never returns past PROBE_POISON_MS and
        // releases the guard, so even a wedged provider recovers within 30s
        // instead of latching the skip forever.
        val token = linuxProviderPool.tryBegin() ?: return
        linuxProviderPool.execute(token) {
            doLinuxBridgeRefresh(forceCatalogRefresh, token)
        }
    }

    private fun doLinuxBridgeRefresh(forceCatalogRefresh: Boolean, token: Int) {
            // Round-14 L-7: a failed provider read is UNKNOWN state, not "no distros" —
            // keep last-good store state and last-good latestSnapshot; the observer
            // (ensured when installed) and the next 4s pulse retry. Never flip the
            // rail to bare "Systems" or empty the strip on a transient provider hiccup.
            val snap = EntropicLinuxBridge.probeSnapshot(appCtx)
            if (!linuxProviderPool.isTokenValid(token)) return
            if (snap.readFailed) {
                if (snap.installed) {
                    mainHandler.post {
                        if (destroyed) return@post
                        ensureLinuxProviderObserver()
                    }
                }
                return
            }
            // Compare against the store's APPLIED signature, not latestSnapshot: the
            // catalog prewarm pool can rewrite latestSnapshot between this task's read
            // and its own probe, making a real change look "unchanged" and skipping the
            // store update until the next pulse self-heals it.
            val prevSig = store.runtime.entropicDistroSignature
            val changed = snap.signature != prevSig
            val telemetryChanged = snap.telemetrySignature != lastLinuxTelemetrySig
            if (snap.installed) {
                // M-2/L-3: same prewarm scheduling on the 4s pulse path — steady state
                // is one cheap LruCache probe per distro on the icon pool; only
                // genuinely new URIs/components decode.
                EntropicLinuxBridge.prewarmDistroIcons(appCtx, snap.deployedDistros)
                mainHandler.post {
                    if (destroyed) return@post
                    ensureLinuxProviderObserver()
                }
            }
            if (forceCatalogRefresh || changed) {
                AppCatalog.invalidate()
                AppCatalog.loadLaunchableApps(appCtx, forceReload = true)
            }
            if (forceCatalogRefresh || changed || telemetryChanged || store.runtime.entropicLinuxInstalled != snap.installed) {
                mainHandler.post {
                    if (destroyed || !linuxProviderPool.isTokenValid(token)) return@post
                    if (changed) {
                        VectorMaskHelper.clearCache()
                    }
                    lastLinuxTelemetrySig = snap.telemetrySignature
                    store.updateRuntime {
                        it.copy(
                            appCatalogVersion = if (forceCatalogRefresh || changed) it.appCatalogVersion + 1 else it.appCatalogVersion,
                            entropicLinuxInstalled = snap.installed,
                            entropicLinuxVersion = snap.versionName,
                            entropicDistros = snap.deployedDistros,
                            runningDistroCount = snap.runningDistros.size,
                            entropicDistroSignature = snap.signature
                        )
                    }
                }
            }
    }

    private fun ensureLinuxProviderObserver() {
        // Round-17 M-4: also require the sensing stack — a probe completing after
        // onForegroundPause unregistered its observer must not silently re-register
        // one while the launcher is hidden.
        if (!started || !sensorsRegistered) return
        if (linuxObserverRegistered) return
        if (!EntropicLinuxBridge.isInstalled(appCtx)) return
        val ok = runCatching {
            appCtx.contentResolver.registerContentObserver(
                EntropicLinuxBridge.PROVIDER_DISTROS_URI,
                true,
                linuxProviderObserver
            )
            true
        }.getOrDefault(false)
        if (ok) linuxObserverRegistered = true
    }

    fun refreshCastBridgeAsync() {
        if (destroyed) return
        // Round-17 M-5: dedicated provider pool + in-flight guard, mirroring the
        // Linux side — a hung EntropicCast provider must never stall (or be stalled
        // by) anything else, and the 4s pulse must never queue behind a hang.
        val token = castProviderPool.tryBegin() ?: return
        castProviderPool.execute(token) {
            doCastBridgeRefresh(token)
        }
    }

    private fun doCastBridgeRefresh(token: Int) {
            // Compare against the store's APPLIED signature, not latestSnapshot: the
            // cast dropdown's own 900ms poll rewrites latestSnapshot without ever writing
            // store.runtime, so a refresh task reading it after a poll sees "no change"
            // and the rail pill / 1-tap Stop miss live transitions (the exact twin of
            // the round-5 Linux-side fix).
            val prevSig = store.runtime.castSignature
            val snap = EntropicCastBridge.probeSnapshot(appCtx)
            if (!castProviderPool.isTokenValid(token)) return
            // Round-13 L-5: a failed provider read must not be published — the synthetic
            // IDLE would flip the rail from "Cast · <device>" + Stop to a bare "Cast"
            // on a transient failure. Keep the last GOOD store state; the next pulse
            // retries, and the observer (still ensured below) self-heals real changes.
            if (snap.readFailed) {
                mainHandler.post {
                    if (destroyed) return@post
                    ensureCastProviderObserver()
                }
                return
            }
            val changed = snap.signature != prevSig
            if (snap.installed) {
                mainHandler.post {
                    if (destroyed) return@post
                    ensureCastProviderObserver()
                }
            }
            if (changed || store.runtime.entropicCastInstalled != snap.installed) {
                mainHandler.post {
                    if (destroyed || !castProviderPool.isTokenValid(token)) return@post
                    store.updateRuntime {
                        it.copy(
                            entropicCastInstalled = snap.installed,
                            castPhase = snap.phase,
                            castTargetName = snap.targetName,
                            castSealed = snap.sealed,
                            castSignature = snap.signature
                        )
                    }
                }
            }
    }

    private fun ensureCastProviderObserver() {
        // Round-17 M-4: same sensing-stack gate as the Linux observer.
        if (!started || !sensorsRegistered) return
        if (castObserverRegistered) return
        if (!EntropicCastBridge.isInstalled(appCtx)) return
        val ok = runCatching {
            appCtx.contentResolver.registerContentObserver(
                EntropicCastBridge.PROVIDER_STATE_URI,
                true,
                castProviderObserver
            )
            true
        }.getOrDefault(false)
        if (ok) castObserverRegistered = true
    }

    // ========================================================================
    // DISPLAY & MIRACAST TV-FIRST PROFILE HOOK
    // ========================================================================

    private fun refreshDisplays(
        justAttached: Boolean = false,
        justDetached: Boolean = false,
        isInitial: Boolean = false
    ) {
        val displays = displayManager.displays
        val external = displays.firstOrNull {
            it.displayId != Display.DEFAULT_DISPLAY && it.state != Display.STATE_OFF
        }
        // Round-18 M-1/L-2: PRESENCE (connected at all, any state) is distinct from
        // PROJECTING (connected and on): standby keeps presence but drops
        // projecting. The demote keys on presence (an unplug — including one that
        // happened while paused and is only noticed on resume); the promote keys
        // on first-power-on of a display never seen projecting.
        val present = displays.any { it.displayId != Display.DEFAULT_DISPLAY }
        val projecting = external != null
        val displayName = external?.name ?: ""
        // Round-20 M-1: the presence/seen-projecting memory is PERSISTED in
        // LayoutState (externalDisplayPresent / externalDisplaySeenProjecting) —
        // the round-18/19 bridge-local flags died with the process and with the
        // bridge on config recreation, so a fresh bridge always arrived blank and
        // the isInitial doors below re-applied TV-first/demote over an explicit
        // user choice on every restart. updateLayout's equality skip keeps this
        // write silent unless the observed value actually flips, so the
        // display-event churn (brightness ticks, state changes) notifies nobody.
        val hadExternalDisplay = store.layout.externalDisplayPresent
        val demoteOnPresenceEdge = hadExternalDisplay && !present
        if (hadExternalDisplay != present) {
            store.updateLayout(recordUndo = false) { it.copy(externalDisplayPresent = present) }
        }

        if ((justAttached || isInitial) && projecting) {
            store.updateRuntime {
                it.copy(
                    isProjecting = true,
                    externalDisplayName = displayName,
                    activeAudioSink = if (justAttached) AudioSink.TV else it.activeAudioSink,
                    audioFailSafeTriggered = false
                )
            }
            // TV-first invariant: yield audio cleanly to Miracast on link-up (after isProjecting=true)
            if (justAttached) clearAudioOverridesInternal()
            // Round-20 M-1: promote only a FRESH attach or a display the launcher
            // has NEVER seen projecting (persisted memory). A cold start while
            // projecting over a display the last session already saw projecting
            // must NOT re-promote — the user may have manually chosen PHONE
            // (round-18 L-2's protection, which now survives restarts instead of
            // holding only within one bridge lifetime).
            val seenProjecting = store.layout.externalDisplaySeenProjecting
            if ((justAttached || !seenProjecting) &&
                store.layout.autoSwitchProfiles &&
                store.layout.activeProfile != ScaleProfileMode.TV
            ) {
                store.updateLayout(recordUndo = false) { it.copy(activeProfile = ScaleProfileMode.TV) }
            }
            if (!seenProjecting) {
                store.updateLayout(recordUndo = false) { it.copy(externalDisplaySeenProjecting = true) }
            }
            return
        }

        if (justDetached && !projecting) {
            // Clean slate on a LIVE unplug so the profile never stays stuck in TV.
            // Round-20 M-1: the isInitial sibling of this door is GONE — a cold
            // start with no projecting display now falls through to the edge
            // logic below, which demotes only when a display was previously
            // OBSERVED (persisted presence) instead of unconditionally snapping a
            // manual TV choice on a dongle-less device. The cold-start-after-
            // unplug case still demotes: the pre-death refreshes persisted
            // presence=true, so the edge fires.
            store.updateRuntime {
                it.copy(
                    isProjecting = false,
                    externalDisplayName = "",
                    audioFailSafeTriggered = false
                )
            }
            clearAudioOverridesInternal()
            if (store.layout.autoSwitchProfiles && store.layout.activeProfile != ScaleProfileMode.PHONE) {
                store.updateLayout(recordUndo = false) { it.copy(activeProfile = ScaleProfileMode.PHONE) }
            }
            refreshAudioState()
            if (store.layout.externalDisplaySeenProjecting) {
                store.updateLayout(recordUndo = false) { it.copy(externalDisplaySeenProjecting = false) }
            }
            return
        }

        // Round-17 L-2 + Round-18 M-1/L-2 + Round-20 M-1: a display powered on
        // from standby only fires onDisplayChanged — no attach event — so the
        // profile switches cannot rely on the add/remove branches alone. PROMOTE
        // only on the first power-on of a display never seen projecting (the
        // cold-start standby case — the memory is persisted now); a mid-session
        // standby/wake cycle must NOT re-promote — the user may have manually
        // chosen PHONE while the display was on (round-18 L-2). DEMOTE on the
        // presence falling edge — the external display is GONE entirely — which
        // catches an unplug that happened while the launcher was paused
        // (round-17 M-4 unregistered the display listener, so no onDisplayRemoved
        // fired; the resume refresh lands here) while a standby (present, state
        // OFF) never demotes: no standby/wake flapping. The edge keys on the
        // PERSISTED presence memory (round-19 M-1 made the demote edge-triggered;
        // round-20 M-1 makes the edge survive restarts), so a no-dongle device's
        // display events, resumes, AND cold starts leave a manual TV choice alone
        // — the mirror of the L-2 promote protection above.
        if (projecting && !store.layout.externalDisplaySeenProjecting &&
            store.layout.autoSwitchProfiles &&
            store.layout.activeProfile != ScaleProfileMode.TV
        ) {
            store.updateLayout(recordUndo = false) { it.copy(activeProfile = ScaleProfileMode.TV) }
        }
        if (projecting) {
            if (!store.layout.externalDisplaySeenProjecting) {
                store.updateLayout(recordUndo = false) { it.copy(externalDisplaySeenProjecting = true) }
            }
        } else if (!present) {
            if (store.layout.externalDisplaySeenProjecting) {
                store.updateLayout(recordUndo = false) { it.copy(externalDisplaySeenProjecting = false) }
            }
        }
        store.updateRuntime {
            it.copy(
                isProjecting = projecting,
                externalDisplayName = displayName,
                audioFailSafeTriggered = if (demoteOnPresenceEdge) false else it.audioFailSafeTriggered
            )
        }
        if (demoteOnPresenceEdge) {
            if (store.layout.autoSwitchProfiles && store.layout.activeProfile == ScaleProfileMode.TV) {
                store.updateLayout(recordUndo = false) { it.copy(activeProfile = ScaleProfileMode.PHONE) }
            }
            clearAudioOverridesInternal()
            refreshAudioState()
        }
    }

    // ========================================================================
    // INPUT PERIPHERALS, WI-FI, BLUETOOTH & BATTERY TELEMETRY
    // ========================================================================

    // Round-11 IME discipline: last observed hardware-keyboard presence, for the
    // attach rising edge below. Read/written on the main thread only — every caller
    // of refreshPeripherals arrives via the InputDeviceListener or lifecycle posts.
    private var hardwareKeyboardSeen = false

    private fun refreshPeripherals() {
        var mouse = false
        var keyboard = false
        for (id in inputManager.inputDeviceIds) {
            val dev = inputManager.getInputDevice(id) ?: continue
            if (dev.isVirtual) continue
            if ((dev.sources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) mouse = true
            if (dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) keyboard = true
        }
        store.updateRuntime { it.copy(hasMouse = mouse, hasKeyboard = keyboard) }
        // Round-11 IME discipline: while a hardware keyboard is attached the software
        // keyboard must never display — including one that was legitimately summoned
        // BEFORE the keyboard attached (tapped into the search capsule with the IME
        // up, then the Bluetooth keyboard connects). The rising edge hides it from
        // every window the app owns; the falling edge intentionally does nothing —
        // the keyboard only re-appears through the user's next deliberate tap.
        if (keyboard && !hardwareKeyboardSeen) hideSoftwareKeyboardNow()
        hardwareKeyboardSeen = keyboard
    }

    /**
     * Hides a visible software keyboard from every app-owned window: the activity
     * (search capsule AND the drawer search — the drawer is an in-window overlay,
     * so its editor carries the activity's window token), every modal registered in
     * [ModalDialogRegistry], and the popover / context-menu popup windows. Safe when
     * no window holds a focused editor — hideSoftInputFromWindow is simply a no-op.
     */
    private fun hideSoftwareKeyboardNow() {
        val imm = appCtx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        runCatching {
            (context as? Activity)?.currentFocus?.windowToken?.let {
                imm.hideSoftInputFromWindow(it, 0)
            }
        }
        ModalDialogRegistry.hideSoftInputEverywhere(imm)
        DesktopPopovers.hideSoftInput(imm)
        DesktopContextMenu.hideSoftInput(imm)
    }

    fun refreshWifi(overrideCaps: NetworkCapabilities? = null) {
        val activeNet = connectivityManager.activeNetwork
        val caps = overrideCaps ?: activeNet?.let { connectivityManager.getNetworkCapabilities(it) }
        val connected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        var level = 0
        var ssid = ""
        if (connected) {
            val capsWifiInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                caps?.transportInfo as? android.net.wifi.WifiInfo
            } else null
            val legacyWifiInfo = @Suppress("DEPRECATION") runCatching { wifiManager?.connectionInfo }.getOrNull()
            val cachedCallbackInfo = lastCallbackWifiInfo
            val rssi = listOf(capsWifiInfo?.rssi, cachedCallbackInfo?.rssi, legacyWifiInfo?.rssi)
                .firstOrNull { it != null && it != Int.MIN_VALUE && it > android.net.wifi.WifiInfo.INVALID_RSSI }
                ?: Int.MIN_VALUE
            level = when {
                rssi == Int.MIN_VALUE -> 0
                rssi >= -55 -> 4
                rssi >= -67 -> 3
                rssi >= -78 -> 2
                else -> 1
            }
            val rawSsid = listOf(capsWifiInfo?.ssid, cachedCallbackInfo?.ssid, legacyWifiInfo?.ssid)
                .firstOrNull { !it.isNullOrBlank() && it != "<unknown ssid>" }
                .orEmpty()
            if (rawSsid.isNotBlank() && rawSsid != "<unknown ssid>") {
                ssid = rawSsid.trim('"')
            }
        }
        store.updateRuntime {
            it.copy(wifiConnected = connected, wifiLevel = level, wifiSsid = ssid)
        }
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appCtx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun refreshBluetooth() {
        val adapter = bluetoothManager?.adapter
        val enabled = adapter?.isEnabled == true

        if (!enabled) {
            store.updateRuntime {
                it.copy(
                    bluetoothEnabled = false,
                    connectedBtDevices = emptyList(),
                    pairedBtDevices = emptyList()
                )
            }
            return
        }

        // Pull active BT audio devices without requiring extra runtime grants. This
        // half reads the audio manager's local device cache and stays on the caller's
        // thread; only the display names are captured here.
        val audioBtNames = mutableListOf<String>()
        val audioDevices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        audioDevices.forEach { dev ->
            val isBt = dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                // Round-7 L-7: named constant under the API 31 guard (mirrors
                // classifyRoute's style) instead of the magic 26 literal — the
                // constant is a compile-time inlined int, so this is runtime-safe
                // on API 30 where the type can never be reported anyway.
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            if (isBt) {
                val label = dev.productName?.toString()?.trim().orEmpty()
                if (label.isNotBlank() && !audioBtNames.contains(label)) {
                    audioBtNames.add(label)
                }
            }
        }

        // Round-16 F1: the bonded-set enumeration is a synchronous Bluetooth-stack
        // binder round-trip — it used to run on the caller's thread (the UI thread
        // for every BT broadcast, audio-callback path, and tray click; twice per
        // click counting getPairedBluetoothDevices). It now runs on this bridge's
        // ioPool and lands through the store like every other telemetry consumer.
        if (destroyed) return
        runCatching {
            ioPool.execute {
                val bondedPermitted = hasBluetoothConnectPermission()
                val bondedDevices = if (bondedPermitted) {
                    runCatching {
                        @Suppress("MissingPermission")
                        adapter?.bondedDevices.orEmpty()
                    }.getOrDefault(emptySet())
                } else emptySet()
                val bondedLowerNames = bondedDevices.mapNotNull { dev ->
                    runCatching {
                        @Suppress("MissingPermission")
                        dev.name?.trim()?.lowercase(java.util.Locale.ROOT)
                    }.getOrNull()
                }.toSet()
                // The paired list the Bluetooth popover renders from the store — a
                // nameless bonded device falls back to its address so the row stays
                // visible (the deleted getPairedBluetoothDevices' display contract).
                val pairedNames = bondedDevices.mapNotNull { dev ->
                    runCatching {
                        @Suppress("MissingPermission")
                        dev.name?.trim()?.takeIf { it.isNotBlank() } ?: dev.address
                    }.getOrNull()
                }

                val connectedNames = audioBtNames.toMutableList()
                // Pull active Bluetooth HID peripherals (mouse/keyboard) matched against bonded BT devices
                if (bondedPermitted) {
                    for (id in inputManager.inputDeviceIds) {
                        val dev = inputManager.getInputDevice(id) ?: continue
                        if (dev.isVirtual || !dev.isExternal) continue
                        val n = dev.name?.trim().orEmpty()
                        if (n.isNotBlank() && bondedLowerNames.contains(n.lowercase(java.util.Locale.ROOT)) && !connectedNames.contains(n)) {
                            connectedNames.add(n)
                        }
                    }
                }
            // Round-17 L-4: evaluate the adapter state INSIDE the posted lambda —
            // when the post actually runs. Capturing it at ioPool task time (as the
            // r16 F1 comment described) left a window where the BT-off broadcast
            // published disabled state first and this post then republished stale
            // enabled=true data over it. One lightweight boolean binder read on the
            // main thread per refresh; the heavy bonded-set enumeration stays on
            // the ioPool.
            mainHandler.post {
                if (destroyed) return@post
                val stillEnabled = adapter?.isEnabled == true
                store.updateRuntime {
                    it.copy(
                        bluetoothEnabled = stillEnabled,
                        connectedBtDevices = if (stillEnabled) connectedNames else emptyList(),
                        pairedBtDevices = if (stillEnabled) pairedNames else emptyList()
                    )
                }
            }
            }
        }
    }

    private fun refreshBatterySticky() {
        val intent = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent != null) parseBatteryIntent(intent)
    }

    private fun parseBatteryIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else store.runtime.batteryPct
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) > 0
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val tempC = tempTenths / 10f

        store.updateRuntime {
            it.copy(batteryPct = pct, isCharging = plugged, batteryTempC = tempC)
        }
    }

    // ========================================================================
    // SHIZUKU DETECTION, MEDIA_ROUTING_CONTROL GRANT & TV/BT/PC AUDIO ROUTER
    // ========================================================================

    fun findInstalledShizukuPackage(): String? {
        val candidates = listOf("moe.shizuku.privileged.api", "com.thedjchi.shizuku")
        val pm = appCtx.packageManager
        return candidates.firstOrNull { pkg ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
            }.isSuccess
        }
    }

    fun isShizukuServiceAlive(shizukuPackage: String? = null): Boolean {
        // Round-14 L-10: callers that already resolved the package pass it in — the old
        // always-resolve made every privilege probe resolve Shizuku twice (up to 4 binder
        // round-trips where 2 suffice).
        val pkg = shizukuPackage ?: findInstalledShizukuPackage() ?: return false
        return runCatching {
            val uri = Uri.parse("content://$pkg.shizuku")
            val reply = appCtx.contentResolver.call(uri, "getBinder", null, null) ?: return@runCatching false
            val binder = reply.getBinder("moe.shizuku.privileged.api.intent.extra.BINDER")
                ?: reply.getBinder("binder")
            binder != null && binder.isBinderAlive
        }.getOrDefault(false)
    }

    fun hasMediaRoutingGrant(): Boolean {
        val permGranted = appCtx.checkSelfPermission("android.permission.MEDIA_ROUTING_CONTROL") ==
            PackageManager.PERMISSION_GRANTED
        if (permGranted) return true

        val appOps = appCtx.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        return runCatching {
            val mode = appOps.unsafeCheckOpNoThrow(
                "android:media_routing_control",
                Process.myUid(),
                appCtx.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    fun grantCommandText(): String =
        "cmd appops set ${appCtx.packageName} MEDIA_ROUTING_CONTROL allow"

    fun copyGrantCommandToClipboard(): String {
        val cmd = grantCommandText()
        val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("EntropicUI Audio Grant", cmd))
        return cmd
    }

    /**
     * Off-main-thread privilege probe for EVERY UI path (popover opens, resume sweeps,
     * the audio wizard, sink taps). isShizukuServiceAlive() performs a synchronous
     * binder round-trip to the Shizuku provider with no timeout, which can stall the
     * caller when Shizuku is slow or not running — so no main-thread path may block on
     * it. (Round-9 L-2 removed the last synchronous user, selectAudioSink, and with it
     * the sync-only refreshPrivileges variant.)
     */
    // Round-20 M-5: result callbacks for refreshPrivilegesAsync callers that
    // must hear from the probe itself. The audio wizard's Verify Grant button
    // used to wait on a store listener that never fires when the probe returns
    // UNCHANGED state (updateRuntime's equality skip skips notifyListeners) —
    // the button looked dead on the exact "common case" path (tapping Verify
    // before the grant is active), and any unrelated store write in the window
    // fired the listener and popped the toast with PRE-probe state (a false
    // "not active yet" after a real grant). A callback registered while a probe
    // is in flight is drained by THAT probe's result post. Main-thread only:
    // callers are UI taps/renders; the drain runs in the probe's main-thread
    // result post (and on pool poison, with pre-probe state, via onPoisoned).
    private val pendingPrivilegesResults = ArrayList<() -> Unit>()
    @Volatile private var activePrivilegeProbeGen: Int = 0

    private fun drainPrivilegesResultCallbacks() {
        val toRun = synchronized(pendingPrivilegesResults) {
            if (pendingPrivilegesResults.isEmpty()) return
            ArrayList(pendingPrivilegesResults).also { pendingPrivilegesResults.clear() }
        }
        for (cb in toRun) {
            runCatching { cb() }
        }
    }

    fun refreshPrivilegesAsync(onResult: (() -> Unit)? = null) {
        if (destroyed) return
        // Round-19 M-3: dedicated guarded pool (see shizukuProbePool) — this used
        // to share ioPool with BT enumeration, the drop shelf, and the catalog
        // load, so a hung Shizuku stalled all of them. A probe arriving while one
        // is in flight simply skips; the next retry is the 12s pulse arm below
        // (round-20 M-3), a popover open, or a resume sweep. Since round-20 M-3
        // the in-flight state is bounded by the pool's watchdog: a probe that
        // never returns releases the guard within PROBE_POISON_MS and the
        // executor is swapped.
        val token = synchronized(pendingPrivilegesResults) {
            if (onResult != null) pendingPrivilegesResults.add(onResult)
            shizukuProbePool.tryBegin()?.also { activePrivilegeProbeGen = it }
        } ?: return
        shizukuProbePool.execute(token) {
            val granted = hasMediaRoutingGrant()
            val shizukuPkg = findInstalledShizukuPackage()
            val shizukuInstalled = shizukuPkg != null
            val shizukuAlive = isShizukuServiceAlive(shizukuPkg)
            val a11yAlive = EntropicAccessibilityService.isConnected()
            mainHandler.post {
                if (destroyed) return@post
                // Only publish & drain if no newer probe has superseded this generation,
                // so a stale queued post can't overwrite newer state or consume its callbacks.
                if (token == activePrivilegeProbeGen && shizukuProbePool.isTokenValid(token)) {
                    store.updateRuntime {
                        it.copy(
                            userAudioGranted = granted,
                            shizukuRunning = shizukuAlive,
                            shizukuInstalled = shizukuInstalled,
                            accessibilityActive = a11yAlive
                        )
                    }
                    drainPrivilegesResultCallbacks()
                }
            }
        }
    }

    fun currentAudioBadge(): AudioBadgeState {
        val mode = store.layout.audioMode
        val rt = store.runtime
        return if (mode == AudioRoutingMode.USER_ROUTES && rt.userAudioGranted && !rt.audioFailSafeTriggered) {
            AudioBadgeState.GREEN_ACTIVE
        } else {
            AudioBadgeState.RED_DENIED
        }
    }

    private var lastNonZeroVolumeStep: Int = -1

    fun refreshAudioState() {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (curVol > 0) lastNonZeroVolumeStep = curVol
        val pct = kotlin.math.round((curVol * 100f) / maxVol).toInt().coerceIn(0, 100)
        val muted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC) || curVol == 0
        val detectedSink = detectCurrentAudioSink()

        store.updateRuntime {
            it.copy(
                volumePct = pct,
                isMuted = muted,
                activeAudioSink = detectedSink
            )
        }
    }

    private fun detectCurrentAudioSink(): AudioSink {
        val mr = mediaRouter2
        if (mr != null) {
            val selected = runCatching { mr.systemController.selectedRoutes }.getOrDefault(emptyList())
            for (route in selected) {
                classifyRoute(route)?.let { return it }
            }
        }
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val hasSubmix = outputs.any {
            it.type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX || it.type == AudioDeviceInfo.TYPE_HDMI
        }
        val hasBt = outputs.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) // L-7: was magic 26
        }
        return when {
            store.runtime.isProjecting && hasSubmix -> AudioSink.TV
            hasBt -> AudioSink.BT
            else -> AudioSink.PC
        }
    }

    private fun classifyRoute(route: MediaRoute2Info): AudioSink? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            when (route.type) {
                MediaRoute2Info.TYPE_REMOTE_TV,
                MediaRoute2Info.TYPE_HDMI,
                MediaRoute2Info.TYPE_REMOTE_AUDIO_VIDEO_RECEIVER -> return AudioSink.TV
                MediaRoute2Info.TYPE_BLUETOOTH_A2DP,
                MediaRoute2Info.TYPE_BLE_HEADSET,
                MediaRoute2Info.TYPE_HEARING_AID -> return AudioSink.BT
                MediaRoute2Info.TYPE_BUILTIN_SPEAKER,
                MediaRoute2Info.TYPE_WIRED_HEADPHONES,
                MediaRoute2Info.TYPE_WIRED_HEADSET,
                MediaRoute2Info.TYPE_USB_HEADSET,
                MediaRoute2Info.TYPE_USB_DEVICE -> return AudioSink.PC
            }
        }
        // Label heuristics (pre-34 devices, plus untyped 34+ routes). Order matters:
        // Bluetooth products routinely embed "wireless"/"headset"/"phone" in their names
        // ("…Wireless Earbuds", "BT Headphones"), which the old TV-first ordering swallowed
        // — classifying a connected BT route as TV made selectAudioSink(BT) fail and the
        // TV fail-safe forcibly reroute audio away from the user's headphones. Wired/USB
        // tokens are checked first for the same reason against the BT "headset" keyword,
        // and "headphone" must beat the PC tier's "phone" substring the same way.
        val label = (route.name?.toString().orEmpty() + " " + route.id)
            .lowercase(java.util.Locale.ROOT)
            .replace('_', ' ')
            .replace('-', ' ')
        fun hasToken(pattern: String): Boolean = Regex(pattern).containsMatchIn(label)
        return when {
            hasToken("""\b(usb|wired)\b""") -> AudioSink.PC
            hasToken("""\b(bluetooth|a2dp|headset|headphones?|buds|earbuds?)\b""") -> AudioSink.BT
            hasToken("""\b(miracast|cast|tv|hdmi|submix)\b""") || label.contains("wireless display") -> AudioSink.TV
            hasToken("""\b(speaker|phone|device|builtin|default)\b""") -> AudioSink.PC
            else -> null
        }
    }

    fun setVolumePct(pct: Int) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = kotlin.math.round((pct.coerceIn(0, 100) / 100f) * maxVol).toInt().coerceIn(0, maxVol)
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }
        refreshAudioState()
    }

    fun adjustVolumeStep(deltaSteps: Int) {
        if (deltaSteps == 0) return
        val dir = if (deltaSteps > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        runCatching {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
        }
        refreshAudioState()
    }

    fun toggleMute() {
        val wasMuted = store.runtime.isMuted
        val dir = if (wasMuted) AudioManager.ADJUST_UNMUTE else AudioManager.ADJUST_MUTE
        runCatching {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
            if (wasMuted && audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val restoreStep = lastNonZeroVolumeStep.takeIf { it in 1..maxVol }
                    ?: (maxVol / 4).coerceAtLeast(1)
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, restoreStep, 0)
            }
        }
        refreshAudioState()
    }

    /**
     * Switches system output across TV, BT, and PC when User Routes Audio is active & granted.
     * Enforces TV-first fail-safe: any error immediately yields routing back to TV.
     *
     * Round-9 L-2: the privilege probe must stay off the UI thread —
     * isShizukuServiceAlive() is a synchronous, timeout-less binder round-trip
     * into the Shizuku provider, and this is a UI-tap entry point (volume
     * popover sink buttons), so a hung provider must never ANR the tap.
     * Round-19 M-3: the probe runs on the dedicated guarded shizukuProbePool —
     * it used to share ioPool with BT enumeration, the drop shelf, and the
     * catalog load, so a hung Shizuku wedged all of them AND queued this
     * switch behind the wedge forever (INITIATED, then nothing). A tap while a
     * probe is in flight now skips honestly with a retry toast instead of
     * queueing behind a possible hang. Round-20 M-3 bounds the wait: the pool's
     * watchdog releases a never-returning probe's guard within PROBE_POISON_MS
     * and swaps the executor, so the retry toast is transient even against a
     * wedged Shizuku. The switch re-validates mode + grant on the main thread
     * with the probe's fresh results before applying the route. Returns whether
     * a switch was INITIATED; the outcome (fail-safe + toast) surfaces
     * asynchronously.
     */
    fun selectAudioSink(target: AudioSink): Boolean {
        if (store.layout.audioMode != AudioRoutingMode.USER_ROUTES) {
            Toast.makeText(context, "Switch to User Routes Audio in Settings first", Toast.LENGTH_SHORT).show()
            return false
        }
        // Round-19 M-3: guarded like refreshPrivilegesAsync (see shizukuProbePool).
        val token = synchronized(pendingPrivilegesResults) {
            shizukuProbePool.tryBegin()?.also { activePrivilegeProbeGen = it }
        }
        if (token == null) {
            Toast.makeText(context, "Audio check still in progress — try again in a moment", Toast.LENGTH_SHORT).show()
            return false
        }
        shizukuProbePool.execute(token) {
            val granted = hasMediaRoutingGrant()
            val shizukuPkg = findInstalledShizukuPackage()
            val shizukuInstalled = shizukuPkg != null
            val shizukuAlive = isShizukuServiceAlive(shizukuPkg)
            val a11yAlive = EntropicAccessibilityService.isConnected()
            mainHandler.post {
                if (destroyed) return@post
                if (token != activePrivilegeProbeGen || !shizukuProbePool.isTokenValid(token)) return@post
                store.updateRuntime {
                    it.copy(
                        userAudioGranted = granted,
                        shizukuRunning = shizukuAlive,
                        shizukuInstalled = shizukuInstalled,
                        accessibilityActive = a11yAlive
                    )
                }
                drainPrivilegesResultCallbacks()
                // Re-validate with fresh state: mode may have changed while the probe
                // was in flight (the popover is already dismissed on tap).
                if (store.layout.audioMode != AudioRoutingMode.USER_ROUTES) {
                    Toast.makeText(context, "Switch to User Routes Audio in Settings first", Toast.LENGTH_SHORT).show()
                    return@post
                }
                if (!store.runtime.userAudioGranted) {
                    store.updateRuntime { it.copy(audioFailSafeTriggered = true) }
                    Toast.makeText(context, "Run Audio Setup grant in Settings first", Toast.LENGTH_SHORT).show()
                    return@post
                }
                performAudioSinkSwitch(target)
            }
        }
        return true
    }

    private fun performAudioSinkSwitch(target: AudioSink) {
        if (destroyed) return
        val mr = mediaRouter2
        val switched = runCatching {
            when (target) {
                AudioSink.TV -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        runCatching { audioManager.clearCommunicationDevice() }
                    }
                    val tvRoute = mr?.routes?.firstOrNull { classifyRoute(it) == AudioSink.TV }
                        ?: error("No TV / display audio route available")
                    mr.transferTo(tvRoute)
                    true
                }
                AudioSink.BT -> {
                    val btRoute = mr?.routes?.firstOrNull { classifyRoute(it) == AudioSink.BT }
                        ?: error("No connected Bluetooth audio route")
                    mr.transferTo(btRoute)
                    true
                }
                AudioSink.PC -> {
                    val pcRoute = mr?.routes?.firstOrNull { classifyRoute(it) == AudioSink.PC }
                        ?: error("Built-in speaker route unavailable")
                    mr.transferTo(pcRoute)
                    true
                }
            }
        }.getOrElse { err ->
            // TV-First Fail-Safe: never leave Wireless Projection stranded silent
            clearAudioOverridesInternal()
            store.updateRuntime {
                it.copy(
                    audioFailSafeTriggered = true,
                    activeAudioSink = if (it.isProjecting) AudioSink.TV else AudioSink.PC
                )
            }
            Toast.makeText(
                context,
                err.message ?: "Route failed — yielded to TV",
                Toast.LENGTH_SHORT
            ).show()
            false
        }

        if (switched) {
            store.updateRuntime {
                it.copy(activeAudioSink = target, audioFailSafeTriggered = false)
            }
            mainHandler.removeCallbacks(pendingAudioRefreshRunnable)
            mainHandler.postDelayed(pendingAudioRefreshRunnable, 250L)
        }
    }

    fun resetAudioRoute() {
        clearAudioOverridesInternal()
        store.updateRuntime {
            it.copy(
                audioFailSafeTriggered = false,
                activeAudioSink = if (it.isProjecting) AudioSink.TV else detectCurrentAudioSink()
            )
        }
        // Async: this path needs no synchronous privilege result (the tray badge refresh
        // arrives via the store once the IO probe lands), so never block the UI thread on
        // the Shizuku binder round-trip here.
        refreshPrivilegesAsync()
        refreshAudioState()
        Toast.makeText(context, "Audio route reset to system default", Toast.LENGTH_SHORT).show()
    }

    private fun handleBluetoothDropped() {
        if (store.runtime.isProjecting && store.runtime.activeAudioSink == AudioSink.BT) {
            clearAudioOverridesInternal()
            store.updateRuntime {
                it.copy(
                    activeAudioSink = AudioSink.TV,
                    audioFailSafeTriggered = true
                )
            }
        } else {
            refreshAudioState()
        }
    }

    private fun clearAudioOverridesInternal() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        }
        val mr = mediaRouter2
        if (mr != null && store.runtime.isProjecting) {
            val tvRoute = runCatching {
                mr.routes.firstOrNull { classifyRoute(it) == AudioSink.TV }
            }.getOrNull()
            if (tvRoute != null) {
                runCatching { mr.transferTo(tvRoute) }
            }
        }
    }

    // ========================================================================
    // SYSTEM PANELS & POWER CONTROLLER (SLEEP / RESTART / SHUTDOWN)
    // ========================================================================

    fun openCastSurface() {
        if (!EntropicCastBridge.openPicker(appCtx)) {
            openCastSettings()
        }
    }

    fun stopActiveCast() {
        if (destroyed) return
        EntropicCastBridge.stopActiveCast(appCtx)
        mainHandler.removeCallbacks(pendingCastRefreshRunnable)
        mainHandler.postDelayed(pendingCastRefreshRunnable, 250L)
    }

    fun openCastSettings() {
        launchFirstAvailable(
            Intent(Settings.ACTION_CAST_SETTINGS),
            Intent("android.settings.WIFI_DISPLAY_SETTINGS"),
            Intent(Settings.ACTION_DISPLAY_SETTINGS)
        )
    }

    fun openInternetPanel() {
        launchFirstAvailable(
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY),
            Intent(Settings.ACTION_WIFI_SETTINGS)
        )
    }

    fun openBluetoothSettings() {
        launchFirstAvailable(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    fun openVolumePanel() {
        launchFirstAvailable(
            Intent(Settings.Panel.ACTION_VOLUME),
            Intent(Settings.ACTION_SOUND_SETTINGS)
        )
    }

    fun openDeveloperSettings() {
        launchFirstAvailable(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
        )
    }

    fun openAccessibilitySettings() {
        launchFirstAvailable(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    fun openHomeSettings() {
        launchFirstAvailable(Intent(Settings.ACTION_HOME_SETTINGS))
    }

    fun openHonorAppLaunchGuard() {
        val honorStartup = Intent().apply {
            setClassName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
        }
        val honorFallback = Intent().apply {
            setClassName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
        }
        launchFirstAvailable(
            honorFallback,
            honorStartup,
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_SETTINGS)
        )
    }

    fun openShizukuApp(): Boolean {
        val pkg = findInstalledShizukuPackage() ?: return false
        val intent = appCtx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    fun openShellAppOrShizuku(): Boolean {
        val shells = listOf("in.sunilpaulmathew.ashell", "com.termux", "moe.shizuku.privileged.api", "com.thedjchi.shizuku")
        for (pkg in shells) {
            val intent = appCtx.packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) return true
            }
        }
        return false
    }

    fun executePower(action: PowerAction, onNeedAccessibility: () -> Unit) {
        if (!EntropicAccessibilityService.isConnected()) {
            onNeedAccessibility()
            return
        }
        when (action) {
            PowerAction.SLEEP -> {
                if (!EntropicAccessibilityService.performSleep()) onNeedAccessibility()
            }
            PowerAction.RESTART, PowerAction.SHUTDOWN -> {
                // Opens the native hardware Power Button menu directly on screen
                if (!EntropicAccessibilityService.performPowerDialog()) onNeedAccessibility()
            }
        }
    }

    fun openRecents(onNeedAccessibility: () -> Unit) {
        if (!EntropicAccessibilityService.performRecents()) {
            onNeedAccessibility()
        }
    }

    // ========================================================================
    // INCOMING DROP SHELF (A27 QUICKSHARE / DOWNLOAD APK WATCHER)
    // ========================================================================

    fun scanIncomingDropFolder() {
        val uriStr = store.layout.dropFolderUri
        if (uriStr.isBlank()) {
            store.updateRuntime { it.copy(latestDropApkName = "", latestDropApkUri = "") }
            return
        }
        // Round-20 M-4: guarded pool (see dropScanPool) — was an unguarded
        // ioPool.execute.
        val token = dropScanPool.tryBegin() ?: return
        dropScanPool.execute(token) {
            val found = runCatching {
                val treeUri = Uri.parse(uriStr)
                val docId = DocumentsContract.getTreeDocumentId(treeUri)
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                val cols = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                )
                var newestName = ""
                var newestDocId = ""
                var newestTs = 0L
                val cutoff = System.currentTimeMillis() - (48L * 3600L * 1000L)

                appCtx.contentResolver.query(childrenUri, cols, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (idIdx < 0 || nameIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(idIdx) ?: continue
                        val name = cursor.getString(nameIdx) ?: continue
                        val modified = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                        if (name.endsWith(".apk", ignoreCase = true) && modified >= cutoff && modified > newestTs) {
                            newestTs = modified
                            newestName = name
                            newestDocId = id
                        }
                    }
                }
                if (newestDocId.isNotBlank()) {
                    val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, newestDocId)
                    Triple(newestName, fileUri.toString(), newestTs)
                } else {
                    Triple("", "", 0L)
                }
            }.getOrDefault(Triple("", "", 0L))

            if (!dropScanPool.isTokenValid(token)) return@execute
            mainHandler.post {
                if (destroyed || !dropScanPool.isTokenValid(token) || store.layout.dropFolderUri != uriStr) return@post
                // Suppression is decided on the main thread against the live dismissed
                // state so a dismissal racing this scan can't resurrect the chip: the
                // same DOCUMENT (name + URI) with an mtime not newer than the dismissal
                // stays hidden; anything else (a re-dropped file, a replaced-in-place
                // document) re-shows.
                val suppressed = found.first.isNotBlank() &&
                    found.first == dismissedDropName &&
                    found.second == dismissedDropUri &&
                    found.third <= dismissedDropAtMs
                if (!suppressed && found.first.isNotBlank()) {
                    latestFoundDropMtimeMs = found.third
                }
                val name = if (suppressed) "" else found.first
                val fileUri = if (suppressed) "" else found.second
                store.updateRuntime {
                    it.copy(latestDropApkName = name, latestDropApkUri = fileUri)
                }
            }
        }
    }

    fun dismissCurrentDrop() {
        dismissedDropName = store.runtime.latestDropApkName
        dismissedDropUri = store.runtime.latestDropApkUri
        dismissedDropAtMs = if (latestFoundDropMtimeMs > 0L) latestFoundDropMtimeMs else System.currentTimeMillis()
        store.updateRuntime { it.copy(latestDropApkName = "", latestDropApkUri = "") }
    }

    fun installDropApk() {
        val uriStr = store.runtime.latestDropApkUri
        if (uriStr.isBlank()) return
        // The "Install unknown apps" special access is off by default even though
        // REQUEST_INSTALL_PACKAGES is declared — without it the system installer just
        // dead-ends. Route the user to the grant screen instead of failing silently.
        val canInstall = runCatching {
            appCtx.packageManager.canRequestPackageInstalls()
        }.getOrDefault(false)
        if (!canInstall) {
            Toast.makeText(
                context,
                "Allow EntropicUI to install unknown apps first, then tap Install again",
                Toast.LENGTH_LONG
            ).show()
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .setData(Uri.parse("package:${appCtx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriStr), "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, "Unable to launch APK installer", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchFirstAvailable(vararg intents: Intent) {
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) return
        }
    }

    private fun registerSafeReceiver(
        receiver: BroadcastReceiver,
        filter: IntentFilter,
        exported: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val flag = if (exported) Context.RECEIVER_EXPORTED else Context.RECEIVER_NOT_EXPORTED
            appCtx.registerReceiver(receiver, filter, flag)
        } else {
            @Suppress("DEPRECATION")
            appCtx.registerReceiver(receiver, filter)
        }
    }

    companion object {
        private const val LIVE_PULSE_MS = 4_000L
    }
}
