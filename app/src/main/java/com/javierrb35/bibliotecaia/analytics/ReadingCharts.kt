package com.javierrb35.bibliotecaia.analytics

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.javierrb35.bibliotecaia.R

/**
 * Column chart drawn with the platform canvas: no charting dependency, so it also
 * builds on the phone. A column without value is drawn as a hollow mark on the
 * baseline ("sin registro"), never as a measured zero.
 */
internal class ColumnChartView(context: Context, private val heightDp: Int = 180) : View(context) {
    private var columns: List<ReadingChartModel.Column> = emptyList()
    private var axisMax = 1L
    private var reference: Long? = null
    var selected = -1
        private set
    var onSelect: ((Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val scaled = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.bia_accent) }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.bia_text) }
    private val missingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.bia_outline_interactive); style = Paint.Style.STROKE; strokeWidth = density
    }
    private val gridPaint = Paint().apply { color = context.getColor(R.color.bia_outline); strokeWidth = density }
    private val referencePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.bia_text_secondary); style = Paint.Style.STROKE; strokeWidth = density
        pathEffect = DashPathEffect(floatArrayOf(4 * density, 4 * density), 0f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.bia_text_secondary); textSize = 11 * scaled
    }
    private val path = Path()
    private val rect = RectF()
    private var plotLeft = 0f
    private var slot = 0f
    private var downX = 0f
    private var downY = 0f
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    init { isClickable = true; isFocusable = true }

    fun submit(columns: List<ReadingChartModel.Column>, reference: Long? = null, select: Int = -1) {
        this.columns = columns
        this.reference = reference
        axisMax = ReadingChartModel.axisMax(columns.mapNotNull { it.value }.maxOrNull() ?: 0L)
        selected = if (select in columns.indices) select else -1
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize((heightDp * density).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (columns.isEmpty() || width <= 0) return
        val topLabel = ReadingChartModel.axisLabel(axisMax)
        val halfLabel = ReadingChartModel.axisLabel(axisMax / 2)
        val gutter = maxOf(textPaint.measureText(topLabel), textPaint.measureText(halfLabel)) + 6 * density
        plotLeft = gutter
        val plotRight = width - 2 * density
        val plotTop = 8 * density + textPaint.textSize / 2
        val plotBottom = height - textPaint.textSize - 10 * density
        val plotHeight = plotBottom - plotTop
        if (plotRight <= plotLeft || plotHeight <= 0f) return
        slot = (plotRight - plotLeft) / columns.size

        // Recessive grid: baseline, half and top, each labelled on the single time axis.
        val labels = listOf(0f to "0", 0.5f to halfLabel, 1f to topLabel)
        for ((level, label) in labels) {
            val y = plotBottom - plotHeight * level
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
            canvas.drawText(label, gutter - 6 * density - textPaint.measureText(label), y + textPaint.textSize / 3, textPaint)
        }

        val barWidth = (slot * 0.72f).coerceIn(2 * density, 28 * density).coerceAtMost(slot)
        val radius = minOf(4 * density, barWidth / 2)
        columns.forEachIndexed { index, column ->
            val centre = plotLeft + slot * (index + 0.5f)
            val value = column.value
            if (value == null) {
                canvas.drawCircle(centre, plotBottom - 4 * density, minOf(2.5f * density, barWidth / 2), missingPaint)
            } else {
                val barHeight = (plotHeight * (value.toDouble() / axisMax).toFloat()).coerceIn(2 * density, plotHeight)
                rect.set(centre - barWidth / 2, plotBottom - barHeight, centre + barWidth / 2, plotBottom)
                val r = minOf(radius, barHeight)
                path.reset()
                path.addRoundRect(rect, floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f), Path.Direction.CW)
                canvas.drawPath(path, if (index == selected) selectedPaint else barPaint)
                // The selection is also marked by shape, not only by its lighter colour.
                if (index == selected) canvas.drawCircle(centre, (plotBottom - barHeight - 6 * density).coerceAtLeast(3 * density),
                    3 * density, selectedPaint)
            }
        }

        reference?.takeIf { it in 1..axisMax }?.let { value ->
            val y = plotBottom - plotHeight * (value.toDouble() / axisMax).toFloat()
            path.reset(); path.moveTo(plotLeft, y); path.lineTo(plotRight, y)
            canvas.drawPath(path, referencePaint)
        }

        // Only the labels that fit; never one per column when they would collide.
        var nextFree = plotLeft - 1f
        val baseline = height - 4 * density
        columns.forEachIndexed { index, column ->
            if (column.shortLabel.isEmpty()) return@forEachIndexed
            val labelWidth = textPaint.measureText(column.shortLabel)
            val x = (plotLeft + slot * (index + 0.5f) - labelWidth / 2).coerceIn(plotLeft, maxOf(plotLeft, plotRight - labelWidth))
            if (x >= nextFree) {
                canvas.drawText(column.shortLabel, x, baseline, textPaint)
                nextFree = x + labelWidth + 8 * density
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (columns.isEmpty() || slot <= 0f) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; return true }
            MotionEvent.ACTION_MOVE -> return true
            MotionEvent.ACTION_UP -> {
                // Only a tap selects; a scroll gesture that starts on the chart must not.
                if (Math.abs(event.x - downX) <= touchSlop && Math.abs(event.y - downY) <= touchSlop) {
                    select(((event.x - plotLeft) / slot).toInt().coerceIn(0, columns.size - 1))
                    performClick()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    fun select(index: Int) {
        if (index !in columns.indices || index == selected) return
        selected = index
        invalidate()
        onSelect?.invoke(index)
    }
}

/** Small view builders shared by the dashboard sections. Text keeps text colours; marks carry identity. */
internal object ReadingChartViews {
    // Fixed order, validated for colour-vision separation on the app's black surface.
    val categorical = intArrayOf(0xFF338CED.toInt(), 0xFFE76624.toInt(), 0xFF00A888.toInt())

    private fun dp(context: Context, value: Int) = (context.resources.displayMetrics.density * value).toInt()

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

    fun label(context: Context, value: String, size: Int, secondary: Boolean = false, bold: Boolean = false) =
        TextView(context).apply {
            text = value; textSize = size.toFloat()
            setTextColor(context.getColor(if (secondary) R.color.bia_text_secondary else R.color.bia_text))
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }

    /** One headline figure with its caption and, when there is prior evidence, its change. */
    fun tile(context: Context, value: String, caption: String, change: String?): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(context.getColor(R.color.bia_surface), dp(context, 12).toFloat())
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            addView(label(context, value, 20, bold = true))
            addView(label(context, caption, 13, secondary = true))
            if (change != null) addView(label(context, change, 12, secondary = true))
            contentDescription = listOfNotNull(caption, value, change).joinToString(": ")
        }

    /** Tiles in rows of [columns], all the same width. */
    fun tileGrid(context: Context, tiles: List<View>, columns: Int): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tiles.chunked(columns).forEach { group ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                for (index in 0 until columns) {
                    val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (index > 0) marginStart = dp(context, 8)
                    }
                    row.addView(group.getOrNull(index) ?: View(context), params)
                }
                addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) })
            }
        }

    /** A labelled horizontal bar; [thousandths] is its length against the longest row. */
    fun barRow(context: Context, name: String, value: String, thousandths: Int, color: Int, onClick: (() -> Unit)?): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(context, 8), 0, dp(context, 8))
            val title = label(context, name, 14).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(context, if (onClick != null) 36 else 0)
                addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                // The figure never wraps: it keeps its own column beside the name.
                addView(label(context, value, 14, secondary = true).apply { maxLines = 1 },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(context, 12) })
            }
            addView(header)
            val track = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; weightSum = 1000f
                background = rounded(context.getColor(R.color.bia_surface_high), dp(context, 4).toFloat())
                addView(View(context).apply { background = rounded(color, dp(context, 4).toFloat()) },
                    LinearLayout.LayoutParams(0, dp(context, 8), thousandths.coerceIn(0, 1000).toFloat()))
            }
            addView(track, LinearLayout.LayoutParams(-1, dp(context, 8)).apply { topMargin = dp(context, 4) })
            contentDescription = "$name: $value"
            if (onClick != null) {
                title.setOnClickListener { onClick() }
                setOnClickListener { onClick() }
            }
        }

    /** One stacked bar with a legend line per part, so identity never depends on colour alone. */
    fun stackedBar(context: Context, parts: List<Triple<String, Int, Int>>): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            parts.forEachIndexed { index, (_, percent, color) ->
                bar.addView(View(context).apply { background = rounded(color, dp(context, 4).toFloat()) },
                    LinearLayout.LayoutParams(0, dp(context, 16), percent.coerceAtLeast(1).toFloat()).apply {
                        if (index > 0) marginStart = dp(context, 2)
                    })
            }
            addView(bar, LinearLayout.LayoutParams(-1, dp(context, 16)).apply { topMargin = dp(context, 6) })
            for ((text, _, color) in parts) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(context, 6), 0, 0)
                }
                row.addView(View(context).apply { background = rounded(color, dp(context, 3).toFloat()) },
                    LinearLayout.LayoutParams(dp(context, 12), dp(context, 12)).apply { marginEnd = dp(context, 8) })
                row.addView(label(context, text, 14))
                addView(row)
            }
        }
}
