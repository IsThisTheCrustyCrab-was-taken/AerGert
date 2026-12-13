# Capture mode – evaluation protocol

How to measure whether capture mode (a) **sees** the devices that could follow someone, and (b) **decides correctly** whether one did. Part A evaluates the filters, part B the processing and rollover policy. Both parts only use what the app already records, plus a ground-truth log you keep by hand.

Code referenced here:

| What | Where |
|---|---|
| Filter set (versioned) | `capture/CaptureFilters.kt` |
| Session limits, retention, storage cap | `capture/CapturePolicy.kt` |
| Linking and classification thresholds | `capture/processing/ProcessingParams.kt` |
| Coverage computation | `capture/processing/FilterCoverage.kt` |
| Offline replay and parameter sweep | `app/src/test/.../capture/processing/CaptureProcessorTest.kt` (synthetic) and `CaptureReplayTest.kt` (real data) |
| Debug screen (census, coverage, export) | Debug → *Capture mode* (`ui/debug/CaptureDebugFragment.kt`) |

---

## General setup

- **Recorder phone**: Android 12–14, debug build, battery optimisation disabled for the app, location and Bluetooth permissions granted, Bluetooth on. Accepting every prompt on first launch covers all of this except switching Bluetooth on (`docs/capture-deploy.md`).
- Before every run note: date, time, place, recorder model and Android version, filter set version (shown on the debug screen), battery level.
- After a series, **Export capture database** from the debug screen and keep the file together with the run log. Every session has its own salt, so hashes from different sessions cannot be compared. That is intended; all analysis is per session.
- Disable *Delete all capture data* during a series. Raw data is deleted 48 h after processing (`rawRetentionMs`), so **export within 48 h** or raise the retention for the duration of the study.
- Alternative to exporting: the **debug upload** sends every processed session to your own server once the phone is on Wi-Fi (debug builds only). Set URL and token in `capture_deploy.properties` before building, see `docs/capture-deploy.md`; phones then upload with no setup in the app. While it is on, raw data is kept until uploaded. API and body format: `docs/api/capture-upload-api.yaml`.

---

## Part A – Filter quality (census)

Question: *what fraction of the battery-powered devices around us does the filter set catch, and which devices do we miss?*

### A1. Environment census

A census session scans **without filters**. Android only delivers unfiltered results while the screen is on, so keep the capture debug screen open (it keeps the screen on).

1. Debug → Capture mode → **Start census**. Record for **10 minutes**, phone held still or carried as noted.
2. **Stop**, then **Filter coverage of latest census**. Copy the report into the log.
3. Repeat in each environment, at least **3 times on different days / times of day**:

| ID | Environment | Notes |
|---|---|---|
| E1 | Home | Baseline, few foreign devices |
| E2 | Office / lecture hall | Many phones, laptops |
| E3 | Train or bus | Many phones, moving |
| E4 | Busy street (walking) | High turnover |
| E5 | Parking lot | Cars, tags |
| E6 | Highway drive (passenger records) | Short contacts |

**Metrics** (all in the coverage report):

| Metric | Meaning | Target |
|---|---|---|
| Address coverage | covered addresses / all addresses | report, no target (includes non-trackable junk such as beacons) |
| Time-weighted coverage | same, weighted by how long each address was around | ≥ 90 % in E2–E4 |
| Hits per filter | addresses matched by a filter | report |
| Unique hits per filter | addresses matched *only* by this filter | a filter with 0 unique hits in all environments is a candidate for removal (saves a hardware slot) |
| Top uncovered | most frequent company IDs / service UUIDs without a filter | candidates for the next filter version |

**Sanity checks** for each census:
- A filtered capture session (normal *Start capture*) of 10 min at the same place right after the census should see roughly as many **covered** addresses as the census. Far fewer means the hardware filters are not working as expected on this phone.
- The session's `scan failures` line must be empty. Error code `5` (`SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES`) means the filter set is too large for this chip.

### A2. Known-device matrix

Question: *would we see a specific phone or wearable if someone hid it?*

For every test device you can get hold of (e.g. iPhone, Pixel, Galaxy, Xiaomi/Huawei phone, Apple Watch, Galaxy Watch, earbuds, AirTag, SmartTag, Tile), record it in each state below. Put **only that device and the recorder** in a quiet place (E1, other devices switched off or away), run a 5-minute filtered capture, then a 5-minute census, and check which `matchedFilters` and which company ID / service UUID appear.

| State | How |
|---|---|
| S1 | Screen on, unlocked |
| S2 | Locked, idle, Bluetooth on, no paired devices nearby |
| S3 | Locked, idle, paired accessory (watch/earbuds) connected |
| S4 | Locked and idle for 30 min (doze) |
| S5 | Flight mode with Bluetooth re-enabled |

Fill in one table per filter set version:

| Device | OS | S1 | S2 | S3 | S4 | S5 | Matching filter(s) |
|---|---|---|---|---|---|---|---|
| e.g. iPhone 13 | iOS 18 | ✔ | ✔ | ✔ | ? | ✔ | apple |

✔ = seen by the filtered capture, ○ = only seen in the census (filter missing), ✘ = not seen at all (silent).

