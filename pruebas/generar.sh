#!/bin/bash
# Crea los videos inventados, parecidos a los de YouTube: H.264 con cuadros B y AAC.
set -eu
cd "$1"
crear() { # segundos tamaño bitrate archivo
  ffmpeg -v error -y -f lavfi -i "testsrc2=s=$2:r=30,noise=alls=12:allf=t" \
    -f lavfi -i "anoisesrc=r=44100:a=0.1" -t "$1" -c:v libx264 -preset veryfast -bf 3 -b_strategy 0 \
    -g 150 -keyint_min 150 -sc_threshold 0 -b:v "$3" -pix_fmt yuv420p -c:a aac -b:a 128k -ac 2 "$4"
}
crear 60 640x360 600k corto.mp4 &
crear 97 1280x720 1500k trozo.mp4 &
wait
# 2 h 7 min en 720p, repitiendo el trozo sin volver a comprimir.
ffmpeg -v error -y -stream_loop 78 -i trozo.mp4 -c copy -t 7620 largo.mp4
rm trozo.mp4
ls -lh
