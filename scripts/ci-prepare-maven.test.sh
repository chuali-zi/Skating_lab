#!/usr/bin/env bash
# Exercise failover and checksum handling without network access.
set -euo pipefail
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
mkdir -p "$scratch"/{scripts,bin,server/.mvn/wrapper,fixture/apache-maven-3.9.16/bin}
cp "$(dirname "$0")/ci-prepare-maven.sh" "$scratch/scripts/"
printf '#!/bin/sh\nprintf "fixture Maven\\n"\n' > "$scratch/fixture/apache-maven-3.9.16/bin/mvn"
chmod +x "$scratch/fixture/apache-maven-3.9.16/bin/mvn"
export MAVEN_FIXTURE="$scratch/valid.zip" CURL_CALLS="$scratch/calls"
(cd "$scratch/fixture" && zip -qr "$MAVEN_FIXTURE" apache-maven-3.9.16)
sum="$(sha256sum "$MAVEN_FIXTURE" | cut -d ' ' -f1)"
cat > "$scratch/server/.mvn/wrapper/maven-wrapper.properties" <<PROPS
distributionUrl=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.16/apache-maven-3.9.16-bin.zip
distributionSha256Sum=$sum
PROPS
cat > "$scratch/bin/curl" <<'MOCK'
#!/usr/bin/env bash
set -eu
url="${@: -1}"
dest="${@: -2:1}"
case "$url" in
  https://repo.maven.apache.org/*)
    echo central >>"$CURL_CALLS"
    if [[ "${MODE:-}" == corrupt ]]; then printf corrupt >"$dest"; else exit 22; fi ;;
  https://archive.apache.org/*)
    echo archive >>"$CURL_CALLS"
    if [[ "${MODE:-}" == offline ]]; then exit 22; fi
    cp "$MAVEN_FIXTURE" "$dest" ;;
  *) exit 90 ;;
esac
MOCK
chmod +x "$scratch/bin/curl"
export PATH="$scratch/bin:$PATH"
bootstrap() { bash "$scratch/scripts/ci-prepare-maven.sh" "$scratch/cache" "$scratch/install"; }
bin="$(bootstrap)"
[[ "$("$bin")" == "fixture Maven" && "$(paste -sd, "$CURL_CALLS")" == central,archive ]]
: > "$CURL_CALLS"
bin="$(MODE=offline bootstrap)"
[[ "$("$bin")" == "fixture Maven" && ! -s "$CURL_CALLS" ]]
printf 'bad cache' > "$scratch/cache/apache-maven-3.9.16-bin.zip"
bin="$(MODE=corrupt bootstrap)"
[[ "$("$bin")" == "fixture Maven" && "$(paste -sd, "$CURL_CALLS")" == central,archive ]]
printf 'bad cache' > "$scratch/cache/apache-maven-3.9.16-bin.zip"
if MODE=offline bootstrap; then echo 'Unexpectedly used an unverified archive' >&2; exit 1; fi
[[ ! -e "$scratch/cache/apache-maven-3.9.16-bin.zip" ]]
echo 'Passed: Apache fallback, offline cache, corrupt archive rejection, fail closed with no verified ZIP'
