package com.cortesdirectos

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/** La única pantalla: cortes, video, revisar y cortar. */
class MainActivity : Activity() {

    private lateinit var textoCortes: EditText
    private lateinit var resumen: TextView
    private lateinit var nombreVideo: TextView
    private lateinit var botonCortar: Button

    private var video: Uri? = null
    private var duracionVideo: Long? = null
    private var estabaTrabajando = false

    override fun onCreate(guardado: Bundle?) {
        super.onCreate(guardado)
        setContentView(R.layout.pantalla)
        textoCortes = findViewById(R.id.textoCortes)
        resumen = findViewById(R.id.resumen)
        nombreVideo = findViewById(R.id.nombreVideo)
        botonCortar = findViewById(R.id.botonCortar)

        findViewById<Button>(R.id.botonAbrirCortes).setOnClickListener { elegir("*/*", PEDIR_CORTES) }
        findViewById<Button>(R.id.botonElegirVideo).setOnClickListener { elegir("video/*", PEDIR_VIDEO) }
        findViewById<Button>(R.id.botonCancelar).setOnClickListener {
            startService(ServicioCorte.intentCancelar(this))
        }
        botonCortar.setOnClickListener { cortar() }
        textoCortes.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) = revisar()
        })

        guardado?.getString("video")?.let { usarVideo(Uri.parse(it)) }
        revisar()
    }

    override fun onSaveInstanceState(salida: Bundle) {
        super.onSaveInstanceState(salida)
        video?.let { salida.putString("video", it.toString()) }
    }

    override fun onStart() {
        super.onStart()
        Progreso.alCambiar = ::mostrar
        mostrar(Progreso.estado)
    }

    override fun onStop() {
        Progreso.alCambiar = null
        super.onStop()
    }

    private fun elegir(tipo: String, codigo: Int) {
        val pedir = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(tipo)
        startActivityForResult(pedir, codigo)
    }

    override fun onActivityResult(codigo: Int, respuesta: Int, datos: Intent?) {
        super.onActivityResult(codigo, respuesta, datos)
        val uri = datos?.data ?: return
        if (respuesta != RESULT_OK) return
        if (codigo == PEDIR_VIDEO) {
            // Guardar el permiso, para poder leer el video aunque se cierre la pantalla.
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            usarVideo(uri)
        } else {
            leerArchivoDeCortes(uri)
        }
    }

    private fun leerArchivoDeCortes(uri: Uri) {
        val bytes = runCatching {
            contentResolver.openInputStream(uri)!!.use { entrada ->
                val memoria = ByteArray(200_001)
                var leidos = 0
                while (leidos < memoria.size) {
                    val n = entrada.read(memoria, leidos, memoria.size - leidos)
                    if (n < 0) break
                    leidos += n
                }
                memoria.copyOf(leidos)
            }
        }.getOrNull()
        when {
            bytes == null -> avisar("No pude abrir ese archivo.")
            bytes.size > 200_000 || bytes.contains(0) -> avisar("Ese archivo no es de texto. Elige el de los cortes.")
            else -> textoCortes.setText(String(bytes))
        }
    }

    fun usarVideo(uri: Uri) {
        video = uri
        duracionVideo = null
        nombreVideo.text = "Leyendo el video…"
        revisar()
        thread {
            val nombre = runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment ?: "Video"
            val duracion = runCatching {
                val lector = MediaMetadataRetriever()
                try {
                    lector.setDataSource(this, uri)
                    lector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()?.times(1000)
                } finally {
                    lector.release()
                }
            }.getOrNull()
            runOnUiThread {
                if (video == uri) {
                    duracionVideo = duracion
                    nombreVideo.text =
                        if (duracion != null) "$nombre\nDura ${comoReloj(duracion)}"
                        else "No pude leer «$nombre». Elige otro video."
                    revisar()
                }
            }
        }
    }

    /** Comprueba los cortes y activa el botón solo si todo está bien. */
    private fun revisar() {
        val archivo = leerCortes(textoCortes.text.toString())
        val problemas = archivo.errores.toMutableList()
        duracionVideo?.let { duracion ->
            cortesFueraDelVideo(archivo.cortes, duracion).forEach {
                problemas += "${comoReloj(it.inicio)} - ${comoReloj(it.fin)} se sale del video. ¿Es el directo correcto?"
            }
        }
        resumen.text = when {
            textoCortes.text.isBlank() -> "Aquí verás la lista de partes antes de cortar."
            problemas.isNotEmpty() -> "Hay que corregir esto:\n\n" + problemas.joinToString("\n")
            archivo.cortes.isEmpty() -> "No encontré cortes. Deben ser así:\n0:03:22 - 0:04:21 | Descripción"
            else -> listaDePartes(archivo)
        }
        botonCortar.isEnabled = problemas.isEmpty() && archivo.cortes.isNotEmpty() &&
            duracionVideo != null && Progreso.estado !is Estado.Trabajando
    }

    private fun listaDePartes(archivo: ArchivoDeCortes): String = buildString {
        append("${archivo.cortes.size} partes · unos ${comoReloj(archivo.duracion)} en total\n")
        var capitulo = ""
        for (corte in archivo.cortes) {
            if (corte.capitulo != capitulo) {
                capitulo = corte.capitulo
                append("\n$capitulo\n")
            }
            append("  ${comoReloj(corte.inicio)} - ${comoReloj(corte.fin)}  ${corte.descripcion}\n")
        }
    }.trim()

    private fun cortar() {
        val elegido = video ?: return
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        startForegroundService(ServicioCorte.intentCortar(this, elegido, textoCortes.text.toString()))
    }

    private fun mostrar(estado: Estado) {
        val trabajando = estado as? Estado.Trabajando
        findViewById<View>(R.id.panelAvance).visibility = if (trabajando != null) View.VISIBLE else View.GONE
        botonCortar.visibility = if (trabajando != null) View.GONE else View.VISIBLE
        if (trabajando != null) {
            findViewById<ProgressBar>(R.id.barra).progress = trabajando.porcentaje
            findViewById<TextView>(R.id.textoAvance).text = "${trabajando.texto()}\n${trabajando.descripcion}"
        }

        val listo = estado as? Estado.Listo
        findViewById<View>(R.id.panelListo).visibility = if (listo != null) View.VISIBLE else View.GONE
        if (listo != null) {
            val adelanto = "%.1f".format(listo.resultado.mayorAdelanto / SEGUNDO.toDouble())
            findViewById<TextView>(R.id.textoListo).text =
                "¡Listo! Tu video dura ${comoReloj(listo.resultado.duracion)}.\n" +
                    "Está en la galería, carpeta Movies/Cortes.\n" +
                    "Tardó ${comoReloj(listo.segundos * SEGUNDO)}. El corte que más se adelantó: $adelanto s."
            val capitulos = textoDeCapitulos(listo.resultado.capitulos)
            findViewById<TextView>(R.id.capitulos).text = capitulos
            findViewById<Button>(R.id.botonCopiar).setOnClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Capítulos", capitulos))
                avisar("Capítulos copiados")
            }
            findViewById<Button>(R.id.botonVer).setOnClickListener {
                val ver = Intent(Intent.ACTION_VIEW).setDataAndType(listo.video, "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { startActivity(ver) }.onFailure { avisar("Ábrelo desde tu galería.") }
            }
        }

        val fallo = findViewById<TextView>(R.id.textoFallo)
        fallo.visibility = if (estado is Estado.Fallo) View.VISIBLE else View.GONE
        if (estado is Estado.Fallo) fallo.text = estado.mensaje
        revisar()

        if (estabaTrabajando && listo != null) {
            // Al terminar, bajar sola hasta el resultado.
            val deslizador = findViewById<ScrollView>(R.id.deslizador)
            deslizador.post { deslizador.smoothScrollTo(0, findViewById<View>(R.id.panelListo).top) }
        }
        estabaTrabajando = trabajando != null
    }

    private fun avisar(texto: String) = Toast.makeText(this, texto, Toast.LENGTH_LONG).show()

    private companion object {
        const val PEDIR_CORTES = 1
        const val PEDIR_VIDEO = 2
    }
}
