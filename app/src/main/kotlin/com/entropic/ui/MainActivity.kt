package com.entropic.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainActivity : Activity() {

    private sealed class PendingImageTarget {
        object CanvasWallpaper : PendingImageTarget()
        data class Tile(val r: Int, val c: Int, val sr: Int?, val sc: Int?) : PendingImageTarget()
    }

    private lateinit var store: EntropicStore
    private lateinit var hardware: HardwareBridge

    private lateinit var rootFrame: FrameLayout
    private lateinit var canvasWallpaperView: ImageView
    private lateinit var canvasDimView: View
    private lateinit var shellContainer: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var topBarRule: View
    private lateinit var band2Stage: FrameLayout
    private lateinit var bodyContainer: LinearLayout
    private lateinit var workspaceContainer: LinearLayout
    private lateinit var dockHolder: FrameLayout
    private lateinit var dockHoverLabel: TextView

    private lateinit var searchOverlay: SearchCapsuleOverlay
    private lateinit var appDrawerOverlay: AppDrawerOverlay
    private lateinit var targetHighlightOverlay: TargetHighlightOverlay
    private lateinit var settingsOverlay: SettingsDrawerOverlay

    // Live view references for target highlighting, in-place telemetry & Search AABB collision solver
    private var clockAnchorView: View? = null
    private var settingsGearView: View? = null
    private var activeDockView: View? = null
    private val trayIconViews = ArrayList<View>()
    private val heroTileViews = ArrayList<View>()
    private val subTileViews = ArrayList<View>()

    // Live in-place telemetry handles (prevents topBar flicker & preserves hover on sensor ticks)
    private var volumeGlyphRef: GlyphDrawable? = null
    private var volumeBtnRef: View? = null
    private var btGlyphRef: GlyphDrawable? = null
    private var btBtnRef: View? = null
    private var wifiGlyphRef: GlyphDrawable? = null
    private var wifiBtnRef: View? = null
    private var batteryGlyphRef: GlyphDrawable? = null
    private var batteryIconRef: View? = null
    private var batteryTextRef: TextView? = null

    private var lastCanvasSig = ""
    private var lastTopBarSig = ""
    private var lastWorkspaceSig = ""
    private var lastShellW = -1
    private var lastShellH = -1

    // Latest system bar + display cutout insets (per-edge), written by the insets listener.
    // renderDirtyLayers() re-applies max(insets, tvOverscan) so TV overscan can never
    // clobber the targetSdk 36 edge-to-edge safe padding between window events.
    private var cachedShellInsets = Insets.NONE
    private var preDrawSyncListener: ViewTreeObserver.OnPreDrawListener? = null
    private var backInvokedCallback: OnBackInvokedCallback? = null

    private var pendingImageTarget: PendingImageTarget? = null
    private var firstLaunchChecked = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val clockTick = object : Runnable {
        override fun run() {
            updateClockText()
            scheduleNextClockTick()
        }
    }

    private fun scheduleNextClockTick() {
        mainHandler.removeCallbacks(clockTick)
        val now = System.currentTimeMillis()
        val delayMs = (60_000L - (now % 60_000L) + 120L).coerceIn(250L, 60_200L)
        mainHandler.postDelayed(clockTick, delayMs)
    }

    private val storeListener: () -> Unit = {
        renderDirtyLayers()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Warm the launcher catalog on a background thread before anything can open the
        // app drawer / pickers on the UI thread (avoids cold-start main-thread package
        // enumeration when the drawer is opened immediately after launch).
        AppCatalog.prewarm(this)

        store = EntropicStore(this)
        hardware = HardwareBridge(this, store)

        // r11 L-3: the activity can be killed mid-SAF-pick (memory pressure on the
        // backgrounded task) and recreated with the result still delivered — restore
        // the pending target or the completed image pick is silently dropped.
        savedInstanceState?.getString("pendingImgTarget")?.let { raw ->
            pendingImageTarget = decodePendingImageTarget(raw)
        }

        buildRootHierarchy()
        applyImmersiveMode()
        registerBackGuard()

        store.addListener(storeListener)
        hardware.start()
        renderDirtyLayers(forceAll = true)
        requestRuntimePermissionsIfNeeded()

        if (!store.layout.firstLaunchDone && !firstLaunchChecked) {
            firstLaunchChecked = true
            firstLaunchWizardPending = true
        }
    }

    private var firstLaunchWizardPending = false
    private val firstLaunchWizardRunnable = Runnable {
        if (!isFinishing && !isDestroyed && isActivityResumed && !store.layout.firstLaunchDone) {
            firstLaunchWizardPending = false
            openAudioWizard(isFirstLaunch = true)
        }
    }
    private var isActivityResumed = false

    private fun requestRuntimePermissionsIfNeeded() {
        val needed = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                needed.add(android.Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        // NOTE: POST_NOTIFICATIONS is deliberately NOT requested — EntropicUI never posts
        // notifications (the NotificationListenerService bridge needs no such grant), so
        // prompting for it would just be a scary, pointless dialog at first launch.
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            needed.add(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_RUNTIME_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RUNTIME_PERMISSIONS) {
            hardware.refreshBluetooth()
            hardware.refreshWifi()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        applyImmersiveMode()
        hardware.onForegroundResume()
        // The notification-bridge grant may have changed while another activity
        // (Notification access settings) was on top; drop the drawer's cached bit.
        settingsOverlay.refreshNotificationBridgeCache()
        updateClockText()
        scheduleNextClockTick()
        syncGeometryOverlays()
        if (firstLaunchWizardPending && !store.layout.firstLaunchDone) {
            mainHandler.removeCallbacks(firstLaunchWizardRunnable)
            mainHandler.postDelayed(firstLaunchWizardRunnable, 350L)
        }
    }

    override fun onPause() {
        super.onPause()
        isActivityResumed = false
        mainHandler.removeCallbacks(firstLaunchWizardRunnable)
        mainHandler.removeCallbacks(clockTick)
        hardware.onForegroundPause()
        DesktopContextMenu.dismiss()
        DesktopPopovers.dismiss()
        store.flushNow()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        DesktopContextMenu.dismiss()
        DesktopPopovers.dismiss()
        searchOverlay.handleEscape()
        if (appDrawerOverlay.isOpen) appDrawerOverlay.close()
        if (settingsOverlay.isDrawerOpen) settingsOverlay.close()
        // Round-10 L-1: HOME means "give me the desktop" — the dismissals above closed
        // every in-window overlay but left the modal dialogs (pickers, audio wizard,
        // Theme Studio, JSON editors, confirms) covering it, inconsistent with the
        // back/escape stack and with this intent's own meaning. Dismissing here runs
        // the dismiss listeners too — pickers detach their global catalog listeners
        // and the studio reverts cleanly — the same teardown the destroy path enjoys.
        ModalDialogRegistry.dismissAll()
    }

    override fun onDestroy() {
        isActivityResumed = false
        mainHandler.removeCallbacksAndMessages(null)
        preDrawSyncListener?.let { listener ->
            if (::rootFrame.isInitialized && rootFrame.viewTreeObserver.isAlive) {
                rootFrame.viewTreeObserver.removeOnPreDrawListener(listener)
            }
            preDrawSyncListener = null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        backInvokedCallback = null
        store.removeListener(storeListener)
        // Round-8 L-2: a non-config destroy with a modal open tears the dialog window
        // down WITHOUT running its dismiss listener — leaking the window and, worse,
        // the pickers' process-global AppCatalog listeners / the wizard's store
        // listener / the Theme Studio's live-preview revert. Dismissing here runs all
        // of that cleanup; shutdown() below persists whatever the revert wrote and stops ioWriter.
        DesktopContextMenu.dismiss()
        DesktopPopovers.dismiss()
        ModalDialogRegistry.dismissAll()
        hardware.stop()
        store.shutdown()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveMode()
        renderDirtyLayers(forceAll = true)
    }

    private fun applyImmersiveMode() {
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.let { controller ->
            controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            controller.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun registerBackGuard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback { handleEscapeStack() }
            backInvokedCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback
            )
        }
    }

    @Deprecated("Fallback for API < 33")
    override fun onBackPressed() {
        handleEscapeStack()
    }

    private fun handleEscapeStack() {
        if (DesktopContextMenu.isShowing()) {
            DesktopContextMenu.dismiss()
            return
        }
        if (DesktopPopovers.isShowing()) {
            DesktopPopovers.dismiss()
            return
        }
        if (searchOverlay.handleEscape()) {
            return
        }
        if (appDrawerOverlay.isOpen) {
            appDrawerOverlay.close()
            return
        }
        if (settingsOverlay.isDrawerOpen) {
            settingsOverlay.close()
            return
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                handleEscapeStack()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                mainHandler.postDelayed({
                    if (!isFinishing && !isDestroyed) hardware.refreshAudioState()
                }, 120L)
                return super.dispatchKeyEvent(event)
            }

            val typingFocused = currentFocus is EditText
            if (!typingFocused && !settingsOverlay.isDrawerOpen && !searchOverlay.isExpandedOrFocused()) {
                if ((event.keyCode == KeyEvent.KEYCODE_ALL_APPS ||
                        (event.keyCode == KeyEvent.KEYCODE_SPACE && event.isAltPressed)) &&
                    store.layout.appDrawerEnabled
                ) {
                    appDrawerOverlay.toggle()
                    return true
                }
                if (!appDrawerOverlay.isOpen) {
                    when {
                        (event.keyCode == KeyEvent.KEYCODE_SPACE || event.keyCode == KeyEvent.KEYCODE_SLASH) &&
                            store.layout.searchEnabled -> {
                            searchOverlay.focusAndOpen()
                            return true
                        }
                        event.keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                            launchByShortcutSlot(event.keyCode - KeyEvent.KEYCODE_1)
                            return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dismissOtherSheets(keep: String = "") {
        if (keep != "popovers" && DesktopPopovers.isShowing()) DesktopPopovers.dismiss()
        if (keep != "search" && searchOverlay.isExpandedOrFocused()) searchOverlay.collapseAndClear()
        if (keep != "apps" && appDrawerOverlay.isOpen) appDrawerOverlay.close()
        if (keep != "settings" && settingsOverlay.isDrawerOpen) settingsOverlay.close()
        if (DesktopContextMenu.isShowing()) DesktopContextMenu.dismiss()
    }

    private fun launchByShortcutSlot(slotIndex: Int) {
        val grid = store.layout.grid
        val rows = grid.rows.coerceIn(1, 4)
        val cols = grid.cols.coerceIn(1, 8)
        val flatTiles = ArrayList<TileSpec>()
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val cell = grid.cellAt(r, c)
                if (!cell.isSubdivided) {
                    flatTiles.add(cell.hero)
                } else {
                    val subRows = cell.subRows.coerceIn(1, 4)
                    val subCols = cell.subCols.coerceIn(1, 4)
                    for (sr in 0 until subRows) {
                        for (sc in 0 until subCols) {
                            flatTiles.add(cell.tileAt(sr, sc))
                        }
                    }
                }
            }
        }
        val target = flatTiles.getOrNull(slotIndex) ?: return
        if (target.packageName.isNotBlank()) {
            AppCatalog.launch(this, target.packageName)
        }
    }

    // ========================================================================
    // ROOT HIERARCHY SCAFFOLD
    // ========================================================================

    private fun buildRootHierarchy() {
        rootFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            isLongClickable = false
        }

        canvasWallpaperView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        canvasDimView = View(this).apply { visibility = View.GONE }

        shellContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        topBarRule = View(this)
        band2Stage = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        bodyContainer = LinearLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        workspaceContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        dockHolder = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }

        val initialRailH = dp(
            if (store.layout.activeProfile == ScaleProfileMode.TV) DatumTokens.RAIL_HEIGHT_TV_DP
            else DatumTokens.RAIL_HEIGHT_PHONE_DP
        )
        shellContainer.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, initialRailH
        ))
        shellContainer.addView(topBarRule, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)
        ))
        shellContainer.addView(band2Stage, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        dockHoverLabel = TextView(this).apply {
            visibility = View.GONE
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(11), dp(4), dp(11), dp(4))
            elevation = 0f
        }

        searchOverlay = SearchCapsuleOverlay(
            context = this,
            store = store,
            hardware = hardware,
            onOpenSettingsSection = { secId ->
                dismissOtherSheets("settings")
                settingsOverlay.open(secId)
            },
            onOpenAudioWizard = { openAudioWizard(isFirstLaunch = false) },
            onRequestIconPicker = { openSearchIconPicker() },
            onOpenAllApps = { openAllAppsModal() }
        )

        appDrawerOverlay = AppDrawerOverlay(
            context = this,
            store = store,
            hardware = hardware,
            onOpenSettings = {
                dismissOtherSheets("settings")
                settingsOverlay.open()
            },
            onOpenThemeStudio = { openThemeStudio() },
            onOpenAudioWizard = { openAudioWizard(isFirstLaunch = false) }
        )

        targetHighlightOverlay = TargetHighlightOverlay(this)

        settingsOverlay = SettingsDrawerOverlay(
            context = this,
            store = store,
            hardware = hardware,
            onOpenAudioWizard = { openAudioWizard(isFirstLaunch = false) },
            onOpenThemeStudio = { openThemeStudio() },
            onPickSearchIcon = { openSearchIconPicker() },
            onPickDropFolder = { launchDropFolderPicker() }
        )

        rootFrame.attachDesktopContextMenu { x, y -> showDesktopCanvasMenu(x, y) }

        rootFrame.addView(canvasWallpaperView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        rootFrame.addView(canvasDimView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        rootFrame.addView(shellContainer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        // Hosted in rootFrame (above shellContainer) so Band-1 top-bar targets
        // (CLOCK, TRAY_ICONS, SETTINGS_GEAR) draw unclipped alongside Band-2 targets.
        rootFrame.addView(targetHighlightOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // Band 2 hosts workspace + all L1 overlays so Band 1 (Top Spine) is never covered
        band2Stage.addView(bodyContainer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        band2Stage.addView(dockHoverLabel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ))
        band2Stage.addView(searchOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        band2Stage.addView(appDrawerOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        band2Stage.addView(settingsOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        shellContainer.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.width != lastShellW || v.height != lastShellH) {
                lastShellW = v.width
                lastShellH = v.height
                syncGeometryOverlays()
                // Round-17 L-3: a viewport change (multi-window resize across the
                // compact breakpoint) must also re-render the workspace — its
                // signature carries the live viewport now, and nothing else
                // re-evaluates it after a pure resize (configChanges handles
                // rotations in place). renderDirtyLayers is a no-op for unchanged
                // signatures, and the w/h guard above keeps the rebuild's own
                // layout pass from re-triggering this listener.
                // Round-18 L-1: POST it — a mid-traversal render made its one-shot
                // pre-draw sync run at the SAME traversal's pre-draw, before the
                // rebuilt dock was measured (views added mid-layout measure on the
                // NEXT traversal), so an open drawer welded on estimate insets and
                // jumped when the next tick delivered the measured rect — the
                // round-15 R5 flip-flop class. Posted, the render (and its pre-draw
                // listener) runs in the following frame, after measurement.
                rootFrame.post {
                    if (!isFinishing && !isDestroyed) renderDirtyLayers()
                }
            }
        }

        setContentView(rootFrame)

        // targetSdk 36 enforces edge-to-edge on Android 15+: keep the wallpaper
        // full-bleed behind the bars while inset-safeing the shell chrome against
        // system bars and display cutouts (e.g. camera hole in landscape).
        rootFrame.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
            cachedShellInsets = Insets.max(bars, cutout)
            applyShellInsets()
            insets
        }
    }

    /**
     * Single source of truth for shell padding: every edge gets max(latest window insets,
     * TV overscan). Both the insets listener and renderDirtyLayers() funnel through here
     * so runtime re-renders can never slide Band 1 / Band 3 back under the status bar.
     */
    private fun applyShellInsets() {
        val isTv = store.layout.activeProfile == ScaleProfileMode.TV
        val overscanPx = if (isTv) dp(16) else 0
        shellContainer.setPadding(
            maxOf(cachedShellInsets.left, overscanPx),
            maxOf(cachedShellInsets.top, overscanPx),
            maxOf(cachedShellInsets.right, overscanPx),
            maxOf(cachedShellInsets.bottom, overscanPx)
        )
    }

    // ========================================================================
    // GRANULAR STATE RENDERING
    // ========================================================================

    private fun renderDirtyLayers(forceAll: Boolean = false) {
        val theme = store.theme
        val layoutState = store.layout
        val rt = store.runtime

        // Flush edge-to-edge Band 1 & Band 3. TV overscan is profile-driven: whenever
        // the TV scale profile is active, applyShellInsets pads an extra 16dp on every
        // edge (there is no user toggle for it — see applyShellInsets).
        applyShellInsets()
        val isTv = layoutState.activeProfile == ScaleProfileMode.TV
        val railH = dp(if (isTv) DatumTokens.RAIL_HEIGHT_TV_DP else DatumTokens.RAIL_HEIGHT_PHONE_DP)
        val topLp = topBar.layoutParams
        if (topLp != null && topLp.height != railH) {
            topLp.height = railH
            topBar.layoutParams = topLp
        }
        topBarRule.setBackgroundColor(DatumTokens.ruleColor(theme))

        val canvasSig = "${theme.canvasBg}|${theme.canvasBgEnd}|${theme.canvasImageFile}|${theme.canvasDimAlpha}"
        if (forceAll || canvasSig != lastCanvasSig) {
            lastCanvasSig = canvasSig
            renderCanvas(theme)
        }

        val topBarSig = buildTopBarSignature(theme, layoutState, rt)
        if (forceAll || topBarSig != lastTopBarSig) {
            lastTopBarSig = topBarSig
            renderTopBar(theme, layoutState, rt)
        } else {
            updateTopBarTelemetryInPlace(theme, rt)
        }

        val workspaceSig = buildWorkspaceSignature(theme, layoutState, rt)
        if (forceAll || workspaceSig != lastWorkspaceSig) {
            lastWorkspaceSig = workspaceSig
            renderWorkspaceAndDock(theme, layoutState, rt)
        }

        settingsOverlay.syncWithState()
        // Round-15 R5 (replacing round-14 L-12's bare post): a plain handler post queued
        // during renderDirtyLayers executes BEFORE the traversal that measures the
        // just-rebuilt FloatingDockView, so viewRectInBandInt saw width-0 →
        // syncDockRect(null) → the +4dp estimate insets → sig trip → full chrome
        // rebuild; the next runtime-only store tick then pushed the measured rect and
        // rebuilt a SECOND time — an est→measured flip-flop with the weld margin
        // visibly jumping ~4dp and back. A one-shot pre-draw listener is
        // layout-ordered: it runs after measure+layout of THIS frame and before the
        // draw, so the rebuilt dock is already measured and the drawer anchors once,
        // with the real rect, in the same frame (L-12's claim, now actually true for
        // vertical docks too, not just rect-independent BOTTOM ones).
        preDrawSyncListener?.let { rootFrame.viewTreeObserver.removeOnPreDrawListener(it) }
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                rootFrame.viewTreeObserver.removeOnPreDrawListener(this)
                if (preDrawSyncListener === this) preDrawSyncListener = null
                syncGeometryOverlays()
                appDrawerOverlay.syncWithState()
                return true
            }
        }
        preDrawSyncListener = listener
        rootFrame.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun buildTopBarSignature(th: ThemeState, ls: LayoutState, rt: RuntimeState): String = buildString {
        append(th.canvasBg).append('|').append(th.surfaceBg).append('|').append(th.accent).append('|')
        append(th.accentSecondary).append('|')
        append(th.textPrimary).append('|').append(th.textMuted).append('|').append(th.border).append('|')
        append(ls.trayEnabled).append('|').append(ls.trayItems.joinToString(",") { "${it.id.name}:${it.enabled}" }).append('|')
        append(ls.scales.clockScaleSp).append('|').append(ls.scales.trayIconDp).append('|')
        append(ls.scales.traySpacingDp).append('|').append(ls.scales.settingsGearDp).append('|')
        append(ls.use24HourClock).append('|').append(ls.showDateInClock).append('|').append(ls.audioMode.name).append('|')
        // Round-17 M-1/M-3: searchEnabled gates the Search segment in renderTopBar,
        // and activeProfile drives rail padding, the text-size cap, and the cast
        // popover max width — neither was a member, so toggling search (settings
        // switch, canvas context menu) or switching profiles with equal Phone/TV
        // scale values re-rendered nothing (a leftover dead segment kept clicking
        // through to a capsule that early-returns when disabled).
        append(ls.searchEnabled).append('|').append(ls.activeProfile.name).append('|')
        append(rt.isProjecting).append('|').append(rt.externalDisplayName).append('|')
        append(rt.latestDropApkName).append('|').append(rt.touchEditMode).append('|')
        append(rt.entropicLinuxInstalled).append('|').append(rt.entropicDistros.size).append('|').append(rt.runningDistroCount).append('|')
        append(rt.castSignature).append('|')
        // r11 L-1: the settings-gear glyph's active bit renders from rebuilds of this
        // signature — without the drawer term the accent highlight froze at whatever
        // the last rebuild saw (stale "open" after close, plain gear while open).
        append(settingsOverlay.isDrawerOpen)
    }

    private fun updateTopBarTelemetryInPlace(theme: ThemeState, rt: RuntimeState) {
        updateClockText()
        val fgColor = safeColor(theme.textPrimary)

        volumeGlyphRef?.let { g ->
            // Round-7 L-10: three audible tiers — the old {0,1,3} mapping lit the far
            // arc at just 45%, leaving drawVolume's level-2 state dead code.
            val volLevel = when {
                rt.isMuted || rt.volumePct <= 0 -> 0
                rt.volumePct < 45 -> 1
                rt.volumePct < 75 -> 2
                else -> 3
            }
            g.glyphLevel = volLevel
            g.muted = rt.isMuted
            g.audioBadge = hardware.currentAudioBadge()
            volumeBtnRef?.invalidate()
        }
        btGlyphRef?.let { g ->
            g.active = rt.bluetoothEnabled
            g.glyphLevel = rt.connectedBtDevices.size
            btBtnRef?.invalidate()
        }
        wifiGlyphRef?.let { g ->
            g.active = rt.wifiConnected
            g.glyphLevel = rt.wifiLevel
            wifiBtnRef?.invalidate()
        }
        batteryGlyphRef?.let { g ->
            g.glyphLevel = rt.batteryPct
            g.charging = rt.isCharging
            batteryIconRef?.invalidate()
        }
        batteryTextRef?.let { tv ->
            val tempPart = if (rt.batteryTempC >= 15f) {
                String.format(Locale.getDefault(), " · %.1f°C", rt.batteryTempC)
            } else ""
            tv.text = "${rt.batteryPct}%$tempPart"
            tv.setTextColor(if (rt.batteryTempC >= 41f) DatumTokens.stopColor(theme) else fgColor)
        }
    }

    private fun buildWorkspaceSignature(th: ThemeState, ls: LayoutState, rt: RuntimeState): String = buildString {
        append(th.surfaceBg).append('|').append(th.surfaceAlpha).append('|').append(th.accent).append('|')
        append(th.accentSecondary).append('|').append(th.textPrimary).append('|').append(th.textMuted).append('|')
        append(th.border).append('|').append(th.dockBg).append('|').append(th.dockAlpha).append('|')
        append(th.heroCornerDp).append('|').append(th.quadrantCornerDp).append('|')
        append(th.dockCornerDp).append('|').append(th.scrimStrength).append('|')
        append(ls.grid.hashCode()).append('|')
        append(ls.dockEnabled).append('|').append(ls.dockPosition.name).append('|')
        append(ls.dockPackages.joinToString(",")).append('|').append(ls.dockShowLabelsOnHover).append('|')
        append(ls.scales.heroPaddingDp).append('|').append(ls.scales.tileInsetDp).append('|')
        append(ls.scales.splitGapDp).append('|').append(ls.scales.quadrantGapDp).append('|')
        append(ls.scales.hashCode()).append('|').append(rt.touchEditMode).append('|')
        append(rt.appCatalogVersion).append('|').append(rt.entropicDistroSignature).append('|')
        // Round-17 M-2/M-3/L-3: canvasImageFile picks transparent-tile ink
        // (wallpaper-bound tiles swap theme ink for the fixed dark ink set);
        // activeProfile drives anchors, dock slot sizes, and the Phone/TV readout;
        // the live viewport drives DatumAnchors' compact/full margin classification.
        // None were members, so wallpaper and profile changes and multi-window
        // resizes left stale tiles until an unrelated structural change.
        append(th.canvasImageFile).append('|').append(ls.activeProfile.name).append('|')
        // Round-19 M-2: canvasBg itself — round-17 M-2 fixed the wallpaper half
        // of this exact class and missed the canvas color. The workspace render
        // consumes groundColor(theme) (canvas-derived) for dashed empty slots,
        // slot badge/edit/live-chip tints, and the GRADIENT tile endC blend, and
        // isLightTheme(canvasBg) picks the floating dock's well/hover polarity.
        // A canvas-only edit (Theme Studio "Canvas Start" with the same polarity:
        // textPrimary recomputes to the same value, so no other sig member moves)
        // tripped canvasSig/topBarSig but not this one, leaving stale tiles until
        // an unrelated workspace change healed them; the JSON import path can
        // additionally land a polarity flip (light canvas, already-light ink)
        // leaving the dock on dark-polarity wells.
        append(th.canvasBg).append('|').append(th.capsuleBg).append('|')
        append(rootFrame.width).append('x').append(rootFrame.height)
    }

    private fun renderCanvas(theme: ThemeState) {
        val bgStart = DatumTokens.groundColor(theme)
        rootFrame.background = null
        val bgEndHex = theme.canvasBgEnd.trim()
        if (bgEndHex.isNotBlank() && !bgEndHex.equals(theme.canvasBg.trim(), ignoreCase = true)) {
            // Canvas End token actually renders: flat matte TL_BR gradient (zero glow).
            rootFrame.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(bgStart, safeColor(bgEndHex, bgStart))
            )
        } else {
            rootFrame.setBackgroundColor(bgStart)
        }

        if (theme.canvasImageFile.isNotBlank()) {
            canvasWallpaperView.visibility = View.VISIBLE
            canvasDimView.visibility = View.VISIBLE
            canvasDimView.setBackgroundColor(withAlpha(DatumTokens.groundColor(theme), theme.canvasDimAlpha))
            val cached = AssetRepository.getCachedBitmap(theme.canvasImageFile)
            if (cached != null) {
                canvasWallpaperView.setImageBitmap(cached)
            } else {
                // Round-19 L-1: clear the stale bitmap on a cache miss — the
                // ImageView used to keep showing file A while file B decoded
                // (~50-300ms for a 1920px source), then snapped. The interim
                // frame now shows the canvas ground color; the round-7 L-6 guard
                // inside the callback still prevents superseded bitmaps from
                // landing.
                canvasWallpaperView.setImageDrawable(null)
                val wantedFile = theme.canvasImageFile
                AssetRepository.loadBackdropBitmap(this, wantedFile, maxWidthPx = 1920) { bmp ->
                    // Round-7 L-6: a rapid wallpaper change can race this decode — apply
                    // the bitmap only if the theme still wants THIS file, else the next
                    // render flashes the superseded wallpaper for a frame.
                    if (bmp != null && !isDestroyed && store.theme.canvasImageFile == wantedFile) {
                        canvasWallpaperView.setImageBitmap(bmp)
                    }
                }
            }
        } else {
            canvasWallpaperView.visibility = View.GONE
            canvasWallpaperView.setImageDrawable(null)
            canvasDimView.visibility = View.GONE
        }
    }

    // ========================================================================
    // TOP BAR (ZERO-GAP REFLOWING TRAY)
    // ========================================================================

    private fun renderTopBar(theme: ThemeState, layoutState: LayoutState, rt: RuntimeState) {
        topBar.removeAllViews()
        trayIconViews.clear()
        clockAnchorView = null
        settingsGearView = null
        volumeGlyphRef = null
        volumeBtnRef = null
        btGlyphRef = null
        btBtnRef = null
        wifiGlyphRef = null
        wifiBtnRef = null
        batteryGlyphRef = null
        batteryIconRef = null
        batteryTextRef = null

        val scales = layoutState.scales
        val gap = dp(scales.traySpacingDp)
        val fgColor = safeColor(theme.textPrimary)
        val mutedColor = safeColor(theme.textMuted)
        val accentColor = safeColor(theme.accent)
        val ruleColor = safeColor(theme.border)
        val hoverFill = DatumTokens.hoverPlateColor(theme)
        val provenColor = DatumTokens.provenColor(theme)
        val cautionColor = DatumTokens.cautionColor(theme)
        val stopColor = DatumTokens.stopColor(theme)
        val isTv = layoutState.activeProfile == ScaleProfileMode.TV
        val railTextSp = (scales.trayIconDp * 0.62f).coerceIn(11.5f, if (isTv) 18f else 15f)
        val railPadH = dp(if (isTv) 16 else 12)

        fun makeHairlineV(): View = View(this).apply {
            setBackgroundColor(ruleColor)
            layoutParams = LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), ViewGroup.LayoutParams.MATCH_PARENT)
        }

        fun makeRailTextSegment(
            label: String,
            textColor: Int = fgColor,
            activeUnderlineColor: Int? = null,
            bold: Boolean = false,
            maxWidthDp: Int? = null,
            onClick: (View) -> Unit
        ): FrameLayout = FrameLayout(this).apply {
            isClickable = true
            isFocusable = true
            val idleBg = DatumTokens.flatRect(this@MainActivity, Color.TRANSPARENT, radiusDp = 0f)
            val hoverBg = DatumTokens.flatRect(this@MainActivity, hoverFill, radiusDp = 0f)
            val focusBg = DatumDrawables.hairlineBorder(
                this@MainActivity, hoverFill, bottom = true, ruleColor = accentColor
            )
            background = idleBg
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = if (isFocused) focusBg else hoverBg
                    MotionEvent.ACTION_HOVER_EXIT -> background = if (isFocused) focusBg else idleBg
                }
                false
            }
            setOnFocusChangeListener { _, hasFocus ->
                // Symmetric with the hover listener's isFocused guard: losing focus must
                // not drop a still-hovered segment to the flat idle background.
                background = if (hasFocus) focusBg else if (isHovered) hoverBg else idleBg
            }
            setOnClickListener { onClick(this) }

            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = railTextSp
                typeface = Typeface.create("sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(textColor)
                setPadding(railPadH, 0, railPadH, 0)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                if (maxWidthDp != null) maxWidth = dp(maxWidthDp)
            }, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_VERTICAL
            ))

            if (activeUnderlineColor != null) {
                addView(View(this@MainActivity).apply {
                    setBackgroundColor(activeUnderlineColor)
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2), Gravity.BOTTOM))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Flush Band 1 top spine (bottom hairline is topBarRule directly underneath)
        topBar.setPadding(0, 0, 0, 0)
        topBar.setBackgroundColor(DatumTokens.groundColor(theme))
        topBar.gravity = Gravity.CENTER_VERTICAL

        // Two-rail layout: the contextual LEFT rail (cast state, session, systems) is the
        // flexible one (layout_weight=1, clips its own overflow), while the status RIGHT
        // rail (drop chip, search, tray icons) is WRAP_CONTENT and can never be pushed
        // off-screen by left-side growth. Previously a single LinearLayout meant that the
        // cast pill widening to "Cast · <target>" + the conditional Stop segment during a
        // probe laid the trailing tray icons (wifi, battery, clock, power) past the right
        // screen edge — visibly "stripping" the status area until the phase returned to
        // idle. Cast-state growth is now self-contained within the left rail.
        val leftRail = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val rightRail = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // 1. Cast segment (typography carries state; zero decorative LED dots or icons)
        val castIsCasting = rt.castPhase.equals(EntropicCastBridge.PHASE_CASTING, ignoreCase = true)
        val castIsProbing = rt.castPhase.equals(EntropicCastBridge.PHASE_PROBING, ignoreCase = true)
        val castIsPaused = rt.castPhase.equals(EntropicCastBridge.PHASE_PAUSED, ignoreCase = true)
        val castIsBlocked = rt.castPhase.equals(EntropicCastBridge.PHASE_ERROR, ignoreCase = true)
        val castIsLive = castIsCasting || rt.isProjecting
        val castTarget = rt.castTargetName.ifBlank { rt.externalDisplayName }.take(18)
        val castLabel = when {
            castIsLive && castTarget.isNotBlank() -> "Cast · $castTarget"
            castIsLive -> "Cast · Live"
            castIsPaused && castTarget.isNotBlank() -> "Cast · $castTarget (Paused)"
            castIsPaused -> "Cast · Paused"
            castIsProbing -> "Cast · Probing"
            castIsBlocked -> "Cast · Blocked"
            else -> "Cast"
        }
        val castTextCol = when {
            castIsLive -> accentColor
            castIsPaused || castIsProbing -> cautionColor
            castIsBlocked -> stopColor
            else -> fgColor
        }
        val castUnderline = when {
            castIsLive -> accentColor
            castIsPaused || castIsProbing -> cautionColor
            castIsBlocked -> stopColor
            else -> null
        }
        leftRail.addView(makeRailTextSegment(
            label = castLabel,
            textColor = castTextCol,
            activeUnderlineColor = castUnderline,
            bold = castIsLive,
            maxWidthDp = if (isTv) 240 else 180
        ) { anchor ->
            CastDropdownPopover.show(
                context = this@MainActivity,
                anchorRoot = rootFrame,
                anchorView = anchor,
                store = store,
                hardware = hardware
            )
        })

        // 2. Conditional 1-tap Stop segment beside Cast while a stream is actually live or
        //    paused. PROBING deliberately shows no Stop: the probe is a bounded 3.5s scan
        //    (closing the dropdown ends it), and the extra segment only widened the rail
        //    mid-probe — exactly the "not self-contained" growth being contained here.
        if (rt.entropicCastInstalled && (castIsCasting || castIsPaused)) {
            leftRail.addView(makeHairlineV())
            leftRail.addView(makeRailTextSegment("Stop", stopColor, bold = true) {
                hardware.stopActiveCast()
            })
        }

        leftRail.addView(makeHairlineV())

        // 3. Session trigger (plain text, path of least resistance)
        leftRail.addView(makeRailTextSegment("Session", fgColor) { anchor ->
            DesktopPopovers.showSessionPopover(
                context = this@MainActivity, anchorRoot = rootFrame, anchorView = anchor,
                store = store, hardware = hardware,
                onOpenAllApps = { openAllAppsModal() },
                onOpenAudioWizard = { openAudioWizard(isFirstLaunch = false) }
            )
        })

        // 4. Coexistence Hook: EntropicLinux Systems segment (only when EntropicLinux is installed)
        if (rt.entropicLinuxInstalled) {
            leftRail.addView(makeHairlineV())
            val hasRunning = rt.runningDistroCount > 0
            val systemsLabel = when {
                hasRunning -> "Systems (${rt.runningDistroCount} live)"
                rt.entropicDistros.isNotEmpty() -> "Systems (${rt.entropicDistros.size})"
                else -> "Systems"
            }
            val systemsSeg = makeRailTextSegment(
                label = systemsLabel,
                textColor = if (hasRunning) provenColor else fgColor,
                activeUnderlineColor = if (hasRunning) provenColor else null
            ) { anchor ->
                DesktopPopovers.showEntropicLinuxPopover(
                    this@MainActivity, rootFrame, anchor, store, hardware
                )
            }
            systemsSeg.attachDesktopContextMenu { x, y ->
                DesktopContextMenu.show(
                    this@MainActivity, rootFrame, store.theme, x, y,
                    listOf(
                        ContextAction("Open EntropicLinux Console") { EntropicLinuxBridge.openConsole(this@MainActivity) },
                        ContextAction("Sync Linux Systems") {
                            hardware.refreshCatalogAndLinuxAsync()
                            Toast.makeText(this@MainActivity, "Syncing EntropicLinux…", Toast.LENGTH_SHORT).show()
                        }
                    )
                )
            }
            leftRail.addView(systemsSeg)
        }

        if (rt.touchEditMode) {
            leftRail.addView(makeHairlineV())
            leftRail.addView(makeRailTextSegment("Touch edit on", accentColor, accentColor) {
                store.updateRuntime { it.copy(touchEditMode = false) }
            })
        }

        if (rt.latestDropApkName.isNotBlank()) {
            val dropSeg = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(8), dp(6))
                background = DatumTokens.flatRect(this@MainActivity, withAlpha(accentColor, 34), accentColor, 1f, 2f)
                addView(TextView(this@MainActivity).apply {
                    text = "Install ${rt.latestDropApkName.take(16)}"
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(fgColor)
                    setPadding(0, 0, dp(8), 0)
                    setOnClickListener { hardware.installDropApk() }
                })
                addView(object : View(this@MainActivity) {
                    private val d = GlyphDrawable(TrayGlyph.CLOSE, mutedColor, accentColor)
                    private val b = Rect() // reused per-draw (L-1)
                    override fun onDraw(canvas: Canvas) { b.set(0, 0, width, height); d.bounds = b; d.draw(canvas) }
                }.apply { setOnClickListener { hardware.dismissCurrentDrop() } }, LinearLayout.LayoutParams(dp(14), dp(14)))
            }
            rightRail.addView(dropSeg, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = gap })
        }

        if (layoutState.searchEnabled) {
            rightRail.addView(makeHairlineV())
            val searchSeg = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(12), 0)
                isClickable = true
                isFocusable = true
                val idleBg = DatumTokens.flatRect(this@MainActivity, Color.TRANSPARENT, radiusDp = 0f)
                val hoverBg = DatumTokens.flatRect(this@MainActivity, hoverFill, radiusDp = 0f)
                val focusBg = DatumDrawables.hairlineBorder(
                    this@MainActivity, hoverFill, bottom = true, ruleColor = accentColor
                )
                background = idleBg
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = if (isFocused) focusBg else hoverBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = if (isFocused) focusBg else idleBg
                    }
                    false
                }
                setOnFocusChangeListener { _, hasFocus ->
                    // Round-7 L-5: symmetric with makeRailTextSegment — losing focus must
                    // not drop a still-hovered segment to the flat idle background.
                    background = if (hasFocus) focusBg else if (isHovered) hoverBg else idleBg
                }
                addView(object : View(this@MainActivity) {
                    private val d = GlyphDrawable(TrayGlyph.SEARCH, fgColor, accentColor)
                    private val b = Rect() // reused per-draw (L-1)
                    override fun onDraw(canvas: Canvas) {
                        b.set(0, 0, width, height)
                        d.bounds = b
                        d.draw(canvas)
                    }
                }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(6) })
                addView(TextView(this@MainActivity).apply {
                    text = "Search"
                    textSize = railTextSp
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(fgColor)
                })
                setOnClickListener {
                    dismissOtherSheets("search")
                    searchOverlay.focusAndOpen()
                }
            }
            rightRail.addView(searchSeg, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }

        if (layoutState.trayEnabled) {
            val activeItems = layoutState.trayItems.filter { it.enabled }
            activeItems.forEachIndexed { idx, cfg ->
                if (idx == 0 || cfg.id == TrayItemId.CLOCK || cfg.id == TrayItemId.SETTINGS || cfg.id == TrayItemId.POWER) {
                    rightRail.addView(makeHairlineV())
                }
                val itemView = buildTrayItemView(cfg.id, theme, layoutState, rt, fgColor, accentColor)
                trayIconViews.add(itemView)
                rightRail.addView(itemView, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
            }
        }

        topBar.addView(leftRail, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        topBar.addView(rightRail, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun buildTrayItemView(
        id: TrayItemId,
        theme: ThemeState,
        layoutState: LayoutState,
        rt: RuntimeState,
        fgColor: Int,
        accentColor: Int
    ): View {
        val scales = layoutState.scales
        return when (id) {
            TrayItemId.VOLUME -> {
                val volLevel = when {
                    rt.isMuted || rt.volumePct <= 0 -> 0
                    rt.volumePct < 45 -> 1
                    rt.volumePct < 75 -> 2
                    else -> 3
                }
                val g = GlyphDrawable(
                    glyph = TrayGlyph.VOLUME, color = fgColor, accentColor = accentColor,
                    level = volLevel, muted = rt.isMuted,
                    audioBadge = hardware.currentAudioBadge(),
                    badgeCutoutColor = safeColor(theme.surfaceBg),
                    // Round-15 P3: theme-aware status colors for the audio badges.
                    statusOkColor = DatumTokens.provenColor(theme),
                    statusStopColor = DatumTokens.stopColor(theme)
                )
                volumeGlyphRef = g
                GlyphButtonView(
                    context = this, theme = theme,
                    drawable = g,
                    iconSizeDp = scales.trayIconDp, padDp = 7
                ).apply {
                    volumeBtnRef = this
                    contentDescription = "Audio & Volume"
                    setOnClickListener { anchor ->
                        DesktopPopovers.showVolumePopover(
                            this@MainActivity, rootFrame, anchor, store, hardware
                        ) { openAudioWizard(isFirstLaunch = false) }
                    }
                    setOnGenericMotionListener { _, event ->
                        when {
                            event.actionMasked == MotionEvent.ACTION_SCROLL -> {
                                val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                                if (vScroll > 0f) { hardware.adjustVolumeStep(1); true }
                                else if (vScroll < 0f) { hardware.adjustVolumeStep(-1); true }
                                else false
                            }
                            event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                                event.actionButton == MotionEvent.BUTTON_SECONDARY -> {
                                hardware.toggleMute(); true
                            }
                            else -> false
                        }
                    }
                }
            }
            TrayItemId.BLUETOOTH -> {
                val neutralIdle = DatumTokens.inkSecondaryColor(theme)
                val g = GlyphDrawable(
                    glyph = TrayGlyph.BLUETOOTH, color = neutralIdle, accentColor = fgColor,
                    active = rt.bluetoothEnabled, level = rt.connectedBtDevices.size
                )
                btGlyphRef = g
                GlyphButtonView(
                    context = this, theme = theme,
                    drawable = g,
                    iconSizeDp = scales.trayIconDp, padDp = 7
                ).apply {
                    btBtnRef = this
                    contentDescription = "Bluetooth"
                    setOnClickListener { anchor ->
                        DesktopPopovers.showBluetoothPopover(this@MainActivity, rootFrame, anchor, store, hardware)
                    }
                }
            }
            TrayItemId.WIFI -> {
                val neutralIdle = DatumTokens.inkSecondaryColor(theme)
                val g = GlyphDrawable(
                    glyph = TrayGlyph.WIFI, color = neutralIdle, accentColor = fgColor,
                    active = rt.wifiConnected, level = rt.wifiLevel
                )
                wifiGlyphRef = g
                GlyphButtonView(
                    context = this, theme = theme,
                    drawable = g,
                    iconSizeDp = scales.trayIconDp, padDp = 7
                ).apply {
                    wifiBtnRef = this
                    contentDescription = "Wi-Fi"
                    setOnClickListener { hardware.openInternetPanel() }
                }
            }
            TrayItemId.BATTERY -> LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(9), dp(6), dp(9), dp(6))
                val batIdle = DatumTokens.flatRect(this@MainActivity, Color.TRANSPARENT, radiusDp = 0f)
                val batHover = DatumTokens.flatRect(
                    this@MainActivity, DatumTokens.hoverPlateColor(theme), radiusDp = 0f
                )
                background = batIdle
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = batHover
                        MotionEvent.ACTION_HOVER_EXIT -> background = if (isFocused) batHover else batIdle
                    }
                    false
                }
                setOnFocusChangeListener { _, hasFocus ->
                    background = if (hasFocus || isHovered) batHover else batIdle
                }
                val batIconPx = dp(scales.trayIconDp)
                val g = GlyphDrawable(
                    glyph = TrayGlyph.BATTERY, color = fgColor, accentColor = accentColor,
                    level = rt.batteryPct, charging = rt.isCharging,
                    // Round-15 P3: theme-aware charging/low-charge fill (the
                    // DatumTokens.PROVEN/STOP constants are dark-palette).
                    statusOkColor = DatumTokens.provenColor(theme),
                    statusStopColor = DatumTokens.stopColor(theme)
                )
                batteryGlyphRef = g
                val batIcon = object : View(this@MainActivity) {
                    private val b = Rect() // reused per-draw (L-1)
                    override fun onDraw(canvas: Canvas) { b.set(0, 0, width, height); g.bounds = b; g.draw(canvas) }
                }
                batteryIconRef = batIcon
                addView(batIcon, LinearLayout.LayoutParams(batIconPx, batIconPx))

                val tempPart = if (rt.batteryTempC >= 15f) {
                    String.format(Locale.getDefault(), " · %.1f°C", rt.batteryTempC)
                } else ""
                val batTv = TextView(this@MainActivity).apply {
                    text = "${rt.batteryPct}%$tempPart"
                    textSize = (scales.trayIconDp * 0.56f).coerceIn(10.5f, 15.5f)
                    typeface = Typeface.MONOSPACE
                    fontFeatureSettings = "tnum"
                    setTextColor(if (rt.batteryTempC >= 41f) DatumTokens.stopColor(theme) else fgColor)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                }
                batteryTextRef = batTv
                addView(batTv)
                setOnClickListener {
                    val liveRt = store.runtime
                    val stateStr = if (liveRt.isCharging) "Charging" else "Battery"
                    val tStr = String.format(Locale.getDefault(), "%.1f°C", liveRt.batteryTempC)
                    Toast.makeText(this@MainActivity, "$stateStr ${liveRt.batteryPct}% · $tStr", Toast.LENGTH_SHORT).show()
                }
            }
            TrayItemId.CLOCK -> TextView(this).apply {
                textSize = scales.clockScaleSp.toFloat()
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                setTextColor(fgColor)
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                setPadding(dp(12), 0, dp(12), 0)
                val idleBg = DatumTokens.flatRect(this@MainActivity, Color.TRANSPARENT, radiusDp = 0f)
                val hoverBg = DatumTokens.flatRect(this@MainActivity, DatumTokens.hoverPlateColor(theme), radiusDp = 0f)
                background = idleBg
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = if (isFocused) hoverBg else idleBg
                    }
                    false
                }
                setOnFocusChangeListener { _, hasFocus ->
                    background = if (hasFocus || isHovered) hoverBg else idleBg
                }
                setOnClickListener { anchor ->
                    DesktopPopovers.showClockPopover(this@MainActivity, rootFrame, anchor, store)
                }
                clockAnchorView = this
                updateClockText()
            }
            TrayItemId.SETTINGS -> GlyphButtonView(
                context = this, theme = theme,
                drawable = GlyphDrawable(TrayGlyph.GEAR, fgColor, accentColor, active = settingsOverlay.isDrawerOpen),
                iconSizeDp = scales.settingsGearDp, padDp = 7
            ).apply {
                contentDescription = "Settings"
                setOnClickListener {
                    dismissOtherSheets("settings")
                    settingsOverlay.toggle()
                }
                settingsGearView = this
            }
            TrayItemId.POWER -> GlyphButtonView(
                context = this, theme = theme,
                drawable = GlyphDrawable(TrayGlyph.POWER, fgColor, DatumTokens.stopColor(theme)),
                iconSizeDp = scales.trayIconDp, padDp = 7
            ).apply {
                contentDescription = "Power"
                setOnClickListener { anchor ->
                    DesktopPopovers.showPowerPopover(this@MainActivity, rootFrame, anchor, store, hardware)
                }
            }
        }
    }

    private fun updateClockText() {
        val tv = clockAnchorView as? TextView ?: return
        val ls = store.layout
        val pattern = when {
            ls.showDateInClock && ls.use24HourClock -> "EEE d MMM  HH:mm"
            ls.showDateInClock && !ls.use24HourClock -> "EEE d MMM  h:mm a"
            ls.use24HourClock -> "HH:mm"
            else -> "h:mm a"
        }
        tv.text = SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
    }

    // ========================================================================
    // 2-LEVEL GRID WORKSPACE WITH INTER-GRID PADDING & CELL SHRINK/GROW MATH
    // ========================================================================

    private fun renderWorkspaceAndDock(theme: ThemeState, layoutState: LayoutState, rt: RuntimeState) {
        bodyContainer.removeAllViews()
        workspaceContainer.removeAllViews()
        dockHolder.removeAllViews()
        heroTileViews.clear()
        subTileViews.clear()
        activeDockView = null
        // r12 M-2: a pin removed by this rebuild never fires HOVER_EXIT — reset the
        // label or it freezes on screen with stale text/margins (the catalog prewarm
        // and distro state changes rebuild the dock under a stationary pointer).
        updateDockHoverLabel(null)

        val grid = layoutState.grid
        val rows = grid.rows.coerceIn(1, 4)
        val cols = grid.cols.coerceIn(1, 8)
        val scales = layoutState.scales

        val baseDensity = (1.0f / max(rows * 0.72f, cols * 0.44f)).coerceIn(0.42f, 1.0f)
        val isTv = layoutState.activeProfile == ScaleProfileMode.TV
        val anchors = DatumAnchors.compute(
            context = this,
            viewportWidthPx = rootFrame.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            viewportHeightPx = rootFrame.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels,
            isTvDisplay = isTv
        )
        val denseHairlineGrid = anchors.shouldUseHairlineGrid(rows, cols)
        val gridPadDp = scales.heroPaddingDp.coerceIn(0, 44)
        // Normalized padding pressure (0.0 at 0dp -> 0.28 at 44dp) so growing gutters shrinks tiles
        val paddingShrink = (gridPadDp / 44f) * 0.28f
        val outerDensity = (baseDensity * (1.0f - paddingShrink)).coerceIn(0.32f, 1.0f)

        val marginX = if (denseHairlineGrid) anchors.outerMarginXPx / 2 else anchors.outerMarginXPx
        val marginY = if (denseHairlineGrid) anchors.outerMarginYPx / 2 else anchors.outerMarginYPx
        workspaceContainer.setPadding(marginX, marginY, marginX, marginY)

        val splitGap = if (denseHairlineGrid) 0 else anchors.tileKerfPx(this, rows, cols)
        val quadGap = if (denseHairlineGrid) 0 else max(dp(1), (splitGap * 0.5f).toInt())
        var shortcutCounter = 1

        for (r in 0 until rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }
            for (c in 0 until cols) {
                val cell = grid.cellAt(r, c)
                val colWeight = if (rows == 1 && cols == 2) {
                    if (c == 0) 2f else 1f
                } else 1f
                val colParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, colWeight).apply {
                    if (c > 0) marginStart = splitGap
                }

                if (!cell.isSubdivided) {
                    val badge = if (shortcutCounter <= 9) shortcutCounter++.toString() else ""
                    val card = TileCardView(
                        context = this,
                        isSubCell = false,
                        slotIndex = r * cols + c,
                        slotBadge = badge,
                        spec = cell.hero,
                        theme = theme,
                        scales = scales,
                        touchEditMode = rt.touchEditMode,
                        densityScale = outerDensity,
                        onLaunchOrAssign = {
                            if (cell.hero.packageName.isBlank()) assignTileApp(r, c, null, null)
                            else AppCatalog.launch(this, cell.hero.packageName)
                        },
                        onContextMenu = { x, y -> showTileContextMenu(r, c, null, null, x, y) }
                    )
                    heroTileViews.add(card)
                    rowLayout.addView(card, colParams)
                } else {
                    val srCount = cell.subRows.coerceIn(1, 4)
                    val scCount = cell.subCols.coerceIn(1, 4)
                    val subDensity = (outerDensity * (1.0f / max(srCount * 0.62f, scCount * 0.62f))).coerceIn(0.30f, 0.9f)

                    val subGrid = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        clipChildren = false
                        clipToPadding = false
                    }
                    for (sr in 0 until srCount) {
                        val subRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            clipChildren = false
                            clipToPadding = false
                        }
                        for (sc in 0 until scCount) {
                            val tile = cell.tileAt(sr, sc)
                            val badge = if (shortcutCounter <= 9) shortcutCounter++.toString() else ""
                            val subCard = TileCardView(
                                context = this,
                                isSubCell = true,
                                slotIndex = (r * cols + c) * 16 + sr * scCount + sc,
                                slotBadge = badge,
                                spec = tile,
                                theme = theme,
                                scales = scales,
                                touchEditMode = rt.touchEditMode,
                                densityScale = subDensity,
                                onLaunchOrAssign = {
                                    if (tile.packageName.isBlank()) assignTileApp(r, c, sr, sc)
                                    else AppCatalog.launch(this, tile.packageName)
                                },
                                onContextMenu = { x, y -> showTileContextMenu(r, c, sr, sc, x, y) }
                            )
                            subTileViews.add(subCard)
                            subRow.addView(subCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                                if (sc > 0) marginStart = quadGap
                            })
                        }
                        subGrid.addView(subRow, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
                        ).apply { if (sr > 0) topMargin = quadGap })
                    }
                    rowLayout.addView(subGrid, colParams)
                }
            }
            workspaceContainer.addView(rowLayout, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { if (r > 0) topMargin = splitGap })
        }

        if (layoutState.dockEnabled && layoutState.dockPosition == DockPosition.BOTTOM) {
            val dockStripH = anchors.bottomDockHeightPx
            val ruleCol = DatumTokens.ruleColor(theme)
            val fgCol = DatumTokens.inkColor(theme)
            val mutedCol = DatumTokens.inkSecondaryColor(theme)
            val hoverBg = DatumTokens.hoverPlateColor(theme)
            val band3 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = DatumDrawables.hairlineBorder(
                    context = this@MainActivity,
                    bgColor = withAlpha(safeColor(theme.dockBg, DatumTokens.GROUND), theme.dockAlpha),
                    top = true,
                    ruleColor = ruleCol
                )
            }

            // Left: text-only Apps trigger (owns the App Drawer — no floating bottom-right icon)
            val appsBtn = TextView(this).apply {
                text = "Apps"
                textSize = DatumTokens.tvScale(13f, isTv)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fgCol)
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(if (isTv) 22 else 18), 0, dp(if (isTv) 22 else 18), 0)
                val idleBg = DatumDrawables.hairlineBorder(this@MainActivity, Color.TRANSPARENT, right = true, ruleColor = ruleCol)
                val hovBg = DatumDrawables.hairlineBorder(this@MainActivity, hoverBg, right = true, ruleColor = ruleCol)
                background = idleBg
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hovBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = if (isFocused) hovBg else idleBg
                    }
                    false
                }
                setOnFocusChangeListener { _, hasFocus ->
                    background = if (hasFocus || isHovered) hovBg else idleBg
                }
                setOnClickListener {
                    dismissOtherSheets("apps")
                    if (store.layout.appDrawerEnabled) {
                        appDrawerOverlay.toggle()
                    } else {
                        openAllAppsModal()
                    }
                }
            }
            band3.addView(appsBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))

            // Center: scrollable pinned app vector icons + inline + glyph trigger
            val centerStrip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(10), 0)
            }
            val trayIconPx = dp(if (isTv) 28 else 22)
            val traySlotPx = dp(if (isTv) 44 else 36)
            layoutState.dockPackages.forEachIndexed { idx, pkg ->
                // Round-8 M-1: cold-start guard — the bottom-dock render runs inside the
                // catalog prewarm window on every launch; heal on the appCatalogVersion bump.
                val app = if (AppCatalog.hasSnapshot()) AppCatalog.getApp(this, pkg) else null
                // Round-9 L-1: distro keys contain no dot, so the old substringAfterLast('.')
                // rendered the full raw `entropic-distro:<id>` for one cold-start render.
                val label = app?.label ?: EntropicLinuxBridge.fallbackDockLabel(pkg)
                val isLiveDistro = app?.isRunning == true
                val slot = FrameLayout(this).apply {
                    isClickable = true
                    isFocusable = true
                    contentDescription = label
                    val idle = DatumTokens.flatRect(this@MainActivity, Color.TRANSPARENT, radiusDp = DatumTokens.RADIUS_WELL_DP)
                    val hov = DatumTokens.flatRect(this@MainActivity, hoverBg, radiusDp = DatumTokens.RADIUS_WELL_DP)
                    background = idle
                    setOnHoverListener { _, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_HOVER_ENTER -> {
                                background = hov
                                if (layoutState.dockShowLabelsOnHover) updateDockHoverLabel(label)
                            }
                            MotionEvent.ACTION_HOVER_EXIT -> {
                                background = if (isFocused) hov else idle
                                updateDockHoverLabel(null)
                            }
                        }
                        false
                    }
                    setOnFocusChangeListener { _, hasFocus ->
                        background = if (hasFocus || isHovered) hov else idle
                    }
                    setOnClickListener {
                        // r12 M-1: Touch Edit Mode opens the pin's menu instead of
                        // launching — the contract every other tappable surface already
                        // honors (tiles, floating-dock pins).
                        if (store.runtime.touchEditMode) {
                            val loc = IntArray(2)
                            getLocationOnScreen(loc)
                            showDockIconMenu(idx, pkg, loc[0] + width / 2f, loc[1] + height / 2f)
                        } else {
                            AppCatalog.launch(this@MainActivity, pkg)
                        }
                    }
                    attachDesktopContextMenu { x, y -> showDockIconMenu(idx, pkg, x, y) }
                }
                val iconView = ImageView(this).apply {
                    if (app?.icon != null) {
                        setImageDrawable(
                            VectorMaskHelper.createMaskedDrawable(
                                context = this@MainActivity,
                                cacheKey = app.launchKey,
                                drawable = app.icon,
                                sizePx = trayIconPx,
                                tintColor = fgCol
                            )
                        )
                    } else {
                        background = DatumDrawables.flatPlate(
                            context = this@MainActivity,
                            bgColor = withAlpha(mutedCol, 110),
                            radiusDp = DatumTokens.RADIUS_WELL_DP
                        )
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                slot.addView(
                    iconView,
                    FrameLayout.LayoutParams(trayIconPx, trayIconPx, Gravity.CENTER)
                )
                if (isLiveDistro) {
                    slot.addView(
                        View(this).apply { setBackgroundColor(DatumTokens.provenColor(theme)) },
                        FrameLayout.LayoutParams(dp(12), dp(2).coerceAtLeast(2), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                    )
                }
                centerStrip.addView(slot, LinearLayout.LayoutParams(traySlotPx, traySlotPx).apply {
                    marginEnd = dp(6)
                })
            }

            val pinAddBtn = object : View(this) {
                private val d = GlyphDrawable(TrayGlyph.PLUS, mutedCol, fgCol)
                private val b = Rect() // reused per-draw (L-1)
                override fun onDraw(canvas: Canvas) {
                    val pad = dp(if (isTv) 12 else 9)
                    b.set(pad, pad, width - pad, height - pad)
                    d.bounds = b
                    d.draw(canvas)
                }
            }.apply {
                contentDescription = "Pin app"
                isClickable = true
                isFocusable = true
                val idle = DatumTokens.flatRect(this@MainActivity, Color.TRANSPARENT, radiusDp = DatumTokens.RADIUS_WELL_DP)
                val hov = DatumTokens.flatRect(this@MainActivity, hoverBg, radiusDp = DatumTokens.RADIUS_WELL_DP)
                background = idle
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hov
                        MotionEvent.ACTION_HOVER_EXIT -> background = if (isFocused) hov else idle
                    }
                    false
                }
                setOnFocusChangeListener { _, hasFocus ->
                    background = if (hasFocus || isHovered) hov else idle
                }
                setOnClickListener { openDockPicker() }
            }
            centerStrip.addView(pinAddBtn, LinearLayout.LayoutParams(traySlotPx, traySlotPx))
            val centerScroller = android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                isFillViewport = true
                addView(
                    centerStrip,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
            }
            band3.addView(centerScroller, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

            // Right: tabular mono layout/scale readout
            val gridLabel = if (rows == 1 && cols == 2) "2:1" else "${rows}×${cols}"
            val scaleLabel = if (isTv) "TV 1.35×" else "Phone"
            val readoutTv = TextView(this).apply {
                text = "$gridLabel · $scaleLabel"
                textSize = if (isTv) 14f else 11f
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                setTextColor(mutedCol)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(16), 0)
                background = DatumDrawables.hairlineBorder(this@MainActivity, Color.TRANSPARENT, left = true, ruleColor = ruleCol)
            }
            band3.addView(readoutTv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))

            band3.attachDesktopContextMenu { x, y -> showDockBarMenu(x, y) }
            activeDockView = band3
            dockHolder.addView(band3, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dockStripH
            ))
        } else if (layoutState.dockEnabled) {
            val dockView = FloatingDockView(
                context = this, theme = theme, dockConfig = layoutState,
                touchEditMode = rt.touchEditMode,
                onAddApps = { openDockPicker() },
                onIconContextMenu = { idx, pkg, x, y -> showDockIconMenu(idx, pkg, x, y) },
                onDockContextMenu = { x, y -> showDockBarMenu(x, y) },
                onHoverAppLabel = { label -> updateDockHoverLabel(label) },
                onOpenApps = {
                    dismissOtherSheets("apps")
                    if (store.layout.appDrawerEnabled) {
                        appDrawerOverlay.toggle()
                    } else {
                        openAllAppsModal()
                    }
                }
            )
            activeDockView = dockView
            dockHolder.addView(dockView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ))
        }

        val wsParams = LinearLayout.LayoutParams(
            if (layoutState.dockPosition == DockPosition.BOTTOM) ViewGroup.LayoutParams.MATCH_PARENT else 0,
            if (layoutState.dockPosition == DockPosition.BOTTOM) 0 else ViewGroup.LayoutParams.MATCH_PARENT,
            1f
        )
        val dockOffset = dp(scales.dockEdgeOffsetDp)

        when (layoutState.dockPosition) {
            DockPosition.BOTTOM -> {
                bodyContainer.orientation = LinearLayout.VERTICAL
                bodyContainer.addView(workspaceContainer, wsParams)
                if (layoutState.dockEnabled) {
                    bodyContainer.addView(dockHolder, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, anchors.bottomDockHeightPx
                    ))
                }
            }
            DockPosition.LEFT -> {
                bodyContainer.orientation = LinearLayout.HORIZONTAL
                if (layoutState.dockEnabled) {
                    bodyContainer.addView(dockHolder, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ).apply { marginEnd = dockOffset })
                }
                bodyContainer.addView(workspaceContainer, wsParams)
            }
            DockPosition.RIGHT -> {
                bodyContainer.orientation = LinearLayout.HORIZONTAL
                bodyContainer.addView(workspaceContainer, wsParams)
                if (layoutState.dockEnabled) {
                    bodyContainer.addView(dockHolder, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ).apply { marginStart = dockOffset })
                }
            }
        }
    }

    private fun updateDockHoverLabel(label: String?) {
        if (label.isNullOrBlank() || !store.layout.dockEnabled) {
            dockHoverLabel.visibility = View.GONE
            return
        }
        val theme = store.theme
        dockHoverLabel.text = label
        dockHoverLabel.setTextColor(safeColor(theme.textPrimary))
        dockHoverLabel.background = DatumTokens.flatRect(
            context = this,
            fillColor = safeColor(theme.surfaceBg),
            strokeColor = safeColor(theme.border),
            strokeDp = 1f,
            radiusDp = DatumTokens.RADIUS_WELL_DP
        )
        val safeMargin = dp(store.layout.scales.tvSafeMarginDp)
        val isRtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val physicallyLeft = when (store.layout.dockPosition) {
            DockPosition.LEFT -> !isRtl
            DockPosition.RIGHT -> isRtl
            DockPosition.BOTTOM -> false
        }
        val physicallyRight = when (store.layout.dockPosition) {
            DockPosition.LEFT -> isRtl
            DockPosition.RIGHT -> !isRtl
            DockPosition.BOTTOM -> false
        }
        val lp = (dockHoverLabel.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = when {
                store.layout.dockPosition == DockPosition.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                physicallyLeft -> Gravity.LEFT or Gravity.BOTTOM
                else -> Gravity.RIGHT or Gravity.BOTTOM
            }
            val dockH = activeDockView?.height ?: dp(64)
            val dockW = activeDockView?.width ?: dp(64)
            setMargins(
                if (physicallyLeft) safeMargin + dockW + dp(12) else safeMargin,
                0,
                if (physicallyRight) safeMargin + dockW + dp(12) else safeMargin,
                if (store.layout.dockPosition == DockPosition.BOTTOM) safeMargin + dockH + dp(12) else safeMargin
            )
        }
        dockHoverLabel.layoutParams = lp
        dockHoverLabel.visibility = View.VISIBLE
    }

    // ========================================================================
    // LIVE GEOMETRY SYNC
    // ========================================================================

    private fun syncGeometryOverlays() {
        val topRect = viewRectInBandInt(topBar) ?: Rect()
        val dockRect = activeDockView?.let { viewRectInBandInt(it) }
        searchOverlay.syncWithState(topRect, dockRect)
        // Round-13 M-1: the drawer sheet insets around vertical (LEFT/RIGHT) floating
        // docks using the MEASURED dock rect — the estimate-only inset covered the
        // dock column or mis-sized the sheet before the first geometry pass.
        appDrawerOverlay.syncDockRect(dockRect)
        updateTargetHighlight()
    }

    private fun updateTargetHighlight() {
        val target = store.runtime.highlightTarget
        if (target == HighlightTarget.NONE) {
            targetHighlightOverlay.updateHighlight(emptyList(), "", store.theme)
            return
        }
        val rects = when (target) {
            HighlightTarget.CLOCK -> listOfNotNull(clockAnchorView?.let { viewRectInRoot(it) })
            HighlightTarget.TRAY_ICONS -> trayIconViews.mapNotNull { viewRectInRoot(it) }
            HighlightTarget.SETTINGS_GEAR -> listOfNotNull(settingsGearView?.let { viewRectInRoot(it) })
            HighlightTarget.HERO_TILES -> heroTileViews.mapNotNull { viewRectInRoot(it) }
            HighlightTarget.QUADRANT_TILES -> subTileViews.mapNotNull { viewRectInRoot(it) }
            HighlightTarget.DOCK -> listOfNotNull(activeDockView?.let { viewRectInRoot(it) })
            HighlightTarget.SEARCH_CAPSULE -> listOfNotNull(searchOverlay.getCapsuleScreenRect()?.let { bandRect ->
                val rootLoc = IntArray(2)
                val bandLoc = IntArray(2)
                rootFrame.getLocationInWindow(rootLoc)
                band2Stage.getLocationInWindow(bandLoc)
                val dx = (bandLoc[0] - rootLoc[0]).toFloat()
                val dy = (bandLoc[1] - rootLoc[1]).toFloat()
                RectF(bandRect.left + dx, bandRect.top + dy, bandRect.right + dx, bandRect.bottom + dy)
            })
            HighlightTarget.WORKSPACE_FRAME -> listOfNotNull(viewRectInRoot(workspaceContainer))
            HighlightTarget.NONE -> emptyList()
        }
        val exclude = if (settingsOverlay.isDrawerOpen) {
            viewRectInRoot(settingsOverlay.getDrawerShellView())
        } else null
        targetHighlightOverlay.updateHighlight(rects, store.runtime.highlightBadgeText, store.theme, exclude)
    }

    private fun viewRectInRoot(view: View): RectF? {
        if (!view.isAttachedToWindow || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            return null
        }
        val rootLoc = IntArray(2)
        val viewLoc = IntArray(2)
        rootFrame.getLocationInWindow(rootLoc)
        view.getLocationInWindow(viewLoc)
        val left = (viewLoc[0] - rootLoc[0]).toFloat()
        val top = (viewLoc[1] - rootLoc[1]).toFloat()
        return RectF(left, top, left + view.width, top + view.height)
    }

    /**
     * Band-2-local rect of [view]. TargetHighlightOverlay, the search overlay, the app
     * drawer, and the settings drawer all live inside band2Stage, so geometry shared
     * with them must be expressed in band2Stage's coordinate space. (The highlight
     * overlay was originally a rootFrame child where window-root coords were right;
     * moving it under band2Stage without this subtraction made every slider target
     * highlight render offset downward by the top-rail height + top inset.)
     */
    private fun viewRectInBand(view: View): RectF? {
        if (!view.isAttachedToWindow || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            return null
        }
        val bandLoc = IntArray(2)
        val viewLoc = IntArray(2)
        band2Stage.getLocationInWindow(bandLoc)
        view.getLocationInWindow(viewLoc)
        val left = (viewLoc[0] - bandLoc[0]).toFloat()
        val top = (viewLoc[1] - bandLoc[1]).toFloat()
        return RectF(left, top, left + view.width, top + view.height)
    }

    private fun viewRectInBandInt(view: View): Rect? {
        val rf = viewRectInBand(view) ?: return null
        return Rect(rf.left.toInt(), rf.top.toInt(), rf.right.toInt(), rf.bottom.toInt())
    }

    // ========================================================================
    // CONTEXT MENUS, 2-LEVEL GRID MUTATIONS & MODALS
    // ========================================================================

    private fun assignTileApp(r: Int, c: Int, sr: Int?, sc: Int?) {
        DesktopDialogs.showSingleAppPicker(this, store.theme, "Assign App") { app ->
            updateTile(r, c, sr, sc) { it.copy(packageName = app.launchKey, title = app.label) }
        }
    }

    private fun updateTile(r: Int, c: Int, sr: Int?, sc: Int?, transform: (TileSpec) -> TileSpec) {
        store.updateLayout { st -> st.copy(grid = st.grid.updateTile(r, c, sr, sc, transform)) }
    }

    private fun setCellSubdivision(r: Int, c: Int, subRows: Int, subCols: Int) {
        store.updateLayout { st ->
            val cur = st.grid.cellAt(r, c)
            st.copy(grid = st.grid.withCellAt(
                r, c,
                cur.copy(subRows = subRows.coerceIn(1, 4), subCols = subCols.coerceIn(1, 4)).pruned()
            ))
        }
    }

    private fun showTileContextMenu(r: Int, c: Int, sr: Int?, sc: Int?, x: Float, y: Float) {
        val cell = store.layout.grid.cellAt(r, c)
        val tile = if (sr == null || sc == null) cell.hero else cell.tileAt(sr, sc)

        val boundApp = if (tile.packageName.isNotBlank() && AppCatalog.hasSnapshot()) AppCatalog.getApp(this, tile.packageName) else null
        val actions = buildList {
            if (tile.packageName.isNotBlank()) {
                add(ContextAction("Launch") { AppCatalog.launch(this@MainActivity, tile.packageName) })
                if (boundApp != null && boundApp.isEntropicDistro && boundApp.distroId.isNotBlank()) {
                    add(ContextAction("Launch in Safe 2D") {
                        AppCatalog.recordRecent(this@MainActivity, boundApp.launchKey)
                        EntropicLinuxBridge.launchDistro(this@MainActivity, boundApp.distroId, safe2d = true)
                    })
                    add(ContextAction("Manage in EntropicLinux") {
                        EntropicLinuxBridge.openConsole(this@MainActivity, focusDistroId = boundApp.distroId)
                    })
                }
            }
            add(ContextAction("App") { assignTileApp(r, c, sr, sc) })
            add(ContextAction("Vector Icon (Iconify)") {
                IconifyBrowserModal.show(
                    context = this@MainActivity, theme = store.theme, titleText = "Tile Vector Icon",
                    allowClear = tile.iconKey.isNotBlank(),
                    onSelected = { key -> updateTile(r, c, sr, sc) { it.copy(iconKey = key) } },
                    onClear = { updateTile(r, c, sr, sc) { it.copy(iconKey = "") } }
                )
            })
            add(ContextAction("Backdrop (Wallhaven / Local / Transparent)") {
                BackdropBrowserModal.show(
                    context = this@MainActivity, theme = store.theme, titleText = "Tile Backdrop",
                    allowTransparent = true,
                    onPickLocalFile = { launchLocalImagePicker(PendingImageTarget.Tile(r, c, sr, sc)) }
                ) { selection ->
                    when (selection) {
                        BackdropSelection.Transparent -> updateTile(r, c, sr, sc) {
                            it.copy(backdropType = BackdropType.TRANSPARENT, bgHexStart = "", bgHexEnd = "", bgImageFile = "")
                        }
                        BackdropSelection.ThemeSurface -> updateTile(r, c, sr, sc) {
                            it.copy(backdropType = BackdropType.THEME_SURFACE, bgHexStart = "", bgHexEnd = "", bgImageFile = "")
                        }
                        is BackdropSelection.SolidColor -> updateTile(r, c, sr, sc) {
                            it.copy(backdropType = BackdropType.SOLID_COLOR, bgHexStart = selection.hex, bgHexEnd = "", bgImageFile = "")
                        }
                        is BackdropSelection.Gradient -> updateTile(r, c, sr, sc) {
                            it.copy(backdropType = BackdropType.GRADIENT, bgHexStart = selection.startHex, bgHexEnd = selection.endHex, bgImageFile = "")
                        }
                        is BackdropSelection.ImageFile -> updateTile(r, c, sr, sc) {
                            it.copy(backdropType = BackdropType.IMAGE_FILE, bgImageFile = selection.fileName)
                        }
                    }
                }
            })
            if (tile.backdropType == BackdropType.TRANSPARENT) {
                add(ContextAction(if (tile.showBorderWhenTransparent) "Hide Ghost Outline" else "Show Ghost Outline") {
                    updateTile(r, c, sr, sc) { it.copy(showBorderWhenTransparent = !it.showBorderWhenTransparent) }
                })
            }
            add(ContextAction("Title") {
                DesktopDialogs.showTextPrompt(
                    context = this@MainActivity, theme = store.theme, title = "Tile Title",
                    initial = tile.title, hint = "Display title"
                ) { txt -> updateTile(r, c, sr, sc) { it.copy(title = txt, showTitle = true) } }
            })
            add(ContextAction(if (tile.showTitle) "Hide Title" else "Show Title") {
                updateTile(r, c, sr, sc) { it.copy(showTitle = !it.showTitle) }
            })

            add(ContextAction("Block → 1×1 Hero", dividerAbove = true) { setCellSubdivision(r, c, 1, 1) })
            add(ContextAction("Block → 2×2 Quadrants") { setCellSubdivision(r, c, 2, 2) })
            add(ContextAction("Block → 3×3 Subgrid") { setCellSubdivision(r, c, 3, 3) })
            add(ContextAction("Block → 4×4 Subgrid") { setCellSubdivision(r, c, 4, 4) })

            if (tile.packageName.isNotBlank() || tile.iconKey.isNotBlank() || tile.bgImageFile.isNotBlank() || tile.backdropType == BackdropType.TRANSPARENT) {
                add(ContextAction("Clear Slot", destructive = true, dividerAbove = true) {
                    updateTile(r, c, sr, sc) { TileSpec() }
                })
            }
        }
        DesktopContextMenu.show(this, rootFrame, store.theme, x, y, actions)
    }

    private fun showDesktopCanvasMenu(x: Float, y: Float) {
        val ls = store.layout
        val actions = listOf(
            ContextAction("Open App Drawer") { openAllAppsModal() },
            ContextAction("Theme Studio") { openThemeStudio() },
            ContextAction("Open Settings") {
                dismissOtherSheets("settings")
                settingsOverlay.open()
            },
            ContextAction("Grid → 1×2 (Default)", dividerAbove = true) {
                store.updateLayout { st -> st.copy(grid = st.grid.copy(rows = 1, cols = 2)) }
            },
            ContextAction("Grid → 2×3 (Workstation)") {
                store.applyWorkspacePreset("workstation")
            },
            ContextAction("Grid → 2×4") {
                store.updateLayout { st -> st.copy(grid = st.grid.copy(rows = 2, cols = 4)) }
            },
            ContextAction("Grid → 4×8 (Max)") {
                store.updateLayout { st -> st.copy(grid = st.grid.copy(rows = 4, cols = 8)) }
            },
            ContextAction(if (ls.trayEnabled) "Hide Status Tray" else "Show Status Tray", dividerAbove = true) {
                store.updateLayout { it.copy(trayEnabled = !it.trayEnabled) }
            },
            ContextAction(if (ls.dockEnabled) "Hide Dock" else "Show Dock") {
                store.updateLayout { it.copy(dockEnabled = !it.dockEnabled) }
            },
            ContextAction(if (ls.searchEnabled) "Hide Search" else "Show Search") {
                store.updateLayout { it.copy(searchEnabled = !it.searchEnabled) }
            },
            ContextAction(if (ls.appDrawerEnabled) "Hide App Drawer" else "Show App Drawer") {
                store.updateLayout { it.copy(appDrawerEnabled = !it.appDrawerEnabled) }
            },
            ContextAction("Audio Setup Wizard", dividerAbove = true) { openAudioWizard(isFirstLaunch = false) }
        )
        DesktopContextMenu.show(this, rootFrame, store.theme, x, y, actions)
    }

    private fun openDockPicker() {
        DesktopDialogs.showDockMultiPicker(this, store, store.theme, store.layout.dockPackages) { updated ->
            store.updateLayout { it.copy(dockPackages = updated) }
        }
    }

    private fun showDockIconMenu(index: Int, pkg: String, x: Float, y: Float) {
        val vertical = store.layout.dockPosition != DockPosition.BOTTOM
        val boundApp = if (AppCatalog.hasSnapshot()) AppCatalog.getApp(this, pkg) else null
        val actions = buildList {
            add(ContextAction("Launch") { AppCatalog.launch(this@MainActivity, pkg) })
            if (boundApp != null && boundApp.isEntropicDistro && boundApp.distroId.isNotBlank()) {
                add(ContextAction("Launch in Safe 2D") {
                    AppCatalog.recordRecent(this@MainActivity, boundApp.launchKey)
                    EntropicLinuxBridge.launchDistro(this@MainActivity, boundApp.distroId, safe2d = true)
                })
                add(ContextAction("Manage in EntropicLinux") {
                    EntropicLinuxBridge.openConsole(this@MainActivity, focusDistroId = boundApp.distroId)
                })
            }
            if (index > 0) {
                add(ContextAction(if (vertical) "Move Up" else "Move Left") {
                    store.updateLayout { st ->
                        // Round-7 L-4: re-resolve the pin's position at CLICK time — the
                        // menu-build index goes stale if dockPackages changed while the
                        // menu was open, and removeAt(staleIndex) would move/remove the
                        // wrong pin. Key-based, like every other dock mutation.
                        val list = st.dockPackages.toMutableList()
                        val cur = list.indexOf(pkg)
                        if (cur > 0) {
                            val item = list.removeAt(cur)
                            list.add(cur - 1, item)
                            st.copy(dockPackages = list)
                        } else {
                            st
                        }
                    }
                })
            }
            if (index < store.layout.dockPackages.lastIndex) {
                add(ContextAction(if (vertical) "Move Down" else "Move Right") {
                    store.updateLayout { st ->
                        val list = st.dockPackages.toMutableList()
                        val cur = list.indexOf(pkg)
                        if (cur >= 0 && cur < list.lastIndex) {
                            val item = list.removeAt(cur)
                            list.add(cur + 1, item)
                            st.copy(dockPackages = list)
                        } else {
                            st
                        }
                    }
                })
            }
            add(ContextAction("App Info") { AppCatalog.openAppInfo(this@MainActivity, pkg) })
            add(ContextAction("Add / Manage Apps", dividerAbove = true) { openDockPicker() })
            add(ContextAction("Remove from Dock", destructive = true) {
                // Round-20 M-6: identity filter, not exact-key — a dock can hold
                // both key forms of one plain app (pkg + pkg/cls across an app
                // update; see resolvedDockIdentity), and the old exact filter
                // left the twin behind as a duplicate slot requiring a second
                // Remove per form.
                val id = store.resolvedDockIdentity(pkg)
                store.updateLayout { st ->
                    st.copy(dockPackages = st.dockPackages.filterNot { store.resolvedDockIdentity(it) == id })
                }
            })
        }
        DesktopContextMenu.show(this, rootFrame, store.theme, x, y, actions)
    }

    private fun showDockBarMenu(x: Float, y: Float) {
        DesktopContextMenu.show(
            this, rootFrame, store.theme, x, y,
            listOf(
                ContextAction("Add / Manage Apps") { openDockPicker() },
                ContextAction("Dock → Bottom", dividerAbove = true) { store.updateLayout { it.copy(dockPosition = DockPosition.BOTTOM) } },
                ContextAction("Dock → Left") { store.updateLayout { it.copy(dockPosition = DockPosition.LEFT) } },
                ContextAction("Dock → Right") { store.updateLayout { it.copy(dockPosition = DockPosition.RIGHT) } },
                ContextAction("Dock Settings", dividerAbove = true) {
                    dismissOtherSheets("settings")
                    settingsOverlay.open("dock")
                },
                ContextAction("Hide Dock", destructive = true) { store.updateLayout { it.copy(dockEnabled = false) } }
            )
        )
    }

    private fun openSearchIconPicker() {
        IconifyBrowserModal.show(
            context = this, theme = store.theme, titleText = "Search Icon",
            allowClear = store.layout.search.iconKey.isNotBlank(),
            onSelected = { key -> store.updateLayout { st -> st.copy(search = st.search.copy(iconKey = key)) } },
            onClear = { store.updateLayout { st -> st.copy(search = st.search.copy(iconKey = "")) } }
        )
    }

    private fun openAllAppsModal() {
        if (store.layout.appDrawerEnabled) {
            dismissOtherSheets("apps")
            appDrawerOverlay.open()
        } else {
            DesktopDialogs.showSingleAppPicker(this, store.theme, "All Apps") { app ->
                AppCatalog.launch(this, app.launchKey)
            }
        }
    }

    private fun openAudioWizard(isFirstLaunch: Boolean) {
        AudioSetupWizardModal.show(this, store, hardware, isFirstLaunch = isFirstLaunch) {
            // Async: the wizard is closed, so nothing needs the privilege result synchronously.
            hardware.refreshPrivilegesAsync()
            hardware.refreshAudioState()
        }
    }

    private fun openThemeStudio() {
        ThemeStudioModal.show(this, store) {
            launchLocalImagePicker(PendingImageTarget.CanvasWallpaper)
        }
    }

    // ========================================================================
    // SAF LOCAL FILE & INCOMING DROP FOLDER PICKERS
    // ========================================================================

    @Suppress("DEPRECATION")
    private fun launchLocalImagePicker(target: PendingImageTarget) {
        pendingImageTarget = target
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        runCatching { startActivityForResult(intent, REQ_PICK_LOCAL_IMAGE) }.onFailure {
            Toast.makeText(this, "File picker unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    /** r11 L-3: encodes [PendingImageTarget] for [onSaveInstanceState]. */
    private fun encodePendingImageTarget(target: PendingImageTarget?): String? = when (target) {
        null -> null
        is PendingImageTarget.CanvasWallpaper -> "canvas"
        is PendingImageTarget.Tile -> "tile|${target.r}|${target.c}|${target.sr ?: -1}|${target.sc ?: -1}"
    }

    private fun decodePendingImageTarget(raw: String): PendingImageTarget? = when {
        raw == "canvas" -> PendingImageTarget.CanvasWallpaper
        raw.startsWith("tile|") -> {
            val p = raw.split('|')
            if (p.size == 5) {
                val r = p[1].toIntOrNull() ?: return null
                val c = p[2].toIntOrNull() ?: return null
                val sr = p[3].toIntOrNull()?.takeIf { it >= 0 }
                val sc = p[4].toIntOrNull()?.takeIf { it >= 0 }
                PendingImageTarget.Tile(r = r, c = c, sr = sr, sc = sc)
            } else {
                null
            }
        }
        else -> null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // r11 L-3: carry the pending image-pick target across process death — Android
        // still delivers the pending onActivityResult into the recreated instance,
        // where the target used to be null and the completed pick died on `?: return`.
        encodePendingImageTarget(pendingImageTarget)?.let { outState.putString("pendingImgTarget", it) }
    }

    @Suppress("DEPRECATION")
    private fun launchDropFolderPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        runCatching { startActivityForResult(intent, REQ_PICK_DROP_FOLDER) }.onFailure {
            Toast.makeText(this, "Folder picker unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Handled directly on Activity without AndroidX dependencies")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) {
            if (requestCode == REQ_PICK_LOCAL_IMAGE) pendingImageTarget = null
            return
        }
        val uri = data.data ?: return

        when (requestCode) {
            REQ_PICK_LOCAL_IMAGE -> {
                val target = pendingImageTarget ?: return
                pendingImageTarget = null
                Toast.makeText(this, "Importing image...", Toast.LENGTH_SHORT).show()
                AssetRepository.importLocalImage(this, uri) { storedFileName ->
                    if (isDestroyed || isFinishing) return@importLocalImage
                    if (storedFileName == null) {
                        Toast.makeText(this, "Could not decode selected image", Toast.LENGTH_SHORT).show()
                        return@importLocalImage
                    }
                    when (target) {
                        PendingImageTarget.CanvasWallpaper -> {
                            // Route into an open Theme Studio's draft when present (the
                            // studio's dismiss-revert would otherwise clobber a plain
                            // store write and discard the user's in-progress edits).
                            val sink = ThemeStudioModal.canvasImageSink
                            if (sink != null) {
                                sink(storedFileName)
                            } else {
                                store.updateTheme { it.copy(canvasImageFile = storedFileName) }
                            }
                        }
                        is PendingImageTarget.Tile -> updateTile(target.r, target.c, target.sr, target.sc) {
                            it.copy(backdropType = BackdropType.IMAGE_FILE, bgImageFile = storedFileName)
                        }
                    }
                }
            }
            REQ_PICK_DROP_FOLDER -> {
                // Round-16 F3: release the previous folder's persisted grant before
                // taking the new one — grants were only ever TAKEN, so repeated folder
                // changes bled persisted-grant slots (512 per app) and kept read access
                // alive on abandoned folders. Re-picking the same folder skips the
                // release (dropping the grant we are about to re-take would be churn).
                val previous = store.layout.dropFolderUri
                if (previous.isNotBlank() && previous != uri.toString()) {
                    runCatching {
                        contentResolver.releasePersistableUriPermission(
                            Uri.parse(previous),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                }
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                store.updateLayout { it.copy(dropFolderUri = uri.toString()) }
                hardware.scanIncomingDropFolder()
                Toast.makeText(this, "Drop folder linked", Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        private const val REQ_PICK_LOCAL_IMAGE = 1001
        private const val REQ_PICK_DROP_FOLDER = 1002
        private const val REQ_RUNTIME_PERMISSIONS = 1003
    }
}
