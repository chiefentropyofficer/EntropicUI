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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Landscape-first 2-Pane Desktop Settings Inspector (viewportWidth >= 600dp)
 * with automatic collapsible single-column fallback for narrow/portrait viewports.
 *
 * - Strictly clamped inside `ViewportLayoutSolver.computeSafeFrame(...)` below Top Bar & above Dock.
 * - Compact 38dp sticky header ONLY (Title, profile pill, inline `SettingsRegistry` search, Undo, Close).
 * - Deduplicates Chrome Visibility toggles into a single collapsible group inside Workspace.
 * - Standalone-safe: zero Linux section when `com.entropic.linux` is not installed.
 */
class SettingsDrawerOverlay(
    context: Context,
    private val store: EntropicStore,
    private val hardware: HardwareBridge,
    private val onOpenAudioWizard: () -> Unit,
    private val onOpenThemeStudio: () -> Unit,
    private val onPickCanvasLocalImage: () -> Unit,
    private val onPickSearchIcon: () -> Unit,
    private val onPickDropFolder: () -> Unit,
    private val onClosed: () -> Unit = {}
) : FrameLayout(context) {

    var isDrawerOpen: Boolean = false
        private set

    private var isSliderDragging = false
    private var pendingRebuildAfterDrag = false
    private var lastStructuralSignature = ""
    private var lastTopBarRect: Rect? = null
    private var lastDockRect: Rect? = null

    private var selectedSectionId: String = "workspace"
    private var searchQuery: String = ""
    private var chromeVisibilityExpanded = false
    private val fineTuneSections = hashSetOf<String>()
    private val narrowExpandedSections = linkedSetOf("workspace")

    private val scrimBackdrop = View(context).apply {
        setBackgroundColor(Color.argb(64, 0, 0, 0))
        setOnClickListener { close() }
    }

    private val windowShell = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        isFocusable = true
        elevation = context.dpF(22f)
    }

    private val stickyHeader = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val contentHost = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
    }

    private var searchInputRef: EditText? = null
    private var railContainerRef: LinearLayout? = null
    private var detailScrollRef: ScrollView? = null
    private var detailContainerRef: LinearLayout? = null

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false

        windowShell.addView(
            stickyHeader,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        windowShell.addView(
            contentHost,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        addView(scrimBackdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(windowShell, LayoutParams(context.dp(620), context.dp(420), Gravity.CENTER))
    }

    fun updateAnchorBounds(topBarRect: Rect?, dockRect: Rect?) {
        lastTopBarRect = topBarRect?.let { Rect(it) }
        lastDockRect = dockRect?.let { Rect(it) }
        if (isDrawerOpen) applySafeWindowGeometry()
    }

    fun open(focusSection: String? = null) {
        if (focusSection != null) {
            selectedSectionId = mapLegacySectionId(focusSection)
            narrowExpandedSections.clear()
            narrowExpandedSections.add(selectedSectionId)
            searchQuery = ""
        }
        isDrawerOpen = true
        visibility = VISIBLE
        lastStructuralSignature = ""
        rebuildInspector(preserveScroll = focusSection == null)
    }

    private fun mapLegacySectionId(id: String): String = when (id) {
        "tray" -> "dock"
        "theme" -> "appearance"
        else -> id
    }

    fun close() {
        if (!isDrawerOpen) return
        isDrawerOpen = false
        isSliderDragging = false
        pendingRebuildAfterDrag = false
        store.clearHighlight()
        visibility = GONE
        onClosed()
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
            rebuildInspector(preserveScroll = true)
        }
    }

    private fun computeStructuralSignature(): String {
        val th = store.theme
        val ls = store.layout
        val rt = store.runtime
        return buildString {
            append(th.name).append('|').append(th.canvasBg).append('|').append(th.surfaceBg).append('|')
            append(th.accent).append('|').append(th.canvasImageFile).append('|')
            append(ls.grid.rows).append('x').append(ls.grid.cols).append('|')
            append(ls.trayEnabled).append('|').append(ls.trayItems.joinToString(",") { "${it.id.name}:${it.enabled}" }).append('|')
            append(ls.dockPosition.name).append('|').append(ls.dockEnabled).append('|')
            append(ls.searchPlacement.name).append('|').append(ls.search.mode.name).append('|')
            append(ls.search.expandLeftOnRight).append('|')
            append(ls.appDrawerEnabled).append('|').append(ls.appDrawerStyle.name).append('|')
            append(ls.audioMode.name).append('|').append(ls.activeProfile.name).append('|')
            append(ls.autoSwitchProfiles).append('|').append(ls.scales.globalScalePct).append('|')
            append(ls.use24HourClock).append('|').append(ls.showDateInClock).append('|')
            append(ls.dockShowLabelsOnHover).append('|').append(ls.dropFolderUri).append('|')
            append(rt.userAudioGranted).append('|').append(rt.audioFailSafeTriggered).append('|')
            append(rt.isProjecting).append('|').append(rt.accessibilityActive).append('|')
            append(rt.touchEditMode).append('|')
            append(rt.entropicLinuxInstalled).append('|').append(rt.entropicDistroSignature).append('|')
            append(store.canUndo()).append('|').append(selectedSectionId).append('|')
            append(chromeVisibilityExpanded).append('|').append(fineTuneSections.joinToString(","))
        }
    }

    private fun isLandscapeTwoPane(): Boolean {
        val dm = context.resources.displayMetrics
        val wDp = ((if (width > 0) width else dm.widthPixels) / dm.density).toInt()
        return wDp >= 600
    }

    private fun applySafeWindowGeometry() {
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

        val twoPane = isLandscapeTwoPane()
        val maxW = max(280, safeFrame.width())
        val maxH = max(220, safeFrame.height())

        val targetW = if (twoPane) {
            min(context.sdp(720, sf), (availW * 0.64f).toInt()).coerceIn(min(500, maxW), maxW)
        } else {
            min(context.dp(420), maxW)
        }
        val targetH = maxH

        val lp = (windowShell.layoutParams as? LayoutParams)
            ?: LayoutParams(targetW, targetH, Gravity.TOP or Gravity.START)
        lp.width = targetW
        lp.height = targetH
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = if (ls.dockPosition == DockPosition.RIGHT) {
            safeFrame.left
        } else {
            (safeFrame.right - targetW).coerceAtLeast(safeFrame.left)
        }
        lp.topMargin = safeFrame.top
        windowShell.layoutParams = lp
    }

    private fun updateScrimForDrag(dragging: Boolean) {
        scrimBackdrop.setBackgroundColor(Color.argb(if (dragging) 16 else 64, 0, 0, 0))
    }

    private fun rebuildInspector(preserveScroll: Boolean) {
        val prevScrollY = if (preserveScroll) (detailScrollRef?.scrollY ?: 0) else 0
        val theme = store.theme
        val ls = store.layout
        val sf = ls.scales.scaleFactor

        applySafeWindowGeometry()
        windowShell.background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.surfaceBg), 246))
            cornerRadius = context.sdpF(14f, sf)
            setStroke(1, withAlpha(safeColor(theme.border), 175))
        }

        renderCompactHeader(theme, ls, sf)
        renderContentArea(theme, ls, sf)

        lastStructuralSignature = computeStructuralSignature()
        if (preserveScroll) {
            detailScrollRef?.post { detailScrollRef?.scrollTo(0, prevScrollY) }
        }
    }

    // ========================================================================
    // COMPACT STICKY 38dp HEADER (TITLE + PROFILE + SEARCH + UNDO + CLOSE)
    // ========================================================================

    private fun renderCompactHeader(theme: ThemeState, ls: LayoutState, sf: Float) {
        stickyHeader.removeAllViews()
        val accent = safeColor(theme.accent)
        val fg = safeColor(theme.textPrimary)
        val muted = safeColor(theme.textMuted)
        stickyHeader.setPadding(context.sdp(14, sf), context.sdp(6, sf), context.sdp(10, sf), context.sdp(6, sf))
        stickyHeader.minimumHeight = context.sdp(38, sf)
        stickyHeader.setBackgroundColor(withAlpha(safeColor(theme.canvasBg), 100))

        stickyHeader.addView(TextView(context).apply {
            text = "Settings"
            textSize = context.ssp(13.5f, sf)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(fg)
        })

        val profTag = if (ls.activeProfile == ScaleProfileMode.TV) "TV" else "Phone"
        stickyHeader.addView(TextView(context).apply {
            text = "$profTag · ${ls.grid.rows}×${ls.grid.cols} · ${ls.scales.globalScalePct}%"
            textSize = context.ssp(10f, sf)
            setTextColor(withAlpha(muted, 210))
            setPadding(context.sdp(7, sf), context.sdp(2, sf), context.sdp(7, sf), context.sdp(2, sf))
            background = GradientDrawable().apply {
                setColor(withAlpha(safeColor(theme.surfaceBg), 170))
                cornerRadius = context.sdpF(6f, sf)
                setStroke(1, withAlpha(safeColor(theme.border), 120))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.sdp(8, sf) }
        })

        // Live inline SettingsRegistry search bar
        val searchBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.sdp(8, sf), context.sdp(4, sf), context.sdp(6, sf), context.sdp(4, sf))
            background = GradientDrawable().apply {
                setColor(blendColors(safeColor(theme.surfaceBg), Color.WHITE, if (isLightColor(safeColor(theme.surfaceBg))) 0.12f else 0.05f))
                cornerRadius = context.sdpF(8f, sf)
                setStroke(1, withAlpha(if (searchQuery.isNotBlank()) accent else safeColor(theme.border), 160))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.sdp(10, sf)
                marginEnd = context.sdp(8, sf)
            }
        }
        val searchIconSz = context.sdp(13, sf)
        searchBox.addView(object : View(context) {
            private val d = GlyphDrawable(TrayGlyph.SEARCH, muted, accent)
            override fun onDraw(canvas: Canvas) { d.bounds = Rect(0, 0, width, height); d.draw(canvas) }
        }, LinearLayout.LayoutParams(searchIconSz, searchIconSz).apply { marginEnd = context.sdp(6, sf) })

        val searchEt = EditText(context).apply {
            hint = "Search settings…"
            setText(searchQuery)
            setSelection(searchQuery.length)
            textSize = context.ssp(11.5f, sf)
            setSingleLine(true)
            background = null
            setPadding(0, 0, 0, 0)
            setTextColor(fg)
            setHintTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearBtn = TextView(context).apply {
            text = "×"
            textSize = context.ssp(13f, sf)
            setTextColor(muted)
            setPadding(context.sdp(4, sf), 0, context.sdp(2, sf), 0)
            visibility = if (searchQuery.isNotBlank()) VISIBLE else GONE
            setOnClickListener { searchEt.setText("") }
        }
        searchEt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString() ?: ""
                clearBtn.visibility = if (searchQuery.isNotBlank()) VISIBLE else GONE
                renderRightDetailPane(store.theme, store.layout, store.layout.scales.scaleFactor)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        searchInputRef = searchEt
        searchBox.addView(searchEt)
        searchBox.addView(clearBtn)
        stickyHeader.addView(searchBox)

        val undoBtn = GlyphButtonView(
            context, theme,
            GlyphDrawable(
                TrayGlyph.UNDO,
                if (store.canUndo()) fg else withAlpha(muted, 90),
                accent
            ),
            iconSizeDp = 14, padDp = 5
        ).apply {
            isEnabled = store.canUndo()
            contentDescription = "Undo"
            setOnClickListener {
                store.undo()
                lastStructuralSignature = ""
                rebuildInspector(preserveScroll = true)
            }
        }
        stickyHeader.addView(undoBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = context.sdp(4, sf) })

        val closeBtn = GlyphButtonView(
            context, theme,
            GlyphDrawable(TrayGlyph.CLOSE, fg, accent),
            iconSizeDp = 14, padDp = 5
        ).apply {
            contentDescription = "Close Settings"
            setOnClickListener { close() }
        }
        stickyHeader.addView(closeBtn)
    }

    // ========================================================================
    // 2-PANE LANDSCAPE BODY OR NARROW COLLAPSIBLE FALLBACK
    // ========================================================================

    private fun buildSectionList(): List<Pair<String, String>> = buildList {
        add("workspace" to "Workspace")
        add("grid" to "Grid & Tiles")
        add("dock" to "Dock & Bar")
        add("search" to "Search & Drawer")
        add("appearance" to "Appearance")
        add("display" to "Display & Audio")
        if (store.runtime.entropicLinuxInstalled) {
            add("linux" to "Linux")
        }
        add("system" to "System")
    }

    private fun renderContentArea(theme: ThemeState, ls: LayoutState, sf: Float) {
        contentHost.removeAllViews()
        val sections = buildSectionList()
        if (sections.none { it.first == selectedSectionId }) selectedSectionId = "workspace"

        if (isLandscapeTwoPane()) {
            contentHost.orientation = LinearLayout.HORIZONTAL
            // Top hairline below header handled by divider in wrapper
            val railW = context.sdp(144, sf)
            val railScroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(railW, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            val rail = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.sdp(8, sf), context.sdp(10, sf), context.sdp(6, sf), context.sdp(12, sf))
            }
            railContainerRef = rail
            sections.forEach { (id, title) ->
                val selected = selectedSectionId == id && searchQuery.isBlank()
                rail.addView(makeRailItem(title, selected, theme, sf) {
                    selectedSectionId = id
                    if (searchQuery.isNotBlank()) searchInputRef?.setText("")
                    rebuildInspector(preserveScroll = false)
                })
            }
            railScroll.addView(rail)
            contentHost.addView(railScroll)

            // Hairline vertical divider
            contentHost.addView(View(context).apply {
                setBackgroundColor(withAlpha(safeColor(theme.border), 120))
                layoutParams = LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT)
            })

            val detailScroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            val detailContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.sdp(16, sf), context.sdp(12, sf), context.sdp(16, sf), context.sdp(20, sf))
            }
            detailScrollRef = detailScroll
            detailContainerRef = detailContainer
            detailScroll.addView(detailContainer)
            contentHost.addView(detailScroll)

            renderRightDetailPane(theme, ls, sf)
        } else {
            // Narrow / Portrait fallback: single scrollable column with ALL sections collapsible
            contentHost.orientation = LinearLayout.VERTICAL
            val scroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = true
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.sdp(12, sf), context.sdp(10, sf), context.sdp(12, sf), context.sdp(20, sf))
            }
            detailScrollRef = scroll
            detailContainerRef = col
            scroll.addView(col)
            contentHost.addView(scroll)
            renderRightDetailPane(theme, ls, sf)
        }
    }

    private fun renderRightDetailPane(theme: ThemeState, ls: LayoutState, sf: Float) {
        val container = detailContainerRef ?: return
        container.removeAllViews()

        if (searchQuery.isNotBlank()) {
            renderLiveSearchResults(container, theme, sf)
            return
        }

        if (isLandscapeTwoPane()) {
            when (selectedSectionId) {
                "workspace" -> renderWorkspaceSection(container, theme, ls, sf)
                "grid" -> renderGridSection(container, theme, ls, sf)
                "dock" -> renderDockAndBarSection(container, theme, ls, sf)
                "search" -> renderSearchAndDrawerSection(container, theme, ls, sf)
                "appearance" -> renderAppearanceSection(container, theme, ls, sf)
                "display" -> renderDisplayAndAudioSection(container, theme, ls, sf)
                "linux" -> renderLinuxSection(container, theme, sf)
                "system" -> renderSystemSection(container, theme, ls, sf)
                else -> renderWorkspaceSection(container, theme, ls, sf)
            }
        } else {
            buildSectionList().forEach { (id, title) ->
                val isOpen = narrowExpandedSections.contains(id)
                val header = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.sdp(10, sf), context.sdp(9, sf), context.sdp(10, sf), context.sdp(9, sf))
                    background = GradientDrawable().apply {
                        setColor(withAlpha(safeColor(theme.canvasBg), if (isOpen) 130 else 80))
                        cornerRadius = context.sdpF(9f, sf)
                        setStroke(1, withAlpha(if (isOpen) safeColor(theme.accent) else safeColor(theme.border), 130))
                    }
                    setOnClickListener {
                        if (narrowExpandedSections.contains(id)) narrowExpandedSections.remove(id)
                        else narrowExpandedSections.add(id)
                        rebuildInspector(preserveScroll = true)
                    }
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = context.sdp(if (isOpen) 4 else 8, sf)
                    }
                }
                header.addView(TextView(context).apply {
                    text = if (isOpen) "▾  $title" else "▸  $title"
                    textSize = context.ssp(12.5f, sf)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(if (isOpen) safeColor(theme.textPrimary) else safeColor(theme.textMuted))
                })
                container.addView(header)
                if (isOpen) {
                    val body = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(context.sdp(6, sf), context.sdp(4, sf), context.sdp(6, sf), context.sdp(12, sf))
                    }
                    when (id) {
                        "workspace" -> renderWorkspaceSection(body, theme, ls, sf)
                        "grid" -> renderGridSection(body, theme, ls, sf)
                        "dock" -> renderDockAndBarSection(body, theme, ls, sf)
                        "search" -> renderSearchAndDrawerSection(body, theme, ls, sf)
                        "appearance" -> renderAppearanceSection(body, theme, ls, sf)
                        "display" -> renderDisplayAndAudioSection(body, theme, ls, sf)
                        "linux" -> renderLinuxSection(body, theme, sf)
                        "system" -> renderSystemSection(body, theme, ls, sf)
                    }
                    container.addView(body)
                }
            }
        }
    }

    private fun renderLiveSearchResults(container: LinearLayout, theme: ThemeState, sf: Float) {
        val accent = safeColor(theme.accent)
        val muted = safeColor(theme.textMuted)
        val hits = SettingsRegistry.search(searchQuery, store.runtime.entropicLinuxInstalled)
        val callbacks = SettingsCallbacks(
            openSection = { secId ->
                selectedSectionId = secId
                searchInputRef?.setText("")
                rebuildInspector(preserveScroll = false)
            },
            openThemeStudio = { close(); onOpenThemeStudio() },
            openAudioWizard = { onOpenAudioWizard() },
            pickCanvasImage = { onPickCanvasLocalImage() },
            pickSearchIcon = { onPickSearchIcon() },
            pickDropFolder = { onPickDropFolder() }
        )

        container.addView(makeSubLabel("Search Results (${hits.size})", theme, sf))
        if (hits.isEmpty()) {
            container.addView(TextView(context).apply {
                text = "No settings match \"$searchQuery\""
                textSize = context.ssp(12f, sf)
                setTextColor(muted)
                setPadding(0, context.sdp(18, sf), 0, context.sdp(18, sf))
            })
            return
        }

        hits.forEach { reg ->
            val summary = reg.stateSummary(store, store.runtime)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.sdp(10, sf), context.sdp(8, sf), context.sdp(10, sf), context.sdp(8, sf))
                val idle = GradientDrawable().apply {
                    setColor(withAlpha(safeColor(theme.canvasBg), 95))
                    cornerRadius = context.sdpF(8f, sf)
                }
                val hover = GradientDrawable().apply {
                    setColor(withAlpha(accent, 30))
                    cornerRadius = context.sdpF(8f, sf)
                    setStroke(1, withAlpha(accent, 140))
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
                    val action = reg.directAction
                    if (action != null) {
                        action(context, store, hardware, callbacks)
                        renderRightDetailPane(store.theme, store.layout, store.layout.scales.scaleFactor)
                    } else {
                        callbacks.openSection(reg.sectionId)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.sdp(4, sf) }
            }
            val leftCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            leftCol.addView(TextView(context).apply {
                text = reg.title
                textSize = context.ssp(12f, sf)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(safeColor(theme.textPrimary))
            })
            leftCol.addView(TextView(context).apply {
                text = reg.sectionTitle
                textSize = context.ssp(10f, sf)
                setTextColor(muted)
            })
            row.addView(leftCol)
            row.addView(TextView(context).apply {
                text = if (reg.isToggle) "$summary  ⇄" else "$summary  →"
                textSize = context.ssp(10.5f, sf)
                setTextColor(accent)
            })
            container.addView(row)
        }
    }

    // ========================================================================
    // INSPECTOR SECTIONS
    // ========================================================================

    private fun renderWorkspaceSection(body: LinearLayout, theme: ThemeState, ls: LayoutState, sf: Float) {
        body.addView(makeSectionTitle("Workspace", theme, sf))

        body.addView(makeScaleSlider(
            "Global UI Scale", 65, 115, ls.scales.globalScalePct, "%",
            HighlightTarget.WORKSPACE_FRAME, theme
        ) { v ->
            store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(globalScalePct = v) } }
        })

        // Collapsible Chrome Visibility (deduplicated single home for master switches)
        val visHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(context.sdp(4, sf), context.sdp(10, sf), context.sdp(4, sf), context.sdp(6, sf))
            setOnClickListener {
                chromeVisibilityExpanded = !chromeVisibilityExpanded
                rebuildInspector(preserveScroll = true)
            }
        }
        visHeader.addView(TextView(context).apply {
            text = if (chromeVisibilityExpanded) "▾  Chrome Visibility" else "▸  Chrome Visibility"
            textSize = context.ssp(11.5f, sf)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.accent))
        })
        body.addView(visHeader)

        if (chromeVisibilityExpanded) {
            body.addView(EntropicSwitch(context, theme, "Status Tray", ls.trayEnabled) { checked ->
                store.updateLayout { it.copy(trayEnabled = checked) }
            })
            body.addView(EntropicSwitch(context, theme, "Floating Dock", ls.dockEnabled) { checked ->
                store.updateLayout { it.copy(dockEnabled = checked) }
            })
            body.addView(EntropicSwitch(context, theme, "Corner App Drawer", ls.appDrawerEnabled) { checked ->
                store.updateLayout { it.copy(appDrawerEnabled = checked) }
            })
            body.addView(EntropicSwitch(context, theme, "Search Capsule", ls.searchPlacement != SearchPlacement.HIDDEN) { checked ->
                store.updateLayout {
                    val next = if (checked) SearchPlacement.FLOATING else SearchPlacement.HIDDEN
                    it.copy(searchPlacement = next, searchEnabled = checked)
                }
            })
        }

        body.addView(makeSubLabel("1-CLICK DESKTOP PRESETS", theme, sf))
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.sdp(6, sf)
            }
        }
        listOf("Workstation" to "workstation", "TV Cast" to "tv_cast", "Left Rail" to "left_rail").forEachIndexed { idx, (label, id) ->
            row1.addView(makeChipBtn(context, theme, label, accent = false) {
                store.applyWorkspacePreset(id)
                Toast.makeText(context, "Applied $label layout", Toast.LENGTH_SHORT).show()
            }.apply {
                gravity = Gravity.CENTER
                textSize = context.ssp(11f, sf)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.sdp(6, sf)
                }
            })
        }
        body.addView(row1)

        val row2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Dense 3×6" to "dense", "Clean Canvas" to "clean").forEachIndexed { idx, (label, id) ->
            row2.addView(makeChipBtn(context, theme, label, accent = false) {
                store.applyWorkspacePreset(id)
                Toast.makeText(context, "Applied $label layout", Toast.LENGTH_SHORT).show()
            }.apply {
                gravity = Gravity.CENTER
                textSize = context.ssp(11f, sf)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.sdp(6, sf)
                }
            })
        }
        body.addView(row2)
    }

    private fun renderGridSection(body: LinearLayout, theme: ThemeState, ls: LayoutState, sf: Float) {
        val scales = ls.scales
        val grid = ls.grid
        body.addView(makeSectionTitle("Grid & Tiles", theme, sf))

        body.addView(EntropicSwitch(context, theme, "Edit Layout Mode (show tile badges)", store.runtime.touchEditMode) { checked ->
            store.updateRuntime { it.copy(touchEditMode = checked) }
        })

        body.addView(makeSubLabel("DIMENSIONS (1×1 → 4×8)", theme, sf))
        val presetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.sdp(6, sf)
            }
        }
        listOf("1×2" to (1 to 2), "2×2" to (2 to 2), "2×3" to (2 to 3), "2×4" to (2 to 4), "3×6" to (3 to 6)).forEachIndexed { idx, (label, rc) ->
            val selected = grid.rows == rc.first && grid.cols == rc.second
            presetRow.addView(makeChipBtn(context, theme, label, accent = selected) {
                store.updateLayout { st -> st.copy(grid = st.grid.copy(rows = rc.first, cols = rc.second)) }
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.sdp(4, sf)
                }
            })
        }
        body.addView(presetRow)

        body.addView(makeScaleSlider("Grid Rows", 1, 4, grid.rows, "", HighlightTarget.WORKSPACE_FRAME, theme) { v ->
            store.updateLayout(recordUndo = false) { st -> st.copy(grid = st.grid.copy(rows = v)) }
        })
        body.addView(makeScaleSlider("Grid Columns", 1, 8, grid.cols, "", HighlightTarget.WORKSPACE_FRAME, theme) { v ->
            store.updateLayout(recordUndo = false) { st -> st.copy(grid = st.grid.copy(cols = v)) }
        })
        body.addView(makeScaleSlider("Tile Spacing", 0, 44, scales.heroPaddingDp, "dp", HighlightTarget.WORKSPACE_FRAME, theme) { v ->
            store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(heroPaddingDp = v) } }
        })
        body.addView(makeScaleSlider("Hero Icon Size", 24, 120, scales.heroIconDp, "dp", HighlightTarget.HERO_TILES, theme) { v ->
            store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(heroIconDp = v) } }
        })

        addFineTuneBlock("grid", theme, body, sf) { sub ->
            sub.addView(makeScaleSlider("Hero Title Size", 11, 36, scales.heroTextSp, "sp", HighlightTarget.HERO_TILES, theme) { v ->
                store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(heroTextSp = v) } }
            })
            sub.addView(makeScaleSlider("Inner Content Inset", 2, 32, scales.tileInsetDp, "dp", HighlightTarget.HERO_TILES, theme) { v ->
                store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(tileInsetDp = v) } }
            })
            sub.addView(makeScaleSlider("Sub-tile Icon Size", 16, 72, scales.quadrantIconDp, "dp", HighlightTarget.QUADRANT_TILES, theme) { v ->
                store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(quadrantIconDp = v) } }
            })
            sub.addView(makeScaleSlider("TV Safe Margin", 0, 48, scales.tvSafeMarginDp, "dp", HighlightTarget.WORKSPACE_FRAME, theme) { v ->
                store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(tvSafeMarginDp = v) } }
            })
        }
    }

    private fun renderDockAndBarSection(body: LinearLayout, theme: ThemeState, ls: LayoutState, sf: Float) {
        val scales = ls.scales
        body.addView(makeSectionTitle("Dock & Bar", theme, sf))

        body.addView(makeSubLabel("DOCK POSITION", theme, sf))
        body.addView(makeChoiceRow(
            theme,
            listOf(
                "Bottom" to (ls.dockPosition == DockPosition.BOTTOM),
                "Left" to (ls.dockPosition == DockPosition.LEFT),
                "Right" to (ls.dockPosition == DockPosition.RIGHT)
            )
        ) { idx ->
            val pos = when (idx) { 1 -> DockPosition.LEFT; 2 -> DockPosition.RIGHT; else -> DockPosition.BOTTOM }
            store.updateLayout { it.copy(dockPosition = pos) }
        })

        body.addView(makeScaleSlider("Dock Icon Size", 24, 72, scales.dockIconDp, "dp", HighlightTarget.DOCK, theme) { v ->
            store.updateLayout(recordUndo = false) { st ->
                st.copy(dockSizeCustomized = true).withScales { it.copy(dockIconDp = v) }
            }
        })
        body.addView(EntropicSwitch(context, theme, "Show Hover Labels", ls.dockShowLabelsOnHover) { checked ->
            store.updateLayout { it.copy(dockShowLabelsOnHover = checked) }
        })

        body.addView(makeSubLabel("TOP BAR CLOCK", theme, sf))
        body.addView(EntropicSwitch(context, theme, "24-Hour Clock", ls.use24HourClock) { checked ->
            store.updateLayout { it.copy(use24HourClock = checked) }
        })
        body.addView(EntropicSwitch(context, theme, "Show Date in Clock", ls.showDateInClock) { checked ->
            store.updateLayout { it.copy(showDateInClock = checked) }
        })

        addFineTuneBlock("dock", theme, body, sf) { sub ->
            sub.addView(makeScaleSlider("Dock Inner Padding", 4, 20, scales.dockPaddingDp, "dp", HighlightTarget.DOCK, theme) { v ->
                store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(dockPaddingDp = v) } }
            })
            sub.addView(makeScaleSlider("Dock Edge Offset", 0, 28, scales.dockEdgeOffsetDp, "dp", HighlightTarget.DOCK, theme) { v ->
                store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(dockEdgeOffsetDp = v) } }
            })
            sub.addView(makeScaleSlider("Dock Hover Zoom", 100, 140, scales.dockHoverScalePct, "%", HighlightTarget.DOCK, theme) { v ->
                store.updateLayout(recordUndo = false) { st -> st.withScales { it.copy(dockHoverScalePct = v) } }
            })
            sub.addView(makeSubLabel("STATUS TRAY ITEMS", theme, sf))
            ls.trayItems.forEach { item ->
                val sw = EntropicSwitch(context, theme, item.id.displayName, item.enabled) { checked ->
                    store.toggleTrayItem(item.id, checked)
                }
                sub.addView(sw)
            }
        }
    }

    private fun renderSearchAndDrawerSection(body: LinearLayout, theme: ThemeState, ls: LayoutState, sf: Float) {
        val cfg = ls.search
        body.addView(makeSectionTitle("Search & Drawer", theme, sf))

        body.addView(makeSubLabel("SEARCH PLACEMENT", theme, sf))
        body.addView(makeChoiceRow(
            theme,
            listOf(
                "Floating" to (ls.searchPlacement == SearchPlacement.FLOATING),
                "Top Bar" to (ls.searchPlacement == SearchPlacement.TOP_BAR),
                "Hidden" to (ls.searchPlacement == SearchPlacement.HIDDEN)
            )
        ) { idx ->
            val p = when (idx) { 1 -> SearchPlacement.TOP_BAR; 2 -> SearchPlacement.HIDDEN; else -> SearchPlacement.FLOATING }
            store.updateLayout { it.copy(searchPlacement = p, searchEnabled = p != SearchPlacement.HIDDEN) }
        })

        body.addView(makeSubLabel("APP DRAWER MODE", theme, sf))
        body.addView(makeChoiceRow(
            theme,
            listOf(
                "Index (2-Pane)" to (ls.appDrawerStyle == AppDrawerStyle.INDEX),
                "Grid (Bare Icons)" to (ls.appDrawerStyle == AppDrawerStyle.GRID)
            )
        ) { idx ->
            val st = if (idx == 0) AppDrawerStyle.INDEX else AppDrawerStyle.GRID
            store.updateLayout(recordUndo = false) { it.copy(appDrawerStyle = st) }
        })

        body.addView(makeScaleSlider("Capsule Width", 160, 480, cfg.widthDp, "dp", HighlightTarget.SEARCH_CAPSULE, theme) { v ->
            store.updateLayout(recordUndo = false) { st -> st.copy(search = st.search.copy(widthDp = v)) }
        })

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.sdp(4, sf)
            }
        }
        actionRow.addView(makeChipBtn(context, theme, "Custom Icon", accent = false) { onPickSearchIcon() }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        actionRow.addView(makeChipBtn(context, theme, "Center Search", accent = false) {
            store.updateLayout { st -> st.copy(search = st.search.copy(pinnedAboveDockLeft = false, xFrac = 0.50f, yFrac = 0.84f)) }
            Toast.makeText(context, "Search capsule centered", Toast.LENGTH_SHORT).show()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.sdp(6, sf)
            }
        })
        body.addView(actionRow)
    }

    private fun renderAppearanceSection(body: LinearLayout, theme: ThemeState, ls: LayoutState, sf: Float) {
        body.addView(makeSectionTitle("Appearance", theme, sf))
        body.addView(makeChipBtn(context, theme, "Open Theme Studio", accent = true) {
            close()
            onOpenThemeStudio()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.sdp(8, sf)
            }
        })
        val bgRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.sdp(8, sf)
            }
        }
        bgRow.addView(makeChipBtn(context, theme, "Browse Wallpaper", accent = false) { onPickCanvasLocalImage() }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (theme.canvasImageFile.isNotBlank()) {
            bgRow.addView(makeChipBtn(context, theme, "Clear", accent = false) {
                store.updateTheme { it.copy(canvasImageFile = "") }
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = context.sdp(6, sf)
                }
            })
        }
        body.addView(bgRow)
        body.addView(makeScaleSlider("Wallpaper Dim", 0, 220, theme.canvasDimAlpha, "", HighlightTarget.WORKSPACE_FRAME, theme) { v ->
            store.updateTheme(recordUndo = false) { it.copy(canvasDimAlpha = v) }
        })
    }

    private fun renderDisplayAndAudioSection(body: LinearLayout, theme: ThemeState, ls: LayoutState, sf: Float) {
        body.addView(makeSectionTitle("Display & Audio", theme, sf))
        body.addView(makeSubLabel("ACTIVE SCALE PROFILE", theme, sf))
        body.addView(makeChoiceRow(
            theme,
            listOf(
                "Phone (80%)" to (ls.activeProfile == ScaleProfileMode.PHONE),
                "TV Cast (88%)" to (ls.activeProfile == ScaleProfileMode.TV)
            )
        ) { idx ->
            val p = if (idx == 0) ScaleProfileMode.PHONE else ScaleProfileMode.TV
            store.updateLayout { it.copy(activeProfile = p) }
        })
        body.addView(EntropicSwitch(context, theme, "Auto-Switch on Cast/HDMI", ls.autoSwitchProfiles) { checked ->
            store.updateLayout { it.copy(autoSwitchProfiles = checked) }
        })
        body.addView(makeChipBtn(context, theme, "Audio Routing Setup Wizard", accent = true) {
            onOpenAudioWizard()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.sdp(8, sf)
            }
        })
    }

    private fun renderLinuxSection(body: LinearLayout, theme: ThemeState, sf: Float) {
        val rt = store.runtime
        if (!rt.entropicLinuxInstalled) return
        body.addView(makeSectionTitle("EntropicLinux", theme, sf))
        val status = if (rt.runningDistroCount > 0) {
            "${rt.runningDistroCount} Live · ${rt.entropicDistros.count { it.isDeployed }} deployed"
        } else {
            "${rt.entropicDistros.count { it.isDeployed }} deployed"
        }
        body.addView(TextView(context).apply {
            text = "Bridge ${rt.entropicLinuxVersion.ifBlank { "v1.0.0" }}  ·  $status"
            textSize = context.ssp(11.5f, sf)
            setTextColor(safeColor(theme.textMuted))
            setPadding(0, 0, 0, context.sdp(8, sf))
        })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(makeChipBtn(context, theme, "Sync Systems", accent = false) {
            hardware.refreshCatalogAndLinuxAsync()
            Toast.makeText(context, "Syncing EntropicLinux…", Toast.LENGTH_SHORT).show()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(makeChipBtn(context, theme, "Open Console", accent = true) {
            close()
            EntropicLinuxBridge.openConsole(context)
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.sdp(6, sf)
            }
        })
        body.addView(row)
    }

    private fun renderSystemSection(body: LinearLayout, theme: ThemeState, ls: LayoutState, sf: Float) {
        body.addView(makeSectionTitle("System", theme, sf))
        val linked = ls.dropFolderUri.isNotBlank()
        body.addView(makeChipBtn(context, theme, if (linked) "Change Drop Folder" else "Link Drop Folder", accent = false) {
            onPickDropFolder()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.sdp(6, sf)
            }
        })
        body.addView(makeChipBtn(context, theme, "Reload Apps & Sync", accent = false) {
            hardware.refreshCatalogAndLinuxAsync()
            Toast.makeText(context, "Reloading catalog…", Toast.LENGTH_SHORT).show()
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.sdp(6, sf)
            }
        })
        val jsonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.sdp(6, sf)
            }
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
                marginStart = context.sdp(6, sf)
            }
        })
        body.addView(jsonRow)
        body.addView(makeChipBtn(context, theme, "Clear Cache (${AssetRepository.cacheSizeLabel(context)})", accent = false) {
            DesktopDialogs.showConfirmModal(
                context = context, theme = store.theme, title = "Clear Asset Cache",
                message = "Remove cached Iconify SVGs and Wallhaven backdrops from disk?",
                confirmLabel = "Clear", destructive = true
            ) {
                AssetRepository.clearAllCaches(context)
                Toast.makeText(context, "Asset cache cleared", Toast.LENGTH_SHORT).show()
                rebuildInspector(preserveScroll = true)
            }
        }.apply { gravity = Gravity.CENTER })
    }

    // ========================================================================
    // UI HELPERS
    // ========================================================================

    private fun makeRailItem(label: String, selected: Boolean, theme: ThemeState, sf: Float, onClick: () -> Unit): TextView {
        val accent = safeColor(theme.accent)
        return TextView(context).apply {
            text = label
            textSize = context.ssp(11.5f, sf)
            typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (selected) accent else safeColor(theme.textPrimary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.sdp(10, sf), context.sdp(7, sf), context.sdp(8, sf), context.sdp(7, sf))
            val idle = GradientDrawable().apply {
                setColor(if (selected) withAlpha(accent, 28) else Color.TRANSPARENT)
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
            setOnClickListener { onClick() }
        }
    }

    private fun makeSectionTitle(title: String, theme: ThemeState, sf: Float): TextView = TextView(context).apply {
        text = title
        textSize = context.ssp(14f, sf)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(safeColor(theme.textPrimary))
        setPadding(0, 0, 0, context.sdp(8, sf))
    }

    private fun addFineTuneBlock(sectionId: String, theme: ThemeState, parent: LinearLayout, sf: Float, populate: (LinearLayout) -> Unit) {
        val open = fineTuneSections.contains(sectionId)
        val toggleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.sdp(2, sf), context.sdp(10, sf), context.sdp(2, sf), context.sdp(6, sf))
            setOnClickListener {
                if (fineTuneSections.contains(sectionId)) fineTuneSections.remove(sectionId)
                else fineTuneSections.add(sectionId)
                rebuildInspector(preserveScroll = true)
            }
        }
        toggleRow.addView(TextView(context).apply {
            text = if (open) "▾  Fine-Tune" else "▸  Fine-Tune"
            textSize = context.ssp(11f, sf)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.accent))
        })
        parent.addView(toggleRow)
        if (open) {
            val sub = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.sdp(4, sf), context.sdp(2, sf), context.sdp(4, sf), 0)
            }
            populate(sub)
            parent.addView(sub)
        }
    }

    private fun makeSubLabel(textStr: String, theme: ThemeState, sf: Float): TextView = TextView(context).apply {
        text = textStr.uppercase(Locale.getDefault())
        textSize = context.ssp(9.5f, sf)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(safeColor(theme.textMuted))
        setPadding(context.sdp(2, sf), context.sdp(10, sf), 0, context.sdp(5, sf))
    }

    private fun makeChoiceRow(theme: ThemeState, items: List<Pair<String, Boolean>>, onPick: (Int) -> Unit): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(6) }
            items.forEachIndexed { idx, (label, selected) ->
                addView(makeChipBtn(context, theme, label, accent = selected) { onPick(idx) }.apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx > 0) marginStart = context.dp(5)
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
    ): EntropicSlider = EntropicSlider(
        context = context, theme = theme, label = label, minVal = min, maxVal = max,
        initialVal = current, unit = unit,
        onHoverState = { active, badge ->
            if (active) store.setHighlight(target, badge) else store.clearHighlight()
        },
        onGestureStart = {
            isSliderDragging = true
            store.pushUndoSnapshot()
            updateScrimForDrag(true)
        },
        onValueChanged = { v -> onChanged(v) },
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
