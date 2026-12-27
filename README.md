# Cortes

App de Android que recorta un directo. Le das el archivo de cortes y el video, y crea
un solo MP4 con las partes en orden. Todo pasa en el teléfono: la app no usa internet.

## Instalar
1. En el teléfono, abre **Releases** en este repositorio y descarga `Cortes.apk` de la versión más nueva.
2. Ábrelo y acepta instalar apps de esa fuente. Hace falta Android 10 o más nuevo.

## Usar
1. Pega los cortes o abre el archivo.
2. Elige el directo que descargaste.
   ¿Son varios directos? Pulsa **Añadir otro video**: cada uno lleva sus cortes, y se unen en orden.
   ¿El video ya está editado? Deja los cortes vacíos: se usa entero y solo se le pone la intro, la outro o la música.
3. Si quieres, añade canciones de fondo y ajusta su volumen. Suenan en orden; si no alcanzan, se repiten.
4. Revisa la lista y pulsa **Cortar**. Puedes apagar la pantalla.
5. El video queda en `Movies/Cortes`. Copia los capítulos para YouTube.

Hay dos modos, y la app elige según lo que pongas:

| | Con transiciones o música | Sin nada (rápido) |
|---|---|---|
| Cómo trabaja | Crea el video de nuevo | Copia los trozos tal cual |
| Cortes | Exactos | Pueden empezar unos segundos antes |
| Tiempo | Más largo | Muy corto |

## El código, en `app/src/main/java/com/cortesdirectos`

| Archivo | Qué hace |
|---|---|
| `Cortes.kt` | Lee el texto de los cortes. Es el mejor para empezar a aprender. |
| `Plan.kt` | Decide qué trozos copiar y calcula los capítulos. |
| `Edicion.kt` | Calcula los fundidos y reparte las canciones. |
| `Cortador.kt` | Modo rápido: copia los trozos al video nuevo. |
| `Editor.kt` | Crea el video con transiciones y música, usando Media3. |
| `Union.kt` | Pega las partes que hizo `Editor.kt` y les pone el sonido. |
| `Progreso.kt` | Guarda en qué va el trabajo. |
| `ServicioCorte.kt` | Trabaja en segundo plano y muestra la notificación. |
| `MainActivity.kt` | La pantalla. Su diseño está en `res/layout/pantalla.xml`. |
| `BloqueVideo.kt` | El apartado de cada video. Su diseño está en `res/layout/video.xml`. |

En cada cambio, GitHub crea la app y corta videos de 1 minuto, 2 horas y 6 horas en un
Android simulado (`pruebas/`). Solo publica la versión si todo sale bien.
