#!/bin/bash
# Instala la app en el Android simulado, corta un video y revisa el resultado.
# Uso: emulador.sh carpeta-de-videos corto|largo|seis
set -eu
videos=$1
caso=$2
app=com.cortesdirectos
mkdir -p resultado
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant $app android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb push "$videos/$caso.mp4" "/data/local/tmp/$caso.mp4" >/dev/null
adb push "pruebas/$caso.txt" "/data/local/tmp/$caso.txt" >/dev/null
adb logcat -c || true
adb shell am instrument -w -e caso "$caso" $app.test/androidx.test.runner.AndroidJUnitRunner | tee resultado/prueba.log
adb logcat -d > resultado/logcat.txt || true
for f in 1-revisar.png 2-avance.png 3-listo.png capitulos.txt; do
  adb exec-out run-as $app cat "files/$f" > "resultado/$f" || true
done
grep "System.out: $caso:" resultado/logcat.txt || true
grep -q "^OK (" resultado/prueba.log
nombre=$(adb shell ls /sdcard/Movies/Cortes | tr -d '\r')
adb pull "/sdcard/Movies/Cortes/$nombre" "$videos/cortado.mp4" >/dev/null
echo "Resultado: $nombre"
python3 pruebas/verificar.py "$videos/$caso.mp4" "$videos/cortado.mp4" "pruebas/$caso.txt" resultado/capitulos.txt
