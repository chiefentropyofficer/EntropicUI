package com.entropic.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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

        store = EntropicStore(this)
        hardware = HardwareBridge(this, store)

        buildRootHierarchy()
        applyImmersiveMode()
        registerBackGuard()

        store.addListener(storeListener)
        hardware.start()
        renderDirtyLayers(forceAll = true)

        if (!store.layout.firstLaunchDone && !firstLaunchChecked) {
            firstLaunchChecked = true
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed && !store.layout.firstLaunchDone) {
                    openAudioWizard(isFirstLaunch = true)
                }
            }, 350L)
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        hardware.onForegroundResume()
        updateClockText()
        scheduleNextClockTick()
        syncGeometryOverlays()
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(clockTick)
        hardware.onForegroundPause()
        DesktopContextMenu.dismiss()
        DesktopPopovers.dismiss()
        store.flushNow()
    }

    override fun onDestroy() {
        store.removeListener(storeListener)
        hardware.stop()
        store.flushNow()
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    private fun registerBackGuard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) { handleEscapeStack() }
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
            if (searchOverlay.handleMoveKey(event.keyCode)) {
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                handleEscapeStack()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_ALL_APPS ||
                (event.keyCode == KeyEvent.KEYCODE_SPACE && event.isAltPressed)
            ) {
                if (store.layout.appDrawerEnabled) {
                    appDrawerOverlay.toggle()
                    return true
                }
            }
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                mainHandler.postDelayed({ hardware.refreshAudioState() }, 120L)
                return super.dispatchKeyEvent(event)
            }

            val typingFocused = currentFocus is EditText
            if (!typingFocused && !settingsOverlay.isDrawerOpen && !searchOverlay.isExpandedOrMoving() && !appDrawerOverlay.isOpen) {
                when {
                    event.keyCode == KeyEvent.KEYCODE_SPACE && store.layout.searchEnabled -> {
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
        return super.dispatchKeyEvent(event)
    }

    private fun launchByShortcutSlot(slotIndex: Int) {
        val grid = store.layout.grid
        val flatTiles = ArrayList<TileSpec>()
        for (r in 0 until grid.rows) {
            for (c in 0 until grid.cols) {
                val cell = grid.cellAt(r, c)
                if (!cell.isSubdivided) {
                    flatTiles.add(cell.hero)
                } else {
                    for (sr in 0 until cell.subRows) {
                        for (sc in 0 until cell.subCols) {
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

        shellContainer.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        shellContainer.addView(bodyContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        dockHoverLabel = TextView(this).apply {
            visibility = View.GONE
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(11), dp(4), dp(11), dp(4))
            elevation = dpF(14f)
        }

        searchOverlay = SearchCapsuleOverlay(
            context = this,
            store = store,
            hardware = hardware,
            onOpenSettingsSection = { secId -> settingsOverlay.open(secId) },
            onOpenAudioWizard = { openAudioWizard(isFirstLaunch = false) },
            onRequestIconPicker = { openSearchIconPicker() },
            onOpenAllApps = { openAllAppsModal() },
            onOpenThemeStudio = { openThemeStudio() }
        )

        appDrawerOverlay = AppDrawerOverlay(
            context = this,
            store = store,
            hardware = hardware,
            onOpenSettings = { settingsOverlay.open() },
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
            onPickCanvasLocalImage = { launchLocalImagePicker(PendingImageTarget.CanvasWallpaper) },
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
        rootFrame.addView(dockHoverLabel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ))
        rootFrame.addView(searchOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        rootFrame.addView(appDrawerOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        rootFrame.addView(targetHighlightOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        rootFrame.addView(settingsOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        shellContainer.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.width != lastShellW || v.height != lastShellH) {
                lastShellW = v.width
                lastShellH = v.height
                syncGeometryOverlays()
            }
        }

        setContentView(rootFrame)
    }

    // ========================================================================
    // GRANULAR STATE RENDERING
    // ========================================================================

    private fun renderDirtyLayers(forceAll: Boolean = false) {
        val theme = store.theme
        val layoutState = store.layout
        val rt = store.runtime

        val safePx = dp(layoutState.scales.tvSafeMarginDp)
        if (shellContainer.paddingLeft != safePx || shellContainer.paddingTop != safePx) {
            shellContainer.setPadding(safePx, safePx, safePx, safePx)
        }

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

        appDrawerOverlay.syncWithState()
        settingsOverlay.syncWithState()
        rootFrame.post { syncGeometryOverlays() }
    }

    private fun buildTopBarSignature(th: ThemeState, ls: LayoutState, rt: RuntimeState): String = buildString {
        append(th.canvasBg).append('|').append(th.surfaceBg).append('|').append(th.accent).append('|')
        append(th.textPrimary).append('|').append(th.textMuted).append('|').append(th.border).append('|')
        append(ls.trayEnabled).append('|').append(ls.trayItems.joinToString(",") { "${it.id.name}:${it.enabled}" }).append('|')
        append(ls.scales.globalScalePct).append('|').append(ls.searchPlacement.name).append('|')
        append(ls.scales.clockScaleSp).append('|').append(ls.scales.trayIconDp).append('|')
        append(ls.scales.traySpacingDp).append('|').append(ls.scales.settingsGearDp).append('|')
        append(ls.use24HourClock).append('|').append(ls.showDateInClock).append('|').append(ls.audioMode.name).append('|')
        append(rt.isProjecting).append('|').append(rt.externalDisplayName).append('|')
        append(rt.latestDropApkName).append('|').append(rt.touchEditMode).append('|')
        append(rt.entropicLinuxInstalled).append('|').append(rt.entropicDistros.size).append('|').append(rt.runningDistroCount)
    }

    private fun updateTopBarTelemetryInPlace(theme: ThemeState, rt: RuntimeState) {
        updateClockText()
        val fgColor = safeColor(theme.textPrimary)

        volumeGlyphRef?.let { g ->
            val volLevel = when {
                rt.isMuted || rt.volumePct <= 0 -> 0
                rt.volumePct < 45 -> 1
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
            tv.setTextColor(if (rt.batteryTempC >= 41f) Color.parseColor("#FF7A45") else fgColor)
        }
    }

    private fun buildWorkspaceSignature(th: ThemeState, ls: LayoutState, rt: RuntimeState): String = buildString {
        append(th.surfaceBg).append('|').append(th.surfaceAlpha).append('|').append(th.accent).append('|')
        append(th.accentSecondary).append('|').append(th.textPrimary).append('|').append(th.textMuted).append('|')
        append(th.border).append('|').append(th.dockBg).append('|').append(th.dockAlpha).append('|')
        append(th.heroCornerDp).append('|').append(th.quadrantCornerDp).append('|')
        append(th.dockCornerDp).append('|').append(th.scrimStrength).append('|')
        append(ls.grid.toJson().toString()).append('|')
        append(ls.dockEnabled).append('|').append(ls.dockPosition.name).append('|')
        append(ls.dockPackages.joinToString(",")).append('|').append(ls.dockShowLabelsOnHover).append('|')
        append(ls.scales.heroPaddingDp).append('|').append(ls.scales.tileInsetDp).append('|')
        append(ls.scales.splitGapDp).append('|').append(ls.scales.quadrantGapDp).append('|')
        append(ls.searchPlacement.name).append('|').append(ls.search.pinnedAboveDockLeft).append('|')
        append(ls.scales.hashCode()).append('|').append(rt.touchEditMode).append('|')
        append(rt.appCatalogVersion).append('|').append(rt.entropicDistroSignature)
    }

    private fun renderCanvas(theme: ThemeState) {
        val bgStart = safeColor(theme.canvasBg)
        val bgEnd = safeColor(theme.canvasBgEnd, bgStart)
        rootFrame.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(bgStart, bgEnd)
        )

        if (theme.canvasImageFile.isNotBlank()) {
            canvasWallpaperView.visibility = View.VISIBLE
            canvasDimView.visibility = View.VISIBLE
            canvasDimView.setBackgroundColor(Color.argb(theme.canvasDimAlpha, 5, 8, 12))
            val cached = AssetRepository.getCachedBitmap(theme.canvasImageFile)
            if (cached != null) {
                canvasWallpaperView.setImageBitmap(cached)
            } else {
                AssetRepository.loadBackdropBitmap(this, theme.canvasImageFile, maxWidthPx = 1920) { bmp ->
                    if (bmp != null && !isDestroyed) {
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
        val sf = scales.scaleFactor
        val gap = dp(scales.traySpacingDp)
        val fgColor = safeColor(theme.textPrimary)
        val mutedColor = safeColor(theme.textMuted)
        val accentColor = safeColor(theme.accent)
        topBar.minimumHeight = sdp(32, sf)
        topBar.setPadding(0, 0, 0, sdp(6, sf))

        val castPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(sdp(8, sf), sdp(4, sf), sdp(9, sf), sdp(4, sf))
            val idleFill = if (rt.isProjecting) withAlpha(accentColor, 34) else withAlpha(safeColor(theme.surfaceBg), 170)
            val idleStroke = if (rt.isProjecting) accentColor else withAlpha(safeColor(theme.border), 155)
            val idleBg = GradientDrawable().apply {
                setColor(idleFill); cornerRadius = sdpF(8f, sf); setStroke(1, idleStroke)
            }
            val hoverBg = GradientDrawable().apply {
                setColor(withAlpha(accentColor, 40)); cornerRadius = sdpF(8f, sf); setStroke(1, accentColor)
            }
            background = idleBg
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                    MotionEvent.ACTION_HOVER_EXIT -> background = idleBg
                }
                false
            }
            setOnClickListener { hardware.openCastSettings() }

            val castGlyphSize = dp(scales.trayIconDp)
            addView(object : View(this@MainActivity) {
                private val d = GlyphDrawable(TrayGlyph.CAST, fgColor, accentColor, active = rt.isProjecting)
                override fun onDraw(canvas: Canvas) {
                    d.bounds = Rect(0, 0, width, height); d.draw(canvas)
                }
            }, LinearLayout.LayoutParams(castGlyphSize, castGlyphSize))

            val castLabel = if (rt.isProjecting && rt.externalDisplayName.isNotBlank()) {
                rt.externalDisplayName.take(18)
            } else if (rt.isProjecting) "Projecting" else "Cast"
            addView(TextView(this@MainActivity).apply {
                text = castLabel
                textSize = (scales.trayIconDp * 0.62f).coerceIn(11f, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (rt.isProjecting) accentColor else fgColor)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(7) }
            })
        }
        topBar.addView(castPill)

        val sessionBtn = GlyphButtonView(
            context = this, theme = theme,
            drawable = GlyphDrawable(TrayGlyph.SESSION, fgColor, accentColor),
            iconSizeDp = scales.trayIconDp, padDp = 7
        ).apply {
            contentDescription = "Session"
            setOnClickListener { anchor ->
                DesktopPopovers.showSessionPopover(
                    context = this@MainActivity, anchorRoot = rootFrame, anchorView = anchor,
                    store = store, hardware = hardware,
                    onOpenAllApps = { openAllAppsModal() },
                    onOpenAudioWizard = { openAudioWizard(isFirstLaunch = false) }
                )
            }
        }
        topBar.addView(sessionBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = gap })

        // Coexistence Hook: Top-bar EntropicLinux quick systems dropdown (only when EntropicLinux is installed)
        if (rt.entropicLinuxInstalled) {
            val greenCol = Color.parseColor("#22C55E")
            val hasRunning = rt.runningDistroCount > 0
            val linuxPill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(10), dp(6), dp(11), dp(6))
                val idleFill = if (hasRunning) withAlpha(greenCol, 34) else withAlpha(safeColor(theme.surfaceBg), 185)
                val idleStroke = if (hasRunning) greenCol else withAlpha(safeColor(theme.border), 195)
                val idleBg = GradientDrawable().apply {
                    setColor(idleFill); cornerRadius = dpF(10f); setStroke(dp(1), idleStroke)
                }
                val hoverBg = GradientDrawable().apply {
                    setColor(withAlpha(accentColor, 48)); cornerRadius = dpF(10f); setStroke(dp(1), accentColor)
                }
                background = idleBg
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = idleBg
                    }
                    false
                }
                setOnClickListener { anchor ->
                    DesktopPopovers.showEntropicLinuxPopover(
                        this@MainActivity, rootFrame, anchor, store, hardware
                    )
                }
                attachDesktopContextMenu { x, y ->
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

                val glyphPx = dp(scales.trayIconDp)
                addView(object : View(this@MainActivity) {
                    private val d = GlyphDrawable(
                        TrayGlyph.LINUX,
                        if (hasRunning) greenCol else fgColor,
                        accentColor,
                        active = hasRunning
                    )
                    override fun onDraw(canvas: Canvas) {
                        d.bounds = Rect(0, 0, width, height); d.draw(canvas)
                    }
                }, LinearLayout.LayoutParams(glyphPx, glyphPx))

                val pillLabel = when {
                    hasRunning -> "Linux · ${rt.runningDistroCount} Live"
                    rt.entropicDistros.isNotEmpty() -> "Linux (${rt.entropicDistros.size})"
                    else -> "Linux"
                }
                addView(TextView(this@MainActivity).apply {
                    text = pillLabel
                    textSize = (scales.trayIconDp * 0.60f).coerceIn(11f, 16.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(if (hasRunning) greenCol else fgColor)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(7) }
                })
            }
            topBar.addView(linuxPill, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = gap })
        }

        if (rt.touchEditMode) {
            topBar.addView(makeChipBtn(this, theme, "Edit Layout: ON", accent = true) {
                store.updateRuntime { it.copy(touchEditMode = false) }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = gap })
        }

        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        if (layoutState.searchPlacement == SearchPlacement.TOP_BAR) {
            val topSearchPill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(sdp(10, sf), sdp(4, sf), sdp(14, sf), sdp(4, sf))
                val idleBg = GradientDrawable().apply {
                    setColor(withAlpha(safeColor(theme.surfaceBg), 175))
                    cornerRadius = sdpF(8f, sf)
                    setStroke(1, withAlpha(safeColor(theme.border), 155))
                }
                val hoverBg = GradientDrawable().apply {
                    setColor(withAlpha(accentColor, 36))
                    cornerRadius = sdpF(8f, sf)
                    setStroke(1, accentColor)
                }
                background = idleBg
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = idleBg
                    }
                    false
                }
                setOnClickListener { searchOverlay.focusAndOpen() }
                val gSz = sdp(13, sf)
                addView(object : View(this@MainActivity) {
                    private val d = GlyphDrawable(TrayGlyph.SEARCH, mutedColor, accentColor)
                    override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
                }, LinearLayout.LayoutParams(gSz, gSz).apply { marginEnd = sdp(6, sf) })
                addView(TextView(this@MainActivity).apply {
                    text = "Search apps, settings…"
                    textSize = ssp(11f, sf)
                    setTextColor(mutedColor)
                })
            }
            topBar.addView(topSearchPill, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        }

        if (rt.latestDropApkName.isNotBlank()) {
            val dropPill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(5), dp(8), dp(5))
                background = GradientDrawable().apply {
                    setColor(withAlpha(accentColor, 38)); cornerRadius = dpF(10f); setStroke(dp(1), accentColor)
                }
                val iconSz = dp(16)
                addView(object : View(this@MainActivity) {
                    private val d = GlyphDrawable(TrayGlyph.DROP_APK, accentColor, accentColor)
                    override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
                }, LinearLayout.LayoutParams(iconSz, iconSz))
                addView(TextView(this@MainActivity).apply {
                    text = "Install ${rt.latestDropApkName.take(16)}"
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(fgColor)
                    setPadding(dp(6), 0, dp(8), 0)
                    setOnClickListener { hardware.installDropApk() }
                })
                addView(object : View(this@MainActivity) {
                    private val d = GlyphDrawable(TrayGlyph.CLOSE, mutedColor, accentColor)
                    override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
                }.apply { setOnClickListener { hardware.dismissCurrentDrop() } }, LinearLayout.LayoutParams(dp(14), dp(14)))
            }
            topBar.addView(dropPill, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = gap })
        }

        if (layoutState.trayEnabled) {
            val activeItems = layoutState.trayItems.filter { it.enabled }
            activeItems.forEachIndexed { idx, cfg ->
                val itemView = buildTrayItemView(cfg.id, theme, layoutState, rt, fgColor, accentColor)
                trayIconViews.add(itemView)
                topBar.addView(itemView, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (idx > 0) marginStart = gap })
            }
        }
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
                    else -> 3
                }
                val g = GlyphDrawable(
                    glyph = TrayGlyph.VOLUME, color = fgColor, accentColor = accentColor,
                    level = volLevel, muted = rt.isMuted,
                    audioBadge = hardware.currentAudioBadge(),
                    badgeCutoutColor = safeColor(theme.surfaceBg)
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
                val g = GlyphDrawable(
                    glyph = TrayGlyph.BLUETOOTH, color = fgColor, accentColor = accentColor,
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
                val g = GlyphDrawable(
                    glyph = TrayGlyph.WIFI, color = fgColor, accentColor = accentColor,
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
                setPadding(dp(9), dp(6), dp(9), dp(6))
                background = GradientDrawable().apply {
                    setColor(withAlpha(safeColor(theme.surfaceBg), 175))
                    cornerRadius = dpF(10f)
                    setStroke(dp(1), withAlpha(safeColor(theme.border), 190))
                }
                val batIconPx = dp(scales.trayIconDp)
                val g = GlyphDrawable(
                    glyph = TrayGlyph.BATTERY, color = fgColor, accentColor = accentColor,
                    level = rt.batteryPct, charging = rt.isCharging
                )
                batteryGlyphRef = g
                val batIcon = object : View(this@MainActivity) {
                    override fun onDraw(canvas: Canvas) { g.bounds = Rect(0, 0, width, height); g.draw(canvas) }
                }
                batteryIconRef = batIcon
                addView(batIcon, LinearLayout.LayoutParams(batIconPx, batIconPx))

                val tempPart = if (rt.batteryTempC >= 15f) {
                    String.format(Locale.getDefault(), " · %.1f°C", rt.batteryTempC)
                } else ""
                val batTv = TextView(this@MainActivity).apply {
                    text = "${rt.batteryPct}%$tempPart"
                    textSize = (scales.trayIconDp * 0.56f).coerceIn(10.5f, 16f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(if (rt.batteryTempC >= 41f) Color.parseColor("#FF7A45") else fgColor)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                }
                batteryTextRef = batTv
                addView(batTv)
                setOnClickListener {
                    val stateStr = if (rt.isCharging) "Charging" else "Battery"
                    val tStr = String.format(Locale.getDefault(), "%.1f°C", rt.batteryTempC)
                    Toast.makeText(this@MainActivity, "$stateStr ${rt.batteryPct}% • Thermal $tStr", Toast.LENGTH_SHORT).show()
                }
            }
            TrayItemId.CLOCK -> TextView(this).apply {
                textSize = scales.clockScaleSp.toFloat()
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fgColor)
                setPadding(dp(11), dp(5), dp(11), dp(5))
                val idleBg = GradientDrawable().apply {
                    setColor(withAlpha(safeColor(theme.surfaceBg), 175)); cornerRadius = dpF(10f); setStroke(dp(1), withAlpha(safeColor(theme.border), 190))
                }
                val hoverBg = GradientDrawable().apply {
                    setColor(withAlpha(accentColor, 32)); cornerRadius = dpF(10f); setStroke(dp(1), accentColor)
                }
                background = idleBg
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = idleBg
                    }
                    false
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
                setOnClickListener { settingsOverlay.toggle() }
                settingsGearView = this
            }
            TrayItemId.POWER -> GlyphButtonView(
                context = this, theme = theme,
                drawable = GlyphDrawable(TrayGlyph.POWER, fgColor, Color.parseColor("#FF5C6C")),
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

        val grid = layoutState.grid
        val rows = grid.rows.coerceIn(1, 4)
        val cols = grid.cols.coerceIn(1, 8)
        val scales = layoutState.scales

        val baseDensity = (1.0f / max(rows * 0.72f, cols * 0.44f)).coerceIn(0.42f, 1.0f)
        val gridPadDp = scales.heroPaddingDp.coerceIn(0, 44)
        // Normalized padding pressure (0.0 at 0dp -> 0.28 at 44dp) so growing gutters shrinks tiles
        val paddingShrink = (gridPadDp / 44f) * 0.28f
        val outerDensity = (baseDensity * (1.0f - paddingShrink)).coerceIn(0.32f, 1.0f)

        val framePadPx = (dp(gridPadDp) * 0.5f * baseDensity.coerceIn(0.35f, 1.0f)).toInt()
        val searchBottomReservePx = searchOverlay.getReservedBottomInsetPx(activeDockView?.let { viewRectInRootInt(it) })
        workspaceContainer.setPadding(framePadPx, framePadPx, framePadPx, framePadPx + searchBottomReservePx)

        val gutterWeight = (scales.splitGapDp + gridPadDp * 0.75f) * baseDensity.coerceIn(0.35f, 1.0f)
        val splitGap = max(dp(2), dp(gutterWeight.toInt()))
        val quadGap = max(dp(2), (splitGap * 0.55f).toInt())
        var shortcutCounter = 1

        for (r in 0 until rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }
            for (c in 0 until cols) {
                val cell = grid.cellAt(r, c)
                val colParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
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

        if (layoutState.dockEnabled) {
            val dockView = FloatingDockView(
                context = this, theme = theme, dockConfig = layoutState,
                touchEditMode = rt.touchEditMode,
                onAddApps = { openDockPicker() },
                onIconContextMenu = { idx, pkg, x, y -> showDockIconMenu(idx, pkg, x, y) },
                onDockContextMenu = { x, y -> showDockBarMenu(x, y) },
                onHoverAppLabel = { label -> updateDockHoverLabel(label) }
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
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dockOffset })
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
        dockHoverLabel.background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.surfaceBg), 240))
            cornerRadius = dpF(8f)
            setStroke(dp(1), safeColor(theme.accent))
        }
        val safeMargin = dp(store.layout.scales.tvSafeMarginDp)
        val lp = (dockHoverLabel.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = when (store.layout.dockPosition) {
                DockPosition.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                DockPosition.LEFT -> Gravity.START or Gravity.BOTTOM
                DockPosition.RIGHT -> Gravity.END or Gravity.BOTTOM
            }
            val dockH = activeDockView?.height ?: dp(64)
            val dockW = activeDockView?.width ?: dp(64)
            setMargins(
                if (store.layout.dockPosition == DockPosition.LEFT) safeMargin + dockW + dp(12) else safeMargin,
                0,
                if (store.layout.dockPosition == DockPosition.RIGHT) safeMargin + dockW + dp(12) else safeMargin,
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
        val topRect = viewRectInRootInt(topBar) ?: Rect()
        val dockRect = activeDockView?.let { viewRectInRootInt(it) }
        searchOverlay.syncWithState(topRect, dockRect)
        appDrawerOverlay.updateAnchorBounds(topRect, dockRect)
        settingsOverlay.updateAnchorBounds(topRect, dockRect)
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
            HighlightTarget.SEARCH_CAPSULE -> listOfNotNull(searchOverlay.getCapsuleScreenRect())
            HighlightTarget.WORKSPACE_FRAME -> listOfNotNull(viewRectInRoot(workspaceContainer))
            HighlightTarget.NONE -> emptyList()
        }
        targetHighlightOverlay.updateHighlight(rects, store.runtime.highlightBadgeText, store.theme)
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

    private fun viewRectInRootInt(view: View): Rect? {
        val rf = viewRectInRoot(view) ?: return null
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
            st.copy(grid = st.grid.withCellAt(r, c, cur.copy(subRows = subRows.coerceIn(1, 4), subCols = subCols.coerceIn(1, 4))))
        }
    }

    private fun showTileContextMenu(r: Int, c: Int, sr: Int?, sc: Int?, x: Float, y: Float) {
        val cell = store.layout.grid.cellAt(r, c)
        val tile = if (sr == null || sc == null) cell.hero else cell.tileAt(sr, sc)

        val boundApp = if (tile.packageName.isNotBlank()) AppCatalog.getApp(this, tile.packageName) else null
        val actions = buildList {
            if (tile.packageName.isNotBlank()) {
                add(ContextAction("Launch") { AppCatalog.launch(this@MainActivity, tile.packageName) })
                if (boundApp != null && boundApp.isEntropicDistro && boundApp.distroId.isNotBlank()) {
                    add(ContextAction("Launch in Safe 2D") {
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
            ContextAction("Open App Drawer") { appDrawerOverlay.open() },
            ContextAction("Theme Studio") { openThemeStudio() },
            ContextAction("Open Settings") { settingsOverlay.open() },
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
            ContextAction(if (ls.searchPlacement != SearchPlacement.HIDDEN) "Hide Search" else "Show Search") {
                store.updateLayout {
                    val next = if (it.searchPlacement == SearchPlacement.HIDDEN) SearchPlacement.FLOATING else SearchPlacement.HIDDEN
                    it.copy(searchPlacement = next, searchEnabled = next != SearchPlacement.HIDDEN)
                }
            },
            ContextAction(if (ls.appDrawerEnabled) "Hide Corner App Drawer" else "Show Corner App Drawer") {
                store.updateLayout { it.copy(appDrawerEnabled = !it.appDrawerEnabled) }
            },
            ContextAction("Audio Setup Wizard", dividerAbove = true) { openAudioWizard(isFirstLaunch = false) }
        )
        DesktopContextMenu.show(this, rootFrame, store.theme, x, y, actions)
    }

    private fun openDockPicker() {
        DesktopDialogs.showDockMultiPicker(this, store.theme, store.layout.dockPackages) { updated ->
            store.updateLayout { it.copy(dockPackages = updated) }
        }
    }

    private fun showDockIconMenu(index: Int, pkg: String, x: Float, y: Float) {
        val vertical = store.layout.dockPosition != DockPosition.BOTTOM
        val boundApp = AppCatalog.getApp(this, pkg)
        val actions = buildList {
            add(ContextAction("Launch") { AppCatalog.launch(this@MainActivity, pkg) })
            if (boundApp != null && boundApp.isEntropicDistro && boundApp.distroId.isNotBlank()) {
                add(ContextAction("Launch in Safe 2D") {
                    EntropicLinuxBridge.launchDistro(this@MainActivity, boundApp.distroId, safe2d = true)
                })
                add(ContextAction("Manage in EntropicLinux") {
                    EntropicLinuxBridge.openConsole(this@MainActivity, focusDistroId = boundApp.distroId)
                })
            }
            if (index > 0) {
                add(ContextAction(if (vertical) "Move Up" else "Move Left") {
                    store.updateLayout { st ->
                        val list = st.dockPackages.toMutableList()
                        val item = list.removeAt(index)
                        list.add(index - 1, item)
                        st.copy(dockPackages = list)
                    }
                })
            }
            if (index < store.layout.dockPackages.lastIndex) {
                add(ContextAction(if (vertical) "Move Down" else "Move Right") {
                    store.updateLayout { st ->
                        val list = st.dockPackages.toMutableList()
                        val item = list.removeAt(index)
                        list.add(index + 1, item)
                        st.copy(dockPackages = list)
                    }
                })
            }
            add(ContextAction("App Info") { AppCatalog.openAppInfo(this@MainActivity, pkg) })
            add(ContextAction("Add / Manage Apps", dividerAbove = true) { openDockPicker() })
            add(ContextAction("Remove from Dock", destructive = true) {
                store.updateLayout { st ->
                    st.copy(dockPackages = st.dockPackages.toMutableList().also { it.removeAt(index) })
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
                ContextAction("Dock Settings", dividerAbove = true) { settingsOverlay.open("dock") },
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
            appDrawerOverlay.open()
        } else {
            DesktopDialogs.showSingleAppPicker(this, store.theme, "All Apps") { app ->
                AppCatalog.launch(this, app.launchKey)
            }
        }
    }

    private fun openAudioWizard(isFirstLaunch: Boolean) {
        AudioSetupWizardModal.show(this, store, hardware, isFirstLaunch = isFirstLaunch) {
            hardware.refreshPrivileges()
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
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data ?: return

        when (requestCode) {
            REQ_PICK_LOCAL_IMAGE -> {
                val target = pendingImageTarget ?: return
                pendingImageTarget = null
                Toast.makeText(this, "Importing image...", Toast.LENGTH_SHORT).show()
                AssetRepository.importLocalImage(this, uri) { storedFileName ->
                    if (storedFileName == null) {
                        Toast.makeText(this, "Could not decode selected image", Toast.LENGTH_SHORT).show()
                        return@importLocalImage
                    }
                    when (target) {
                        PendingImageTarget.CanvasWallpaper -> store.updateTheme { it.copy(canvasImageFile = storedFileName) }
                        is PendingImageTarget.Tile -> updateTile(target.r, target.c, target.sr, target.sc) {
                            it.copy(backdropType = BackdropType.IMAGE_FILE, bgImageFile = storedFileName)
                        }
                    }
                }
            }
            REQ_PICK_DROP_FOLDER -> {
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
    }
}
