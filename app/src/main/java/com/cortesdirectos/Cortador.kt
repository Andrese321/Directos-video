package com.cortesdirectos

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.FileDescriptor
import java.nio.ByteBuffer

/** Un problema que se le puede explicar a la persona tal cual. */
class ErrorDeCorte(mensaje: String) : Exception(mensaje)

class Cancelado : Exception()

/** [mayorAdelanto] es lo que más se adelantó un corte, o null si quedaron exactos. */
data class Resultado(val duracion: Long, val capitulos: List<Capitulo>, val mayorAdelanto: Long?)

fun comprobarDuracion(cortes: List<Corte>, duracion: Long, cual: String = "video") {
    cortesFueraDelVideo(cortes, duracion).firstOrNull()?.let {
        throw ErrorDeCorte(
            "El corte ${comoReloj(it.inicio)} - ${comoReloj(it.fin)} se sale del $cual, " +
                "que dura ${comoReloj(duracion)}. ¿Elegiste el directo correcto?"
        )
    }
}

/**
 * Copia las partes elegidas a un MP4 nuevo, sin volver a comprimir.
 * MediaExtractor lee el video en «muestras» (un cuadro o un pedacito de audio)
 * y MediaMuxer las escribe. Solo hay una muestra en memoria a la vez.
 */
class Cortador(private val contexto: Context, private val video: Uri) {

    private var memoria = ByteBuffer.allocateDirect(1024 * 1024)
    private val info = MediaCodec.BufferInfo()

    fun cortar(
        cortes: List<Corte>,
        salida: FileDescriptor,
        cancelado: () -> Boolean,
        avance: (copiado: Long, total: Long, corte: Corte) -> Unit,
    ): Resultado {
        // Dos lectores: así la imagen y el sonido se mueven por separado.
        val imagen = abrir("video/") ?: throw ErrorDeCorte("Este archivo no tiene video.")
        var sonido: Lector? = null
        var muxer: MediaMuxer? = null
        try {
            sonido = abrir("audio/")
            comprobarDuracion(cortes, imagen.formato.getLong(MediaFormat.KEY_DURATION))

            val tramos = planear(cortes) { inicio ->
                imagen.extractor.seekTo(inicio, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                imagen.tiempo ?: throw ErrorDeCorte("No encontré video en ${comoReloj(inicio)}.")
            }
            val total = tramos.sumOf { it.fin - it.inicioReal }

            muxer = MediaMuxer(salida, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (imagen.formato.containsKey(MediaFormat.KEY_ROTATION)) {
                muxer.setOrientationHint(imagen.formato.getInteger(MediaFormat.KEY_ROTATION))
            }
            val pistaImagen = muxer.agregar(imagen)
            val pistaSonido = sonido?.let { muxer.agregar(it) }
            muxer.start()

            var base = 0L // dónde empieza este trozo en el video final
            var sonidoLibre = 0L // desde dónde se puede escribir sonido sin encimarlo
            val inicios = mutableListOf<Long>()

            for (tramo in tramos) {
                for (corte in tramo.cortes) {
                    val dentro = if (corte == tramo.cortes.first()) 0 else corte.inicio - tramo.inicioReal
                    inicios += base + dentro
                }

                imagen.extractor.seekTo(tramo.cortes.first().inicio, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                sonido?.extractor?.seekTo(tramo.inicioReal, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                fun copiarSonidoHasta(limite: Long) {
                    if (sonido == null || pistaSonido == null) return
                    while (true) {
                        val t = sonido.tiempo ?: return
                        if (t >= limite) return
                        val nuevo = base + t - tramo.inicioReal
                        if (t >= tramo.inicioReal && nuevo >= sonidoLibre) {
                            copiar(sonido, muxer, pistaSonido, nuevo)
                            sonidoLibre = nuevo + sonido.duracionMuestra
                        }
                        sonido.extractor.advance()
                    }
                }

                // Los cuadros no vienen en el orden en que se ven: algunos necesitan uno posterior.
                // Por eso solo paramos cuando ya pasamos el fin Y llega un cuadro más nuevo que todos.
                var ultimo = -1L
                var penultimo = -1L
                while (true) {
                    if (cancelado()) throw Cancelado()
                    val t = imagen.tiempo ?: break
                    if (t > ultimo && ultimo >= tramo.fin) break
                    if (t >= tramo.inicioReal) {
                        copiarSonidoHasta(t)
                        copiar(imagen, muxer, pistaImagen, base + t - tramo.inicioReal)
                        if (t > ultimo) {
                            penultimo = ultimo
                            ultimo = t
                        } else if (t > penultimo) {
                            penultimo = t
                        }
                        val copiado = base + (t - tramo.inicioReal)
                        avance(copiado.coerceAtMost(total), total, tramo.cortes.last { it == tramo.cortes.first() || it.inicio <= t })
                    }
                    imagen.extractor.advance()
                }
                if (ultimo < 0) throw ErrorDeCorte("No pude leer el video en ${comoReloj(tramo.inicioReal)}.")

                val unCuadro = if (penultimo >= 0) ultimo - penultimo else SEGUNDO / 30
                val finReal = ultimo + unCuadro
                copiarSonidoHasta(finReal)
                base += finReal - tramo.inicioReal
            }
            muxer.stop() // aquí se escribe el índice; sin él, el MP4 no se abre
            return Resultado(base, capitulosDe(cortes, inicios), tramos.maxOf { it.adelanto })
        } finally {
            runCatching { muxer?.release() }
            imagen.extractor.release()
            sonido?.extractor?.release()
        }
    }

    private class Lector(val extractor: MediaExtractor, val formato: MediaFormat) {
        /** Momento de la muestra actual, o null si ya no hay más. */
        val tiempo: Long? get() = extractor.sampleTime.takeIf { it >= 0 }

        /** Lo que dura un pedacito de sonido AAC (1024 valores), menos 1 ms de margen por el redondeo. */
        val duracionMuestra: Long by lazy {
            1024 * SEGUNDO / formato.getInteger(MediaFormat.KEY_SAMPLE_RATE) - 1000
        }
    }

    private fun abrir(tipo: String): Lector? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(contexto, video, null)
            for (i in 0 until extractor.trackCount) {
                val formato = extractor.getTrackFormat(i)
                if (formato.getString(MediaFormat.KEY_MIME)?.startsWith(tipo) == true) {
                    extractor.selectTrack(i)
                    return Lector(extractor, formato)
                }
            }
        } catch (e: Exception) {
            extractor.release()
            throw ErrorDeCorte("No pude abrir el video. Comprueba que esté descargado en el teléfono y sea MP4.")
        }
        extractor.release()
        return null
    }

    private fun MediaMuxer.agregar(lector: Lector): Int = try {
        addTrack(lector.formato)
    } catch (e: Exception) {
        val tipo = lector.formato.getString(MediaFormat.KEY_MIME)
        throw ErrorDeCorte("Este teléfono no puede guardar el formato «$tipo» en un MP4.")
    }

    private fun copiar(lector: Lector, muxer: MediaMuxer, pista: Int, tiempoNuevo: Long) {
        val tamano = lector.extractor.sampleSize.toInt()
        if (tamano > memoria.capacity()) memoria = ByteBuffer.allocateDirect(tamano * 2)
        memoria.clear()
        val leidos = lector.extractor.readSampleData(memoria, 0)
        if (leidos < 0) throw ErrorDeCorte("El video está dañado o incompleto. Prueba a descargarlo otra vez.")
        val esClave = lector.extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
        info.set(0, leidos, tiempoNuevo, if (esClave) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        muxer.writeSampleData(pista, memoria, info)
    }
}
