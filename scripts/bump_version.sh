#!/usr/bin/env bash
# Keep the release tag, app version, published library coordinates and the
# self-update manifest in sync.
#
# app/build.gradle.kts owns versionName/versionCode; client/build.gradle.kts,
# protocol/build.gradle.kts and update-manifest.json must agree with it. CI runs
# `--check` on every push and tag, and release.yml runs it before publishing, so
# a tag or Maven coordinate that drifted from the APK fails closed.
#
# Usage:
#   scripts/bump_version.sh --check                # verify all version sources
#   scripts/bump_version.sh --check --tag v0.3.0   # also compare the tag
#   scripts/bump_version.sh 0.4.0                  # bump every version source
#
# --check resolves the tag from --tag, from GITHUB_REF (refs/tags/vX) in CI, or
# from a v* tag pointing at HEAD locally. With no tag it only validates the
# files. --check --github-env appends VERSION_NAME/VERSION_CODE to $GITHUB_ENV,
# so later release steps use exactly the values checked here.
#
# Bumping increments versionCode by one, rewrites the two library versions and
# update-manifest.json (including its APK URL), and does not commit or tag.
# Review the diff, then:
#   git commit -am "chore(release): bump version to 0.4.0"
#   git tag v0.4.0
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_GRADLE="${ROOT}/app/build.gradle.kts"
CLIENT_GRADLE="${ROOT}/client/build.gradle.kts"
PROTOCOL_GRADLE="${ROOT}/protocol/build.gradle.kts"
MANIFEST_JSON="${ROOT}/update-manifest.json"
RELEASE_URL="https://github.com/roboflare/roboparty_android"

CHECK=0
GITHUB_ENV_MODE=0
TAG=""
VERSION=""

usage() {
  # Print the whole header comment: it documents both modes and their flags.
  awk 'NR > 1 && /^#/ { print; next } NR > 1 { exit }' "$0"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --check) CHECK=1; shift ;;
    --github-env) GITHUB_ENV_MODE=1; shift ;;
    --tag) TAG="${2:-}"; shift 2 ;;
    --tag=*) TAG="${1#*=}"; shift ;;
    -h | --help)
      usage
      exit 0
      ;;
    -*)
      echo "unknown option: $1" >&2
      usage >&2
      exit 2
      ;;
    *)
      if [[ -n "$VERSION" ]]; then
        echo "unexpected argument: $1" >&2
        usage >&2
        exit 2
      fi
      VERSION="$1"
      shift
      ;;
  esac
done

read_version_name() {
  grep -m1 -oP 'versionName\s*=\s*"\K[^"]+' "$APP_GRADLE" || true
}

read_version_code() {
  grep -m1 -oP 'versionCode\s*=\s*\K[0-9]+' "$APP_GRADLE" || true
}

read_client_version() {
  grep -m1 -oP '^version\s*=\s*"\K[^"]+' "$CLIENT_GRADLE" || true
}

read_protocol_version() {
  grep -m1 -oP '^version\s*=\s*"\K[^"]+' "$PROTOCOL_GRADLE" || true
}

read_manifest_value() {
  local key="$1"
  grep -m1 -oP '"'"${key}"'"\s*:\s*(?:"\K[^"]+|\K[0-9]+)' "$MANIFEST_JSON" || true
}

expected_apk_url() {
  printf '%s/releases/download/v%s/roboparty-android-%s.apk' "$RELEASE_URL" "$1" "$1"
}

