package com.javierrb35.bibliotecaia.reader

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.javierrb35.bibliotecaia.R

/**
 * «Aa»: everything about how the page looks, in one panel at the bottom that stays open.
 * The page above is not dimmed, so each change is seen on the reader's own text.
 */
internal object ReaderSettingsPanel {
    interface Host {
        fun fontPercent(): Int
        fun stepFont(larger: Boolean)
        /** Preferences are already stored. [relayout]: lines will break elsewhere, keep the reading point. */
        fun lookChanged(relayout: Boolean)
    }

    /** Something only one reader offers; it closes the panel. */
    class Action(val label: String, val detail: String, val run: () -> Unit)

    fun show(activity: AppCompatActivity, host: Host, actions: List<Action> = emptyList()): AlertDialog {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + .5f).toInt()
        val preferences = ReaderLook.preferences(activity)
        val painters = mutableListOf<(ReaderLook) -> Unit>()
        lateinit var dialog: AlertDialog

        fun title() = activity.getString(R.string.reader_font_percent, host.fontPercent())
        fun repaint() {
            val look = ReaderLook.read(activity)
            ReaderDialogs.repaint(dialog, look.palette)
            painters.forEach { it(look) }
        }
        fun store(relayout: Boolean, change: SharedPreferences.Editor.() -> Unit) {
            preferences.edit().apply(change).apply()
            host.lookChanged(relayout)
            repaint()
        }

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        fun caption(value: Int) = TextView(activity).apply {
            setText(value)
            textSize = 12f
            setPadding(0, dp(12), 0, dp(4))
            painters += { setTextColor(it.palette.secondary) }
        }
        // Plain text views, not MaterialButton: with a large font a label may need two lines.
        fun option(label: String, action: () -> Unit) = TextView(activity).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 2
            minHeight = dp(48)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
            ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(view: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(view, info)
                    info.className = android.widget.Button::class.java.name
                }
            })
        }
        fun box(fill: Int, stroke: Int, strong: Boolean) = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(fill)
            setStroke(dp(if (strong) 2 else 1), stroke)
        }
        fun row(views: List<View>) = LinearLayout(activity).apply {
            // With baselines, a repaint measured the options taller than their row and cut them.
            isBaselineAligned = false
            views.forEachIndexed { index, view ->
                addView(view, LinearLayout.LayoutParams(0, -1, 1f).apply { if (index > 0) marginStart = dp(8) })
            }
            column.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        fun choice(heading: Int, labels: List<Int>, current: (ReaderLook) -> Int,
                   save: SharedPreferences.Editor.(Int) -> Unit) {
            column.addView(caption(heading))
            row(labels.mapIndexed { index, label ->
                option(activity.getString(label)) { store(relayout = true) { save(this, index) } }.apply {
                    painters += { look ->
                        val chosen = current(look) == index
                        isSelected = chosen
                        setTextColor(if (chosen) look.palette.accent else look.palette.foreground)
                        setTypeface(null, if (chosen) Typeface.BOLD else Typeface.NORMAL)
                        background = box(look.palette.background,
                            if (chosen) look.palette.accent else look.palette.secondary, chosen)
                    }
                }
            })
        }

        // Each theme is a sample of itself.
        row(listOf("OLED", "Oscuro", "Sepia", "Claro").mapIndexed { index, name ->
            option(name) {
                store(relayout = false) { putInt("theme", index) }
            }.apply {
                val sample = ReaderPalette.at(index)
                contentDescription = "Tema $name"
                painters += { look ->
                    val chosen = look.theme == index
                    isSelected = chosen
                    setTextColor(sample.foreground)
                    setTypeface(null, if (chosen) Typeface.BOLD else Typeface.NORMAL)
                    background = box(sample.background, if (chosen) look.palette.accent else look.palette.secondary, chosen)
                }
            }
        })
        row(listOf(false, true).map { larger ->
            option(activity.getString(if (larger) R.string.reader_font_increase else R.string.reader_font_decrease)) {
                host.stepFont(larger)
                dialog.setTitle(title())
            }.apply {
                if (larger) textSize = 16f
                painters += { look ->
                    setTextColor(look.palette.foreground)
                    background = box(look.palette.background, look.palette.secondary, false)
                }
            }
        }).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12) }
        choice(R.string.reader_typeface, listOf(R.string.reader_serif, R.string.reader_sans),
            { if (it.serif) 0 else 1 }) { putBoolean("serif", it == 0) }
        choice(R.string.reader_spacing, listOf(R.string.reader_spacing_tight, R.string.reader_spacing_normal,
            R.string.reader_spacing_wide), { it.spacing }) { putInt("line_spacing", it) }
        choice(R.string.reader_margins, listOf(R.string.reader_margins_narrow, R.string.reader_margins_normal,
            R.string.reader_margins_wide), { it.margins }) { putInt("margins", it) }

        column.addView(caption(R.string.reader_brightness))
        val bar = SeekBar(activity).apply {
            max = 100
            contentDescription = activity.getString(R.string.reader_brightness)
            val stored = ReaderLook.read(activity).brightness
            progress = if (stored > 0f) (stored * 100).toInt() else 50
            painters += { look ->
                progressTintList = ColorStateList.valueOf(look.palette.accent)
                thumbTintList = ColorStateList.valueOf(look.palette.accent)
                alpha = if (look.brightness > 0f) 1f else .5f
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) store(relayout = false) {
                        putFloat("brightness", (value / 100f).coerceAtLeast(ReaderLook.MIN_BRIGHTNESS))
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        val automatic = option(activity.getString(R.string.reader_brightness_system)) {
            store(relayout = false) { putFloat("brightness", ReaderLook.SYSTEM_BRIGHTNESS) }
        }.apply {
            painters += { look ->
                val chosen = look.brightness <= 0f
                isSelected = chosen
                setTextColor(if (chosen) look.palette.accent else look.palette.foreground)
                background = box(look.palette.background,
                    if (chosen) look.palette.accent else look.palette.secondary, chosen)
            }
        }
        column.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(bar, LinearLayout.LayoutParams(0, dp(48), 2f))
            addView(automatic, LinearLayout.LayoutParams(0, -2, 1f))
        })
        column.addView(MaterialSwitch(activity).apply {
            setText(R.string.reader_volume_keys)
            textSize = 14f
            minHeight = dp(48)
            isChecked = ReaderLook.read(activity).volumeKeys
            // Its own colours are the app's dark ones, out of place on Sepia and Claro.
            painters += { look ->
                val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                fun tint(on: Int, off: Int) = android.content.res.ColorStateList(states, intArrayOf(on, off))
                setTextColor(look.palette.foreground)
                thumbTintList = tint(look.palette.background, look.palette.secondary)
                trackTintList = tint(look.palette.accent, look.palette.background)
                trackDecorationTintList = tint(look.palette.accent, look.palette.secondary)
            }
            setOnCheckedChangeListener { _, checked -> store(relayout = false) { putBoolean("volume_keys", checked) } }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        for (action in actions) {
            column.addView(option(action.label) { dialog.dismiss(); action.run() }.apply {
                painters += { look ->
                    setTextColor(look.palette.accent)
                    background = box(look.palette.background, look.palette.secondary, false)
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            column.addView(TextView(activity).apply {
                text = action.detail
                textSize = 12f
                setPadding(0, dp(4), 0, 0)
                painters += { setTextColor(it.palette.secondary) }
            })
        }

        val tallest = (activity.resources.displayMetrics.heightPixels * .5f).toInt()
        val scroll = object : ScrollView(activity) {
            // Never more than the dialog has left: past that, a small screen cut the last rows.
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val room = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) tallest
                    else minOf(tallest, View.MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(20))
            addView(column)
        }
        dialog = MaterialAlertDialogBuilder(activity).setTitle(title()).setView(scroll)
            .setBackgroundInsetTop(dp(16)).setBackgroundInsetBottom(dp(16))
            .setNegativeButton(R.string.reader_settings_done, null).create()
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        dialog.setOnShowListener { repaint() }
        dialog.show()
        return dialog
    }
}
