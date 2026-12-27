package com.cortesdirectos

import android.content.Context
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Crea el video con transiciones y música. A diferencia de Cortador, vuelve a comprimir:
 * tarda más, pero los cortes quedan exactos.
 * El trabajo pesado lo hace Media3, la biblioteca de video de Google.
 *
 * Trabaja por pasos: primero todo el sonido, luego la imagen de cada parte y al final lo une.
 * Android puede quitarle el lector de video a la app si abres otra que lo necesita.
 * Así, si eso pasa, solo se repite una parte. Lo terminado se guarda en [carpeta]
 * y sirve también si hay que volver a pulsar «Cortar».
 */
@OptIn(UnstableApi::class)
class Editor(private val contexto: Context, private val videos: List<Uri>, private val carpeta: File) {

    /** Por dónde va dentro de la parte actual. Lo actualiza el efecto de brillo en cada cuadro. */
    @Volatile private var momentoActual = 0L
    @Volatile private var cuentaSonido = Cuenta()

    /** Los videos elegidos y, detrás, la intro y la outro si las hay. */
    private lateinit var fuentes: List<Uri>

    /** Si [cortes] está vacío, usa el primer video entero. */
    fun editar(
        cortes: List<Corte>,
        opciones: Opciones,
        salida: FileDescriptor,
        cancelado: () -> Boolean,
        avance: (hecho: Long, total: Long, parte: Int, partes: Int, descripcion: String) -> Unit,
    ): Resultado {
        val datos = videos.mapIndexed { i, uri ->
            val cual = if (videos.size > 1) "video ${i + 1}" else "video"
            leerDatos(uri)?.also { comprobarDuracion(cortes.filter { corte -> corte.video == i }, it.duracion, cual) }
                ?: throw ErrorDeCorte("No pude abrir el $cual. Comprueba que esté en el teléfono y sea MP4.")
        }.toMutableList()
        // La intro y la outro se adaptan al video, no al revés.
        val calidad = datos.maxOf { it.calidad }
        val grande = datos.maxBy { it.ancho * it.alto }
        val (intro, outro) = listOf("intro" to opciones.intro, "outro" to opciones.outro).map { (cual, uri) ->
            uri?.let { leerDatos(Uri.parse(it))?.takeIf { d -> d.duracion > 0 } ?: throw ErrorDeCorte("No pude abrir la $cual. Elígela otra vez.") }
        }
        datos += listOfNotNull(intro, outro)
        fuentes = videos + listOfNotNull(opciones.intro, opciones.outro).map(Uri::parse)
        // Si todo sale de un solo video, ya tiene un solo tamaño.
        val tamano = if (fuentes.size > 1) Size(grande.ancho, grande.alto) else null

        val cuerpo = cortes.map { it.copy(fin = it.fin.coerceAtMost(datos[it.video].duracion)) }
            .ifEmpty { listOf(Corte("", 0, datos[0].duracion, "El video entero")) }
        val ajustados = conIntroYOutro(cuerpo, videos.size, intro?.duracion, outro?.duracion)
        // Un video entero se copia tal cual: es mucho más rápido y no pierde calidad.
        val copiar = cortes.isEmpty() && sePuedeCopiar(videos[0])
        fun seCopia(corte: Corte) = copiar && corte.video == 0
        val escenas = montar(ajustados, opciones.transiciones).map { if (seCopia(it.corte)) it.copy(entrada = 0, salida = 0) else it }
        val duracion = escenas.sumOf { it.duracion }

        // El nombre de cada archivo sale de lo que contiene: si algo cambia, el archivo viejo ya no se usa.
        val archivos = escenas.map { e ->
            archivo("parte ${fuentes[e.corte.video]} ${e.corte.inicio} ${e.corte.fin} ${e.entrada} ${e.salida} $calidad $tamano")
        }
        val haySonido = datos.any { it.tieneSonido } || opciones.canciones.isNotEmpty()
        val sonido = archivo("sonido $fuentes $escenas $opciones")
        carpeta.mkdirs()
        carpeta.listFiles()?.filter { it != sonido && it !in archivos }?.forEach { it.delete() }

        // Durante un momento hay dos copias: las partes y el video final. Lo que se copia solo ocupa una vez.
        val porHacer = escenas.filter { !seCopia(it.corte) }.sumOf { it.duracion }
        val necesario = 2 * (calidad + 200_000L) / 8 * (porHacer / SEGUNDO) - archivos.distinct().sumOf { it.length() } +
            if (copiar) (tamanoDe(videos[0]) * 1.1).toLong() else 0
        if (carpeta.usableSpace < necesario) {
            throw ErrorDeCorte("Falta espacio: libera unos ${"%.1f".format(necesario / 1e9)} GB en el teléfono e inténtalo otra vez.")
        }

        // El avance se mide en segundos de video por crear. El sonido va mucho más rápido: cuenta 20 veces menos.
        val pesoSonido = if (haySonido) duracion / 20 else 0
        val total = (pesoSonido + porHacer).coerceAtLeast(1)
        var hecho = escenas.indices.filter { archivos[it].exists() }.sumOf { escenas[it].duracion }
        if (haySonido) {
            fun avisar(texto: String) =
                avance(hecho + cuentaSonido.tiempo.toLong().coerceIn(0, duracion) / 20, total, 1, escenas.size, texto)
            if (!sonido.exists()) {
                insistir("el sonido", cancelado, ::avisar) { intento ->
                    exportar(componerSonido(escenas, opciones, datos), sonido, calidad, intento, false, cancelado) {
                        avisar("Preparando el sonido")
                    }
                }
            }
            hecho += pesoSonido
        }
        escenas.forEachIndexed { i, escena ->
            if (seCopia(escena.corte) || archivos[i].exists()) return@forEachIndexed
            insistir("la parte ${i + 1}", cancelado, { avance(hecho, total, i + 1, escenas.size, it) }) { intento ->
                momentoActual = 0
                val averiar = averia?.invoke(i, intento) ?: false
                exportar(componerImagen(escena, tamano), archivos[i], calidad, intento, averiar, cancelado) {
                    val ahora = hecho + momentoActual.coerceIn(0, escena.duracion)
                    avance(ahora, total, i + 1, escenas.size, escena.corte.descripcion)
                }
            }
            hecho += escena.duracion
        }

        avance(total, total, escenas.size, escenas.size, "Uniendo todo")
        val trozos = escenas.mapIndexed { i, escena ->
            if (seCopia(escena.corte)) Trozo(escena.inicio, true) { abrirImagen(contexto, videos[0]) }
            else Trozo(escena.inicio, false) { abrirArchivo(archivos[i]) }
        }
        unir(trozos, sonido.takeIf { haySonido }, salida, cancelado)
        return Resultado(duracion, capitulosDe(ajustados, escenas.map { it.inicio }), mayorAdelanto = null)
    }

