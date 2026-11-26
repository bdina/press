#!/usr/bin/env bash
# Sync locally published ~/.m2 artifacts into gitignored .m2-local/ (only when changed,
# preserving Docker layer caches) and build Dockerfile.native, Dockerfile.jvm, or Dockerfile.
# Usage:
#   ./docker-build-image.sh [native|jvm|glibc|--sync-only] [docker build args...]
# Examples:
#   ./docker-build-image.sh native --tag press:latest
#   ./docker-build-image.sh jvm --tag press:jvm
#   ./docker-build-image.sh --sync-only && docker compose --profile native build

set -euo pipefail

TARGET="${1:-native}"
SYNC_ONLY=0
DOCKERFILE="Dockerfile.native"
EXTRA_TARGET_ARGS=()

case "${TARGET}" in
  native)
    shift
    DOCKERFILE="Dockerfile.native"
    ;;
  jvm)
    shift
    DOCKERFILE="Dockerfile.jvm"
    ;;
  glibc)
    shift
    DOCKERFILE="Dockerfile"
    EXTRA_TARGET_ARGS=(--target press-native-glibc)
    ;;
  --sync-only)
    shift
    SYNC_ONLY=1
    ;;
  *)
    DOCKERFILE="Dockerfile.native"
    ;;
esac

M2_DIR="${M2_DIR:-${HOME}/.m2}"
LOCAL_M2_GROUPS="${LOCAL_M2_GROUPS:-com/scalarometer}"
STAGE_DIR=".m2-local"

mkdir -p "${STAGE_DIR}"
for group in ${LOCAL_M2_GROUPS}; do
  src="${M2_DIR}/repository/${group}"
  dst="${STAGE_DIR}/${group}"
  if [ ! -d "${src}" ]; then
    echo "ERROR: Local Maven artifact directory not found: ${src}" >&2
    echo "Publish the dependency to ${M2_DIR}/repository first (e.g. ./docker-publish-local.sh in ~/git/scalarometer)." >&2
    exit 1
  fi
  if [ ! -d "${dst}" ] || ! diff -rq "${src}" "${dst}" >/dev/null 2>&1; then
    rm -rf "${dst}"
    mkdir -p "$(dirname "${dst}")"
    cp -a "${src}" "${dst}"
    echo "[m2-sync] updated ${dst} from ${src}"
  else
    echo "[m2-sync] up-to-date ${dst}"
  fi
done

if [ "${SYNC_ONLY}" -eq 1 ]; then
  exit 0
fi

exec docker build -f "${DOCKERFILE}" "${EXTRA_TARGET_ARGS[@]}" "$@" .
