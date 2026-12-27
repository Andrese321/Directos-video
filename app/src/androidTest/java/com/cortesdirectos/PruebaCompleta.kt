package com.cortesdirectos

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.util.regex.Pattern
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Usa la app como una persona: pega los cortes, elige el video y pulsa «Cortar». */
class PruebaCompleta {
    private val instrumentos = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentos.targetContext
    private val caso = InstrumentationRegistry.getArguments().getString("caso")!!
    private val edita = "edit" in caso || caso == "mudo" || caso == "carpeta" || caso.startsWith("dos") || caso.endsWith("intro")
    private val coleccion = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    @Test fun cortaElVideo() {
        // A veces el simulador arranca dando 16 MB por app en vez de 512. emulador.sh lo reinicia si ve este mensaje.
        assertTrue("SIMULADOR MAL ARRANCADO", Runtime.getRuntime().maxMemory() > 64 shl 20)
        val cortes = File("/data/local/tmp/$caso.txt").readText()
        app.contentResolver.delete(coleccion, null, null)
        val video = meterEnLaGaleria(caso)
        val segundo = if (caso.startsWith("dos")) meterEnLaGaleria("$caso-2") else null
        // «conintro» lleva cortes y música. «solointro» usa el video entero, sin cortes ni música.
        val intro = if (caso.endsWith("intro")) meterEnLaGaleria("$caso-intro") else null
        val outro = if (caso.endsWith("intro")) meterEnLaGaleria("$caso-outro") else null
        val conMusica = edita && caso != "carpeta" && caso != "solointro"
        val antes = videosEnLaGaleria()
        val pantalla = instrumentos.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        val cortar = pantalla.findViewById<Button>(R.id.botonCortar)

        instrumentos.runOnMainSync {
            pantalla.findViewById<EditText>(R.id.textoCortes).setText(cortes)
            pantalla.usarVideo(video)
            if (segundo != null) {
                pantalla.findViewById<Button>(R.id.botonOtroVideo).performClick()
                pantalla.findViewById<ViewGroup>(R.id.videos).getChildAt(1).findViewById<EditText>(R.id.textoCortes)
                    .setText(File("/data/local/tmp/$caso-2.txt").readText())
                pantalla.usarVideo(segundo, 1)
            }
            pantalla.findViewById<Switch>(R.id.transiciones).isChecked = edita
            if (intro != null) pantalla.ponerExtra(intro, esIntro = true)
            if (outro != null) pantalla.ponerExtra(outro, esIntro = false)
            if (conMusica) pantalla.agregarCanciones(listOf("cancion1.mp3", "cancion2.m4a").map(::meterCancion))
        }
        esperar("el botón Cortar", 20) { cortar.isEnabled }
        if (intro != null) {
            val textos = listOf(R.id.textoIntro, R.id.textoOutro).map { pantalla.findViewById<TextView>(it) }
            esperar("la intro y la outro", 20) { textos.all { "directo-" in it.text } }
            foto(pantalla, "2-avance", R.id.textoIntro)
        }
        if (segundo != null) {
            foto(pantalla, "2-avance", R.id.botonOtroVideo)
        }
        if (caso == "carpeta") elegirCarpeta(pantalla)
        if (conMusica || caso == "carpeta") esperar("las canciones", 20) { "cancion2" in pantalla.findViewById<TextView>(R.id.listaCanciones).text }
        foto(pantalla, "1-revisar", if (edita) R.id.botonElegirVideo else R.id.textoCortes)

        if (caso == "largo" || caso == "seis" || caso == "editar") {
            instrumentos.runOnMainSync { cortar.performClick() }
            esperar("que avance", 60) { (Progreso.estado as? Estado.Trabajando)?.let { it.porcentaje > 0 || edita } ?: false }
            foto(pantalla, "2-avance", R.id.panelAvance)
            instrumentos.runOnMainSync { pantalla.findViewById<Button>(R.id.botonCancelar).performClick() }
            esperar("que se cancele", 20) { Progreso.estado == Estado.Reposo }
            assertEquals("Al cancelar no debe quedar un video a medias", antes, videosEnLaGaleria())
            Thread.sleep(1500) // que el servicio termine de cerrarse
            esperar("el botón otra vez", 10) { cortar.isEnabled }
        }

        if (caso == "editar") fallarYSeguir(cortar)

        // Mientras corta, apunta cuánta memoria llega a usar la app y cuánta le da el teléfono.
        val memoria = Runtime.getRuntime()
        var maxima = 0L
        val medidor = thread {
            runCatching {
                while (true) {
                    maxima = maxOf(maxima, memoria.totalMemory() - memoria.freeMemory())
                    Thread.sleep(50)
                }
            }
        }
        instrumentos.runOnMainSync { cortar.performClick() }
        esperar("que empiece", 20) { Progreso.estado !is Estado.Fallo } // que no quede el fallo de antes
        if (caso == "editarseis") {
            // Salir de la app mientras trabaja, abrir otra y volver al final.
            esperar("que avance", 60) { ((Progreso.estado as? Estado.Trabajando)?.porcentaje ?: 0) > 0 }
            val telefono = UiDevice.getInstance(instrumentos)
            telefono.pressHome()
            telefono.executeShellCommand("am start -a android.settings.SETTINGS")
        }
        esperar("el resultado", 600) { Progreso.estado is Estado.Listo || Progreso.estado is Estado.Fallo }
        medidor.interrupt()
        println("$caso: memoria usada ${maxima shr 20} MB de ${memoria.maxMemory() shr 20} MB")
        val final = Progreso.estado
        assertTrue("$final", final is Estado.Listo)
        final as Estado.Listo
        if (caso == "editarseis") {
            app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            Thread.sleep(1500)
        }
        instrumentos.waitForIdleSync()
        foto(pantalla, "3-listo", R.id.panelListo)
        File(app.filesDir, "capitulos.txt").writeText(
            final.resultado.capitulos.joinToString("\n") { "${it.inicio} ${it.nombre}" }
        )
        println("$caso: ${final.segundos} s, adelanto ${final.resultado.mayorAdelanto}")
        assertEquals(antes + 1, videosEnLaGaleria())
    }

