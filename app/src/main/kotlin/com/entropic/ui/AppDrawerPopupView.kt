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
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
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
import kotlin.math.min

/**
 * Flat matte DATUM App Drawer sheet welded directly above Band 3.
 *
 * Design principles:
 * - Compact anchored floating popup (NEVER a full-screen mobile overlay).
 * - Two switchable desktop paradigms persisted in `LayoutState.appDrawerStyle`:
 *   1. `START_MENU`  — Windows-style 2-pane split (Pinned/Recent/Quick Places + App Grid)
 *   2. `UBUNTU_GRID` — Modern Ubuntu App Collection (wide visual icon grid + category pills)
 * - Coexistence-aware: surfaces a live EntropicLinux Systems bar with 1-click distro launch &
 *   live running indicators ONLY when `com.entropic.linux` is installed.
 * - Reactive: refreshes live in-place whenever `appCatalogVersion` or `entropicDistroSignature` updates.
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

    private val backdropScrim = View(context).apply {
        visibility = GONE
        setBackgroundColor(Color.argb(48, 0, 0, 0))
        setOnClickListener { close() }
    }

    private val popupCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        isClickable = true
        isFocusable = true
        elevation = 0f
    }

    private val cornerTrigger = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        elevation = 0f
    }

    // Persistent popup search input so typing never loses focus during reactive updates
    private var activeSearchInput: EditText? = null
    private var activeBodySlot: LinearLayout? = null
    private var activeLinuxSlot: LinearLayout? = null
    private var activeCatsSlot: LinearLayout? = null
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

    fun open() {
        if (!store.layout.appDrawerEnabled) return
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
        popupCard.translationY = context.dpF(18f)
        popupCard.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(145L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun computePopupDataSig(): String {
        val ls = store.layout
        val th = store.theme
        val rt = store.runtime
        return "${th.surfaceBg}|${th.canvasBg}|${th.accent}|${th.border}|${th.textPrimary}|${ls.appDrawerStyle.name}|${ls.dockPackages.joinToString(",")}|${rt.appCatalogVersion}|${rt.entropicDistroSignature}|${rt.touchEditMode}"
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

        // Unified Band 3 dock strip owns the Apps trigger; never float a second corner button
        cornerTrigger.visibility = GONE
        if (!ls.appDrawerEnabled) {
            if (isOpen) close()
            return
        }

        val trigSig = "${th.surfaceBg}|${th.accent}|${th.border}|${th.textPrimary}|${ls.scales.tvSafeMarginDp}|${ls.dockEnabled}|${ls.dockPosition.name}|${ls.appDrawerStyle.name}|$isOpen|${rt.runningDistroCount}"
        if (trigSig != lastTriggerSig) {
            lastTriggerSig = trigSig
            renderTrigger()
        }

        if (isOpen) {
            val popupSig = computePopupDataSig()
            if (popupSig != lastPopupDataSig) {
                lastPopupDataSig = popupSig
                val styleChanged = popupCard.tag != "${ls.appDrawerStyle.name}|${th.surfaceBg}|${th.accent}"
                if (styleChanged) {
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
        val accent = safeColor(theme.accent)
        val fg = safeColor(theme.textPrimary)
        val safePx = context.dp(ls.scales.tvSafeMarginDp.coerceAtLeast(10))

        cornerTrigger.removeAllViews()
        cornerTrigger.setPadding(context.dp(12), context.dp(8), context.dp(13), context.dp(8))

        val idleBg = GradientDrawable().apply {
            setColor(if (isOpen) DatumTokens.signalWashColor(theme) else DatumTokens.plateColor(theme))
            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            setStroke(context.dp(1), if (isOpen) accent else withAlpha(safeColor(theme.border), 215))
        }
        val hoverBg = GradientDrawable().apply {
            setColor(withAlpha(accent, 52))
            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            setStroke(context.dp(1), accent)
        }
        cornerTrigger.background = idleBg
        cornerTrigger.setOnHoverListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> cornerTrigger.background = hoverBg
                MotionEvent.ACTION_HOVER_EXIT -> cornerTrigger.background = idleBg
            }
            false
        }

        val iconPx = context.dp(18)
        cornerTrigger.addView(object : View(context) {
            private val d = GlyphDrawable(TrayGlyph.APP_GRID, fg, accent, active = isOpen)
            override fun onDraw(canvas: Canvas) {
                d.bounds = Rect(0, 0, width, height)
                d.draw(canvas)
            }
        }, LinearLayout.LayoutParams(iconPx, iconPx))

        cornerTrigger.addView(TextView(context).apply {
            text = "Apps"
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(if (isOpen) accent else fg)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(7) }
        })

        if (rt.runningDistroCount > 0) {
            cornerTrigger.addView(View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                        cornerRadius = context.dpF(1f)
                    setColor(DatumTokens.PROVEN)
                }
                layoutParams = LinearLayout.LayoutParams(context.dp(7), context.dp(7)).apply {
                    marginStart = context.dp(6)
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
    // COMPACT ANCHORED POPUP CHROME (NEVER FULL-SCREEN)
    // ========================================================================

    private fun buildPopupChrome() {
        val theme = store.theme
        val ls = store.layout
        val style = ls.appDrawerStyle
        val accent = safeColor(theme.accent)
        val fg = safeColor(theme.textPrimary)
        val muted = safeColor(theme.textMuted)
        val safePx = context.dp(ls.scales.tvSafeMarginDp.coerceAtLeast(10))

        val dm = context.resources.displayMetrics
        val availW = if (width > 0) width else dm.widthPixels
        val availH = if (height > 0) height else dm.heightPixels

        val isTv = ls.activeProfile == ScaleProfileMode.TV
        val anchors = DatumAnchors.compute(
            context = context,
            viewportWidthPx = availW,
            viewportHeightPx = availH,
            isTvDisplay = isTv
        )
        val dockStripH = if (ls.dockEnabled && ls.dockPosition == DockPosition.BOTTOM) anchors.bottomDockHeightPx else 0
        val targetW = anchors.twoThirdWidthPx
        val targetH = (availH - dockStripH).coerceAtLeast(context.dp(240))

        val lp = (popupCard.layoutParams as? LayoutParams)
            ?: LayoutParams(targetW, targetH, Gravity.BOTTOM or Gravity.START)
        lp.width = targetW
        lp.height = targetH
        lp.gravity = Gravity.BOTTOM or Gravity.START
        lp.leftMargin = 0
        lp.rightMargin = 0
        lp.bottomMargin = dockStripH
        popupCard.layoutParams = lp

        popupCard.tag = "${style.name}|${theme.surfaceBg}|${theme.accent}"
        popupCard.removeAllViews()
        val pad = context.dp(12)
        popupCard.setPadding(pad, pad, pad, context.dp(8))
        popupCard.background = DatumDrawables.hairlineBorder(
            context = context,
            bgColor = DatumTokens.plateColor(theme),
            right = true,
            ruleColor = DatumTokens.ruleActiveColor(theme)
        )

        // 1. Full-width DATUM Search Row + compact Mode Switcher row below
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val searchBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(10), context.dp(8), context.dp(8), context.dp(8))
            background = DatumDrawables.recessedWell(
                context = context,
                wellColor = DatumTokens.wellColor(theme),
                ruleColor = DatumTokens.ruleColor(theme)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        searchBox.addView(object : View(context) {
            private val d = GlyphDrawable(TrayGlyph.SEARCH, muted, accent)
            override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
        }, LinearLayout.LayoutParams(context.dp(15), context.dp(15)).apply { marginEnd = context.dp(8) })

        val searchInput = EditText(context).apply {
            hint = if (store.runtime.entropicLinuxInstalled) {
                "Search apps & Linux systems..."
            } else {
                "Search installed apps..."
            }
            setText(currentQuery)
            setSelection(currentQuery.length)
            textSize = 13f
            setSingleLine(true)
            background = null
            setPadding(0, 0, 0, 0)
            setTextColor(fg)
            setHintTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearBtn = TextView(context).apply {
            text = "×"
            textSize = 16f
            setTextColor(muted)
            setPadding(context.dp(6), 0, context.dp(4), 0)
            visibility = if (currentQuery.isNotBlank()) VISIBLE else GONE
            setOnClickListener {
                searchInput.setText("")
            }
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
        activeSearchInput = searchInput
        searchBox.addView(searchInput)
        searchBox.addView(clearBtn)
        topRow.addView(searchBox)

        // Start Menu | Ubuntu Grid segmented switcher (own compact row so search is never crowded)
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(6) }
        }
        val modeToggle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(context.dp(2), context.dp(2), context.dp(2), context.dp(2))
            background = DatumDrawables.recessedWell(
                context = context,
                wellColor = DatumTokens.wellColor(theme),
                ruleColor = DatumTokens.ruleColor(theme)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val startBtn = makeModePill("Start", style == AppDrawerStyle.START_MENU, theme) {
            if (store.layout.appDrawerStyle != AppDrawerStyle.START_MENU) {
                store.updateLayout(recordUndo = false) { it.copy(appDrawerStyle = AppDrawerStyle.START_MENU) }
            }
        }
        val gridBtn = makeModePill("Ubuntu", style == AppDrawerStyle.UBUNTU_GRID, theme) {
            if (store.layout.appDrawerStyle != AppDrawerStyle.UBUNTU_GRID) {
                store.updateLayout(recordUndo = false) { it.copy(appDrawerStyle = AppDrawerStyle.UBUNTU_GRID) }
            }
        }
        modeToggle.addView(startBtn)
        modeToggle.addView(gridBtn)
        modeRow.addView(modeToggle)
        topRow.addView(modeRow)

        popupCard.addView(topRow)

        // 2. Dynamic EntropicLinux Coexistence Strip Slot (collapsed to GONE if absent)
        val linuxSlot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(8) }
        }
        activeLinuxSlot = linuxSlot
        popupCard.addView(linuxSlot)

        // 3. Category Pills Row
        val catsSlot = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        activeCatsSlot = catsSlot
        val catsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(catsSlot)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(8) }
        }
        popupCard.addView(catsScroll)

        // 4. Main Content Area (Start Menu 2-Pane OR Ubuntu Grid)
        val bodySlot = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(8)
            }
        }
        activeBodySlot = bodySlot
        popupCard.addView(bodySlot)

        // 5. Desktop Footer Bar (Quick Customize + Power)
        popupCard.addView(View(context).apply {
            setBackgroundColor(withAlpha(safeColor(theme.border), 150))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1)
            ).apply { topMargin = context.dp(8); bottomMargin = context.dp(8) }
        })

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        footer.addView(makeFooterAction("Settings", TrayGlyph.GEAR, theme) {
            close()
            onOpenSettings()
        })
        footer.addView(makeFooterAction("Theme", TrayGlyph.PALETTE, theme) {
            close()
            onOpenThemeStudio()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(6) }
        })
        footer.addView(makeFooterAction(
            if (store.runtime.touchEditMode) "Edit: ON" else "Edit Tiles",
            TrayGlyph.EDIT_PEN,
            theme,
            active = store.runtime.touchEditMode
        ) {
            store.updateRuntime { it.copy(touchEditMode = !it.touchEditMode) }
            close()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(6) }
        })

        val countLabel = TextView(context).apply {
            textSize = 10.5f
            setTextColor(muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        activeCountLabel = countLabel
        footer.addView(countLabel)

        footer.addView(makeFooterAction("Sleep", TrayGlyph.POWER, theme) {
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

    private fun populateDynamicContent() {
        val theme = store.theme
        val ls = store.layout
        val rt = store.runtime
        val allApps = AppCatalog.loadLaunchableApps(context)

        renderLinuxStrip(theme, rt)
        renderCategoryPills(theme, allApps)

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
                recentOrder.mapNotNull { map[it] }.ifEmpty { allApps.take(12) }
            }
            selectedCategory == CAT_ALL -> allApps
            else -> allApps.filter { it.category.name == selectedCategory }
        }

        activeCountLabel?.text = "${filtered.size} / ${allApps.size}"

        val bodySlot = activeBodySlot ?: return
        bodySlot.removeAllViews()

        if (ls.appDrawerStyle == AppDrawerStyle.START_MENU) {
            renderStartMenuBody(bodySlot, theme, ls, allApps, filtered, recentOrder)
        } else {
            renderUbuntuGridBody(bodySlot, theme, filtered)
        }
    }

    private fun renderLinuxStrip(theme: ThemeState, rt: RuntimeState) {
        val slot = activeLinuxSlot ?: return
        slot.removeAllViews()
        if (!rt.entropicLinuxInstalled) {
            slot.visibility = GONE
            return
        }
        slot.visibility = VISIBLE
        val accent = safeColor(theme.accent)
        val green = DatumTokens.PROVEN
        val distros = rt.entropicDistros

        val strip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(10), context.dp(7), context.dp(8), context.dp(7))
            background = GradientDrawable().apply {
                setColor(DatumTokens.wellColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(
                    context.dp(1),
                    if (rt.runningDistroCount > 0) withAlpha(green, 165) else withAlpha(accent, 110)
                )
            }
        }

        strip.addView(object : View(context) {
            private val d = GlyphDrawable(
                TrayGlyph.LINUX,
                if (rt.runningDistroCount > 0) green else accent,
                accent,
                active = rt.runningDistroCount > 0
            )
            override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
        }, LinearLayout.LayoutParams(context.dp(16), context.dp(16)).apply { marginEnd = context.dp(7) })

        val chipsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        if (distros.isEmpty()) {
            chipsRow.addView(TextView(context).apply {
                text = "EntropicLinux Ready • Deploy a distro in Console"
                textSize = 11.5f
                setTextColor(safeColor(theme.textMuted))
            })
        } else {
            distros.forEachIndexed { idx, d ->
                val chip = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(7), context.dp(4), context.dp(9), context.dp(4))
                    val ruleCol = DatumTokens.ruleColor(theme)
                    val idle = if (d.isRunning) {
                        DatumDrawables.selectionRow(
                            context = context,
                            bgColor = DatumTokens.plateColor(theme),
                            signalWash = Color.TRANSPARENT,
                            signalColor = green,
                            bottomRuleColor = ruleCol
                        )
                    } else {
                        DatumDrawables.hairlineBorder(
                            context = context,
                            bgColor = DatumTokens.plateColor(theme),
                            bottom = true,
                            ruleColor = ruleCol
                        )
                    }
                    val hover = DatumDrawables.selectionRow(
                        context = context,
                        bgColor = DatumTokens.hoverPlateColor(theme),
                        signalWash = DatumTokens.signalWashColor(theme),
                        signalColor = accent,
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
                        close()
                        EntropicLinuxBridge.launchDistro(context, d.id)
                    }
                    attachDesktopContextMenu { x, y ->
                        showDistroContextMenu(d, x, y)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { if (idx > 0) marginStart = context.dp(6) }
                }
                chip.addView(ImageView(context).apply {
                    setImageDrawable(EntropicLinuxBridge.loadDistroIcon(context, d))
                    layoutParams = LinearLayout.LayoutParams(context.dp(18), context.dp(18)).apply {
                        marginEnd = context.dp(6)
                    }
                })
                chip.addView(TextView(context).apply {
                    text = d.effectiveLabel
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(safeColor(theme.textPrimary))
                    maxLines = 1
                })
                if (d.isRunning) {
                    chip.addView(View(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                        cornerRadius = context.dpF(1f)
                            setColor(green)
                        }
                        layoutParams = LinearLayout.LayoutParams(context.dp(6), context.dp(6)).apply {
                            marginStart = context.dp(5)
                        }
                    })
                }
                chipsRow.addView(chip)
            }
        }

        strip.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        strip.addView(makeChipBtn(context, theme, "Console", accent = true) {
            close()
            EntropicLinuxBridge.openConsole(context)
        }.apply {
            textSize = 11f
            setPadding(context.dp(9), context.dp(4), context.dp(9), context.dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        })

        slot.addView(strip)
    }

    private fun renderCategoryPills(theme: ThemeState, allApps: List<InstalledApp>) {
        val slot = activeCatsSlot ?: return
        slot.removeAllViews()

        val categories = buildList {
            add(CAT_ALL to "All")
            add(CAT_RECENT to "Recent")
            if (allApps.any { it.category == AppCategory.LINUX }) add(AppCategory.LINUX.name to "Linux")
            if (allApps.any { it.category == AppCategory.MEDIA }) add(AppCategory.MEDIA.name to "Media")
            if (allApps.any { it.category == AppCategory.WEB }) add(AppCategory.WEB.name to "Web")
            if (allApps.any { it.category == AppCategory.TOOLS }) add(AppCategory.TOOLS.name to "Tools")
            if (allApps.any { it.category == AppCategory.GAMES }) add(AppCategory.GAMES.name to "Games")
            if (allApps.any { it.category == AppCategory.SYSTEM }) add(AppCategory.SYSTEM.name to "System")
        }

        if (categories.none { it.first == selectedCategory }) {
            selectedCategory = CAT_ALL
        }

        categories.forEachIndexed { idx, (key, label) ->
            val selected = selectedCategory == key && currentQuery.isBlank()
            slot.addView(makeChipBtn(context, theme, label, accent = selected) {
                selectedCategory = key
                if (currentQuery.isNotBlank()) {
                    activeSearchInput?.setText("")
                } else {
                    populateDynamicContent()
                }
            }.apply {
                textSize = 11.5f
                setPadding(context.dp(10), context.dp(4), context.dp(10), context.dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (idx > 0) marginStart = context.dp(6) }
            })
        }
    }

    // ========================================================================
    // MODE A: START MENU (WINDOWS-STYLE 2-PANE SPLIT)
    // ========================================================================

    private fun renderStartMenuBody(
        parent: LinearLayout,
        theme: ThemeState,
        ls: LayoutState,
        allApps: List<InstalledApp>,
        filteredApps: List<InstalledApp>,
        recentKeys: List<String>
    ) {
        val leftPane = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(4), context.dp(2), context.dp(8), context.dp(2))
        }
        val leftScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(leftPane)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.38f)
        }

        // Pinned (Dock) section
        val appByKey = allApps.associateBy { it.launchKey }
        val pinnedApps = ls.dockPackages.mapNotNull { key -> appByKey[key] ?: AppCatalog.getApp(context, key) }
        if (pinnedApps.isNotEmpty()) {
            leftPane.addView(makeSectionHeader("Pinned", theme))
            pinnedApps.take(6).forEach { app ->
                leftPane.addView(makeCompactListRow(app, theme))
            }
        }

        // Recent section
        val recentApps = recentKeys.mapNotNull { appByKey[it] }.filter { rec ->
            pinnedApps.none { it.launchKey == rec.launchKey }
        }.take(5)
        if (recentApps.isNotEmpty()) {
            leftPane.addView(makeSectionHeader("Recent", theme))
            recentApps.forEach { app ->
                leftPane.addView(makeCompactListRow(app, theme))
            }
        }

        // Quick Places
        leftPane.addView(makeSectionHeader("Places", theme))
        leftPane.addView(makeQuickPlaceRow("Customize Layout", TrayGlyph.EDIT_PEN, theme) {
            close(); onOpenSettings()
        })
        leftPane.addView(makeQuickPlaceRow("Theme Studio", TrayGlyph.PALETTE, theme) {
            close(); onOpenThemeStudio()
        })
        leftPane.addView(makeQuickPlaceRow("Audio Routing", TrayGlyph.VOLUME, theme) {
            close(); onOpenAudioWizard()
        })
        leftPane.addView(makeQuickPlaceRow("Cast Display", TrayGlyph.CAST, theme) {
            close(); hardware.openCastSurface()
        })

        parent.addView(leftScroll)

        // Subtle vertical divider
        parent.addView(View(context).apply {
            setBackgroundColor(withAlpha(safeColor(theme.border), 140))
            layoutParams = LinearLayout.LayoutParams(context.dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = context.dp(8)
            }
        })

        // Right Pane: 3-column crisp desktop app tiles
        val rightContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val rightScroll = ScrollView(context).apply {
            addView(rightContainer)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.62f)
        }
        populateGridTiles(rightContainer, theme, filteredApps, columns = 3, iconDp = 36)
        parent.addView(rightScroll)
    }

    // ========================================================================
    // MODE B: UBUNTU APP COLLECTION (MODERN VISUAL ICON GRID)
    // ========================================================================

    private fun renderUbuntuGridBody(
        parent: LinearLayout,
        theme: ThemeState,
        filteredApps: List<InstalledApp>
    ) {
        val gridContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            addView(gridContainer)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val cols = if (resources.displayMetrics.widthPixels >= context.dp(620)) 5 else 4
        populateGridTiles(gridContainer, theme, filteredApps, columns = cols, iconDp = 44)
        parent.addView(scroll)
    }

    private fun populateGridTiles(
        container: LinearLayout,
        theme: ThemeState,
        apps: List<InstalledApp>,
        columns: Int,
        iconDp: Int
    ) {
        if (apps.isEmpty()) {
            container.addView(TextView(context).apply {
                text = "No matching apps found"
                textSize = 13f
                setTextColor(safeColor(theme.textMuted))
                gravity = Gravity.CENTER
                setPadding(context.dp(12), context.dp(32), context.dp(12), context.dp(32))
            })
            return
        }

        val accent = safeColor(theme.accent)
        val fg = safeColor(theme.textPrimary)
        val green = DatumTokens.PROVEN
        val iconPx = context.dp(iconDp)
        val gap = context.dp(6)

        var idx = 0
        while (idx < apps.size) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap }
            }
            for (c in 0 until columns) {
                if (idx < apps.size) {
                    val app = apps[idx++]
                    val tile = FrameLayout(context).apply {
                        isClickable = true
                        isFocusable = true
                        val ruleCol = DatumTokens.ruleColor(theme)
                        val idleBg = if (app.isRunning) {
                            DatumDrawables.selectionRow(
                                context = context,
                                bgColor = DatumTokens.wellColor(theme),
                                signalWash = Color.TRANSPARENT,
                                signalColor = green,
                                bottomRuleColor = ruleCol
                            )
                        } else {
                            DatumDrawables.hairlineBorder(
                                context = context,
                                bgColor = DatumTokens.wellColor(theme),
                                bottom = true,
                                ruleColor = ruleCol
                            )
                        }
                        val hoverBg = DatumDrawables.selectionRow(
                            context = context,
                            bgColor = DatumTokens.hoverPlateColor(theme),
                            signalWash = DatumTokens.signalWashColor(theme),
                            signalColor = accent,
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
                        setOnClickListener {
                            close()
                            AppCatalog.launch(context, app.launchKey)
                        }
                        attachDesktopContextMenu { x, y ->
                            showAppContextMenu(app, x, y)
                        }
                    }

                    val col = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(context.dp(6), context.dp(10), context.dp(6), context.dp(8))
                    }
                    col.addView(ImageView(context).apply {
                        if (app.icon != null) {
                            setImageDrawable(app.icon)
                        } else {
                            background = GradientDrawable().apply {
                                setColor(withAlpha(safeColor(theme.border), 160))
                                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                            }
                        }
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
                    })
                    col.addView(TextView(context).apply {
                        text = app.label
                        textSize = 11.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(fg)
                        gravity = Gravity.CENTER
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = context.dp(6) }
                    })
                    tile.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                    if (app.badgeText.isNotBlank()) {
                        val bColor = if (app.isRunning) green else accent
                        tile.addView(TextView(context).apply {
                            text = app.badgeText
                            textSize = 8.5f
                            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                            setTextColor(bColor)
                            setPadding(context.dp(4), context.dp(1), context.dp(4), context.dp(1))
                            background = GradientDrawable().apply {
                                setColor(DatumTokens.wellColor(theme))
                                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                                setStroke(context.dp(1), withAlpha(bColor, 160))
                            }
                        }, LayoutParams(
                            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                            Gravity.TOP or Gravity.END
                        ).apply { topMargin = context.dp(4); marginEnd = context.dp(4) })
                    }

                    row.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (c > 0) marginStart = gap
                    })
                } else {
                    row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                        if (c > 0) marginStart = gap
                    })
                }
            }
            container.addView(row)
        }
    }

    // ========================================================================
    // CONTEXT MENUS & WIDGET HELPERS
    // ========================================================================

    private fun showAppContextMenu(app: InstalledApp, rawX: Float, rawY: Float) {
        val pinnedToDock = store.layout.dockPackages.contains(app.launchKey)
        val actions = buildList {
            add(ContextAction("Launch ${app.label}") {
                close()
                AppCatalog.launch(context, app.launchKey)
            })
            if (app.isEntropicDistro && app.distroId.isNotBlank()) {
                add(ContextAction("Launch in Safe 2D") {
                    close()
                    EntropicLinuxBridge.launchDistro(context, app.distroId, safe2d = true)
                })
                add(ContextAction("Manage in EntropicLinux Console") {
                    close()
                    EntropicLinuxBridge.openConsole(context, focusDistroId = app.distroId)
                })
            }
            add(ContextAction(
                if (pinnedToDock) "Unpin from Dock" else "Pin to Dock",
                dividerAbove = true
            ) {
                val added = store.toggleDockPin(app.launchKey)
                Toast.makeText(
                    context,
                    if (added) "${app.label} pinned to Dock" else "${app.label} removed from Dock",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("Pin to Empty Desktop Tile") {
                val assigned = store.assignToFirstEmptySlot(app.launchKey, app.label)
                Toast.makeText(
                    context,
                    if (assigned) "Assigned ${app.label} to workspace" else "All workspace tiles are occupied — right-click a tile to replace",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("App Info", dividerAbove = true) {
                close()
                AppCatalog.openAppInfo(context, app.launchKey)
            })
        }
        DesktopContextMenu.show(context, this, store.theme, rawX, rawY, actions)
    }

    private fun showDistroContextMenu(d: EntropicDistroEntry, rawX: Float, rawY: Float) {
        val pinned = store.layout.dockPackages.contains(d.launchKey)
        val actions = buildList {
            add(ContextAction(if (d.isRunning) "Resume ${d.effectiveLabel}" else "Launch ${d.effectiveLabel}") {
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
                if (style == AppDrawerStyle.START_MENU) "Switch to Ubuntu App Collection" else "Switch to Start Menu",
                dividerAbove = true
            ) {
                val next = if (style == AppDrawerStyle.START_MENU) AppDrawerStyle.UBUNTU_GRID else AppDrawerStyle.START_MENU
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

    private fun makeCompactListRow(app: InstalledApp, theme: ThemeState): LinearLayout {
        val accent = safeColor(theme.accent)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(7), context.dp(5), context.dp(7), context.dp(5))
            val idle = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 38)); cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
                AppCatalog.launch(context, app.launchKey)
            }
            attachDesktopContextMenu { x, y -> showAppContextMenu(app, x, y) }

            addView(ImageView(context).apply {
                setImageDrawable(app.icon)
                layoutParams = LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply {
                    marginEnd = context.dp(8)
                }
            })
            addView(TextView(context).apply {
                text = app.label
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(safeColor(theme.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (app.isRunning) {
                addView(View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = context.dpF(1f)
                        setColor(DatumTokens.PROVEN)
                    }
                    layoutParams = LinearLayout.LayoutParams(context.dp(6), context.dp(6)).apply {
                        marginStart = context.dp(4)
                    }
                })
            }
        }
    }

    private fun makeQuickPlaceRow(
        label: String,
        glyph: TrayGlyph,
        theme: ThemeState,
        onClick: () -> Unit
    ): LinearLayout {
        val accent = safeColor(theme.accent)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(7), context.dp(6), context.dp(7), context.dp(6))
            val idle = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 34)); cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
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
            addView(object : View(context) {
                private val d = GlyphDrawable(glyph, safeColor(theme.textMuted), accent)
                override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
            }, LinearLayout.LayoutParams(context.dp(15), context.dp(15)).apply { marginEnd = context.dp(9) })
            addView(TextView(context).apply {
                text = label
                textSize = 12f
                setTextColor(safeColor(theme.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    private fun makeFooterAction(
        label: String,
        glyph: TrayGlyph,
        theme: ThemeState,
        active: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val accent = safeColor(theme.accent)
        val fg = if (active) accent else safeColor(theme.textPrimary)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(9), context.dp(5), context.dp(10), context.dp(5))
            val idle = GradientDrawable().apply {
                setColor(if (active) DatumTokens.signalWashColor(theme) else DatumTokens.wellColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(context.dp(1), if (active) accent else withAlpha(safeColor(theme.border), 170))
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 44))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(context.dp(1), accent)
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
            addView(object : View(context) {
                private val d = GlyphDrawable(glyph, fg, accent, active = active)
                override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
            }, LinearLayout.LayoutParams(context.dp(14), context.dp(14)).apply { marginEnd = context.dp(6) })
            addView(TextView(context).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fg)
            })
        }
    }

    private fun makeModePill(
        label: String,
        selected: Boolean,
        theme: ThemeState,
        onClick: () -> Unit
    ): TextView {
        val accent = safeColor(theme.accent)
        return TextView(context).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (selected) accent else safeColor(theme.textMuted))
            setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
            background = GradientDrawable().apply {
                setColor(if (selected) withAlpha(accent, 42) else Color.TRANSPARENT)
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeSectionHeader(title: String, theme: ThemeState): TextView = TextView(context).apply {
        text = title
        textSize = 10f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(safeColor(theme.textMuted))
        setPadding(context.dp(6), context.dp(8), context.dp(4), context.dp(4))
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
