#!/bin/bash
# Crea videos inventados, parecidos a los de YouTube: H.264 con cuadros B y AAC.
# Uso: generar.sh carpeta caso
# Casos: corto largo seis editar mudo editarseis carpeta dos dosmudo doslargos conintro solointro
# Los casos que empiezan por «dos» crean dos videos: caso.mp4 y caso-2.mp4.
set -eu
cd "$1"
caso=$2

crear() { # nombre segundos tamaño calidad [mudo|espejo|intro]
  local nombre=$1 total=$2 tamano=$3 calidad=$4 extra=${5:-} trozo=97
  [ $total -le 60 ] && trozo=$total
  local suena=$trozo
  # YouTube etiqueta el color como BT.709. El mudo va sin etiqueta, como algunas grabaciones.
  local color="-colorspace bt709 -color_primaries bt709 -color_trc bt709" filtro=",scale=out_color_matrix=bt709"
  local hz=44100 canales=2
  if [ "$extra" = mudo ]; then color=""; filtro=""; fi
  # El segundo video va en espejo, para distinguirlo del primero, y con otro formato de sonido.
  if [ "$extra" = espejo ] || [ "$extra" = intro ]; then filtro=",hflip$filtro"; hz=48000; canales=1; fi
  # El sonido de la intro acaba un poco antes que la imagen: no debe adelantar lo que viene detrás.
  if [ "$extra" = intro ]; then suena=4.5; fi
  ffmpeg -v error -y -f lavfi -i "testsrc2=s=$tamano:r=30,noise=alls=12:allf=t,format=rgb24$filtro" -t $trozo \
    -c:v libx264 -preset veryfast -bf 3 -b_strategy 0 -g 150 -keyint_min 150 -sc_threshold 0 \
    $color -b:v $calidad -pix_fmt yuv420p "$nombre-trozo.mp4"
  if [ "$extra" = mudo ]; then
    mv "$nombre-trozo.mp4" "$nombre.mp4"
  elif [ $total -le 60 ]; then
    # Normal, con el silencio técnico de 23 ms al principio que lleva casi todo MP4.
    ffmpeg -v error -y -i "$nombre-trozo.mp4" -f lavfi -i "anoisesrc=r=$hz:a=0.1:d=$suena" -c:v copy -c:a aac -b:a 128k -ac $canales \
      -t $total "$nombre.mp4"
  else
    # Para los largos se repite el trozo sin volver a comprimir.
    local veces=$((total / trozo + 1))
    ffmpeg -v error -y -f lavfi -i "anoisesrc=r=$hz:a=0.1" -t $trozo -c:a aac -b:a 128k -ac $canales "$nombre-trozo.aac"
    for _ in $(seq $veces); do cat "$nombre-trozo.aac"; done > "$nombre.aac"
    ffmpeg -v error -y -stream_loop $veces -i "$nombre-trozo.mp4" -i "$nombre.aac" -map 0:v -map 1:a -c copy -t $total "$nombre.mp4"
  fi
  rm -f "$nombre-trozo.mp4" "$nombre-trozo.aac" "$nombre.aac"
}

case $caso in
  corto|editar|carpeta) crear $caso 60 640x360 600k ;;
  mudo) crear mudo 60 640x360 600k mudo ;;
  largo) crear largo 7620 1280x720 1500k ;;                  # 2 h 7 min
  seis|editarseis) crear $caso 22200 1280x720 1500k ;;       # 6 h 10 min, más de 4 GB
  dos) crear dos 60 640x360 600k; crear dos-2 60 1280x720 1500k espejo ;;
  conintro|solointro)
    crear $caso 60 640x360 600k; crear $caso-intro 5 1280x720 1500k intro; crear $caso-outro 4 1280x720 1500k mudo ;;
  dosmudo) crear dosmudo 60 1280x720 1500k mudo; crear dosmudo-2 60 640x360 600k espejo ;;
  doslargos) crear doslargos 7620 1280x720 1500k; crear doslargos-2 22200 1280x720 1500k espejo ;;
esac
# Dos canciones de un solo tono, para saber cuál suena en cada momento.
ffmpeg -v error -y -f lavfi -i "sine=f=440:r=44100,volume=4" -t 9 -c:a libmp3lame cancion1.mp3
ffmpeg -v error -y -f lavfi -i "sine=f=660:r=48000,volume=4" -t 6 -ac 2 -c:a aac cancion2.m4a
ls -l
