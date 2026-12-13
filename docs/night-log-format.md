# Night log format, version 1

One night log per tracked or attempted alarm occurrence (ADR 0005: occurrence = alarm id + local date of the
deadline). Written by the watch (stage 4), read by the watch (prior-night calibration, morning screen), the phone
(stage 5) and `algo-cli` (offline analysis). Classes and the reader/writer live in `:core-data`
(`io.github.alien2003.cotorra.data.nightlog`). Detector terms: `docs/adr/0006-detector.md` (ADR 0006).

What it holds **[owner]**: features per 10-s epoch, detector decisions, the trigger moment and reason, the outcome and
the morning rating. What it never holds **[owner]**: raw accelerometer samples (nor raw heart-rate samples; only the
per-epoch values below), location, names, account data, serial numbers.

## 1. Container

- **JSON Lines**: UTF-8, one JSON object per line, `\n` line ends, no blank lines. Each object has a type field `t`.
- Append-only while the night runs: every line is appended and flushed when it is produced, so a crash or reboot
  loses at most the line being written. **[decision]** JSON Lines instead of one JSON document so that a partial file
  is still readable and nothing has to be rewritten during the night.
- File name: `night-<deadline local date>-<alarm id first 8 hex>-<log id first 8 hex>.jsonl`, in the app's
  credential-protected files directory `nightlogs/`. (Before the first unlock after a reboot, credential-protected
  storage is not available; tracking then does not start and the alarm rings plain, from the schedule kept in
  device-protected storage. **[decision]**, platform-facts section 1.)
- Line order: `h` first; then `e` and `ev` lines in time order; `o` once (when the occurrence is finished); `r` zero or
  more times after `o` (the last one counts).
- Numbers: times are epoch milliseconds (UTC, `Long`) unless named `k` (epoch index from the grid origin `t0`);
  acceleration features in m/s^2; heart rate in bpm. Rounding as stated per field. `null` = no value.

## 2. Line types

### 2.1 Header `h` (exactly one, first line)

| Key | Type | Content |
|---|---|---|
| `t` | `"h"` | |
| `schemaVersion` | `Int` | 1 (`Schema.VERSION`) |
| `kind` | `String` | `"cotorra-night-log"` |
| `logId` | `String` | UUID v4 of this log |
| `alarmId` | `String` | `Alarm.id` |
| `occurrenceDate` | `String` | local date of the deadline, `yyyy-MM-dd` |
| `method`, `effectiveMethod` | `String` | the alarm's method; the one actually used (`EXACT` for plan `NONE`) |
| `windowMinutes`, `sensitivity`, `plan` | | 15/30/45; `LOW`/`NORMAL`/`HIGH`; `FULL`/`SHORT_CALIBRATION`/`NONE` |
| `deadline` | object | `{"ms": Long, "local": "2026-12-14T07:00", "zone": "Europe/Madrid", "offset": "+01:00"}` |
| `windowStartMs`, `trackingStartMs` | `Long` | planned instants (ADR 0005) |
| `t0Ms`, `t0ElapsedNs` | `Long` | grid origin as wall instant and in the `elapsedRealtimeNanos` base of the boot in which tracking started (null for `EXACT`); after a reboot the latest `ANCHOR` event (2.3) replaces `t0ElapsedNs` |
| `bootCount` | `Int?` | `Settings.Global.BOOT_COUNT` at tracking start (null if unavailable; then the boot instant is compared, ADR 0006 section 10) |
| `epochSeconds`, `binMs` | `Int` | 10, 200 |
| `app` | object | `{"versionName": "0.1.0", "versionCode": 1}` |
| `algoVersion`, `paramsHash`, `params` | | `ALGO_VERSION`, SHA-256 of canonical params JSON, the full `DetectorParams` |
| `device` | object | `{"model": Build.MODEL, "sdkInt": 36}`; no serial, no Android id |
| `sensors` | object | `accel {name, vendor, wakeUp, requestedHz, fifoReserved, fifoMax, latencyMs, wakeLock}` (ADR 0006 section 12, sensor delivery), `hr {source, name, hrHoldSeconds}`, `stepDetector: Boolean`, `offBody: Boolean` |
| `priorNights` | `List<String>` | log ids whose calibration values were combined (ADR 0006, 4.2) |

