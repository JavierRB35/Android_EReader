package com.javierrb35.bibliotecaia.reader.speech

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.Spannable
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.reader.ReaderDialogs
import com.javierrb35.bibliotecaia.reader.ReaderLook
import com.javierrb35.bibliotecaia.reader.ReaderPalette
import kotlin.math.abs

/** Pause, paragraph back and forward, speed and timer; on screen only while a book is being read aloud. */
internal class ReaderSpeechBar(context: Context, private val speech: ReaderSpeech) : LinearLayout(context) {
    private val preferences = ReaderLook.preferences(context)
    private val play = icon(R.drawable.ic_reader_pause, R.string.speech_pause) {
        if (speech.paused()) speech.resume() else speech.pause()
    }
    private val rate = icon(0, R.string.speech_rate) { nextRate() }
    private val timer = icon(R.drawable.ic_reader_timer, R.string.speech_timer) { chooseTimer() }

    init {
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        val back = icon(R.drawable.ic_reader_previous, R.string.speech_previous) { speech.skip(-1) }
        val next = icon(R.drawable.ic_reader_next, R.string.speech_next) { speech.skip(1) }
        for (control in listOf(rate, back, play, next, timer))
            addView(control, LayoutParams(0, (52 * resources.displayMetrics.density).toInt(), 1f))
        speech.setRate(preferences.getFloat("speech_rate", 1f).coerceIn(.5f, 3f))
        showRate()
    }

    private fun icon(drawable: Int, description: Int, action: () -> Unit) =
        MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            if (drawable != 0) setIconResource(drawable)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = 0
            iconSize = (26 * resources.displayMetrics.density).toInt()
            contentDescription = context.getString(description)
            minWidth = 0
            minimumWidth = 0
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            textSize = 16f
            setOnClickListener { action() }
        }

    fun speaking(active: Boolean) {
        visibility = if (active) View.VISIBLE else View.GONE
        paused(false)
    }

    fun paused(paused: Boolean) {
        // Any pause ends the countdown; the minutes on the button say whether it is running.
        if (!speech.timed()) timer.text = ""
        play.setIconResource(if (paused) R.drawable.ic_reader_play else R.drawable.ic_reader_pause)
        play.contentDescription = context.getString(if (paused) R.string.speech_resume else R.string.speech_pause)
    }

    private fun nextRate() {
        val rates = ReaderSpeech.RATES
        val now = rates.indices.minByOrNull { abs(rates[it] - speech.rate()) } ?: 1
        val chosen = rates[(now + 1) % rates.size]
        preferences.edit().putFloat("speech_rate", chosen).apply()
        speech.setRate(chosen)
        showRate()
    }

    private fun showRate() {
        val value = speech.rate()
        val label = (if (value % 1f == 0f) value.toInt().toString() else value.toString().replace('.', ',')) + "×"
        rate.text = label
        rate.contentDescription = context.getString(R.string.speech_rate, label)
    }

    private fun chooseTimer() {
        val minutes = intArrayOf(15, 30, 45, 60)
        ReaderDialogs.builder(context).setTitle(R.string.speech_timer)
            .setItems((minutes.map { "Pausar dentro de $it minutos" } + "Sin apagado automático").toTypedArray()) { _, index ->
                val chosen = minutes.getOrElse(index) { 0 }
                speech.pauseAfter(chosen)
                timer.text = if (chosen > 0) "$chosen′" else ""
                if (chosen > 0) Toast.makeText(context,
                    context.getString(R.string.speech_timer_set, chosen), Toast.LENGTH_SHORT).show()
            }.setNegativeButton(R.string.reader_settings_done, null).show()
    }

    fun paint(palette: ReaderPalette) {
        for (i in 0 until childCount) (getChildAt(i) as MaterialButton).apply {
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            strokeWidth = 0
            iconTint = ColorStateList.valueOf(palette.accent)
            setTextColor(palette.accent)
        }
    }
}

/** Marks the paragraph being read aloud and keeps it on screen. Changes no character of the text. */
internal class SpokenPassage(private var text: TextView, private val scroll: ScrollView) {
    private class Mark(color: Int) : BackgroundColorSpan(color)
    private var mark: Mark? = null

    /** True while the voice, not the finger, moves the page. */
    var following = false
        private set
    private var last = 0

    /** The voice goes on in another text of the same scroll. */
    fun follow(next: TextView) {
        if (next === text) return
        clear()
        text = next
        last = 0
    }

    /** Adds up [of] for the text and everything around it inside the scroll. */
    private fun inScroll(of: (View) -> Int): Int {
        var total = 0
        var at: View = text
        while (at !== scroll) {
            total += of(at)
            at = at.parent as? View ?: return total
        }
        return total
    }

    fun segment(start: Int, end: Int, palette: ReaderPalette) {
        clear()
        val shown = text.text as? Spannable ?: return
        if (start < 0 || end > shown.length || start >= end) return
        mark = Mark(palette.accent and 0x00ffffff or (if (palette.light) 0x38000000 else 0x4d000000)).also {
            shown.setSpan(it, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    fun clear() {
        mark?.let { (text.text as? Spannable)?.removeSpan(it) }
        mark = null
    }

    /**
     * Turns the page when the voice runs past the last visible line. Someone who has scrolled
     * further away to look at something is left where they are.
     */
    fun word(offset: Int, coveredTop: Int, coveredBottom: Int) {
        val layout = text.layout ?: return
        if (text.isLayoutRequested || text.hasSelection()) return
        val line = layout.getLineForOffset(offset.coerceIn(0, text.length()))
        val start = inScroll { it.top } + text.totalPaddingTop
        val top = layout.getLineTop(line) + start
        val bottom = layout.getLineBottom(line) + start
        // «Párrafo anterior» or a new chapter: the voice itself went back, so the page does too.
        val wentBack = offset < last
        last = offset
        // At the start of a chapter the page is drawn lower while the bars are shown (clearTopBar).
        val lowered = inScroll { it.translationY.toInt() }
        val visibleBottom = scroll.scrollY + scroll.height - coveredBottom - lowered
        // Text runs underneath the reader's bars, so a line can be on the page and yet not be seen.
        val target = (top - coveredTop).coerceAtLeast(0)
        val above = top < scroll.scrollY
        val behindTopBar = !above && top < scroll.scrollY + coveredTop - lowered
        if (if (above) !wentBack else !behindTopBar &&
                (bottom <= visibleBottom || top > scroll.scrollY + 2 * scroll.height)) return
        if (target == scroll.scrollY) return
        following = true
        try {
            (text.text as? Spannable)?.let(android.text.Selection::removeSelection)
            scroll.scrollTo(0, target)
        } finally { following = false }
    }
}
