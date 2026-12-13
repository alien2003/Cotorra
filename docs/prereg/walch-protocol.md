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
- Enforcement in CI: the `walch` job (`.github/workflows/walch.yml`), before downloading anything, runs in
  `docs/prereg/` `sha256sum -c walch-protocol.md.sha256`, and at the repository root
  `git diff --quiet <locked sha> HEAD -- core-algo/ algo-cli/ tools/train/ .github/workflows/walch.yml`. If either
  fails, the job stops before the download. Both commands and their results are recorded in `commands-walch.log`.
  So the run cannot use a detector, converter, `walch-sim` or workflow other than the locked ones, nor a protocol
  file changed after the lock.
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
| `<id>.hr.csv` | `t_ms, bpm` | as given; no interpolation (the detector's causal sample-and-hold with the interval-sampled hold of 30 s and the 60-s median, ADR 0006 3.3, are applied in Kotlin as on the watch); values outside 30..200 dropped by the detector |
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

Reason: the deadline lies before the final awakening and before the end of the recording, so the recording's end
(lights on, the subject getting up, the watch battery) cannot produce triggers; `SO + 120 min` puts the 45-min
calibration (for the 30-min window: `[D - 75 min, D - 30 min)`, starting at `SO + 45 min` or later) after sleep
onset. Consecutive windows overlap in data and are correlated; the confidence intervals therefore resample subjects,
not alarms (section 8).

**Morning stratum (primary)**: the product's alarms are morning alarms, which calibrate in late night (mostly N2 and
REM). Early deadlines calibrate in the first sleep cycle, which is typically N3-rich and still, so the spread hits its
floor and spurious triggers become likely **[hypothesis, general sleep physiology, not measured here]**. The primary
endpoints and the selection therefore use only the **last 3 deadlines of each night** (`D_j` with `j >= jmax - 2`;
fewer if the night has fewer). All deadlines of the night ("all-night") are a secondary result (S15).

Feasibility **[hypothesis: estimates from the dataset description, before any run]**: about 7 h in bed per night
gives about 10 all-night deadlines, about 300 all-night alarms; the morning stratum has at most 93 alarms (31 x 3),
about 90 in each LOSO training set. At P2 around 60-70 % this is about 55-65 smart triggers, so the 5 % target means
about 3 N3 triggers, and one trigger moves P1 by about 1.7 percentage points (pp). The smallest N3 share the run can
bound: with 60 triggers, the one-sided 95 % binomial upper bound is 4.9 % for 0, 7.7 % for 1, 10.1 % for 2 and 12.4 %
for 3 N3 triggers (Clopper-Pearson, computed). So the run can show "P1 is not far above 5 %", not "P1 <= 5 %" with
confidence; the upper-bound rule of section 8 is set at 10 % accordingly. The base rate of N3 over whole nights is
about 13.8 % (3685 of 26 773 labelled epochs, `../PulseStages/tools/train/DATASETS.md` **[verified]**); in morning
windows it is expected to be much lower **[hypothesis]**, which is why P1 is also compared with S8.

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

Computed on **evaluated alarms** = simulated alarms of the morning stratum (section 5) that are not excluded
(section 3) and not `UNTRACKED`, window 30 min, `LIGHT_SLEEP`, pooled over subjects.

- **P1, N3 share** = (smart triggers whose stage at trigger is N3) / (smart triggers whose stage at trigger is scored).
  Target **<= 5 %**. **[owner]** P1 of a set with 0 scored smart triggers is undefined.
- **P2, early share** = (evaluated alarms with a smart trigger) / (evaluated alarms). Target **>= 60 %**. **[owner]**
- **Co-primary, per night** (the owner phrases the metric per night): P1w and P2w = the same ratios with each alarm
  weighted by `1 / (evaluated alarms of its night)`, so each night counts once. Reported with CIs next to P1 and P2.
  The pooled P1 and P2 decide selection (section 8) and success (section 9); a disagreement between pooled and
  per-night results is reported as such. (In the morning stratum a night contributes at most 3 alarms, so the weights
  differ at most threefold.)

