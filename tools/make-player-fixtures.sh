#!/usr/bin/env bash
# Synthetic sources only. No network input. Regenerate from the repository root.
set -eu
out=app/src/test/resources/player
mkdir -p "$out"
video() {
    ffmpeg -v error -y -f lavfi -i "color=c=$1:s=$2:r=5:d=6" -an -c:v libx264 -threads 1 \
        -g 5 -movflags +faststart "$out/$3.mp4"
}
audio() {
    ffmpeg -v error -y -f lavfi -i "sine=frequency=$1:sample_rate=16000:duration=6" \
        -c:a aac -b:a 16k -movflags +faststart "$out/$2.m4a"
}
video green 160x90 16
video red 320x180 32
audio 440 30216
audio 880 30280
# Six seconds of silent, 24-bit FLAC in an ISO BMFF container for DASH selection.
ffmpeg -v error -y -f lavfi -i anullsrc=r=48000:cl=stereo -t 6 -c:a flac -sample_fmt s32 \
    -bits_per_raw_sample 24 -strict experimental -map_metadata -1 -fflags +bitexact -flags:a +bitexact \
    -threads 1 -f mp4 "$out/30251.m4a"
ffmpeg -v error -y -i "$out/16.mp4" -c copy -f mpegts "$out/live.ts"
for file in "$out"/*; do
    ffmpeg -xerror -v error -i "$file" -f null -
    ffprobe -v error -show_entries stream=codec_name,width,duration -of csv "$file"
done
