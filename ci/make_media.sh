#!/usr/bin/env bash
# Makes the video the pretend servers send: slow color gradients, which also look fine in screenshots.
set -euo pipefail
mkdir -p "$1"
make() { # FILE SECONDS TONE C0 C1 C2 [more ffmpeg options]
  ffmpeg -y -loglevel error -f lavfi -i "gradients=size=640x360:rate=25:nb_colors=3:c0=$4:c1=$5:c2=$6:speed=0.012:seed=$3" -f lavfi -i "sine=frequency=$3" -t "$2" \
    -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -b:v 1500k -minrate 1500k -maxrate 1500k -bufsize 1500k -x264-params nal-hrd=cbr -c:a aac "${@:7}" "$1" < /dev/null
}
make "$1/live0.ts" 240 440 0x1b3a4b 0xe07a5f 0xf2cc8f -f mpegts &
make "$1/live1.ts" 240 392 0x264653 0x2a9d8f 0xe9c46a -f mpegts &
make "$1/live2.ts" 240 349 0x3d405b 0x81b29a 0xf4f1de -f mpegts &
make "$1/live3.ts" 240 523 0x49225b 0xe76f51 0xf4a261 -f mpegts &
make "$1/film.mp4" 60 330 0x143642 0xa3cef1 0xe07a5f -movflags +faststart &
for job in $(jobs -p); do wait "$job"; done
