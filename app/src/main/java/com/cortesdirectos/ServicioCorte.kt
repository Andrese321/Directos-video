package com.cortesdirectos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportException
import java.io.File
import kotlin.concurrent.thread

/**
 * Hace el trabajo largo. Al ser un «servicio en primer plano» (con notificación),
 * Android lo deja seguir aunque salgas de la app o apagues la pantalla.
 */
class ServicioCorte : Service() {

    @Volatile private var cancelado = false
    private var hilo: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCELAR) {
            cancelado = true
            if (hilo == null) stopSelf()
            return START_NOT_STICKY
        }
        if (hilo != null) return START_NOT_STICKY // ya hay un trabajo en marcha

        val videos = intent?.getStringArrayListExtra(VIDEOS).orEmpty().map(Uri::parse)
        val textos = intent?.getStringArrayListExtra(TEXTOS).orEmpty()
        val opciones = Opciones(
            transiciones = intent?.getBooleanExtra(TRANSICIONES, false) ?: false,
            canciones = intent?.getStringArrayListExtra(CANCIONES).orEmpty(),
            volumenMusica = intent?.getIntExtra(VOLUMEN, 20) ?: 20,
            intro = intent?.getStringExtra(INTRO),
            outro = intent?.getStringExtra(OUTRO),
        )
        if (videos.isEmpty() || videos.size != textos.size) {
            stopSelf()
            return START_NOT_STICKY
        }

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CANAL, "Avance del corte", NotificationManager.IMPORTANCE_LOW)
        )
        val inicial = Estado.Trabajando(0, 1, leerVarios(textos).cortes.size.coerceAtLeast(1), "Preparando", null)
        Progreso.publicar(inicial)
        startForeground(1, notificacion(inicial), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        hilo = thread(name = "cortador") {
            // Evita que el procesador se duerma con la pantalla apagada.
            val despierto = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cortes:cortador")
            despierto.acquire(10 * 60 * 60 * 1000L)
            val final = try {
                trabajar(videos, textos, opciones)
            } catch (e: Cancelado) {
                Estado.Reposo
            } catch (e: ErrorDeCorte) {
                Estado.Fallo(e.message!!)
            } catch (e: Exception) {
                Estado.Fallo(explicar(e))
            } finally {
                if (despierto.isHeld) despierto.release()
            }
            Progreso.publicar(final)
            stopForeground(STOP_FOREGROUND_REMOVE)
            if (final !is Estado.Reposo) {
                getSystemService(NotificationManager::class.java).notify(2, notificacion(final))
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelado = true
        super.onDestroy()
    }

    private fun trabajar(videos: List<Uri>, textos: List<String>, opciones: Opciones): Estado {
        val archivo = leerVarios(textos)
        val comienzo = SystemClock.elapsedRealtime()
        // Sin cortes se usa el video entero, y se conserva su nombre.
        val titulo = archivo.titulo.ifEmpty {
            if (archivo.cortes.isEmpty()) nombreDe(this, videos.first()).substringBeforeLast('.') + " editado" else ""
        }
        val nombre = nombreDeArchivo(titulo) + ".mp4"
        val datos = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, nombre)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Cortes")
            put(MediaStore.Video.Media.IS_PENDING, 1) // oculto hasta que esté completo
        }
        val coleccion = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val destino = contentResolver.insert(coleccion, datos)
            ?: throw ErrorDeCorte("No pude crear el video nuevo en la galería.")

        var ultimoAviso = 0L
        // Para calcular lo que falta: desde cuándo avanza y desde qué punto (puede haber partes ya hechas).
        var desde = comienzo
        var base = -1L
        val avisar = { hecho: Long, total: Long, parte: Int, partes: Int, descripcion: String ->
            val ahora = SystemClock.elapsedRealtime()
            if (base < 0 || hecho <= base) {
                base = hecho
                desde = ahora
            }
            if (ahora - ultimoAviso >= 1000) {
                ultimoAviso = ahora
                val pasado = ahora - desde
                val restante = if (pasado > 2000) pasado * (total - hecho) / (hecho - base) / 1000 else null
                val estado = Estado.Trabajando((hecho * 100 / total).toInt(), parte, partes, descripcion, restante)
                Progreso.publicar(estado)
                getSystemService(NotificationManager::class.java).notify(1, notificacion(estado))
            }
        }

        // Aquí guarda Editor las partes terminadas. Si algo falla se quedan, para seguir desde ahí.
        val carpeta = File(externalCacheDir ?: cacheDir, "partes")
        try {
            val resultado = contentResolver.openFileDescriptor(destino, "rw")!!.use { salida ->
                if (opciones.soloCopiar(videos.size)) {
                    Cortador(this, videos.first()).cortar(archivo.cortes, salida.fileDescriptor, { cancelado }) { hecho, total, corte ->
                        avisar(hecho, total, archivo.cortes.indexOf(corte) + 1, archivo.cortes.size, corte.descripcion)
                    }
                } else {
                    Editor(this, videos, carpeta).editar(archivo.cortes, opciones, salida.fileDescriptor, { cancelado }, avisar)
                }
            }
            carpeta.deleteRecursively()
            contentResolver.update(destino, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return Estado.Listo(destino, nombre, resultado, (SystemClock.elapsedRealtime() - comienzo) / 1000)
        } catch (e: Exception) {
            contentResolver.delete(destino, null, null) // no dejar un video a medias
            if (e is Cancelado) carpeta.deleteRecursively()
            throw e
        }
    }

    @OptIn(UnstableApi::class)
    private fun explicar(e: Exception): String {
        val sinEspacio = generateSequence<Throwable>(e) { it.cause }
            .any { it is ErrnoException && it.errno == OsConstants.ENOSPC }
        val libre = Environment.getExternalStorageDirectory().usableSpace / 1_000_000
        if (e is ExportException) Log.e("Cortes", "Media3 falló", e)
        val detalle = if (e is ExportException) e.errorCodeName else "${e.javaClass.simpleName} ${e.message.orEmpty()}"
        return if (sinEspacio || libre < 100) "No queda espacio en el teléfono. Libera un poco e inténtalo otra vez."
        else "Algo falló al cortar: $detalle"
    }

    private fun notificacion(estado: Estado): Notification {
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val aviso = Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_tijeras)
            .setContentIntent(abrir)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
        when (estado) {
            is Estado.Trabajando -> {
                val cancelar = PendingIntent.getService(this, 1, intentCancelar(this), PendingIntent.FLAG_IMMUTABLE)
                aviso.setContentTitle("Cortando el directo").setContentText(estado.texto())
                    .setProgress(100, estado.porcentaje, false).setOngoing(true)
                    .addAction(Notification.Action.Builder(null, "Cancelar", cancelar).build())
            }
            is Estado.Listo -> aviso.setContentTitle("Tu video está listo").setContentText(estado.nombre)
            is Estado.Fallo -> aviso.setContentTitle("No se pudo cortar").setContentText(estado.mensaje)
            Estado.Reposo -> Unit
        }
        return aviso.build()
    }

    companion object {
        private const val CANAL = "avance"
        private const val VIDEOS = "videos"
        private const val TEXTOS = "textos"
        private const val TRANSICIONES = "transiciones"
        private const val CANCIONES = "canciones"
        private const val VOLUMEN = "volumen"
        private const val INTRO = "intro"
        private const val OUTRO = "outro"
        private const val CANCELAR = "cancelar"

        fun intentCortar(contexto: Context, videos: List<Uri>, textos: List<String>, opciones: Opciones): Intent =
            Intent(contexto, ServicioCorte::class.java)
                .putStringArrayListExtra(VIDEOS, ArrayList(videos.map(Uri::toString)))
                .putStringArrayListExtra(TEXTOS, ArrayList(textos))
                .putExtra(TRANSICIONES, opciones.transiciones)
                .putStringArrayListExtra(CANCIONES, ArrayList(opciones.canciones))
                .putExtra(VOLUMEN, opciones.volumenMusica)
                .putExtra(INTRO, opciones.intro)
                .putExtra(OUTRO, opciones.outro)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply {
                    // Pasa el permiso para leer cada archivo elegido.
                    (videos + (opciones.canciones + listOfNotNull(opciones.intro, opciones.outro)).map(Uri::parse)).forEach { uri ->
                        clipData?.addItem(ClipData.Item(uri)) ?: run { clipData = ClipData.newRawUri("archivos", uri) }
                    }
                }

        fun intentCancelar(contexto: Context): Intent =
            Intent(contexto, ServicioCorte::class.java).setAction(CANCELAR)
    }
}

/** El nombre de un archivo del teléfono. */
fun nombreDe(contexto: Context, uri: Uri): String = runCatching {
    contexto.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment ?: "Sin nombre"
