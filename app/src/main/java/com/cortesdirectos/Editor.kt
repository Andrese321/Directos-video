package com.cortesdirectos

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.RgbMatrix
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Crea el video con transiciones y música. A diferencia de Cortador, vuelve a comprimir:
 * tarda más, pero los cortes quedan exactos.
 * El trabajo pesado lo hace Media3, la biblioteca de video de Google.
 */
@OptIn(UnstableApi::class)
class Editor(private val contexto: Context, private val video: Uri) {

    /** Por dónde va, en tiempo del video final. Lo actualiza el efecto de brillo en cada cuadro. */
    @Volatile private var momentoActual = 0L

    fun editar(
        cortes: List<Corte>,
        opciones: Opciones,
        salida: File,
        cancelado: () -> Boolean,
        avance: (hecho: Long, total: Long, corte: Corte) -> Unit,
    ): Resultado {
        val datos = leerDatos(video) ?: throw ErrorDeCorte("No pude abrir el video. Comprueba que esté en el teléfono y sea MP4.")
        comprobarDuracion(cortes, datos.duracion)
        val ajustados = cortes.map { it.copy(fin = it.fin.coerceAtMost(datos.duracion)) }
        val escenas = montar(ajustados, opciones.transiciones)
        val total = escenas.sumOf { it.duracion }
        // Durante un momento hay dos copias: la que se crea y la que pasa a la galería.
        val necesario = 2 * (datos.calidad + 200_000L) / 8 * (total / SEGUNDO)
        if (salida.absoluteFile.parentFile!!.usableSpace < necesario) {
            throw ErrorDeCorte("Falta espacio: libera unos ${"%.1f".format(necesario / 1e9)} GB en el teléfono e inténtalo otra vez.")
        }
        val composicion = componer(escenas, opciones, total)

        val terminado = CountDownLatch(1)
        var error: ExportException? = null
        val principal = Handler(Looper.getMainLooper())
        lateinit var transformer: Transformer
        var alEmpezar: Throwable? = null

        // Media3 pide que se le hable siempre desde el mismo hilo: usamos el principal.
        principal.post {
            try {
                transformer = Transformer.Builder(contexto)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setMaxDelayBetweenMuxerSamplesMs(120_000) // un directo de 6 horas tarda en abrirse
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(contexto)
                            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(datos.calidad).build())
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
                transformer.start(composicion, salida.path)
            } catch (e: Throwable) {
                alEmpezar = e
                terminado.countDown()
            }
        }

