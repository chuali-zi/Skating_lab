#!/usr/bin/env bash
# CI bootstrap only. Local development keeps using the Apache Maven Wrapper.
set -euo pipefail
cache="${1:?download cache directory}"
install="${2:?temporary install directory}"
props="$(dirname "${BASH_SOURCE[0]}")/../server/.mvn/wrapper/maven-wrapper.properties"
central="$(sed -n 's/^distributionUrl=//p' "$props")"
checksum="$(sed -n 's/^distributionSha256Sum=//p' "$props")"
pattern='^https://repo\.maven\.apache\.org/maven2/org/apache/maven/apache-maven/([0-9]+\.[0-9]+\.[0-9]+)/apache-maven-([0-9]+\.[0-9]+\.[0-9]+)-bin\.zip$'
if [[ ! "$central" =~ $pattern || "${BASH_REMATCH[1]}" != "${BASH_REMATCH[2]}" || ! "$checksum" =~ ^[0-9a-fA-F]{64}$ ]]; then
  echo "Expected a pinned Apache Maven Central release URL and SHA-256 in the wrapper config." >&2
  exit 1
fi
# The checksum regex above resets BASH_REMATCH; use the validated URL basename.
archive="${central##*/}"
version="${archive#apache-maven-}"
version="${version%-bin.zip}"
fallback="https://archive.apache.org/dist/maven/maven-3/$version/binaries/$archive"
mkdir -p "$cache" "$install"
target="$cache/$archive"
verify() { printf '%s  %s\n' "$checksum" "$1" | sha256sum --check --status -; }
if [[ -f "$target" ]] && verify "$target"; then
  echo "Using SHA-256 verified Maven $version ZIP from cache." >&2
else
  [[ ! -e "$target" ]] || echo "Cached Maven ZIP failed SHA-256 check; replacing it." >&2
  rm -f -- "$target"
  temp="$(mktemp "$cache/.maven-XXXXXX")"
  trap 'rm -f -- "$temp"' EXIT
  for origin in "$central" "$fallback"; do
    echo "Downloading Maven $version from ${origin#https://}" >&2
    if curl -fsSL --proto '=https' --proto-redir '=https' --connect-timeout 8 --max-time 30 --output "$temp" "$origin"; then
      if verify "$temp"; then
        mv -- "$temp" "$target"
        break
      fi
      echo "Maven ZIP checksum mismatch; refusing this download." >&2
    fi
    : >"$temp"
  done
fi
if [[ ! -f "$target" ]] || ! verify "$target"; then
  echo "No verified Maven $version ZIP is available; tests were not started." >&2
  exit 1
fi
dest="$(mktemp -d "$install/maven-XXXXXX")"
unzip -q "$target" -d "$dest"
maven="$dest/apache-maven-$version/bin/mvn"
[[ -x "$maven" ]]
printf '%s\n' "$maven"