    /** Solo se copian videos H.264 sin girar, que son casi todos. La intro se crea también en H.264. */
    private fun sePuedeCopiar(video: Uri): Boolean = runCatching {
        val lector = abrirImagen(contexto, video)
        try {
            val formato = lector.formatoElegido()
            val girado = formato.containsKey(MediaFormat.KEY_ROTATION) && formato.getInteger(MediaFormat.KEY_ROTATION) != 0
            formato.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC && !girado && formato.containsKey("csd-0")
        } finally {
            lector.release()
        }
    }.getOrDefault(false)

    private fun tamanoDe(video: Uri): Long =
        runCatching { contexto.contentResolver.openFileDescriptor(video, "r")!!.use { it.statSize } }.getOrDefault(0)

    private fun archivo(contenido: String): File {
        val huella = MessageDigest.getInstance("SHA-1").digest(contenido.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(carpeta, "$huella.mp4")
    }

    /** Hace un paso y, si falla, espera un poco y lo repite. Cada vez espera más. */
    private fun insistir(paso: String, cancelado: () -> Boolean, avisar: (String) -> Unit, hacer: (intento: Int) -> Unit) {
        for (intento in 0..esperas.size) {
            try {
                return hacer(intento)
            } catch (e: Cancelado) {
                throw e
            } catch (e: Exception) {
                Log.w("Cortes", "Falló $paso, intento ${intento + 1}", e)
                val sinArreglo = e is ExportException &&
                    (e.errorCode == ExportException.ERROR_CODE_IO_FILE_NOT_FOUND || e.errorCode == ExportException.ERROR_CODE_IO_NO_PERMISSION)
                if (sinArreglo || carpeta.usableSpace < 100_000_000) throw e
                if (intento == esperas.size) {
                    val codigo = if (e is ExportException) e.errorCodeName else e.javaClass.simpleName
                    val causa = generateSequence<Throwable>(e) { it.cause }.last().toString().take(200)
                    throw ErrorDeCorte(
                        "No pude terminar $paso después de ${intento + 1} intentos. Lo que ya estaba hecho queda guardado: " +
                            "pulsa Cortar y seguirá desde ahí.\n\nDetalle: $codigo. $causa"
                    )
                }
                val hasta = SystemClock.elapsedRealtime() + esperas[intento]
                while (SystemClock.elapsedRealtime() < hasta) {
                    if (cancelado()) throw Cancelado()
                    avisar("Android interrumpió $paso. La app lo repite en un momento.")
                    Thread.sleep(200)
                }
            }
        }
    }

    /** Crea un archivo con Media3 y espera a que termine. Solo queda con su nombre definitivo si salió bien. */
    private fun exportar(
        composicion: Composition,
        destino: File,
        calidad: Int,
        intento: Int,
        averiar: Boolean,
        cancelado: () -> Boolean,
        alEsperar: () -> Unit,
    ) {
        val provisional = File(carpeta, "provisional.mp4")
        provisional.delete()
        val terminado = CountDownLatch(1)
        var error: Throwable? = null
        val principal = Handler(Looper.getMainLooper())
        lateinit var transformer: Transformer
        // El lector normal usa una pieza del teléfono que se comparte entre apps. Si falla dos veces,
        // se usa uno hecho solo con el procesador: es más lento, pero nadie se lo puede quitar.
        val lector = DefaultDecoderFactory.Builder(contexto)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(if (intento >= 2) MediaCodecSelector.PREFER_SOFTWARE else MediaCodecSelector.DEFAULT)
            .build()

        // Media3 pide que se le hable siempre desde el mismo hilo: usamos el principal.
        principal.post {
            try {
                transformer = Transformer.Builder(contexto)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setMaxDelayBetweenMuxerSamplesMs(120_000) // un directo de 6 horas tarda en abrirse
                    .setAssetLoaderFactory(DefaultAssetLoaderFactory(contexto, lector, Clock.DEFAULT, null))
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(contexto)
                            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(calidad).build())
                            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(192_000).build())
                            .build()
                    )
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) = terminado.countDown()
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            error = exportException
                            terminado.countDown()
                        }
                    })
                    .build()
                transformer.start(composicion, provisional.path)
            } catch (e: Throwable) {
                error = e
                terminado.countDown()
            }
        }

        fun parar() {
            val parado = CountDownLatch(1)
            principal.post { runCatching { transformer.cancel() }; parado.countDown() }
            parado.await(10, TimeUnit.SECONDS)
        }
        while (!terminado.await(200, TimeUnit.MILLISECONDS)) {
            if (cancelado()) {
                parar()
                throw Cancelado()
            }
            if (averiar && momentoActual > 0) {
                parar()
                throw IllegalStateException("Avería de prueba")
            }
            alEsperar()
        }
        error?.let { throw it }
        if (averiar) throw IllegalStateException("Avería de prueba")
        if (!provisional.renameTo(destino)) throw IOException("No pude guardar ${destino.name}")
    }

    /** La imagen de una sola parte, con sus fundidos. */
    private fun componerImagen(escena: Escena, tamano: Size?): Composition {
        val oscurecer = object : RgbMatrix {
            override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
                momentoActual = presentationTimeUs
                val b = nivel(presentationTimeUs, escena.duracion, escena.entrada, escena.salida)
                // Multiplica el rojo, el verde y el azul de cada punto por el brillo.
                return floatArrayOf(b, 0f, 0f, 0f, 0f, b, 0f, 0f, 0f, 0f, b, 0f, 0f, 0f, 0f, 1f)
            }
        }
        val efectos = mutableListOf<Effect>()
        // Si tiene otra forma, lleva bordes negros, sin deformarse.
        if (tamano != null) efectos += Presentation.createForWidthAndHeight(tamano.width, tamano.height, Presentation.LAYOUT_SCALE_TO_FIT)
        efectos += oscurecer
        val parte = EditedMediaItem.Builder(recorte(fuentes[escena.corte.video], escena.corte.inicio, escena.corte.fin))
            .setRemoveAudio(true)
            .build()
        return Composition.Builder(EditedMediaItemSequence.Builder(parte).build())
            .setEffects(Effects(emptyList(), efectos))
            .build()
    }

    /** El sonido de todas las partes seguidas, mezclado con la música. */
    private fun componerSonido(escenas: List<Escena>, opciones: Opciones, datos: List<Datos>): Composition {
        val mudas = escenas.filter { !datos[it.corte.video].tieneSonido }
        // La música solo suena en el cuerpo del video: la intro y la outro traen su propio sonido.
        val cuerpo = escenas.filter { it.corte.video < videos.size }
        val antesDeLaMusica = cuerpo.first().inicio
        val silencio = crearSilencio(maxOf(antesDeLaMusica, mudas.maxOfOrNull { it.duracion } ?: 0))
        val cuentaPartes = Cuenta().also { cuentaSonido = it }
        val partes = escenas.mapIndexed { i, escena ->
            // Solo la primera parte: así todo el sonido se adelanta lo mismo que luego atrasa el compresor.
            val omitir = if (i == 0) SILENCIO_DEL_COMPRESOR else 0
            // El sonido baja y sube en la mitad de tiempo que la imagen, para no comerse palabras.
            val volumen = Volumen(cuentaPartes, escena.inicio, escena.duracion, omitir) { t ->
                nivel(t, escena.duracion, escena.entrada / 2, escena.salida / 2)
            }
            val fuente =
                if (escena in mudas) recorte(Uri.fromFile(silencio), 0, escena.duracion)
                else recorte(fuentes[escena.corte.video], escena.corte.inicio, escena.corte.fin)
            EditedMediaItem.Builder(fuente)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf<AudioProcessor>(volumen), emptyList()))
                .build()
        }
        val secuencias = mutableListOf(EditedMediaItemSequence.Builder(partes).build())

        if (opciones.canciones.isNotEmpty()) {
            val canciones = opciones.canciones.map(Uri::parse)
            val duraciones = canciones.mapIndexed { i, uri ->
                leerDatos(uri)?.duracion?.takeIf { it > 0 } ?: throw ErrorDeCorte("No pude leer la canción ${i + 1}. Quítala o elige otra.")
            }
            val turnos = repartirMusica(duraciones, cuerpo.sumOf { it.duracion })
            val cuentaMusica = Cuenta()
            var inicio = antesDeLaMusica
            val espera = if (antesDeLaMusica == 0L) emptyList() else listOf(
                EditedMediaItem.Builder(recorte(Uri.fromFile(silencio), 0, antesDeLaMusica))
                    .setEffects(Effects(listOf<AudioProcessor>(Volumen(cuentaMusica, 0, antesDeLaMusica) { 0f }), emptyList()))
                    .build()
            )
            val musica = espera + turnos.mapIndexed { i, turno ->
                val final = if (i == turnos.lastIndex) FUNDIDO_MUSICA.coerceAtMost(turno.duracion) else 0
                val volumen = Volumen(cuentaMusica, inicio, turno.duracion) { t -> opciones.volumenMusica / 100f * nivel(t, turno.duracion, 0, final) }
                inicio += turno.duracion
                EditedMediaItem.Builder(recorte(canciones[turno.cancion], 0, turno.duracion))
                    .setRemoveVideo(true) // algunas canciones traen la portada como si fuera video
                    .setEffects(Effects(listOf<AudioProcessor>(volumen), emptyList()))
                    .build()
            }
            secuencias += EditedMediaItemSequence.Builder(musica).build()
        }
        return Composition.Builder(secuencias).build()
    }

    /** Un archivo de sonido (WAV) en silencio, para las partes de un video sin sonido. */
    private fun crearSilencio(duracion: Long): File {
        val bytes = ((duracion / 1e6 + 1) * 44_100).toInt() * 4 // dos canales de 2 bytes
        val archivo = File(carpeta, "silencio.wav")
        val cabecera = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(2).putInt(44_100).putInt(44_100 * 4).putShort(4).putShort(16)
            .put("data".toByteArray()).putInt(bytes)
        RandomAccessFile(archivo, "rw").use {
            it.setLength(0)
            it.write(cabecera.array())
            it.setLength(44L + bytes) // lo que falta queda en ceros: silencio
        }
        return archivo
    }

    private fun recorte(uri: Uri, inicio: Long, fin: Long): MediaItem =
        MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionUs(inicio).setEndPositionUs(fin).build()
        ).build()

    private data class Datos(val duracion: Long, val calidad: Int, val ancho: Int, val alto: Int, val tieneSonido: Boolean)

    private fun leerDatos(uri: Uri): Datos? = runCatching {
        val lector = MediaMetadataRetriever()
        try {
            lector.setDataSource(contexto, uri)
            fun numero(clave: Int) = lector.extractMetadata(clave)?.toLongOrNull() ?: 0L
            val ancho = numero(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            val alto = numero(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            val girado = numero(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
            // Más datos por segundo que el original, para que no se note que se comprimió otra vez.
            val calidad = maxOf(numero(MediaMetadataRetriever.METADATA_KEY_BITRATE) * 3 / 2, ancho * alto * 4L).coerceIn(1_000_000, 16_000_000)
            Datos(
                duracion = numero(MediaMetadataRetriever.METADATA_KEY_DURATION) * 1000,
                calidad = calidad.toInt(),
                ancho = if (girado) alto else ancho,
                alto = if (girado) ancho else alto,
                tieneSonido = lector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes",
            )
        } finally {
            lector.release()
        }
    }.getOrNull()

    /** Solo para las pruebas: hace fallar una parte a propósito. Así se comprueba que la app se recupera. */
    companion object {
        @Volatile internal var averia: ((parte: Int, intento: Int) -> Boolean)? = null
        /** Lo que espera antes de cada nuevo intento, en milisegundos. */
        @Volatile internal var esperas = listOf(1_000L, 3_000L, 10_000L, 30_000L, 60_000L)
    }
}

/**
 * El compresor de sonido de Android (AAC) mete 2048 valores de silencio al principio.
 * Se quita además un paquete (1024): el sonido de cada parte empieza en el paquete más cercano,
 * y así el error queda repartido alrededor de cero, en 23 ms como mucho.
 */
private const val SILENCIO_DEL_COMPRESOR = 2048 + 1024

/** Cuánto sonido lleva escrito una fila de partes o de canciones, en microsegundos. */
private class Cuenta(@Volatile var tiempo: Double = 0.0)

/**
 * Cambia el volumen a lo largo del tiempo y termina el sonido en el momento exacto.
 * Media3 lee el sonido en paquetes de 23 ms y no recorta lo que sobra. Sin este ajuste,
 * el sobrante de cada parte se sumaría y la voz se iría atrasando respecto a la imagen.
 * La [cuenta] es la misma para toda la fila: si a una parte le falta algo, la siguiente lo recupera.
 * [omitir] quita valores del principio; cuentan como si hubieran sonado.
 */
@OptIn(UnstableApi::class)
private class Volumen(
    private val cuenta: Cuenta,
    private val inicio: Long,
    private val duracion: Long,
    private val omitir: Int = 0,
    private val nivelEn: (Long) -> Float,
) : BaseAudioProcessor() {
    private var leidos = 0L

    override fun onConfigure(formato: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (formato.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(formato)
        return formato
    }

    override fun queueInput(entrada: ByteBuffer) {
        val salida = replaceOutputBuffer(entrada.remaining())
        val canales = inputAudioFormat.channelCount
        val paso = SEGUNDO.toDouble() / inputAudioFormat.sampleRate // lo que dura cada valor
        while (entrada.remaining() >= canales * 2 && cuenta.tiempo < inicio + duracion) {
            if (leidos++ < omitir) {
                entrada.position(entrada.position() + canales * 2)
            } else {
                val nivel = nivelEn(cuenta.tiempo.toLong() - inicio)
                repeat(canales) { salida.putShort((entrada.getShort() * nivel).toInt().toShort()) }
            }
            cuenta.tiempo += paso
        }
        entrada.position(entrada.limit()) // lo que sobra se descarta
        salida.flip()
    }

    override fun onFlush() {
        leidos = 0
    }
}
