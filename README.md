# Cortes

App de Android que recorta un directo. Le das el archivo de cortes y el video, y crea
un solo MP4 con las partes en orden. Todo pasa en el teléfono: la app no usa internet.

## Instalar
1. En el teléfono, abre **Releases** en este repositorio y descarga `Cortes.apk` de la versión más nueva.
2. Ábrelo y acepta instalar apps de esa fuente. Hace falta Android 10 o más nuevo.

## Usar
1. Pega los cortes o abre el archivo.
2. Elige el directo que descargaste.
3. Revisa la lista y pulsa **Cortar**. Puedes apagar la pantalla.
4. El video queda en `Movies/Cortes`. Copia los capítulos corregidos para YouTube.

Cada parte puede empezar un poco antes de lo que pediste. Es porque el video no se vuelve
a comprimir y solo se puede empezar en una imagen completa («cuadro clave»).

## El código, en `app/src/main/java/com/cortesdirectos`

| Archivo | Qué hace |
|---|---|
| `Cortes.kt` | Lee el texto de los cortes. Es el mejor para empezar a aprender. |
| `Plan.kt` | Decide qué trozos copiar y calcula los capítulos. |
| `Cortador.kt` | Copia los trozos al video nuevo. |
| `Progreso.kt` | Guarda en qué va el trabajo. |
| `ServicioCorte.kt` | Trabaja en segundo plano y muestra la notificación. |
| `MainActivity.kt` | La pantalla. Su diseño está en `res/layout/pantalla.xml`. |

En cada cambio, GitHub crea la app y corta un video de 1 minuto y otro de 2 horas en un
Android simulado (`pruebas/`). Solo publica la versión si todo sale bien.
