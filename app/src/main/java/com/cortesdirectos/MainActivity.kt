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
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/** Una canción de fondo elegida por la persona. */
/** La intro o la outro. Se recuerda para los próximos videos. */
private data class Extra(val uri: Uri, val nombre: String, val duracion: Long)

private data class Cancion(val uri: Uri, val nombre: String, val duracion: Long)

/** La única pantalla: cortes, video, revisar y cortar. */
class MainActivity : Activity() {

    private lateinit var resumen: TextView
    private lateinit var botonCortar: Button

    private lateinit var transiciones: Switch
    private lateinit var volumen: SeekBar

    private val bloques = mutableListOf<BloqueVideo>() // casi siempre uno solo
    private val canciones = mutableListOf<Cancion>()
    private var intro: Extra? = null
    private var outro: Extra? = null
    private var estabaTrabajando = false

    override fun onCreate(guardado: Bundle?) {
        super.onCreate(guardado)
        setContentView(R.layout.pantalla)
        resumen = findViewById(R.id.resumen)
        botonCortar = findViewById(R.id.botonCortar)

        transiciones = findViewById(R.id.transiciones)
        volumen = findViewById(R.id.volumen)

        findViewById<Button>(R.id.botonOtroVideo).setOnClickListener {
            agregarBloque()
            revisar()
        }
        findViewById<Button>(R.id.botonAgregarCanciones).setOnClickListener { elegir("audio/*", PEDIR_CANCIONES) }
        findViewById<Button>(R.id.botonAlAzar).setOnClickListener {
            if (carpetaGuardada() == null) elegirCarpeta() else ponerCancionesAlAzar()
        }
        findViewById<Button>(R.id.botonCambiarCarpeta).setOnClickListener { elegirCarpeta() }
        findViewById<Button>(R.id.botonQuitarCanciones).setOnClickListener {
            canciones.clear()
            revisar()
        }
        findViewById<Button>(R.id.botonIntro).setOnClickListener { elegir("video/*", PEDIR_INTRO) }
        findViewById<Button>(R.id.botonOutro).setOnClickListener { elegir("video/*", PEDIR_OUTRO) }
        findViewById<Button>(R.id.botonQuitarIntro).setOnClickListener { ponerExtra(null, esIntro = true) }
        findViewById<Button>(R.id.botonQuitarOutro).setOnClickListener { ponerExtra(null, esIntro = false) }
        val recordados = getPreferences(MODE_PRIVATE)
        recordados.getString("intro", null)?.let { ponerExtra(Uri.parse(it), esIntro = true) }
        recordados.getString("outro", null)?.let { ponerExtra(Uri.parse(it), esIntro = false) }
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

        // Al girar el teléfono, Android crea la pantalla de nuevo: se recupera lo que había.
        val textos = guardado?.getStringArrayList("textos") ?: arrayListOf("")
        val videos = guardado?.getStringArrayList("videos") ?: arrayListOf("")
        textos.forEachIndexed { i, texto ->
            agregarBloque().textoCortes.setText(texto)
            if (videos[i].isNotEmpty()) usarVideo(Uri.parse(videos[i]), i)
        }
        guardado?.getStringArrayList("canciones")?.let { lista -> agregarCanciones(lista.map(Uri::parse)) }
        revisar()
    }

    override fun onSaveInstanceState(salida: Bundle) {
        super.onSaveInstanceState(salida)
        salida.putStringArrayList("textos", ArrayList(bloques.map { it.texto }))
        salida.putStringArrayList("videos", ArrayList(bloques.map { it.video?.toString().orEmpty() }))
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

    /** Añade a la pantalla el apartado de otro video. */
    private fun agregarBloque(): BloqueVideo {
        val lista = findViewById<ViewGroup>(R.id.videos)
        val bloque = BloqueVideo(layoutInflater.inflate(R.layout.video, lista, false))
        lista.addView(bloque.vista)
        bloques += bloque
        bloque.botonAbrirCortes.setOnClickListener { elegir("*/*", PEDIR_CORTES + 10 * bloques.indexOf(bloque)) }
        bloque.botonElegirVideo.setOnClickListener { elegir("video/*", PEDIR_VIDEO + 10 * bloques.indexOf(bloque)) }
        bloque.botonQuitar.setOnClickListener {
            lista.removeView(bloque.vista)
            bloques -= bloque
            revisar()
        }
        bloque.alCambiarTexto(::revisar)
        return bloque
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
        if (codigo == PEDIR_INTRO || codigo == PEDIR_OUTRO) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            ponerExtra(uri, codigo == PEDIR_INTRO)
            return
        }
        // El código lleva dentro para qué video era: 2 es el primero, 12 el segundo...
        val indice = codigo / 10
        if (indice !in bloques.indices) return
        if (codigo % 10 == PEDIR_VIDEO) {
            // Guardar el permiso, para poder leer el video aunque se cierre la pantalla.
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            usarVideo(uri, indice)
        } else {
            leerArchivoDeCortes(uri, bloques[indice])
        }
    }

