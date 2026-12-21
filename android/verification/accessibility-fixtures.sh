#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
mkdir -p .verification/media-assets
cd .verification/media-assets

encode() {
    ffmpeg -nostdin -loglevel error -y -cpucount 1 -filter_threads 1 "$@"
}

# Distinct tones make a track switch audible without speech samples.
encode -f lavfi -i testsrc2=size=160x96:rate=12:duration=30 \
    -f lavfi -i sine=frequency=440:sample_rate=32000:duration=30 \
    -f lavfi -i sine=frequency=880:sample_rate=32000:duration=30 \
    -map 0:v -map 1:a -map 2:a -c:v libx264 -threads 1 -g 24 -bf 0 \
    -sc_threshold 0 -pix_fmt yuv420p -c:a aac -b:a 48k \
    -metadata:s:a:0 language=pol -metadata:s:a:1 language=pol \
    -metadata:s:a:0 handler_name="Polski" -metadata:s:a:1 handler_name="Polski - audiodeskrypcja" \
    -disposition:a:0 default -disposition:a:1 visual_impaired -movflags +faststart roles.mp4

for part in video pl ad; do
    case "$part" in
        video) stream=0:v:0 ;;
        pl) stream=0:a:0 ;;
        ad) stream=0:a:1 ;;
    esac
    encode -i roles.mp4 -ss 0 -map "$stream" -c copy -f hls \
        -hls_time 2 -hls_playlist_type vod \
        -hls_segment_filename "roles-$part-%d.ts" "roles-$part.m3u8"
done

cat > roles.m3u8 <<'EOF'
#EXTM3U
#EXT-X-VERSION:3
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Polski",LANGUAGE="pl",DEFAULT=YES,AUTOSELECT=YES,URI="roles-pl.m3u8"
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Polski - audiodeskrypcja",LANGUAGE="pl",CHARACTERISTICS="public.accessibility.describes-video",DEFAULT=NO,AUTOSELECT=YES,URI="roles-ad.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=160x96,AUDIO="audio"
roles-video.m3u8
EOF

printf 'WEBVTT\n\n00:00:00.000 --> 00:00:30.000\nPL\n' > roles.vtt

{
    printf 'WEBVTT\n\n'
    for i in $(seq 0 29); do
        printf '00:00:%02d.000 --> 00:00:%02d.000\nC%02d\n\n' "$i" "$((i+1))" "$i"
    done
} > seek.vtt
