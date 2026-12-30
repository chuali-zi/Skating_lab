#!/usr/bin/env bash
# Disposable GitHub-hosted runner only: synthetic data, no live model.
set -Eeuo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux ]] || { echo "This harness requires a disposable Linux Actions runner"; exit 2; }
cd "$(dirname "$0")/.."
source scripts/ci-android-window-focus.sh
bash scripts/ci-android-window-focus.test.sh
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
apk="${1:?Pass the downloaded debug APK path}"
[[ -f "$apk" ]]
old_apk="${2:-}"
if [[ -n "$old_apk" ]]; then
  [[ -f "$old_apk" ]]
  printf '%s  %s\n' 'cd44144752d0285be62e9683c29bbbeb484046bf21b0328e23d58df0b1247737' "$old_apk" | sha256sum -c -
  export MOBILE_ARTIFACT_DIR="$PWD/tmp/ci-migration"
else
  export MOBILE_ARTIFACT_DIR="$PWD/tmp/ci-device"
fi
mkdir -p "$MOBILE_ARTIFACT_DIR"
scratch="$(mktemp -d)"
export COMPOSE_PROJECT_NAME="skating-ci-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}"
export POSTGRES_PASSWORD="$(openssl rand -hex 24)" DB_PASSWORD="$(openssl rand -hex 24)" DB_MIGRATION_PASSWORD="$(openssl rand -hex 24)"
for secret in "$POSTGRES_PASSWORD" "$DB_PASSWORD" "$DB_MIGRATION_PASSWORD"; do
  printf '::add-mask::%s\n' "$secret"
done
export SPRING_PROFILES_ACTIVE=dev SERVER_ADDRESS=127.0.0.1 SERVER_PORT=8080
export DB_URL=jdbc:postgresql://127.0.0.1:15432/skating_coach DB_USERNAME=skating_app DB_MIGRATION_USERNAME=skating_migrator
export LLM_ENDPOINT= LLM_API_KEY= LLM_MODEL= SKATING_RUN_LIVE_LUNA=false SKATING_API_TOKEN= 
export MOBILE_DEVICE=skating_api36 ADB_SERIAL=emulator-5554
server_pid= emulator_pid= db_started=false
cleanup() {
  rc=$?
  trap - EXIT
  if (( rc != 0 )); then
    echo "::group::Synthetic test diagnostics"
    tail -n 80 "$scratch/server.log" 2>/dev/null || true
    tail -n 60 "$scratch/emulator.log" 2>/dev/null || true
    timeout 10s adb -s "$ADB_SERIAL" logcat -b crash -d 2>/dev/null | tail -n 80 || true
    echo "::endgroup::"
  fi
  if [[ -n "$emulator_pid" ]]; then
    timeout 10s adb -s "$ADB_SERIAL" emu kill || true
    kill "$emulator_pid" 2>/dev/null || true
  fi
  if [[ -n "$server_pid" ]]; then kill "$server_pid" 2>/dev/null || true; fi
  if [[ "$db_started" == true ]]; then docker compose down --volumes --remove-orphans || true; fi
  rm -rf "$scratch"
  exit "$rc"
}
trap cleanup EXIT
echo "Preflight KVM and API 36"
test -r /dev/kvm && test -w /dev/kvm
emulator -accel-check
export ANDROID_USER_HOME="$HOME/.android" ANDROID_AVD_HOME="$HOME/.android/avd" ANDROID_EMULATOR_HOME="$HOME/.android"
unset ANDROID_SDK_HOME
mkdir -p "$ANDROID_AVD_HOME"
printf 'no\n' | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd --force --name "$MOBILE_DEVICE" --package 'system-images;android-36;default;x86_64' --device pixel_7 --path "$ANDROID_AVD_HOME/$MOBILE_DEVICE.avd"
# Some command line tool versions silently exit after partial creation. Check both sides before boot.
"$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" list avd
emulator -list-avds
[[ -s "$ANDROID_AVD_HOME/$MOBILE_DEVICE.ini" && -s "$ANDROID_AVD_HOME/$MOBILE_DEVICE.avd/config.ini" ]]
emulator -list-avds | grep -Fx "$MOBILE_DEVICE"
adb start-server
emulator -avd "$MOBILE_DEVICE" -port 5554 -no-window -no-audio -no-snapshot -wipe-data -gpu software -memory 2048 -no-boot-anim -camera-back none -camera-front none >"$scratch/emulator.log" 2>&1 &
emulator_pid=$!
db_started=true
docker compose up -d --wait --wait-timeout 120 db
java -jar server/target/skating-coach-server-0.1.0-SNAPSHOT.jar >"$scratch/server.log" 2>&1 &
server_pid=$!
healthy=false
for _ in {1..90}; do
  kill -0 "$server_pid"
  if health="$(curl -fsS --max-time 3 http://127.0.0.1:8080/api/v1/health 2>/dev/null)" &&
     jq -e '.status == "UP" and .modelConfigured == false' <<<"$health" >/dev/null; then
    healthy=true
    break
  fi
  sleep 2
