package com.entropic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

/**
 * Modular workspace tile supporting:
 * - Full-bleed backdrops (Wallhaven / local files / directional gradients / Metro solids / transparent)
 * - Decoupled inner content inset (`scales.tileInsetDp`) vs outer inter-grid padding
 * - Density-aware scaling for 4x8 outer grids and 4x4 nested subgrids
 * - Flat DATUM 1dp hairline border & active signal focus tick overlay
 */
class TileCardView(
    context: Context,
    private val isSubCell: Boolean,
    private val slotIndex: Int,
    private val slotBadge: String,
    private val spec: TileSpec,
    private val theme: ThemeState,
    private val scales: ScaleConfig,
    private val touchEditMode: Boolean,
    private val densityScale: Float = 1.0f,
    private val onLaunchOrAssign: () -> Unit,
    private val onContextMenu: (Float, Float) -> Unit
) : FrameLayout(context) {

    private var hovered = false
    private val isTransparent = spec.backdropType == BackdropType.TRANSPARENT
    private val isUnassigned = spec.packageName.isBlank() && spec.iconKey.isBlank()
    private val baseRadiusDp = (if (isSubCell) theme.quadrantCornerDp else theme.heroCornerDp).toFloat()
    private val radiusPx = context.dpF(DatumDrawables.clampRadiusDp(baseRadiusDp * densityScale.coerceIn(0.35f, 1.0f)))
    private val borderOverlay = View(context)

    init {
        isFocusable = true
        isClickable = true
        isLongClickable = false
        elevation = 0f

        val hasImage = !isTransparent && spec.backdropType == BackdropType.IMAGE_FILE && spec.bgImageFile.isNotBlank()

        if (!isTransparent) {
            background = if (isUnassigned && !hasImage) {
                DatumDrawables.dashedEmptySlot(
                    context = context,
                    groundColor = DatumTokens.groundColor(theme),
                    ruleColor = DatumTokens.ruleColor(theme),
                    radiusDp = DatumTokens.RADIUS_WELL_DP
                )
            } else {
                buildBackdropDrawable()
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        // Layer 0: Full-bleed image backdrop
        if (hasImage) {
            val bgImage = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            addView(
                bgImage,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            val cachedBmp = AssetRepository.getCachedBitmap(spec.bgImageFile)
            if (cachedBmp != null) {
                bgImage.setImageBitmap(cachedBmp)
            } else {
                var syncCall = true
                AssetRepository.loadBackdropBitmap(context, spec.bgImageFile, maxWidthPx = 1440) { bmp ->
                    if (bmp != null && (syncCall || isAttachedToWindow)) {
                        bgImage.setImageBitmap(bmp)
                    }
                }
                syncCall = false
            }

            // Layer 1: Flat matte contrast scrim (zero multi-stop sheen).
            // theme.scrimStrength is the user-facing "Backdrop Scrim" slider (0..230) and
            // now maps 1:1. A per-tile backdropDim is honored only when the persisted JSON
            // explicitly set it away from the schema default (115) — there is no UI setter
            // for it, and the old average-against-the-default squashed the slider into
            // [60, 172] with dead zones at both ends (0 never meant 0).
            val dimAlpha = if (spec.backdropDim != 115) {
                spec.backdropDim.coerceIn(0, 230)
            } else {
                theme.scrimStrength.coerceIn(0, 230)
            }
            val scrimView = View(context).apply {
                setBackgroundColor(withAlpha(DatumTokens.GROUND, dimAlpha))
            }
            addView(
                scrimView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        // Layer 2: Center Foreground Content (decoupled from outer grid padding)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val baseInset = (if (isSubCell) scales.tileInsetDp * 0.65f else scales.tileInsetDp.toFloat())
            val insetPx = context.dp((baseInset * densityScale.coerceIn(0.35f, 1.0f)).coerceAtLeast(3f).toInt())
            setPadding(insetPx, insetPx, insetPx, insetPx)
        }

        // Round-8 M-1: render-path binder. Same cold-start guard as the drawer's Recent
        // paths — getApp() with no snapshot falls through to synchronous PackageManager
        // work, and the first workspace render always runs inside the prewarm window
        // (prewarm is async; renderDirtyLayers is not). Tiles keep their persisted
        // spec.title and show the "?" glyph for one render, then the appCatalogVersion
        // bump re-renders with the real icon/label.
        val boundApp = if (spec.packageName.isNotBlank() && AppCatalog.hasSnapshot()) {
            AppCatalog.getApp(context, spec.packageName)
        } else null
        val hasBinding = spec.packageName.isNotBlank()
        val hasCustomVector = spec.iconKey.isNotBlank()

        val rawIconDp = (if (isSubCell) scales.quadrantIconDp else scales.heroIconDp).toFloat()
        val iconPx = context.dp((rawIconDp * densityScale.coerceIn(0.38f, 1.0f)).coerceAtLeast(18f).toInt())
        val rawTextSp = (if (isSubCell) scales.quadrantTextSp else scales.heroTextSp).toFloat()
        val textSizeSp = (rawTextSp * densityScale.coerceIn(0.55f, 1.0f)).coerceIn(9f, 44f)

        val primaryFg = when {
            isTransparent && theme.canvasImageFile.isNotBlank() -> DatumTokens.INK
            hasImage -> DatumTokens.INK
            else -> DatumTokens.inkColor(theme)
        }

        val mutedFg = when {
            isTransparent && theme.canvasImageFile.isNotBlank() -> DatumTokens.INK_SECONDARY
            hasImage -> DatumTokens.INK_SECONDARY
            else -> if (isUnassigned) DatumTokens.inkMutedColor(theme) else DatumTokens.inkSecondaryColor(theme)
        }

        if (hasBinding || hasCustomVector) {
            if (hasCustomVector) {
                val vectorTint = if (spec.iconTintHex.isNotBlank()) {
                    safeColor(spec.iconTintHex, primaryFg)
                } else {
                    primaryFg
                }
                val svgView = SvgCanvasView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
                }
                val cachedSvg = AssetRepository.getCachedSvg(context, spec.iconKey)
                if (cachedSvg != null) {
                    svgView.setSvg(cachedSvg, vectorTint)
                } else {
                    AssetRepository.loadIconSvg(context, spec.iconKey) { parsed ->
                        if (parsed != null && isAttachedToWindow) {
                            svgView.setSvg(parsed, vectorTint)
                        }
                    }
                }
                content.addView(svgView)
            } else if (boundApp?.icon != null) {
                val masked = VectorMaskHelper.createMaskedDrawable(
                    context = context,
                    cacheKey = boundApp.launchKey,
                    drawable = boundApp.icon,
                    sizePx = iconPx,
                    tintColor = primaryFg
                )
                val iconView = ImageView(context).apply {
                    setImageDrawable(masked)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
                }
                content.addView(iconView)
            } else {
                val missingView = TextView(context).apply {
                    text = "?"
                    textSize = if (isSubCell) 16f else 28f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(DatumTokens.cautionColor(theme))
                    layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
                }
                content.addView(missingView)
            }

            if (spec.showTitle && densityScale >= 0.42f) {
                val resolvedTitle = when {
                    spec.title.isNotBlank() -> spec.title
                    boundApp != null -> boundApp.label
                    hasBinding -> "Unbound"
                    else -> ""
                }
                if (resolvedTitle.isNotBlank()) {
                    val titleView = TextView(context).apply {
                        text = resolvedTitle
                        textSize = textSizeSp
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(primaryFg)
                        gravity = Gravity.CENTER
                        maxLines = if (isSubCell) 1 else 2
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = context.dp(if (densityScale < 0.65f) 3 else if (isSubCell) 6 else 12) }
                    }
                    content.addView(titleView)
                }
            }
        } else {
            if (densityScale >= 0.45f) {
                content.addView(TextView(context).apply {
                    text = "+ Assign"
                    textSize = if (isSubCell) 11f else 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(mutedFg)
                    gravity = Gravity.CENTER
                })
            }
        }

        addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // Layer 3: Subtle Keyboard Shortcut Index (1-9)
        if (slotBadge.isNotBlank() && densityScale >= 0.55f) {
            val badge = TextView(context).apply {
                text = slotBadge
                textSize = 10f
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                setTextColor(DatumTokens.inkSecondaryColor(theme))
                setPadding(context.dp(5), context.dp(1), context.dp(5), context.dp(1))
                background = DatumDrawables.flatPlate(
                    context = context,
                    bgColor = withAlpha(DatumTokens.groundColor(theme), 200),
                    strokeColor = DatumTokens.ruleColor(theme),
                    strokeDp = DatumTokens.RULE_STROKE_DP,
                    radiusDp = DatumTokens.RADIUS_WELL_DP
                )
            }
            val inset = context.dp(if (isSubCell) 5 else 10)
            addView(badge, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { setMargins(inset, inset, 0, 0) })
        }

        // Layer 3b: Live EntropicLinux 2dp left bar / status label or Edit mode indicator
        val linuxApp = boundApp?.takeIf { it.isEntropicDistro && densityScale >= 0.45f }
        if (touchEditMode) {
            val editChip = TextView(context).apply {
                text = "Edit"
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(DatumTokens.signalColor(theme))
                setPadding(context.dp(5), context.dp(1), context.dp(5), context.dp(1))
                background = DatumDrawables.flatPlate(
                    context = context,
                    bgColor = withAlpha(DatumTokens.groundColor(theme), 230),
                    strokeColor = DatumTokens.signalColor(theme),
                    strokeDp = DatumTokens.RULE_STROKE_DP,
                    radiusDp = DatumTokens.RADIUS_WELL_DP
                )
            }
            val inset = context.dp(if (isSubCell) 5 else 10)
            addView(editChip, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { setMargins(0, inset, inset, 0) })
        } else if (linuxApp != null) {
            val live = linuxApp.isRunning
            val badgeCol = if (live) DatumTokens.provenColor(theme) else DatumTokens.inkSecondaryColor(theme)
            if (live) {
                addView(View(context).apply {
                    setBackgroundColor(DatumTokens.provenColor(theme))
                }, FrameLayout.LayoutParams(context.dp(2).coerceAtLeast(2), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
            }
            val linuxChip = TextView(context).apply {
                text = if (live) "Live" else "Linux"
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(badgeCol)
                setPadding(context.dp(5), context.dp(1), context.dp(5), context.dp(1))
                background = DatumDrawables.flatPlate(
                    context = context,
                    bgColor = withAlpha(DatumTokens.groundColor(theme), 225),
                    strokeColor = if (live) badgeCol else DatumTokens.ruleColor(theme),
                    strokeDp = DatumTokens.RULE_STROKE_DP,
                    radiusDp = DatumTokens.RADIUS_WELL_DP
                )
            }
            val inset = context.dp(if (isSubCell) 5 else 10)
            addView(linuxChip, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { setMargins(0, inset, inset, 0) })
        }

        // Layer 4: Flat 1dp Hairline Border & Active Signal Focus Overlay
        borderOverlay.isClickable = false
        borderOverlay.isFocusable = false
        addView(borderOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        applyBorderState(false)

        val hoverScale = if (isSubCell) 1.02f else 1.012f
        setOnHoverListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> {
                    hovered = true
                    applyBorderState(true)
                    animate().scaleX(hoverScale).scaleY(hoverScale).setDuration(110L).start()
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    hovered = false
                    applyBorderState(isFocused)
                    animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                }
            }
            false
        }
        setOnFocusChangeListener { _, hasFocus -> applyBorderState(hovered || hasFocus) }
        setOnClickListener {
            if (touchEditMode) {
                val loc = IntArray(2)
                getLocationOnScreen(loc)
                onContextMenu(loc[0] + width / 2f, loc[1] + height / 2f)
            } else {
                onLaunchOrAssign()
            }
        }
        // Round-8 L-6: the tile is focusable (keyboard/DPAD reachable) but announced
        // nothing to TalkBack. Prefer the persisted title, then the live app label,
        // then an explicit slot description.
        // Round-9 L-1: during the cold-start prewarm window boundApp is null even for
        // BOUND tiles — announce a neutral loading label instead of wrongly calling
        // them "Unbound". Once the catalog is warm, a null boundApp on a keyed slot
        // really is unresolvable and keeps the explicit wording.
        contentDescription = when {
            spec.title.isNotBlank() -> spec.title
            boundApp != null -> boundApp.label
            spec.packageName.isNotBlank() && !AppCatalog.hasSnapshot() -> "Loading application"
            spec.packageName.isNotBlank() -> "Unbound application slot"
            else -> "Empty workspace slot"
        }
        attachDesktopContextMenu(onContextMenu)
    }

    private fun buildBackdropDrawable(): GradientDrawable {
        val surface = safeColor(theme.surfaceBg)
        val accent = safeColor(theme.accent)
        val secondary = safeColor(theme.accentSecondary)
        val alpha = theme.surfaceAlpha.coerceIn(0, 255)

        return when (spec.backdropType) {
            // Unreachable (callers guard !isTransparent); kept for exhaustive when.
            BackdropType.TRANSPARENT -> GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = radiusPx
            }
            BackdropType.SOLID_COLOR -> {
                val col = safeColor(spec.bgHexStart, surface)
                GradientDrawable().apply {
                    setColor(withAlpha(col, alpha))
                    cornerRadius = radiusPx
                }
            }
            BackdropType.GRADIENT -> {
                val startC: Int
                val endC: Int
                if (spec.bgHexStart.isNotBlank() && spec.bgHexEnd.isNotBlank()) {
                    startC = safeColor(spec.bgHexStart, surface)
                    endC = safeColor(spec.bgHexEnd, surface)
                } else {
                    val tintTarget = if (slotIndex % 2 == 0) accent else secondary
                    startC = blendColors(surface, tintTarget, if (isLightColor(surface)) 0.06f else 0.11f)
                    endC = blendColors(surface, safeColor(theme.canvasBg), 0.32f)
                }
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(withAlpha(startC, alpha), withAlpha(endC, alpha))
                ).apply { cornerRadius = radiusPx }
            }
            BackdropType.THEME_SURFACE, BackdropType.IMAGE_FILE -> GradientDrawable().apply {
                setColor(withAlpha(surface, alpha))
                cornerRadius = radiusPx
            }
        }
    }

    private fun applyBorderState(active: Boolean) {
        val accent = DatumTokens.signalColor(theme)
        if ((isTransparent || isUnassigned) && !active && !spec.showBorderWhenTransparent) {
            borderOverlay.background = null
            return
        }
        val borderCol = when {
            active -> accent
            isTransparent -> withAlpha(DatumTokens.ruleColor(theme), 95)
            else -> DatumTokens.ruleColor(theme)
        }
        val strokeW = context.dp(1).coerceAtLeast(1)
        val tintFill = if (active) DatumTokens.signalWashColor(theme) else Color.TRANSPARENT

        borderOverlay.background = GradientDrawable().apply {
            setColor(tintFill)
            cornerRadius = radiusPx
            setStroke(strokeW, if (active) accent else borderCol)
        }
    }
}

/**
 * Repositionable flat Datum edge dock (Bottom, Left, or Right).
 */
class FloatingDockView(
    context: Context,
    private val theme: ThemeState,
    dockConfig: LayoutState,
    private val touchEditMode: Boolean,
    private val onAddApps: () -> Unit,
    private val onIconContextMenu: (index: Int, pkg: String, rawX: Float, rawY: Float) -> Unit,
    private val onDockContextMenu: (rawX: Float, rawY: Float) -> Unit,
    private val onHoverAppLabel: (String?) -> Unit = {},
    private val onOpenApps: () -> Unit = {}
) : LinearLayout(context) {

    init {
        val isVertical = dockConfig.dockPosition != DockPosition.BOTTOM
        orientation = if (isVertical) VERTICAL else HORIZONTAL
        gravity = Gravity.CENTER
        isLongClickable = false
        clipChildren = false
        clipToPadding = false

        val padBase = dockConfig.scales.dockPaddingDp
        val padH = context.dp(if (isVertical) (padBase * 0.85f).toInt().coerceAtLeast(6) else padBase + 4)
        val padV = context.dp(if (isVertical) padBase + 4 else (padBase * 0.85f).toInt().coerceAtLeast(6))
        setPadding(padH, padV, padH, padV)

        background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.dockBg, DatumTokens.GROUND), theme.dockAlpha))
            cornerRadius = context.dpF(DatumDrawables.clampRadiusDp(theme.dockCornerDp.toFloat()))
            setStroke(context.dp(1).coerceAtLeast(1), DatumTokens.ruleColor(theme))
        }
        elevation = 0f

        val iconPx = context.dp(dockConfig.scales.dockIconDp)
        val hoverFactor = dockConfig.scales.dockHoverScalePct / 100f
        val gap = context.dp(10)
        val inwardShiftPx = context.dpF(((hoverFactor - 1f) * 26f).coerceIn(0f, 12f))
        val accentCol = safeColor(theme.accent)

        // Apps button for left/right (and floating) docks
        val appsBtn = TextView(context).apply {
            text = "Apps"
            textSize = if (dockConfig.scales.dockIconDp < 32) 8.5f else 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(DatumTokens.inkColor(theme))
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            contentDescription = "Apps"
            val idleBg = DatumDrawables.flatPlate(
                context = context,
                bgColor = DatumTokens.wellColor(theme),
                strokeColor = DatumTokens.ruleColor(theme),
                radiusDp = DatumTokens.RADIUS_WELL_DP
            )
            val hovBg = DatumDrawables.flatPlate(
                context = context,
                bgColor = DatumTokens.hoverPlateColor(theme),
                strokeColor = accentCol,
                radiusDp = DatumTokens.RADIUS_WELL_DP
            )
            background = idleBg
            setOnHoverListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> {
                        background = hovBg
                        if (dockConfig.dockShowLabelsOnHover) onHoverAppLabel("Apps")
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        if (!isFocused) background = idleBg
                        onHoverAppLabel(null)
                    }
                }
                false
            }
            setOnFocusChangeListener { _, hasFocus ->
                background = if (hasFocus || isHovered) hovBg else idleBg
                if (hasFocus && dockConfig.dockShowLabelsOnHover) onHoverAppLabel("Apps") else if (!hasFocus) onHoverAppLabel(null)
            }
            setOnClickListener { onOpenApps() }
        }
        addView(appsBtn, LinearLayout.LayoutParams(iconPx, iconPx).apply {
            if (isVertical) bottomMargin = gap else marginEnd = gap
        })

        val pinsContainer = LinearLayout(context).apply {
            orientation = if (isVertical) VERTICAL else HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }

        dockConfig.dockPackages.forEachIndexed { idx, pkg ->
            // Round-8 M-1: cold-start guard — see TileCardView's boundApp. Pins show the
            // package-derived label + placeholder plate for one render, then heal on the
            // catalog bump.
            val app = if (AppCatalog.hasSnapshot()) AppCatalog.getApp(context, pkg) else null
            // Round-9 L-1: prettified distro-key fallback (feeds the hover label and
            // contentDescription too) instead of the raw `entropic-distro:<id>`.
            val appName = app?.label ?: EntropicLinuxBridge.fallbackDockLabel(pkg)

            val itemContainer = FrameLayout(context).apply {
                clipChildren = false
                clipToPadding = false
                isClickable = true
                isFocusable = true
                isLongClickable = false
                // Hover promotion uses translationZ (see the hover listener); neutralize
                // the hairline outline shadow it would cast so the DATUM zero-shadow
                // language is preserved exactly.
                outlineAmbientShadowColor = Color.TRANSPARENT
                outlineSpotShadowColor = Color.TRANSPARENT
                layoutParams = LinearLayout.LayoutParams(iconPx, iconPx).apply {
                    if (isVertical) topMargin = if (idx == 0) 0 else gap
                    else marginStart = if (idx == 0) 0 else gap
                }
            }

            val iconView = ImageView(context).apply {
                if (app?.icon != null) {
                    setImageDrawable(
                        VectorMaskHelper.createMaskedDrawable(
                            context = context,
                            cacheKey = app.launchKey,
                            drawable = app.icon,
                            sizePx = iconPx,
                            tintColor = DatumTokens.inkColor(theme)
                        )
                    )
                } else {
                    background = DatumDrawables.flatPlate(
                        context = context,
                        bgColor = withAlpha(DatumTokens.ruleColor(theme), 160),
                        radiusDp = DatumTokens.RADIUS_WELL_DP
                    )
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = appName
            }
            itemContainer.addView(iconView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))

            val isLiveDistro = app?.isRunning == true
            val isVertDock = dockConfig.dockPosition != DockPosition.BOTTOM
            val tickW = context.dp(if (isVertDock) 2 else 14)
            val tickH = context.dp(if (isVertDock) 14 else 2)
            val tickView = View(context).apply {
                alpha = if (isLiveDistro) 1f else 0f
                setBackgroundColor(if (isLiveDistro) DatumTokens.provenColor(theme) else accentCol)
            }
            val isRtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val physicallyLeft = when (dockConfig.dockPosition) {
                DockPosition.LEFT -> !isRtl
                DockPosition.RIGHT -> isRtl
                DockPosition.BOTTOM -> false
            }
            val dotGravity = when {
                dockConfig.dockPosition == DockPosition.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                physicallyLeft -> Gravity.LEFT or Gravity.CENTER_VERTICAL
                else -> Gravity.RIGHT or Gravity.CENTER_VERTICAL
            }
            itemContainer.addView(tickView, FrameLayout.LayoutParams(tickW, tickH, dotGravity))

            itemContainer.setOnFocusChangeListener { _, hasFocus ->
                tickView.alpha = if (hasFocus || itemContainer.isHovered || isLiveDistro) 1f else 0f
                itemContainer.background = if (hasFocus) {
                    DatumDrawables.flatPlate(context, DatumTokens.hoverPlateColor(theme), accentCol, 1f, DatumTokens.RADIUS_WELL_DP)
                } else null
            }

            itemContainer.setOnHoverListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> {
                        val tx = when {
                            dockConfig.dockPosition == DockPosition.BOTTOM -> 0f
                            physicallyLeft -> inwardShiftPx
                            else -> -inwardShiftPx
                        }
                        val ty = if (dockConfig.dockPosition == DockPosition.BOTTOM) -inwardShiftPx else 0f
                        // Draw-order promotion via translationZ: ViewGroup z-sorts
                        // siblings at draw time WITHOUT touching layout. bringToFront()
                        // on this LinearLayout-parented pin reorders mChildren and
                        // requestLayout()s — the hovered icon would physically jump to
                        // the far end of the dock. 2dp on enter vs the exiting pin's
                        // decaying 1dp keeps the entering pin strictly above during the
                        // 105/110ms hand-off overlap. Outline shadow colors are forced
                        // transparent (set at construction) so the DATUM zero-shadow
                        // language still holds.
                        // Cancel the in-flight exit animator FIRST: its .translationZ(0f)
                        // ValueAnimator knows nothing about the direct 2dp set below (the
                        // enter chain animates scale/translation, not translationZ), so
                        // re-hovering inside the 110ms exit window would otherwise let
                        // the running animator keep writing 0f frames over the promoted
                        // value while the pin is still hovered.
                        v.animate().cancel()
                        v.translationZ = context.dpF(2f)
                        v.animate().scaleX(hoverFactor).scaleY(hoverFactor)
                            .translationX(tx).translationY(ty).setDuration(105L).start()
                        tickView.animate().alpha(1f).setDuration(105L).start()
                        if (dockConfig.dockShowLabelsOnHover) onHoverAppLabel(appName)
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        // Step down to 1dp BEFORE starting the decay so the exiting pin
                        // is strictly below the newly entered pin (2dp) from frame 0 —
                        // decaying straight from 2dp would tie the two on frame 0.
                        v.translationZ = context.dpF(1f)
                        v.animate().scaleX(1f).scaleY(1f)
                            .translationX(0f).translationY(0f)
                            // Demote at the END of the shrink so the still-magnified icon
                            // doesn't dip under its siblings mid-animation.
                            .translationZ(0f).setDuration(110L).start()
                        if (!isLiveDistro && !v.isFocused) {
                            tickView.animate().alpha(0f).setDuration(110L).start()
                        }
                        onHoverAppLabel(null)
                    }
                }
                false
            }

            itemContainer.setOnClickListener {
                if (touchEditMode) {
                    val loc = IntArray(2)
                    itemContainer.getLocationOnScreen(loc)
                    onIconContextMenu(idx, pkg, loc[0] + itemContainer.width / 2f, loc[1] + itemContainer.height / 2f)
                } else {
                    AppCatalog.launch(context, pkg)
                }
            }
            itemContainer.attachDesktopContextMenu { x, y -> onIconContextMenu(idx, pkg, x, y) }
            pinsContainer.addView(itemContainer)
        }

        if (dockConfig.dockPackages.isNotEmpty()) {
            if (isVertical) {
                val scroller = android.widget.ScrollView(context).apply {
                    isVerticalScrollBarEnabled = false
                    // Let the hovered pin's magnified bounds draw past the strip ends
                    // instead of hard-clipping at the scroller edge.
                    clipChildren = false
                    clipToPadding = false
                    addView(pinsContainer)
                }
                addView(scroller, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f
                ))
            } else {
                val scroller = android.widget.HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    clipChildren = false
                    clipToPadding = false
                    addView(pinsContainer)
                }
                addView(scroller, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ))
            }
        }

        val isDockEmpty = dockConfig.dockPackages.isEmpty()
        val addButton = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            isLongClickable = false
            contentDescription = "Add apps"
            val idleBg = DatumTokens.flatRect(context, DatumTokens.wellColor(theme), DatumTokens.ruleColor(theme), 1f, DatumTokens.RADIUS_WELL_DP)
            val hoverBg = DatumTokens.flatRect(context, DatumTokens.hoverPlateColor(theme), accentCol, 1f, DatumTokens.RADIUS_WELL_DP)
            background = idleBg

            val plusIcon = object : View(context) {
                private val glyph = GlyphDrawable(TrayGlyph.PLUS, DatumTokens.inkMutedColor(theme), accentCol)
                private val b = Rect() // reused per-draw (L-1)
                override fun onDraw(canvas: Canvas) {
                    b.set(0, 0, width, height)
                    glyph.bounds = b
                    glyph.draw(canvas)
                }
            }
            val glyphPx = context.dp(18)
            addView(plusIcon, LinearLayout.LayoutParams(glyphPx, glyphPx))

            if (isDockEmpty && !isVertical) {
                setPadding(context.dp(14), 0, context.dp(14), 0)
                addView(TextView(context).apply {
                    text = "Add apps"
                    textSize = 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(DatumTokens.inkMutedColor(theme))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = context.dp(6) }
                })
            }

            val btnW = if (isDockEmpty && !isVertical) ViewGroup.LayoutParams.WRAP_CONTENT else iconPx
            layoutParams = LinearLayout.LayoutParams(btnW, iconPx).apply {
                if (!isDockEmpty) {
                    if (isVertical) topMargin = gap else marginStart = gap
                }
            }

            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                    MotionEvent.ACTION_HOVER_EXIT -> if (!isFocused) background = idleBg
                }
                false
            }
            setOnFocusChangeListener { _, hasFocus ->
                background = if (hasFocus) hoverBg else idleBg
            }
            setOnClickListener { onAddApps() }
            attachDesktopContextMenu(onDockContextMenu)
        }
        addView(addButton)
        attachDesktopContextMenu(onDockContextMenu)
    }
}