    /** Hace fallar siempre la tercera parte y comprueba que las otras dos no se repiten al volver a cortar. */
    private fun fallarYSeguir(cortar: Button) {
        val partes = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
        Editor.esperas = listOf(300L, 300L, 300L)
        Editor.averia = { parte, intento -> partes += parte to intento; parte == 2 }
        instrumentos.runOnMainSync { cortar.performClick() }
        esperar("que falle", 120) { Progreso.estado is Estado.Fallo }
        assertTrue("${Progreso.estado}", "seguirá desde ahí" in (Progreso.estado as Estado.Fallo).mensaje)
        assertEquals(listOf(0 to 0, 1 to 0, 2 to 0, 2 to 1, 2 to 2, 2 to 3), partes.toList())
        Thread.sleep(1500)
        esperar("el botón otra vez", 10) { cortar.isEnabled }

        // Ahora falla tres veces y luego sale bien. Las partes 0 y 1 ya estaban hechas. Corta cortaElVideo.
        partes.clear()
        Editor.averia = { parte, intento ->
            assertTrue("La parte $parte ya estaba hecha", parte >= 2)
            parte == 2 && intento < 3
        }
    }

    /** Al girar el teléfono, Android crea la pantalla de nuevo. No debe perderse ningún video. */
    @Test fun alGirarNoSePierdeNada() {
        if (caso != "dos") return
        val pantalla = instrumentos.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as MainActivity
        fun textos(p: Activity) = p.findViewById<ViewGroup>(R.id.videos).let { lista ->
            List(lista.childCount) { lista.getChildAt(it).findViewById<EditText>(R.id.textoCortes).text.toString() }
        }
        val espia = instrumentos.addMonitor(MainActivity::class.java.name, null, false)
        instrumentos.runOnMainSync {
            pantalla.findViewById<Button>(R.id.botonOtroVideo).performClick()
            val lista = pantalla.findViewById<ViewGroup>(R.id.videos)
            repeat(2) { lista.getChildAt(it).findViewById<EditText>(R.id.textoCortes).setText("video $it") }
            pantalla.recreate()
        }
        val nueva = instrumentos.waitForMonitorWithTimeout(espia, 10_000)
        instrumentos.waitForIdleSync()
        assertEquals(listOf("video 0", "video 1"), textos(nueva))
        instrumentos.runOnMainSync {
            nueva.findViewById<ViewGroup>(R.id.videos).getChildAt(0).findViewById<Button>(R.id.botonQuitarVideo).performClick()
        }
        assertEquals(listOf("video 1"), textos(nueva))
    }