done
[[ "$healthy" == true ]] || { echo "Synthetic server not ready or model unexpectedly configured"; exit 1; }
booted=false
for _ in {1..150}; do
  kill -0 "$emulator_pid"
  if [[ "$(timeout 5s adb -s "$ADB_SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]] &&
     timeout 5s adb -s "$ADB_SERIAL" shell pm list packages >/dev/null 2>&1; then
    booted=true
    break
  fi
  sleep 2
done
[[ "$booted" == true ]] || { echo "Emulator boot timeout"; exit 1; }
[[ "$(adb -s "$ADB_SERIAL" emu avd name | head -n 1 | tr -d '\r')" == "$MOBILE_DEVICE" ]]
[[ "$(adb -s "$ADB_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')" == 36 ]]
adb -s "$ADB_SERIAL" shell input keyevent 82
adb -s "$ADB_SERIAL" shell wm size 1080x2400
adb -s "$ADB_SERIAL" shell wm density 420
adb -s "$ADB_SERIAL" shell settings put system font_scale 1.0
# Home can be running but not have a focused window yet after reconfiguration.
# Use WindowManager here: UiAutomator dump also requires an idle accessibility
# tree and can time out during launcher animations even when Home has focus.
timeout 45s adb -s "$ADB_SERIAL" shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME
launcher="$(adb -s "$ADB_SERIAL" shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -n1 | cut -d/ -f1)"
[[ "$launcher" =~ ^[a-zA-Z0-9_.]+$ ]]
home_ready=false
focused_count=0
deadline=$(( SECONDS + 90 ))
while (( SECONDS < deadline )); do
  kill -0 "$emulator_pid"
  if windows="$(timeout 5s adb -s "$ADB_SERIAL" shell dumpsys window 2>/dev/null)" &&
     android_window_has_focus "$launcher" "$windows"; then
    focused_count=$(( focused_count + 1 ))
    if (( focused_count >= 2 )); then
      home_ready=true
      break
    fi
  else
    focused_count=0
  fi
  sleep 2
done
if [[ "$home_ready" != true ]]; then
  echo "Emulator launcher did not acquire stable focus before app startup (expected $launcher)"
  grep -E 'mCurrentFocus=|mFocusedApp=' <<< "$windows" | tail -n 8 || true
  exit 1
fi
adb -s "$ADB_SERIAL" reverse tcp:8080 tcp:8080
adb -s "$ADB_SERIAL" install -r "${old_apk:-$apk}"
adb -s "$ADB_SERIAL" shell am start -W -n com.skatingcoach.android/.MainActivity
printf 'Commit: %s\nDevice: API 36, x86_64, isolated emulator\nAPK SHA256: %s\nBackend: fresh PostgreSQL, dev profile, no configured cloud model\n' "$GITHUB_SHA" "$(sha256sum "$apk" | cut -d ' ' -f 1)" >"$MOBILE_ARTIFACT_DIR/environment.txt"
node --test tools/mobile-testing/native-ui.test.mjs
if [[ -n "$old_apk" ]]; then
  # Independently verify the two actual APKs signed for their respective CI builds.
  apksigner="$ANDROID_HOME/build-tools/36.0.0/apksigner"
  "$apksigner" verify --print-certs "$old_apk" >"$MOBILE_ARTIFACT_DIR/old-cert.txt"
  "$apksigner" verify --print-certs "$apk" >"$MOBILE_ARTIFACT_DIR/candidate-cert.txt"
  grep -F '5f6ed0ca787d626e808cb5cf6c702d5d9117e181209d68df8a726ed95d2a8404' "$MOBILE_ARTIFACT_DIR/old-cert.txt"
  printf 'Prior build: e47774de3c33f26b72abded0aa675865fb03e6f3, run 51937438970, artifact 17908186685\nPrior APK SHA256: %s\n' "$(sha256sum "$old_apk" | cut -d ' ' -f 1)" >>"$MOBILE_ARTIFACT_DIR/environment.txt"
  node --test tools/mobile-testing/backup-migration-fields.test.mjs
  timeout 18m node tools/mobile-testing/backup-migration.mjs "$old_apk" "$apk"
  jq -e '.status == "passed" and all(.checks[]; .status == "passed") and ([.checks[].name] == ["old binary export", "byte-identical file after clean candidate install", "candidate rejects actual historical same-profile backup without writing", "candidate restore and independently persisted state", "candidate nonempty refusal and process restart"])' "$MOBILE_ARTIFACT_DIR/migration-report.json" >/dev/null
  printf '### Cross-version MAIN file migration\nPrior downloaded APK → original SAF JSON → clean candidate install → mismatched historical rules refused → SAF restore, no in-place update or physical device.\n' >>"$GITHUB_STEP_SUMMARY"
  exit 0
fi
timeout 72m npm run test:plan --prefix tools/mobile-testing
# Require the full named acceptance suite, not just a green process or an approximate count.
jq -e '
  (.checks | map(.name) | sort) == ([
    "solve a fixed layout and reproduce its BV without model or public lookup",
    "native login and live backend catalogue",
    "native required and forbidden conditions prevent conflicts and constrain read-only trial layouts",
    "native positive soft preference covers exact actions without replacing the draft",
    "native collapsed trial conditions summarize and reset without changing count split or plans",
    "native structured preference preview keeps multiple fixed jumps and only opens on request",
    "compare and save a trial copy without modifying source draft or its saved recovery",
    "edit and persist two timed jump rows with identities",
    "preview a saved program edit without overwriting it and reject stale drafts",
    "reorder and undo preserve persisted row identity and times",
    "drag the 2A clock across the fixed half, undo without reordering",
    "create a recovery, preserve actual frozen prefix, save to backend",
    "reopen saved recovery with lock and historical BV labels",
    "preview and save a new recovery without overwriting manual edits or the old plan",
    "offline recovery survives process death, logout and exact save acknowledgement",
    "open both seasons and replay historical solo repetition without mutating the stored plan",
    "record a second missed combination without changing the first recovery or the next takeoff",
    "recover a local main draft after visiting a different program recovery",
    "airplane mode main draft survives process death and explicit reconnect save",
    "explicit pop and fall preserve reported actuals rather than guessing from plan",
    "reported fatigue avoids extra recovery jumps without changing actual history",
    "portable main draft backup protects active edits and restores an independent local copy",
    "native single defaults exclusions group undo and combo search remain independent",
    "default recovery chooses scored highest and earliest tie but singles require manual actuals",
    "native materials distinguish retrieved text from incomplete or unreadable evidence",
    "native material search isolates competition scopes and invalidates stale results"
  ] | sort)
  and all(.checks[]; .status == "passed")
' "$MOBILE_ARTIFACT_DIR/smoke-report.json" >/dev/null
printf '### Android emulator acceptance\nTwenty-four native flows and two authenticated backend checks passed against a disposable PostgreSQL backend. No physical device or cloud model tested.\n' >>"$GITHUB_STEP_SUMMARY"
