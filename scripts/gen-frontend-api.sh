#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
frontend_dir="$repo_root/frontend"
out_dir="$frontend_dir/packages/mall-api/src/generated"

b2c_spec="$repo_root/contracts/generated/merged-openapi-b2c.yaml"
b2b2c_spec="$repo_root/contracts/generated/merged-openapi-b2b2c.yaml"

[[ -f "$b2c_spec" ]] || { printf 'Missing OpenAPI spec: %s\n' "$b2c_spec" >&2; exit 1; }
[[ -f "$b2b2c_spec" ]] || { printf 'Missing OpenAPI spec: %s\n' "$b2b2c_spec" >&2; exit 1; }

openapi_ts_bin="$frontend_dir/node_modules/.bin/openapi-typescript"
if [[ ! -x "$openapi_ts_bin" ]]; then
  printf 'Missing openapi-typescript binary at %s (run npm install inside frontend/ first)\n' "$openapi_ts_bin" >&2
  exit 1
fi

mkdir -p "$out_dir"

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

generate_one() {
  local spec="$1"
  local target="$2"
  local tmp_out="$tmp_dir/$(basename "$target")"
  "$openapi_ts_bin" "$spec" --default-non-nullable false -o "$tmp_out"
  mv "$tmp_out" "$target"
}

generate_one "$b2c_spec" "$out_dir/b2c.d.ts"
generate_one "$b2b2c_spec" "$out_dir/b2b2c.d.ts"

printf 'Generated:\n  %s (%s lines)\n  %s (%s lines)\n' \
  "$out_dir/b2c.d.ts" "$(wc -l < "$out_dir/b2c.d.ts")" \
  "$out_dir/b2b2c.d.ts" "$(wc -l < "$out_dir/b2b2c.d.ts")"