    private fun meterEnLaGaleria(nombre: String): Uri {
        val archivo = File("/data/local/tmp/$nombre.mp4")
        val uri = app.contentResolver.insert(coleccion, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "directo-$nombre.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        })!!
        app.contentResolver.openOutputStream(uri)!!.use { salida -> archivo.inputStream().use { it.copyTo(salida, 1 shl 20) } }
        return uri
    }

    private fun meterCancion(nombre: String): Uri {
        val uri = app.contentResolver.insert(
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, nombre)
                put(MediaStore.Audio.Media.MIME_TYPE, if (nombre.endsWith("mp3")) "audio/mpeg" else "audio/mp4")
            },
        )!!
        app.contentResolver.openOutputStream(uri)!!.use { salida ->
            File("/data/local/tmp/$nombre").inputStream().use { it.copyTo(salida) }
        }
        return uri
    }

    /** Toca los botones del selector de carpetas de Android, como haría una persona. */
    private fun elegirCarpeta(pantalla: MainActivity) {
        val telefono = UiDevice.getInstance(instrumentos)
        instrumentos.runOnMainSync { pantalla.findViewById<Button>(R.id.botonAlAzar).performClick() }
        for (texto in listOf("(?i)(use this folder|allow access to .*)", "(?i)allow")) {
            val boton = telefono.wait(Until.findObject(By.text(Pattern.compile(texto)).clickable(true)), 15_000)
            if (boton == null) {
                telefono.takeScreenshot(File(app.filesDir, "2-avance.png"))
                throw AssertionError("No apareció el botón «$texto»")
            }
            boton.click()
        }
    }

    private fun videosEnLaGaleria(): Int =
        app.contentResolver.query(coleccion, arrayOf(MediaStore.Video.Media._ID), null, null, null)!!.use { it.count }

    private fun esperar(que: String, segundos: Int, listo: () -> Boolean) {
        repeat(segundos * 10) { if (listo()) return else Thread.sleep(100) }
        throw AssertionError("Se acabó el tiempo esperando $que. Estado: ${Progreso.estado}")
    }

    private fun foto(pantalla: Activity, nombre: String, id: Int) {
        instrumentos.runOnMainSync {
            val panel = pantalla.findViewById<View>(id)
            val deslizador = pantalla.findViewById<ScrollView>(R.id.deslizador)
            val lugar = Rect().also { panel.getDrawingRect(it); deslizador.offsetDescendantRectToMyCoords(panel, it) }
            // El botón de otro video se enseña abajo, para ver el apartado que tiene encima.
            val margen = if (id == R.id.botonOtroVideo) deslizador.height * 3 / 4 else 0
            deslizador.scrollTo(0, if (id == R.id.textoCortes) 0 else lugar.top - margen)
        }
        Thread.sleep(700)
        val imagen = instrumentos.uiAutomation.takeScreenshot() ?: return
        File(app.filesDir, "$nombre.png").outputStream().use { imagen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