        while (!terminado.await(500, TimeUnit.MILLISECONDS)) {
            if (cancelado()) {
                val parado = CountDownLatch(1)
                principal.post { runCatching { transformer.cancel() }; parado.countDown() }
                parado.await(10, TimeUnit.SECONDS)
                throw Cancelado()
            }
            val hecho = momentoActual.coerceIn(0, total)
            avance(hecho, total, escenas.last { it.inicio <= hecho }.corte)
        }
        alEmpezar?.let { throw it }
        error?.let { throw it }
        return Resultado(total, capitulosDe(ajustados, escenas.map { it.inicio }), mayorAdelanto = null)
    }

    private fun componer(escenas: List<Escena>, opciones: Opciones, total: Long): Composition {
        val partes = escenas.map { escena ->
            // El sonido baja y sube en la mitad de tiempo que la imagen, para no comerse palabras.
            val volumen = Volumen(escena.duracion, SILENCIO_DEL_COMPRESOR) { t ->
                nivel(t, escena.duracion, escena.entrada / 2, escena.salida / 2)
            }
            EditedMediaItem.Builder(recorte(video, escena.corte.inicio, escena.corte.fin))
                .setEffects(Effects(listOf<AudioProcessor>(volumen), emptyList()))
                .build()
        }
        val secuencias = mutableListOf(EditedMediaItemSequence.Builder(partes).build())

        if (opciones.canciones.isNotEmpty()) {
            val canciones = opciones.canciones.map(Uri::parse)
            val duraciones = canciones.mapIndexed { i, uri ->
                leerDatos(uri)?.duracion?.takeIf { it > 0 } ?: throw ErrorDeCorte("No pude leer la canción ${i + 1}. Quítala o elige otra.")
            }
            val turnos = repartirMusica(duraciones, total)
            val musica = turnos.mapIndexed { i, turno ->
                val final = if (i == turnos.lastIndex) FUNDIDO_MUSICA.coerceAtMost(turno.duracion) else 0
                val volumen = Volumen(turno.duracion) { t -> opciones.volumenMusica / 100f * nivel(t, turno.duracion, 0, final) }
                EditedMediaItem.Builder(recorte(canciones[turno.cancion], 0, turno.duracion))
                    .setRemoveVideo(true) // algunas canciones traen la portada como si fuera video
                    .setEffects(Effects(listOf<AudioProcessor>(volumen), emptyList()))
                    .build()
            }
            secuencias += EditedMediaItemSequence.Builder(musica).build()
        }

        val oscurecer = object : RgbMatrix {
            override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
                momentoActual = presentationTimeUs
                val b = brillo(escenas, presentationTimeUs)
                // Multiplica el rojo, el verde y el azul de cada punto por el brillo.
                return floatArrayOf(b, 0f, 0f, 0f, 0f, b, 0f, 0f, 0f, 0f, b, 0f, 0f, 0f, 0f, 1f)
            }
        }
        return Composition.Builder(secuencias)
            .setEffects(Effects(emptyList(), listOf<Effect>(oscurecer)))
            .build()
    }

    private fun recorte(uri: Uri, inicio: Long, fin: Long): MediaItem =
        MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionUs(inicio).setEndPositionUs(fin).build()
        ).build()

    private data class Datos(val duracion: Long, val calidad: Int)

    private fun leerDatos(uri: Uri): Datos? = runCatching {
        val lector = MediaMetadataRetriever()
        try {
            lector.setDataSource(contexto, uri)
            fun numero(clave: Int) = lector.extractMetadata(clave)?.toLongOrNull() ?: 0L
            val puntos = numero(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) * numero(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            // Más datos por segundo que el original, para que no se note que se comprimió otra vez.
            val calidad = maxOf(numero(MediaMetadataRetriever.METADATA_KEY_BITRATE) * 3 / 2, puntos * 4).coerceIn(1_000_000, 16_000_000)
            Datos(numero(MediaMetadataRetriever.METADATA_KEY_DURATION) * 1000, calidad.toInt())
        } finally {
            lector.release()
        }
    }.getOrNull()
}

/** El compresor de sonido de Android (AAC) mete este silencio al principio, en valores por canal. */
private const val SILENCIO_DEL_COMPRESOR = 2048

/**
 * Cambia el volumen a lo largo del tiempo y deja el sonido con la duración exacta.
 * Media3 lee el sonido en paquetes de 23 ms y no recorta lo que sobra. Sin este ajuste,
 * el sobrante de cada parte se sumaría y la voz se iría atrasando respecto a la imagen.
 * [omitir] quita valores del principio, para compensar el silencio del compresor.
 */
@OptIn(UnstableApi::class)
private class Volumen(
    private val duracion: Long,
    private val omitir: Int = 0,
    private val nivelEn: (Long) -> Float,
) : BaseAudioProcessor() {
    private var leidos = 0L
    private var escritos = 0L

    override fun onConfigure(formato: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (formato.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(formato)
        return formato
    }

    private val maximo: Long get() = duracion * inputAudioFormat.sampleRate / SEGUNDO

    override fun queueInput(entrada: ByteBuffer) {
        val salida = replaceOutputBuffer(entrada.remaining())
        val canales = inputAudioFormat.channelCount
        while (entrada.remaining() >= canales * 2) {
            if (leidos++ < omitir || escritos >= maximo) {
                entrada.position(entrada.position() + canales * 2)
                continue
            }
            val nivel = nivelEn(escritos * SEGUNDO / inputAudioFormat.sampleRate)
            repeat(canales) { salida.putShort((entrada.getShort() * nivel).toInt().toShort()) }
            escritos++
        }
        entrada.position(entrada.limit())
        salida.flip()
    }

    override fun onQueueEndOfStream() {
        // Si faltó sonido para llegar a la duración, se completa con silencio (son milésimas).
        val falta = (maximo - escritos).coerceIn(0, inputAudioFormat.sampleRate.toLong()).toInt()
        if (falta == 0) return
        val bytes = falta * inputAudioFormat.channelCount * 2
        replaceOutputBuffer(bytes).apply { put(ByteArray(bytes)) }.flip()
        escritos += falta
    }

    override fun onFlush() {
        leidos = 0
        escritos = 0
    }
}
