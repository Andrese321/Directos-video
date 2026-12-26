package com.cortesdirectos

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.view.View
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Usa la app como una persona: pega los cortes, elige el video y pulsa «Cortar». */
class PruebaCompleta {
    private val instrumentos = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentos.targetContext
    private val caso = InstrumentationRegistry.getArguments().getString("caso")!!
    private val edita = "edit" in caso || caso == "mudo" || caso == "carpeta"
    private val coleccion = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    @Test fun cortaElVideo() {
        val cortes = File("/data/local/tmp/$caso.txt").readText()
        app.contentResolver.delete(coleccion, null, null)
        val video = meterEnLaGaleria(File("/data/local/tmp/$caso.mp4"))
        val antes = videosEnLaGaleria()
        val pantalla = instrumentos.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        val cortar = pantalla.findViewById<Button>(R.id.botonCortar)

        instrumentos.runOnMainSync {
            pantalla.findViewById<EditText>(R.id.textoCortes).setText(cortes)
            pantalla.usarVideo(video)
            pantalla.findViewById<Switch>(R.id.transiciones).isChecked = edita
            if (edita && caso != "carpeta") pantalla.agregarCanciones(listOf("cancion1.mp3", "cancion2.m4a").map(::meterCancion))
        }
        esperar("el botón Cortar", 20) { cortar.isEnabled }
        if (caso == "carpeta") elegirCarpeta(pantalla)
        if (edita) esperar("las canciones", 20) { "cancion2" in pantalla.findViewById<TextView>(R.id.listaCanciones).text }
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

        instrumentos.runOnMainSync { cortar.performClick() }
        esperar("el resultado", 600) { Progreso.estado is Estado.Listo || Progreso.estado is Estado.Fallo }
        val final = Progreso.estado
        assertTrue("$final", final is Estado.Listo)
        final as Estado.Listo
        instrumentos.waitForIdleSync()
        foto(pantalla, "3-listo", R.id.panelListo)
        File(app.filesDir, "capitulos.txt").writeText(
            final.resultado.capitulos.joinToString("\n") { "${it.inicio} ${it.nombre}" }
        )
        println("$caso: ${final.segundos} s, adelanto ${final.resultado.mayorAdelanto}")
        assertEquals(antes + 1, videosEnLaGaleria())
    }

    private fun meterEnLaGaleria(archivo: File): Uri {
        val uri = app.contentResolver.insert(coleccion, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "directo-$caso.mp4")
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
            pantalla.findViewById<ScrollView>(R.id.deslizador).scrollTo(0, if (id == R.id.textoCortes) 0 else panel.top)
        }
        Thread.sleep(700)
        val imagen = instrumentos.uiAutomation.takeScreenshot() ?: return
        File(app.filesDir, "$nombre.png").outputStream().use { imagen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
