# Pre-registration: start thresholds of the Cotorra detector on the Walch dataset

Status: **DRAFT, not locked.** Written 2026-12-13, BEFORE any run: no Cotorra code has read, converted or simulated
any Walch file, and nobody working on Cotorra has seen detector output on these data. What is known about the data
beforehand: the dataset page, the paper's description, and the per-file observations recorded by PulseStages
(`../PulseStages/tools/train/DATASETS.md`: sampling rates, label code counts, short nights, coverage notes, pooled
stage counts, e.g. N3 + N4 = 3685 of 26 773 labelled epochs over whole nights). These describe the data, not the
detector.

The detector is specified in `docs/adr/0006-detector.md` (ADR 0006), the schedule terms in
`docs/adr/0005-alarm-model-and-schedule.md` (ADR 0005). Not a medical device.

## 0. Lock (filled by the implementation stage, then never edited)

- Lock time: `<YYYY-MM-DDTHH:MM:SS+ZZ:ZZ>`
- Code commit the run will use (detector, converter, `algo-cli walch-sim`, CI workflow): `<git sha>`
- `ALGO_VERSION` and `paramsHash` of the start parameters: `<n>`, `<sha256>`
- Hash file: `docs/prereg/walch-protocol.md.sha256`, content = the output of `sha256sum walch-protocol.md` run in
  `docs/prereg/` after this section is filled. Committed in the same commit as the filled file, before the first CI
  run that downloads the dataset.
- Commands log: `docs/prereg/commands-walch.log`, append-only, one line per command with ISO timestamp, the CI run URL,
  the command, and a one-line result summary (as `../PulseStages/docs/prereg/commands-*.log`). The first line records
  the lock (time, commit, hash).
- Rules: before the lock this file may change. After the lock, any change of the protocol is a new file
  `walch-protocol-amendment-<n>.md` with its own `.sha256`, stating what was already seen; results under an amendment are
  reported as post hoc.

## 1. Question

Which of a small, explicit set of start parameters (movement threshold `kMove`, movement count `nLight`, heart-rate
factor `hrFactor`) makes the light-sleep trigger of ADR 0006 avoid deep sleep (N3) while still ringing before the
deadline most of the time, on PSG-labelled nights with a wrist accelerometer and PPG heart rate?

## 2. Dataset

- PhysioNet "Motion and heart rate from a wrist-worn wearable and labeled sleep from polysomnography" (sleep-accel),
  version **1.0.0** (the only version), <https://physionet.org/content/sleep-accel/1.0.0/>, DOI
  10.13026/hmhs-py35 (latest-version DOI 10.13026/50yh-tt09) **[verified platform-facts section 8]**.
- Licence: Open Data Commons Attribution License v1.0 **[verified, dataset page]**. Citations (dataset, Walch et al.
  SLEEP 2019 doi:10.1093/sleep/zsz180, PhysioNet platform) go into the report and `tools/train/DATASETS.md`.
- Content **[verified, dataset page]**: 31 subjects, one in-lab PSG night each; `motion/<id>_acceleration.txt`
  ("t x y z", seconds since PSG start, g), `heart_rate/<id>_heartrate.txt` ("t,bpm"), `labels/<id>_labeled_sleep.txt`
  ("t stage", 30-s epochs, 0 wake, 1 N1, 2 N2, 3 N3, 5 REM), `steps/<id>_steps.txt`; data cropped to valid watch
  collection when the battery ran out. Observed by PulseStages **[verified ../PulseStages DATASETS.md]**: labels also
  contain 4 (R&K N4, 3 subjects) and -1 (unscored); accelerometer ~50 Hz, 10 Hz for 5383425 and 8258170, ~33-66 Hz
  for a few others; HR about every 5 s at night; five short nights (3.5-4.7 h).
- Download: in CI only (job `walch`, `workflow_dispatch`, never on push), by `tools/train/download.py` (taken from
  PulseStages: files from the official AWS open-data mirror `s3://physionet-open/sleep-accel/1.0.0/`, every file
  verified against `SHA256SUMS.txt` fetched from physionet.org). A checksum mismatch stops the run. Raw and converted
  data are never committed and never uploaded as artifacts; only the aggregate report is.

