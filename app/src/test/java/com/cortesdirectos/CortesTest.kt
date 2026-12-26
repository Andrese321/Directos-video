package com.cortesdirectos

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CortesTest {
    private val episodio = leerCortes(File("../pruebas/largo.txt").readText())

    @Test fun leeElEpisodio1() {
        assertEquals(emptyList<String>(), episodio.errores)
        assertEquals(18, episodio.cortes.size)
        assertEquals("26:09", comoReloj(episodio.duracion))
        assertEquals("Qué vamos a hacer", episodio.cortes.first().capitulo)
        assertEquals(6, episodio.cortes.map { it.capitulo }.distinct().size)
        assertEquals("EPISODIO 1 PREPARATIVOS PARA EL STAR PIERCER", nombreDeArchivo(episodio.titulo))
    }

    @Test fun conCortesExactosSalenLosCapitulosDelArchivo() {
        var base = 0L
        val inicios = episodio.cortes.map { corte -> base.also { base += corte.fin - corte.inicio } }
        assertEquals(
            """
            00:00 Qué vamos a hacer
            00:59 El Star Piercer
            07:16 La base y los materiales
            11:21 Reparo la granja de arena
            22:44 Ocho shulkers de arena
            25:19 Despedida
            """.trimIndent(),
            textoDeCapitulos(capitulosDe(episodio.cortes, inicios)),
        )
    }

    @Test fun avisaDeLasLineasMalEscritas() {
        val malas = listOf(
            "0:05:00 - 0:04:00 | al revés", "0:05:00 - 0:05:00 | vacío", "0:61:00 - 1:02:00 | minutos",
            "1:07 - 1:09 | sin horas", "0:01:00 0:02:00 | sin guion", "0:01:00 - fin | palabra",
        )
        malas.forEach { assertEquals(it, 1, leerCortes(it).errores.size) }
    }

    @Test fun aceptaOtrosGuionesYSaltosDeWindows() {
        val leido = leerCortes("\uFEFFUno\r\n0:00:01 – 0:00:02 | a\r\n0:00:03—0:00:04\r\n")
        assertEquals(2, leido.cortes.size)
        assertEquals("Uno", leido.titulo)
        assertTrue(leido.errores.isEmpty())
    }

    @Test fun juntaCortesPegadosParaNoRepetirVideo() {
        fun c(a: Int, b: Int) = Corte("", a * SEGUNDO, b * SEGUNDO, "")
        val clave = { t: Long -> t / (5 * SEGUNDO) * (5 * SEGUNDO) } // un cuadro clave cada 5 s
        val tramos = planear(listOf(c(21, 27), c(28, 32), c(41, 43), c(3, 8)), clave)
        assertEquals(listOf(20 * SEGUNDO, 40 * SEGUNDO, 0L), tramos.map { it.inicioReal })
        assertEquals(listOf(32 * SEGUNDO, 43 * SEGUNDO, 8 * SEGUNDO), tramos.map { it.fin })
    }

    @Test fun detectaCortesFueraDelVideo() {
        assertEquals(1, cortesFueraDelVideo(episodio.cortes, 7500 * SEGUNDO).size)
        assertEquals(0, cortesFueraDelVideo(episodio.cortes, 7586 * SEGUNDO).size)
    }
}