### 2.2 Epoch row `e` (one per finalised 10-s epoch; none for `EXACT`)

| Key | Type | Content (ADR 0006 section) |
|---|---|---|
| `k` | `Int` | epoch index |
| `n` | `Int` | accelerometer samples in the epoch |
| `c` | `Int` | `C_k`, defined bin changes, 0..50 (3.2) |
| `m` | `Double?` | `M_k`, m/s^2, 4 decimals; null if not movement-valid |
| `z` | `Double?` | robust z, 2 decimals; null before calibration or if invalid |
| `mv` | `Int?` | 1 movement epoch, 0 not; null before calibration or if invalid |
| `h`, `ha` | `Double?`, `Int?` | `h_k` bpm, 1 decimal; `ha` = age in seconds of the held value used when the epoch had no sample (3.3), null if `h` came from samples in the epoch or is null |
| `H` | `Double?` | smoothed `H_k`, 1 decimal |
| `st` | `Int` | step events `s_k` |
| `ob` | `Int` | 1 if off-body at any time in the epoch |
| `mk` | `Int` | masked bins (own vibration, 3.5) |
| `lt`, `lth`, `lts`, `lto` | `Int` | late events dropped (3.6): accelerometer samples, HR, step, off-body events |
| `m5`, `v5` | `Int?` | movement and valid epochs in the last 30 (null before calibration) |
| `s` | `String` | state: `C` calibrating, `W` watching, `A` waiting, `G` gentle, `R` ringing, `U` untracked |
| `f` | `List<String>` | flags present (`L_MV`, `L_HR`, `DEEP`, `DEEP_NO_HR`, `STEPS`, `OFF_BODY`, `DATA_GAP`, `MASKED`, `RATE_CHANGE`, `RESPONSE`, `CALIB`); omitted when empty |
| `a` | `String` | action if not `NONE`: `START_GENTLE`, `PULSE:<level>`, `RING:<reason>`, `UNTRACKED:<reason>`; omitted when none |

Calibration-segment rows are written as they happen (with `z`, `mv`, `m5`, `v5` null); the calibration event (2.3)
carries the threshold, so movement flags of those rows can be recomputed offline exactly. The detector consumes the
features at exactly the precision written here (ADR 0006 3.6, quantisation), so a replay sees the live inputs.

### 2.3 Event `ev`

Common keys: `t: "ev"`, `at` (wall ms), `k` (epoch index or null), `type`, then type-specific keys.

| `type` | Extra keys |
|---|---|
| `TRACKING_START` | `plan`, `actualStartMs` |
| `SENSOR` | `sensor` (`ACCEL`/`HR`/`STEP`/`OFFBODY`), `status` (`REGISTERED`, `UNAVAILABLE`, `FAILED`, `PERMISSION_DENIED`) |
| `CALIBRATED` | `flag` (ADR 0006 4.3), `own {c, s, hrMed, hrLow, nMov, nHr, nCal, movValid, hrValid}`, `used {c, s, T, hrMed, hrLow}` (full double precision, not rounded; a restart loads them), `priorCount {mov, hr}` |
| `STATE` | `from`, `to`, `reason` |
| `GENTLE_PLAN` | `gentleStartMs`, `deep` (Boolean, result of the deep check; null for a sensorless gentle phase), `checkEpoch`, `decidedAtMs`, `skippedPulses` |
| `PULSE` | `i`, `level`, `startMs`, `endMs` |
| `RING_START` | `reason`, `decisionEpochEnd` (ms, null for scheduler rings) |
| `SNOOZE` | `untilMs`, `auto` (Boolean) |
| `DISMISS`, `USER_AWAKE`, `SKIP`, `DISABLE`, `DELETE` | none |
| `EDIT` | `fields` (changed field names) |
| `LATE_DECISION_DROPPED` | `action`, `decisionEpochEnd`, `phase` (ADR 0006 section 9) |
| `ANCHOR` | `bootCount`, `t0ElapsedNs` (after a reboot, ADR 0006 section 10) |
| `UNTRACKED` | `reason` |
| `CLOCK_CHANGE` | `oldDeadlineMs`, `newDeadlineMs`, `zone` |
| `SERVICE_RESTART` | `gapEpochs` |
| `TRACKING_STOP` | `reason` (`DONE`, `UNTRACKED`, `SKIP`, `DISABLE`, `DELETE`, `EDIT`, `CLOCK_CHANGE`, `USER_AWAKE`) |

