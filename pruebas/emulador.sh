#!/bin/bash
# Instala la app en el Android simulado, corta un video y revisa el resultado.
# Uso: emulador.sh carpeta-de-videos caso (los casos están en generar.sh)
set -eu
videos=$1
caso=$2
app=com.cortesdirectos
mkdir -p resultado
# Si el simulador se congela, mejor fallar pronto que esperar hasta el límite.
adb() { timeout -k 5 "${LIMITE:-120}" adb "$@"; }
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant $app android.permission.POST_NOTIFICATIONS 2>/dev/null || true
df -h / | tail -1
echo "Memoria por app: $(adb shell getprop dalvik.vm.heapgrowthlimit) normal, $(adb shell getprop dalvik.vm.heapsize) máximo"
for n in $caso $caso-2 $caso-intro $caso-outro; do
  [ -f "$videos/$n.mp4" ] || continue
  # -Z: sin comprimir, que un video ya viene comprimido.
  adb push -Z "$videos/$n.mp4" "/data/local/tmp/$n.mp4" >/dev/null
  [ ! -f "pruebas/$n.txt" ] || adb push "pruebas/$n.txt" "/data/local/tmp/$n.txt" >/dev/null
done
adb push "$videos/cancion1.mp3" "$videos/cancion2.m4a" /data/local/tmp/ >/dev/null
if [ $caso = carpeta ]; then
  # Una canción en la carpeta y otra en una carpeta de dentro, más un archivo que no es música.
  adb shell mkdir -p /sdcard/Music/Tranquilas
  adb push "$videos/cancion1.mp3" /sdcard/Music/ >/dev/null
  adb push "$videos/cancion2.m4a" /sdcard/Music/Tranquilas/ >/dev/null
  adb push pruebas/carpeta.txt /sdcard/Music/ >/dev/null
fi
adb logcat -c || true
probar() {
  LIMITE=780 adb shell am instrument -w -e caso "$caso" $app.test/androidx.test.runner.AndroidJUnitRunner | tee resultado/prueba.log
}
probar
if grep -q "SIMULADOR MAL ARRANCADO" resultado/prueba.log; then
  # El límite de memoria llegó tarde. Ahora ya está puesto: basta con que Android vuelva a leerlo.
  adb root
  sleep 3
  adb wait-for-device
  adb shell 'stop; setprop sys.boot_completed 0; start'
  for _ in $(seq 60); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 2; done
  sleep 10
  adb unroot || true
  sleep 3
  adb wait-for-device
  probar
fi
adb logcat -d > resultado/logcat.txt || true
for f in 1-revisar.png 2-avance.png 3-listo.png capitulos.txt; do
  if adb shell run-as $app ls "files/$f" >/dev/null 2>&1; then
    adb exec-out run-as $app cat "files/$f" > "resultado/$f"
  fi
done
grep "System.out: $caso:" resultado/logcat.txt || true
if ! grep -q "^OK (" resultado/prueba.log; then
  grep -E "cortesdirectos|MediaMetadata|MediaExtractor|MPEG4|Cortes|Transformer|AndroidRuntime|avc: +denied" resultado/logcat.txt | tail -40
  exit 1
fi
nombre=$(adb shell ls /sdcard/Movies/Cortes | tr -d '\r')
adb pull "/sdcard/Movies/Cortes/$nombre" "$videos/cortado.mp4" >/dev/null
echo "Resultado: $nombre"
revisor=verificar.py
case $caso in *edit*|mudo|carpeta|dos*|*intro)
  revisor=verificar_edicion.py
  # Imagen para comparar a la vista: arriba el original, abajo el resultado.
  desde=$(grep -m1 -oE '^[0-9]+:[0-9]+:[0-9]+' "pruebas/$caso.txt" || echo 0)
  ffmpeg -v error -y -ss "$desde" -i "$videos/$caso.mp4" -i "$videos/cortado.mp4" -filter_complex \
    "[0:v]trim=start=1,scale=640:360,format=rgb24[a];[1:v]trim=start=1,scale=640:360,format=rgb24[b];[a][b]vstack" \
    -frames:v 1 resultado/4-comparar.png
esac
python3 pruebas/$revisor "$videos/$caso.mp4" "$videos/cortado.mp4" "pruebas/$caso.txt" resultado/capitulos.txt