# Print the tag to compare against, without a leading "v"; empty when unknown.
resolve_tag() {
  local tag="$TAG"
  if [[ -z "$tag" && "${GITHUB_REF:-}" == refs/tags/* ]]; then
    tag="${GITHUB_REF#refs/tags/}"
  fi
  if [[ -z "$tag" ]]; then
    tag="$(git -C "$ROOT" tag --points-at HEAD --list 'v*' 2>/dev/null | head -n1 || true)"
  fi
  printf '%s' "${tag#v}"
}

# Fail unless every version source is readable, well-formed and agrees.
assert_versions() {
  local name code client protocol manifest_name manifest_code apk_url expected_url
  name="$(read_version_name)"
  code="$(read_version_code)"
  client="$(read_client_version)"
  protocol="$(read_protocol_version)"
  manifest_name="$(read_manifest_value versionName)"
  manifest_code="$(read_manifest_value versionCode)"
  apk_url="$(read_manifest_value apkUrl)"
  expected_url="$(expected_apk_url "$name")"

  echo "app=${name}/${code} client=${client} protocol=${protocol} manifest=${manifest_name}/${manifest_code}"
  if [[ ! "$name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "::error::versionName in app/build.gradle.kts must look like 1.2.3 (got: '$name')"
    exit 1
  fi
  if [[ ! "$code" =~ ^[0-9]+$ ]] || [[ "$code" -lt 1 ]]; then
    echo "::error::versionCode in app/build.gradle.kts must be a positive integer (got: '$code')"
    exit 1
  fi
  if [[ ! "$client" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "::error::version in client/build.gradle.kts must match app versionName (got: '$client')"
    exit 1
  fi
  if [[ ! "$protocol" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "::error::version in protocol/build.gradle.kts must match app versionName (got: '$protocol')"
    exit 1
  fi
  if [[ "$client" != "$name" || "$protocol" != "$name" || "$manifest_name" != "$name" ]]; then
    echo "::error::version mismatch: app=${name} client=${client} protocol=${protocol} manifest=${manifest_name}"
    exit 1
  fi
  if [[ "$manifest_code" != "$code" ]]; then
    echo "::error::update-manifest.json versionCode ${manifest_code} must match app versionCode ${code}"
    exit 1
  fi
  if [[ "$apk_url" != "$expected_url" ]]; then
    echo "::error::update-manifest.json apkUrl must be '$expected_url' (got: '$apk_url')"
    exit 1
  fi
}

assert_tag() {
  local tag
  tag="$(resolve_tag)"
  if [[ -n "$tag" && "$tag" != "$(read_version_name)" ]]; then
    echo "::error::release tag v${tag} does not match versionName $(read_version_name)"
    exit 1
  fi
}

bump_version() {
  local target="$1" old_code code old_name
  if [[ ! "$target" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "version must look like 1.2.3 (got: '$target')" >&2
    exit 2
  fi
  assert_versions
  old_name="$(read_version_name)"
  old_code="$(read_version_code)"
  code="$((10#$old_code + 1))"

  sed -i -E "s/(versionName[[:space:]]*=[[:space:]]*\")[^\"]+(\")/\1${target}\2/" "$APP_GRADLE"
  sed -i -E "s/(versionCode[[:space:]]*=[[:space:]]*)[0-9]+/\1${code}/" "$APP_GRADLE"
  sed -i -E "s/^(version\s*=\s*\")[^\"]+(\")/\1${target}\2/" "$CLIENT_GRADLE" "$PROTOCOL_GRADLE"
  sed -i -E \
    -e "s/(\"versionName\"[[:space:]]*:[[:space:]]*\")[^\"]+(\")/\1${target}\2/" \
    -e "s/(\"versionCode\"[[:space:]]*:[[:space:]]*)[0-9]+/\1${code}/" \
    -e "s#(\"apkUrl\"[[:space:]]*:[[:space:]]*\")[^\"]+(\")#\1$(expected_apk_url "$target")\2#" \
    "$MANIFEST_JSON"

  echo "Bumped ${old_name} (${old_code}) -> ${target} (${code}) in all version sources."
  assert_versions
  echo
  echo "Review the diff, then:"
  echo "  git commit -am \"chore(release): bump version to ${target}\""
  echo "  git tag v${target}"
}

if [[ "$CHECK" -eq 1 ]]; then
  assert_versions
  assert_tag
  if [[ -n "$(resolve_tag)" ]]; then
    echo "tag=$(resolve_tag) matches versionName $(read_version_name)"
  fi
  if [[ "$GITHUB_ENV_MODE" -eq 1 ]]; then
    if [[ -z "${GITHUB_ENV:-}" ]]; then
      echo "::error::--github-env requires GITHUB_ENV to be set" >&2
      exit 1
    fi
    {
      echo "VERSION_NAME=$(read_version_name)"
      echo "VERSION_CODE=$(read_version_code)"
    } >> "$GITHUB_ENV"
  fi
else
  if [[ -z "$VERSION" ]]; then
    echo "a version is required (for example: scripts/bump_version.sh 0.4.0)" >&2
    usage >&2
    exit 2
  fi
  if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "::error::target version must look like 1.2.3 (got: '$VERSION')"
    exit 1
  fi
  assert_versions
  bump_version "$VERSION"
fi
