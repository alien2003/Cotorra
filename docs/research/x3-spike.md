# X3 spike (stage 1)

Date: 2026-12-13. Status: protocol written, spike app in progress, no device results yet.

Goal: before the main development, check on the OPPO Watch X3 (Wear OS 6, ColorOS Watch, dual-chip) the risks that
could change the product design. Facts from documentation are in `platform-facts.md`; this file records what the real
device does. Raw logs stay in `.data/spike/` (git-ignored); only aggregates without raw values are written here.

## Questions and pass criteria

| # | Question | Pass | If it fails |
|---|---|---|---|
| 1 | Does a `health` foreground service with sensors live the whole night? Which battery settings does it need? | Service alive from start to the morning alarm, no gap in accelerometer batches longer than 5 min | Stop and offer the owner options (CLAUDE.md) |
| 2 | Real rate and delivery latency of accelerometer and heart rate with the screen off | Accelerometer >= 25 Hz delivered in batches; heart rate at least every 10 s from at least one source | Adapt features (e.g. lower rate) |
| 3 | Does alarm vibration break through Bedtime mode and Do Not Disturb of ColorOS Watch? Are strong and soft vibrations distinguishable? Does the ringing screen appear by itself? | `USAGE_ALARM` vibration felt in both modes; soft and strong told apart; record which path brings the ringing screen | Stop and offer the owner options |
| 4 | Is the Data Layer available between the X3 and the owner's phone, and what happens when the phone is away? | Phone node listed, message round trip works, failure when away is detected and recovers | Phone companion features redesigned (watch keeps working alone) |
| 5 | Battery drain over a night with tracking (and a baseline without) | Tracking window costs <= 3 % (hypothesis target) | Adjust sampling and batching |

## The spike apps
- `tools/spike-wear` (`io.github.alien2003.cotorra.spike`, watch) and `tools/spike-phone` (same applicationId, phone).
  Debug builds from the same CI job, so both carry the same debug signature (the Data Layer requires it). Install both
  from one CI run.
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
   logs sample count and intervals.
5. **Night test**: the owner sets the wake time; a `health` foreground service runs until then with the accelerometer
   (batched, `maxReportLatency` 60 s), heart rate (`SensorManager`), off-body and step detector sensors. Per-minute
   aggregates: event counts per sensor, batch gaps, max delivery latency, heart-rate median, battery level, screen and
   Doze state, service lifecycle (start, stop, unexpected restart). At the wake time the test alarm of screen 3 rings.
6. **Baseline night** (optional second night): no sensors, only battery level every 30 min by inexact alarms.
7. **Data Layer**: connected nodes (name, nearby), capability lookup of the phone app, ping message with round-trip
   time, an urgent DataItem; repeatable with the phone's Bluetooth off to see the failure and the recovery.

### Phone screen
Lists connected nodes, answers pings, shows the last DataItem from the watch and its age.

### Export
Logs are files in the spike's private storage. The main session pulls them with
`"$ADB_WIN" -s <watch> exec-out run-as io.github.alien2003.cotorra.spike ...` into `.data/spike/` (with the owner's
permission, CLAUDE.md hard rule 5), then uninstalls both spike apps.

## Owner session (one evening, one night)
To be given as exact steps when the APKs are ready.

## Results
None yet.
