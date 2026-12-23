#!/usr/bin/env bash
# Download pinned models and refuse any file whose SHA-256 differs.
# Phase 1 ships no model, so the app builds without running this.
#
# Usage: tools/fetch_models.sh [output-dir]   (default: assets/models)
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
out="${1:-$here/../assets/models}"
manifest="${MODEL_MANIFEST:-$here/models.tsv}"
mkdir -p "$out"

sha() { sha256sum "$1" | cut -d' ' -f1; }

while IFS=$'\t' read -r name want _licence url; do
  [[ -z "$name" || "$name" == \#* ]] && continue
  if [[ "$name" == */* || "$name" == .* ]]; then
    echo "Refusing unsafe file name: $name" >&2
    exit 1
  fi
  target="$out/$name"
  if [[ -f "$target" && "$(sha "$target")" == "$want" ]]; then
    echo "ok       $name"
    continue
  fi
  tmp="$(mktemp "$out/.download.XXXXXX")"
  if ! curl --fail --silent --show-error --location --proto '=https' --retry 3 \
      --output "$tmp" "$url"; then
    rm -f "$tmp"
    exit 1
  fi
  got="$(sha "$tmp")"
  if [[ "$got" != "$want" ]]; then
    rm -f "$tmp"
    echo "Hash mismatch for $name: expected $want, got $got" >&2
    exit 1
  fi
  mv "$tmp" "$target"
  echo "fetched  $name"
done < "$manifest"
