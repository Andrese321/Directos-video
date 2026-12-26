package com.cortesdirectos

import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** El apartado de un video en la pantalla: sus cortes y su directo. Su diseño está en res/layout/video.xml. */
class BloqueVideo(val vista: View) {
    val textoCortes: EditText = vista.findViewById(R.id.textoCortes)
    val nombreVideo: TextView = vista.findViewById(R.id.nombreVideo)
    val botonAbrirCortes: Button = vista.findViewById(R.id.botonAbrirCortes)
    val botonElegirVideo: Button = vista.findViewById(R.id.botonElegirVideo)
    val botonQuitar: Button = vista.findViewById(R.id.botonQuitarVideo)

    var video: Uri? = null
    var duracion: Long? = null

    val texto: String get() = textoCortes.text.toString()

    fun alCambiarTexto(hacer: () -> Unit) {
        textoCortes.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) = hacer()
        })
    }

    /** Con un solo video los títulos son los de siempre; con varios, dicen de cuál son. */
    fun titular(numero: Int, hayVarios: Boolean) {
        val cual = if (hayVarios) " del video $numero" else ""
        vista.findViewById<TextView>(R.id.tituloCortes).text = "1. Los cortes$cual"
        vista.findViewById<TextView>(R.id.tituloDirecto).text = if (hayVarios) "2. El directo$cual" else "2. El directo"
        botonQuitar.text = "Quitar el video $numero"
        botonQuitar.visibility = if (hayVarios) View.VISIBLE else View.GONE
    }
}
