package com.entropic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Flat matte DATUM Settings side drawer with:
 * - Compact pinned header + inline live section search
 * - Collapsible sections (all collapsed by default): Workspace chrome, Grid & tiles, Search, Status tray, Dock, Theme & system
 * - Live Target Highlighting without losing slider pointer capture during drags
 */
class SettingsDrawerOverlay(
    context: Context,
    private val store: EntropicStore,
    private val hardware: HardwareBridge,
    private val onOpenAudioWizard: () -> Unit,
    private val onOpenThemeStudio: () -> Unit,
    private val onPickSearchIcon: () -> Unit,
    private val onPickDropFolder: () -> Unit
) : FrameLayout(context) {

    var isDrawerOpen: Boolean = false
        private set

    fun getDrawerShellView(): View = drawerShell

    private var isSliderDragging = false
    private var pendingRebuildAfterDrag = false
    private var lastStructuralSignature = ""

    // isNotificationAccessEnabled() is a synchronous Settings.Secure provider read
    // (binder IPC). Computing it on every store-driven syncWithState made an open
    // drawer perform several main-thread IPC round-trips per second (telemetry pulse
    // + cast ticks), so the bit is cached and only refreshed on drawer open / resume.
    private var cachedNotificationAccessEnabled: Boolean? = null

    private fun notificationBridgeEnabled(): Boolean {
        cachedNotificationAccessEnabled?.let { return it }
        val enabled = EntropicNotificationListenerService.isNotificationAccessEnabled(context)
        cachedNotificationAccessEnabled = enabled
        return enabled
    }

    fun refreshNotificationBridgeCache() {
        cachedNotificationAccessEnabled = null
    }

    private val expandedSections = linkedSetOf<String>()
    private val fineTuneSections = hashSetOf<String>()
    private val sectionAnchors = hashMapOf<String, View>()
    private var searchQuery: String = ""
    private var lastSearchBarThemeSig: String = ""
    private var activeSearchInput: EditText? = null
    private var activeSearchClear: TextView? = null

    private val scrimBackdrop = View(context).apply {
        setBackgroundColor(Color.argb(82, 0, 0, 0))
        setOnClickListener { close() }
    }

    private val drawerShell = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        elevation = 0f
    }

    private val pinnedHeader = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    private val searchBarHost = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    private val sectionsScroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = true
    }

    private val sectionsContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false

        sectionsScroll.addView(
            sectionsContainer,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        drawerShell.addView(
            pinnedHeader,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        drawerShell.addView(
            searchBarHost,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        drawerShell.addView(
            sectionsScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        addView(scrimBackdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(drawerShell, LayoutParams(context.dp(400), LayoutParams.MATCH_PARENT, Gravity.RIGHT)) // L-4: absolute physical
    }

    fun open(focusSection: String? = null) {
        if (focusSection != null) {
            expandedSections.clear()
            expandedSections.add(focusSection)
            // Round-15 P4: a deep link must land on its target section — a stale
            // searchQuery ("wifi" typed before the drawer was last closed) made the
            // target section fail the section filter and the anchor scroll no-op,
            // silently swallowing the link. Only the DEEP-LINK open clears the
            // filter; a plain reopen keeps it by design.
            if (searchQuery.isNotBlank()) {
                searchQuery = ""
                // rebuildDrawer() below recreates the search input with the empty query,
                // avoiding a redundant synchronous TextWatcher rebuild.
                activeSearchInput = null
            }
        }
        isDrawerOpen = true
        visibility = VISIBLE
        refreshNotificationBridgeCache()
        lastStructuralSignature = ""
        rebuildDrawer(preserveScroll = focusSection == null)

        if (focusSection != null) {
            sectionsScroll.post {
                val anchor = sectionAnchors[focusSection]
                if (anchor != null) {
                    sectionsScroll.smoothScrollTo(0, (anchor.top - context.dp(10)).coerceAtLeast(0))
                }
            }
        }
        // Round-17 L-1: opening changed no store field, so nothing re-evaluated the
        // top-bar signature — the gear stayed plain (and its accent stuck after
        // close) until the next unrelated store write. Poke the render loop.
        store.requestRender()
    }

    fun close() {
        if (!isDrawerOpen) return
        isDrawerOpen = false
        // Round-15 P6: a scrim/Escape close mid-drag used to reset the drag-guard
        // flags but leave the alpha-20 drag scrim live on the next open (never
        // restored) — and the in-flight touch stream kept delivering blind slider
        // store writes until finger-up. Restore the scrim here; the slider itself
        // self-cancels its gesture once hidden (see EntropicSlider.trackBar) and the
        // drawer's onValueChanged is gated on an open drawer (see makeScaleSlider).
        if (isSliderDragging) updateScrimForDrag(false)
        isSliderDragging = false
        pendingRebuildAfterDrag = false
        store.clearHighlight()
        visibility = GONE
        // Round-18 M-3: the app drawer (round-15 R4) and the search capsule both
        // clear their editor's focus on close — hiding the PARENT card does not
        // clear a child's focus, so this third input surface left an invisible
        // EditText holding window focus inside the GONE shell, permanently
        // tripping MainActivity's typing-focus guard ("/" and SPACE/ALL_APPS
        // dead, hardware keys swallowed) until another editor took focus.
        activeSearchInput?.clearFocus()
        // r12 M-3: hide the IME the drawer's search field may hold — under the
        // round-11 stateHidden window flag a tap can summon it, and hiding the shell
        // alone can strand the keyboard over the workspace with no visible editor.
        // Both sibling input surfaces (app drawer, search capsule) already do this.
        hideSoftwareKeyboard()
        // Round-17 L-1: mirror open()'s poke — without it the gear's highlight only
        // cleared when a slider highlight happened to be armed (clearHighlight's
        // conditional updateRuntime was the only notification on this path).
        store.requestRender()
    }

    private fun hideSoftwareKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as?
            android.view.inputmethod.InputMethodManager ?: return
        val token = activeSearchInput?.windowToken ?: windowToken
        runCatching { imm.hideSoftInputFromWindow(token, 0) }
    }

    fun toggle() {
        if (isDrawerOpen) close() else open()
    }

    fun syncWithState() {
        if (!isDrawerOpen) return
        if (isSliderDragging) {
            pendingRebuildAfterDrag = true
            return
        }
        val sig = computeStructuralSignature()
        if (sig != lastStructuralSignature) {
            lastStructuralSignature = sig
            rebuildDrawer(preserveScroll = true)
        }
    }

    private fun computeStructuralSignature(): String {
        val th = store.theme
        val ls = store.layout
        val rt = store.runtime
        return buildString {
            append(th.name).append('|').append(th.canvasBg).append('|').append(th.surfaceBg).append('|')
            append(th.capsuleBg).append('|')
            append(th.accent).append('|').append(th.accentSecondary).append('|').append(th.canvasImageFile).append('|')
            // r11 L-14: the drawer's rows/rules/labels draw from these inks — a Theme
            // JSON import changing ONLY textPrimary/textMuted/border used to leave the
            // open drawer rendering pre-import colors until another sig member changed.
            append(th.textPrimary).append('|').append(th.textMuted).append('|').append(th.border).append('|')
            // Theme tokens this drawer's own sliders display: without them the sliders
            // go stale when the same tokens change through Theme Studio or the JSON
            // editor while the drawer is open.
            append(th.heroCornerDp).append('|').append(th.quadrantCornerDp).append('|').append(th.dockCornerDp).append('|')
            append(th.scrimStrength).append('|').append(th.surfaceAlpha).append('|').append(th.dockAlpha).append('|')
            append(th.canvasDimAlpha).append('|')
            append(ls.grid.rows).append('x').append(ls.grid.cols).append('|')
            append(ls.trayEnabled).append('|').append(ls.trayItems.joinToString(",") { "${it.id.name}:${it.enabled}" }).append('|')
            append(ls.dockPosition.name).append('|')
            append(ls.dockEnabled).append('|').append(ls.searchEnabled).append('|')
            append(ls.appDrawerEnabled).append('|').append(ls.appDrawerStyle.name).append('|')
            append(ls.search.mode.name).append('|').append(ls.search.expandLeftOnRight).append('|')
            append(ls.search.widthDp).append('|')
            // Layout scale sliders + presets mutate these; hashCode covers the whole
            // ScaleConfig compactly.
            append(ls.scales.hashCode()).append('|')
            append(ls.audioMode.name).append('|')
            append(ls.activeProfile.name).append('|').append(ls.autoSwitchProfiles).append('|')
            append(ls.use24HourClock).append('|').append(ls.showDateInClock).append('|')
            append(ls.dockShowLabelsOnHover).append('|').append(ls.dropFolderUri).append('|')
            append(rt.userAudioGranted).append('|').append(rt.audioFailSafeTriggered).append('|')
            append(rt.isProjecting).append('|').append(rt.accessibilityActive).append('|')
            append(rt.entropicLinuxInstalled).append('|').append(rt.entropicDistroSignature).append('|')
            append(store.canUndo()).append('|')
            append(notificationBridgeEnabled()).append('|')
            // Round-15 P1: customThemes was NOT a member — Theme Studio Library
            // deletions landed while the drawer was open left the preset list stale,
            // and tapping the deleted row silently re-activated the deleted theme.
            append(store.customThemes.joinToString("|") { it.name }).append('|')
            // Round-15 P7: viewport dims + density — an open drawer re-anchors across
            // a display/density change (HDMI/cast swap, fold; configChanges handled
            // in place) instead of keeping stale chrome until a close/reopen.
            append(resources.displayMetrics.widthPixels).append('x')
                .append(resources.displayMetrics.heightPixels).append('|')
                .append(resources.displayMetrics.densityDpi).append('|')
            append(expandedSections.joinToString(",")).append('|')
            append(fineTuneSections.joinToString(","))
        }
    }

    // Round-15 P7: re-anchor the open drawer in the frame its own size changes —
    // the app drawer overlay's onSizeChanged pattern (P7's twin there).
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!isDrawerOpen || (w == oldw && h == oldh)) return
        if (isSliderDragging) {
            pendingRebuildAfterDrag = true
            lastStructuralSignature = ""
            return
        }
        val sig = computeStructuralSignature()
        if (sig != lastStructuralSignature) {
            lastStructuralSignature = sig
            rebuildDrawer(preserveScroll = true)
        }
    }

    private fun updateScrimForDrag(dragging: Boolean) {
        scrimBackdrop.setBackgroundColor(Color.argb(if (dragging) 20 else 82, 0, 0, 0))
    }

    private fun rebuildDrawer(preserveScroll: Boolean, scrollIntoViewId: String? = null) {
        val prevScrollY = if (preserveScroll) sectionsScroll.scrollY else 0
        val theme = store.theme
        val layoutState = store.layout

        // Round-8 L-4: absolute physical gravity — START/END flipped the drawer to the
        // trailing edge under RTL while the hairline seam below is drawn physically,
        // landing the welded edge on the OUTSIDE of the screen. Physical LEFT/RIGHT
        // keeps the seam on the inner edge in every layout direction, matching the
        // dock-hover-label / drawer / capsule chrome contract.
        val drawerGravity = if (layoutState.dockPosition == DockPosition.RIGHT) Gravity.LEFT else Gravity.RIGHT
        val isTv = store.layout.activeProfile == ScaleProfileMode.TV
        val anchors = DatumAnchors.compute(
            context = context,
            viewportWidthPx = resources.displayMetrics.widthPixels,
            viewportHeightPx = resources.displayMetrics.heightPixels,
            isTvDisplay = isTv
        )
        val targetW = anchors.oneThirdWidthPx
        drawerShell.layoutParams = LayoutParams(targetW, LayoutParams.MATCH_PARENT, drawerGravity)
        drawerShell.background = DatumDrawables.hairlineBorder(
            context = context,
            bgColor = DatumTokens.plateColor(theme),
            left = drawerGravity == Gravity.RIGHT,
            right = drawerGravity == Gravity.LEFT,
            ruleColor = DatumTokens.ruleActiveColor(theme)
        )

        renderPinnedHeader(theme, layoutState)
        renderSearchBar(theme)
        renderSections(theme, layoutState)

        lastStructuralSignature = computeStructuralSignature()
        if (preserveScroll) {
            sectionsScroll.post {
                sectionsScroll.scrollTo(0, prevScrollY)
                if (scrollIntoViewId != null) {
                    val section = sectionAnchors[scrollIntoViewId]
                    if (section != null) {
                        val availH = sectionsScroll.height - sectionsScroll.paddingTop - sectionsScroll.paddingBottom
                        if (section.height <= availH) {
                            val bottomTarget = (sectionsScroll.paddingTop + section.bottom + sectionsScroll.paddingBottom - sectionsScroll.height).coerceAtLeast(0)
                            if (bottomTarget > sectionsScroll.scrollY) {
                                sectionsScroll.smoothScrollTo(0, bottomTarget)
                            }
                        } else {
                            sectionsScroll.smoothScrollTo(0, section.top.coerceAtLeast(0))
                        }
                    }
                }
            }
        }
    }

    // ========================================================================
    // COMPACT PINNED TITLE HEADER (100% of body below scrolls freely)
    // ========================================================================

    private fun renderPinnedHeader(theme: ThemeState, layoutState: LayoutState) {
        pinnedHeader.removeAllViews()
        val padH = context.dp(16)
        pinnedHeader.setPadding(padH, context.dp(10), padH, context.dp(10))
        pinnedHeader.background = DatumDrawables.hairlineBorder(
            context = context,
            bgColor = DatumTokens.groundColor(theme),
            bottom = true,
            ruleColor = DatumTokens.ruleColor(theme)
        )

        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "EntropicUI"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(DatumTokens.inkColor(theme))
        })
        titleCol.addView(TextView(context).apply {
            val profTag = if (layoutState.activeProfile == ScaleProfileMode.TV) "TV 1.35×" else "Phone"
            val gridTag = if (layoutState.grid.rows == 1 && layoutState.grid.cols == 2) "2:1" else "${layoutState.grid.rows}×${layoutState.grid.cols}"
            text = "$profTag · $gridTag · ${theme.name}"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            setTextColor(DatumTokens.inkSecondaryColor(theme))
        })
        titleRow.addView(titleCol)

        val undoBtn = GlyphButtonView(
            context, theme,
            GlyphDrawable(
                TrayGlyph.UNDO,
                if (store.canUndo()) DatumTokens.inkColor(theme) else DatumTokens.inkMutedColor(theme),
                DatumTokens.signalColor(theme)
            ),
            iconSizeDp = 15, padDp = 6,
            // Round-15 P2: label the icon-only undo button for TalkBack.
            label = "Undo last change"
        ).apply {
            isEnabled = store.canUndo()
            setOnClickListener {
                store.undo()
                // Round-20 L-5: drag guard — see the section-header click above.
                if (isSliderDragging) {
                    pendingRebuildAfterDrag = true
                    lastStructuralSignature = ""
                } else if (lastStructuralSignature != computeStructuralSignature()) {
                    lastStructuralSignature = ""
                    rebuildDrawer(preserveScroll = true)
                }
            }
        }
        titleRow.addView(undoBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = context.dp(6) })

        // No window-control chrome ([ _ ] [ □ ] [ × ]): the drawer closes via the
        // backdrop scrim, the Escape/back guard, or the undo button stays for edits.
        pinnedHeader.addView(titleRow)
    }

    private fun renderSearchBar(theme: ThemeState) {
        val sig = "${theme.surfaceBg}|${theme.canvasBg}|${theme.capsuleBg}|${theme.border}|${theme.textPrimary}|${theme.textMuted}|${theme.accent}"
        if (sig == lastSearchBarThemeSig && activeSearchInput != null) {
            activeSearchClear?.visibility = if (searchQuery.isNotBlank()) VISIBLE else GONE
            return
        }
        lastSearchBarThemeSig = sig
        // Round-20 L-2: a theme edit while the drawer is open (preset rows keep
        // the editor focused, so the IME stays up) used to kill the typing
        // session here — the rebuild created a fresh EditText with the text and
        // cursor restored but no focus, dropping the IME mid-keystroke. Capture
        // focus BEFORE the teardown and restore it after (the capsule received
        // this treatment in round-14 L-6 / R7 / R8; the drawer's field never did).
        val hadFocus = activeSearchInput?.hasFocus() == true
        searchBarHost.removeAllViews()

        val padH = context.dp(16)
        searchBarHost.setPadding(padH, context.dp(8), padH, context.dp(8))
        searchBarHost.background = DatumDrawables.hairlineBorder(
            context = context,
            bgColor = DatumTokens.groundColor(theme),
            bottom = true,
            ruleColor = DatumTokens.ruleColor(theme)
        )

        val well = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(10), context.dp(6), context.dp(8), context.dp(6))
            background = DatumDrawables.recessedWell(
                context = context,
                wellColor = DatumTokens.wellColor(theme),
                ruleColor = DatumTokens.ruleColor(theme)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val searchGlyph = object : View(context) {
            private val d = GlyphDrawable(
                TrayGlyph.SEARCH,
                DatumTokens.inkSecondaryColor(theme),
                DatumTokens.signalColor(theme)
            )
            private val b = Rect() // reused per-draw (L-1)
            override fun onDraw(canvas: Canvas) {
                b.set(0, 0, width, height)
                d.bounds = b
                d.draw(canvas)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(14), context.dp(14)).apply {
                marginEnd = context.dp(8)
            }
        }

        val clearBtn = TextView(context).apply {
            text = "×"
            textSize = 15f
            setTextColor(DatumTokens.inkSecondaryColor(theme))
            setPadding(context.dp(6), 0, context.dp(2), 0)
            visibility = if (searchQuery.isNotBlank()) VISIBLE else GONE
            setOnClickListener {
                activeSearchInput?.setText("")
            }
        }

        val input = EditText(context).apply {
            hint = "Search settings..."
            setText(searchQuery)
            setSelection(searchQuery.length)
            textSize = 12.5f
            setSingleLine(true)
            background = null
            setPadding(0, 0, 0, 0)
            setTextColor(DatumTokens.inkColor(theme))
            setHintTextColor(DatumTokens.inkMutedColor(theme))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString() ?: ""
                clearBtn.visibility = if (searchQuery.isNotBlank()) VISIBLE else GONE
                // Same drag guard as syncWithState: rebuilding mid-gesture detaches the
                // in-drag slider, whose onGestureEnd then never fires — the drawer would
                // stop tracking the store with a dimmed scrim until closed.
                if (isSliderDragging) {
                    pendingRebuildAfterDrag = true
                    // searchQuery isn't part of the structural signature, so force the
                    // post-gesture rebuild to run with the new filter.
                    lastStructuralSignature = ""
                } else {
                    renderSections(store.theme, store.layout)
                    sectionsScroll.scrollTo(0, 0)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // r12 L-5: while a hardware keyboard is attached, a tap on this field must not
        // raise the software keyboard next to it (the framework shows it on some
        // devices) — the hardware input serves the field, matching the capsule's
        // gated summon and the attach-moment sweep.
        input.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus && store.runtime.hasKeyboard) {
                v.post {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as?
                        android.view.inputmethod.InputMethodManager
                    imm?.hideSoftInputFromWindow(v.windowToken, 0)
                }
            }
        }
        activeSearchInput = input
        activeSearchClear = clearBtn
        well.addView(searchGlyph)
        well.addView(input)
        well.addView(clearBtn)
        searchBarHost.addView(well)
        if (hadFocus && input.requestFocus()) {
            // r12 L-5 gate: while a hardware keyboard is attached, focus alone
            // restores the typing session — never raise the software keyboard
            // beside it. Also only re-show if the IME was actually visible.
            val imeWasUp = rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
            if (imeWasUp && !store.runtime.hasKeyboard) {
                input.post {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as?
                        android.view.inputmethod.InputMethodManager
                    imm?.showSoftInput(input, 0)
                }
            }
        }
    }

    private fun sectionMatchesQuery(q: String, title: String, subtitle: String, keywords: String): Boolean {
        if (q.isEmpty()) return true
        val haystack = "$title $subtitle $keywords".lowercase(Locale.getDefault())
        return q.split(' ').filter { it.isNotBlank() }.all { haystack.contains(it) }
    }

    // ========================================================================
    // SCROLLABLE VISIBILITY TOGGLES + 5 CONSOLIDATED INSPECTOR SECTIONS
    // ========================================================================

    private fun renderSections(theme: ThemeState, layoutState: LayoutState) {
        sectionsContainer.removeAllViews()
        sectionAnchors.clear()
        sectionsContainer.setPadding(0, 0, 0, context.dp(24))
        val q = searchQuery.trim().lowercase(Locale.getDefault())
        var matchedCount = 0

        if (sectionMatchesQuery(
                q, "Workspace chrome", "Toggle tray, dock, search, and app drawer",
                "status tray dock strip search app drawer start menu ubuntu grid visibility show hide"
            )
        ) {
            matchedCount++
            addCollapsibleSection(
                id = "visibility",
                title = "Workspace chrome",
                subtitle = "Toggle tray, dock, search, and app drawer",
                theme = theme,
                hasReset = false,
                forceExpanded = q.isNotEmpty()
            ) { body ->
                val ruleCol = DatumTokens.ruleColor(theme)
                fun addSwitchRow(view: View) {
                    val rowWrap = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        background = DatumDrawables.hairlineBorder(
                            context = context,
                            bgColor = Color.TRANSPARENT,
                            bottom = true,
                            ruleColor = ruleCol
                        )
                    }
                    rowWrap.addView(view)
                    body.addView(rowWrap, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ))
                }
                addSwitchRow(EntropicSwitch(context, theme, "Status tray", layoutState.trayEnabled) { checked ->
                    store.updateLayout { it.copy(trayEnabled = checked) }
                })
                addSwitchRow(EntropicSwitch(context, theme, "Dock strip", layoutState.dockEnabled) { checked ->
                    store.updateLayout { it.copy(dockEnabled = checked) }
                })
                addSwitchRow(EntropicSwitch(context, theme, "Search", layoutState.searchEnabled) { checked ->
                    store.updateLayout { it.copy(searchEnabled = checked) }
                })
                addSwitchRow(EntropicSwitch(context, theme, "App drawer", layoutState.appDrawerEnabled) { checked ->
                    store.updateLayout { it.copy(appDrawerEnabled = checked) }
                })
                if (layoutState.appDrawerEnabled) {
                    body.addView(makeChoiceRow(
                        theme,
                        listOf(
                            "Start menu" to (layoutState.appDrawerStyle == AppDrawerStyle.START_MENU),
                            "Ubuntu grid" to (layoutState.appDrawerStyle == AppDrawerStyle.UBUNTU_GRID)
                        )
                    ) { idx ->
                        val style = if (idx == 0) AppDrawerStyle.START_MENU else AppDrawerStyle.UBUNTU_GRID
                        store.updateLayout { it.copy(appDrawerStyle = style) }
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = context.dp(8) }
                    })
                }
            }
        }

        if (sectionMatchesQuery(
                q, "Grid & tiles", "Layout presets, spacing, corners, tile scale",
                "columns rows gap margin corner radius hero quadrant scale label font"
            )
        ) {
            matchedCount++
            addCollapsibleSection(
                id = "grid",
                title = "Grid & tiles",
                subtitle = "Layout presets, spacing, corners, tile scale",
                theme = theme,
                hasReset = true,
                forceExpanded = q.isNotEmpty()
            ) {
                renderGridAndTilesSection(it, theme, layoutState)
            }
        }
        if (sectionMatchesQuery(
                q, "Search", "Band 1 search sheet toggle and shortcut",
                "top rail spine shortcut slash spacebar find pill width icon"
            )
        ) {
            matchedCount++
            addCollapsibleSection(
                id = "search",
                title = "Search",
                subtitle = "Band 1 search sheet toggle and shortcut",
                theme = theme,
                hasReset = true,
                forceExpanded = q.isNotEmpty()
            ) {
                renderSearchSection(it, theme, layoutState)
            }
        }
        if (sectionMatchesQuery(
                q, "Status tray", "Tray icons, order, clock format",
                "wifi bluetooth battery clock 24h cast settings power order reorder"
            )
        ) {
            matchedCount++
            addCollapsibleSection(
                id = "tray",
                title = "Status tray",
                subtitle = "Tray icons, order, clock format",
                theme = theme,
                hasReset = true,
                forceExpanded = q.isNotEmpty()
            ) {
                renderTraySection(it, theme, layoutState)
            }
        }
        if (sectionMatchesQuery(
                q, "Dock", "Bottom strip position, pinned apps, hover labels",
                "bottom left right pinned apps icon size opacity hover labels"
            )
        ) {
            matchedCount++
            addCollapsibleSection(
                id = "dock",
                title = "Dock",
                subtitle = "Bottom strip position, pinned apps, hover labels",
                theme = theme,
                hasReset = true,
                forceExpanded = q.isNotEmpty()
            ) {
                renderDockSection(it, theme, layoutState)
            }
        }
        if (sectionMatchesQuery(
                q, "Theme", "Active palette, quick presets, Theme Studio",
                "theme studio color palette dark light preset wallpaper"
            )
        ) {
            matchedCount++
            addCollapsibleSection(
                id = "theme",
                title = "Theme",
                subtitle = "Active palette, quick presets, Theme Studio",
                theme = theme,
                hasReset = false,
                forceExpanded = q.isNotEmpty()
            ) {
                renderThemeSection(it, theme)
            }
        }
        if (sectionMatchesQuery(
                q, "Display, audio & Linux", "Phone/TV profile, safe margin, audio, EntropicLinux",
                "phone tv profile safe margin audio wizard reset route linux distro coexistence"
            )
        ) {
            matchedCount++
            addCollapsibleSection(
                id = "system",
                title = "Display, audio & Linux",
                subtitle = "Phone/TV profile, safe margin, audio, EntropicLinux",
                theme = theme,
                hasReset = true,
                forceExpanded = q.isNotEmpty()
            ) {
                renderSystemSection(it, theme, layoutState)
            }
        }

        if (matchedCount == 0) {
            sectionsContainer.addView(TextView(context).apply {
                text = "No matching settings"
                textSize = 12.5f
                setTextColor(DatumTokens.inkMutedColor(theme))
                gravity = Gravity.CENTER
                setPadding(context.dp(16), context.dp(28), context.dp(16), context.dp(28))
            })
        }
    }

    private fun addCollapsibleSection(
        id: String,
        title: String,
        subtitle: String,
        theme: ThemeState,
        hasReset: Boolean,
        forceExpanded: Boolean = false,
        populateBody: (LinearLayout) -> Unit
    ) {
        val isOpen = forceExpanded || expandedSections.contains(id)
        val ruleCol = DatumTokens.ruleColor(theme)
        val section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = DatumDrawables.hairlineBorder(
                context = context,
                bgColor = if (isOpen) DatumTokens.groundColor(theme) else Color.TRANSPARENT,
                bottom = true,
                ruleColor = ruleCol
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        sectionAnchors[id] = section

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(16), context.dp(11), context.dp(14), context.dp(11))
            if (isOpen) {
                background = DatumDrawables.selectionRow(
                    context = context,
                    bgColor = DatumTokens.groundColor(theme),
                    signalWash = DatumTokens.signalWashColor(theme),
                    signalColor = DatumTokens.signalColor(theme),
                    bottomRuleColor = ruleCol
                )
            }
            setOnClickListener {
                val nowOpen = if (expandedSections.contains(id)) {
                    expandedSections.remove(id)
                    false
                } else {
                    expandedSections.add(id)
                    true
                }
                // Round-20 L-5: the drag guard syncWithState and the search
                // TextWatcher already enforce — rebuilding mid-gesture detaches
                // the in-drag slider, whose onGestureEnd then never fires (no
                // UP/CANCEL reaches the detached trackBar), leaving the drag
                // scrim up and every later sync deferred until close.
                if (isSliderDragging) {
                    pendingRebuildAfterDrag = true
                    lastStructuralSignature = ""
                } else {
                    rebuildDrawer(preserveScroll = true, scrollIntoViewId = if (nowOpen) id else null)
                }
            }
        }

        val chevron = object : View(context) {
            private val d = GlyphDrawable(
                if (isOpen) TrayGlyph.CHEVRON_DOWN else TrayGlyph.CHEVRON_RIGHT,
                if (isOpen) DatumTokens.inkColor(theme) else DatumTokens.inkSecondaryColor(theme),
                DatumTokens.signalColor(theme)
            )
            private val b = Rect() // reused per-draw (L-1)
            override fun onDraw(canvas: Canvas) {
                b.set(0, 0, width, height)
                d.bounds = b
                d.draw(canvas)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(14), context.dp(14)).apply {
                marginEnd = context.dp(10)
            }
        }
        headerRow.addView(chevron)

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = title
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (isOpen) DatumTokens.inkColor(theme) else DatumTokens.inkSecondaryColor(theme))
        })
        if (subtitle.isNotBlank()) {
            titleCol.addView(TextView(context).apply {
                text = subtitle
                textSize = 11f
                setTextColor(DatumTokens.inkMutedColor(theme))
                maxLines = 1
            })
        }
        headerRow.addView(titleCol)

        if (isOpen && hasReset) {
            headerRow.addView(TextView(context).apply {
                text = "Reset"
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(DatumTokens.inkSecondaryColor(theme))
                setPadding(context.dp(8), context.dp(3), context.dp(8), context.dp(3))
                background = DatumDrawables.flatPlate(
                    context = context,
                    bgColor = Color.TRANSPARENT,
                    strokeColor = DatumTokens.ruleActiveColor(theme),
                    strokeDp = DatumTokens.RULE_STROKE_DP,
                    radiusDp = DatumTokens.RADIUS_WELL_DP
                )
                setOnClickListener {
                    // resetSectionScales("tray") folds the item-order/enabled reset in, so
                    // every section Reset lands as exactly one undo-able change.
                    store.resetSectionScales(id)
                    // Round-20 L-5: drag guard — see the section-header click above.
                    if (isSliderDragging) {
                        pendingRebuildAfterDrag = true
                        lastStructuralSignature = ""
                    } else if (lastStructuralSignature != computeStructuralSignature()) {
                        lastStructuralSignature = ""
                        rebuildDrawer(preserveScroll = true)
                    }
                }
            })
        }

        section.addView(headerRow)

        if (isOpen) {
            val body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(16), context.dp(8), context.dp(16), context.dp(14))
            }
            populateBody(body)
            section.addView(body)
        }

        sectionsContainer.addView(section)
    }

    private fun addFineTuneBlock(
        sectionId: String,
        theme: ThemeState,
        parent: LinearLayout,
        populate: (LinearLayout) -> Unit
    ) {
        val open = fineTuneSections.contains(sectionId)
        val toggleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(4), context.dp(10), context.dp(4), context.dp(6))
            setOnClickListener {
                if (fineTuneSections.contains(sectionId)) fineTuneSections.remove(sectionId)
                else fineTuneSections.add(sectionId)
                // Round-20 L-5: drag guard — see the section-header click above.
                if (isSliderDragging) {
                    pendingRebuildAfterDrag = true
                    lastStructuralSignature = ""
                } else {
                    rebuildDrawer(preserveScroll = true)
                }
            }
        }
        toggleRow.addView(TextView(context).apply {
            text = if (open) "▾  Fine-Tune" else "▸  Fine-Tune"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.accent))
        })
        parent.addView(toggleRow)

        if (open) {
            val sub = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(4), context.dp(4), context.dp(4), 0)
            }
            populate(sub)
            parent.addView(sub)
        }
    }

    // ========================================================================
    // 1. GRID & TILES (MERGED GEOMETRY, PADDING, RADIUS & SCALING)
    // ========================================================================

    private fun renderGridAndTilesSection(body: LinearLayout, theme: ThemeState, layoutState: LayoutState) {
        val scales = layoutState.scales
        val grid = layoutState.grid

        body.addView(makeSubLabel("Desktop presets", theme))
        val wsPresetRow1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(6) }
        }
        listOf(
            "Workstation" to "workstation",
            "TV Cast" to "tv_cast",
            "Ubuntu Deck" to "ubuntu_deck"
        ).forEachIndexed { idx, (label, id) ->
            wsPresetRow1.addView(makeChipBtn(context, theme, label, accent = false) {
                store.applyWorkspacePreset(id)
                Toast.makeText(context, "Applied $label layout (Undo available)", Toast.LENGTH_SHORT).show()
            }.apply {
                gravity = Gravity.CENTER
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.dp(6)
                }
            })
        }
        body.addView(wsPresetRow1)

        val wsPresetRow2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(6) }
        }
        listOf(
            "Dense 3×6" to "dense",
            "Clean Canvas" to "clean"
        ).forEachIndexed { idx, (label, id) ->
            wsPresetRow2.addView(makeChipBtn(context, theme, label, accent = false) {
                store.applyWorkspacePreset(id)
                Toast.makeText(context, "Applied $label layout (Undo available)", Toast.LENGTH_SHORT).show()
            }.apply {
                gravity = Gravity.CENTER
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.dp(6)
                }
            })
        }
        body.addView(wsPresetRow2)

        body.addView(TextView(context).apply {
            text = "Tip: Right-click or long-press any tile, dock icon, or empty wallpaper to customize it directly."
            textSize = 11f
            setTextColor(safeColor(theme.textMuted))
            setPadding(context.dp(2), context.dp(2), context.dp(2), context.dp(4))
        })

        body.addView(makeSubLabel("DIMENSIONS (1×1 → 4×8)", theme))
        body.addView(makeScaleSlider(
            label = "Rows", min = 1, max = 4, current = grid.rows, unit = "r",
            target = HighlightTarget.WORKSPACE_FRAME, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.copy(grid = st.grid.copy(rows = v)) } })
        body.addView(makeScaleSlider(
            label = "Columns", min = 1, max = 8, current = grid.cols, unit = "c",
            target = HighlightTarget.WORKSPACE_FRAME, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.copy(grid = st.grid.copy(cols = v)) } })

        val presetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(8) }
        }
        listOf("1×2" to (1 to 2), "1×3" to (1 to 3), "2×4" to (2 to 4), "4×8" to (4 to 8)).forEachIndexed { idx, (label, dims) ->
            val selected = grid.rows == dims.first && grid.cols == dims.second
            presetRow.addView(makeChipBtn(context, theme, label, accent = selected) {
                store.updateLayout { st -> st.copy(grid = st.grid.copy(rows = dims.first, cols = dims.second)) }
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.dp(6)
                }
            })
        }
        body.addView(presetRow)

        body.addView(makeSubLabel("Spacing and radius", theme))
        body.addView(makeScaleSlider(
            label = "Grid Padding", min = 0, max = 44, current = scales.heroPaddingDp, unit = "dp",
            target = HighlightTarget.WORKSPACE_FRAME, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(heroPaddingDp = v) } } })
        body.addView(makeScaleSlider(
            label = "Corner Radius", min = 0, max = 36, current = theme.heroCornerDp, unit = "dp",
            target = HighlightTarget.HERO_TILES, theme = theme
        ) { v ->
            store.updateTheme(recordUndo = false) {
                it.copy(heroCornerDp = v, quadrantCornerDp = (v / 2).coerceIn(0, 26))
            }
        })

        addFineTuneBlock("grid", theme, body) { sub ->
            sub.addView(makeScaleSlider(
                label = "Inner Card Inset", min = 2, max = 36, current = scales.tileInsetDp, unit = "dp",
                target = HighlightTarget.HERO_TILES, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(tileInsetDp = v) } } })
            sub.addView(makeScaleSlider(
                label = "Outer Gutter", min = 2, max = 36, current = scales.splitGapDp, unit = "dp",
                target = HighlightTarget.WORKSPACE_FRAME, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(splitGapDp = v) } } })
            sub.addView(makeScaleSlider(
                label = "Sub-Grid Gap", min = 2, max = 24, current = scales.quadrantGapDp, unit = "dp",
                target = HighlightTarget.QUADRANT_TILES, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(quadrantGapDp = v) } } })
            sub.addView(makeScaleSlider(
                label = "Hero Icon Scale", min = 28, max = 148, current = scales.heroIconDp, unit = "dp",
                target = HighlightTarget.HERO_TILES, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(heroIconDp = v) } } })
            sub.addView(makeScaleSlider(
                label = "Hero Title Scale", min = 12, max = 44, current = scales.heroTextSp, unit = "sp",
                target = HighlightTarget.HERO_TILES, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(heroTextSp = v) } } })
            sub.addView(makeScaleSlider(
                label = "Sub-Cell Icon Scale", min = 16, max = 86, current = scales.quadrantIconDp, unit = "dp",
                target = HighlightTarget.QUADRANT_TILES, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(quadrantIconDp = v) } } })
            sub.addView(makeScaleSlider(
                label = "Sub-Cell Title Scale", min = 9, max = 26, current = scales.quadrantTextSp, unit = "sp",
                target = HighlightTarget.QUADRANT_TILES, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(quadrantTextSp = v) } } })
            sub.addView(makeScaleSlider(
                label = "Backdrop Scrim", min = 0, max = 230, current = theme.scrimStrength, unit = "",
                target = HighlightTarget.HERO_TILES, theme = theme
            ) { v -> store.updateTheme(recordUndo = false) { it.copy(scrimStrength = v) } })
        }
    }

    // ========================================================================
    // 2. SEARCH
    // ========================================================================

    private fun renderSearchSection(body: LinearLayout, theme: ThemeState, layoutState: LayoutState) {
        body.addView(TextView(context).apply {
            text = "Search opens welded beneath Band 1 (Top Spine). Press / or Space from the workspace to jump straight in. The pill width is tunable below; Reset Size on the capsule's context menu restores the 224dp default."
            textSize = 11.5f
            setTextColor(DatumTokens.inkSecondaryColor(theme))
            setPadding(0, context.dp(4), 0, context.dp(8))
        })
        body.addView(EntropicSwitch(context, theme, "Show Search in top rail", layoutState.searchEnabled) { checked ->
            store.updateLayout { it.copy(searchEnabled = checked) }
        })
        // Pill width now actually drives positionCapsule() (previously persisted but
        // never applied). Bounds mirror SearchCapsuleConfig.fromJson's coerceIn(130, 560).
        body.addView(makeScaleSlider(
            label = "Pill Width", min = 130, max = 560, current = layoutState.search.widthDp, unit = "dp",
            target = HighlightTarget.SEARCH_CAPSULE, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.copy(search = st.search.copy(widthDp = v)) } })

        // Direct entry point for the capsule icon picker (previously only reachable from
        // the capsule's own right-click context menu).
        body.addView(makeChipBtn(context, theme, "Choose Search Icon", accent = false) {
            onPickSearchIcon()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(8) }
        })
    }

    // ========================================================================
    // 3. STATUS TRAY
    // ========================================================================

    private fun renderTraySection(body: LinearLayout, theme: ThemeState, layoutState: LayoutState) {
        val scales = layoutState.scales
        // Round-8 L-4: the reorder row's child order mirrors under RTL while the raw
        // chevron glyphs don't — mirror the drawables so "Move Up"/"Move Down" keep
        // pointing outward symmetrically in both layout directions.
        val isRtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

        body.addView(makeSubLabel("Items and order", theme))
        layoutState.trayItems.forEachIndexed { idx, item ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(8), context.dp(4), context.dp(6), context.dp(4))
                background = DatumDrawables.hairlineBorder(
                    context = context,
                    bgColor = if (item.enabled) DatumTokens.plateColor(theme) else DatumTokens.wellColor(theme),
                    bottom = true,
                    ruleColor = DatumTokens.ruleColor(theme)
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(6) }
            }

            val sw = EntropicSwitch(context, theme, item.id.displayName, item.enabled) { checked ->
                store.toggleTrayItem(item.id, checked)
            }.apply {
                setPadding(context.dp(4), context.dp(2), context.dp(4), context.dp(2))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(sw)

            val upBtn = GlyphButtonView(
                context, theme,
                GlyphDrawable(
                    TrayGlyph.CHEVRON_LEFT,
                    if (idx > 0) safeColor(theme.textPrimary) else withAlpha(safeColor(theme.textMuted), 70),
                    safeColor(theme.accent),
                    mirrorHorizontal = isRtl
                ),
                iconSizeDp = 12, padDp = 4,
                // Round-15 P2: label the icon-only reorder button for TalkBack.
                label = "Move tray item up"
            ).apply {
                isEnabled = idx > 0
                setOnClickListener { store.moveTrayItem(item.id, -1) }
            }
            val dnBtn = GlyphButtonView(
                context, theme,
                GlyphDrawable(
                    TrayGlyph.CHEVRON_RIGHT,
                    if (idx < layoutState.trayItems.lastIndex) safeColor(theme.textPrimary) else withAlpha(safeColor(theme.textMuted), 70),
                    safeColor(theme.accent),
                    mirrorHorizontal = isRtl
                ),
                iconSizeDp = 12, padDp = 4,
                // Round-15 P2: label the icon-only reorder button for TalkBack.
                label = "Move tray item down"
            ).apply {
                isEnabled = idx < layoutState.trayItems.lastIndex
                setOnClickListener { store.moveTrayItem(item.id, +1) }
            }

            row.addView(upBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(4) })
            row.addView(dnBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(4) })
            body.addView(row)
        }

        body.addView(makeScaleSlider(
            label = "Clock Scale", min = 11, max = 34, current = scales.clockScaleSp, unit = "sp",
            target = HighlightTarget.CLOCK, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(clockScaleSp = v) } } })
        body.addView(makeScaleSlider(
            label = "Tray Icons Scale", min = 14, max = 40, current = scales.trayIconDp, unit = "dp",
            target = HighlightTarget.TRAY_ICONS, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(trayIconDp = v) } } })
        body.addView(makeScaleSlider(
            label = "Settings Gear Scale", min = 14, max = 44, current = scales.settingsGearDp, unit = "dp",
            target = HighlightTarget.SETTINGS_GEAR, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(settingsGearDp = v) } } })

        addFineTuneBlock("tray", theme, body) { sub ->
            sub.addView(makeScaleSlider(
                label = "Tray Spacing", min = 2, max = 22, current = scales.traySpacingDp, unit = "dp",
                target = HighlightTarget.TRAY_ICONS, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(traySpacingDp = v) } } })
            sub.addView(EntropicSwitch(context, theme, "24-Hour Clock", layoutState.use24HourClock) { checked ->
                store.updateLayout { it.copy(use24HourClock = checked) }
            })
            sub.addView(EntropicSwitch(context, theme, "Show Date in Tray", layoutState.showDateInClock) { checked ->
                store.updateLayout { it.copy(showDateInClock = checked) }
            })
        }
    }

    // ========================================================================
    // 4. DOCK
    // ========================================================================

    private fun renderDockSection(body: LinearLayout, theme: ThemeState, layoutState: LayoutState) {
        val scales = layoutState.scales
        body.addView(makeSubLabel("Position", theme))
        body.addView(makeChoiceRow(
            theme,
            listOf(
                "Bottom" to (layoutState.dockPosition == DockPosition.BOTTOM),
                "Left" to (layoutState.dockPosition == DockPosition.LEFT),
                "Right" to (layoutState.dockPosition == DockPosition.RIGHT)
            )
        ) { idx ->
            val pos = when (idx) {
                0 -> DockPosition.BOTTOM
                1 -> DockPosition.LEFT
                else -> DockPosition.RIGHT
            }
            store.updateLayout { it.copy(dockPosition = pos) }
        })

        body.addView(makeScaleSlider(
            label = "Icon Scale", min = 24, max = 80, current = scales.dockIconDp, unit = "dp",
            target = HighlightTarget.DOCK, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(dockIconDp = v) } } })
        body.addView(makeScaleSlider(
            label = "Hover Magnification", min = 100, max = 145, current = scales.dockHoverScalePct, unit = "%",
            target = HighlightTarget.DOCK, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(dockHoverScalePct = v) } } })

        addFineTuneBlock("dock", theme, body) { sub ->
            sub.addView(makeScaleSlider(
                label = "Opacity", min = 0, max = 255, current = theme.dockAlpha, unit = "",
                target = HighlightTarget.DOCK, theme = theme
            ) { v -> store.updateTheme(recordUndo = false) { it.copy(dockAlpha = v) } })
            sub.addView(makeScaleSlider(
                label = "Corner Radius", min = 0, max = 42, current = theme.dockCornerDp, unit = "dp",
                target = HighlightTarget.DOCK, theme = theme
            ) { v -> store.updateTheme(recordUndo = false) { it.copy(dockCornerDp = v) } })
            sub.addView(makeScaleSlider(
                label = "Padding", min = 4, max = 28, current = scales.dockPaddingDp, unit = "dp",
                target = HighlightTarget.DOCK, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(dockPaddingDp = v) } } })
            sub.addView(makeScaleSlider(
                label = "Edge Offset", min = 0, max = 36, current = scales.dockEdgeOffsetDp, unit = "dp",
                target = HighlightTarget.DOCK, theme = theme
            ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(dockEdgeOffsetDp = v) } } })
            sub.addView(EntropicSwitch(context, theme, "Show Hover Label", layoutState.dockShowLabelsOnHover) { checked ->
                store.updateLayout { it.copy(dockShowLabelsOnHover = checked) }
            })
        }
    }

    // ========================================================================
    // 5. THEME
    // ========================================================================

    private fun renderThemeSection(body: LinearLayout, theme: ThemeState) {
        val ruleCol = DatumTokens.ruleColor(theme)

        // Active theme summary row with 3 square swatch chips + Customize action
        val activeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(10), context.dp(9), context.dp(10), context.dp(9))
            background = DatumDrawables.selectionRow(
                context = context,
                bgColor = DatumTokens.wellColor(theme),
                signalWash = DatumTokens.signalWashColor(theme),
                signalColor = DatumTokens.signalColor(theme),
                bottomRuleColor = ruleCol
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(8) }
        }
        listOf(theme.canvasBg, theme.accent, theme.accentSecondary).forEach { hex ->
            activeRow.addView(View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = context.dpF(1f)
                    setColor(safeColor(hex))
                    setStroke(context.dp(1).coerceAtLeast(1), ruleCol)
                }
                layoutParams = LinearLayout.LayoutParams(context.dp(12), context.dp(12)).apply {
                    marginEnd = context.dp(4)
                }
            })
        }
        activeRow.addView(TextView(context).apply {
            text = theme.name
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(DatumTokens.inkColor(theme))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(6)
            }
        })
        activeRow.addView(makeChipBtn(context, theme, "Customize", accent = true) {
            onOpenThemeStudio()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })
        body.addView(activeRow)

        body.addView(makeSubLabel("Quick presets", theme))
        // Built-in presets first, then the most recent custom themes; the full saved
        // library (with delete) stays in Theme Studio → Library.
        store.allAvailableThemes().take(8).forEach { preset ->
            val active = preset.copy(canvasImageFile = theme.canvasImageFile) == theme
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                background = if (active) {
                    DatumDrawables.selectionRow(
                        context = context,
                        bgColor = Color.TRANSPARENT,
                        signalWash = DatumTokens.signalWashColor(theme),
                        signalColor = DatumTokens.signalColor(theme),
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
                setOnClickListener {
                    store.updateTheme { cur -> preset.copy(canvasImageFile = cur.canvasImageFile) }
                }
            }
            row.addView(View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = context.dpF(1f)
                    setColor(safeColor(preset.accent))
                }
                layoutParams = LinearLayout.LayoutParams(context.dp(10), context.dp(10)).apply {
                    marginEnd = context.dp(8)
                }
            })
            row.addView(TextView(context).apply {
                text = preset.name
                textSize = 12.5f
                setTextColor(if (active) DatumTokens.inkColor(theme) else DatumTokens.inkSecondaryColor(theme))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (active) {
                row.addView(TextView(context).apply {
                    text = "Active"
                    textSize = 10.5f
                    typeface = Typeface.MONOSPACE
                    setTextColor(DatumTokens.signalColor(theme))
                })
            }
            body.addView(row)
        }
    }

    // ========================================================================
    // 6. DISPLAY, AUDIO & LINUX
    // ========================================================================

    private fun renderSystemSection(body: LinearLayout, theme: ThemeState, layoutState: LayoutState) {
        val scales = layoutState.scales

        body.addView(makeSubLabel("Display and audio", theme))
        body.addView(makeChoiceRow(
            theme,
            listOf(
                "Phone" to (layoutState.activeProfile == ScaleProfileMode.PHONE),
                "TV" to (layoutState.activeProfile == ScaleProfileMode.TV)
            )
        ) { idx ->
            val prof = if (idx == 0) ScaleProfileMode.PHONE else ScaleProfileMode.TV
            store.updateLayout { it.copy(activeProfile = prof) }
        })
        body.addView(EntropicSwitch(context, theme, "Auto-Switch on Display", layoutState.autoSwitchProfiles) { checked ->
            store.updateLayout { it.copy(autoSwitchProfiles = checked) }
        })
        body.addView(makeScaleSlider(
            label = "Safe Margin", min = 0, max = 64, current = scales.tvSafeMarginDp, unit = "dp",
            target = HighlightTarget.WORKSPACE_FRAME, theme = theme
        ) { v -> store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(tvSafeMarginDp = v) } } })

        val audioRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        audioRow.addView(makeChipBtn(context, theme, "Audio Wizard", accent = true) {
            onOpenAudioWizard()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        audioRow.addView(makeChipBtn(context, theme, "Reset Route", accent = false) {
            hardware.resetAudioRoute()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(8)
            }
        })
        body.addView(audioRow)

        // EntropicLinux Coexistence Status Card
        val rt = store.runtime
        body.addView(makeSubLabel("EntropicLinux coexistence", theme))
        val linuxCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            background = if (rt.entropicLinuxInstalled) {
                DatumDrawables.selectionRow(
                    context = context,
                    bgColor = DatumTokens.wellColor(theme),
                    signalWash = Color.TRANSPARENT,
                    signalColor = DatumTokens.provenColor(theme),
                    bottomRuleColor = DatumTokens.ruleColor(theme)
                )
            } else {
                DatumDrawables.recessedWell(
                    context = context,
                    wellColor = DatumTokens.wellColor(theme),
                    ruleColor = DatumTokens.ruleColor(theme)
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(8) }
        }
        linuxCard.addView(TextView(context).apply {
            text = if (rt.entropicLinuxInstalled) {
                val ver = if (rt.entropicLinuxVersion.isNotBlank()) "v${rt.entropicLinuxVersion}" else "Detected"
                "EntropicLinux Connected ($ver)"
            } else {
                "Standalone Mode (EntropicLinux Not Installed)"
            }
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(if (rt.entropicLinuxInstalled) DatumTokens.provenColor(theme) else safeColor(theme.textPrimary))
        })
        linuxCard.addView(TextView(context).apply {
            text = if (rt.entropicLinuxInstalled) {
                "${rt.entropicDistros.size} deployed system(s) • ${rt.runningDistroCount} live • Distro aliases & provider synced automatically."
            } else {
                "EntropicUI runs 100% standalone. Install EntropicLinux alongside it to unlock the live Linux systems dropdown & direct distro launching."
            }
            textSize = 11f
            setTextColor(safeColor(theme.textMuted))
            setPadding(0, context.dp(3), 0, if (rt.entropicLinuxInstalled) context.dp(8) else 0)
        })
        if (rt.entropicLinuxInstalled) {
            val lBtns = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            lBtns.addView(makeChipBtn(context, theme, "Open Console", accent = true) {
                close()
                EntropicLinuxBridge.openConsole(context)
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            lBtns.addView(makeChipBtn(context, theme, "Sync Distros", accent = false) {
                hardware.refreshCatalogAndLinuxAsync()
                Toast.makeText(context, "Refreshing EntropicLinux systems…", Toast.LENGTH_SHORT).show()
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = context.dp(8)
                }
            })
            linuxCard.addView(lBtns)
        }
        body.addView(linuxCard)

        // Notification Bridge status: the listener forwards posted notifications to the
        // EntropicLinux spool. Only meaningful when EntropicLinux is installed.
        if (rt.entropicLinuxInstalled) {
            val bridgeEnabled = notificationBridgeEnabled()
            val bridgeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(12), context.dp(9), context.dp(12), context.dp(9))
                background = DatumDrawables.recessedWell(
                    context = context,
                    wellColor = DatumTokens.wellColor(theme),
                    ruleColor = DatumTokens.ruleColor(theme)
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(8) }
            }
            bridgeRow.addView(TextView(context).apply {
                text = "Notification Bridge"
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(DatumTokens.inkColor(theme))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            bridgeRow.addView(TextView(context).apply {
                text = if (bridgeEnabled) "Forwarding" else "Off"
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
                setTextColor(if (bridgeEnabled) DatumTokens.provenColor(theme) else DatumTokens.inkMutedColor(theme))
                setPadding(0, 0, context.dp(8), 0)
            })
            bridgeRow.addView(makeChipBtn(context, theme, if (bridgeEnabled) "Settings" else "Enable", accent = !bridgeEnabled) {
                close()
                EntropicNotificationListenerService.openNotificationAccessSettings(context)
            })
            body.addView(bridgeRow)
        }

        addFineTuneBlock("system", theme, body) { sub ->
            sub.addView(makeScaleSlider(
                label = "Wallpaper Dim", min = 0, max = 235, current = theme.canvasDimAlpha, unit = "",
                target = HighlightTarget.WORKSPACE_FRAME, theme = theme
            ) { v -> store.updateTheme(recordUndo = false) { it.copy(canvasDimAlpha = v) } })
            sub.addView(makeScaleSlider(
                label = "Glass Opacity", min = 0, max = 255, current = theme.surfaceAlpha, unit = "",
                target = HighlightTarget.HERO_TILES, theme = theme
            ) { v -> store.updateTheme(recordUndo = false) { it.copy(surfaceAlpha = v) } })

            val jsonRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dp(6); bottomMargin = context.dp(6) }
            }
            jsonRow.addView(makeChipBtn(context, theme, "Theme JSON", accent = false) {
                DesktopDialogs.showJsonEditorModal(
                    context = context, theme = store.theme, title = "ThemeState.json",
                    initialJson = store.exportThemeJson(), onApply = { raw -> store.importThemeJson(raw) }
                )
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            jsonRow.addView(makeChipBtn(context, theme, "Layout JSON", accent = false) {
                DesktopDialogs.showJsonEditorModal(
                    context = context, theme = store.theme, title = "LayoutState.json",
                    initialJson = store.exportLayoutJson(), onApply = { raw -> store.importLayoutJson(raw) }
                )
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = context.dp(8)
                }
            })
            sub.addView(jsonRow)

            val linked = layoutState.dropFolderUri.isNotBlank()
            sub.addView(makeChipBtn(context, theme, if (linked) "Change Drop Folder" else "Link Drop Folder", accent = false) {
                onPickDropFolder()
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(6) }
            })
            sub.addView(makeChipBtn(context, theme, "Honor Launch Guard", accent = false) {
                hardware.openHonorAppLaunchGuard()
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(6) }
            })
            val clearCacheBtn = makeChipBtn(context, theme, "Clear Cache (…)", accent = false) {
                DesktopDialogs.showConfirmModal(
                    context = context, theme = store.theme, title = "Clear Asset Cache",
                    message = "Remove cached Iconify SVGs and Wallhaven backdrops from disk?",
                    confirmLabel = "Clear", destructive = true
                ) {
                    AssetRepository.clearAllCaches(context) {
                        if (!isDrawerOpen) return@clearAllCaches
                        if (isSliderDragging) {
                            pendingRebuildAfterDrag = true
                            lastStructuralSignature = ""
                        } else {
                            rebuildDrawer(preserveScroll = true)
                        }
                    }
                    Toast.makeText(context, "Asset cache cleared", Toast.LENGTH_SHORT).show()
                }
            }.apply { gravity = Gravity.CENTER }
            sub.addView(clearCacheBtn)
            AssetRepository.cacheSizeLabelAsync(context) { label ->
                if (clearCacheBtn.isAttachedToWindow) {
                    clearCacheBtn.text = "Clear Cache ($label)"
                }
            }
        }
    }

    private fun makeSubLabel(textStr: String, theme: ThemeState): TextView = TextView(context).apply {
        text = textStr
        textSize = 11f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(DatumTokens.inkMutedColor(theme))
        setPadding(context.dp(2), context.dp(12), 0, context.dp(6))
    }

    private fun makeChoiceRow(
        theme: ThemeState,
        items: List<Pair<String, Boolean>>,
        onPick: (Int) -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(8) }
        items.forEachIndexed { idx, (label, selected) ->
            addView(makeChipBtn(context, theme, label, accent = selected) { onPick(idx) }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.dp(6)
                }
            })
        }
    }

    private fun makeScaleSlider(
        label: String,
        min: Int,
        max: Int,
        current: Int,
        unit: String,
        target: HighlightTarget,
        theme: ThemeState,
        onChanged: (Int) -> Unit
    ): EntropicSlider {
        // Snapshot lazily on the first actual value change of a gesture: a press-release
        // drag that never moves the value must not consume an undo slot.
        var snapshotPushedForGesture = false
        return EntropicSlider(
            context = context, theme = theme, label = label, minVal = min, maxVal = max,
            initialVal = current, unit = unit,
            onHoverState = { active, badge ->
                if (active) store.setHighlight(target, badge) else store.clearHighlight()
            },
            onGestureStart = {
                isSliderDragging = true
                snapshotPushedForGesture = false
                updateScrimForDrag(true)
            },
            onValueChanged = { v ->
                // Round-15 P6: never write (or snapshot) from a closed drawer — a
                // mid-drag close left the in-flight gesture writing blind store
                // changes until finger-up (the slider self-cancel handles the tail).
                if (!isDrawerOpen) return@EntropicSlider
                if (!snapshotPushedForGesture) {
                    snapshotPushedForGesture = true
                    store.pushUndoSnapshot()
                }
                onChanged(v)
            },
            onGestureEnd = {
                isSliderDragging = false
                updateScrimForDrag(false)
                store.clearHighlight()
                if (pendingRebuildAfterDrag) {
                    pendingRebuildAfterDrag = false
                    syncWithState()
                }
            }
        )
    }
}
