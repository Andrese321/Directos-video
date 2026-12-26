#!/bin/bash
# Crea un video inventado, parecido a los de YouTube: H.264 con cuadros B y AAC.
# Uso: generar.sh carpeta corto|largo|seis|editar|mudo|editarseis|carpeta
set -eu
cd "$1"
caso=$2
case $caso in
  corto|editar|mudo|carpeta) trozo=60; total=60; tamano=640x360; calidad=600k ;;
  largo) trozo=97; total=7620; tamano=1280x720; calidad=1500k ;;  # 2 h 7 min
  seis|editarseis) trozo=97; total=22200; tamano=1280x720; calidad=1500k ;; # 6 h 10 min, más de 4 GB
esac
# YouTube etiqueta el color como BT.709. El mudo va sin etiqueta, como algunas grabaciones.
color="-colorspace bt709 -color_primaries bt709 -color_trc bt709"
convertir=",scale=out_color_matrix=bt709"
if [ $caso = mudo ]; then color=""; convertir=""; fi
ffmpeg -v error -y -f lavfi -i "testsrc2=s=$tamano:r=30,noise=alls=12:allf=t,format=rgb24$convertir" -t $trozo \
  -c:v libx264 -preset veryfast -bf 3 -b_strategy 0 -g 150 -keyint_min 150 -sc_threshold 0 \
  $color -b:v $calidad -pix_fmt yuv420p "$caso-trozo.mp4" &
ffmpeg -v error -y -f lavfi -i "anoisesrc=r=44100:a=0.1" -t $trozo -c:a aac -b:a 128k -ac 2 "$caso-trozo.aac" &
wait
# Para los largos se repite el trozo sin volver a comprimir.
veces=$((total / trozo + 1))
for _ in $(seq $veces); do cat "$caso-trozo.aac"; done > "$caso.aac"
# El corto se deja normal, con el silencio técnico de 23 ms al principio que lleva casi todo MP4.
if [ $caso = mudo ]; then
  cp mudo-trozo.mp4 mudo.mp4
elif [ $total = 60 ]; then
  ffmpeg -v error -y -i "$caso-trozo.mp4" -f lavfi -i "anoisesrc=r=44100:a=0.1" -c:v copy -c:a aac -b:a 128k -ac 2 -t $total "$caso.mp4"
else
  ffmpeg -v error -y -stream_loop $veces -i "$caso-trozo.mp4" -i "$caso.aac" -map 0:v -map 1:a -c copy -t $total "$caso.mp4"
fi
rm "$caso-trozo.mp4" "$caso-trozo.aac" "$caso.aac"
# Dos canciones de un solo tono, para saber cuál suena en cada momento.
ffmpeg -v error -y -f lavfi -i "sine=f=440:r=44100,volume=4" -t 9 -c:a libmp3lame cancion1.mp3
ffmpeg -v error -y -f lavfi -i "sine=f=660:r=48000,volume=4" -t 6 -ac 2 -c:a aac cancion2.m4a
ls -l
