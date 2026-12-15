#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="$ROOT/tests/fixtures"
mkdir -p "$OUT_DIR"

# Generate external SRT files (EN, RU, JA)
cat > "$OUT_DIR/[AstroTest] Sample Anime - 01 [720p].en.srt" << 'EOF'
1
00:00:00,200 --> 00:00:02,000
Welcome to astroAnime — English subtitles.

2
00:00:02,200 --> 00:00:04,500
Testing seek, pause, resume and subtitle rendering.
EOF

cat > "$OUT_DIR/[AstroTest] Sample Anime - 01 [720p].ru.srt" << 'EOF'
1
00:00:00,200 --> 00:00:02,000
Добро пожаловать в astroAnime — русские субтитры.

2
00:00:02,200 --> 00:00:04,500
Проверка перемотки, паузы и субтитров.
EOF

cat > "$OUT_DIR/[AstroTest] Sample Anime - 01 [720p].ja.srt" << 'EOF'
1
00:00:00,200 --> 00:00:02,000
astroAnimeへようこそ — 日本語字幕テスト。

2
00:00:02,200 --> 00:00:04,500
シーク、一時停止、再開のテスト。
EOF

# Generate 5-second 1280x720 H.264 MKV with 3 audio tracks (ja/en/ru) + embedded subtitles
ffmpeg -y -v error \
  -f lavfi -i "testsrc2=size=1280x720:rate=24:duration=5" \
  -f lavfi -i "sine=frequency=440:duration=5" \
  -f lavfi -i "sine=frequency=523:duration=5" \
  -f lavfi -i "sine=frequency=659:duration=5" \
  -i "$OUT_DIR/[AstroTest] Sample Anime - 01 [720p].en.srt" \
  -i "$OUT_DIR/[AstroTest] Sample Anime - 01 [720p].ru.srt" \
  -map 0:v -map 1:a -map 2:a -map 3:a -map 4:s -map 5:s \
  -c:v libopenh264 -pix_fmt yuv420p \
  -c:a aac -b:a 96k \
  -c:s srt \
  -metadata:s:a:0 language=jpn -metadata:s:a:0 title="Japanese Original" \
  -metadata:s:a:1 language=eng -metadata:s:a:1 title="English Dub" \
  -metadata:s:a:2 language=rus -metadata:s:a:2 title="Russian Dub" \
  -metadata:s:s:0 language=eng -metadata:s:s:0 title="English" \
  -metadata:s:s:1 language=rus -metadata:s:s:1 title="Russian" \
  "$OUT_DIR/[AstroTest] Sample Anime - 01 [720p].mkv"

# Also generate a corrupted file for failure-scenario QA testing
printf "NOT_A_VALID_VIDEO_CONTAINER_CORRUPTED" > "$OUT_DIR/corrupted_sample.mkv"

echo "Generated multi-audio/multi-subtitle test fixtures in $OUT_DIR"
