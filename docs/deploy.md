# Deploying to test phones

Goal: set the values once, put the app on any number of phones, and get uploaded recordings,
phantom trackers and server messages without touching the app on any phone.

`deploy.properties` holds everything fixed before deployment: our server (used by everything that
talks to it: phantom trackers, server messages, the capture upload and the app usage upload),
capture mode presets and paranoid mode.

## 1. Set the values (once)

```bash
cp deploy.properties.example deploy.properties   # git-ignored
```

Fill in `SERVER_URL` and `SERVER_TOKEN`. The example also switches on
`CAPTURE_AUTOSTART` and `CAPTURE_SKIP_ONBOARDING`. For a server with a self-signed or home CA
certificate, set `SERVER_CA_CERT` to the CA's PEM file. Only the server client trusts it, and
the build fails if the file is missing or broken. For live demos, set `PARANOID_MODE=true`
(see *Paranoid mode* below).

All keys are read by **debug builds**. Release builds only read the server for the app usage
upload (`SERVER_URL`, `SERVER_TOKEN`, `SERVER_CA_CERT`, `APP_USAGE_UPLOAD_ENABLED`) and
`PARANOID_MODE`: they never upload capture recordings and never start capture on their own.
Phantom trackers and server messages need a debug build.

> Renamed from `capture_deploy.properties`: rename the file and the keys `CAPTURE_UPLOAD_URL` →
> `SERVER_URL`, `CAPTURE_UPLOAD_TOKEN` → `SERVER_TOKEN`, `CAPTURE_UPLOAD_CA_CERT` →
> `SERVER_CA_CERT`. The build fails with this hint while the old file or keys are still there.

## 2. Build

```bash
./gradlew assembleDebug
```

## 3. Put it on the phones

Install `app-debug.apk` any way (adb, file share, download link) and open the app once. It then:

1. shows onboarding for the base permissions (location, Bluetooth) and usage access if any are
   missing, even with `CAPTURE_SKIP_ONBOARDING`,
2. switches capture on (`CAPTURE_AUTOSTART`) and starts it,
3. asks for what capture mode needs on top, one after the other, skipping what is already granted:
   notifications (Android 13+), background location (Android 10+; on Android 11+ this opens the
   app's location settings, pick *Allow all the time*), and the battery optimisation exemption.

Denying any of these is allowed; capture still runs, with these limits: no visible notification,
no location after a reboot or app update (Android 14+ refuses a location foreground service started
in the background), and Doze may delay the recording. The app asks again at the next cold start.
Exact alarms need nothing: they are granted automatically.

To get everything, accept every prompt, pick *Precise* location and *Allow all the time* for
background location.

### Per-phone settings (optional)

The app also reads `files/deploy.properties` from its private storage (or, if that is missing,
the old `files/capture_deploy.properties`). It takes the same
keys and wins over the build-time file; use it for a device label (`CAPTURE_DEVICE_LABEL`) or
per-phone overrides such as another server or `CAPTURE_UPLOAD_ENABLED=false`. Only debuggable
builds can get one, through `adb run-as`:

```bash
adb exec-in "run-as de.seemoo.at_tracking_detection.debug sh -c 'mkdir -p files && cat > files/deploy.properties'" < phone.properties
```

```bash
adb shell am force-stop de.seemoo.at_tracking_detection.debug
```

Then open the app again; restarting it ends a running capture session (data up to the last flush
is kept). Put a new `PROVISIONED_AT` value in the file to make autostart and skip-onboarding
apply once more.

### Permission texts (placeholders)

The explanation shown before the background location request is a placeholder. Replace the
strings marked `[TODO]` in `app/src/main/res/values/strings_capture.xml`:

- `capture_permission_background_location_title`
- `capture_permission_background_location_message`

Notifications and the battery exemption use Android's own dialogs. To explain them first, add a
dialog like `explainBackgroundLocation()` in `ui/CapturePermissionRequester.kt`.

## Which value wins

Per key: **per-phone file > build-time file > default**. An empty value counts as unset.
Debug → Capture mode → *Debug upload* shows each value and where it came from, any config
warnings, the device ID and name, the installation ID, pending sessions and the last upload result.

| Key | Default | Notes |
|---|---|---|
| `SERVER_URL` | – | HTTPS, ends with `/`; used by everything that talks to our server |
| `SERVER_TOKEN` | – | bearer token |
| `CAPTURE_UPLOAD_ENABLED` | on when a URL is set | |
| `APP_USAGE_UPLOAD_ENABLED` | on when a URL is set | live app usage upload to the same server (`putAppUsageDay` in `docs/api/capture-upload-api.yaml`); while on, a notification shows that it runs |
| `SERVER_CA_CERT` | – | build time only, path to a PEM file |
| `CAPTURE_AUTOSTART` | off | switches capture mode on |
| `CAPTURE_SKIP_ONBOARDING` | off | marks onboarding done |
| `PARANOID_MODE` | off | locks the *Paranoid (demo)* sensitivity, see below |
| `CAPTURE_DEVICE_LABEL` | – | per phone, sent as `deviceLabel` in the upload headers |
| `PROVISIONED_AT` | – | per phone; any new value re-applies autostart and skip-onboarding |

Autostart and skip-onboarding are applied **once per configuration**: if someone stops capture
on the phone, it stays stopped until the per-phone file gets a new `PROVISIONED_AT` or the
build-time values change.

Every request identifies the phone by the same `deviceId`: its Android ID, which survives
reinstalls (only a factory reset or a different signing key changes it). Capture sessions are
keyed by their start time, so a reinstalled phone does not overwrite its earlier uploads. The
header records also carry `deviceName` (the phone's name from its settings), and the capture
header the `installationId`, the random per-installation UUID that was the `deviceId` before.
See *Device identity* in `docs/api/capture-upload-api.yaml`.

## Paranoid mode (live demos)

With default settings a phantom tracker needs at least an hour (3 sightings spanning 60 minutes,
at 3 locations at least 150 m apart unless location use is off) before it warns. The
*Paranoid (demo)* sensitivity removes all of that:

- a phantom tracker warns on its **first sighting**, wherever the phone is,
- the same tracker warns again after **5 minutes** at the earliest, and only if it was seen again,
- the permanent scanner (Android 12+) is switched on and ends a scan window, and so records a
  sighting, every **30 seconds** instead of every 15 minutes.

So a tracker enabled on the server warns within about 30 seconds (15 on average). Older phones
have no permanent scanner and still get a sighting only every 15 minutes.

Only phantom trackers can raise warnings at all, so this cannot cause false alarms for real
devices. It costs battery (continuous scanning, two server requests every 30 seconds).

Anyone can pick it under Settings → Detection Sensitivity. With `PARANOID_MODE=true` it is
**locked**: the app switches back to it at every start, and the sensitivity and permanent scanner
settings are disabled.

