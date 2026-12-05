#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
m2_repo="${MAVEN_REPO_LOCAL:-${HOME}/.m2/repository}"
core_version="${ADMINPLATFORM_VERSION:-1.8.0}"
core_persistence_jar="${CORE_PERSISTENCE_JAR:-$m2_repo/io/adminplatform/core-persistence/$core_version/core-persistence-$core_version.jar}"

[[ -f "$core_persistence_jar" ]] || {
  printf 'Missing core-persistence artifact: %s\n' "$core_persistence_jar" >&2
  exit 1
}

path_mode=""
forward_args=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --path)
      shift
      [[ $# -gt 0 ]] || { printf 'Missing value for --path (expected b2c or b2b2c)\n' >&2; exit 1; }
      path_mode="$1"
      shift
      ;;
    --path=*)
      path_mode="${1#--path=}"
      shift
      ;;
    *)
      forward_args+=("$1")
      shift
      ;;
  esac
done

if [[ -n "$path_mode" ]]; then
  case "$path_mode" in
    b2c)
      export DB_MIGRATION_MODULES="mall-core,mall-b2c"
      ;;
    b2b2c)
      export DB_MIGRATION_MODULES="mall-core,mall-b2b2c"
      ;;
    *)
      printf 'Unsupported --path value: %s (expected b2c or b2b2c)\n' "$path_mode" >&2
      exit 1
      ;;
  esac
fi

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

base_dir="$tmp_dir/base"
mkdir -p "$base_dir"

if command -v unzip >/dev/null 2>&1; then
  unzip -j -q "$core_persistence_jar" "META-INF/ledgergate/migrations/V*.sql" -d "$base_dir"
else
  (
    cd "$tmp_dir"
    jar xf "$core_persistence_jar" META-INF/ledgergate/migrations
    mv META-INF/ledgergate/migrations/V*.sql "$base_dir"/
  )
fi

export DB_MIGRATIONS_DIR="$base_dir"
export DB_MIGRATION_MODULES_DIR="$repo_root/db/migrations/modules"
export DB_MIGRATION_MODULES="${DB_MIGRATION_MODULES:-mall-core}"

"$repo_root/scripts/lib/db-migrate.sh" "${forward_args[@]}"
