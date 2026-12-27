package com.cortesdirectos

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer

/** Un trozo del video final: en qué momento empieza y cómo se abre. [esOriginal]: es el video elegido, sin tocar. */
class Trozo(val inicio: Long, val esOriginal: Boolean, val abrir: () -> MediaExtractor)

/** Pega los trozos uno detrás de otro y les pone el sonido. No comprime nada, así que es rápido. */
fun unir(trozos: List<Trozo>, sonido: File?, salida: FileDescriptor, cancelado: () -> Boolean) {
    var memoria = ByteBuffer.allocateDirect(1024 * 1024)
    val info = MediaCodec.BufferInfo()
    val muxer = MediaMuxer(salida, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var lectorSonido: MediaExtractor? = null

    /** Copia la muestra actual, con [antes] delante, y pasa a la siguiente. */
    fun copiar(lector: MediaExtractor, pista: Int, tiempo: Long, antes: List<ByteBuffer> = emptyList()) {
        val extra = antes.sumOf { it.remaining() }
        val tamano = extra + lector.sampleSize.toInt()
        if (tamano > memoria.capacity()) memoria = ByteBuffer.allocateDirect(tamano * 2)
        memoria.clear()
        antes.forEach { memoria.put(it.duplicate()) }
        val leidos = lector.readSampleData(memoria, extra)
        check(leidos >= 0) { "No pude leer una parte ya terminada" }
        val esClave = lector.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
        info.set(0, extra + leidos, tiempo, if (esClave) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        memoria.position(0)
        muxer.writeSampleData(pista, memoria, info)
        lector.advance()
    }

    try {
        lectorSonido = sonido?.let(::abrirArchivo)
        val pistaSonido = lectorSonido?.let { muxer.addTrack(it.formatoElegido()) }

        // Los «ajustes» son lo que el reproductor necesita saber para leer la imagen. El MP4 guarda unos solos.
        val formatos = trozos.map { trozo -> trozo.abrir().run { formatoElegido().also { release() } } }
        val ajustes = formatos.map { formato -> listOf("csd-0", "csd-1").mapNotNull { formato.getByteBuffer(it) } }
        val formato = formatos[trozos.indexOfFirst { it.esOriginal }.coerceAtLeast(0)]
        // Si los trozos se comprimieron con ajustes distintos, se repiten delante de cada cuadro completo.
        // Así se ve bien también al saltar a cualquier minuto del video.
        val hayVarios = ajustes.distinct().size > 1
        if (formato.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(formato.getInteger(MediaFormat.KEY_ROTATION))
        val pistaImagen = muxer.addTrack(formato)
        muxer.start()

        trozos.forEachIndexed { i, trozo ->
            val lector = trozo.abrir()
            try {
                while (lector.sampleTime >= 0) {
                    if (cancelado()) throw Cancelado()
                    val tiempo = trozo.inicio + lector.sampleTime
                    while (lectorSonido != null && lectorSonido.sampleTime in 0..tiempo) {
                        copiar(lectorSonido, pistaSonido!!, lectorSonido.sampleTime)
                    }
                    val esClave = lector.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    copiar(lector, pistaImagen, tiempo, if (hayVarios && esClave) ajustes[i] else emptyList())
                }
            } finally {
                lector.release()
            }
        }
        while (lectorSonido != null && lectorSonido.sampleTime >= 0) copiar(lectorSonido, pistaSonido!!, lectorSonido.sampleTime)
        muxer.stop() // aquí se escribe el índice; sin él, el MP4 no se abre
    } finally {
        runCatching { muxer.release() }
        lectorSonido?.release()
    }
}

/** Abre un archivo hecho por Editor. Tienen una sola pista: o imagen o sonido. */
fun abrirArchivo(archivo: File) = MediaExtractor().apply {
    setDataSource(archivo.path)
    selectTrack(0)
}

/** Abre la imagen de un video del teléfono. */
fun abrirImagen(contexto: Context, video: Uri) = MediaExtractor().apply {
    setDataSource(contexto, video, null)
    selectTrack((0 until trackCount).first { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true })
}

/** El formato de la pista que se eligió al abrir. */
fun MediaExtractor.formatoElegido(): MediaFormat = getTrackFormat(sampleTrackIndex)
