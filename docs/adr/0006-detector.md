# ADR 0006: Sleep-depth detector for the smart wake-up methods

Date: 2026-12-13. Status: accepted as the **start version**. Every number is a start value or a hypothesis until the
pre-registered Walch run (`docs/prereg/walch-protocol.md`) and later the owner's real nights (stage 6). Implemented in
`:core-algo` (`io.github.alien2003.cotorra.algo.detector`), pure JVM, used unchanged by the watch, `:algo-cli` and the
Walch run.

Tags: **[owner]** product fact decided by the owner; **[decision]** decided here with the reason; **[start value]** a
number that the Walch run or stage 6 may change; **[tuned]** a start value that the Walch run selects from the
pre-registered grid; **[verified source]**; **[hypothesis]**.

Not a medical device. The detector does not stage sleep; it decides "light enough to ring now" and "deep, start
gentle pulses earlier" for one alarm window. **[owner]**

## 1. Model and principles

- Modelled on Sleep as Android's actigraphy smart wake-up (movement counts from the wrist accelerometer inside a wake
  window) **[owner]**. Sleep as Android's exact internals are not public; nothing here is copied from it
  **[hypothesis: that its approach is movement-count based, per its user documentation]**.
- Personal thresholds, not constants: the movement and heart-rate references come from the person's own 45 min before
  the window and from recent nights (median and MAD x 1.4826, the NightBaseline "personal range",
  `../NightBaseline/ALGORITHM.md` section 5) **[owner]** **[verified ../NightBaseline core-algo `Stats.robustSd`,
  `Evaluator.baseline`]**.
- Fail-safe: every uncertainty (no data, no calibration, steps, off-wrist) ends without a smart decision, and the
  ring comes at the deadline, which the scheduler guarantees independently of the detector (ADR 0005, section 5).
  Steps and off-wrist make the alarm plain **[owner]**; for the other reasons the sensorless part of GENTLE / BOTH (the
  pulses) is kept (section 10) **[decision]**. The detector can only make the ring earlier, never later or absent.
  **[owner]**
- Incremental and deterministic: the detector is a pure fold over 10-s epochs; the same inputs give the same decisions
  on the watch, in `algo-cli` and in tests.

## 2. Input streams

