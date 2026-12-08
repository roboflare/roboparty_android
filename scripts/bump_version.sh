#!/usr/bin/env bash
# Keep the release tag and the app version in sync.
#
# app/build.gradle.kts is the only version source: versionName is the tag
# (vX.Y.Z) and the release asset name, versionCode is Android's monotonic
# build number. The release workflow (.github/workflows/release.yml) refuses to
# build when the tag and versionName disagree, and CI (.github/workflows/ci.yml)
# runs `--check` on every push so drift is caught before a release is published.
# This script is the single place that reads and writes those values.
#
# Usage:
#   scripts/bump_version.sh --check                # verify app/build.gradle.kts
#   scripts/bump_version.sh --check --tag v0.3.0   # also compare the tag
#   scripts/bump_version.sh 0.4.0                  # bump versionName/versionCode
#
# --check resolves the tag from --tag, from GITHUB_REF (refs/tags/vX) in CI, or
# from a v* tag pointing at HEAD locally. With no tag it only validates the app
# version. --check --github-env appends VERSION_NAME/VERSION_CODE to
# $GITHUB_ENV, so later release steps read the values this script verified.
#
# Bumping rewrites app/build.gradle.kts and increments versionCode by one; it
# does not commit or tag. Review the diff, then:
#   git commit -am "chore(release): bump version to 0.4.0"
#   git tag v0.4.0
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_GRADLE="${ROOT}/app/build.gradle.kts"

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
  grep -m1 -oP 'versionName\s*=\s*"\K[^"]+' "$APP_GRADLE"
}

read_version_code() {
  grep -m1 -oP 'versionCode\s*=\s*\K[0-9]+' "$APP_GRADLE"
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

# Fail unless versionName and versionCode are readable and well-formed.
assert_app_version() {
  local name code
  name="$(read_version_name)"
  code="$(read_version_code)"
  echo "versionName=$name versionCode=$code"
  if [[ ! "$name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "::error::versionName in app/build.gradle.kts must look like 1.2.3 (got: '$name')"
    exit 1
  fi
  if [[ ! "$code" =~ ^[0-9]+$ ]] || [[ "$code" -lt 1 ]]; then
    echo "::error::versionCode in app/build.gradle.kts must be a positive integer (got: '$code')"
    exit 1
  fi
}

check_versions() {
  local tag name code
  assert_app_version
  name="$(read_version_name)"
  code="$(read_version_code)"
  tag="$(resolve_tag)"
  if [[ -n "$tag" && "$tag" != "$name" ]]; then
    echo "::error::Tag $tag does not match versionName $name"
    echo "::error::Set versionName to $tag with scripts/bump_version.sh ${tag}, commit, then point the tag at that commit."
    exit 1
  fi
  if [[ -n "$tag" ]]; then
    echo "Versions agree with tag v$tag"
  else
    echo "App version is valid"
  fi
  if [[ "$GITHUB_ENV_MODE" -eq 1 ]]; then
    if [[ -z "${GITHUB_ENV:-}" ]]; then
      echo "error: --github-env requires GITHUB_ENV to be set" >&2
      exit 2
    fi
    {
      echo "VERSION_NAME=$name"
      echo "VERSION_CODE=$code"
    } >>"$GITHUB_ENV"
  fi
}

bump_version() {
  local version="$1" previous previous_code next_code
  if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "error: version must look like 1.2.3 (got: '$version')" >&2
    exit 2
  fi
  assert_app_version
  previous="$(read_version_name)"
  previous_code="$(read_version_code)"
  if [[ "$previous" == "$version" ]]; then
    echo "Already at $version; nothing to do."
    return 0
  fi
  next_code=$((previous_code + 1))

  # Only the defaultConfig lines: the 0,/re/ range stops at the first match, so
  # a later flavour that carries its own versionCode/versionName stays intact.
  sed -i -E "0,/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*[0-9]+[[:space:]]*$/{s/^([[:space:]]*versionCode[[:space:]]*=[[:space:]]*)[0-9]+/\1${next_code}/}" "$APP_GRADLE"
  sed -i -E "0,/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*\"/{s/^([[:space:]]*versionName[[:space:]]*=[[:space:]]*)\"[^\"]*\"/\1\"${version}\"/}" "$APP_GRADLE"

  assert_app_version
  echo
  echo "Bumped ${previous} (${previous_code}) -> ${version} (${next_code}). Next:"
  echo "  git commit -am \"chore(release): bump version to ${version}\""
  echo "  git tag v${version}"
}

if [[ "$CHECK" -eq 1 ]]; then
  if [[ -n "$VERSION" ]]; then
    echo "error: --check takes no version argument" >&2
    exit 2
  fi
  check_versions
else
  if [[ "$GITHUB_ENV_MODE" -eq 1 ]]; then
    echo "error: --github-env only applies to --check" >&2
    exit 2
  fi
  if [[ -z "$VERSION" ]]; then
    usage >&2
    exit 2
  fi
  bump_version "$VERSION"
fi
