package com.javierrb35.bibliotecaia.reader

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import com.google.android.material.button.MaterialButton
import com.javierrb35.bibliotecaia.R

/**
 * Where the reader was before a jump (index, search, notes, chapter bar). Several jumps in a
 * row keep the first origin, which is the reading point; reading on from the new place drops it.
 */
internal class ReturnPoint<T : Any> {
    private var origin: T? = null
    private var turns = 0

    val pending get() = origin != null

    fun jumped(from: T?) {
        if (origin == null) origin = from
        turns = 0
    }

    /** A page read after the jump. True when the origin has just been dropped. */
    fun turned(): Boolean {
        if (origin == null || ++turns < SETTLED_TURNS) return false
        origin = null
        return true
    }

    fun take(): T? = origin.also { origin = null; turns = 0 }

    private companion object { const val SETTLED_TURNS = 6 }
}

/** «Volver a donde leías»: shown for a few seconds after a jump and, later, with the controls. */
internal class ReturnChip<T : Any>(context: Context, private val here: () -> T?, private val goBack: (T) -> Unit) :
    MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle) {
    private val point = ReturnPoint<T>()
    private var recent = false
    private var controls = false
    private var lift = 0
    private val expire = Runnable { recent = false; refresh() }

    init {
        setText(R.string.reader_return)
        isAllCaps = false
        textSize = 14f
        minHeight = (48 * resources.displayMetrics.density).toInt()
        cornerRadius = minHeight / 2
        visibility = View.GONE
        setOnClickListener {
            val target = point.take()
            recent = false
            refresh()
            target?.let(goBack)
        }
    }

    fun jumped() {
        point.jumped(here())
        recent = point.pending
        removeCallbacks(expire)
        postDelayed(expire, 9_000)
        refresh()
    }

    fun turned() { if (point.turned()) refresh() }

    /** [footerHeight]: the chip rests on top of the controls instead of under them. */
    fun controlsShown(shown: Boolean, footerHeight: Int) {
        controls = shown
        lift = if (shown) footerHeight else 0
        refresh()
    }

    fun paint(palette: ReaderPalette) {
        backgroundTintList = ColorStateList.valueOf(palette.accent)
        setTextColor(palette.background)
    }

    private fun refresh() {
        translationY = -lift.toFloat()
        visibility = if (point.pending && (recent || controls)) View.VISIBLE else View.GONE
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(expire)
        super.onDetachedFromWindow()
    }
}