Secondary (reported, not part of the decision):
- S1 share of smart triggers per stage (W, N1, N2, N3, REM, unscored);
- S2 median and interquartile range of minutes before deadline over smart triggers;
- S3 stage at deadline for alarms without a smart trigger;
- S4 windows 15 and 45 min, each held-out subject evaluated with its own fold's choice and pooled like P1 and P2 (no
  re-selection); the in-sample values with the final parameters are added, labelled "in-sample, optimistic";
- S5 LOW and HIGH sensitivity, derived (section 9) from each fold's choice and evaluated on the held-out subject,
  pooled like P1 and P2; in-sample values labelled as in S4; out-of-grid LOW / HIGH (section 9) are simulated
  additionally and marked "not evaluated in-grid";
- S6 trigger reasons (`LIGHT_MOVEMENT` / `LIGHT_HEART_RATE` / `LIGHT_BOTH`);
- S7 P2 with untracked alarms counted as not early; untracked counts by reason;
- S8 chance level, per grid set reported (selected set first): (a) share of N3 among all 30-s PSG epochs inside the
  evaluated windows; (b) uniform random trigger (over the window's 10-s epoch ends, 100 draws per alarm, seed 0);
  (c) **timing-matched** random trigger: per alarm, with probability `1 - P2` of that set "no trigger", else a random
  offset drawn from that set's own pooled distribution of trigger offsets within the window (minutes before
  deadline), 100 draws per alarm, seed 0; its N3 share is the chance level P1 is compared with;
- S9 `BOTH`: smart triggers before the gentle start and the stage at gentle start; `GENTLE`: stage at gentle start
  with and without the deep extension (the response to pulses cannot be simulated);
- S10 deep rule (ADR 0006 section 7) vs PSG N3 over all window epochs: precision, recall, share of epochs flagged;
- S11 calibration diagnostics: distributions (median, P10, P90) of `c`, `s`, threshold `T`, number of alarms where
  the spread or threshold clamp was hit, distribution of `M_k` per PSG stage (as quantiles; no raw values);
- S12 latency sensitivity: P2 when a trigger counts as early only if `tDec + 90 s < D` (a trigger with
  `tDec + 90 s >= D` counts as late: the deadline rings instead), and P1 with the stage at ring time, i.e. the label
  of the 30-s epoch containing `[tDec + 80 s, tDec + 90 s)`;
- S13 per-subject table (public dataset ids): alarms, evaluated, triggers, N3 triggers, early share;
- S14 in-sample table of all 64 grid sets on all 31 subjects (P1, P2, S2).
- S15 all-night and time strata: P1, P2 and the S8 chance level (a) and (c) for all-night alarms, by hours since SO
  of the deadline (2-3, 3-4, 4-5, > 5 h), and for the alarm closest to FA, with the fold choices;
- S16 subject influence: mean of per-subject P1 (over subjects with at least 1 scored trigger) and of per-subject P2
  (over subjects with at least 1 evaluated alarm); the largest change of LOSO pooled P1 and P2 when any single
  subject's held-out alarms are dropped (fold choices fixed), with that subject's id; subjects with 0 evaluated
  alarms listed by id in the exclusions;
- S17 pre-movement stage: for each smart trigger, the label of the 30-s epoch that ends 60 s before the start of the
  first movement epoch counted in `m5` at the trigger (for `LIGHT_HEART_RATE` triggers without movement epochs: 60 s
  before the start of the first epoch whose `H_k` exceeded the threshold in the current run); share of N3, as a
  companion to P1 (section 11).

## 8. Selection and evaluation

Selection rule on a set of subjects (pooled over their evaluated alarms, window 30, `LIGHT_SLEEP`), as an algorithm:

0. Per set: `nTrig` = scored smart triggers; P1, P2 as in section 7; `UB1` = one-sided 95 % upper bound of P1 by the
   subject-clustered ratio (delta-method) formula: with per-subject counts `a_i` (N3 triggers) and `b_i` (scored
   triggers) over the `n` subjects of the set, `V = n / (n - 1) * sum_i (a_i - P1 * b_i)^2 / (sum_i b_i)^2`,
   `UB1 = P1 + 1.645 * sqrt(V)`. Deterministic, no resampling.
   Strictness rank of each parameter: `kMove` larger = stricter; `nLight` larger = stricter; `hrFactor` 1.10 < 1.15 <
   1.20 < off (off = most strict).
