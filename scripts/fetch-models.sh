#!/usr/bin/env bash
# Downloads the Whisper model (ggml format, from the whisper.cpp project, MIT).
#   scripts/fetch-models.sh            # base, multilingual (default, 148 MB)
#   scripts/fetch-models.sh base-q5_1  # quantized base (57 MB, faster, about the same accuracy)
set -euo pipefail
cd "$(dirname "$0")/.."
NAME="${1:-base}"
OUT="models/whisper/ggml-$NAME.bin"
mkdir -p models/whisper
if [ -s "$OUT" ]; then echo "$OUT already there"; exit 0; fi
curl -fL --retry 3 -o "$OUT.part" "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-$NAME.bin"
mv "$OUT.part" "$OUT"
ls -lh "$OUT"
