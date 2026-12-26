package com.cortesdirectos

// Este archivo entiende el texto de los cortes. No sabe nada de video.
// Los tiempos se guardan en microsegundos (1 segundo = 1.000.000), como los usa Android.

const val SEGUNDO = 1_000_000L

/** Una parte del directo que se queda. [video] dice de cuál sale, si hay varios: 0 es el primero. */
data class Corte(val capitulo: String, val inicio: Long, val fin: Long, val descripcion: String, val video: Int = 0)

/** Lo que sale de leer el archivo: el título, los cortes y las líneas que están mal. */
data class ArchivoDeCortes(val titulo: String, val cortes: List<Corte>, val errores: List<String>) {
    val duracion: Long get() = cortes.sumOf { it.fin - it.inicio }
}

/** Un capítulo para YouTube: en qué minuto del video final empieza y cómo se llama. */
data class Capitulo(val inicio: Long, val nombre: String)

// «0:03:22 - 0:04:21 | Saludo». Acepta guion normal o largo.
private val LINEA_DE_CORTE =
    Regex("""^(\d{1,2}):(\d{2}):(\d{2})\s*[-–—]\s*(\d{1,2}):(\d{2}):(\d{2})\s*(?:\|\s*(.*))?$""")

// Algo que parece un corte («1:07 - 1:09 | ...») pero no tiene el formato correcto.
private val PARECE_CORTE = Regex("""^\d[\d:.]*\s*([-–—]\s*\d|.*\|)""")

private val EMPIEZA_CON_HORA = Regex("""^\d{1,2}:\d{2}""")

fun leerCortes(texto: String): ArchivoDeCortes {
    val cortes = mutableListOf<Corte>()
    val errores = mutableListOf<String>()
    var titulo = ""
    var capitulo = ""

    texto.removePrefix("\uFEFF").lines().forEachIndexed { indice, original ->
        val linea = original.trim()
        val partes = LINEA_DE_CORTE.find(linea)?.groupValues
        when {
            linea.isEmpty() -> Unit
            partes != null -> {
                val inicio = aMicrosegundos(partes[1], partes[2], partes[3])
                val fin = aMicrosegundos(partes[4], partes[5], partes[6])
                if (inicio == null || fin == null) {
                    errores += "Línea ${indice + 1}: los minutos y segundos van de 00 a 59: «$linea»"
                } else if (fin <= inicio) {
                    errores += "Línea ${indice + 1}: el fin va antes que el inicio: «$linea»"
                } else {
                    cortes += Corte(capitulo, inicio, fin, partes[7].trim())
                }
            }
            PARECE_CORTE.containsMatchIn(linea) ->
                errores += "Línea ${indice + 1}: no entiendo este corte: «$linea»"
            // «00:59 El Star Piercer» es de la lista para YouTube: se ignora.
            EMPIEZA_CON_HORA.containsMatchIn(linea) -> Unit
            // Una línea sin horas puede ser el nombre del capítulo.
            // Vale la última que haya justo antes de los cortes.
            else -> {
                if (titulo.isEmpty()) titulo = linea
                capitulo = linea
            }
        }
    }
    return ArchivoDeCortes(titulo, cortes, errores)
}

/** Lee los cortes de varios videos y los pone en fila: todos los del primero, luego los del segundo... */
fun leerVarios(textos: List<String>): ArchivoDeCortes {
    val leidos = textos.map(::leerCortes)
    if (leidos.size == 1) return leidos.first()
    return ArchivoDeCortes(
        titulo = leidos.firstOrNull { it.titulo.isNotEmpty() }?.titulo.orEmpty(),
        cortes = leidos.flatMapIndexed { i, archivo -> archivo.cortes.map { it.copy(video = i) } },
        errores = leidos.flatMapIndexed { i, archivo -> archivo.errores.map { "Video ${i + 1}. $it" } },
    )
}

private fun aMicrosegundos(h: String, m: String, s: String): Long? {
    if (m.toInt() > 59 || s.toInt() > 59) return null
    return (h.toLong() * 3600 + m.toLong() * 60 + s.toLong()) * SEGUNDO
}

/** Cortes que se salen del video. Se perdona un segundo, por el redondeo. */
fun cortesFueraDelVideo(cortes: List<Corte>, duracionVideo: Long): List<Corte> =
    cortes.filter { it.fin > duracionVideo + SEGUNDO }

/** 1569 segundos -> «26:09»; con horas, «1:02:03». */
fun comoReloj(microsegundos: Long): String {
    val total = microsegundos / SEGUNDO
    val h = total / 3600
    val m = total / 60 % 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/** La lista que se pega en la descripción de YouTube. */
fun textoDeCapitulos(capitulos: List<Capitulo>): String =
    capitulos.joinToString("\n") { "${comoReloj(it.inicio)} ${it.nombre}" }

/** Quita del título los signos que no se permiten en un nombre de archivo. */
fun nombreDeArchivo(titulo: String): String =
    titulo.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "").replace(Regex("""\s+"""), " ")
        .trim().take(80).trim().ifEmpty { "Directo cortado" }