/**
 * Non-intercepting overlay highlighting the active Settings slider target.
 */
class TargetHighlightOverlay(context: Context) : View(context) {

    private var targetRects: List<RectF> = emptyList()
    private var badgeText: String = ""
    private var accentColor: Int = DatumTokens.SIGNAL
    private var badgeBgColor: Int = DatumTokens.PLATE
    private var badgeTextColor: Int = DatumTokens.INK

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.spF(11.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    // Reused per-draw scratch (round-7 L-1): slider drags invalidate every frame.
    private val expandedRect = RectF()
    private val pillRect = RectF()

    init {
        isClickable = false
        isFocusable = false
    }

    private var exclusionRect: RectF? = null

    fun updateHighlight(rects: List<RectF>, label: String, theme: ThemeState, excludeRect: RectF? = null) {
        targetRects = rects
        badgeText = label
        exclusionRect = excludeRect
        accentColor = safeColor(theme.accent)
        badgeBgColor = safeColor(theme.surfaceBg)
        badgeTextColor = safeColor(theme.textPrimary)
        visibility = if (rects.isEmpty()) GONE else VISIBLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (targetRects.isEmpty()) return

        val saved = canvas.save()
        exclusionRect?.let { canvas.clipOutRect(it) }

        val corner = context.dpF(2f)
        val inset = context.dpF(2f)
        strokePaint.color = accentColor
        strokePaint.strokeWidth = context.dpF(2.2f)
        fillPaint.color = withAlpha(accentColor, 26)

        for (r in targetRects) {
            expandedRect.set(r.left - inset, r.top - inset, r.right + inset, r.bottom + inset)
            canvas.drawRoundRect(expandedRect, corner, corner, fillPaint)
            canvas.drawRoundRect(expandedRect, corner, corner, strokePaint)
        }

        if (badgeText.isNotBlank()) {
            val anchor = targetRects.first()
            val textW = textPaint.measureText(badgeText)
            val fm = textPaint.fontMetrics
            val textH = fm.descent - fm.ascent
            val padH = context.dpF(10f)
            val padV = context.dpF(5f)
            val pillW = textW + padH * 2f
            val pillH = textH + padV * 2f

            val rawLeft = anchor.centerX() - pillW * 0.5f
            val left = if (pillW <= width - context.dpF(16f)) {
                rawLeft.coerceIn(context.dpF(8f), max(context.dpF(8f), width - pillW - context.dpF(8f)))
            } else {
                // Pill wider than the view (long badge text on a narrow band): center it
                // so both edges clip symmetrically instead of pinning left and losing
                // the tail to canvas clipping.
                (width - pillW) / 2f
            }
            val aboveTop = anchor.top - pillH - context.dpF(8f)
            val top = if (aboveTop >= context.dpF(8f)) aboveTop
            else (anchor.bottom + context.dpF(8f)).coerceAtMost(max(context.dpF(8f), height - pillH - context.dpF(8f)))

            pillRect.set(left, top, left + pillW, top + pillH)
            fillPaint.color = badgeBgColor
            canvas.drawRoundRect(pillRect, corner, corner, fillPaint)
            strokePaint.strokeWidth = context.dpF(1f)
            canvas.drawRoundRect(pillRect, corner, corner, strokePaint)

            textPaint.color = badgeTextColor
            canvas.drawText(badgeText, left + padH, top + padV - fm.ascent, textPaint)
        }
        canvas.restoreToCount(saved)
    }
}
