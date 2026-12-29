package com.entropic.ui

import android.content.Context

/**
 * Centralized spatial lattice calculator for the 12-column x 3-band DATUM architecture.
 *
 * All L1/L2 sheets compute their widths and anchor offsets here so overlays weld flush
 * (0dp gap) to Band 1 (Top Spine), Band 3 (Bottom Dock Strip), or side seams without
 * hardcoded pixel offsets.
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
         */
        fun anchorDialogBelowSpine(
            dialog: android.app.Dialog,
            context: Context,
            isTv: Boolean = false,
            widthMode: Int = 1,
            gravityHorizontal: Int = android.view.Gravity.CENTER_HORIZONTAL,
            wrapHeight: Boolean = false
        ) {
            val dm = context.resources.displayMetrics
            val anchors = compute(context, dm.widthPixels, dm.heightPixels, isTv)
            val targetW = when (widthMode) {
                0 -> anchors.oneThirdWidthPx
                1 -> anchors.twoThirdWidthPx
                else -> android.view.ViewGroup.LayoutParams.MATCH_PARENT
            }
            val maxH = (dm.heightPixels - anchors.topRailHeightPx - context.dp(1)).coerceAtLeast(context.dp(240))
            dialog.window?.let { win ->
                win.setGravity(android.view.Gravity.BOTTOM or gravityHorizontal)
                win.setDimAmount(0f)
                win.setLayout(
                    targetW,
                    if (wrapHeight) android.view.ViewGroup.LayoutParams.WRAP_CONTENT else maxH
                )
            }
        }
    }
}
