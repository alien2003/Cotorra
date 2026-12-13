# X3 spike (stage 1)

Date: 2026-12-13. Status: protocol written, spike apps written (not yet built by CI, not yet run on the device), no
device results yet.

Goal: before the main development, check on the OPPO Watch X3 (Wear OS 6, ColorOS Watch, dual-chip) the risks that
could change the product design. Facts from documentation are in `platform-facts.md`; this file records what the real
device does. Raw logs stay in `.data/spike/` (git-ignored); only aggregates without raw values are written here.

## Questions and pass criteria

| # | Question | Pass | If it fails |
|---|---|---|---|
| 1 | Does a `health` foreground service with sensors live the whole night? Which battery settings does it need? | Service alive from start to the morning alarm; >= 95 % of 10-s epochs have `C_k >= 25` (ADR 0006 3.2) and no gap between accelerometer batches longer than 2 x the configured `maxReportLatency` | Stop and offer the owner options (CLAUDE.md) |
| 2 | Real rate and delivery latency of accelerometer and heart rate with the screen off | Accelerometer >= 25 Hz delivered in batches; heart rate valid or held (ADR 0006 3.3, sample-and-hold of an on-change sensor) for >= 90 % of epochs from at least one source; the HR inter-event interval distribution and accuracy transitions are logged (an on-change sensor sends nothing while bpm is stable, so event spacing alone is not a criterion) | Adapt features (e.g. lower rate) |
| 3 | Does alarm vibration break through Bedtime mode and Do Not Disturb of ColorOS Watch? Are strong and soft vibrations distinguishable? Does the ringing screen appear by itself? | `USAGE_ALARM` vibration felt in both modes; soft and strong told apart; record which path brings the ringing screen | Stop and offer the owner options |
| 4 | Is the Data Layer available between the X3 and the owner's phone, and what happens when the phone is away? | Phone node listed, message round trip works, failure when away is detected and recovers | Phone companion features redesigned (watch keeps working alone) |
| 5 | Battery drain over a night with tracking (and a baseline without) | Tracking window costs <= 3 % (hypothesis target) | Adjust sampling and batching |

## The spike apps
- `tools/spike-wear` (`io.github.alien2003.cotorra.spike`, watch) and `tools/spike-phone` (same applicationId, phone).
  Debug builds from the same CI job, so both carry the same debug signature (the Data Layer requires it). Install both
  from one CI run: artifacts `cotorra-spike-debug` (watch) and `cotorra-spike-phone-debug` (phone) of the `apk` job.
- The phone spike declares the capability `cotorra_spike_phone` (`res/values/wear.xml`) and answers `/spike/ping` with
  `/spike/pong` (same payload) from a `WearableListenerService`, which also records the watch's `/spike/item`
  DataItems.
- Never released; separate applicationId, so the real app is not affected.

### Watch screens
1. **Permissions**: requests heart-rate permission (`health.READ_HEART_RATE` on API 36, `BODY_SENSORS` below),
   background health data, notifications, activity recognition, each with a one-line reason.
2. **Vibration**: "Strong (alarm)", "Soft pulse", "Soft x3"; shows `hasAmplitudeControl`.
3. **Test alarm in 2 min**: `setAlarmClock` -> receiver -> `systemExempted` foreground service -> `CATEGORY_ALARM`
   notification with an Ongoing Activity, `USAGE_ALARM` vibration for 60 s, and an attempt to bring the ringing screen
   to the front (direct start from the service and, separately logged, a full-screen intent). The ringing screen logs
   when and how it was resumed.
4. **Heart-rate A/B**: 5 min `SensorManager.TYPE_HEART_RATE`, then 5 min Health Services `MeasureClient`, screen off;
   logs sample count and intervals. Both phases run under one partial wake lock (CPU awake), so the two sources are
   compared under the same conditions; the screen-off case without a wake lock is the night test. Both phases count
   only medium or high accuracy as reliable. The `MeasureClient` phase first logs the capabilities and is skipped
   (`hr_measure_unsupported`) when `HEART_RATE_BPM` is not supported.
5. **Night test**: the owner sets the wake time; a `health` foreground service runs until then with the accelerometer
   (batched, latency of ADR 0006 section 12 "Sensor delivery", at most 60 s), heart rate (`SensorManager`), off-body
   and step detector sensors, all with the same latency. One night with the per-minute partial wake lock
   `cotorra:SensorDrain` (the configuration Cotorra would ship); a second night without it is optional (question 5,
   battery-vs-delivery trade-off). Recorded once: the
   accelerometer actually used and its `isWakeUpSensor()`, whether a wake-up accelerometer exists, `fifoReserved` /
   `fifoMax` of each sensor, presence of `TYPE_LOW_LATENCY_OFFBODY_DETECT`. Per-minute aggregates: event counts per
   sensor; accelerometer samples per 10-s epoch (min / median / max) and empty 200-ms bins; batch inter-arrival times
   and whether batches keep arriving while the AP is suspended; max delivery latency and the arrival order of the four
   streams relative to the accelerometer batch (for ADR 0006 3.6); HR inter-event intervals, accuracy changes and the
   heart-rate median; whether HR reports `NO_CONTACT` when the watch is taken off (a short off-wrist test before
   sleep); battery level; screen and Doze state; service lifecycle (start, stop, unexpected restart). At the wake time
   the test alarm of screen 3 rings.
   The morning alarm has its own PendingIntent, so a separate 2-minute test alarm neither replaces nor cancels it;
   only the morning alarm stops the night service.