All timestamps are monotonic nanoseconds in the `elapsedRealtimeNanos()` base (`SensorEvent.timestamp`, platform-facts
section 3 **[verified https://developer.android.com/reference/android/hardware/SensorEvent]**). The session header maps
them to wall-clock instants once (night-log header). Inside the detector, time = milliseconds since the epoch-grid
origin `t0` (3.1).

| Stream | Source on the watch | Content and units | Filter |
|---|---|---|---|
| Accelerometer | `TYPE_ACCELEROMETER` (gravity included; wake-up variant preferred), requested at 25-50 Hz, batched with the latency of section 12 "Sensor delivery" (at most 60 s) | `(t, ax, ay, az)` in **m/s^2** | Non-finite values dropped; samples with `|a| > 80 m/s^2` dropped (above any wrist sensor range; glitch) **[start value]** |
| Heart rate | `TYPE_HEART_RATE` (reporting mode **on-change**: no event while bpm is unchanged **[verified https://source.android.com/docs/core/interaction/sensors/sensor-types, fetched 2026-12-13]**) or the source chosen by the spike | `(t, bpm)`, plus accuracy changes | Dropped: accuracy `UNRELIABLE` or `NO_CONTACT` (platform-facts section 3 **[verified]**), bpm outside 30..200 **[start value]**. Accuracy changes end the hold of 3.3. |
| Step detector | `TYPE_STEP_DETECTOR` | one event per step `(t)` | none |
| Off-body | `TYPE_LOW_LATENCY_OFFBODY_DETECT` (optional sensor) | `(t, onBody)` with 1.0 = on, 0.0 = off **[verified platform-facts section 3]** | Missing sensor: flag `OFFBODY_UNAVAILABLE` in the log and the HR-contact substitute of section 10. Whether the X3 has it: spike, platform-facts open question 18 **[hypothesis]** |
| Own vibrations | from the gentle-pulse player | `(tStart, tEnd)` of each pulse | used for masking (3.5) |

Walch input (offline only): acceleration in g is converted to m/s^2 by x 9.80665 in the converter
(`docs/prereg/walch-protocol.md`); heart rate is used as given (bpm); there is no step-detector or off-body stream.

## 3. Epoch features (10 s)

### 3.1 Epoch grid
Epoch `k` covers `[t0 + 10 s * k, t0 + 10 s * (k + 1))`. The grid is aligned to the **window start**: `t0 = windowStart
- 10 s * ceil((windowStart - trackingActualStart) / 10 s)`, so the window start and the deadline (window lengths are
whole minutes) are epoch boundaries. With a full 45-min calibration, `t0 = trackingStart` and the calibration is
epochs 0..269. Each epoch is split into 50 **bins** of 200 ms: bin `b` covers `[t0 + 200 ms * b, t0 + 200 ms * (b + 1))`,
epoch `k` owns bins `50k .. 50k + 49`.

### 3.2 Movement feature `M_k` (m/s^2) **[owner]** + **[decision]**
"Max of the magnitude of acceleration change over each 10 s", defined so that it does not depend on the sample rate:

1. Bin mean: `a_b` = component-wise mean vector of all accelerometer samples with timestamp in bin `b`. A bin is
   **valid** if it has at least one sample and is not masked (3.5).
2. Change: `d_b = || a_b - a_(b-1) ||` (Euclidean norm of the vector difference, m/s^2), defined only when bins `b` and
   `b - 1` are both valid (`b - 1` may belong to the previous epoch: the extractor keeps the last bin mean).
   Vector difference, not difference of magnitudes: a wrist rotation changes the direction of gravity in the sensor
   frame without changing `|a|`, and is exactly the posture change to detect.
3. `M_k = max(d_b)` over the defined `d_b` of epoch `k`; `C_k` = number of defined `d_b` (0..50).
4. Epoch `k` is **movement-valid** if `C_k >= 25` (half the epoch) **[start value]**; otherwise `M_k = null`.

Sample-rate independence: the change is always taken over a fixed 200-ms step of bin means, so 10 Hz (Walch subjects
5383425 and 8258170 **[verified ../PulseStages tools/train/DATASETS.md, observed in the files]**), 25 Hz and 50 Hz
measure the same time scale. Residual dependence: the noise of a bin mean falls with `sqrt(samples per bin)` (2 at
10 Hz, 10 at 50 Hz), so the noise floor of `M_k` differs between devices **[hypothesis, quantified by the synthetic
check in the protocol]**; the personal calibration (4) absorbs it on one device, as long as the rate stays the same.

Rate change **[decision]** + **[start value]**: events may arrive faster or slower than requested **[verified
https://developer.android.com/reference/android/hardware/SensorManager, "Events may be received faster or slower than
the specified rate"]**, e.g. when another client registers the accelerometer faster during the night
**[hypothesis]**. The calibration records the median samples per epoch `nCal` (4.1). Inside the window, an epoch
with `n_k > 1.5 * nCal` or `n_k < nCal / 1.5` gets flag `RATE_CHANGE` and is not movement-valid (`M_k = null`), so a
shifted noise floor cannot create or hide movement epochs. A lasting change therefore ends in `DATA_LOSS` (10), a
plain deadline ring.

Why 200 ms **[decision]**: fine enough for limb and body movements (well below 2.5 Hz), coarse enough that every
rate >= 10 Hz fills every bin. Not tuned.

### 3.3 Heart rate per epoch
- The HR stream is read as **sample-and-hold** **[decision]**, because the platform heart-rate sensor is on-change
  (section 2) and sends nothing while the value is stable, typically in quiet sleep. The last valid value holds until
  an accuracy change to `UNRELIABLE` / `NO_CONTACT`, an off-body "off" event, or until it is older than the maximum
  hold `hrHoldSeconds`. `hrHoldSeconds` is a per-source parameter in `DetectorParams` and the night-log header:
  300 s for `SensorManager` on-change HR **[start value]**; 30 s for interval-sampled sources (Walch, about every 5 s;
  Health Services) **[start value]**.
- `h_k` = mean of the valid samples in epoch `k`; if none, the held value (if any) is used and its age at the epoch
  end is logged (`ha`, seconds); else `null`. Causal only (no interpolation across the future), identical on the watch
  and in the Walch run (with that source's hold).
- Smoothed `H_k` = median of the non-null `h` of epochs `k-5 .. k` (60 s), if at least 3 are non-null; else `null`
  **[start value]**. Reason: single PPG epochs spike with motion artefacts.

### 3.4 Steps and off-body
- `s_k` = number of step events in epoch `k`; `S_k` = sum of `s` over epochs `k-5 .. k` (steps in the last minute).
- `ob_k` = 1 if the off-body state was "off" at any time inside epoch `k` (state from the latest event at or before
  each instant; initial state "on" until the first event).

### 3.5 Vibration mask **[decision]**
The watch's own gentle pulses move the accelerometer. `pulseStart` and `pulseEnd` are taken as
`SystemClock.elapsedRealtimeNanos()` right after `vibrate()` returns, plus the pattern length (the same time base as
sensor timestamps); the motor start lag is covered by a margin. Every bin overlapping `[pulseStart - 200 ms,
pulseEnd + 1000 ms]` is masked (invalid). A ring ends the detector anyway. Masked bins count in `C_k` as undefined.
Bound: the longest pattern (level 3, 200+250+200+250+200 = 1100 ms) gives a masked span of 2.3 s, at most 13 bins and
14 undefined changes, so an otherwise full epoch keeps `C_k >= 36 >= 25` and stays valid (pulses are 60 s apart, at
most one per epoch). The bound is derived from the longest pattern in `DetectorParams` and unit-tested.

### 3.6 Epoch finalisation and lateness
Sensor batches arrive late (FIFO latency up to `maxReportLatency`, platform-facts section 3), and the four streams
come through different FIFOs, so HR, step and off-body events can arrive after the accelerometer batch of the same
time **[hypothesis; order on the X3 measured by the spike]**. All sensors are registered with the same
`maxReportLatency`. Epoch `k` is finalised when **every** registered stream has a watermark at or past
`end of epoch k` (accelerometer: a sample with timestamp `>= end + 200 ms`; HR, step, off-body: an event past the end
or `SensorEventListener2.onFlushCompleted` after a `SensorManager.flush(listener)` issued once per accelerometer
batch arrival), or when `SystemClock.elapsedRealtime()` passes `end of epoch k + 90 s` **[start value]**, whichever
comes first. `flush` "Flushes the FIFO of all the sensors registered for this listener" and is answered by
`onFlushCompleted` **[verified https://developer.android.com/reference/android/hardware/SensorManager, fetched
2026-12-13]**. The 90-s timeout is evaluated on the elapsed clock (which runs during suspend) at every batch arrival
and on the watchdog alarm (10); an in-process delay on the uptime clock stops during suspend and is not used. Events for an
already finalised epoch are dropped and counted per stream (`lt` accelerometer, `lth` HR, `lts` steps, `lto`
off-body in the epoch row). Consequence: a smart decision happens up to ~90 s after the end of the epoch it is based
on **[hypothesis; the spike measures the real delivery latency]**. The decision is logged with both the epoch end
(`decisionEpochEnd`) and the wall time of the action. Actions after the deadline are dropped (section 9).

Quantisation **[decision]**: the `FeatureExtractor` emits `EpochFeatures` rounded to the serialised precision (`M_k`
to 1e-4 m/s^2, `h_k` to 0.1 bpm, as in the night log), and the `Detector` consumes only these. So the live detector,
a detector restored from the log, and `algo-cli replay` see identical inputs.

## 4. Calibration (personal reference) **[owner]** + **[decision]**

Computed **once**, at the end of the last epoch before the window start (frozen for the rest of the window;
deterministic).

### 4.1 Tonight's segment
Calibration epochs = epochs before the window start, excluding epochs with `ob_k = 1`, epochs with `s_k > 0` and the
3 epochs after any epoch with steps **[start value]**.

- Movement: `x_k = ln(M_k + eps)`, `eps = 0.01 m/s^2` **[start value]**, over the movement-valid calibration epochs.
  Log scale because `M_k` is heavy-tailed (rare large posture changes on a near-constant noise floor) and the MAD of the
  raw values would be dominated by the floor **[hypothesis; checked in the Walch report as the distribution of x]**.
  `cOwn = median(x)`, `sOwn = 1.4826 * MAD(x)`. Valid if at least 60 epochs (10 min) **[start value]**.
  `nCal` = median accelerometer samples per epoch over these epochs (3.2, rate change).
- Heart rate: over the non-null `H_k` of the calibration epochs: `hrMedOwn = median`, `hrLowOwn = P10` (numpy-linear
  percentile, existing `Stats.percentile`). Valid if at least 60 epochs and `35 <= hrMedOwn <= 110` bpm
  **[start value]**.

### 4.2 Recent nights
Each finished tracked night stores its own segment values (`cOwn, sOwn, hrMedOwn, hrLowOwn`, counts) in the
`CALIBRATED` event of its night log (`docs/night-log-format.md`). Prior nights = up to `N = 14` **[start value]**
most recent nights within 30 days **[start value]** whose own movement values were valid; for HR, those whose own HR
values were valid. Nights of a different accelerometer (sensor name/vendor in the header differ) or whose `nCal`
differs from tonight's by more than 25 % **[start value]** are not used (the effective rate, not the requested one).

### 4.3 Combination
With `np` prior nights for the quantity and `med()` the median over the prior nights' values:

| Own segment | `np >= 3` | Reference used | Flag |
|---|---|---|---|
| valid | yes | `c = 0.5 * cOwn + 0.5 * med(cPrior)`, `s = 0.5 * sOwn + 0.5 * med(sPrior)`; HR likewise | `CALIB_COMBINED` |
| valid | no | own values only | `CALIB_OWN` |
| invalid | yes | prior medians only | `CALIB_PRIORS_ONLY` |
| invalid | no | none: **untracked** (movement) / HR rules off (HR) | `NO_CALIBRATION` / `HR_NO_CALIBRATION` |

Weight 0.5 **[start value]**: tonight's segment is the most relevant (same sensor position, same night) but short and
possibly unrepresentative; the prior median stabilises it. Guard: when `np >= 3` and `cOwn > med(cPrior) + 2 *
med(sPrior)` (the person was restless or awake during the segment), the prior values replace the own values (flag
`CALIB_OWN_ACTIVE`) **[start value]**.

Floors and ceilings of the movement reference: `s = clamp(s, 0.30, 1.50)` (ln units) **[start value]**, so a very
still segment (MAD near 0) does not make every noise fluctuation a movement and a chaotic segment does not disable
detection. The absolute movement threshold (5) is clamped to `[0.10, 3.0] m/s^2` **[start value; hypothesis: sensor
noise of `M_k` is below 0.10 and a posture change is above 0.3; checked by the synthetic and Walch distributions]**.

## 5. Movement threshold and sensitivity **[owner]**

`z_k = (x_k - c) / s`. Epoch `k` is a **movement epoch** if movement-valid and `M_k >= T`, where
`T = clamp(exp(c + kMove * s) - eps, 0.10, 3.0)` m/s^2 (equivalent to `z_k >= kMove` inside the clamp).
Pre-window epochs get their movement flag at calibration time with the same `T`, so the 5-min counts at the start of
the window are complete.

One user setting, three levels, changes the parameters internally:

| Parameter | LOW (fewer early rings) | NORMAL | HIGH (more early rings) | Status |
|---|---|---|---|---|
| `kMove` | 3.0 | 2.5 | 2.0 | **[tuned]** NORMAL |
| `nLight` (movement epochs in 5 min) | 4 | 3 | 2 | **[tuned]** NORMAL; owner's start value 3 |
| `hrFactor` | 1.20 | 1.15 | 1.10 | **[tuned]** NORMAL; owner's start value 1.15 |

After the Walch run, NORMAL = the selected grid point and LOW / HIGH = one grid step stricter / looser in each of the
three parameters, clamped to the grid (rule fixed in the protocol, section 9). If after clamping LOW (or HIGH) equals
NORMAL in all three parameters, its `kMove` and `nLight` are moved one step past the grid end (`kMove` +/- 0.5,
`nLight` +/- 1, at least 1), so the owner's three levels always differ; such values are reported as not evaluated
in-grid. A unit test checks that the three `DetectorParams` are pairwise different. The deep rule and gentle schedule
do not depend on sensitivity.

## 6. Light-sleep rule **[owner]**

Evaluated at the end of every epoch `k` inside the window (`epoch end > windowStart`, i.e. from the first window
epoch), with the 5-min lookback crossing into the calibration epochs:

- `V5` = movement-valid epochs among `k-29 .. k`; `m5` = movement epochs among them.
- `L_MV`: `V5 >= 20` **[start value]** and `m5 >= nLight`.
- `L_HR`: HR rules enabled, `H_k != null` and `H_k > hrFactor * hrMed`.
- **LIGHT** = `L_MV or L_HR`. Reason: `LIGHT_MOVEMENT`, `LIGHT_HEART_RATE` or `LIGHT_BOTH`.

`hrMed` = combined HR median of 4.3. `hrFactor = off` (in the grid) disables `L_HR`.

## 7. Deep-sleep rule **[owner]**

Used only to decide the gentle-pulse start (8). At the end of epoch `k`:

- `D_MV`: at least 40 movement-valid epochs among `k-59 .. k` (10 min), at most 1 movement epoch among `k-29 .. k`
  and at most 1 among `k-59 .. k-30` ("<= 1 movement per 5 min over 10 min").
- `D_HR`: `H_k <= 1.05 * hrLow` ("heart rate near the minimum") **[start value]**, `hrLow` = combined P10 of 4.3. If HR
  is unavailable or not calibrated, `D_HR = true` and the decision carries `DEEP_NO_HR`.
- **DEEP** = `D_MV and D_HR`.

Not tuned on Walch; its agreement with PSG N3 is reported as a secondary result.

## 8. Gentle pulses (GENTLE and BOTH) **[owner]** + **[start value]**

- Gentle length `G` by window: 15 -> 5 min, 30 -> 10 min, 45 -> 15 min (one third of the window).
- Deep extension `E = 5 min`: the deep check uses the epoch ending at `deadline - G - E - 90 s` (the 90-s
  finalisation bound of 3.6), so the decision exists by `deadline - G - E` even at the worst delivery latency and is
  the same in replay and in the Walch run. If **DEEP**, gentle starts at `gentleStart = deadline - G - E`, else at
  `deadline - G`. Reason: a person in deep sleep needs more time to be brought up gently. `gentleStart >= windowStart`
  always holds (`G + E <= W`). If the decision is nevertheless late (process restarted), pulses due before it are
  skipped and `i` keeps counting from `gentleStart`; `GENTLE_PLAN` logs `checkEpoch`, the decision wall time and the
  skipped pulses.
- Pulses at `gentleStart + i * 60 s`, `i = 0, 1, ...` while `< deadline`. Intensity by pulse index: `i = 0..2` level 1,
  `3..5` level 2, `>= 6` level 3.

| Level | Pattern (on/off ms) | Amplitude (1..255) with amplitude control |
|---|---|---|
| 1 | 150 | 70 |
| 2 | 150, 250, 150 | 130 |
| 3 | 200, 250, 200, 250, 200 | 190 |
| normal ring (stage 3) | 800 on / 400 off repeating | 255 |

  Without amplitude control the same timings play at the default amplitude (levels differ by count and length only;
  platform-facts section 4 **[verified AOSP VibratorController]**). All with `USAGE_ALARM`. Whether level 1 is
  noticeable but not waking, and levels distinguishable on the X3, is spike question 3 **[hypothesis]**.
- Pulse delivery **[decision]**: an in-process delay does not run during suspend, and allow-while-idle alarms are not
  dispatched "more than about every minute", in low-power idle modes possibly only every "15 minutes" **[verified
  https://developer.android.com/reference/android/app/AlarmManager, fetched 2026-12-13]**; `setAlarmClock` per pulse
  would show as the next alarm. So pulses are not one alarm each: from the deep-check instant (`deadline - G - E`)
  until `RINGING`, the FGS holds the partial wake lock of section 12 (at most `G + E` = 20 min) and drives the pulses
  from an `elapsedRealtime` scheduler. For a sensorless gentle phase (section 10, plan `NONE`) the scheduler
  registers one `setExactAndAllowWhileIdle` alarm at `gentleStart`, whose receiver starts that FGS (exact-alarm
  FGS-start exemption, platform-facts section 1 **[verified]**). Effect on the X3: spike **[hypothesis]**.
- During the gentle phase (BOTH only, where the response can ring) all sensors are re-registered with
  `maxReportLatency` 5 s **[start value]** under the wake lock, so a response epoch is finalised a few seconds after
  its end instead of up to 60 s later.
- What stops the pulses:
  1. **"I'm awake"** on the gentle notification -> occurrence handled, deadline ring cancelled (ADR 0005, section 5),
     outcome `USER_AWAKE`.
  2. `BOTH` only: **response** = a movement epoch (unmasked, threshold of 5) whose start lies in
     `[pulseEnd + 1 s, next pulse)`, or **LIGHT** (6) -> the normal ring starts now, reason `GENTLE_RESPONSE` (or the
     LIGHT reason). BOTH is "wait for light sleep" **[owner]**, so ringing when sleep becomes light stays its rule.
     `GENTLE`: a response is logged (flag `RESPONSE`) but neither stops the pulses nor starts the ring; the normal
     ring comes at the deadline, reading the owner's "soft vibrations ..., then the normal alarm" literally
     **[decision]**; an early ring for GENTLE is an open owner question (STATUS.md, Owner actions).
  3. The deadline -> the normal ring (the scheduler's deadline alarm), reason `DEADLINE`.
  4. Untracked (10): `STEPS` / `OFF_BODY` -> pulses stop, plain ring at the deadline; any other reason -> pulses go on
     (no deep extension, no response ring), ring at the deadline.

## 9. State machine per method

States: `IDLE`, `CALIBRATING`, `WATCHING`, `WAITING`, `GENTLE`, `RINGING`, `UNTRACKED`, `DONE`. Every transition is
a night-log event with its reason; every epoch row carries the state and the decision flags.

| Method | Sequence |
|---|---|
| `EXACT` | No sensors, no detector. `IDLE -> RINGING` at the deadline. A minimal night log (header, outcome, rating) is still written so that ratings of plain nights can be compared. **[decision]** |
| `LIGHT_SLEEP` | `IDLE -> CALIBRATING` (tracking start) `-> WATCHING` (window start, calibration OK) `-> RINGING` on LIGHT or at the deadline. |
| `GENTLE` | `IDLE -> CALIBRATING -> WAITING` (window start; LIGHT is computed and logged but never rings) `-> GENTLE` (gentle start; responses logged only) `-> RINGING` at the deadline. |
| `BOTH` | `IDLE -> CALIBRATING -> WATCHING` (LIGHT rings) `-> GENTLE` (gentle start; LIGHT or a response rings) `-> RINGING`. |
| any tracked | `CALIBRATING / WATCHING / WAITING / GENTLE -> UNTRACKED` (10) `-> RINGING` at the deadline; `RINGING -> DONE` on dismiss; `-> DONE` on skip, disable, delete, "I'm awake". An edit never ends the occurrence: a method or window edit stops this detector (`TRACKING_STOP` reason `EDIT`) and the occurrence is re-planned (ADR 0005, section 5); a sound edit changes nothing here. |

Window start with an invalid movement calibration -> `UNTRACKED (NO_CALIBRATION)`. The scheduler's deadline ring
moves `CALIBRATING / WATCHING / WAITING / GENTLE / UNTRACKED` to `RINGING (DEADLINE)`; when the occurrence is already
`RINGING` (a smart ring), the deadline alarm is a no-op: no restart, no reset of the ring timeout or of
`autoSnoozes` (ADR 0005, section 5). A ring started by the detector is logged with `decisionEpochEnd` and the action
time.

Late decisions **[decision]**: every detector action (`RING`, `START_GENTLE`, `PULSE`) is discarded unless its wall
time is `< deadline` and the occurrence phase is `TRACKING`; a discarded action is logged as event
`LATE_DECISION_DROPPED`. A decision on one of the last window epochs that arrives after the deadline ring started (or
after it was dismissed) therefore never starts a second ring. All ring entry points share the single check of ADR
0005 section 5 (not handled, not already ringing, under one lock).

## 10. Awake / untracked fallback **[owner]**

Checked at the end of every epoch from the window start on (during calibration these epochs are only excluded, 4.1):

| Condition | Reason |
|---|---|
| `S_k >= 5` (>= 5 steps in the last minute) | `STEPS` |
| `ob_k = 1` in 3 consecutive epochs (off wrist >= 30 s **[start value]**, so adjusting the strap does not count) | `OFF_BODY` |
| `OFFBODY_UNAVAILABLE` and HR accuracy `NO_CONTACT` continuously for >= 3 min **[start value]** inside the window (a watch taken off and left still on a table otherwise looks like deep sleep) **[hypothesis: that the X3 PPG reports `NO_CONTACT` off-wrist; spike]** | `OFF_BODY` |
| No movement-valid epoch in the last 60 epochs (10 min) **[start value]** | `DATA_LOSS` |
| Movement calibration invalid at window start | `NO_CALIBRATION` |
| No accelerometer, or sensor registration failed | `SENSOR_UNAVAILABLE` |
| Occurrence planned with `NONE` (ADR 0005, 6.2) | `TOO_LATE_TO_TRACK` |

`UNTRACKED`: sensors are unregistered (battery), no smart decision is made any more, the ring comes at the deadline,
and the morning line says "Sleep was not tracked". What remains of the method:
- `STEPS`, `OFF_BODY`: the alarm becomes **plain** (no pulses) **[owner]**.
- Any other reason (`NO_CALIBRATION`, `DATA_LOSS`, `SENSOR_UNAVAILABLE`, `TOO_LATE_TO_TRACK`, missing body-sensor
  permission, before the first unlock): `GENTLE` still pulses from `deadline - G` (no deep extension, no response);
  `BOTH` drops its light-sleep watching and keeps its gentle phase the same way; `LIGHT_SLEEP` rings plain at the
  deadline **[decision]**: the pulses need no sensors, and the owner's plain fallback names only steps and off-wrist.
  For plan `NONE` this applies when `L >= G` (ADR 0005, 6.2). These pulses do not depend on the tracking service:
  the scheduler's exact alarm at `deadline - G` (section 8, pulse delivery) starts the pulse player if it is not
  already running.

Heart rate missing alone is not untracked: HR rules are off (`HR_UNAVAILABLE`) and movement rules continue.

Restart after process death or reboot **[decision]**:
- Watchdog: while an occurrence is `TRACKING`, the scheduler keeps a `setExactAndAllowWhileIdle` alarm about every
  5 min **[start value]** whose receiver starts the tracking FGS if it is not running and evaluates the elapsed-time
  checks (3.6 timeout, `DATA_LOSS`). Starting an FGS from an exact alarm is a documented exemption (platform-facts
  section 1 **[verified]**); in deep idle the alarm may come only every ~15 min (section 8 **[verified]**), which
  only delays recovery, never the deadline ring. `START_STICKY` is not relied on (its behaviour for a
  background-recreated health FGS on ColorOS is a **[hypothesis]**). `BOOT_COMPLETED` / `LOCKED_BOOT_COMPLETED` use
  the same path.
- Time base: every service start compares the boot identity (`Settings.Global.BOOT_COUNT`, else `bootInstant =
  currentTimeMillis - elapsedRealtime` with 2 s tolerance) with the one stored for the log. If it changed (reboot,
  `elapsedRealtimeNanos` restarted from 0), it computes `t0ElapsedNs = (t0Ms - bootInstantNow) * 1e6` and appends an
  `ANCHOR` event `{bootCount, t0ElapsedNs}`; readers map sensor timestamps with the latest anchor.
- State: the epoch rows already in the night log are replayed through the detector (the fold is deterministic over
  the quantised features, 3.6); the calibration is **loaded** from the logged `CALIBRATED.used` values (full double
  precision), not recomputed; the gap counts as invalid epochs; event `SERVICE_RESTART`. If the replay ends in an
  action `RING` without a `RING_START` event and the deadline has not passed, the restarted service starts the ring at
  once; otherwise the late-decision rule of section 9 applies.

## 11. Outputs

Per epoch, `EpochDecision(state, flags, action)`:
- flags: `L_MV`, `L_HR`, `DEEP`, `DEEP_NO_HR`, `STEPS`, `OFF_BODY`, `DATA_GAP`, `MASKED`, `RATE_CHANGE`, `RESPONSE`
  (GENTLE, logged only), `CALIB` (epoch used in calibration);
- action: `NONE`, `START_GENTLE`, `PULSE(level)`, `RING(reason)`, `UNTRACKED(reason)`.

Ring reasons: `LIGHT_MOVEMENT`, `LIGHT_HEART_RATE`, `LIGHT_BOTH`, `GENTLE_RESPONSE` (BOTH only), `DEADLINE`, plus scheduler reasons
`LATE_RING`, `SNOOZE_END`. Untracked reasons: table of 10. The night-log formats of all of them are in
`docs/night-log-format.md`.

## 12. Running on the watch

- `FeatureExtractor` (per sample, O(1)): current bin sums, last bin mean, current epoch max / count, HR sum, step
  count, off-body state. Emits one `EpochFeatures` per finalised epoch.
- `Detector` (per epoch, O(1)): ring buffers of 60 movement flags and validity bits, 6 `h` values, 6 step counts, 3
  off-body bits; calibration arrays of at most 270 `x` and 270 `H` values (bounded by the 45-min segment; median and
  MAD computed once at the window start, O(n log n) on 270 values).
- Overlapping alarms (ADR 0005, 6.4): one `FeatureExtractor`, one `Detector` per occurrence, all fed the same epochs.
- Every epoch row is appended to the night log and flushed before the decision is acted on.
- No raw samples are stored or kept beyond the current 200-ms bin. **[owner]**
- `CALIBRATED.used {c, s, T, hrMed, hrLow}` are stored at full double precision (restart loads them, 10).

### Sensor delivery **[decision]**
The default accelerometer is non-wake-up; while the AP is suspended its FIFO is a circular buffer and
`maxReportLatency` has no effect, so samples are overwritten silently **[verified platform-facts section 3:
https://source.android.com/docs/core/interaction/sensors/batching and sensor-types]**.
1. Prefer `getDefaultSensor(TYPE_ACCELEROMETER, true)` and check `isWakeUpSensor()`; it may be null (optional sensor,
   platform-facts section 3 **[verified]**).
2. If there is no wake-up accelerometer, hold one tagged partial wake lock (`cotorra:SensorDrain`, platform-facts
   section 3) inside the health FGS from tracking start to `RINGING` / `UNTRACKED` / `DONE`, at most about 90 min
   (45 min + 45-min window), released in `finally`. Battery cost: spike question 5, run with and without it.
3. Latency `L = min(60 s, 0.5 * effectiveFifo / rateHz)`, `effectiveFifo = fifoReserved` if > 0, else
   `fifoMax / 2`; `L` is logged in the header (`sensors.accel.latencyMs`). All four sensors use the same `L` (3.6).
4. The 90-s finalisation and the `DATA_LOSS` check run on `SystemClock.elapsedRealtime` at every batch arrival and on
   the watchdog alarm (10), never on an uptime-based delay.
5. If nothing runs at all (process dead, no batches), the scheduler's deadline ring still rings (ADR 0005, section 5).
The gentle phase additionally holds the wake lock and lowers the latency to 5 s (section 8).

## 13. Parameters: tuned on Walch vs fixed

`DetectorParams` (data class with defaults, `validate()`, included in the night-log header and its hash
`paramsHash` = SHA-256 of the canonical JSON; `ALGO_VERSION = 1` bumped on any logic change):

| Group | Parameters | Walch run |
|---|---|---|
| Tuned (NORMAL) | `kMove`, `nLight`, `hrFactor` | selected from the pre-registered grid; LOW / HIGH derived |
| Fixed, reported | epoch 10 s, bin 200 ms, `C_k >= 25`, `eps`, spread clamp `[0.30, 1.50]`, threshold clamp `[0.10, 3.0] m/s^2`, HR smoothing 60 s, HR hold 30 s for Walch (`hrHoldSeconds`, 3.3), `V5 >= 20`, calibration minimum 60 epochs, deep rule (`<= 1` per 5 min, `1.05 * hrLow`, 40 valid), `G`, `E` | used as written; distributions and deep-rule agreement reported |
| Fixed, not testable on Walch | prior-night combination (one night per subject), steps gate, off-body gate and its HR substitute, vibration mask, pulse levels, lateness 90 s, data-loss 10 min, HR hold 300 s for on-change HR, rate-change factor 1.5, gentle-phase latency 5 s | stage 6 (owner's nights) and spike |

## 14. Synthetic nights

`SyntheticNightGenerator(seed)` in `:core-algo` main (used by tests, `algo-cli` and later the debug demo): a scripted
or random hypnogram drives movement-burst rates (orientation changes of 10-90 degrees over 0.5-3 s plus small
twitches), HR (baseline + stage offset + AR(1) noise, phi 0.8) and optional steps, off-body intervals, data gaps and
rate changes; accelerometer at a chosen rate (10-66 Hz) with Gaussian noise (0.02 m/s^2 **[hypothesis]**). As in
PulseStages, synthetic data serve only regression and sanity checks, never the choice of defaults.

Unit and property tests (in addition to the checks in the protocol): feature extraction on hand-made samples
(known `M_k`, bin boundaries, missing bins, masked bins, late samples), robust statistics against hand-computed
values, determinism and replay equality (a live fold and a fold over the parsed JSONL give identical decisions over
200 synthetic nights, including a restart in the middle that loads `CALIBRATED.used`), the state machine for each
method with injected epoch sequences, "the detector never rings after the deadline and never rings outside the
window" with injected delivery lateness 0-120 s (late actions dropped, ADR 0005 invariant 15), "untracked never rings
early", the deadline alarm during a smart ring is a no-op, GENTLE never rings before the deadline, a sensorless
gentle phase still pulses, the level-3 mask count (13 bins), a constant HR that emits no events stays valid through
the hold, a rate switch (25 -> 100 Hz) at the window start is flagged `RATE_CHANGE`, and for BOTH: with a simulated
gentle-phase latency of 5 s, a response epoch ending at least 10 s before pulse `i + 1` rings before pulse `i + 1`.

## 15. Alternatives
- Fixed absolute movement thresholds: rejected by the owner (personal thresholds).
- Magnitude-only change `| |a_b| - |a_(b-1)| |`: rejected, blind to wrist rotation.
- Activity counts (band-pass 0.25-3 Hz, Cole-Kripke style 30-60 s epochs): more literature, but needs filtering per
  sample rate and longer epochs; may be tried later as a candidate with its own pre-registration.
- A sleep-stage model (PulseStages): out of scope by CLAUDE.md ("Do not take: sleep-stage models").
