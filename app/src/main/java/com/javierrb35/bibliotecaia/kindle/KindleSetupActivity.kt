package com.javierrb35.bibliotecaia.kindle

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.javierrb35.bibliotecaia.R

/**
 * Asistente de «Enviar a Kindle» en cuatro pasos, pensado para alguien que
 * nunca lo ha configurado: qué es, dirección del Kindle, autorizar el correo
 * en Amazon y libro de prueba. Nada se guarda hasta terminar.
 */
class KindleSetupActivity : AppCompatActivity() {
    companion object {
        private const val STEPS = 4
        private const val STEP_DONE = 4
        fun start(context: Context) {
            context.startActivity(Intent(context, KindleSetupActivity::class.java))
        }
    }

    private var step = 0
    private var store = KindleRules.DEFAULT_STORE
    private var kindle = ""
    private var sender = ""
    private var approved = false
    private var testSent = false
    private var tested = false

    private lateinit var body: LinearLayout
    private lateinit var stepLabel: TextView
    private lateinit var stepBar: ProgressBar
    private lateinit var back: MaterialButton
    private lateinit var next: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = KindleSettings.current(this)
        if (savedInstanceState != null) {
            step = savedInstanceState.getInt("step")
            store = KindleRules.store(savedInstanceState.getString("store"))
            kindle = savedInstanceState.getString("kindle").orEmpty()
            sender = savedInstanceState.getString("sender").orEmpty()
            approved = savedInstanceState.getBoolean("approved")
            testSent = savedInstanceState.getBoolean("testSent")
            tested = savedInstanceState.getBoolean("tested")
        } else if (saved != null) {
            store = saved.store
            kindle = saved.kindle
            sender = saved.sender
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bia_background))
            setPadding(dp(20), dp(12), dp(20), dp(16))
        }
        root.addView(headerRow())
        stepLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.bia_text_secondary))
            setPadding(0, dp(8), 0, dp(4))
        }
        root.addView(stepLabel)
        stepBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = STEPS
            progressTintList = ColorStateList.valueOf(getColor(R.color.bia_accent))
        }
        root.addView(stepBar, LinearLayout.LayoutParams(-1, dp(6)))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(body)
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        back = button("Atrás", primary = false) { goBack() }
        next = button("Siguiente", primary = true) { goNext() }
        nav.addView(back, LinearLayout.LayoutParams(0, -2, 1f))
        nav.addView(next, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        root.addView(nav)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (step in 1 until STEP_DONE) goBack() else finish()
            }
        })
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("step", step)
        outState.putString("store", store)
        outState.putString("kindle", kindle)
        outState.putString("sender", sender)
        outState.putBoolean("approved", approved)
        outState.putBoolean("testSent", testSent)
        outState.putBoolean("tested", tested)
    }

    private fun goBack() {
        if (step == 0 || step == STEP_DONE) finish() else { step--; render() }
    }

    private fun goNext() {
        when (step) {
            1 -> when (val check = KindleRules.kindleAddress(kindle)) {
                is KindleRules.AddressCheck.Valid -> kindle = check.address
                is KindleRules.AddressCheck.Invalid -> { toast(check.reason); return }
            }
            2 -> {
                when (val check = KindleRules.senderAddress(sender)) {
                    is KindleRules.AddressCheck.Valid -> sender = check.address
                    is KindleRules.AddressCheck.Invalid -> { toast(check.reason); return }
                }
                if (!approved) { toast("Marca la casilla cuando hayas añadido tu correo en Amazon."); return }
            }
            3 -> { finishSetup(confirmed = tested); return }
            STEP_DONE -> { finish(); return }
        }
        step++
        render()
    }

    private fun finishSetup(confirmed: Boolean) {
        KindleSettings.save(this, kindle, sender, store, confirmed)
        step = STEP_DONE
        render()
    }

    private fun render() {
        body.removeAllViews()
        val inSteps = step < STEP_DONE
        stepLabel.text = if (inSteps) "Paso ${step + 1} de $STEPS" else "Configuración terminada"
        stepBar.progress = if (inSteps) step + 1 else STEPS
        back.text = if (step == 0) "Cancelar" else "Atrás"
        back.visibility = if (inSteps) android.view.View.VISIBLE else android.view.View.GONE
        next.isEnabled = true
        when (step) {
            0 -> renderIntro()
            1 -> renderKindleAddress()
            2 -> renderApproveSender()
            3 -> renderTest()
            else -> renderDone()
        }
    }

    // Paso 1
    private fun renderIntro() {
        title("Envía libros a tu Kindle")
        text("Con esta opción mandas cualquier libro EPUB de tu biblioteca a tu Kindle por wifi, sin cables.")
        text("Cómo funciona: la app prepara un correo con el libro adjunto y lo abre en tu aplicación de correo " +
            "(Gmail, Outlook…). Tú solo pulsas Enviar y, en unos minutos, el libro aparece en tu Kindle.")
        subtitle("Qué necesitas")
        bullets(
            "Tu Kindle registrado en tu cuenta de Amazon.",
            "Una aplicación de correo con tu cuenta configurada en este teléfono.",
            "Unos 3 minutos. Solo se hace una vez."
        )
        subtitle("¿En qué tienda de Amazon tienes tu cuenta?")
        text("La usamos para abrir directamente tu página de Amazon en los pasos siguientes.")
        val storeButton = button(storeLabel(), primary = false) {}
        storeButton.setOnClickListener {
            val labels = KindleRules.STORES.map { it.second }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Tienda de Amazon")
                .setSingleChoiceItems(labels, KindleRules.STORES.indexOfFirst { it.first == store }) { dialog, which ->
                    store = KindleRules.STORES[which].first
                    storeButton.text = storeLabel()
                    dialog.dismiss()
                }
                .show()
        }
        body.addView(storeButton, wide())
        if (!KindleSender.hasMailApp(this)) {
            warning("No encuentro ninguna aplicación de correo en este teléfono. Instala Gmail u Outlook e " +
                "inicia sesión antes de seguir; sin ella no se pueden enviar libros.")
        }
        next.text = "Empezar"
    }

    // Paso 2
    private fun renderKindleAddress() {
        title("La dirección de tu Kindle")
        text("Cada Kindle tiene su propia dirección de correo, que termina en @kindle.com. Vamos a buscarla:")
        numbered(
            "Pulsa «Abrir mi cuenta de Amazon» e inicia sesión si te lo pide.",
            "Entra en la pestaña «Preferencias».",
            "Abre «Configuración de documentos personales».",
            "En «Configuración del correo electrónico de Enviar a Kindle» verás tu Kindle y su dirección. Cópiala."
        )
        body.addView(button("Abrir mi cuenta de Amazon", primary = false) {
            openUrl(KindleRules.preferencesUrl(store))
        }, wide())
        hint("También la ves en el propio Kindle: Configuración › Tu cuenta › Correo electrónico de Send-to-Kindle.")
        subtitle("Pega aquí la dirección")
        val (layout, input) = field("Dirección del Kindle", "tunombre_abc123@kindle.com",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, kindle)
        layout.helperText = "Si pegas solo el nombre, añadiremos @kindle.com."
        input.addTextChangedListener(watcher { value ->
            kindle = value
            layout.error = null
        })
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { goNext(); true } else false
        }
        next.text = "Siguiente"
    }

    // Paso 3
    private fun renderApproveSender() {
        title("Autoriza tu correo en Amazon")
        text("Por seguridad, tu Kindle solo acepta libros que lleguen desde correos que tú hayas autorizado. " +
            "Hay que añadir a esa lista el correo con el que vas a enviar desde este teléfono.")
        subtitle("1. ¿Cuál es tu correo?")
        text("Es la cuenta de tu aplicación de correo, por ejemplo la de Gmail.")
        val (layout, input) = field("Tu correo", "nombre@gmail.com",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, sender)
        input.addTextChangedListener(watcher { value ->
            sender = value
            layout.error = null
        })
        body.addView(button("Copiar mi correo", primary = false) {
            when (val check = KindleRules.senderAddress(sender)) {
                is KindleRules.AddressCheck.Valid -> {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Correo", check.address))
                    toast("Copiado: ${check.address}")
                }
                is KindleRules.AddressCheck.Invalid -> layout.error = check.reason
            }
        }, wide())
        subtitle("2. Añádelo en Amazon")
        numbered(
            "Pulsa «Abrir Amazon» (la misma página del paso anterior, pestaña «Preferencias»).",
            "En «Configuración de documentos personales», baja hasta «Lista de direcciones de correo electrónico aprobadas para documentos personales».",
            "Pulsa «Añadir una nueva dirección de correo electrónico aprobada».",
            "Pega tu correo y pulsa «Añadir dirección»."
        )
        body.addView(button("Abrir Amazon", primary = false) {
            openUrl(KindleRules.preferencesUrl(store))
        }, wide())
        body.addView(button("Ver la ayuda de Amazon", primary = false) {
            openUrl(KindleRules.approvedSenderHelpUrl(store))
        }, wide())
        subtitle("3. Confírmalo")
        val check = CheckBox(this).apply {
            text = "Ya he añadido mi correo en Amazon"
            isChecked = approved
            textSize = 15f
            minHeight = dp(48)
            setTextColor(getColor(R.color.bia_text))
            buttonTintList = ColorStateList.valueOf(getColor(R.color.bia_accent))
            setOnCheckedChangeListener { _, checked -> approved = checked }
        }
        body.addView(check, wide())
        next.text = "Siguiente"
    }

    // Paso 4
    private fun renderTest() {
        title("Prueba que funciona")
        text("Vamos a mandar a $kindle un libro de prueba muy pequeño, creado ahora mismo.")
        numbered(
            "Pulsa «Enviar libro de prueba».",
            "Si te pregunta, elige tu aplicación de correo.",
            "Comprueba que el correo sale de $sender (el que autorizaste) y pulsa Enviar.",
            "Vuelve a esta pantalla."
        )
        body.addView(button("Enviar libro de prueba", primary = true) {
            if (KindleSender.sendTestBook(this, kindle)) {
                testSent = true
                render()
            }
        }, wide())
        if (testSent) {
            subtitle("¿Ha llegado?")
            text("Amazon suele tardar entre 1 y 10 minutos. Enciende el Kindle, conéctalo a la wifi y mira en la " +
                "Biblioteca un libro llamado «Prueba de Biblioteca IA».")
            hint("Si Amazon te manda un correo pidiendo que confirmes el envío, ábrelo y pulsa «Verificar solicitud».")
            body.addView(button("Sí, ya está en mi Kindle", primary = true) {
                tested = true
                finishSetup(confirmed = true)
            }, wide())
            body.addView(button("No ha llegado", primary = false) { troubleshoot() }, wide())
        }
        next.text = if (testSent) "Terminar sin confirmar" else "Saltar la prueba"
    }

    private fun troubleshoot() {
        AlertDialog.Builder(this)
            .setTitle("Si el libro no llega")
            .setMessage(
                "• Espera unos minutos más y, en el Kindle, pulsa «Sincronizar» (menú ⋮ o Configuración).\n\n" +
                "• Revisa tu correo (también Spam): Amazon puede pedirte que verifiques el envío.\n\n" +
                "• Comprueba que la dirección del Kindle es exactamente $kindle.\n\n" +
                "• Comprueba que el correo salió de $sender y que esa dirección está en la lista de Amazon " +
                "(si tienes varias cuentas en la app de correo, elige esa al enviar).")
            .setPositiveButton("Revisar dirección del Kindle") { _, _ -> step = 1; render() }
            .setNeutralButton("Revisar correo autorizado") { _, _ -> step = 2; render() }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun renderDone() {
        title("¡Listo!")
        val saved = KindleSettings.current(this)
        text("Tu Kindle está configurado. A partir de ahora, abre la ficha de cualquier libro EPUB y pulsa " +
            "«Enviar a Kindle».")
        if (saved != null) {
            bullets("Kindle: ${saved.kindle}", "Enviar desde: ${saved.sender}")
            if (!saved.tested) {
                warning("No has confirmado que el libro de prueba llegó. Si los libros no aparecen, " +
                    "vuelve a este asistente desde Ajustes.")
            }
        }
        hint("Amazon solo acepta EPUB por correo (no MOBI) y un máximo de 50 MB por envío; Gmail limita los adjuntos a 25 MB.")
        next.text = "Cerrar"
    }

    // --- Vistas ---

    private fun headerRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = "‹"
            textSize = 30f
            gravity = Gravity.CENTER
            contentDescription = "Volver"
            setTextColor(getColor(R.color.bia_accent))
            setBackgroundResource(R.drawable.bg_premium_note)
            isClickable = true
            isFocusable = true
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        row.addView(TextView(this).apply {
            text = "Enviar a Kindle"
            textSize = 20f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(getColor(R.color.bia_text))
            setPadding(dp(12), 0, 0, 0)
        })
        return row
    }

    private fun title(value: String) = body.addView(TextView(this).apply {
        text = value
        textSize = 22f
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(getColor(R.color.bia_text))
        setPadding(0, dp(18), 0, dp(6))
    })

    private fun subtitle(value: String) = body.addView(TextView(this).apply {
        text = value
        textSize = 15f
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(getColor(R.color.bia_accent))
        setPadding(0, dp(18), 0, dp(4))
    })

    private fun text(value: String) = body.addView(TextView(this).apply {
        text = value
        textSize = 15f
        setLineSpacing(0f, 1.15f)
        setTextColor(getColor(R.color.bia_text))
        setPadding(0, dp(6), 0, dp(6))
    })

    private fun hint(value: String) = body.addView(TextView(this).apply {
        text = value
        textSize = 13f
        setTextColor(getColor(R.color.bia_text_secondary))
        setPadding(0, dp(8), 0, dp(8))
    })

    private fun warning(value: String) = body.addView(TextView(this).apply {
        text = "⚠ $value"
        textSize = 14f
        setTextColor(getColor(R.color.bia_text))
        setBackgroundResource(R.drawable.bg_premium_note)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }, wide())

    private fun bullets(vararg items: String) = text(items.joinToString("\n") { "•  $it" })

    private fun numbered(vararg items: String) =
        text(items.mapIndexed { i, item -> "${i + 1}.  $item" }.joinToString("\n\n"))

    private fun field(label: String, placeholder: String, type: Int, value: String):
        Pair<TextInputLayout, TextInputEditText> {
        val layout = TextInputLayout(this).apply {
            hint = label
            placeholderText = placeholder
        }
        val input = TextInputEditText(layout.context).apply {
            inputType = type
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine()
            setText(value)
            setTextColor(getColor(R.color.bia_text))
        }
        layout.addView(input)
        body.addView(layout, wide())
        return layout to input
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = MaterialButton(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        minHeight = dp(52)
        cornerRadius = dp(15)
        backgroundTintList = ColorStateList.valueOf(
            getColor(if (primary) R.color.bia_accent else R.color.bia_surface_high))
        setTextColor(getColor(if (primary) R.color.bia_background else R.color.bia_text))
        setOnClickListener { onClick() }
    }

    private fun wide() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }

    private fun watcher(onChange: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) = onChange(s?.toString().orEmpty())
    }

    private fun storeLabel() = "Tienda: " + (KindleRules.STORES.firstOrNull { it.first == store }?.second ?: store)

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast("No hay navegador para abrir Amazon.")
        }
    }

    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
