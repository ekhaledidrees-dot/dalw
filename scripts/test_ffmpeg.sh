#!/usr/bin/env bash
# يجرّب أوامر دلو نفسها على ffmpeg الصغير (نسخة x86_64 الساكنة). يحتاج ffmpeg وffprobe على الحاسوب لصنع العينات وفحص الناتج.
# الاستعمال: scripts/test_ffmpeg.sh
set -uo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
FF=$ROOT/app/src/main/jniLibs/x86_64/libffmpeg.so
T=$(mktemp -d); trap 'rm -r -f -- "$T"' EXIT
cd "$T"
gen() { ffmpeg -hide_banner -loglevel error -y "$@" || echo "GEN FAILED: $*"; }
V="-f lavfi -i testsrc2=size=1280x720:rate=30:duration=8"
A="-f lavfi -i sine=frequency=440:duration=8"
gen $V -c:v libx264 -pix_fmt yuv420p h264.mp4
gen $V -c:v libx265 -pix_fmt yuv420p -tag:v hvc1 hevc.mp4
gen $V -c:v libvpx-vp9 -b:v 800k -deadline realtime -cpu-used 8 vp9.webm
gen $V -c:v libsvtav1 -preset 10 av1.mp4
gen $A -c:a aac a.m4a
gen $A -c:a libopus a.webm
gen $A -c:a libmp3lame a.mp3
gen -f lavfi -i testsrc2=size=1920x1080 -frames:v 1 t.webp
gen -f lavfi -i testsrc2=size=1920x1080 -frames:v 1 t.jpg
gen -f lavfi -i testsrc2=size=640x360 -frames:v 1 t.png
printf 'WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nمرحبا بكم\n' > s.vtt
ok=0; bad=0
t() { # name outfile args...
  local name=$1 out=$2; shift 2
  if "$FF" -hide_banner -nostdin -y -loglevel error -progress pipe:1 -nostats "$@" >log 2>err && [ -s "$out" ] && { [[ $out == *.srt ]] || ffprobe -v error "$out"; }; then ok=$((ok+1)); else bad=$((bad+1)); echo "FAIL $name"; tail -n 4 err; fi
}
for i in t.webp t.jpg t.png; do t "cover $i" "c_${i#t.}.jpg" -i $i -frames:v 1 -vf "scale='min(720,iw)':-2" "c_${i#t.}.jpg"; done
t "subtitle vtt" s.srt -i s.vtt s.srt
M="-metadata title=عنوان -metadata artist=قناة"
COVER="-i c_jpg.jpg -map 0:a:0 -map 1:v:0 -c:v mjpeg -disposition:v:0 attached_pic"
t "mp3 from opus with cover" o1.mp3 -i a.webm $COVER -c:a libmp3lame -b:a 192k $M o1.mp3
t "mp3 from aac" o2.mp3 -i a.m4a -map 0:a:0 -vn -c:a libmp3lame -b:a 320k $M o2.mp3
t "m4a copy with cover" o3.m4a -i a.m4a $COVER -c:a copy $M o3.m4a
t "opus copy" o4.opus -i a.webm -map 0:a:0 -vn -c:a copy $M o4.opus
t "aac encode" o5.m4a -i a.webm -map 0:a:0 -vn -c:a aac -b:a 192k o5.m4a
gen -i h264.mp4 -i a.m4a -c copy av.mp4
t "toAudio" o7.mp3 -i av.mp4 -map 0:a:0 -vn -c:a libmp3lame -b:a 192k o7.mp3
for v in h264.mp4 hevc.mp4 av1.mp4; do t "merge $v+m4a" "m_${v%.*}.mp4" -i $v -i a.m4a -map 0:v:0 -map 1:a:0 -c copy -movflags +faststart "m_${v%.*}.mp4"; done
t "merge vp9+opus webm" m.webm -i vp9.webm -i a.webm -map 0:v:0 -map 1:a:0 -c copy m.webm
t "merge vp9+opus mkv" m.mkv -i vp9.webm -i a.webm -map 0:v:0 -map 1:a:0 -c copy m.mkv
t "merge av1+opus mp4" m_ao.mp4 -i av1.mp4 -i a.webm -map 0:v:0 -map 1:a:0 -c copy -movflags +faststart m_ao.mp4
SUB="-map 2:s:0 -metadata:s:s:0 language=ara -disposition:s:0 default"
t "subs mp4" sub.mp4 -i h264.mp4 -i a.m4a -i s.srt -map 0:v:0 -map 1:a:0 -c:v copy -c:a copy $SUB -c:s mov_text -movflags +faststart sub.mp4
t "subs mkv" sub.mkv -i vp9.webm -i a.webm -i s.srt -map 0:v:0 -map 1:a:0 -c:v copy -c:a copy $SUB -c:s srt sub.mkv
t "subs merged input" sub2.mp4 -i av.mp4 -i s.srt -map 0:v -map "0:a?" -c:v copy -c:a copy -map 1:s:0 -c:s mov_text sub2.mp4
t "segment" p-000.mp4 -i av.mp4 -map 0:v:0 -map "0:a?" -c copy -f segment -segment_time 3.00 -reset_timestamps 1 p-%03d.mp4
S="scale='if(gt(iw,ih),-2,min(360,iw))':'if(gt(iw,ih),min(360,ih),-2)'"
for v in hevc.mp4 vp9.webm h264.mp4; do t "compress $v" "x_${v%.*}.mp4" -i $v -map 0:v:0 -map "0:a:0?" -vf "$S" -c:v libx264 -preset veryfast -pix_fmt yuv420p -b:v 300000 -maxrate 450000 -bufsize 900000 -c:a aac -b:a 128k -movflags +faststart "x_${v%.*}.mp4"; done
t "trim video" cut.mp4 -ss 2.000 -to 6.000 -i av.mp4 -map 0:v:0 -map "0:a?" -c copy -avoid_negative_ts make_zero -movflags +faststart cut.mp4
t "trim mp3" cut.mp3 -ss 2.000 -to 6.000 -i a.mp3 -map 0 -c copy cut.mp3
# الصيغ القديمة: قص واستخراج صوت وتصغير.
gen $V $A -c:v mpeg4 -c:a libmp3lame old.avi
gen $V $A -c:v flv1 -c:a libmp3lame -ar 44100 old.flv
gen $V $A -c:v mpeg4 -s 704x576 -c:a aac old.3gp
gen $V $A -c:v wmv2 -c:a wmav2 old.wmv
gen $A -c:a wmav2 old.wma
gen $V -c:v libsvtav1 -preset 10 -pix_fmt yuv420p10le av1_10.mp4
for e in avi flv 3gp wmv wma; do t "trim $e" "cut_$e.$e" -ss 2.000 -to 6.000 -i old.$e -map "0:v?" -map "0:a?" -c copy -avoid_negative_ts make_zero "cut_$e.$e"; done
for e in avi flv 3gp wmv wma; do t "audio from $e" "au_$e.mp3" -i old.$e -map 0:a:0 -vn -c:a libmp3lame -b:a 192k "au_$e.mp3"; done
for v in old.wmv old.avi av1.mp4 av1_10.mp4; do t "compress $v" "y_${v%.*}.mp4" -i $v -map 0:v:0 -map "0:a:0?" -vf "$S" -c:v libx264 -preset veryfast -pix_fmt yuv420p -b:v 300000 -maxrate 450000 -bufsize 900000 -c:a aac -b:a 128k -movflags +faststart "y_${v%.*}.mp4"; done
"$FF" -hide_banner -nostdin -loglevel info -i av.mp4 >/dev/null 2>dur; grep -q "Duration: 00:00:08" dur && ok=$((ok+1)) || { bad=$((bad+1)); echo "FAIL duration"; }
echo "passed=$ok failed=$bad"
[ $bad = 0 ]
