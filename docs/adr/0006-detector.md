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
- Fail-safe: every uncertainty (no data, no calibration, steps, off-wrist) ends in a plain ring at the deadline, which
  the scheduler guarantees independently of the detector (ADR 0005, section 5). The detector can only make the ring
  earlier, never later or absent. **[owner]**
- Incremental and deterministic: the detector is a pure fold over 10-s epochs; the same inputs give the same decisions
  on the watch, in `algo-cli` and in tests.

## 2. Input streams

All timestamps are monotonic nanoseconds in the `elapsedRealtimeNanos()` base (`SensorEvent.timestamp`, platform-facts
section 3 **[verified https://developer.android.com/reference/android/hardware/SensorEvent]**). The session header maps
them to wall-clock instants once (night-log header). Inside the detector, time = milliseconds since the epoch-grid
origin `t0` (3.1).

| Stream | Source on the watch | Content and units | Filter |
|---|---|---|---|
| Accelerometer | `TYPE_ACCELEROMETER` (gravity included), requested at 25-50 Hz, batched with `maxReportLatency` 60 s (x3-spike) | `(t, ax, ay, az)` in **m/s^2** | Non-finite values dropped; samples with `|a| > 80 m/s^2` dropped (above any wrist sensor range; glitch) **[start value]** |
| Heart rate | `TYPE_HEART_RATE` or the source chosen by the spike | `(t, bpm)` | Dropped: accuracy `UNRELIABLE` or `NO_CONTACT` (platform-facts section 3 **[verified]**), bpm outside 30..200 **[start value]** |
| Step detector | `TYPE_STEP_DETECTOR` | one event per step `(t)` | none |
| Off-body | `TYPE_LOW_LATENCY_OFFBODY_DETECT` (optional sensor) | `(t, onBody)` with 1.0 = on, 0.0 = off **[verified platform-facts section 3]** | Missing sensor = always on body (flag `OFFBODY_UNAVAILABLE` in the log) |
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
check in the protocol]**; the personal calibration (4) absorbs it on one device.

Why 200 ms **[decision]**: fine enough for limb and body movements (well below 2.5 Hz), coarse enough that every
rate >= 10 Hz fills every bin. Not tuned.

### 3.3 Heart rate per epoch
- `h_k` = mean of the valid samples in epoch `k`; if none, the last `h` from at most 3 epochs (30 s) back is carried;
  else `null`. Causal only (no interpolation across the future), identical on the watch and in the Walch run.
- Smoothed `H_k` = median of the non-null `h` of epochs `k-5 .. k` (60 s), if at least 3 are non-null; else `null`
  **[start value]**. Reason: single PPG epochs spike with motion artefacts.

### 3.4 Steps and off-body
- `s_k` = number of step events in epoch `k`; `S_k` = sum of `s` over epochs `k-5 .. k` (steps in the last minute).
- `ob_k` = 1 if the off-body state was "off" at any time inside epoch `k` (state from the latest event at or before
  each instant; initial state "on" until the first event).

### 3.5 Vibration mask **[decision]**
The watch's own gentle pulses move the accelerometer. Every bin overlapping `[pulseStart, pulseEnd + 1000 ms]` is
masked (invalid). A ring ends the detector anyway. Masked bins count in `C_k` as undefined, so a pulse epoch stays
valid (a pulse of at most 1 s masks at most 2.2 s = 11 bins).

### 3.6 Epoch finalisation and lateness
Sensor batches arrive late (FIFO latency up to `maxReportLatency`, platform-facts section 3). Epoch `k` is finalised
when an accelerometer sample with timestamp `>= end of epoch k + 200 ms` arrives, or when the monotonic clock passes
`end of epoch k + 90 s` **[start value]**, whichever comes first; samples for an already finalised epoch are dropped
and counted (`late` in the epoch row). Consequence: a smart decision happens up to ~90 s after the end of the epoch
it is based on **[hypothesis; the spike measures the real delivery latency]**. The decision is logged with both the
epoch end (`decisionEpochEnd`) and the wall time of the action.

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
- Heart rate: over the non-null `H_k` of the calibration epochs: `hrMedOwn = median`, `hrLowOwn = P10` (numpy-linear
  percentile, existing `Stats.percentile`). Valid if at least 60 epochs and `35 <= hrMedOwn <= 110` bpm
  **[start value]**.

### 4.2 Recent nights
Each finished tracked night stores its own segment values (`cOwn, sOwn, hrMedOwn, hrLowOwn`, counts) in the
`CALIBRATED` event of its night log (`docs/night-log-format.md`). Prior nights = up to `N = 14` **[start value]**
most recent nights within 30 days **[start value]** whose own movement values were valid; for HR, those whose own HR
values were valid. Nights of a different accelerometer (sensor name/vendor or nominal rate in the header differ) are
not used.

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
three parameters, clamped to the grid (rule fixed in the protocol). The deep rule and gentle schedule do not depend on
sensitivity.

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
- Deep extension `E = 5 min`: the epoch ending at `deadline - G - E` is checked; if **DEEP**, gentle starts there
  (`gentleStart = deadline - G - E`), else at `deadline - G`. Reason: a person in deep sleep needs more time to be
  brought up gently. `gentleStart >= windowStart` always holds (`G + E <= W`).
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
- What stops the pulses:
  1. **"I'm awake"** on the gentle notification -> occurrence handled, deadline ring cancelled (ADR 0005, section 5),
     outcome `USER_AWAKE`.
  2. **Response**: a movement epoch (unmasked, threshold of 5) whose start lies in `[pulseEnd + 1 s, next pulse)`, or
     **LIGHT** (6) -> the normal ring starts now, reason `GENTLE_RESPONSE` (or the LIGHT reason). The person is
     surfacing; the normal alarm completes the wake-up while sleep is light. **[decision]**
  3. The deadline -> the normal ring (the scheduler's deadline alarm), reason `DEADLINE`.
  4. Untracked (10) -> pulses stop; plain ring at the deadline.

## 9. State machine per method

States: `IDLE`, `CALIBRATING`, `WATCHING`, `WAITING`, `GENTLE`, `RINGING`, `UNTRACKED`, `DONE`. Every transition is
a night-log event with its reason; every epoch row carries the state and the decision flags.

| Method | Sequence |
|---|---|
| `EXACT` | No sensors, no detector. `IDLE -> RINGING` at the deadline. A minimal night log (header, outcome, rating) is still written so that ratings of plain nights can be compared. **[decision]** |
| `LIGHT_SLEEP` | `IDLE -> CALIBRATING` (tracking start) `-> WATCHING` (window start, calibration OK) `-> RINGING` on LIGHT or at the deadline. |
| `GENTLE` | `IDLE -> CALIBRATING -> WAITING` (window start; LIGHT is computed and logged but never rings) `-> GENTLE` (gentle start) `-> RINGING` on response or at the deadline. |
| `BOTH` | `IDLE -> CALIBRATING -> WATCHING` (LIGHT rings) `-> GENTLE` (gentle start; LIGHT still rings, as response) `-> RINGING`. |
| any tracked | `CALIBRATING / WATCHING / WAITING / GENTLE -> UNTRACKED` (10) `-> RINGING` at the deadline; `RINGING -> DONE` on dismiss; `-> DONE` on skip, disable, edit, "I'm awake". |

Window start with an invalid movement calibration -> `UNTRACKED (NO_CALIBRATION)`. The scheduler's deadline ring
moves any non-final state to `RINGING (DEADLINE)`; a ring started by the detector is logged with
`decisionEpochEnd` and the action time.

## 10. Awake / untracked fallback **[owner]**

Checked at the end of every epoch from the window start on (during calibration these epochs are only excluded, 4.1):

| Condition | Reason |
|---|---|
| `S_k >= 5` (>= 5 steps in the last minute) | `STEPS` |
| `ob_k = 1` in 3 consecutive epochs (off wrist >= 30 s **[start value]**, so adjusting the strap does not count) | `OFF_BODY` |
| No movement-valid epoch in the last 60 epochs (10 min) **[start value]** | `DATA_LOSS` |
| Movement calibration invalid at window start | `NO_CALIBRATION` |
| No accelerometer, or sensor registration failed | `SENSOR_UNAVAILABLE` |
| Occurrence planned with `NONE` (ADR 0005, 6.2) | `TOO_LATE_TO_TRACK` |

`UNTRACKED`: sensors are unregistered (battery), the alarm becomes plain (rings at the deadline), the morning line says
"Sleep was not tracked". Heart rate missing alone is not untracked: HR rules are off (`HR_UNAVAILABLE`) and movement
rules continue.

Service restart: the epoch rows already in the night log are replayed through the detector to restore its state (the
fold is deterministic); the gap counts as invalid epochs; event `SERVICE_RESTART`.

## 11. Outputs

Per epoch, `EpochDecision(state, flags, action)`:
- flags: `L_MV`, `L_HR`, `DEEP`, `DEEP_NO_HR`, `STEPS`, `OFF_BODY`, `DATA_GAP`, `MASKED`, `CALIB` (epoch used in
  calibration);
- action: `NONE`, `START_GENTLE`, `PULSE(level)`, `RING(reason)`, `UNTRACKED(reason)`.

Ring reasons: `LIGHT_MOVEMENT`, `LIGHT_HEART_RATE`, `LIGHT_BOTH`, `GENTLE_RESPONSE`, `DEADLINE`, plus scheduler reasons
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

## 13. Parameters: tuned on Walch vs fixed

`DetectorParams` (data class with defaults, `validate()`, included in the night-log header and its hash
`paramsHash` = SHA-256 of the canonical JSON; `ALGO_VERSION = 1` bumped on any logic change):

| Group | Parameters | Walch run |
|---|---|---|
| Tuned (NORMAL) | `kMove`, `nLight`, `hrFactor` | selected from the pre-registered grid; LOW / HIGH derived |
| Fixed, reported | epoch 10 s, bin 200 ms, `C_k >= 25`, `eps`, spread clamp `[0.30, 1.50]`, threshold clamp `[0.10, 3.0] m/s^2`, HR smoothing 60 s, HR carry 30 s, `V5 >= 20`, calibration minimum 60 epochs, deep rule (`<= 1` per 5 min, `1.05 * hrLow`, 40 valid), `G`, `E` | used as written; distributions and deep-rule agreement reported |
| Fixed, not testable on Walch | prior-night combination (one night per subject), steps gate, off-body gate, vibration mask, pulse levels, lateness 90 s, data-loss 10 min | stage 6 (owner's nights) and spike |

## 14. Synthetic nights

`SyntheticNightGenerator(seed)` in `:core-algo` main (used by tests, `algo-cli` and later the debug demo): a scripted
or random hypnogram drives movement-burst rates (orientation changes of 10-90 degrees over 0.5-3 s plus small
twitches), HR (baseline + stage offset + AR(1) noise, phi 0.8) and optional steps, off-body intervals, data gaps and
rate changes; accelerometer at a chosen rate (10-66 Hz) with Gaussian noise (0.02 m/s^2 **[hypothesis]**). As in
PulseStages, synthetic data serve only regression and sanity checks, never the choice of defaults.

Unit and property tests (in addition to the checks in the protocol): feature extraction on hand-made samples
(known `M_k`, bin boundaries, missing bins, masked bins, late samples), robust statistics against hand-computed
values, determinism and replay equality, the state machine for each method with injected epoch sequences, "the
detector never rings after the deadline and never rings outside the window", "untracked never rings early".

## 15. Alternatives
- Fixed absolute movement thresholds: rejected by the owner (personal thresholds).
- Magnitude-only change `| |a_b| - |a_(b-1)| |`: rejected, blind to wrist rotation.
- Activity counts (band-pass 0.25-3 Hz, Cole-Kripke style 30-60 s epochs): more literature, but needs filtering per
  sample rate and longer epochs; may be tried later as a candidate with its own pre-registration.
- A sleep-stage model (PulseStages): out of scope by CLAUDE.md ("Do not take: sleep-stage models").