### 2.4 Outcome `o` (once)

| Key | Content |
|---|---|
| `result` | `SMART` (light-sleep trigger), `GENTLE_RESPONSE` (BOTH only), `DEADLINE`, `LATE_RING`, `USER_AWAKE`, `SKIPPED`, `MISSED`, `UNANSWERED`, `RESCHEDULED` (clock or zone change, or a method / window / time / repeat edit; ADR 0005 sections 5 and 6.3), `CANCELLED` (disable, delete) |
| `ringReason` | ADR 0006 section 11, or null |
| `tracked` | Boolean: the detector ran and was not `UNTRACKED` before the (first) ring; false for `EXACT` and plan `NONE` |
| `untrackedReason` | ADR 0006 section 10, or null |
| `decisionEpochEnd`, `triggerAtMs` | smart decision: epoch end and wall time of the action; null otherwise |
| `minutesBeforeDeadline` | `(deadline - triggerAtMs)` in minutes, 1 decimal; 0 for deadline rings |
| `firstRingAtMs`, `dismissedAtMs`, `snoozes` | |
| `morningLine` | `TRACKED`, `NOT_TRACKED` (the UI shows "Sleep was not tracked") **[owner]**, or null (no line); table below |

`morningLine` by outcome **[decision]**:

| Method / plan / outcome | `morningLine` |
|---|---|
| `EXACT` method (any ring) | null (no line: nothing was meant to be tracked) |
| `SMART`, `GENTLE_RESPONSE` | `TRACKED` |
| Smart method, `DEADLINE` or `UNANSWERED`, `tracked = true` | `TRACKED` |
| Smart method, any untracked reason, plan `NONE`, or `LATE_RING` | `NOT_TRACKED` |
| `USER_AWAKE` | `TRACKED` if `tracked`, else `NOT_TRACKED` |
| `SKIPPED`, `MISSED`, `CANCELLED`, `RESCHEDULED` | no morning screen (null) |

A file without `o` is read as `INCOMPLETE`.

### 2.5 Rating `r`

`{"t":"r","rating":"HARD"|"NORMAL"|"EASY","at":<ms>}` **[owner]**. Appended when the owner rates the morning; a later
line replaces an earlier one. Rating is optional.

## 3. Example (abridged)

```
{"t":"h","schemaVersion":1,"kind":"cotorra-night-log","logId":"9b2e...","alarmId":"3f0c...","occurrenceDate":"2026-12-14","method":"BOTH","effectiveMethod":"BOTH","windowMinutes":30,"sensitivity":"NORMAL","plan":"FULL","deadline":{"ms":1797228000000,"local":"2026-12-14T07:00","zone":"Europe/Madrid","offset":"+01:00"},"windowStartMs":1797226200000,"trackingStartMs":1797223500000,"t0Ms":1797223500000,"t0ElapsedNs":51234000000000,"epochSeconds":10,"binMs":200,"app":{"versionName":"0.1.0","versionCode":1},"algoVersion":1,"paramsHash":"c1d2...","params":{...},"device":{"model":"...","sdkInt":36},"sensors":{...},"priorNights":["71aa...","0c3f...","5e90..."]}
{"t":"ev","at":1797223500000,"k":null,"type":"TRACKING_START","plan":"FULL","actualStartMs":1797223500412}
{"t":"e","k":0,"n":500,"c":50,"m":0.0312,"z":null,"mv":null,"h":57.0,"ha":null,"H":null,"st":0,"ob":0,"mk":0,"lt":0,"lth":0,"lts":0,"lto":0,"m5":null,"v5":null,"s":"C","f":["CALIB"]}
{"t":"ev","at":1797226200000,"k":270,"type":"CALIBRATED","flag":"CALIB_COMBINED","own":{"c":-3.20,"s":0.42,"hrMed":56.5,"hrLow":54.0,"nMov":268,"nHr":262,"nCal":500,"movValid":true,"hrValid":true},"used":{"c":-3.18,"s":0.40,"T":0.1030,"hrMed":56.8,"hrLow":54.2},"priorCount":{"mov":3,"hr":3}}
{"t":"e","k":301,"n":499,"c":50,"m":0.4120,"z":5.79,"mv":1,"h":61.0,"ha":null,"H":59.5,"st":0,"ob":0,"mk":0,"lt":0,"lth":0,"lts":0,"lto":0,"m5":3,"v5":30,"s":"W","f":["L_MV"],"a":"RING:LIGHT_MOVEMENT"}
{"t":"ev","at":1797226538700,"k":301,"type":"RING_START","reason":"LIGHT_MOVEMENT","decisionEpochEnd":1797226520000}
{"t":"o","result":"SMART","ringReason":"LIGHT_MOVEMENT","tracked":true,"untrackedReason":null,"decisionEpochEnd":1797226520000,"triggerAtMs":1797226538700,"minutesBeforeDeadline":24.4,"firstRingAtMs":1797226538700,"dismissedAtMs":1797226561000,"snoozes":0,"morningLine":"TRACKED"}
{"t":"r","rating":"EASY","at":1797226600000}
```

