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
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/** Una canción de fondo elegida por la persona. */
private data class Cancion(val uri: Uri, val nombre: String, val duracion: Long)

/** La única pantalla: cortes, video, revisar y cortar. */
class MainActivity : Activity() {

    private lateinit var textoCortes: EditText
    private lateinit var resumen: TextView
    private lateinit var nombreVideo: TextView
    private lateinit var botonCortar: Button

    private lateinit var transiciones: Switch
    private lateinit var volumen: SeekBar

    private var video: Uri? = null
    private val canciones = mutableListOf<Cancion>()
    private var duracionVideo: Long? = null
    private var estabaTrabajando = false

    override fun onCreate(guardado: Bundle?) {
        super.onCreate(guardado)
        setContentView(R.layout.pantalla)
        textoCortes = findViewById(R.id.textoCortes)
        resumen = findViewById(R.id.resumen)
        nombreVideo = findViewById(R.id.nombreVideo)
        botonCortar = findViewById(R.id.botonCortar)

        transiciones = findViewById(R.id.transiciones)
        volumen = findViewById(R.id.volumen)

        findViewById<Button>(R.id.botonAbrirCortes).setOnClickListener { elegir("*/*", PEDIR_CORTES) }
        findViewById<Button>(R.id.botonElegirVideo).setOnClickListener { elegir("video/*", PEDIR_VIDEO) }
        findViewById<Button>(R.id.botonAgregarCanciones).setOnClickListener { elegir("audio/*", PEDIR_CANCIONES) }
        findViewById<Button>(R.id.botonAlAzar).setOnClickListener {
            if (carpetaGuardada() == null) elegirCarpeta() else ponerCancionesAlAzar()
        }
        findViewById<Button>(R.id.botonCambiarCarpeta).setOnClickListener { elegirCarpeta() }
        findViewById<Button>(R.id.botonQuitarCanciones).setOnClickListener {
            canciones.clear()
            revisar()
        }
        transiciones.setOnCheckedChangeListener { _, _ -> revisar() }
        volumen.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(barra: SeekBar?, valor: Int, tocada: Boolean) = revisar()
            override fun onStartTrackingTouch(barra: SeekBar?) = Unit
            override fun onStopTrackingTouch(barra: SeekBar?) = Unit
        })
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
        guardado?.getStringArrayList("canciones")?.let { lista -> agregarCanciones(lista.map(Uri::parse)) }
        revisar()
    }

    override fun onSaveInstanceState(salida: Bundle) {
        super.onSaveInstanceState(salida)
        video?.let { salida.putString("video", it.toString()) }
        salida.putStringArrayList("canciones", ArrayList(canciones.map { it.uri.toString() }))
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
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, codigo == PEDIR_CANCIONES)
        startActivityForResult(pedir, codigo)
    }

    override fun onActivityResult(codigo: Int, respuesta: Int, datos: Intent?) {
        super.onActivityResult(codigo, respuesta, datos)
        if (respuesta != RESULT_OK || datos == null) return
        if (codigo == PEDIR_CARPETA) {
            val carpeta = datos.data ?: return
            // Se guarda el permiso y la carpeta: solo hay que elegirla una vez.
            contentResolver.takePersistableUriPermission(carpeta, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            getPreferences(MODE_PRIVATE).edit().putString("carpeta", carpeta.toString()).apply()
            ponerCancionesAlAzar()
            return
        }
        if (codigo == PEDIR_CANCIONES) {
            // Si eliges varias llegan en clipData; si eliges una, en data.
            val elegidas = datos.clipData?.let { lista -> List(lista.itemCount) { lista.getItemAt(it).uri } } ?: listOfNotNull(datos.data)
            elegidas.forEach { uri ->
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            agregarCanciones(elegidas)
            return
        }
        val uri = datos.data ?: return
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
            val nombre = nombreDe(uri)
            val duracion = duracionDe(uri)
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

    /** Añade canciones al final de la lista, en el orden en que llegan. */
    fun agregarCanciones(uris: List<Uri>) {
        thread {
            val leidas = uris.map { Cancion(it, nombreDe(it), duracionDe(it) ?: 0) }
            runOnUiThread {
                canciones += leidas.filter { it.duracion > 0 }
                leidas.filter { it.duracion <= 0 }.forEach { avisar("No pude leer «${it.nombre}».") }
                revisar()
            }
        }
    }

    /** La carpeta de música elegida, si todavía hay permiso para leerla. */
    private fun carpetaGuardada(): Uri? {
        val carpeta = getPreferences(MODE_PRIVATE).getString("carpeta", null)?.let(Uri::parse) ?: return null
        return carpeta.takeIf { contentResolver.persistedUriPermissions.any { permiso -> permiso.uri == carpeta && permiso.isReadPermission } }
    }

    private fun elegirCarpeta() {
        val musica = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Music")
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, musica), PEDIR_CARPETA
        )
    }

    /** Cambia la lista por canciones al azar de la carpeta, las justas para cubrir el video. */
    private fun ponerCancionesAlAzar() {
        val carpeta = carpetaGuardada() ?: return
        val total = leerCortes(textoCortes.text.toString()).duracion
        if (total == 0L) {
            avisar("Pega primero los cortes, para saber cuánta música hace falta.")
            return
        }
        val boton = findViewById<Button>(R.id.botonAlAzar)
        boton.isEnabled = false
        thread {
            val todas = runCatching { cancionesDe(carpeta) }.getOrDefault(emptyList())
            val escogidas = escogerCanciones(todas.shuffled(), total) { duracionDe(it.first) }
                .map { (cancion, duracion) -> Cancion(cancion.first, cancion.second, duracion) }
            runOnUiThread {
                boton.isEnabled = true
                if (escogidas.isEmpty()) {
                    avisar("No encontré canciones en esa carpeta.")
                } else {
                    canciones.clear()
                    canciones += escogidas
                }
                revisar()
            }
        }
    }

    /** Todas las canciones de una carpeta y de las que tenga dentro: dirección y nombre. */
    private fun cancionesDe(carpeta: Uri): List<Pair<Uri, String>> {
        val encontradas = mutableListOf<Pair<Uri, String>>()
        val pendientes = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(carpeta)))
        val columnas = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        while (pendientes.isNotEmpty()) {
            val hijos = DocumentsContract.buildChildDocumentsUriUsingTree(carpeta, pendientes.removeFirst())
            contentResolver.query(hijos, columnas, null, null, null)?.use { fila ->
                while (fila.moveToNext()) {
                    val id = fila.getString(0)
                    val tipo = fila.getString(2).orEmpty()
                    if (tipo == DocumentsContract.Document.MIME_TYPE_DIR) pendientes += id
                    else if (tipo.startsWith("audio/")) {
                        encontradas += DocumentsContract.buildDocumentUriUsingTree(carpeta, id) to fila.getString(1).orEmpty()
                    }
                }
            }
        }
        return encontradas
    }

    private fun nombreDe(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "Sin nombre"

    private fun duracionDe(uri: Uri): Long? = runCatching {
        val lector = MediaMetadataRetriever()
        try {
            lector.setDataSource(this, uri)
            lector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()?.times(1000)
        } finally {
            lector.release()
        }
    }.getOrNull()

    private fun opciones() = Opciones(transiciones.isChecked, canciones.map { it.uri.toString() }, volumen.progress)

    /** Dice qué canciones hay y si alcanzan para todo el video. */
    private fun textoDeMusica(duracionFinal: Long): String {
        if (canciones.isEmpty()) return "Sin música. La app puede elegir canciones al azar de una carpeta, o puedes añadirlas tú una a una."
        val lista = canciones.mapIndexed { i, c -> "${i + 1}. ${c.nombre} (${comoReloj(c.duracion)})" }.joinToString("\n")
        val total = canciones.sumOf { it.duracion }
        val alcanza = when {
            duracionFinal == 0L -> "Duran ${comoReloj(total)}."
            total >= duracionFinal -> "Duran ${comoReloj(total)}: cubren todo el video."
            else -> "Duran ${comoReloj(total)}. Faltan ${comoReloj(duracionFinal - total)} para cubrir el video: " +
                "añade más, o se repetirán desde la primera."
        }
        return "$lista\n\n$alcanza"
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
        val hayMusica = canciones.isNotEmpty()
        val hayCarpeta = carpetaGuardada() != null
        findViewById<Button>(R.id.botonAlAzar).text = when {
            !hayCarpeta -> "Elegir mi carpeta de música"
            hayMusica -> "Cambiar por otras al azar de mi carpeta"
            else -> "Poner canciones al azar de mi carpeta"
        }
        findViewById<View>(R.id.botonCambiarCarpeta).visibility = if (hayCarpeta) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.listaCanciones).text = textoDeMusica(archivo.duracion)
        findViewById<View>(R.id.panelVolumen).visibility = if (hayMusica) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.textoVolumen).text = "Volumen de la música: ${volumen.progress} %"
        findViewById<TextView>(R.id.explicacionModo).text =
            if (opciones().soloCopiar) "Modo rápido: suele tardar menos de dos minutos, pero cada parte puede empezar unos segundos antes."
            else "Los cortes quedan exactos. Tarda más, porque hay que crear el video de nuevo."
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
        startForegroundService(ServicioCorte.intentCortar(this, elegido, textoCortes.text.toString(), opciones()))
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
            val exactitud = listo.resultado.mayorAdelanto?.let {
                "El corte que más se adelantó: ${"%.1f".format(it / SEGUNDO.toDouble())} s."
            } ?: "Los cortes son exactos."
            findViewById<TextView>(R.id.textoListo).text =
                "¡Listo! Tu video dura ${comoReloj(listo.resultado.duracion)}.\n" +
                    "Está en la galería, carpeta Movies/Cortes.\n" +
                    "Tardó ${comoReloj(listo.segundos * SEGUNDO)}. $exactitud"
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
        const val PEDIR_CANCIONES = 3
        const val PEDIR_CARPETA = 4
    }
}
