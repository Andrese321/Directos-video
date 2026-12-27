package com.cortesdirectos

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * Pega las partes ya terminadas una detrás de otra y les pone el sonido. No comprime nada, así que es rápido.
 * [inicios] dice en qué momento del video final empieza cada parte.
 */
fun unir(partes: List<File>, inicios: List<Long>, sonido: File?, salida: FileDescriptor, cancelado: () -> Boolean) {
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
        lectorSonido = sonido?.let(::abrirPista)
        val pistaSonido = lectorSonido?.let { muxer.addTrack(it.getTrackFormat(0)) }
        var pistaImagen = -1
        var ajustes = emptyList<ByteBuffer>() // lo que el reproductor necesita saber para leer la imagen

        partes.forEachIndexed { i, parte ->
            val lector = abrirPista(parte)
            try {
                val formato = lector.getTrackFormat(0)
                val suyos = listOf("csd-0", "csd-1").mapNotNull { formato.getByteBuffer(it) }
                if (i == 0) {
                    if (formato.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(formato.getInteger(MediaFormat.KEY_ROTATION))
                    pistaImagen = muxer.addTrack(formato)
                    ajustes = suyos
                    muxer.start()
                }
                // Si esta parte se comprimió con otros ajustes, se escriben delante de su primer cuadro.
                var antes = if (suyos == ajustes) emptyList() else suyos
                ajustes = suyos
                while (lector.sampleTime >= 0) {
                    if (cancelado()) throw Cancelado()
                    val tiempo = inicios[i] + lector.sampleTime
                    while (lectorSonido != null && lectorSonido.sampleTime in 0..tiempo) {
                        copiar(lectorSonido, pistaSonido!!, lectorSonido.sampleTime)
                    }
                    copiar(lector, pistaImagen, tiempo, antes)
                    antes = emptyList()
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

/** Los archivos que hace Editor tienen una sola pista: o imagen o sonido. */
private fun abrirPista(archivo: File) = MediaExtractor().apply {
    setDataSource(archivo.path)
    selectTrack(0)
}
