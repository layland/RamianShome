#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
stage="$(mktemp -d)"
trap 'rm -rf -- "$stage"' EXIT
cp "$root"/{worker.py,shome.py,wrangler.toml} "$stage/"
cp -R "$root/static" "$stage/static"
cd "$stage"
npx --yes wrangler@4 "$@"
