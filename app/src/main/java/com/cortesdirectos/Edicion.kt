package com.cortesdirectos

// Las cuentas de las transiciones y de la música. Aquí todavía no se toca el video.

/** Lo que eliges en la pantalla, además de los cortes. */
data class Opciones(
    val transiciones: Boolean,
    val canciones: List<String>,
    val volumenMusica: Int,
    val intro: String? = null,
    val outro: String? = null,
) {
    /**
     * Sin transiciones ni música basta con copiar, que es mucho más rápido.
     * Con varios videos no: cada uno puede venir comprimido de otra forma, y pegados tal cual fallarían.
     */
    fun soloCopiar(videos: Int): Boolean = !transiciones && canciones.isEmpty() && videos == 1 && intro == null && outro == null
}

private const val FUNDIDO_ENTRE_PARTES = 200_000L // 0,2 s para oscurecer y otro tanto para aclarar
private const val FUNDIDO_ENTRE_CAPITULOS = 500_000L
private const val FUNDIDO_FINAL = 500_000L
const val FUNDIDO_MUSICA = 3 * SEGUNDO

/**
 * Pone la intro delante y la outro detrás. Se cuentan como dos videos más, después de los [videos] elegidos.
 * Llevan el nombre del capítulo que tienen al lado, para no aparecer en la lista de YouTube.
 */
fun conIntroYOutro(cortes: List<Corte>, videos: Int, intro: Long?, outro: Long?): List<Corte> = buildList {
    if (intro != null) add(Corte(cortes.first().capitulo, 0, intro, "Intro", videos))
    addAll(cortes)
    if (outro != null) add(Corte(cortes.last().capitulo, 0, outro, "Outro", videos + if (intro != null) 1 else 0))
}

/** Una parte dentro del video final, con lo que duran sus fundidos al entrar y al salir. */
data class Escena(val corte: Corte, val inicio: Long, val entrada: Long, val salida: Long) {
    val duracion: Long get() = corte.fin - corte.inicio
}

/** Coloca las partes una detrás de otra y decide sus fundidos. */
fun montar(cortes: List<Corte>, transiciones: Boolean): List<Escena> {
    var inicio = 0L
    return cortes.mapIndexed { i, corte ->
        val anterior = cortes.getOrNull(i - 1)
        val siguiente = cortes.getOrNull(i + 1)
        // En una parte muy corta, el fundido nunca ocupa más de un cuarto.
        val maximo = (corte.fin - corte.inicio) / 4
        fun fundidoCon(otro: Corte) =
            (if (otro.capitulo == corte.capitulo && otro.video == corte.video) FUNDIDO_ENTRE_PARTES else FUNDIDO_ENTRE_CAPITULOS).coerceAtMost(maximo)

        val entrada = if (!transiciones || anterior == null) 0 else fundidoCon(anterior)
        val salida = if (!transiciones) 0 else siguiente?.let(::fundidoCon) ?: FUNDIDO_FINAL.coerceAtMost(maximo)
        Escena(corte, inicio, entrada, salida).also { inicio += it.duracion }
    }
}

/** De 0 (negro o silencio) a 1 (normal), según el momento dentro de algo que dura [duracion]. */
fun nivel(momento: Long, duracion: Long, entrada: Long, salida: Long): Float {
    val subiendo = if (entrada > 0) momento.toFloat() / entrada else 1f
    val bajando = if (salida > 0) (duracion - momento).toFloat() / salida else 1f
    return minOf(subiendo, bajando).coerceIn(0f, 1f)
}

/**
 * Toma canciones de una lista ya barajada hasta cubrir [total]. No repite ninguna:
 * si no alcanzan, las devuelve todas y repartirMusica se encarga de volver a empezar.
 * [duracionDe] devuelve null si una canción no se puede leer, y entonces se salta.
 */
fun <T> escogerCanciones(barajadas: List<T>, total: Long, duracionDe: (T) -> Long?): List<Pair<T, Long>> {
    val escogidas = mutableListOf<Pair<T, Long>>()
    var cubierto = 0L
    for (cancion in barajadas) {
        if (cubierto >= total) break
        val duracion = duracionDe(cancion)?.takeIf { it > 0 } ?: continue
        escogidas += cancion to duracion
        cubierto += duracion
    }
    return escogidas
}

/** Un turno de la música: qué canción suena y cuánto tiempo. */
data class Turno(val cancion: Int, val duracion: Long)

/** Pone las canciones en fila hasta cubrir el video. Si no alcanzan, vuelve a la primera. */
fun repartirMusica(duraciones: List<Long>, total: Long): List<Turno> {
    if (duraciones.none { it > 0 }) return emptyList()
    val turnos = mutableListOf<Turno>()
    var falta = total
    var i = 0
    while (falta > 0) {
        val cancion = i++ % duraciones.size
        val duracion = minOf(duraciones[cancion], falta)
        if (duracion <= 0) continue
        turnos += Turno(cancion, duracion)
        falta -= duracion
    }
    return turnos
}
