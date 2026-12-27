"""Revisa un video con transiciones y música comparando imagen y sonido con el original.

Uso: verificar_edicion.py original.mp4 resultado.mp4 cortes.txt capitulos.txt
Si hay un segundo video (original-2.mp4 con cortes-2.txt), sus partes van después.
Si hay original-intro.mp4 y original-outro.mp4, van enteros delante y detrás. Sin cortes, se usa el video entero.
Las canciones de prueba son un tono de 440 Hz (9 s) y otro de 660 Hz (6 s), al 20 % de volumen.
"""
import os
import re
import subprocess
import sys

import numpy as np

original, resultado, cortes_txt, capitulos_txt = sys.argv[1:]
segundo = original.replace(".mp4", "-2.mp4")
fuentes = [(original, cortes_txt)]
if os.path.exists(segundo):
    fuentes.append((segundo, cortes_txt.replace(".txt", "-2.txt")))
R = 16000
W, H = 160, 90


def correr(*orden):
    return subprocess.run(orden, check=True, capture_output=True).stdout


def cuadros(archivo, desde, dura):
    """Cuadros pequeños en color de verdad (RGB), a 30 por segundo exactos."""
    crudo = correr("ffmpeg", "-v", "error", "-ss", f"{desde:.3f}", "-i", archivo, "-t", f"{dura:.3f}", "-map", "0:v",
                   "-vf", f"fps=30,scale={W}:{H}:flags=area,format=rgb24", "-f", "rawvideo", "-")
    return np.frombuffer(crudo, np.uint8).reshape(-1, H, W * 3).astype(np.float32)


def luz(archivo, desde, dura):
    """Solo la luz de cada punto, sin color: no depende de la norma de color que anote cada compresor."""
    crudo = correr("ffmpeg", "-v", "error", "-ss", f"{desde:.3f}", "-i", archivo, "-t", f"{dura:.3f}", "-map", "0:v",
                   "-vf", f"fps=30,extractplanes=y,scale={W}:{H}:flags=area", "-f", "rawvideo", "-pix_fmt", "gray", "-")
    return np.frombuffer(crudo, np.uint8).reshape(-1, H, W).astype(np.float32)


def sonido(archivo, desde, dura):
    crudo = correr("ffmpeg", "-v", "error", "-ss", f"{desde:.3f}", "-i", archivo, "-t", f"{dura:.3f}", "-map", "0:a",
                   "-ac", "1", "-ar", str(R), "-f", "s16le", "-")
    return np.frombuffer(crudo, np.int16).astype(np.float64) / 32768


def tono(x, hz):
    t = np.arange(len(x)) / R
    return 2 * abs(np.mean(x * np.exp(-2j * np.pi * hz * t)))


def pistas(archivo):
    return correr("ffprobe", "-v", "error", "-show_entries", "stream=codec_type", "-of", "csv=p=0", archivo).decode().split()


seg = lambda h, m, s: int(h) * 3600 + int(m) * 60 + int(s)
cortes, capitulo, capitulos = [], "", []
for archivo, linea in ((v, l) for v, t in fuentes for l in open(t, encoding="utf-8")):
    m = re.match(r"(\d+):(\d+):(\d+) - (\d+):(\d+):(\d+)", linea)
    if m:
        g = m.groups()
        inicio = sum(c[1] - c[0] for c in cortes)
        if not cortes or cortes[-1][2] != capitulo:
            capitulos.append(inicio)
        cortes.append((seg(*g[:3]), seg(*g[3:]), capitulo, archivo))
    elif linea.strip():
        capitulo = linea.strip()
largo = lambda f: round(float(correr("ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", f)))
entero = not cortes
if entero:
    cortes = [(0, largo(original), "", original)]
cuerpo = sum(c[1] - c[0] for c in cortes)
espera = 0  # cuándo empieza la música: después de la intro
intro, outro = (original.replace(".mp4", f"-{x}.mp4") for x in ("intro", "outro"))
if os.path.exists(intro):
    espera = largo(intro)
    cortes = [(0, espera, "", intro)] + cortes + [(0, largo(outro), "", outro)]
    capitulos = [c + espera if c else 0 for c in capitulos]
total = sum(c[1] - c[0] for c in cortes)

dura = float(correr("ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", resultado))
print("color:", *[correr("ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "stream=color_space,color_range,width,height,bit_rate",
                         "-of", "csv=p=0", f).decode().strip() for f in [v for v, _ in fuentes] + [resultado]], sep="  ")
print(f"dura {dura:.2f} s, esperaba {total}; pistas: {pistas(resultado)}")
assert abs(dura - total) < 0.15
assert [int(l.split()[0]) / 1e6 for l in open(capitulos_txt, encoding="utf-8")] == capitulos

