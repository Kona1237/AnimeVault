#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
mkdir -p .verification/media-assets
cd .verification/media-assets
for i in 0 1 2 3 4 5 6 7 8 9; do
    ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=160x96:rate=12:duration=5" \
        -vf "hue=h=$((i * 32))" -an -c:v libx264 -threads 1 -g 12 -pix_fmt yuv420p -movflags +faststart "$i.mp4"
    ffmpeg -loglevel error -y -i "$i.mp4" -c copy -f hls -hls_time 1 -hls_list_size 0 \
        -hls_segment_filename "$i-%d.ts" "$i.m3u8"
done
sed 's|^0-0.ts|https://foreign.invalid/segment.ts|' 0.m3u8 > blocked.m3u8
echo 'invalid playlist' > broken.m3u8
