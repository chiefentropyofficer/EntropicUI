package com.entropic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Calm, desktop-first Bottom-Right App Drawer Overlay.
 *
 * - Strictly clamped inside `ViewportLayoutSolver.computeSafeFrame(...)` so it never overlaps
 *   the Top Bar or Dock on any orientation or projection resolution.
 * - Single focal entry point: top Search input gets focal elevation; everything else recedes.
 * - Two genuinely distinct desktop modes persisted in `LayoutState.appDrawerStyle`:
 *   1. `INDEX` — 2-pane command menu (hairline left category/Linux rail + 2-column compact app list)
 *   2. `GRID`  — Spacious bare-icon atlas (borderless underlined tabs + 5-6 col bare-icon grid)
 * - Standalone-safe: zero Linux chrome when `com.entropic.linux` is not installed.
 */
class AppDrawerOverlay(
    context: Context,
    private val store: EntropicStore,
    private val hardware: HardwareBridge,
    private val onOpenSettings: () -> Unit,
    private val onOpenThemeStudio: () -> Unit,
    private val onOpenAudioWizard: () -> Unit
) : FrameLayout(context) {

    var isOpen: Boolean = false
        private set

    private var currentQuery: String = ""
    private var selectedCategory: String = CAT_ALL
    private var lastTriggerSig: String = ""
    private var lastPopupDataSig: String = ""
    private var lastTopBarRect: Rect? = null
    private var lastDockRect: Rect? = null
    private var topFilteredApp: InstalledApp? = null

    private val backdropScrim = View(context).apply {
        visibility = GONE
        setBackgroundColor(Color.argb(36, 0, 0, 0))
        setOnClickListener { close() }
    }

    private val popupCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        isClickable = true
        isFocusable = true
        elevation = context.dpF(20f)
    }

    private val cornerTrigger = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        elevation = context.dpF(12f)
    }

    private var activeSearchInput: EditText? = null
    private var activeBodySlot: LinearLayout? = null
    private var activeCountLabel: TextView? = null

    init {
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false

        addView(backdropScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(popupCard, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
        addView(cornerTrigger, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))

        cornerTrigger.setOnClickListener { toggle() }
        cornerTrigger.attachDesktopContextMenu { x, y -> showTriggerContextMenu(x, y) }
    }

    fun updateAnchorBounds(topBarRect: Rect?, dockRect: Rect?) {
        lastTopBarRect = topBarRect?.let { Rect(it) }
        lastDockRect = dockRect?.let { Rect(it) }
        if (isOpen) applySafePopupGeometry()
    }

    fun open() {
        DesktopContextMenu.dismiss()
        DesktopPopovers.dismiss()
        isOpen = true
        backdropScrim.visibility = VISIBLE
        popupCard.visibility = VISIBLE
        buildPopupChrome()
        populateDynamicContent()
        lastPopupDataSig = computePopupDataSig()
        renderTrigger()

        popupCard.alpha = 0f
        popupCard.translationY = context.dpF(10f)
        popupCard.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(125L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        activeSearchInput?.requestFocus()
    }

    private fun computePopupDataSig(): String {
        val ls = store.layout
        val th = store.theme
        val rt = store.runtime
        return "${th.surfaceBg}|${th.canvasBg}|${th.accent}|${th.border}|${th.textPrimary}|${ls.appDrawerStyle.name}|${ls.scales.globalScalePct}|${ls.dockPackages.joinToString(",")}|${rt.appCatalogVersion}|${rt.entropicDistroSignature}|${rt.touchEditMode}"
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        hideKeyboard()
        backdropScrim.visibility = GONE
        popupCard.visibility = GONE
        renderTrigger()
    }

    fun toggle() {
        if (isOpen) close() else open()
    }

    fun syncWithState() {
        val ls = store.layout
        val th = store.theme
        val rt = store.runtime

        if (!ls.appDrawerEnabled) {
            if (isOpen) close()
            cornerTrigger.visibility = GONE
            return
        }
        cornerTrigger.visibility = VISIBLE

        val trigSig = "${th.surfaceBg}|${th.accent}|${th.border}|${th.textPrimary}|${ls.scales.tvSafeMarginDp}|${ls.scales.globalScalePct}|${ls.dockEnabled}|${ls.dockPosition.name}|${ls.appDrawerStyle.name}|$isOpen|${rt.runningDistroCount}"
        if (trigSig != lastTriggerSig) {
            lastTriggerSig = trigSig
            renderTrigger()
        }

        if (isOpen) {
            val popupSig = computePopupDataSig()
            if (popupSig != lastPopupDataSig) {
                lastPopupDataSig = popupSig
                val chromeTag = "${ls.appDrawerStyle.name}|${th.surfaceBg}|${th.accent}|${ls.scales.globalScalePct}|${rt.touchEditMode}"
                if (popupCard.tag != chromeTag) {
                    buildPopupChrome()
                }
                populateDynamicContent()
            }
        }
    }

    fun getTriggerScreenRect(): Rect? {
        if (cornerTrigger.visibility != VISIBLE || cornerTrigger.width <= 0 || cornerTrigger.height <= 0) return null
        val lp = cornerTrigger.layoutParams as? LayoutParams ?: return null
        val left = (width - lp.rightMargin - cornerTrigger.width).coerceAtLeast(0)
        val top = (height - lp.bottomMargin - cornerTrigger.height).coerceAtLeast(0)
        return Rect(left, top, left + cornerTrigger.width, top + cornerTrigger.height)
    }

    // ========================================================================
    // BOTTOM-RIGHT FLOATING CORNER TRIGGER
    // ========================================================================

    private fun renderTrigger() {
        val theme = store.theme
        val ls = store.layout
        val rt = store.runtime
        val sf = ls.scales.scaleFactor
        val accent = safeColor(theme.accent)
        val fg = safeColor(theme.textPrimary)
        val safePx = context.dp(ls.scales.tvSafeMarginDp.coerceAtLeast(8))

        cornerTrigger.removeAllViews()
        cornerTrigger.setPadding(context.sdp(10, sf), context.sdp(6, sf), context.sdp(11, sf), context.sdp(6, sf))

        val idleBg = GradientDrawable().apply {
            setColor(withAlpha(if (isOpen) accent else safeColor(theme.surfaceBg), if (isOpen) 44 else 210))
            cornerRadius = context.sdpF(10f, sf)
            setStroke(1, if (isOpen) accent else withAlpha(safeColor(theme.border), 175))
        }
        val hoverBg = GradientDrawable().apply {
            setColor(withAlpha(accent, 42))
            cornerRadius = context.sdpF(10f, sf)
            setStroke(1, accent)
        }
        cornerTrigger.background = idleBg
        cornerTrigger.setOnHoverListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> cornerTrigger.background = hoverBg
                MotionEvent.ACTION_HOVER_EXIT -> cornerTrigger.background = idleBg
            }
            false
        }

        val iconPx = context.sdp(15, sf)
        cornerTrigger.addView(object : View(context) {
            private val d = GlyphDrawable(TrayGlyph.APP_GRID, fg, accent, active = isOpen)
            override fun onDraw(canvas: Canvas) {
                d.bounds = Rect(0, 0, width, height)
                d.draw(canvas)
            }
        }, LinearLayout.LayoutParams(iconPx, iconPx))

        cornerTrigger.addView(TextView(context).apply {
            text = "Apps"
            textSize = context.ssp(11.5f, sf)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (isOpen) accent else fg)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.sdp(5, sf) }
        })

        if (rt.runningDistroCount > 0) {
            val dotSz = context.sdp(6, sf)
            cornerTrigger.addView(View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#22C55E"))
                }
                layoutParams = LinearLayout.LayoutParams(dotSz, dotSz).apply {
                    marginStart = context.sdp(5, sf)
                }
            })
        }

        val lp = (cornerTrigger.layoutParams as? LayoutParams)
            ?: LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
        lp.gravity = Gravity.BOTTOM or Gravity.END
        lp.rightMargin = safePx
        lp.bottomMargin = safePx
        cornerTrigger.layoutParams = lp
    }

    // ========================================================================
    // STRICT SAFE-FRAME GEOMETRY (NEVER OVERLAPS TOP BAR OR DOCK)
    // ========================================================================

    private fun applySafePopupGeometry() {
        val ls = store.layout
        val sf = ls.scales.scaleFactor
        val dm = context.resources.displayMetrics
        val availW = if (width > 0) width else dm.widthPixels
        val availH = if (height > 0) height else dm.heightPixels
        val marginPx = context.dp(ls.scales.tvSafeMarginDp.coerceAtLeast(8))
        val gapPx = context.dp(8)

        val safeFrame = ViewportLayoutSolver.computeSafeFrame(
            viewportW = availW,
            viewportH = availH,
            marginPx = marginPx,
            topBarRect = lastTopBarRect,
            dockRect = lastDockRect,
            dockEnabled = ls.dockEnabled,
            dockPosition = ls.dockPosition,
            gapPx = gapPx
        )

        // Ensure extra bottom clearance for the corner trigger when dock is not bottom
        if (!ls.dockEnabled || ls.dockPosition != DockPosition.BOTTOM) {
            val trigH = if (cornerTrigger.height > 0) cornerTrigger.height else context.dp(34)
            safeFrame.bottom = min(safeFrame.bottom, availH - marginPx - trigH - gapPx)
        }

        val maxSafeW = max(240, safeFrame.width())
        val maxSafeH = max(180, safeFrame.height())

        val desiredW = when (ls.appDrawerStyle) {
            AppDrawerStyle.INDEX -> min(context.sdp(610, sf), (availW * 0.72f).toInt())
            AppDrawerStyle.GRID -> min(context.sdp(650, sf), (availW * 0.76f).toInt())
        }
        val desiredH = when (ls.appDrawerStyle) {
            AppDrawerStyle.INDEX -> min(context.sdp(460, sf), maxSafeH)
            AppDrawerStyle.GRID -> min(context.sdp(480, sf), maxSafeH)
        }

        val finalW = desiredW.coerceIn(min(260, maxSafeW), maxSafeW)
        val finalH = desiredH.coerceIn(min(180, maxSafeH), maxSafeH)

        val lp = (popupCard.layoutParams as? LayoutParams)
            ?: LayoutParams(finalW, finalH, Gravity.TOP or Gravity.START)
        lp.width = finalW
        lp.height = finalH
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = (safeFrame.right - finalW).coerceAtLeast(safeFrame.left)
        lp.topMargin = (safeFrame.bottom - finalH).coerceAtLeast(safeFrame.top)
        popupCard.layoutParams = lp
    }

    // ========================================================================
    // CALM 2-BAND POPUP CHROME (SEARCH ANCHOR + WORKSPACE + QUIET 28dp FOOTER)
    // ========================================================================

    private fun buildPopupChrome() {
        val theme = store.theme
        val ls = store.layout
        val sf = ls.scales.scaleFactor
        val style = ls.appDrawerStyle
        val accent = safeColor(theme.accent)
        val fg = safeColor(theme.textPrimary)
        val muted = safeColor(theme.textMuted)

        applySafePopupGeometry()

        popupCard.tag = "${style.name}|${theme.surfaceBg}|${theme.accent}|${ls.scales.globalScalePct}|${store.runtime.touchEditMode}"
        popupCard.removeAllViews()
        val pad = context.sdp(12, sf)
        popupCard.setPadding(pad, pad, pad, context.sdp(6, sf))
        popupCard.background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.surfaceBg), 244))
            cornerRadius = context.sdpF(14f, sf)
            setStroke(1, withAlpha(safeColor(theme.border), 175))
        }

        // Band 1: Sole focal entry point (Search input + subtle Index | Grid switcher)
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val searchBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.sdp(10, sf), context.sdp(6, sf), context.sdp(8, sf), context.sdp(6, sf))
            background = GradientDrawable().apply {
                setColor(blendColors(safeColor(theme.surfaceBg), Color.WHITE, if (isLightColor(safeColor(theme.surfaceBg))) 0.14f else 0.06f))
                cornerRadius = context.sdpF(9f, sf)
                setStroke(1, withAlpha(accent, 155))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        searchBox.addView(object : View(context) {
            private val d = GlyphDrawable(TrayGlyph.SEARCH, accent, accent)
            override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
        }, LinearLayout.LayoutParams(context.sdp(14, sf), context.sdp(14, sf)).apply { marginEnd = context.sdp(8, sf) })

        val searchInput = EditText(context).apply {
            hint = if (store.runtime.entropicLinuxInstalled) {
                "Search apps & Linux…"
            } else {
                "Search apps…"
            }
            setText(currentQuery)
            setSelection(currentQuery.length)
            textSize = context.ssp(12.5f, sf)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            background = null
            setPadding(0, 0, 0, 0)
            setTextColor(fg)
            setHintTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearBtn = TextView(context).apply {
            text = "×"
            textSize = context.ssp(14f, sf)
            setTextColor(muted)
            setPadding(context.sdp(5, sf), 0, context.sdp(2, sf), 0)
            visibility = if (currentQuery.isNotBlank()) VISIBLE else GONE
            setOnClickListener { searchInput.setText("") }
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentQuery = s?.toString() ?: ""
                clearBtn.visibility = if (currentQuery.isNotBlank()) VISIBLE else GONE
                populateDynamicContent()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        searchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event != null && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                topFilteredApp?.let { app ->
                    close()
                    AppCatalog.launch(context, app.launchKey)
                    return@setOnEditorActionListener true
                }
            }
            false
        }
        activeSearchInput = searchInput
        searchBox.addView(searchInput)
        searchBox.addView(clearBtn)
        topRow.addView(searchBox)

        // Quiet segmented mode toggle: Index | Grid (no heavy outer box)
        val modeToggle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.sdp(8, sf) }
        }
        modeToggle.addView(makeModeTab("Index", style == AppDrawerStyle.INDEX, theme, sf) {
            if (store.layout.appDrawerStyle != AppDrawerStyle.INDEX) {
                store.updateLayout(recordUndo = false) { it.copy(appDrawerStyle = AppDrawerStyle.INDEX) }
            }
        })
        modeToggle.addView(makeModeTab("Grid", style == AppDrawerStyle.GRID, theme, sf) {
            if (store.layout.appDrawerStyle != AppDrawerStyle.GRID) {
                store.updateLayout(recordUndo = false) { it.copy(appDrawerStyle = AppDrawerStyle.GRID) }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.sdp(2, sf) }
        })
        topRow.addView(modeToggle)
        popupCard.addView(topRow)

        // Subtle hairline divider below search anchor
        popupCard.addView(View(context).apply {
            setBackgroundColor(withAlpha(safeColor(theme.border), 110))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = context.sdp(9, sf)
            }
        })

        // Band 2: Main Content Area (Index 2-pane OR Grid bare-icon atlas)
        val bodySlot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.sdp(6, sf)
            }
        }
        activeBodySlot = bodySlot
        popupCard.addView(bodySlot)

        // Quiet 28dp hairline footer
        popupCard.addView(View(context).apply {
            setBackgroundColor(withAlpha(safeColor(theme.border), 110))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = context.sdp(4, sf)
            }
        })

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, context.sdp(28, sf)
            )
        }
        footer.addView(makeFooterAction("Settings", TrayGlyph.GEAR, theme, sf) {
            close(); onOpenSettings()
        })
        footer.addView(makeFooterAction("Theme", TrayGlyph.PALETTE, theme, sf) {
            close(); onOpenThemeStudio()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.sdp(4, sf) }
        })
        footer.addView(makeFooterAction(
            if (store.runtime.touchEditMode) "Done Editing" else "Edit Layout",
            TrayGlyph.EDIT_PEN,
            theme,
            sf,
            active = store.runtime.touchEditMode
        ) {
            store.updateRuntime { it.copy(touchEditMode = !it.touchEditMode) }
            close()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.sdp(4, sf) }
        })

        val countLabel = TextView(context).apply {
            textSize = context.ssp(10f, sf)
            setTextColor(withAlpha(muted, 180))
            gravity = Gravity.END
            setPadding(0, 0, context.sdp(8, sf), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        activeCountLabel = countLabel
        footer.addView(countLabel)

        footer.addView(makeFooterAction("Sleep", TrayGlyph.POWER, theme, sf) {
            close()
            hardware.executePower(PowerAction.SLEEP) {
                DesktopDialogs.showAccessibilityPrompt(context, store.theme, hardware)
            }
        })
        popupCard.addView(footer)
    }

    // ========================================================================
    // LIVE DYNAMIC CONTENT RENDERER
    // ========================================================================

    private fun buildCategories(allApps: List<InstalledApp>): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        out.add(CAT_ALL to "All")
        out.add(CAT_RECENT to "Recent")
        if (store.runtime.entropicLinuxInstalled || allApps.any { it.category == AppCategory.LINUX }) {
            out.add(AppCategory.LINUX.name to "Linux")
        }
        AppCategory.values().filter { it != AppCategory.LINUX }.forEach { cat ->
            if (allApps.any { it.category == cat }) {
                out.add(cat.name to cat.label)
            }
        }
        if (out.none { it.first == selectedCategory }) {
            selectedCategory = CAT_ALL
        }
        return out
    }

    private fun populateDynamicContent() {
        val theme = store.theme
        val ls = store.layout
        val sf = ls.scales.scaleFactor
        val allApps = AppCatalog.loadLaunchableApps(context)
        val categories = buildCategories(allApps)

        val q = currentQuery.trim().lowercase(Locale.getDefault())
        val recentOrder = AppCatalog.getRecentKeys(context)

        val filtered = when {
            q.isNotEmpty() -> allApps.filter { app ->
                app.label.lowercase(Locale.getDefault()).contains(q) ||
                    app.packageName.lowercase(Locale.getDefault()).contains(q) ||
                    app.distroId.lowercase(Locale.getDefault()).contains(q) ||
                    app.badgeText.lowercase(Locale.getDefault()).contains(q)
            }.sortedWith(
                compareByDescending<InstalledApp> { it.label.lowercase(Locale.getDefault()).startsWith(q) }
                    .thenByDescending { it.isEntropicDistro }
                    .thenBy { it.label.lowercase(Locale.getDefault()) }
            )
            selectedCategory == CAT_RECENT -> {
                val map = allApps.associateBy { it.launchKey }
                recentOrder.mapNotNull { map[it] }.ifEmpty { allApps.take(16) }
            }
            selectedCategory == CAT_ALL -> allApps
            else -> allApps.filter { it.category.name == selectedCategory }
        }

        topFilteredApp = filtered.firstOrNull()
        activeCountLabel?.text = "${filtered.size} items"

        val bodySlot = activeBodySlot ?: return
        bodySlot.removeAllViews()

        if (ls.appDrawerStyle == AppDrawerStyle.INDEX) {
            renderIndexMode(bodySlot, theme, sf, categories, filtered)
        } else {
            renderGridMode(bodySlot, theme, sf, categories, filtered)
        }
    }

    // ------------------------------------------------------------------------
    // INDEX MODE: 2-Pane Command Menu (Left Rail + 2-Column Compact List)
    // ------------------------------------------------------------------------

    private fun renderIndexMode(
        container: LinearLayout,
        theme: ThemeState,
        sf: Float,
        categories: List<Pair<String, String>>,
        apps: List<InstalledApp>
    ) {
        val accent = safeColor(theme.accent)
        val muted = safeColor(theme.textMuted)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        // Left rail (~144dp scaled, subtle right hairline divider, no inner boxes)
        val railW = context.sdp(142, sf)
        val railScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(railW, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val rail = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.sdp(2, sf), context.sdp(6, sf), context.sdp(4, sf))
        }
        categories.forEach { (id, label) ->
            val selected = selectedCategory == id && currentQuery.isBlank()
            val item = TextView(context).apply {
                text = label
                textSize = context.ssp(11.5f, sf)
                typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) accent else safeColor(theme.textPrimary))
                setPadding(context.sdp(8, sf), context.sdp(6, sf), context.sdp(8, sf), context.sdp(6, sf))
                val idle = GradientDrawable().apply {
                    setColor(if (selected) withAlpha(accent, 26) else Color.TRANSPARENT)
                    cornerRadius = context.sdpF(7f, sf)
                }
                val hover = GradientDrawable().apply {
                    setColor(withAlpha(accent, 34))
                    cornerRadius = context.sdpF(7f, sf)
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
                    selectedCategory = id
                    if (currentQuery.isNotBlank()) activeSearchInput?.setText("")
                    else populateDynamicContent()
                }
            }
            rail.addView(item)
        }

        // Quiet bottom rail block for deployed EntropicLinux distros & Console (ONLY when installed)
        if (store.runtime.entropicLinuxInstalled) {
            rail.addView(View(context).apply {
                setBackgroundColor(withAlpha(safeColor(theme.border), 110))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    topMargin = context.sdp(8, sf)
                    bottomMargin = context.sdp(6, sf)
                }
            })
            rail.addView(TextView(context).apply {
                text = "LINUX"
                textSize = context.ssp(9.5f, sf)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(withAlpha(muted, 190))
                setPadding(context.sdp(8, sf), context.sdp(2, sf), context.sdp(6, sf), context.sdp(3, sf))
            })
            store.runtime.entropicDistros.filter { it.isDeployed }.forEach { d ->
                val dRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.sdp(7, sf), context.sdp(4, sf), context.sdp(6, sf), context.sdp(4, sf))
                    val idle = GradientDrawable().apply {
                        setColor(Color.TRANSPARENT); cornerRadius = context.sdpF(6f, sf)
                    }
                    val hover = GradientDrawable().apply {
                        setColor(withAlpha(accent, 30)); cornerRadius = context.sdpF(6f, sf)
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
                        close()
                        EntropicLinuxBridge.launchDistro(context, d.id)
                    }
                    attachDesktopContextMenu { x, y -> showDistroContextMenu(d, x, y) }
                }
                dRow.addView(ImageView(context).apply {
                    setImageDrawable(EntropicLinuxBridge.loadDistroIcon(context, d))
                    layoutParams = LinearLayout.LayoutParams(context.sdp(15, sf), context.sdp(15, sf)).apply {
                        marginEnd = context.sdp(6, sf)
                    }
                })
                dRow.addView(TextView(context).apply {
                    text = d.effectiveLabel
                    textSize = context.ssp(10.5f, sf)
                    setTextColor(safeColor(theme.textPrimary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (d.isRunning) {
                    dRow.addView(View(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.parseColor("#22C55E"))
                        }
                        layoutParams = LinearLayout.LayoutParams(context.sdp(5, sf), context.sdp(5, sf)).apply {
                            marginStart = context.sdp(4, sf)
                        }
                    })
                }
                rail.addView(dRow)
            }
            rail.addView(makeQuietRailLink("Console ↗", theme, sf) {
                close()
                EntropicLinuxBridge.openConsole(context)
            })
        }

        railScroll.addView(rail)
        row.addView(railScroll)

        // Subtle vertical hairline divider
        row.addView(View(context).apply {
            setBackgroundColor(withAlpha(safeColor(theme.border), 110))
            layoutParams = LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = context.sdp(8, sf)
            }
        })

        // Right pane: Compact 2-column app list (24dp icons, 32-34dp rows, zero duplicate PINNED bloat)
        val listScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        if (apps.isEmpty()) {
            listCol.addView(TextView(context).apply {
                text = "No matching apps"
                textSize = context.ssp(12f, sf)
                setTextColor(muted)
                gravity = Gravity.CENTER
                setPadding(0, context.sdp(28, sf), 0, context.sdp(28, sf))
            })
        } else {
            val cols = 2
            var i = 0
            while (i < apps.size) {
                val rLayout = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                for (c in 0 until cols) {
                    val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (c > 0) marginStart = context.sdp(4, sf)
                    }
                    if (i + c < apps.size) {
                        rLayout.addView(makeIndexAppRow(apps[i + c], theme, sf), lp)
                    } else {
                        rLayout.addView(View(context), lp)
                    }
                }
                listCol.addView(rLayout)
                i += cols
            }
        }
        listScroll.addView(listCol)
        row.addView(listScroll)
        container.addView(row)
    }

    private fun makeIndexAppRow(app: InstalledApp, theme: ThemeState, sf: Float): LinearLayout {
        val accent = safeColor(theme.accent)
        val muted = safeColor(theme.textMuted)
        val rowH = context.sdp(33, sf)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = rowH
            isFocusable = true
            isClickable = true
            setPadding(context.sdp(7, sf), context.sdp(4, sf), context.sdp(7, sf), context.sdp(4, sf))
            val idle = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = context.sdpF(7f, sf)
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 30)); cornerRadius = context.sdpF(7f, sf)
            }
            background = idle
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hover
                    MotionEvent.ACTION_HOVER_EXIT -> background = if (isFocused) hover else idle
                }
                false
            }
            setOnFocusChangeListener { _, hasFocus -> background = if (hasFocus) hover else idle }
            setOnClickListener {
                close()
                AppCatalog.launch(context, app.launchKey)
            }
            attachDesktopContextMenu { x, y -> showAppContextMenu(app, x, y) }

            val iconSz = context.sdp(24, sf)
            addView(ImageView(context).apply {
                setImageDrawable(app.icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply {
                    marginEnd = context.sdp(8, sf)
                }
            })
            addView(TextView(context).apply {
                text = app.label
                textSize = context.ssp(11.5f, sf)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(safeColor(theme.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val badgeText = when {
                app.isRunning -> "LIVE"
                app.isEntropicDistro -> "LX"
                else -> ""
            }
            if (badgeText.isNotBlank()) {
                val badgeCol = if (app.isRunning) Color.parseColor("#22C55E") else withAlpha(muted, 175)
                addView(TextView(context).apply {
                    text = badgeText
                    textSize = context.ssp(9f, sf)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(badgeCol)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = context.sdp(4, sf) }
                })
            }
        }
    }

    // ------------------------------------------------------------------------
    // GRID MODE: Spacious Bare-Icon Desktop Atlas (No Card Boxes!)
    // ------------------------------------------------------------------------

    private fun renderGridMode(
        container: LinearLayout,
        theme: ThemeState,
        sf: Float,
        categories: List<Pair<String, String>>,
        apps: List<InstalledApp>
    ) {
        val accent = safeColor(theme.accent)
        val muted = safeColor(theme.textMuted)

        // Slim borderless underlined category tab bar + right-aligned Console link when installed
        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.sdp(4, sf)
            }
        }
        val tabsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tabsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        categories.forEach { (id, label) ->
            val selected = selectedCategory == id && currentQuery.isBlank()
            val tab = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(context.sdp(8, sf), context.sdp(3, sf), context.sdp(8, sf), context.sdp(2, sf))
                isClickable = true
                setOnClickListener {
                    selectedCategory = id
                    if (currentQuery.isNotBlank()) activeSearchInput?.setText("")
                    else populateDynamicContent()
                }
            }
            tab.addView(TextView(context).apply {
                text = label
                textSize = context.ssp(11.5f, sf)
                typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) accent else muted)
            })
            tab.addView(View(context).apply {
                setBackgroundColor(if (selected) accent else Color.TRANSPARENT)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(2)).apply {
                    topMargin = context.sdp(3, sf)
                }
            })
            tabsRow.addView(tab)
        }
        tabsScroll.addView(tabsRow)
        tabBar.addView(tabsScroll)

        if (store.runtime.entropicLinuxInstalled) {
            tabBar.addView(makeQuietRailLink("Console ↗", theme, sf) {
                close()
                EntropicLinuxBridge.openConsole(context)
            })
        }
        container.addView(tabBar)

        // Spacious 5-6 column bare-icon grid (ZERO dark card boxes behind icons!)
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val gridCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        if (apps.isEmpty()) {
            gridCol.addView(TextView(context).apply {
                text = "No matching apps"
                textSize = context.ssp(12f, sf)
                setTextColor(muted)
                gravity = Gravity.CENTER
                setPadding(0, context.sdp(28, sf), 0, context.sdp(28, sf))
            })
        } else {
            val cols = 6
            var i = 0
            while (i < apps.size) {
                val rLayout = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.sdp(6, sf) }
                }
                for (c in 0 until cols) {
                    val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    if (i + c < apps.size) {
                        rLayout.addView(makeBareGridIconCell(apps[i + c], theme, sf), lp)
                    } else {
                        rLayout.addView(View(context), lp)
                    }
                }
                gridCol.addView(rLayout)
                i += cols
            }
        }
        scroll.addView(gridCol)
        container.addView(scroll)
    }

    private fun makeBareGridIconCell(app: InstalledApp, theme: ThemeState, sf: Float): LinearLayout {
        val accent = safeColor(theme.accent)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isClickable = true
            setPadding(context.sdp(4, sf), context.sdp(7, sf), context.sdp(4, sf), context.sdp(6, sf))
            val idle = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = context.sdpF(9f, sf)
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 28)); cornerRadius = context.sdpF(9f, sf)
            }
            background = idle
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hover
                    MotionEvent.ACTION_HOVER_EXIT -> background = if (isFocused) hover else idle
                }
                false
            }
            setOnFocusChangeListener { _, hasFocus -> background = if (hasFocus) hover else idle }
            setOnClickListener {
                close()
                AppCatalog.launch(context, app.launchKey)
            }
            attachDesktopContextMenu { x, y -> showAppContextMenu(app, x, y) }

            val iconSz = context.sdp(34, sf)
            addView(ImageView(context).apply {
                setImageDrawable(app.icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(iconSz, iconSz)
            })
            addView(TextView(context).apply {
                text = app.label
                textSize = context.ssp(10.5f, sf)
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                setTextColor(safeColor(theme.textPrimary))
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.sdp(4, sf) }
            })
        }
    }

    // ========================================================================
    // CONTEXT MENUS & HELPERS
    // ========================================================================

    private fun showAppContextMenu(app: InstalledApp, rawX: Float, rawY: Float) {
        val pinned = store.layout.dockPackages.contains(app.launchKey)
        val actions = buildList {
            add(ContextAction("Launch") {
                close()
                AppCatalog.launch(context, app.launchKey)
            })
            if (app.isEntropicDistro && app.distroId.isNotBlank()) {
                add(ContextAction("Launch in Safe 2D Mode") {
                    close()
                    EntropicLinuxBridge.launchDistro(context, app.distroId, safe2d = true)
                })
                if (app.isRunning) {
                    add(ContextAction("Suspend Session") {
                        close()
                        EntropicLinuxBridge.sendDistroAction(context, app.distroId, EntropicLinuxBridge.UI_ACTION_SUSPEND)
                    })
                    add(ContextAction("Stop Session", destructive = true) {
                        close()
                        EntropicLinuxBridge.sendDistroAction(context, app.distroId, EntropicLinuxBridge.UI_ACTION_STOP)
                    })
                }
                add(ContextAction("Open EntropicLinux Console") {
                    close()
                    EntropicLinuxBridge.openConsole(context, focusDistroId = app.distroId)
                })
            }
            add(ContextAction(if (pinned) "Unpin from Dock" else "Pin to Dock", dividerAbove = true) {
                val added = store.toggleDockPin(app.launchKey)
                Toast.makeText(
                    context,
                    if (added) "${app.label} pinned to Dock" else "${app.label} unpinned",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("Pin to Empty Desktop Tile") {
                val ok = store.assignToFirstEmptySlot(app.launchKey, app.label)
                Toast.makeText(
                    context,
                    if (ok) "Pinned ${app.label} to workspace" else "No empty workspace slots",
                    Toast.LENGTH_SHORT
                ).show()
            })
            if (!app.isEntropicDistro) {
                add(ContextAction("App Info", dividerAbove = true) {
                    close()
                    AppCatalog.openAppInfo(context, app.launchKey)
                })
            }
        }
        DesktopContextMenu.show(context, this, store.theme, rawX, rawY, actions)
    }

    private fun showDistroContextMenu(d: EntropicDistroEntry, rawX: Float, rawY: Float) {
        val pinned = store.layout.dockPackages.contains(d.launchKey)
        val actions = buildList {
            add(ContextAction(if (d.isRunning) "Resume / Open" else "Launch") {
                close()
                EntropicLinuxBridge.launchDistro(context, d.id)
            })
            add(ContextAction("Launch in Safe 2D Mode") {
                close()
                EntropicLinuxBridge.launchDistro(context, d.id, safe2d = true)
            })
            if (d.isRunning) {
                add(ContextAction("Suspend Session", dividerAbove = true) {
                    close()
                    EntropicLinuxBridge.sendDistroAction(context, d.id, EntropicLinuxBridge.UI_ACTION_SUSPEND)
                })
                add(ContextAction("Stop Session", destructive = true) {
                    close()
                    EntropicLinuxBridge.sendDistroAction(context, d.id, EntropicLinuxBridge.UI_ACTION_STOP)
                })
            }
            add(ContextAction(if (pinned) "Unpin from Dock" else "Pin to Dock", dividerAbove = true) {
                val added = store.toggleDockPin(d.launchKey)
                Toast.makeText(
                    context,
                    if (added) "${d.effectiveLabel} pinned to Dock" else "${d.effectiveLabel} unpinned",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("Pin to Empty Desktop Tile") {
                val ok = store.assignToFirstEmptySlot(d.launchKey, d.effectiveLabel)
                Toast.makeText(
                    context,
                    if (ok) "Pinned ${d.effectiveLabel} to workspace" else "No empty workspace slots",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("Open EntropicLinux Console", dividerAbove = true) {
                close()
                EntropicLinuxBridge.openConsole(context, focusDistroId = d.id)
            })
        }
        DesktopContextMenu.show(context, this, store.theme, rawX, rawY, actions)
    }

    private fun showTriggerContextMenu(rawX: Float, rawY: Float) {
        val style = store.layout.appDrawerStyle
        val actions = listOf(
            ContextAction("Open App Drawer") { if (!isOpen) open() },
            ContextAction(
                if (style == AppDrawerStyle.INDEX) "Switch to Grid Mode" else "Switch to Index Mode",
                dividerAbove = true
            ) {
                val next = if (style == AppDrawerStyle.INDEX) AppDrawerStyle.GRID else AppDrawerStyle.INDEX
                store.updateLayout(recordUndo = false) { it.copy(appDrawerStyle = next) }
                if (!isOpen) open()
            },
            ContextAction("Open Settings") { close(); onOpenSettings() },
            ContextAction("Theme Studio") { close(); onOpenThemeStudio() },
            ContextAction("Hide Corner App Button", destructive = true, dividerAbove = true) {
                close()
                store.updateLayout { it.copy(appDrawerEnabled = false) }
            }
        )
        DesktopContextMenu.show(context, this, store.theme, rawX, rawY, actions)
    }

    private fun makeQuietRailLink(label: String, theme: ThemeState, sf: Float, onClick: () -> Unit): TextView {
        val accent = safeColor(theme.accent)
        return TextView(context).apply {
            text = label
            textSize = context.ssp(10.5f, sf)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(withAlpha(accent, 210))
            setPadding(context.sdp(8, sf), context.sdp(5, sf), context.sdp(8, sf), context.sdp(5, sf))
            val idle = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = context.sdpF(6f, sf)
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 26)); cornerRadius = context.sdpF(6f, sf)
            }
            background = idle
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hover
                    MotionEvent.ACTION_HOVER_EXIT -> background = idle
                }
                false
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeFooterAction(
        label: String,
        glyph: TrayGlyph,
        theme: ThemeState,
        sf: Float,
        active: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val accent = safeColor(theme.accent)
        val fg = if (active) accent else safeColor(theme.textMuted)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(context.sdp(6, sf), context.sdp(3, sf), context.sdp(7, sf), context.sdp(3, sf))
            val idle = GradientDrawable().apply {
                setColor(if (active) withAlpha(accent, 28) else Color.TRANSPARENT)
                cornerRadius = context.sdpF(6f, sf)
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 30))
                cornerRadius = context.sdpF(6f, sf)
            }
            background = idle
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hover
                    MotionEvent.ACTION_HOVER_EXIT -> background = idle
                }
                false
            }
            setOnClickListener { onClick() }
            val gSz = context.sdp(13, sf)
            addView(object : View(context) {
                private val d = GlyphDrawable(glyph, fg, accent, active = active)
                override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
            }, LinearLayout.LayoutParams(gSz, gSz).apply { marginEnd = context.sdp(5, sf) })
            addView(TextView(context).apply {
                text = label
                textSize = context.ssp(10.5f, sf)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fg)
            })
        }
    }

    private fun makeModeTab(
        label: String,
        selected: Boolean,
        theme: ThemeState,
        sf: Float,
        onClick: () -> Unit
    ): TextView {
        val accent = safeColor(theme.accent)
        return TextView(context).apply {
            text = label
            textSize = context.ssp(11f, sf)
            typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (selected) accent else safeColor(theme.textMuted))
            setPadding(context.sdp(8, sf), context.sdp(4, sf), context.sdp(8, sf), context.sdp(4, sf))
            background = GradientDrawable().apply {
                setColor(if (selected) withAlpha(accent, 30) else Color.TRANSPARENT)
                cornerRadius = context.sdpF(6f, sf)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = activeSearchInput?.windowToken ?: windowToken
        if (token != null) imm?.hideSoftInputFromWindow(token, 0)
    }

    companion object {
        private const val CAT_ALL = "__ALL__"
        private const val CAT_RECENT = "__RECENT__"
    }
}