1. **Qualifying** = sets with `nTrig >= 30` **and** P1 <= 5 % **and** `UB1 <= 10 %`. A set with fewer than 30 scored
   triggers (P1 undefined or too noisy, e.g. 0 of 3) never qualifies.
2. If any qualify: `P2max` = the highest P2 among qualifying sets. Tie set = qualifying sets with
   `P2 >= P2max - 0.5 pp`. Sort the tie set lexicographically by (P1 ascending, `kMove` descending, `nLight`
   descending, `hrFactor` rank descending) and take the first.
3. If none qualifies: among sets with `nTrig >= 30` (if there are none: among all sets with `nTrig >= 1`),
   `P1min` = the lowest P1. Tie set = those with `P1 <= P1min + 0.5 pp`. Sort by (P2 descending, `kMove` descending,
   `nLight` descending, `hrFactor` rank descending) and take the first.
4. Grid edge: if the selected set (in any fold or the final choice) has a parameter at a grid end in the direction of
   its optimisation (looser end for rule 2, stricter end for rule 3), the report says "optimum may lie outside the
   grid" and how many folds were at an edge. Any extension of the grid is an amendment (section 0).

Ties are compared on exact rational values (counts), not on rounded percentages.

Evaluation: **leave-one-subject-out**. For each subject `s`, the rule is applied to the other 30 subjects, and `s`'s
alarms are simulated with the chosen set. The primary P1 and P2 are pooled over all 31 held-out subjects' alarms
(each subject evaluated with its own fold's choice).

95 % confidence intervals (percentile method, seed 0, 10 000 resamples of subjects with replacement):
- **Reported interval (nested)**: the per-alarm results of all 64 sets (and of the out-of-grid LOW / HIGH, if any)
  are computed once. Inside each bootstrap resample of subjects, the full LOSO selection and evaluation is rerun
  (leaving out all copies of the held-out subject id), so the interval includes the variability of the selection.
- "Conditional" interval: resampling the held-out LOSO alarms with the fold choices fixed; reported next to it and
  named "conditional on the fold choices".

Final parameters: the rule applied to all 31 subjects (reported with the in-sample P1 and P2, which are optimistic).
Fold choices are reported (how often each set was chosen).

## 9. Success, failure, what follows

- **Success** = LOSO pooled P1 <= 5 % **and** P2 >= 60 % (point estimates). Success on point estimates is weak
  evidence (section 5, feasibility): every success claim in the report, STATUS.md and `ALGORITHM.md` carries the
  nested 95 % CI next to it, and the per-night co-primary values. The final parameters become NORMAL in
  `DetectorParams`; LOW = one grid step stricter in each of the three parameters, HIGH = one step looser, clamped to
  the grid ends. If after clamping LOW (or HIGH) equals NORMAL in all three parameters, its `kMove` and `nLight` are
  moved one step past the grid end (`kMove` +/- 0.5, `nLight` +/- 1, at least 1), so the three levels always differ
  (ADR 0006 section 5); such values are reported in S5 as not evaluated in-grid.
- **Partial / failure** = either target missed. The final parameters still become the defaults (they are the best
  available under the rule), the failure and the numbers are written into `ALGORITHM.md` and STATUS.md, and the owner
  is told. Any new grid, feature or rule needs an amendment (section 0); the Walch nights then count as seen.
- Whatever the outcome, the report `docs/research/walch-run.md` contains: P1, P2, P1w, P2w with CIs, all of S1-S17, every
  excluded night or alarm with its reason, the commands log, every deviation from this protocol, and the limitations
  of section 11. Nothing is omitted because it looks bad.

## 10. Synthetic sanity checks (gate: all must pass in CI before the `walch` job may run)

On `SyntheticNightGenerator` nights (ADR 0006 section 14), seeds 0..199 where random:
1. **Still night**: accelerometer noise only, constant HR -> no movement epochs after calibration, no smart trigger,
   ring at the deadline. Variant with on-change HR (constant HR emitting no events after the first, hold 300 s):
   `H_k` stays valid, HR calibration succeeds.
2. **Injected bursts**: posture changes at known epochs inside the window, `nLight` within 5 min -> trigger at the
   epoch end of the `nLight`-th burst (exact epoch).
3. **HR step**: HR +25 % at a known epoch with `hrFactor` 1.15 -> `LIGHT_HEART_RATE` within 6 epochs (the 60-s median).
4. **Sample-rate invariance**: the same motion rendered at 10, 25, 50 and 66 Hz -> movement flags agree on >= 95 % of
   epochs pairwise; report the noise floor of `M_k` per rate. Rate switch: 25 Hz in the calibration, 100 Hz from the
   window start -> window epochs flagged `RATE_CHANGE`, no movement epochs from the switch, `DATA_LOSS` after 10 min.
5. **Units**: the converter on a hand-made file with 1.0 g -> 9.80665 m/s^2; a night fed in g instead of m/s^2 is
   caught by the clamp diagnostics (S11) of the test report.
6. **Gaps**: 12 min without accelerometer inside the window -> `UNTRACKED (DATA_LOSS)`, ring at the deadline; 15-min
   calibration gap leaving < 10 min -> `NO_CALIBRATION`.
7. **Alignment**: a toy night with labels and samples at known times -> stage at trigger equals the hand-computed
   label; deadlines follow section 5 on hand-made hypnograms (including no `SO`, and `FA` at the end).
8. **Determinism**: two runs of the full simulation give byte-identical result files.
9. **Never late**: over all synthetic alarms, no smart trigger at or after the deadline, none before the window start.
10. **Selection rule**: on hand-made results tables (including a set with 0 triggers, a set with 3 triggers and 0 N3,
    non-transitive near-ties in P2 and P1, `hrFactor` off, a grid-edge winner, and no qualifying set) the
    implementation of section 8 picks the hand-computed set and flags the grid edge; LOW / HIGH derivation incl. the
    out-of-grid rule gives pairwise different sets.

## 11. Known limitations (reported with the results)

- **Device**: Apple Watch Series 2/3 accelerometer and PPG HR, not the OPPO Watch X3; noise floor, range, rate and HR
  algorithm differ. The personal calibration reduces but does not remove this.
- **One night per subject**: no prior nights, so the prior-night combination of ADR 0006 (4.2, 4.3) is untested;
  every alarm uses tonight's 45 min only.
- **In-lab PSG**: first-night effect, lab bed, wires; sleep may be more fragmented than at home.
- **Artificial deadlines**: the alarms are placed by rule, not at the subjects' real wake times. Early-night windows
  are N3-richer and calibrate on deep, still sleep; most all-night alarms are mid-night alarms that the product
  never has, which is why the primary endpoints use the morning stratum (section 5) and all-night is secondary (S15).
  The last window of a night ends at or before the final awakening, which may inflate P2 for the alarms most like
  real ones. P1 must be read against the chance levels of S8.
- **Lab end of night**: lights-off and lights-on are fixed in a lab, and the recording is "cropped only to the window
  where valid collection occurred" (dataset page), so FA may be set by the protocol or the watch battery rather than
  by spontaneous waking.
- **What LOSO estimates**: the LOSO P1 and P2 estimate the selection procedure, not the final parameter set chosen on
  all 31 subjects (whose in-sample values are optimistic).
- **Label caused by the trigger**: a movement that causes a trigger is often scored by PSG as wake or an arousal, so
  the stage label at the trigger is partly caused by the same movement, and P1 looks better than the stage just
  before the movement. S17 (pre-movement stage) is the companion measure.
- **Small sample**: 31 subjects, about 90 morning alarms; overlapping windows are correlated; CIs are wide; a single
  subject can move the pooled ratios (S16); one N3 trigger moves P1 by about 1.7 pp (section 5).
- **Not simulated**: delivery latency (only S12), vibration and the response to gentle pulses, the steps and off-body
  gates, service restarts, battery. HR: Walch HR is interval-sampled (about every 5 s), the watch's `TYPE_HEART_RATE`
  is on-change (ADR 0006 3.3), so `hrFactor` may not transfer exactly.
- **Labels**: N4 (R&K) merged into N3; unscored epochs excluded.
- **Not a medical device**: the result says when an alarm would have rung relative to PSG stages, nothing about health.

## 12. Commands log

`docs/prereg/commands-walch.log` (created at lock time, section 0). Placeholder until then.
