---
name: android-emulator-testing
description: >-
  Start, control, inspect, and run end-to-end UI tests on the local Android Emulator (API 36)
  using ADB and Mobile MCP (@mobilenext/mobile-mcp). Use this skill whenever you need to simulate
  an Android user, build and install the APK, forward local server ports, inspect native Compose UI
  trees, tap/type/scroll on the emulator, capture screenshots, or run live integration tests.
---

# Android Emulator Simulation & Mobile MCP Skill

This skill provides a repeatable workflow for simulating an Android device on Windows using the bundled Android SDK (`android/.tools/sdk`), AVD (`skating_api36`), ADB, and Mobile MCP (`tools/mobile-testing/mobile.mjs`).

## 1. Boot Emulator & Port Forwarding

Start the headless API 36 emulator (`emulator-5554` / AVD `skating_api36`) and forward `localhost:8080` from the emulator to the host server:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/start-android-test-device.ps1 -Port 5554
# If testing against a custom backend port (e.g. 8085), also map that port:
.\android\.tools\sdk\platform-tools\adb.exe -s emulator-5554 reverse tcp:8085 tcp:8085
```

## 2. Build & Install Debug APK

```powershell
Push-Location android
$env:ANDROID_HOME = (Resolve-Path ".tools/sdk").Path
.\gradlew.bat assembleDebug
Pop-Location
.\android\.tools\sdk\platform-tools\adb.exe -s emulator-5554 install -r android\app\build\outputs\apk\debug\app-debug.apk
```

## 3. Drive & Inspect Native UI via Mobile MCP

Note the device identifier distinction:
- **Mobile MCP `--device` argument**: AVD name (`skating_api36`)
- **ADB `-s` argument**: emulator serial (`emulator-5554`)

Common Mobile MCP CLI invocations:

```powershell
# List connected devices
node tools/mobile-testing/mobile.mjs mobile_list_available_devices

# Launch or terminate the app
node tools/mobile-testing/mobile.mjs mobile_launch_app --device skating_api36 --packageName com.skatingcoach.android
node tools/mobile-testing/mobile.mjs mobile_terminate_app --device skating_api36 --packageName com.skatingcoach.android

# Read accessibility elements on screen
node tools/mobile-testing/mobile.mjs mobile_list_elements_on_screen --device skating_api36

# Capture full-screen PNG via ADB (preferred over MCP app-only capture on Windows software GPU)
.\android\.tools\sdk\platform-tools\adb.exe -s emulator-5554 exec-out screencap -p > tmp\mobile-testing\screen-check.png
```

## 4. Automated End-to-End Test Suites

Run sequentially (never run two UI scripts against the same emulator concurrently):

```powershell
# Offline / deterministic contract & UI flows
npm.cmd run test:plan --prefix tools/mobile-testing
npm.cmd run test:profile --prefix tools/mobile-testing
npm.cmd run test:resilience --prefix tools/mobile-testing

# Expert QA & Video review flow
node tools/mobile-testing/expert.mjs

# Live cloud coaching end-to-end flow (requires live LLM server configured)
node tools/mobile-testing/live-coach.mjs
```

## 5. Verification Checklist

1. Check `adb -s emulator-5554 shell getprop sys.boot_completed` returns `1`.
2. Confirm `adb -s emulator-5554 reverse --list` includes the target server TCP port.
3. Inspect `adb -s emulator-5554 logcat -d *:E` or crash buffer (`logcat -b crash -d`) to confirm zero `AndroidRuntime` fatal exceptions for `com.skatingcoach.android`.
4. Visually inspect saved screenshots in `tmp/mobile-testing/` via `read_file`.
