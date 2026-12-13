# Status

Read this first in a new session. Rules: `CLAUDE.md`. Decisions: `docs/adr/`.

## Stages

| # | Stage | State |
|---|---|---|
| 0 | Skeleton: mise, repository, CI (section "Time budget" of CLAUDE.md) on empty modules, green run within budget | done 2026-12-13 |
| 1 | X3 spike: minimal watch app from CI; FGS overnight, sensor rates, vibration through bedtime/DND, Data Layer, battery -> `docs/research/x3-spike.md` | protocol written, apps in progress |
| 2 | Core: alarm model, next ring time, detector, synthetic data, `algo-cli`, pre-registration and Walch run in CI, `ALGORITHM.md` | design done (ADR 0005, 0006, prereg, night-log format); implementation next |
| 3 | Watch as a plain alarm: list, create, edit, ring, snooze, skip, tile, complication, reboot | not started |
| 4 | Tracking and smart methods on the watch, night log, morning rating | not started |
| 5 | Phone: sync, system registration, AlarmClock intents, backup ring, bedtime check, night-log transfer | not started |
| 6 | Real nights (>= 7): analyse logs in `.data/`, refine thresholds per the pre-registered protocol | not started |
| 7 | Docs and icon: README, user guide, privacy, ALGORITHM.md, CHANGELOG, SECURITY, CONTRIBUTING, screenshots, icon | not started |
| 8 | Release 0.1.0: release audit, dry run, tag, verify downloaded APKs and signatures | not started |

Stage 1 runs in parallel with stage 2. Stages 7-8 run while the nights of stage 6 accumulate.

## Stage 0 checklist
- [x] Repository folder, git identity (noreply), pre-commit hook path, `.mise.toml`, `.gitignore`, `CLAUDE.md`
- [x] Android SDK subset copied from NightBaseline (platforms 36/37, build-tools, platform-tools, cmdline-tools; no
      emulator, no system images)
- [x] Platform research with cross-verification -> `docs/research/platform-facts.md` (8 topics, 175 claims, each
      re-checked at the primary source by a second agent; 0 refuted, 16 corrected, 3 unverifiable and tagged as hypotheses)
- [x] Gradle skeleton: version catalog, five modules + spike, module-graph and purity checks (ADR 0002, 0003)
- [x] CI: checks (leaks, language), lint, unit (core/wear/phone), apk (+ network-permission check), e2e-wear and
      e2e-phone smoke on API 36 emulators; dependabot
- [x] Public repository `alien2003/Cotorra` created, first green run: 5 min 35 s wall clock (run 49048078291)
- [ ] Jobs added with their first content: `screenshots` (stage 3), `algo` (stage 2), release workflows (stage 8)

## Stage 2 checklist (core)
Design (2026-12-13, documents only; nothing below is implemented or verified yet):
ADR 0005 (alarm model, schedule), ADR 0006 (detector), `docs/prereg/walch-protocol.md` (draft, not locked),
`docs/night-log-format.md`.

`:core-data`
- [ ] `Alarm`, `WakeMethod`, `AlarmTemplate`, `Settings`, `Sensitivity`, `DeviceRole`, `AlarmList` with `schemaVersion`,
      validation (ADR 0005 section 2); `OccurrenceState` (2.4)
- [ ] Round-trip, unknown-field, invalid-alarm and `lastModifiedAt` tests (ADR 0005 invariants 16-17)
- [ ] Night-log v1 model, append-only writer, tolerant reader (`docs/night-log-format.md` sections 2, 5)

`:core-algo`
- [ ] `RobustStats` (median, MAD x 1.4826, P10) next to `Stats`, tested against hand-computed values
- [ ] Schedule: `deadlineInstant` with gap = transition instant and overlap = earlier offset; `candidate`, `next`, plans
      FULL / SHORT_CALIBRATION / NONE, overdue / boot / clock / zone rules, overlap ordering (ADR 0005 sections 3-6)
      -- code written (`algo/schedule`), not yet compiled or run: waits for CI
- [ ] Schedule property tests: invariants 1-19 of ADR 0005 section 8 over the listed zones, 200 seeds
      -- written (15 and 18 against the late-decision gate and ring-timeout rules; the detector does not exist yet),
      waits for CI
