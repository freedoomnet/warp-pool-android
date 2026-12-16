#!/usr/bin/env bash
set -euo pipefail

ABI_TARGET="${1:-android/arm64}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GO_CORE_DIR="$ROOT_DIR/go-core"
AAR_OUT="$ROOT_DIR/android/app/libs/core.aar"

mkdir -p "$(dirname "$AAR_OUT")"

cd "$GO_CORE_DIR"
go mod tidy
go get golang.org/x/mobile/bind@latest
go install golang.org/x/mobile/cmd/gomobile@latest
go install golang.org/x/mobile/cmd/gobind@latest
gomobile init

gomobile bind \
  -target="$ABI_TARGET" \
  -androidapi=29 \
  -ldflags="-s -w" \
  -o "$AAR_OUT" \
  ./mobileapi

echo "[+] Built $AAR_OUT ($ABI_TARGET)"
