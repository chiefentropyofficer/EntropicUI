package com.entropic.ui

import android.content.Context

/**
 * Centralized spatial lattice calculator for the 12-column x 3-band DATUM architecture.
 *
 * Dialog sheets compute their widths and anchor offsets here so they weld flush
 * (0dp gap) below Band 1 (Top Spine) without hardcoded pixel offsets. In-window
 * overlays (the app drawer, dock hover label) additionally weld to Band 3 via their
 * own layout margins; full-bleed modal dialogs intentionally extend to the screen
 * bottom, so bottomDockHeightPx is exposed for callers that need it but not applied
 * here.
 */
data class DatumAnchors(
    val viewportWidthPx: Int,
    val viewportHeightPx: Int,
    val isTvDisplay: Boolean,
    val topRailHeightPx: Int,
    val bottomDockHeightPx: Int,
    val outerMarginXPx: Int,
    val outerMarginYPx: Int,
    val oneThirdWidthPx: Int,
    val twoThirdWidthPx: Int,
    val isCompactWidth: Boolean
) {
    /**
     * Open 12dp kerf for sparse layouts (<= 2 rows and <= 4 cols), collapsing automatically
     * to 0dp (1dp machined hairline seams) on dense grids (>= 3 rows or >= 5 cols).
     */
    fun tileKerfPx(context: Context, rows: Int, cols: Int): Int =
        if (rows <= 2 && cols <= 4) context.dp(12) else 0

    fun shouldUseHairlineGrid(rows: Int, cols: Int): Boolean =
        rows > 2 || cols > 4

    companion object {
        fun compute(
            context: Context,
            viewportWidthPx: Int,
            viewportHeightPx: Int,
            isTvDisplay: Boolean
        ): DatumAnchors {
            val safeW = viewportWidthPx.coerceAtLeast(context.dp(320))
            val safeH = viewportHeightPx.coerceAtLeast(context.dp(240))
            val compact = safeW < context.dp(DatumTokens.COMPACT_WIDTH_BREAKPOINT_DP)

            val railH = context.dp(if (isTvDisplay) DatumTokens.RAIL_HEIGHT_TV_DP else DatumTokens.RAIL_HEIGHT_PHONE_DP)
            val dockH = context.dp(if (isTvDisplay) DatumTokens.DOCK_HEIGHT_TV_DP else DatumTokens.DOCK_HEIGHT_PHONE_DP)
            val marginX = context.dp(
                when {
                    compact -> 16
                    isTvDisplay -> DatumTokens.OUTER_MARGIN_X_TV_DP
                    else -> DatumTokens.OUTER_MARGIN_X_PHONE_DP
                }
            )
            val marginY = context.dp(
                when {
                    compact -> 16
                    isTvDisplay -> DatumTokens.OUTER_MARGIN_Y_TV_DP
                    else -> DatumTokens.OUTER_MARGIN_Y_PHONE_DP
                }
            )

            val oneThird = if (compact) {
                safeW
            } else {
                (safeW / 3).coerceIn(context.dp(320), context.dp(420))
            }
            val twoThird = if (compact) {
                safeW
            } else {
                (safeW * 2) / 3
            }

            return DatumAnchors(
                viewportWidthPx = safeW,
                viewportHeightPx = safeH,
                isTvDisplay = isTvDisplay,
                topRailHeightPx = railH,
                bottomDockHeightPx = dockH,
                outerMarginXPx = marginX,
                outerMarginYPx = marginY,
                oneThirdWidthPx = oneThird,
                twoThirdWidthPx = twoThird,
                isCompactWidth = compact
            )
        }

        /**
         * Anchors a modal/sheet Dialog strictly below Band 1 (Top Spine) with zero dim over Band 1.
         * widthMode: 0 = 1/3 sheet, 1 = 2/3 sheet, 2 = full Band 2 workbench.
         *
         * isTv defaults to the ACTIVE scale profile (see ActiveProfileCache): with the
         * old hard-coded false, TV-profile sessions anchored sheets against the 40dp
         * phone rail while the real spine is 54dp, overlapping its bottom 13dp.
         */
        fun anchorDialogBelowSpine(
            dialog: android.app.Dialog,
            context: Context,
            isTv: Boolean = ActiveProfileCache.active == ScaleProfileMode.TV,
            widthMode: Int = 1,
            gravityHorizontal: Int = android.view.Gravity.CENTER_HORIZONTAL,
            wrapHeight: Boolean = false
        ) {
            val wm = context.getSystemService(android.view.WindowManager::class.java)
            val metrics = runCatching { wm?.currentWindowMetrics }.getOrNull()
            val bounds = metrics?.bounds
            val insets = runCatching {
                metrics?.windowInsets?.getInsets(
                    android.view.WindowInsets.Type.systemBars() or
                        android.view.WindowInsets.Type.displayCutout()
                )
            }.getOrNull()
            val dm = context.resources.displayMetrics
            val rawW = if (bounds != null && bounds.width() > 0) bounds.width() else dm.widthPixels
            val rawH = if (bounds != null && bounds.height() > 0) bounds.height() else dm.heightPixels
            val winW = (rawW - (insets?.left ?: 0) - (insets?.right ?: 0)).coerceAtLeast(context.dp(240))
            val winH = (rawH - (insets?.top ?: 0) - (insets?.bottom ?: 0)).coerceAtLeast(context.dp(240))
            val anchors = compute(context, winW, winH, isTv)
            val targetW = when (widthMode) {
                0 -> anchors.oneThirdWidthPx
                1 -> anchors.twoThirdWidthPx
                else -> android.view.ViewGroup.LayoutParams.MATCH_PARENT
            }
            val maxH = (winH - anchors.topRailHeightPx - context.dp(1)).coerceAtLeast(context.dp(240))
            dialog.window?.let { win ->
                win.setGravity(android.view.Gravity.BOTTOM or gravityHorizontal)
                win.setDimAmount(0f)
                if (wrapHeight) {
                    // r12 H-1: wrap-height sheets dock to the screen BOTTOM — under the
                    // modal theme's adjustNothing, a tap on their input summons an IME
                    // that covers the whole dialog (blind typing, Save unreachable —
                    // showTextPrompt and the studio's hex picker are the text-entry
                    // modals). adjustPan lets these windows pan up out from under the
                    // keyboard; full-height sheets keep adjustNothing (their inputs sit
                    // above the IME and panning would wobble the whole sheet).
                    win.setSoftInputMode(
                        android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                    )
                }
                win.setLayout(
                    targetW,
                    if (wrapHeight) android.view.ViewGroup.LayoutParams.WRAP_CONTENT else maxH
                )
            }
        }
    }
}