6. **Baseline night** (optional second night): no sensors, only battery level every 30 min by inexact alarms.
7. **Data Layer**: connected nodes (name, nearby), capability lookup of the phone app, ping message with round-trip
   time, an urgent DataItem; repeatable with the phone's Bluetooth off to see the failure and the recovery.

### Phone screen
Lists connected nodes, answers pings, shows the last DataItem from the watch and its age.

### Export
Logs are files in the watch spike's private storage, directory `files/spike/` (`Context.filesDir`), append-only:

| File | Written by | Content |
|---|---|---|
| `events.jsonl` | every screen and service | One JSON object per line: permission results, vibration tests, alarm schedule/fire/cancel, ringing path (`ring_foreground_started`, or `ring_foreground_failed` plus `ring_stop_without_foreground`, after which a system crash of the process is expected because the receiver used `startForegroundService`, `ring_vibration_started`, `ring_direct_start_called`, `ring_screen_check`, `ringing_activity_create` / `_new_intent` / `_resume` / `_pause` with `source` = `service_direct_start`, `full_screen_intent`, `notification_tap` or `ongoing_activity_touch`, `ring_stopped`), night service lifecycle (`night_create`, `night_start_command` with `restarted_by_system`, `night_sensor` per sensor with wake-up flag and FIFO sizes, `night_offbody`, `night_trim_memory`, `night_task_removed`, `night_destroy`), baseline start/stop. |
| `night.csv` | night test (screen 5) | One row per minute: `wall_time, elapsed_ms, uptime_ms, accel_count, accel_max_gap_ms, accel_max_latency_ms, hr_count, hr_median_bpm, offbody, steps, battery_pct, charging, screen_interactive, device_idle, flush_ok`. The last row (`flush_ok` empty) is written when the service stops. |
| `hr_ab.jsonl` | heart-rate A/B (screen 4) | One line per heart-rate sample (`source` = `sensor_manager` or `measure_client`, boot-relative `sample_ms`, `bpm`, accuracy), availability changes, `hr_measure_capabilities`, and a `hr_phase_summary` per phase (samples, unreliable, median bpm, median and max interval, phase start and end in `elapsedRealtime` and `uptimeMillis`, suspended time, wake lock held). |
| `baseline.csv` | baseline night (screen 6) | `wall_time, elapsed_ms, uptime_ms, battery_pct, charging, screen_interactive, device_idle` every 30 minutes (inexact alarms). |
| `datalayer.jsonl` | Data Layer probe (screen 7) | `nodes`, `capability`, `ping_sent`, `pong` (with `rtt_ms`), `data_put`, and `*_failed` lines with the error. |

Every JSON line carries `wall` (local time with offset), `elapsed_ms` (`SystemClock.elapsedRealtime`) and `uptime_ms`
(`SystemClock.uptimeMillis`); their difference shows CPU suspend time. No raw accelerometer sample is stored. The same
lines go to logcat with the tag `CotorraSpike` (phone: `CotorraSpikePhone`).

The main session pulls them with
`"$ADB_WIN" -s <watch> exec-out run-as io.github.alien2003.cotorra.spike cat files/spike/<file>` for each file above
into `.data/spike/` (with the owner's permission, CLAUDE.md hard rule 5), then uninstalls both spike apps. The phone
spike keeps only counters in its shared preferences (`spike_phone.xml`); nothing needs to be pulled from the phone.

## Owner session (one evening, one night)
APKs: CI run 49050879995 (artifacts `cotorra-spike-debug`, `cotorra-spike-phone-debug`, same debug certificate
SHA-256 `c5facae1...4c237f4f`). The main session installs them with the owner's permission. Battery and background
settings of ColorOS Watch stay at their defaults for the first night: question 1 asks what the defaults allow.

Evening (about 25 min, the phone nearby):
1. **1 Permissions**: grant every item.
2. **2 Vibration**: Strong (alarm), Soft pulse, Soft x3. Owner reports whether soft and strong are clearly different.
3. Bedtime mode and Do Not Disturb on. **3 Test alarm** -> Test alarm in 2 min; screen off, wrist down. Owner reports:
   vibration felt or not, whether the ringing screen appeared by itself; then Stop ringing.
4. **4 Heart-rate A/B** -> Start A/B, screen off, 10 minutes wearing the watch.
5. **7 Data Layer**: Nodes, Capability, Ping, Urgent DataItem; phone Bluetooth off, Ping and Nodes again; Bluetooth on,
   after one minute Ping again.
6. Off-wrist check: watch off the wrist for one minute, then back on.
7. **5 Night test**: set the wake time, Start night test, battery >= 60 %, not on the charger; Bedtime mode stays on.

Morning: the alarm rings at the wake time -> Stop ringing. Owner reports how it felt and the battery level. Then the main
session pulls the logs into `.data/spike/` and uninstalls both spike apps (with permission).

## Results
None yet.
