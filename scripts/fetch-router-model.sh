#!/usr/bin/env bash
# Puts the intent router's models in place, checking SHA-256 every way, so the app ships and the evals score exactly
# the model the committed config, parity file and held-out numbers were made with:
#   1. the stock all-MiniLM-L6-v2 (the Chroma ONNX export) in ~/models/all-MiniLM-L6-v2/onnx: the starting point of
#      scripts/eval/finetune_router.py, and the source of the tokenizer files
#   2. the fine-tuned fp32 model, ~/models/all-MiniLM-L6-v2-router/model.onnx with its tokenizer: the app's router
#      until v0.6.2, and the source of the int8 one. From PATH, or from LFS at the v0.5.0 tag, where the app shipped it
#   3. the int8 LiteRT-LM model the app runs, core/src/androidMain/assets/router/all-MiniLM-L6-v2-router-int8.litertlm
#      (an LFS file; pulled from LFS, or copied from ~/models/all-MiniLM-L6-v2-router), and a copy of it in
#      ~/models/all-MiniLM-L6-v2-router, where the eval scripts look for it
#
#   scripts/fetch-router-model.sh [PATH/TO/all-MiniLM-L6-v2-router.onnx]
#
# The fp32 model was trained by `finetune_router.py train --lr 3e-4 --epochs 4 --thresholds 1.0,1.3`
# (docs/spikes/2026-11-10-tool-calling-eval.md, "The fine-tuned encoder, retrained"). The int8 one was written by
# `export_litertlm.py --base ~/models/card-376/ft_4b_3e4 --int8 --name all-MiniLM-L6-v2-router` from the card-376
# fine-tune (`finetune_router.py train --lr 3e-4 --epochs 4 --split-long-none`, eval/studies/2026-12-09-router-weak-spots/README.md).
# The export is not byte-for-byte repeatable, so a rebuilt file has another SHA-256; the committed one is checked.
set -euo pipefail

TARBALL_URL="https://chroma-onnx-models.s3.amazonaws.com/all-MiniLM-L6-v2/onnx.tar.gz"
TARBALL_SHA256="913d7300ceae3b2dbc2c50d1de4baacab4be7b9380491c27fab7418616a16ec3"
STOCK_SHA256="4f148ba8ae9c2c7fbee4af2b132db8d06c6a6545b47fc83bbb98c3d22b8393e6"
ROUTER_SHA256="d5c526227774791a77f8f6e9860835e25d880662983b33f3688f97e2a12f7108"
INT8_SHA256="0c2d43a981aea948d0213160ab89601a44f6373e5b6cd932fb6059e9d2038312"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
FP32_TAG="v0.5.0"
FP32_PATH="core/src/androidMain/assets/router/all-MiniLM-L6-v2-router.onnx"
ASSET_PATH="core/src/androidMain/assets/router/all-MiniLM-L6-v2-router-int8.litertlm"
DEST="$REPO/$ASSET_PATH"
STOCK_DIR="${STOCK_MODEL_DIR:-$HOME/models/all-MiniLM-L6-v2/onnx}"
ROUTER_DIR="${EMBED_MODEL_DIR:-$HOME/models/all-MiniLM-L6-v2-router}"

sha() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }
has() { [ -f "$1" ] && [ "$(sha "$1")" = "$2" ]; }

# 1. The stock model.
if ! has "$STOCK_DIR/model.onnx" "$STOCK_SHA256" || [ ! -f "$STOCK_DIR/tokenizer.json" ]; then
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  curl -fsSL -o "$tmp/onnx.tar.gz" "$TARBALL_URL"
  has "$tmp/onnx.tar.gz" "$TARBALL_SHA256" || { echo "tarball SHA-256 mismatch" >&2; exit 1; }
  tar xzf "$tmp/onnx.tar.gz" -C "$tmp"
  has "$tmp/onnx/model.onnx" "$STOCK_SHA256" || { echo "stock model SHA-256 mismatch" >&2; exit 1; }
  mkdir -p "$STOCK_DIR"
  cp "$tmp"/onnx/* "$STOCK_DIR"/
  echo "stock model in $STOCK_DIR"
fi

# 2. The fine-tuned fp32 model. Same WordPiece vocab and tokenizer as the stock model, but unpadded like the app's
# (the stock tokenizer.json pads every message to 128 tokens: same vectors, ten times slower).
mkdir -p "$ROUTER_DIR"
if ! has "$ROUTER_DIR/model.onnx" "$ROUTER_SHA256"; then
  if [ -n "${1:-}" ] && has "$1" "$ROUTER_SHA256"; then
    cp "$1" "$ROUTER_DIR/model.onnx"
  else
    git -C "$REPO" show "$FP32_TAG:$FP32_PATH" | git -C "$REPO" lfs smudge > "$ROUTER_DIR/model.onnx" ||
      echo "could not fetch $FP32_PATH at $FP32_TAG from LFS" >&2
  fi
fi
has "$ROUTER_DIR/model.onnx" "$ROUTER_SHA256" || { echo "fine-tuned router model not found (SHA-256 $ROUTER_SHA256): pass its path" >&2; exit 1; }
[ -f "$ROUTER_DIR/vocab.txt" ] || cp "$STOCK_DIR/vocab.txt" "$ROUTER_DIR"/
[ -f "$ROUTER_DIR/tokenizer.json" ] || python3 -c 'import json, sys; t = json.load(open(sys.argv[1])); t["padding"] = None
json.dump(t, open(sys.argv[2], "w"))' "$STOCK_DIR/tokenizer.json" "$ROUTER_DIR/tokenizer.json"
[ -f "$ROUTER_DIR/config.json" ] || echo '{"_name_or_path": "all-MiniLM-L6-v2-router"}' > "$ROUTER_DIR/config.json"
echo "fine-tuned model in $ROUTER_DIR"

# 3. The int8 model the app ships, in the app's assets and where the evals look.
INT8="$(basename "$ASSET_PATH")"
if ! has "$DEST" "$INT8_SHA256"; then
  # Not fatal: the model can still come from $ROUTER_DIR below.
  git -C "$REPO" lfs pull --include="$ASSET_PATH" ||
    echo "could not pull $ASSET_PATH from LFS (is it pushed, and is git-lfs installed?); trying $ROUTER_DIR" >&2
fi
has "$DEST" "$INT8_SHA256" || { has "$ROUTER_DIR/$INT8" "$INT8_SHA256" && cp "$ROUTER_DIR/$INT8" "$DEST"; } || true
has "$DEST" "$INT8_SHA256" || { echo "int8 router model not found (SHA-256 $INT8_SHA256)" >&2; exit 1; }
has "$ROUTER_DIR/$INT8" "$INT8_SHA256" || cp "$DEST" "$ROUTER_DIR/$INT8"
echo "int8 model in $DEST and $ROUTER_DIR"
