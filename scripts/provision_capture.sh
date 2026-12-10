#!/usr/bin/env bash
# Installs the preconfigured debug build on every connected phone and gets capture mode running,
# with no taps on the phone. Settings come from capture_deploy.properties at build time; this
# script adds what an APK cannot carry: runtime permissions, battery exemption, a device label.
# Guide: docs/capture-deploy.md
set -euo pipefail

usage() {
  cat <<'USAGE'
Usage: scripts/provision_capture.sh [options]

  -a, --apk PATH       APK to install (default: app/build/outputs/apk/debug/app-debug.apk)
  -s, --serial SERIAL  only this phone (repeatable; default: every connected phone)
  -l, --labels FILE    lines "SERIAL LABEL" (# comments allowed);
                       default label: <model>-<last 4 characters of the serial>
      --set KEY=VALUE  per-phone override written to the device file (repeatable),
                       e.g. --set CAPTURE_UPLOAD_ENABLED=false
      --no-install     keep the installed app, only (re)configure and restart it
  -p, --package NAME   application ID (default: de.seemoo.at_tracking_detection.debug)
  -h, --help

Phones need USB debugging enabled and authorized, and should have no secure lock screen
while the script runs (the app has to come to the foreground once).
Restarting the app ends a running capture session; data up to the last flush is kept.
USAGE
}

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
PKG="de.seemoo.at_tracking_detection.debug"
LABELS=""
INSTALL=1
SERIALS=()
OVERRIDES=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    -a|--apk) APK="$2"; shift 2 ;;
    -s|--serial) SERIALS+=("$2"); shift 2 ;;
    -l|--labels) LABELS="$2"; shift 2 ;;
    --set)
      [[ "$2" == *=* ]] || { echo "--set needs KEY=VALUE, got '$2'" >&2; exit 2; }
      OVERRIDES+=("$2"); shift 2 ;;
    --no-install) INSTALL=0; shift ;;
    -p|--package) PKG="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
  esac
done

command -v adb >/dev/null || { echo "adb not found in PATH" >&2; exit 1; }
if [[ $INSTALL -eq 1 && ! -f "$APK" ]]; then
  echo "APK not found: $APK (build it with ./gradlew assembleDebug)" >&2
  exit 1
fi
if [[ ! -f "$ROOT/capture_deploy.properties" ]]; then
  echo "Note: no capture_deploy.properties in the project root; the APK only has what --set adds." >&2
fi

if [[ ${#SERIALS[@]} -eq 0 ]]; then
  while read -r serial state; do
    case "$state" in
      device) SERIALS+=("$serial") ;;
      unauthorized) echo "Skipping $serial: USB debugging not authorized on the phone" >&2 ;;
      offline) echo "Skipping $serial: offline" >&2 ;;
    esac
  done < <(adb devices | tail -n +2 | awk 'NF >= 2 {print $1, $2}')
fi
[[ ${#SERIALS[@]} -gt 0 ]] || { echo "No phones connected" >&2; exit 1; }

label_for() {
  local serial="$1" label=""
  if [[ -n "$LABELS" ]]; then
    label="$(awk -v s="$serial" '$1 == s && $1 !~ /^#/ {print $2; exit}' "$LABELS")"
  fi
  if [[ -z "$label" ]]; then
    local model
    model="$(adb -s "$serial" shell getprop ro.product.model | tr -d '\r')"
    label="$(echo "$model" | tr '[:upper:]' '[:lower:]' | tr ' ' '-' | tr -cd 'a-z0-9._-')-${serial: -4}"
  fi
  echo "$label"
}

# Runs with set -e disabled (called as `provision || ...`), so every step that matters is checked.
provision() {
  local serial="$1"
  local a=(adb -s "$serial")
  local sdk label tmp component
  sdk="$("${a[@]}" shell getprop ro.build.version.sdk | tr -d '\r')"
  label="$(label_for "$serial")"
  echo "== $serial ($label, Android SDK $sdk)"

  if [[ $INSTALL -eq 1 ]]; then
    echo "   installing $(basename "$APK")"
    if ! "${a[@]}" install -r -g "$APK" >/dev/null; then
      echo "   FAILED: install" >&2
      return 1
    fi
  fi

  # -g grants most runtime permissions; grant explicitly too, since -g skips some
  # (e.g. background location on some versions). Errors mean "not needed on this SDK".
  local perms=(android.permission.ACCESS_FINE_LOCATION android.permission.ACCESS_COARSE_LOCATION)
  [[ $sdk -ge 29 ]] && perms+=(android.permission.ACCESS_BACKGROUND_LOCATION)
  [[ $sdk -ge 31 ]] && perms+=(android.permission.BLUETOOTH_SCAN android.permission.BLUETOOTH_CONNECT)
  [[ $sdk -ge 33 ]] && perms+=(android.permission.POST_NOTIFICATIONS)
  for p in "${perms[@]}"; do "${a[@]}" shell pm grant "$PKG" "$p" >/dev/null 2>&1 || true; done
  # Long captures: no Doze restrictions, exact alarms for the regular background scans
  "${a[@]}" shell dumpsys deviceidle whitelist "+$PKG" >/dev/null 2>&1 || true
  [[ $sdk -ge 31 ]] && { "${a[@]}" shell appops set "$PKG" SCHEDULE_EXACT_ALARM allow >/dev/null 2>&1 || true; }

  # Per-device file in the app's private storage. run-as only works for debuggable builds.
  tmp="$(mktemp)"
  {
    echo "# Written by scripts/provision_capture.sh"
    echo "PROVISIONED_AT=$(date +%s)"
    echo "CAPTURE_DEVICE_LABEL=$label"
    for kv in "${OVERRIDES[@]+"${OVERRIDES[@]}"}"; do echo "$kv"; done
  } > "$tmp"
  "${a[@]}" shell run-as "$PKG" mkdir -p files
  "${a[@]}" exec-in "run-as $PKG sh -c 'cat > files/capture_deploy.properties'" < "$tmp"
  rm -f "$tmp"
  if ! "${a[@]}" shell run-as "$PKG" cat files/capture_deploy.properties | grep -q PROVISIONED_AT; then
    echo "   FAILED: could not write the device file (is $PKG a debug build?)" >&2
    return 1
  fi

  # Restart so the app reads the new file, then bring it to the foreground once:
  # that applies the config and starts capture mode.
  "${a[@]}" shell am force-stop "$PKG"
  "${a[@]}" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
  "${a[@]}" shell wm dismiss-keyguard >/dev/null 2>&1 || true
  component="$("${a[@]}" shell cmd package resolve-activity --brief \
    -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "$PKG" | tr -d '\r' | tail -n 1)"
  "${a[@]}" shell am start -W -n "$component" >/dev/null

  for _ in 1 2 3 4 5 6 7 8 9 10; do
    if "${a[@]}" shell dumpsys activity services "$PKG" | grep -q 'capture.CaptureService'; then
      echo "   OK: capture running, label $label"
      return 0
    fi
    sleep 1
  done
  echo "   FAILED: capture service not running. Is CAPTURE_AUTOSTART=true? Is the phone unlocked?" >&2
  echo "   Check: adb -s $serial logcat -d | grep -i 'deploy config'" >&2
  return 1
}

failed=()
for serial in "${SERIALS[@]}"; do
  provision "$serial" || failed+=("$serial")
done

echo
echo "Provisioned $(( ${#SERIALS[@]} - ${#failed[@]} ))/${#SERIALS[@]} phone(s)."
if [[ ${#failed[@]} -gt 0 ]]; then
  echo "Failed: ${failed[*]}" >&2
  exit 1
fi