    private fun leerArchivoDeCortes(uri: Uri, bloque: BloqueVideo) {
        val bytes = runCatching {
            contentResolver.openInputStream(uri)!!.use { entrada ->
                val memoria = ByteArray(50_001)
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
            bytes.size > 50_000 || bytes.contains(0) -> avisar("Ese archivo no es de texto. Elige el de los cortes.")
            else -> bloque.textoCortes.setText(String(bytes))
        }
    }

    fun usarVideo(uri: Uri, indice: Int = 0) {
        val bloque = bloques[indice]
        bloque.video = uri
        bloque.duracion = null
        bloque.nombreVideo.text = "Leyendo el video…"
        revisar()
        thread {
            val nombre = nombreDe(this, uri)
            val duracion = duracionDe(uri)
            runOnUiThread {
                if (bloque.video == uri) {
                    bloque.duracion = duracion
                    bloque.nombreVideo.text =
                        if (duracion != null) "$nombre\nDura ${comoReloj(duracion)}"
                        else "No pude leer «$nombre». Elige otro video."
                    revisar()
                }
            }
        }
    }

    /** Pone, cambia o quita (con null) la intro o la outro, y lo recuerda para la próxima vez. */
    fun ponerExtra(uri: Uri?, esIntro: Boolean) {
        val clave = if (esIntro) "intro" else "outro"
        thread {
            val duracion = uri?.let(::duracionDe) ?: 0
            val extra = if (uri != null && duracion > 0) Extra(uri, nombreDe(this, uri), duracion) else null
            runOnUiThread {
                if (uri != null && extra == null) avisar("No pude abrir la $clave. Elígela otra vez.")
                if (esIntro) intro = extra else outro = extra
                getPreferences(MODE_PRIVATE).edit().putString(clave, extra?.uri?.toString()).apply()
                revisar()
            }
        }
    }

    /** Lo que dura el video sin contar la intro ni la outro. */
    private fun duracionDelCuerpo(): Long =
        if (usaVideoEntero()) bloques[0].duracion ?: 0 else leerVarios(bloques.map { it.texto }).duracion

    /** Si no hay cortes, se usa el video entero. */
    private fun usaVideoEntero() = bloques.size == 1 && bloques[0].texto.isBlank()

    /** Añade canciones al final de la lista, en el orden en que llegan. */
    fun agregarCanciones(uris: List<Uri>) {
        thread {
            val leidas = uris.map { Cancion(it, nombreDe(this, it), duracionDe(it) ?: 0) }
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
        val total = duracionDelCuerpo()
        if (total == 0L) {
            avisar("Pon primero los cortes o el video, para saber cuánta música hace falta.")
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

    private fun duracionDe(uri: Uri): Long? = runCatching {
        val lector = MediaMetadataRetriever()
        try {
            lector.setDataSource(this, uri)
            lector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()?.times(1000)
        } finally {
            lector.release()
        }
    }.getOrNull()

    private fun opciones() = Opciones(
        transiciones.isChecked, canciones.map { it.uri.toString() }, volumen.progress, intro?.uri?.toString(), outro?.uri?.toString()
    )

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
        val hayVarios = bloques.size > 1
        bloques.forEachIndexed { i, bloque -> bloque.titular(i + 1, hayVarios) }
        val archivo = leerVarios(bloques.map { it.texto })
        val problemas = archivo.errores.toMutableList()
        bloques.forEachIndexed { i, bloque ->
            val cual = if (hayVarios) "video ${i + 1}" else "video"
            val suyos = archivo.cortes.filter { it.video == i }
            bloque.duracion?.let { duracion ->
                cortesFueraDelVideo(suyos, duracion).forEach {
                    problemas += "${comoReloj(it.inicio)} - ${comoReloj(it.fin)} se sale del $cual. ¿Es el directo correcto?"
                }
            }
            if (hayVarios && suyos.isEmpty()) problemas += "Faltan los cortes del $cual."
            if (hayVarios && bloque.video == null) problemas += "Falta elegir el directo del $cual."
        }
        val entero = usaVideoEntero()
        val hayAlgoQueHacer = intro != null || outro != null || canciones.isNotEmpty()
        resumen.text = when {
            entero && bloques[0].duracion == null -> "Aquí verás la lista de partes antes de cortar."
            entero && !hayAlgoQueHacer -> "Pega los cortes. O, para usar el video entero, elige una intro, una outro o música que ponerle."
            entero -> "Se usará el video entero.\n\n" + conExtras("Tu video · ${comoReloj(duracionDelCuerpo())}")
            bloques.all { it.texto.isBlank() } -> "Aquí verás la lista de partes antes de cortar."
            problemas.isNotEmpty() -> "Hay que corregir esto:\n\n" + problemas.joinToString("\n")
            archivo.cortes.isEmpty() -> "No encontré cortes. Deben ser así:\n0:03:22 - 0:04:21 | Descripción"
            else -> conExtras(listaDePartes(archivo))
        }
        val hayMusica = canciones.isNotEmpty()
        val hayCarpeta = carpetaGuardada() != null
        findViewById<Button>(R.id.botonAlAzar).text = when {
            !hayCarpeta -> "Elegir mi carpeta de música"
            hayMusica -> "Cambiar por otras al azar de mi carpeta"
            else -> "Poner canciones al azar de mi carpeta"
        }
        findViewById<View>(R.id.botonCambiarCarpeta).visibility = if (hayCarpeta) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.listaCanciones).text = textoDeMusica(duracionDelCuerpo())
        findViewById<View>(R.id.panelVolumen).visibility = if (hayMusica) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.textoVolumen).text = "Volumen de la música: ${volumen.progress} %"
        findViewById<TextView>(R.id.explicacionModo).text =
            if (entero) "Tu video no se vuelve a comprimir: casi siempre se copia tal cual, sin perder calidad, y tarda poco."
            else if (opciones().soloCopiar(bloques.size)) "Modo rápido: suele tardar menos de dos minutos, pero cada parte puede empezar unos segundos antes."
            else "Los cortes quedan exactos. Tarda más, porque hay que crear el video de nuevo."
        mostrarExtra(intro, "intro", R.id.textoIntro, R.id.botonIntro, R.id.botonQuitarIntro)
        mostrarExtra(outro, "outro", R.id.textoOutro, R.id.botonOutro, R.id.botonQuitarOutro)
        botonCortar.text = if (entero) "Crear el video" else "Cortar"
        botonCortar.isEnabled = problemas.isEmpty() && (archivo.cortes.isNotEmpty() || entero && hayAlgoQueHacer) &&
            bloques.all { it.duracion != null } && Progreso.estado !is Estado.Trabajando
    }

    private fun mostrarExtra(extra: Extra?, cual: String, texto: Int, boton: Int, quitar: Int) {
        findViewById<TextView>(texto).text =
            if (extra == null) "Sin $cual." else "${cual.replaceFirstChar { it.uppercase() }}: ${extra.nombre} (${comoReloj(extra.duracion)})"
        findViewById<Button>(boton).text = if (extra == null) "Elegir una $cual" else "Cambiar la $cual"
        findViewById<View>(quitar).visibility = if (extra == null) View.GONE else View.VISIBLE
    }

    /** Añade la intro y la outro a la lista que se revisa antes de cortar. */
    private fun conExtras(lista: String): String = listOfNotNull(
        intro?.let { "INTRO · ${comoReloj(it.duracion)}" }, lista, outro?.let { "OUTRO · ${comoReloj(it.duracion)}" }
    ).joinToString("\n\n")

    private fun listaDePartes(archivo: ArchivoDeCortes): String = buildString {
        append("${archivo.cortes.size} partes · unos ${comoReloj(archivo.duracion)} en total\n")
        var capitulo = ""
        var video = -1
        for (corte in archivo.cortes) {
            if (bloques.size > 1 && corte.video != video) {
                video = corte.video
                capitulo = ""
                append("\nVIDEO ${video + 1}\n")
            }
            if (corte.capitulo != capitulo) {
                capitulo = corte.capitulo
                append("\n$capitulo\n")
            }
            append("  ${comoReloj(corte.inicio)} - ${comoReloj(corte.fin)}  ${corte.descripcion}\n")
        }
    }.trim()

    private fun cortar() {
        val videos = bloques.map { it.video ?: return }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        startForegroundService(ServicioCorte.intentCortar(this, videos, bloques.map { it.texto }, opciones()))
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
            } ?: if (usaVideoEntero()) "" else "Los cortes son exactos."
            findViewById<TextView>(R.id.textoListo).text =
                "¡Listo! Tu video dura ${comoReloj(listo.resultado.duracion)}.\n" +
                    "Está en la galería, carpeta Movies/Cortes.\n" +
                    "Tardó ${comoReloj(listo.segundos * SEGUNDO)}. $exactitud"
            val capitulos = textoDeCapitulos(listo.resultado.capitulos)
            findViewById<TextView>(R.id.capitulos).text = capitulos
            val siHay = if (capitulos.isEmpty()) View.GONE else View.VISIBLE
            listOf(R.id.tituloCapitulos, R.id.capitulos, R.id.botonCopiar).forEach { findViewById<View>(it).visibility = siHay }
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
        const val PEDIR_INTRO = 5
        const val PEDIR_OUTRO = 6
    }
}
