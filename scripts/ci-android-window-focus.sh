#!/usr/bin/env bash
# Android's window-manager focus line identifies the real foreground window.
# Match an exact package/component, not a package mentioned in a system dialog.
android_window_has_focus() {
  local package="$1" dump="$2" line
  local component='^[[:space:]]*mCurrentFocus=Window\{[^[:space:]]+[[:space:]]+u[0-9]+[[:space:]]+([^[:space:]/]+)/[^[:space:]}]+\}[[:space:]]*$'
  while IFS= read -r line; do
    if [[ "${line%$'\r'}" =~ $component && "${BASH_REMATCH[1]}" == "$package" ]]; then
      return 0
    fi
  done <<< "$dump"
  return 1
}