## 3. Inclusion and exclusion

- Nights: all 31 subjects. A night is excluded (and listed with the reason) only if its label or motion file is
  missing or unreadable, or the label rows are not exactly 30 s apart starting at t = 0.
- Alarms (section 5) are excluded before simulation if more than 20 % of the 30-s PSG epochs in
  `[windowStart, deadline)` are unscored (code -1, 6 or any code outside {0, 1, 2, 3, 4, 5}).
- Alarms that the detector itself marks `UNTRACKED` (no calibration, data loss) are not excluded silently: they are
  counted per reason and reported, and they are outside the denominators of the primary endpoints (secondary endpoint
  S7 puts them back as "not early").

## 4. Conversion (Python, CI only: `tools/train/cotorra_walch.py`)

Reader taken from `../PulseStages/tools/train/pulsetrain/walch.py` (numbers only, malformed rows dropped). Output per
subject into `tools/train/out/walch/` (git-ignored), plain CSV:

| File | Columns | Conversion |
|---|---|---|
| `<id>.accel.csv` | `t_ms, ax, ay, az` | `t_ms = round(t_s * 1000)` (relative to PSG start); acceleration x 9.80665 -> m/s^2 (assumes the file's g is standard gravity **[hypothesis]**; only the absolute clamps of ADR 0006 depend on it); no resampling, no filtering; rows sorted by time (stable); non-finite rows dropped |
| `<id>.hr.csv` | `t_ms, bpm` | as given; no interpolation (the detector's causal carry-forward and 60-s median, ADR 0006 3.3, are applied in Kotlin exactly as on the watch); values outside 30..200 dropped by the detector |
| `<id>.labels.csv` | `t_s, code` | as given; mapping in the analysis: 0 W, 1 N1, 2 N2, 3 and 4 N3, 5 REM, anything else unscored |

No step-detector or off-body stream exists (the Apple step counts are 10-min bins), so the steps and off-body gates
of ADR 0006 section 10 are not exercised.

Alignment: PSG epoch `i` covers `[30 i, 30 (i + 1))` s since PSG start. Every deadline is a multiple of 30 s and every
window and the 45-min calibration are whole minutes, so the detector's 10-s epoch grid (aligned to the window start)
nests exactly in the PSG grid: each 10-s epoch lies in one PSG epoch.

The Kotlin side (`algo-cli walch-sim`) reads these files and feeds the samples, in time order, through the same
`FeatureExtractor` and `Detector` classes the watch uses, with no lateness (each epoch is finalised when its last
sample has been passed; delivery latency is only examined by S12, see section 11).

## 5. Simulated alarms

Per night:
- Sleep onset `SO` = start of the first run of at least 20 consecutive scored non-wake PSG epochs (10 min).
- Final awakening `FA` = start of the final run of wake-or-unscored epochs that reaches the last label row; if the last
  scored epoch is sleep, `FA` = end of the last label row.
- Motion end `ME` = time of the last accelerometer sample.
- Deadlines `D_j = SO + 120 min + j * 30 min`, `j = 0, 1, 2, ...`, while `D_j <= min(FA, ME)`. Several deadlines per
  night; each is an independent alarm with a fresh detector.

Reason: the deadline lies before the final spontaneous awakening and before the end of the recording, so the
recording's end (lights on, the subject getting up, the watch battery) cannot produce triggers; `SO + 120 min` puts
the 45-min calibration (for the 30-min window: `[D - 75 min, D - 30 min)`, starting at `SO + 45 min` or later) into
established sleep, as for a real morning alarm. Consecutive windows overlap in data and are correlated; the
confidence intervals therefore resample subjects, not alarms (section 8).

Per alarm: window `W` = **30 min primary**, 15 and 45 min secondary (same deadlines); method `LIGHT_SLEEP` primary
(`BOTH` and `GENTLE` secondary); tracking plan `FULL`: samples with `D - W - 45 min <= t < D`; calibration =
tonight's segment `[D - W - 45 min, D - W)` only (no prior nights exist: one night per subject), so the calibration
flags can only be `CALIB_OWN` or `NO_CALIBRATION`.

Definitions:
- **Smart trigger**: the first `RING(LIGHT_*)` action inside the window. `tDec` = end of the 10-s epoch on which it
  was decided (`decisionEpochEnd`).
- **Stage at trigger**: the PSG label of the 30-s epoch containing `[tDec - 10 s, tDec)`.
- **Minutes before deadline**: `(D - tDec) / 60 s`.
- An alarm without a smart trigger rings at the deadline (`DEADLINE`); its "stage at deadline" is the label of the
  epoch containing `[D - 10 s, D)`.

## 6. Parameter grid (64 sets)

| Parameter | Values |
|---|---|
| `kMove` | 2.0, 2.5, 3.0, 3.5 |
| `nLight` | 2, 3, 4, 5 |
| `hrFactor` | 1.10, 1.15, 1.20, off |

Every other detector parameter is fixed at its ADR 0006 value (start values listed in ADR 0006 section 13). Grid
order for "stricter": `kMove` ascending, `nLight` ascending, `hrFactor` 1.10 < 1.15 < 1.20 < off.

## 7. Endpoints

Computed on **evaluated alarms** = simulated alarms that are not excluded (section 3) and not `UNTRACKED`, window
30 min, `LIGHT_SLEEP`, pooled over subjects.

- **P1, N3 share** = (smart triggers whose stage at trigger is N3) / (smart triggers whose stage at trigger is scored).
  Target **<= 5 %**. **[owner]**
- **P2, early share** = (evaluated alarms with a smart trigger) / (evaluated alarms). Target **>= 60 %**. **[owner]**

Secondary (reported, not part of the decision):
- S1 share of smart triggers per stage (W, N1, N2, N3, REM, unscored);
- S2 median and interquartile range of minutes before deadline over smart triggers;
- S3 stage at deadline for alarms without a smart trigger;
- S4 windows 15 and 45 min with the selected parameters (no re-selection);
- S5 LOW and HIGH sensitivity (derived as in section 9);
- S6 trigger reasons (`LIGHT_MOVEMENT` / `LIGHT_HEART_RATE` / `LIGHT_BOTH`);
- S7 P2 with untracked alarms counted as not early; untracked counts by reason;
- S8 chance level: share of N3 among all 30-s PSG epochs inside the evaluated windows, and the N3 share of a random
  trigger (uniform over the window's 10-s epoch ends, 100 draws per alarm, seed 0); P1 is interpreted against these;
- S9 `BOTH`: smart triggers before the gentle start and the stage at gentle start; `GENTLE`: stage at gentle start
  with and without the deep extension (the response to pulses cannot be simulated);
- S10 deep rule (ADR 0006 section 7) vs PSG N3 over all window epochs: precision, recall, share of epochs flagged;
- S11 calibration diagnostics: distributions (median, P10, P90) of `c`, `s`, threshold `T`, number of alarms where
  the spread or threshold clamp was hit, distribution of `M_k` per PSG stage (as quantiles; no raw values);
- S12 latency sensitivity: P2 when a trigger counts as early only if `tDec + 90 s < D`;
- S13 per-subject table (public dataset ids): alarms, evaluated, triggers, N3 triggers, early share;
- S14 in-sample table of all 64 grid sets on all 31 subjects (P1, P2, S2).

## 8. Selection and evaluation

Selection rule on a set of subjects (pooled over their evaluated alarms, window 30, `LIGHT_SLEEP`):
1. Qualifying = grid sets with P1 <= 5 %.
2. If any qualify: the one with the highest P2. Ties (P2 within 0.5 percentage points) -> lower P1, then larger
   `kMove`, then larger `nLight`, then stricter `hrFactor`.
3. If none qualifies: the set with the lowest P1; ties (within 0.5 points) -> higher P2, then the same order.

Evaluation: **leave-one-subject-out**. For each subject `s`, the rule is applied to the other 30 subjects, and `s`'s
alarms are simulated with the chosen set. The primary P1 and P2 are pooled over all 31 held-out subjects' alarms
(each subject evaluated with its own fold's choice). 95 % confidence intervals: subject-level bootstrap of the LOSO
alarms (10 000 resamples of subjects with replacement, seed 0, percentile method).

Final parameters: the rule applied to all 31 subjects (reported with the in-sample P1 and P2, which are optimistic).
Fold choices are reported (how often each set was chosen).

## 9. Success, failure, what follows

- **Success** = LOSO pooled P1 <= 5 % **and** P2 >= 60 % (point estimates). The final parameters become NORMAL in
  `DetectorParams`; LOW = one grid step stricter in each of the three parameters, HIGH = one step looser, clamped to
  the grid ends.
- **Partial / failure** = either target missed. The final parameters still become the defaults (they are the best
  available under the rule), the failure and the numbers are written into `ALGORITHM.md` and STATUS.md, and the owner
  is told. Any new grid, feature or rule needs an amendment (section 0); the Walch nights then count as seen.
- Whatever the outcome, the report `docs/research/walch-run.md` contains: P1, P2 with CIs, all of S1-S14, every
  excluded night or alarm with its reason, the commands log, every deviation from this protocol, and the limitations
  of section 11. Nothing is omitted because it looks bad.

## 10. Synthetic sanity checks (gate: all must pass in CI before the `walch` job may run)

On `SyntheticNightGenerator` nights (ADR 0006 section 14), seeds 0..199 where random:
1. **Still night**: accelerometer noise only, constant HR -> no movement epochs after calibration, no smart trigger,
   ring at the deadline.
2. **Injected bursts**: posture changes at known epochs inside the window, `nLight` within 5 min -> trigger at the
   epoch end of the `nLight`-th burst (exact epoch).
3. **HR step**: HR +25 % at a known epoch with `hrFactor` 1.15 -> `LIGHT_HEART_RATE` within 6 epochs (the 60-s median).
4. **Sample-rate invariance**: the same motion rendered at 10, 25, 50 and 66 Hz -> movement flags agree on >= 95 % of
   epochs pairwise; report the noise floor of `M_k` per rate.
5. **Units**: the converter on a hand-made file with 1.0 g -> 9.80665 m/s^2; a night fed in g instead of m/s^2 is
   caught by the clamp diagnostics (S11) of the test report.
6. **Gaps**: 12 min without accelerometer inside the window -> `UNTRACKED (DATA_LOSS)`, ring at the deadline; 15-min
   calibration gap leaving < 10 min -> `NO_CALIBRATION`.
7. **Alignment**: a toy night with labels and samples at known times -> stage at trigger equals the hand-computed
   label; deadlines follow section 5 on hand-made hypnograms (including no `SO`, and `FA` at the end).
8. **Determinism**: two runs of the full simulation give byte-identical result files.
9. **Never late**: over all synthetic alarms, no smart trigger at or after the deadline, none before the window start.

## 11. Known limitations (reported with the results)

- **Device**: Apple Watch Series 2/3 accelerometer and PPG HR, not the OPPO Watch X3; noise floor, range, rate and HR
  algorithm differ. The personal calibration reduces but does not remove this.
- **One night per subject**: no prior nights, so the prior-night combination of ADR 0006 (4.2, 4.3) is untested;
  every alarm uses tonight's 45 min only.
- **In-lab PSG**: first-night effect, lab bed, wires; sleep may be more fragmented than at home.
- **Artificial deadlines**: the alarms are placed by rule, not at the subjects' real wake times; late-night windows
  are N3-poor anyway, so P1 must be read against the chance level S8.
- **Small sample**: 31 subjects; overlapping windows are correlated; CIs are wide.
- **Not simulated**: delivery latency (only S12), vibration and the response to gentle pulses, the steps and off-body
  gates, service restarts, battery.
- **Labels**: N4 (R&K) merged into N3; unscored epochs excluded.
- **Not a medical device**: the result says when an alarm would have rung relative to PSG stages, nothing about health.

## 12. Commands log

`docs/prereg/commands-walch.log` (created at lock time, section 0). Placeholder until then.
