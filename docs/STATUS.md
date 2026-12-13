# Status

Read this first in a new session. Rules: `CLAUDE.md`. Decisions: `docs/adr/`.

## Stages

| # | Stage | State |
|---|---|---|
| 0 | Skeleton: mise, repository, CI (section "Time budget" of CLAUDE.md) on empty modules, green run within budget | in progress |
| 1 | X3 spike: minimal watch app from CI; FGS overnight, sensor rates, vibration through bedtime/DND, Data Layer, battery -> `docs/research/x3-spike.md` | not started |
| 2 | Core: alarm model, next ring time, detector, synthetic data, `algo-cli`, pre-registration and Walch run in CI, `ALGORITHM.md` | not started |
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
- [ ] Platform research with cross-verification -> `docs/research/platform-facts.md`
- [ ] Gradle skeleton: version catalog, five modules, module-graph and purity checks
- [ ] CI: lint, unit, screenshots, e2e-wear, e2e-phone, algo, apk; dependabot; release workflow skeleton
- [ ] Public repository `alien2003/Cotorra` created, first green run within 15 minutes

## Owner actions
- 2026-12-13: public repository approved. Watch paired for wireless debugging from Windows; connect address still
  needed (asked when the spike APK is ready).

## CI job times (wall clock)

| Date | Run | lint | unit | screenshots | e2e-wear | e2e-phone | algo | apk | total |
|---|---|---|---|---|---|---|---|---|---|

## Hypotheses (not yet verified)
- Battery target: <= 3 % for a 45 + 30 minute tracked window.
- Detector start thresholds (>= 3 movements / 5 min, HR > 1.15 x median) are hypotheses until the Walch run.
