# Deploying capture mode to test phones

Goal: set the values once, put the app on any number of phones, and get uploaded recordings
without touching the app on any phone.

## 1. Set the values (once)

```bash
cp capture_deploy.properties.example capture_deploy.properties   # git-ignored
```

Fill in `CAPTURE_UPLOAD_URL` and `CAPTURE_UPLOAD_TOKEN`. The example also switches on
`CAPTURE_AUTOSTART` and `CAPTURE_SKIP_ONBOARDING`. For a server with a self-signed or home CA
certificate, set `CAPTURE_UPLOAD_CA_CERT` to the CA's PEM file. Only the upload trusts it, and
the build fails if the file is missing or broken.

All keys are read by **debug builds only**. Release builds never upload and never start capture
on their own.

## 2. Build

```bash
./gradlew assembleDebug
```

## 3. Put it on the phones

Connect the phones over USB (USB debugging authorized, no secure lock screen while the script runs):

```bash
scripts/provision_capture.sh
```

For every connected phone it:

1. installs the APK and grants location, background location, Bluetooth and notification permissions,
   the one thing an APK cannot carry,
2. exempts the app from battery optimisation and allows exact alarms,
3. writes the per-phone file `files/capture_deploy.properties` (via `adb run-as`, so only
   debuggable builds can get one) with a device label, by default `<model>-<last 4 of serial>`,
4. starts the app once, which applies the config and starts capture, and checks that the capture
   service is running.

From then on the phone records, processes each closed session and uploads it on unmetered
networks. Capture resumes after a reboot or app update.

Options: `--labels phones.txt` (lines `SERIAL LABEL`), `-s SERIAL` for single phones,
`--set KEY=VALUE` for per-phone overrides (e.g. another server or `CAPTURE_UPLOAD_ENABLED=false`),
`--no-install` to only reconfigure. Run it again at any time; restarting the app ends a running
session (data up to the last flush is kept).

### Without the script

Install `app-debug.apk` any way (adb, file share, download link) and open the app once. It then:

1. shows onboarding for the base permissions (location, Bluetooth) if any are missing, even with
   `CAPTURE_SKIP_ONBOARDING`,
2. switches capture on (`CAPTURE_AUTOSTART`) and starts it,
3. asks for what capture mode needs on top, one after the other, skipping what is already granted:
   notifications (Android 13+), background location (Android 10+; on Android 11+ this opens the
   app's location settings, pick *Allow all the time*), and the battery optimisation exemption.

Denying any of these is allowed; capture still runs, with these limits: no visible notification,
no location after a reboot or app update (Android 14+ refuses a location foreground service started
in the background), and Doze may delay the recording. The app asks again at the next cold start.
Exact alarms need nothing: they are granted automatically.

What you do not get without the script: a readable device label (the device ID is used, see
below) and per-phone overrides (`--set`).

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
warnings, the device ID, pending sessions and the last upload result.

| Key | Default | Notes |
|---|---|---|
| `CAPTURE_UPLOAD_URL` | – | HTTPS, ends with `/` |
| `CAPTURE_UPLOAD_TOKEN` | – | bearer token |
| `CAPTURE_UPLOAD_ENABLED` | on when a URL is set | |
| `CAPTURE_UPLOAD_CA_CERT` | – | build time only, path to a PEM file |
| `CAPTURE_AUTOSTART` | off | switches capture mode on |
| `CAPTURE_SKIP_ONBOARDING` | off | marks onboarding done |
| `CAPTURE_DEVICE_LABEL` | device ID | per phone, sent as `deviceLabel` in the upload header |
| `PROVISIONED_AT` | – | written by the script |

Autostart and skip-onboarding are applied **once per configuration**: if someone stops capture
on the phone, it stays stopped until the phone is provisioned again (each run writes a new
`PROVISIONED_AT`) or the build-time values change.

The upload's `deviceId` stays a random UUID per installation, because the server keys
recordings by `deviceId` + `sessionId` and session IDs restart after a reinstall. Group by
`deviceLabel` from the header record. Without a configured label, `deviceLabel` is the device ID,
so phones never share a label, but a reinstalled phone shows up as a new one.