- [ ] `FeatureExtractor` (200-ms bins, `M_k`, HR sample-and-hold and 60-s median, steps, off-body, vibration mask, multi-stream finalisation, rate-change flag,
      quantised features)
- [ ] Calibration and combination with prior nights, floors and clamps (ADR 0006 section 4)
- [ ] `Detector` state machines for EXACT / LIGHT_SLEEP / GENTLE / BOTH, light / deep rules, gentle plan and pulses,
      untracked fallback, `EpochDecision`, `DetectorParams` + `ALGO_VERSION` + `paramsHash`
- [ ] Detector tests: hand-made features, state-machine sequences, never late / never before the window, replay
      equality, determinism
- [ ] `SyntheticNightGenerator` (ADR 0006 section 14)

`:algo-cli`
- [ ] `simulate` over synthetic nights; `replay <night log>`; `walch-sim` over converted Walch files with the result
      files and report tables of the protocol (sections 5-8)

`tools/train` (Python, CI only)
- [ ] `download.py` (from PulseStages, sleep-accel only), `cotorra_walch.py` converter, reader tests on toy files
- [ ] `DATASETS.md` with licence and citations

Pre-registration and run
- [ ] Synthetic sanity checks 1-10 of the protocol green in CI
- [ ] Lock: fill section 0 of `walch-protocol.md`, commit `walch-protocol.md.sha256` and `commands-walch.log`
- [ ] CI job `walch` (`workflow_dispatch`, <= 30 min, dataset cached, no data artifacts); first step checks the
      protocol hash and `git diff --quiet <locked sha> HEAD` over the run's code, else stops (protocol section 0)
- [ ] Run, report `docs/research/walch-run.md` (all of P1, P2, P1w, P2w with nested CIs, S1-S17, exclusions, deviations), update
      `DetectorParams` defaults per protocol section 9
- [ ] `ALGORITHM.md` (detector and schedule for readers, results, limitations)
- [ ] Stage closed with green CI and a STATUS entry: verified vs hypothesis

## Stage 3 checklist (items fixed by the core design)
- [ ] Window picker hidden when the method is EXACT (ADR 0005 2.1, owner); screenshot test of the EXACT edit screen
- [ ] Recompute on boot, locked boot, `MY_PACKAGE_REPLACED`, time and zone change, app start (ADR 0005 6.3)
- [ ] One ring entry point with the "not handled, not ringing" check; deadline during a smart ring is a no-op;
      auto-snooze never past the deadline (ADR 0005 section 5)

## Owner actions
- Open question (design 2026-12-13, not blocking): GENTLE now rings only at the deadline; a movement in response to a
  pulse is logged but does not ring (ADR 0006 section 8, a literal reading of "soft vibrations ..., then the normal
  alarm"). Should GENTLE ring early when the person responds to the pulses (as BOTH does)? Pending owner answer.
- 2026-12-13: public repository approved. Watch paired for wireless debugging from Windows; connect address still
  needed (asked when the spike APK is ready).

## CI job times (wall clock)

| Date | Run | lint | unit | screenshots | e2e-wear | e2e-phone | algo | apk | total |
|---|---|---|---|---|---|---|---|---|---|
| 2026-12-13 | 49048078291 (cold caches) | 1:30 | 1:24-2:16 | - | 2:08 | 3:00 | - | 2:32 | 5:35 |

## Hypotheses (not yet verified)
- Battery target: <= 3 % for a 45 + 30 minute tracked window.
- Detector start thresholds (>= 3 movements / 5 min, HR > 1.15 x median) are hypotheses until the Walch run.
- All start values of ADR 0005 and ADR 0006 (snooze 10 min, ring timeout, late-ring grace 60 min, minimum calibration
  10 min, 200-ms bins, log-scale robust z, spread clamp 0.30-1.50, threshold clamp 0.10-3.0 m/s^2, deep rule,
  gentle lengths and pulse levels, lateness 90 s) are hypotheses until the Walch run, the spike or stage 6.
- Night-log size ~55-85 KB per tracked night (estimate, measured in stage 4).
- Platform behaviour assumed by ADR 0006 (on the X3): wake-up accelerometer or wake-lock need, FIFO sizes, cross-stream
  delivery order, HR event spacing (on-change), PPG `NO_CONTACT` off-wrist, effect of the gentle-phase wake lock on
  battery; all measured by the spike (`docs/research/x3-spike.md`).