## 4. Size per night (estimate **[hypothesis]**, to be measured in stage 4)

- Epoch row ~130-150 bytes (with the per-stream late counters). Tracked span = 45 min + window: 30-min window ->
  450 rows (~63 KB); 45-min window -> 540 rows (~76 KB); 15-min window -> 360 rows (~50 KB).
- Header ~1.5-2 KB (parameters included); events ~20-40 lines x ~150 bytes (~5 KB; a 15-min gentle phase adds 15
  `PULSE` lines).
- Total **about 55-85 KB per night** uncompressed, roughly 10-17 KB gzipped (JSON with repeated keys compresses well).
  `EXACT` nights: ~2 KB. One year of nightly logs: ~30 MB uncompressed.
- Retention on the watch: 90 days **[start value]** (~7 MB), the newest 14 qualifying nights are always kept for
  calibration. The phone (stage 5) keeps logs until the owner deletes them.

## 5. Reading rules

- Lines that are not valid JSON are skipped and counted; the typical case is a truncated last line after a crash.
- Unknown keys and unknown line types are ignored (`Schema.json`). A header with `schemaVersion` greater than the
  reader supports: the file is skipped and reported, never half-read.
- A log is a qualifying prior night (ADR 0006 4.2) if its `CALIBRATED` event has `own.movValid` (and `hrValid` for HR).
  The watch may cache these values in `nightlogs/index.json`; the cache is rebuildable from the logs and never the
  source of truth.
- Offline replay: `algo-cli replay <log>` recomputes the detector from the epoch rows with the header's parameters
  and must reproduce the logged flags and actions (test with synthetic logs). This holds because the live detector
  consumes the quantised features (2.2) and `CALIBRATED.used` is stored at full precision.
- Sensor timestamps map to epochs with the latest `ANCHOR` event if any, else the header's `t0ElapsedNs`.

## 6. Privacy

- Night logs are the owner's health data (CLAUDE.md, hard rule 6). They stay on the watch, on the owner's phone (Data
  Layer transfer, stage 5; the apps have no INTERNET permission) and, for analysis, in the git-ignored `.data/` of the
  owner's checkout (copied with `adb.exe ... run-as`, only with the owner's permission, hard rule 5).
- Never in git, CI, CI artifacts, build logs, issues or release texts. Only aggregates without raw values may be
  written into the repository (stage 6 reports). Tests and screenshots use synthetic logs only.
- Excluded from Android Auto Backup / device transfer (data-extraction rules; the exact mechanism on Wear OS is a
  stage-4 check **[hypothesis]**).
- The owner can delete all night logs from the watch settings; deletion removes the files and the index.
- The log contains no location, no contacts, no identifiers beyond random UUIDs and the device model.
