# Status

Read this first in a new session. Rules: `CLAUDE.md`. Decisions: `docs/adr/`.

## Stages

| # | Stage | State |
|---|---|---|
| 0 | Skeleton: mise, repository, CI (section "Time budget" of CLAUDE.md) on empty modules, green run within budget | done 2026-12-13 |
| 1 | X3 spike: minimal watch app from CI; FGS overnight, sensor rates, vibration through bedtime/DND, Data Layer, battery -> `docs/research/x3-spike.md` | protocol written, apps in progress |
| 2 | Core: alarm model, next ring time, detector, synthetic data, `algo-cli`, pre-registration and Walch run in CI, `ALGORITHM.md` | design in review |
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

## Owner actions
- 2026-12-13: public repository approved. Watch paired for wireless debugging from Windows; connect address still
  needed (asked when the spike APK is ready).

## CI job times (wall clock)

| Date | Run | lint | unit | screenshots | e2e-wear | e2e-phone | algo | apk | total |
|---|---|---|---|---|---|---|---|---|---|
| 2026-12-13 | 49048078291 (cold caches) | 1:30 | 1:24-2:16 | - | 2:08 | 3:00 | - | 2:32 | 5:35 |

## Hypotheses (not yet verified)
- Battery target: <= 3 % for a 45 + 30 minute tracked window.
- Detector start thresholds (>= 3 movements / 5 min, HR > 1.15 x median) are hypotheses until the Walch run.