nuevo = cuadros(resultado, 0, total + 1)
luces = luz(resultado, 0, total + 1)
mezcla = sonido(resultado, 0, total + 1)
fallos, base = [], 0
for a, b, _, archivo in cortes:
    con_sonido = "audio" in pistas(archivo)
    # Imagen: cada cuadro debe ser el mismo del original, con un cuadro de margen.
    fuente = cuadros(archivo, a, b - a)
    movidos, parecido = [], []
    for i in range(20, len(fuente) - 20, 7):
        n = nuevo[base * 30 + i]
        d = [np.abs(fuente[j] - n).mean() for j in range(i - 8, i + 9)]
        movidos.append(int(np.argmin(d)) - 8)
        parecido.append(min(d))
    texto = f"{os.path.basename(archivo)} parte {a}-{b}: imagen movida de {min(movidos)} a {max(movidos)} cuadros, diferencia {np.mean(parecido):.1f}"
    # Los compresores de video de los Android simulados cambian un poco el tono de los colores
    # muy vivos (cada versión hacia un lado). Aquí solo se detecta una imagen equivocada o rota.
    # Un video entero se copia sin tocarlo: tiene que quedar idéntico.
    if max(map(abs, movidos)) > 1 or np.mean(parecido) > (0.5 if entero and archivo == original else 14):
        fallos.append("imagen")
    # Brillo: normal en medio y oscuro en la unión.
    if base:
        union = nuevo[base * 30 - 2: base * 30 + 3].mean(axis=(1, 2)).min()
        normal = nuevo[int((base + 1.5) * 30)].mean()
        texto += f"; brillo en la unión {union:.0f} de {normal:.0f}"
        if union > normal * 0.5:
            fallos.append("transición")
    # Sonido: buscar el desfase entre el original y la mezcla.
    if con_sonido:
        x = sonido(archivo, a + 0.7, 1.6)
        y = mezcla[int((base + 0.7) * R): int((base + 0.7) * R) + len(x)]
        x = x[:len(y)]
        c = np.fft.irfft(np.fft.rfft(y, 2 * len(x)) * np.conj(np.fft.rfft(x, 2 * len(x))))
        k = int(np.argmax(c))
        k = k - 2 * len(x) if k > len(x) else k
        texto += f"; sonido movido {k / R * 1000:.1f} ms"
        # El desfase no se acumula: son hasta 9,6 ms fijos más lo que falte para el siguiente paquete de
        # sonido, que dura 23,2 ms como mucho. Total: 32,8 ms, lo que dura un cuadro de imagen.
        if abs(k / R) > 0.033:
            fallos.append("sonido")
    # Al saltar a la mitad de una parte también se tiene que ver bien.
    salto = np.abs(luz(resultado, base + (b - a) // 2, 0.5)[5] - luces[(base + (b - a) // 2) * 30 + 5]).mean()
    texto += f"; al saltar cambia {salto:.1f}"
    if salto > 3:
        fallos.append("saltar")
    print(texto)
    base += b - a

if not (entero and espera):  # el caso «solointro» no lleva música
    musica = mezcla[espera * R:]
    # Música: 440 Hz durante 9 s, 660 Hz durante 6 s y vuelta a empezar. Al azar puede ir al revés.
    empieza_440 = tono(musica[:R], 440) > tono(musica[:R], 660)
    es_440 = lambda t: t % 15 < 9 if empieza_440 else t % 15 >= 6
    assert empieza_440 or "carpeta" in cortes_txt, "la primera canción no es la que toca"
    for t in range(cuerpo):
        x = musica[t * R + R // 4: t * R + 3 * R // 4]
        la, mi = tono(x, 440), tono(x, 660)
        primera = es_440(t)
        fuerte, otra = (la, mi) if primera else (mi, la)
        ultimo = t >= cuerpo - 3
        ok = fuerte > 3 * otra and (0.04 < fuerte < 0.2 or ultimo)
        print(f"  segundo {t}: 440 Hz {la:.3f}, 660 Hz {mi:.3f}{'' if ok or ultimo else '  <-- MAL'}")
        if not ok and not ultimo:
            fallos.append("música")
    if tono(musica[int((cuerpo - 0.4) * R): int(cuerpo * R)], 440 if es_440(cuerpo - 1) else 660) > 0.03:
        fallos.append("la música no se apaga al final")
    if espera and max(tono(x, hz) for x in (mezcla[:(espera - 1) * R], mezcla[(espera + cuerpo) * R:]) for hz in (440, 660)) > 0.01:
        fallos.append("la música suena en la intro o en la outro")

assert not fallos, sorted(set(fallos))
print("BIEN")
