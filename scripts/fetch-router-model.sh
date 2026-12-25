#!/usr/bin/env bash
# Puts the request tagger's models in place, checking SHA-256 every way, so the app ships and the evals score exactly
# the model the committed config, parity file and held-out numbers were made with:
#   1. the stock all-MiniLM-L6-v2 (the Chroma ONNX export) in ~/models/all-MiniLM-L6-v2/onnx: the starting point of
#      scripts/eval/finetune_router.py, and the source of the tokenizer files
#   2. the fine-tuned tagger encoder the app runs, core/src/androidMain/assets/router/all-MiniLM-L6-v2-router.onnx
#      (an LFS file, like the other .onnx assets; pulled from LFS, or copied from PATH, $TAGGER_DIR or card-379)
#   3. the same model with its tokenizer and linear head in ~/models/all-MiniLM-L6-v2-tagger (or $TAGGER_MODEL_DIR)
#
#   scripts/fetch-router-model.sh [PATH/TO/all-MiniLM-L6-v2-router.onnx]
#
# Trained by card-379:
#   request_tagger.py train-top2 --base ~/models/all-MiniLM-L6-v2-router --out ~/models/card-379/top2_linear_r1 \
#     --head linear --epochs 4 --lr-enc 1e-4 --lr-head 2e-3 --o-weight 0.5 --weak-weight 0.15
# (top 2 encoder layers unfrozen + 7,700 B fp32 linear head; 5-fold OOF thresholds SAVE=2.25, ACTION=2.9;
# eval/studies/2026-12-13-request-tagger/README.md).
set -euo pipefail

TARBALL_URL="https://chroma-onnx-models.s3.amazonaws.com/all-MiniLM-L6-v2/onnx.tar.gz"
TARBALL_SHA256="913d7300ceae3b2dbc2c50d1de4baacab4be7b9380491c27fab7418616a16ec3"
STOCK_SHA256="4f148ba8ae9c2c7fbee4af2b132db8d06c6a6545b47fc83bbb98c3d22b8393e6"
ROUTER_SHA256="502977f9897f7b1d237c931e4cedb891254c315272e68aa0ad9176425d8cd032"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
ASSET_PATH="core/src/androidMain/assets/router/all-MiniLM-L6-v2-router.onnx"
HEAD_CONFIG="$REPO/eval/router/tagger-all-MiniLM-L6-v2-linear.json"
DEST="$REPO/$ASSET_PATH"
STOCK_DIR="${STOCK_MODEL_DIR:-$HOME/models/all-MiniLM-L6-v2/onnx}"
TAGGER_DIR="${TAGGER_MODEL_DIR:-$HOME/models/all-MiniLM-L6-v2-tagger}"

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

# 2. The fine-tuned tagger encoder the app ships.
if ! has "$DEST" "$ROUTER_SHA256"; then
  # Not fatal: the model can still come from PATH, $TAGGER_DIR or card-379 below.
  git -C "$REPO" lfs pull --include="$ASSET_PATH" ||
    echo "could not pull $ASSET_PATH from LFS (is it pushed, and is git-lfs installed?); trying fallbacks" >&2
fi
if ! has "$DEST" "$ROUTER_SHA256"; then
  for candidate in "${1:-}" "$TAGGER_DIR/model.onnx" "$HOME/models/card-379/top2_linear_r1/model.onnx"; do
    if [ -n "$candidate" ] && has "$candidate" "$ROUTER_SHA256"; then
      cp "$candidate" "$DEST"
      break
    fi
  done
fi
has "$DEST" "$ROUTER_SHA256" || { echo "tagger encoder model not found (SHA-256 $ROUTER_SHA256): pass its path" >&2; exit 1; }
echo "tagger model in $DEST"

# 3. The tagger model where eval/export scripts look, without overwriting ~/models/all-MiniLM-L6-v2-router.
# Uses unpadded tokenizer.json like the app (stock tokenizer.json pads every message to 128 tokens).
mkdir -p "$TAGGER_DIR"
has "$TAGGER_DIR/model.onnx" "$ROUTER_SHA256" || cp "$DEST" "$TAGGER_DIR/model.onnx"
[ -f "$TAGGER_DIR/vocab.txt" ] || cp "$STOCK_DIR/vocab.txt" "$TAGGER_DIR"/
[ -f "$TAGGER_DIR/tokenizer.json" ] || python3 -c 'import json, sys; t = json.load(open(sys.argv[1])); t["padding"] = None
json.dump(t, open(sys.argv[2], "w"))' "$STOCK_DIR/tokenizer.json" "$TAGGER_DIR/tokenizer.json"
[ -f "$TAGGER_DIR/config.json" ] || echo '{"_name_or_path": "all-MiniLM-L6-v2-tagger-top2_linear_r1"}' > "$TAGGER_DIR/config.json"
cp "$HEAD_CONFIG" "$TAGGER_DIR/head.json"
echo "tagger model in $TAGGER_DIR"
