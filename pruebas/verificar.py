"""Compara el video cortado con el original, paquete por paquete.

Como la app copia sin volver a comprimir, cada paquete del resultado debe existir
idéntico en el original. Así sabemos de qué momento exacto salió.
Uso: verificar.py original.mp4 resultado.mp4 cortes.txt capitulos.txt
"""
import re
import subprocess
import sys
from collections import defaultdict

original, resultado, cortes_txt, capitulos_txt = sys.argv[1:]


def paquetes(archivo, pista):
    salida = subprocess.run(
        ["ffprobe", "-v", "error", "-select_streams", pista, "-show_packets", "-show_data_hash", "md5",
         "-show_entries", "packet=pts_time,dts_time,flags,data_hash", "-of", "compact=p=0", archivo],
        check=True, capture_output=True, text=True).stdout
    lista = []
    for linea in salida.splitlines():
        d = dict(x.split("=", 1) for x in linea.split("|") if "=" in x)
        lista.append((float(d["pts_time"]), float(d["dts_time"]), "K" in d["flags"], d["data_hash"]))
    return lista


def tramos(pista, inicios):
    """Agrupa el resultado en trozos seguidos del original: [(pts nuevo, pts original), ...]"""
    fuente, nuevo = paquetes(original, pista), paquetes(resultado, pista)
    donde = defaultdict(list)
    for i, p in enumerate(fuente):
        donde[p[3]].append(i)
    grupos, anterior, dts = [], None, -1e9
    for pts, d, _, h in nuevo:
        assert d > dts, f"{pista}: los tiempos retroceden en {pts}"
        dts = d
        assert h in donde, f"{pista}: el paquete en {pts} no existe en el original"
        if anterior is None or anterior + 1 >= len(fuente) or fuente[anterior + 1][3] != h:
            objetivo = inicios[len(grupos)]
            i = min(donde[h], key=lambda i: abs(fuente[i][0] - objetivo))
            assert pista != "v:0" or fuente[i][2], f"el trozo en {pts} no empieza en un cuadro clave"
            grupos.append([])
        else:
            i = anterior + 1
        anterior = i
        grupos[-1].append((pts, fuente[i][0]))
    return grupos


seg = lambda h, m, s: int(h) * 3600 + int(m) * 60 + int(s)
cortes = []
for linea in open(cortes_txt, encoding="utf-8"):
    m = re.match(r"(\d+):(\d+):(\d+) - (\d+):(\d+):(\d+)", linea)
    if m:
        g = m.groups()
        cortes.append((seg(*g[:3]), seg(*g[3:])))

# Los mismos trozos que debería planear la app: cuadros clave cada 5 s dentro del original.
claves = [p[0] for p in paquetes(original, "v:0") if p[2]]
clave = lambda t: max(k for k in claves if k <= t + 0.001)
esperados = []
for a, b in cortes:
    if esperados and clave(a) < esperados[-1][1]:
        esperados[-1][1] = b
    else:
        esperados.append([clave(a), b])

inicios = [e[0] for e in esperados]
video, audio = tramos("v:0", inicios), tramos("a:0", inicios)
assert len(video) == len(audio) == len(esperados), (len(video), len(audio), len(esperados))
desfases = []
for (a, b), v, s in zip(esperados, video, audio):
    ini, fin = min(x[1] for x in v), max(x[1] for x in v)
    assert abs(ini - a) < 0.002, f"empieza en {ini}, esperaba {a}"
    assert b - 0.04 <= fin <= b + 0.3, f"acaba en {fin}, esperaba {b}"
    assert s[0][1] - a < 0.05 and b - s[-1][1] < 0.05, "falta sonido"
    mueve_v = [n - o for n, o in v]
    mueve_s = [n - o for n, o in s]
    assert max(mueve_v) - min(mueve_v) < 0.003, "la imagen va a saltos"
    propios = [(x - mueve_v[0]) * 1000 for x in mueve_s]
    print(f"  {a:9.2f} s: imagen empieza en {v[0][0]:.3f}, sonido en {s[0][0]:.3f}; "
          f"desfase {propios[0]:.1f} al empezar, {propios[-1]:.1f} al acabar, de {min(propios):.1f} a {max(propios):.1f} ms")
    # Android 10 pone el primer paquete de sonido del video en 0 aunque le toque hasta 23 ms después.
    # Solo se mueve ese paquete, así que no se cuenta.
    desfases += [x / 1000 for x in (propios if desfases else propios[1:])]
# Android 10 cuenta el silencio técnico con que empieza todo AAC (23 ms) y atrasa el sonido eso.
# No se nota, pero tiene que ser igual en todos los trozos: si creciera, se perdería la sincronía.
print(f"sonido respecto a la imagen: de {min(desfases) * 1000:.1f} a {max(desfases) * 1000:.1f} ms")
assert max(desfases) - min(desfases) < 0.003, "el desfase del sonido cambia de un trozo a otro"
assert max(map(abs, desfases)) < 0.025, "sonido desfasado"

# Ningún hueco ni cuadro encimado en todo el video.
pts = sorted(n for v in video for n, _ in v)
saltos = [b - a for a, b in zip(pts, pts[1:])]
assert 0.02 < min(saltos) and max(saltos) < 0.05, (min(saltos), max(saltos))

# Los capítulos de la app apuntan al momento correcto.
todos = [(n, o) for v in video for n, o in v]
for linea in open(capitulos_txt, encoding="utf-8"):
    t = int(linea.split()[0]) / 1e6
    n, o = min(todos, key=lambda x: abs(x[0] - t))
    assert abs(n - t) < 0.04 and any(-0.05 <= a - o <= 5.05 for a, _ in cortes), linea

errores = subprocess.run(["ffmpeg", "-v", "error", "-i", resultado, "-t", "120", "-f", "null", "-"],
                         capture_output=True, text=True).stderr
assert not errores, errores[:1000]
print(f"BIEN: {len(cortes)} cortes en {len(video)} trozos, {pts[-1] / 60:.1f} min")
