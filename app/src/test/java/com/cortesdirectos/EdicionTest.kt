package com.cortesdirectos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EdicionTest {
    private fun corte(capitulo: String, a: Int, b: Int) = Corte(capitulo, a * SEGUNDO, b * SEGUNDO, "")

    @Test fun elFundidoEsMasLargoAlCambiarDeCapitulo() {
        val escenas = montar(listOf(corte("A", 10, 20), corte("A", 30, 34), corte("B", 50, 51)), true)
        assertEquals(listOf(0L, 10 * SEGUNDO, 14 * SEGUNDO), escenas.map { it.inicio })
        assertEquals(listOf(0L, 200_000L, 250_000L), escenas.map { it.entrada }) // la última dura 1 s: un cuarto
        assertEquals(listOf(200_000L, 500_000L, 250_000L), escenas.map { it.salida })
        assertEquals(1f, brillo(escenas, 0))
        assertEquals(0f, brillo(escenas, 10 * SEGUNDO))
        assertEquals(0.5f, brillo(escenas, 10 * SEGUNDO + 100_000), 0.01f)
        assertEquals(1f, brillo(escenas, 12 * SEGUNDO))
    }

    @Test fun variosVideosVanEnFila() {
        val archivo = leerVarios(listOf("Uno\n0:00:10 - 0:00:20 | a", "Dos\n0:00:05 - 0:00:09 | b\n0:00:08 - 0:00:07 | mal"))
        assertEquals(listOf(0, 1), archivo.cortes.map { it.video })
        assertEquals("Uno", archivo.titulo)
        assertEquals(1, archivo.errores.size)
        assertTrue(archivo.errores.first().startsWith("Video 2. Línea 3"))
        val escenas = montar(archivo.cortes, true)
        assertEquals(10 * SEGUNDO, escenas[1].inicio)
        assertEquals(500_000L, escenas[1].entrada)
        assertTrue(Opciones(false, emptyList(), 20).soloCopiar(1))
        assertTrue(!Opciones(false, emptyList(), 20).soloCopiar(2))
    }

    @Test fun laIntroVaDelanteYLaOutroDetras() {
        val cortes = leerCortes("Uno\n0:00:10 - 0:00:20 | a\n\nDos\n0:00:30 - 0:00:40 | b").cortes
        val todo = conIntroYOutro(cortes, 1, 5 * SEGUNDO, 8 * SEGUNDO)
        assertEquals(listOf(1, 0, 0, 2), todo.map { it.video })
        val inicios = montar(todo, true).map { it.inicio }
        assertEquals(listOf(0L, 5, 15, 25).map { it * SEGUNDO }, inicios)
        // La intro es parte del primer capítulo: YouTube no acepta capítulos de menos de 10 segundos.
        assertEquals(listOf(Capitulo(0, "Uno"), Capitulo(15 * SEGUNDO, "Dos")), capitulosDe(todo, inicios))
        assertEquals(listOf(0, 1), conIntroYOutro(cortes.take(1), 1, null, 8 * SEGUNDO).map { it.video })
        assertTrue(!Opciones(false, emptyList(), 20, intro = "x").soloCopiar(1))
    }

    @Test fun sinTransicionesNoSeOscurece() {
        val escenas = montar(listOf(corte("A", 0, 5), corte("B", 9, 12)), false)
        assertTrue((0..8).all { brillo(escenas, it * SEGUNDO) == 1f })
    }

    @Test fun escogeLasCancionesJustas() {
        val duracion = { c: String -> mapOf("a" to 10L, "b" to 7L, "c" to 20L)[c] }
        assertEquals(listOf("a" to 10L, "b" to 7L), escogerCanciones(listOf("a", "rota", "b", "c"), 15, duracion))
        assertEquals(3, escogerCanciones(listOf("a", "b", "c"), 100, duracion).size) // no alcanzan: todas, sin repetir
    }

    @Test fun lasCancionesCubrenTodoElVideo() {
        val turnos = repartirMusica(listOf(10L, 7L), 30)
        assertEquals(listOf(Turno(0, 10), Turno(1, 7), Turno(0, 10), Turno(1, 3)), turnos)
        assertEquals(listOf(Turno(0, 5)), repartirMusica(listOf(10L, 7L), 5))
        assertTrue(repartirMusica(emptyList(), 5).isEmpty())
        assertTrue(repartirMusica(listOf(0L), 5).isEmpty())
    }

    /** El brillo de la imagen en un momento del video final. */
    private fun brillo(escenas: List<Escena>, momento: Long): Float {
        val escena = escenas.lastOrNull { it.inicio <= momento } ?: return 1f
        return nivel(momento - escena.inicio, escena.duracion, escena.entrada, escena.salida)
    }
}