**Acceptance**: every phone model is ✔ in at least one *idle* state (S2–S4), or documented as Bluetooth-silent in that state. A ○ always leads to a filter change in the next version.

---

## Part B – Processing and rollover policy

Question: *does processing find a device that really follows the user, without raising findings when nothing follows?*

### B1. Drives

Ground truth comes from the experiment design, not from the data: we know when a follower was hidden in the car.

- **Follower drives** (≥ 10): a test phone (the *follower*) is hidden in the car (e.g. under a seat, in the trunk), **locked and idle**, not paired with the recorder. Vary the follower model between drives.
- **Control drives** (≥ 10): same kinds of routes, **no follower**. The driver's own devices are allowed (that is the realistic case).
- Mix city and highway, 20–60 min each. Keep the recorder in the driver's pocket or the centre console, like a user would.
- Start capture before departure and stop it after arrival, so one drive = one session. If a session is rolled over during a drive, note all session IDs.
- Run log per drive:

```
sessionId, follower (1/0), follower model, follower position, route type, start, end, notes
```

Optional, reported separately: walking routes and public transport with a person carrying the follower 1–3 m behind the recorder. Expect worse results there; those runs show the limits, they are not tuning data.

### B2. Metrics

| Metric | Definition | Target |
|---|---|---|
| Detection rate | follower drives with ≥ 1 finding / follower drives | ≥ 0.8 |
| False findings per hour | findings on control drives / control-drive hours | ≤ 0.1 (≤ 1 per 10 h) |
| Chain coverage | longest chain duration on a follower drive / drive duration (check in the debug report: the follower's finding duration) | ≥ 0.8 |
| Ambiguous-link rate | `ambiguousLinks` / (`linkedRotations` + `ambiguousLinks`) per session | report; high values in traffic show linking limits |
| Time to detection | from session start until the end of the first session window that yields the finding | report per rollover policy |
| Storage | `bytesWritten` per hour, per route type | must fit the 500 MB cap for the intended recording time |
| Battery | (`batteryStart` − `batteryEnd`) per hour | report |

Notes on the follower's identity: we never know which hashed address is the follower. On a follower drive, any finding that is *not* a bonded device and lasts most of the drive counts as a detection. Control drives tell us how often that happens without a follower. Comparing the two is what makes the result meaningful.

### B3. Offline replay and threshold tuning

All thresholds live in `ProcessingParams`, and processing is a pure function of the stored data, so it can be re-run on exported recordings with other settings:

1. Export the capture database (debug screen).
2. Write `truth.csv`:
   ```
   # sessionId,follower
   12,1
   13,0
   ```
3. Run:
   ```bash
   CAPTURE_DB=/path/capture_db.sqlite CAPTURE_TRUTH=/path/truth.csv ./gradlew :app:testDebugUnitTest --rerun --tests '*CaptureReplayTest*'
   ```
4. Read `app/build/capture-replay.csv`. One row per combination of session window (30/60/120 min) × minimum distance × minimum duration × minimum presence × maximum handover RSSI difference, with detection rate, mean minutes to detection and false findings per hour.

Rules to avoid fooling ourselves:
- **Split the drives** before tuning: choose thresholds on half of the follower and control drives, then report the metrics on the other half with those thresholds fixed.
- Choose the combination with the **highest detection rate among those meeting the false-finding budget** (≤ 0.1 / h). Among ties, prefer the shortest time to detection, then the least strict thresholds.
- Copy the chosen values into the defaults of `ProcessingParams` and note the evaluation in the commit message.

### B4. Rollover policy

The replay's *window* column simulates shorter sessions on the same data (a 120 min recording processed as 4 × 30 min windows). Use it to trade off:

- **Shorter windows**: earlier detection, more processing runs, but a follower whose presence spans a window boundary is split and may fall below `minDurationMs`.
- **Longer windows**: more context per run, later detection, more raw data before processing.

Pick `maxSessionDurationMs` from the window length with the best detection-latency / detection-rate trade-off, and check that `maxSessionBytes` and `maxSessionDistanceMeters` don't cut sessions shorter than that on typical drives (look at `endReason` in the session list: `DURATION` should dominate).

---

## Reporting template

```
Filter set version: v1            Processing params: (commit hash)
Recorder: Pixel 6, Android 14     Study period: 2026-12-01 – 2026-12-14

A1 Census (time-weighted coverage, mean of 3 runs)
  E1 home ..... 97 %   E2 office ... 91 %   E3 train ... 88 %
  E4 street ... 86 %   E5 parking .. 93 %   E6 highway . 90 %
  Top uncovered: company 0x0499 (Ruuvi), service FD6F, …
  Filters without unique hits: microsoft

A2 Known devices: see table (12 devices × 5 states), 2 silent cases: …

B Drives: 12 follower / 12 control, 9.5 h control time
  Tuned on: 6 + 6, evaluated on: 6 + 6
  Detection rate ........... 5/6
  False findings per hour .. 0.0 (0 in 4.6 h)
  Mean time to detection ... 38 min (window 60 min)
  Storage .................. 31 MB/h city, 12 MB/h highway
  Battery .................. 9 %/h
  Chosen params: minDistance 5 km, minDuration 20 min, minPresence 0.8, maxRssiDelta 8 dB
```

(The numbers above are placeholders that show the format, not results.)
