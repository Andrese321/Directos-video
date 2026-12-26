#!/bin/bash
# Crea un video inventado, parecido a los de YouTube: H.264 con cuadros B y AAC.
# Uso: generar.sh carpeta corto|largo|seis
set -eu
cd "$1"
caso=$2
case $caso in
  corto) trozo=60; total=60; tamano=640x360; calidad=600k ;;
  largo) trozo=97; total=7620; tamano=1280x720; calidad=1500k ;;  # 2 h 7 min
  seis)  trozo=97; total=22200; tamano=1280x720; calidad=1500k ;; # 6 h 10 min, más de 4 GB
esac
ffmpeg -v error -y -f lavfi -i "testsrc2=s=$tamano:r=30,noise=alls=12:allf=t" -t $trozo \
  -c:v libx264 -preset veryfast -bf 3 -b_strategy 0 -g 150 -keyint_min 150 -sc_threshold 0 \
  -b:v $calidad -pix_fmt yuv420p "$caso-trozo.mp4" &
ffmpeg -v error -y -f lavfi -i "anoisesrc=r=44100:a=0.1" -t $trozo -c:a aac -b:a 128k -ac 2 "$caso-trozo.aac" &
wait
# Para los largos se repite el trozo sin volver a comprimir.
veces=$((total / trozo + 1))
for _ in $(seq $veces); do cat "$caso-trozo.aac"; done > "$caso.aac"
# El corto se deja normal, con el silencio técnico de 23 ms al principio que lleva casi todo MP4.
if [ $caso = corto ]; then
  ffmpeg -v error -y -i corto-trozo.mp4 -f lavfi -i "anoisesrc=r=44100:a=0.1" -c:v copy -c:a aac -b:a 128k -ac 2 -t $total corto.mp4
else
  ffmpeg -v error -y -stream_loop $veces -i "$caso-trozo.mp4" -i "$caso.aac" -map 0:v -map 1:a -c copy -t $total "$caso.mp4"
fi
rm "$caso-trozo.mp4" "$caso-trozo.aac" "$caso.aac"
ls -l "$caso.mp4"
