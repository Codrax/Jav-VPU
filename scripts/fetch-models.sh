#!/usr/bin/env bash
# Downloads the Whisper model (ggml format, from the whisper.cpp project, MIT).
#   scripts/fetch-models.sh                 # base.en-q8_0 (default, 82 MB, English only)
#   scripts/fetch-models.sh base-q8_0       # multilingual (82 MB): used when other spoken languages are ticked
#   scripts/fetch-models.sh base            # multilingual base
#   scripts/fetch-models.sh small.en-q5_1   # 190 MB: better on plain speech, ~4x slower (PC only)
set -euo pipefail
cd "$(dirname "$0")/.."
NAME="${1:-base.en-q8_0}"
OUT="models/whisper/ggml-$NAME.bin"
mkdir -p models/whisper
if [ -s "$OUT" ]; then echo "$OUT already there"; exit 0; fi
curl -fL --retry 3 -o "$OUT.part" "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-$NAME.bin"
mv "$OUT.part" "$OUT"
ls -lh "$OUT"
