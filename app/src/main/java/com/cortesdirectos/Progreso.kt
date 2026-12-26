package com.cortesdirectos

import android.net.Uri
import android.os.Handler
import android.os.Looper

/** En qué va el trabajo. */
sealed interface Estado {
    data object Reposo : Estado
    data class Trabajando(
        val porcentaje: Int,
        val parte: Int,
        val partes: Int,
        val descripcion: String,
        val segundosRestantes: Long?,
    ) : Estado
    data class Listo(val video: Uri, val nombre: String, val resultado: Resultado, val segundos: Long) : Estado
    data class Fallo(val mensaje: String) : Estado
}

/** El servicio escribe aquí cómo va y la pantalla lo lee. */
object Progreso {
    private val hiloPrincipal = Handler(Looper.getMainLooper())

    @Volatile
    var estado: Estado = Estado.Reposo
        private set

    var alCambiar: ((Estado) -> Unit)? = null

    fun publicar(nuevo: Estado) {
        estado = nuevo
        hiloPrincipal.post { alCambiar?.invoke(estado) }
    }
}

fun Estado.Trabajando.texto(): String {
    val falta = when {
        segundosRestantes == null -> "calculando cuánto falta…"
        segundosRestantes < 60 -> "faltan unos $segundosRestantes s"
        else -> "faltan unos ${(segundosRestantes + 59) / 60} min"
    }
    return "$porcentaje % · parte $parte de $partes · $falta"
}
