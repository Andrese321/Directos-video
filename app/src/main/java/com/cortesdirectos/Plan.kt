package com.cortesdirectos

/**
 * Un trozo seguido del directo que se va a copiar.
 * Sin volver a comprimir solo se puede empezar en un «cuadro clave» (una imagen completa),
 * por eso [inicioReal] puede ir un poco antes que el inicio que pediste.
 * Casi siempre lleva un solo corte. Lleva varios si están tan juntos que se repetiría video.
 */
data class Tramo(val inicioReal: Long, val cortes: List<Corte>) {
    val fin: Long get() = cortes.last().fin
    val adelanto: Long get() = (cortes.first().inicio - inicioReal).coerceAtLeast(0)
}

/** [cuadroClaveAntesDe] dice en qué momento está el cuadro clave anterior a un tiempo. */
fun planear(cortes: List<Corte>, cuadroClaveAntesDe: (Long) -> Long): List<Tramo> {
    val tramos = mutableListOf<Tramo>()
    for (corte in cortes) {
        val clave = cuadroClaveAntesDe(corte.inicio)
        val anterior = tramos.lastOrNull()
        if (anterior != null && corte.inicio >= anterior.fin && clave < anterior.fin) {
            // El cuadro clave cae dentro del trozo anterior: seguimos de largo para no repetir.
            tramos[tramos.lastIndex] = anterior.copy(cortes = anterior.cortes + corte)
        } else {
            tramos += Tramo(clave, listOf(corte))
        }
    }
    return tramos
}

/** Convierte el momento en que quedó cada corte en la lista de capítulos. */
fun capitulosDe(cortes: List<Corte>, iniciosEnElFinal: List<Long>): List<Capitulo> {
    val capitulos = mutableListOf<Capitulo>()
    cortes.zip(iniciosEnElFinal).forEach { (corte, inicio) ->
        if (corte.capitulo.isNotEmpty() && corte.capitulo != capitulos.lastOrNull()?.nombre) {
            capitulos += Capitulo(inicio, corte.capitulo)
        }
    }
    return capitulos
}
