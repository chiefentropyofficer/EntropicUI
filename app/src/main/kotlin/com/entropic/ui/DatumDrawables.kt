package com.entropic.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable

/**
 * Pure Android SDK drawable factory implementing ENTROPIC // DATUM primitives.
 *
 * Enforces the 0-4dp machined corner ceiling, flat matte grounds, directional
 * 1dp hairline seams, 2dp selection ticks, and recessed wells with zero shadows.
 */
object DatumDrawables {

    fun clampRadiusDp(radiusDp: Float): Float =
        radiusDp.coerceIn(DatumTokens.RADIUS_SEAM_DP, DatumTokens.RADIUS_BUTTON_DP)

    fun flatPlate(
        context: Context,
        bgColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeDp: Float = 0f,
        radiusDp: Float = DatumTokens.RADIUS_SEAM_DP
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(bgColor)
        cornerRadius = context.dpF(clampRadiusDp(radiusDp))
        if (strokeDp > 0f && strokeColor != Color.TRANSPARENT) {
            setStroke(context.dpF(strokeDp).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    /**
     * Produces a flat surface with selective 1dp directional hairline seams.
     * Used for welded rail buttons, dock strips, and seam-locked L1/L2 sheets.
     */
    fun hairlineBorder(
        context: Context,
        bgColor: Int,
        top: Boolean = false,
        bottom: Boolean = false,
        left: Boolean = false,
        right: Boolean = false,
        ruleColor: Int,
        freeCornerTopLeftDp: Float = 0f,
        freeCornerTopRightDp: Float = 0f,
        freeCornerBottomRightDp: Float = 0f,
        freeCornerBottomLeftDp: Float = 0f
    ): Drawable {
        val strokePx = context.dpF(DatumTokens.RULE_STROKE_DP).toInt().coerceAtLeast(1)
        val ruleLayer = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(ruleColor)
            cornerRadii = floatArrayOf(
                context.dpF(clampRadiusDp(freeCornerTopLeftDp)), context.dpF(clampRadiusDp(freeCornerTopLeftDp)),
                context.dpF(clampRadiusDp(freeCornerTopRightDp)), context.dpF(clampRadiusDp(freeCornerTopRightDp)),
                context.dpF(clampRadiusDp(freeCornerBottomRightDp)), context.dpF(clampRadiusDp(freeCornerBottomRightDp)),
                context.dpF(clampRadiusDp(freeCornerBottomLeftDp)), context.dpF(clampRadiusDp(freeCornerBottomLeftDp))
            )
        }
        val fillLayer = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(bgColor)
            cornerRadii = floatArrayOf(
                context.dpF(clampRadiusDp(freeCornerTopLeftDp)), context.dpF(clampRadiusDp(freeCornerTopLeftDp)),
                context.dpF(clampRadiusDp(freeCornerTopRightDp)), context.dpF(clampRadiusDp(freeCornerTopRightDp)),
                context.dpF(clampRadiusDp(freeCornerBottomRightDp)), context.dpF(clampRadiusDp(freeCornerBottomRightDp)),
                context.dpF(clampRadiusDp(freeCornerBottomLeftDp)), context.dpF(clampRadiusDp(freeCornerBottomLeftDp))
            )
        }
        return LayerDrawable(arrayOf(ruleLayer, fillLayer)).apply {
            setLayerInset(
                1,
                if (left) strokePx else 0,
                if (top) strokePx else 0,
                if (right) strokePx else 0,
                if (bottom) strokePx else 0
            )
        }
    }

    /**
     * Active/selected row inside a sheet: flat wash + 2dp left signal tick + optional bottom rule.
     */
    fun selectionRow(
        context: Context,
        bgColor: Int,
        signalWash: Int,
        signalColor: Int,
        bottomRuleColor: Int = Color.TRANSPARENT
    ): Drawable {
        val tickPx = context.dpF(DatumTokens.TICK_STROKE_DP).toInt().coerceAtLeast(2)
        val rulePx = if (bottomRuleColor != Color.TRANSPARENT) {
            context.dpF(DatumTokens.RULE_STROKE_DP).toInt().coerceAtLeast(1)
        } else 0
        val base = GradientDrawable().apply { setColor(if (bottomRuleColor != Color.TRANSPARENT) bottomRuleColor else bgColor) }
        val tick = GradientDrawable().apply { setColor(signalColor) }
        val wash = GradientDrawable().apply { setColor(signalWash) }
        return LayerDrawable(arrayOf(base, tick, wash)).apply {
            setLayerInset(1, 0, 0, 0, rulePx)
            setLayerInset(2, tickPx, 0, 0, rulePx)
        }
    }

    /**
     * Recessed 2dp well for text inputs, logs, and monospace telemetry readouts.
     */
    fun recessedWell(
        context: Context,
        wellColor: Int,
        ruleColor: Int
    ): GradientDrawable = flatPlate(
        context = context,
        bgColor = wellColor,
        strokeColor = ruleColor,
        strokeDp = DatumTokens.RULE_STROKE_DP,
        radiusDp = DatumTokens.RADIUS_WELL_DP
    )

    /**
     * Unassigned workspace slot outline: open ground fill + 1dp dashed hairline border.
     */
    fun dashedEmptySlot(
        context: Context,
        groundColor: Int,
        ruleColor: Int,
        radiusDp: Float = DatumTokens.RADIUS_WELL_DP
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(groundColor)
        cornerRadius = context.dpF(clampRadiusDp(radiusDp))
        setStroke(
            context.dpF(DatumTokens.RULE_STROKE_DP).toInt().coerceAtLeast(1),
            ruleColor,
            context.dpF(4f),
            context.dpF(4f)
        )
    }

    /**
     * Machined 2dp rectangular toggle switch track (never vermilion).
     */
    fun machinedSwitchTrack(
        context: Context,
        isOn: Boolean,
        theme: ThemeState
    ): GradientDrawable = flatPlate(
        context = context,
        bgColor = if (isOn) DatumTokens.ruleActiveColor(theme) else DatumTokens.ruleColor(theme),
        strokeColor = if (isOn) DatumTokens.inkSecondaryColor(theme) else DatumTokens.ruleActiveColor(theme),
        strokeDp = DatumTokens.RULE_STROKE_DP,
        radiusDp = DatumTokens.RADIUS_WELL_DP
    )

    /**
     * Top-right Entropic Datum window controls: [ _ ] [ □ / half-size ] [ × ].
     * When maximized is true, the maximize square shifts to half-size to emphasize minimize/restore.
     */
    fun windowControlsBar(
        context: Context,
        theme: ThemeState,
        maximized: Boolean,
        onMinimize: () -> Unit,
        onToggleMaximize: () -> Unit,
        onClose: () -> Unit,
        buttonSizeDp: Int = 28
    ): android.widget.LinearLayout {
        val bar = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val sz = context.dp(buttonSizeDp)
        val strokePx = context.dpF(1.4f).coerceAtLeast(1.5f)
        val fg = DatumTokens.inkSecondaryColor(theme)
        val fgHover = DatumTokens.inkColor(theme)
        val hoverBg = DatumTokens.hoverPlateColor(theme)
        val ruleCol = DatumTokens.ruleColor(theme)

        fun makeBtn(kind: Int, desc: String, onClick: () -> Unit): android.view.View {
            var isHover = false
            return object : android.view.View(context) {
                private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = strokePx
                    strokeCap = android.graphics.Paint.Cap.SQUARE
                }
                override fun onDraw(canvas: android.graphics.Canvas) {
                    if (isHover) canvas.drawColor(hoverBg)
                    paint.color = if (isHover) fgHover else fg
                    val cx = width / 2f
                    val cy = height / 2f
                    val r = (minOf(width, height) * 0.22f)
                    when (kind) {
                        0 -> { // Underscore minimize
                            canvas.drawLine(cx - r, cy + r, cx + r, cy + r, paint)
                        }
                        1 -> { // Square maximize, shifts to half-size when maximized
                            val hr = if (maximized) r * 0.55f else r
                            canvas.drawRect(cx - hr, cy - hr, cx + hr, cy + hr, paint)
                        }
                        2 -> { // Close X
                            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, paint)
                            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, paint)
                        }
                    }
                }
            }.apply {
                isClickable = true
                isFocusable = true
                contentDescription = desc
                background = hairlineBorder(context, Color.TRANSPARENT, left = true, ruleColor = ruleCol)
                setOnHoverListener { v, e ->
                    when (e.actionMasked) {
                        android.view.MotionEvent.ACTION_HOVER_ENTER -> { isHover = true; v.invalidate() }
                        android.view.MotionEvent.ACTION_HOVER_EXIT -> { isHover = false; v.invalidate() }
                    }
                    false
                }
                setOnClickListener { onClick() }
                layoutParams = android.widget.LinearLayout.LayoutParams(sz, sz)
            }
        }

        bar.addView(makeBtn(0, "Minimize", onMinimize))
        bar.addView(makeBtn(1, if (maximized) "Restore" else "Maximize", onToggleMaximize))
        bar.addView(makeBtn(2, "Close", onClose))
        return bar
    }
}
