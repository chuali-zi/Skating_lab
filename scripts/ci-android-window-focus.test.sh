#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/ci-android-window-focus.sh"
home=com.android.launcher3
android_window_has_focus "$home" $'  mCurrentFocus=Window{49c4b1 u0 com.android.launcher3/com.android.launcher3.uioverrides.QuickstepLauncher}\r'
android_window_has_focus "$home" '  mCurrentFocus=Window{49c4b1 u10 com.android.launcher3/.QuickstepLauncher}'
for non_home in   'mCurrentFocus=null'   'mCurrentFocus=Window{49c4b1 u0 Application Not Responding: com.android.launcher3}'   'mCurrentFocus=Window{49c4b1 u0 com.android.launcher3.test/.Activity}'   'mCurrentFocus=Window{49c4b1 u0 com.android.systemui/.Keyguard}'   'mFocusedApp=ActivityRecord{49c4b1 u0 com.android.launcher3/.QuickstepLauncher}'; do
  if android_window_has_focus "$home" "$non_home"; then
    printf 'Incorrectly accepted foreground window: %s\n' "$non_home" >&2
    exit 1
  fi
done
echo 'Window focus: 2 foreground and 5 negative cases passed'
