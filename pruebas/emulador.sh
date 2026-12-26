#!/bin/bash
# Instala la app en el Android simulado, corta los dos videos y revisa el resultado.
set -eu
videos=$1
mkdir -p resultado
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant com.cortesdirectos android.permission.POST_NOTIFICATIONS 2>/dev/null || true
probar() { # caso cortes nombre-del-resultado
  adb push "$videos/$1.mp4" "/data/local/tmp/$1.mp4" >/dev/null
  adb push "$2" "/data/local/tmp/$1.txt" >/dev/null
  adb logcat -c || true
  adb shell am instrument -w -e caso "$1" com.cortesdirectos.test/androidx.test.runner.AndroidJUnitRunner | tee "resultado/$1.log"
  adb logcat -d > "resultado/$1-logcat.txt" || true
  adb shell rm "/data/local/tmp/$1.mp4"
  for f in 1-revisar.png 2-avance.png 3-listo.png capitulos.txt; do
    adb exec-out run-as com.cortesdirectos cat "files/$f" > "resultado/$1-$f" || true
  done
  grep -q "^OK (" "resultado/$1.log"
  grep "System.out: $1:" "resultado/$1-logcat.txt" || true
  adb pull "/sdcard/Movies/Cortes/$3.mp4" "$videos/$1-cortado.mp4" >/dev/null
  python3 pruebas/verificar.py "$videos/$1.mp4" "$videos/$1-cortado.mp4" "$2" "resultado/$1-capitulos.txt"
}
probar corto pruebas/corto.txt "PRUEBA CORTA"
probar largo pruebas/episodio1.txt "EPISODIO 1 PREPARATIVOS PARA EL STAR PIERCER"
