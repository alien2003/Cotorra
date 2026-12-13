# Cotorra — project rules

Smart alarm for Wear OS. The watch app is the product and works fully without a phone; the phone app is an optional
companion. Target device: OPPO Watch X3 (Wear OS 6, Snapdragon W5 Gen 1 plus a second RTOS chip, ColorOS Watch); the
owner's phone is an OPPO on Android 16/17. Current state and plan: `docs/STATUS.md` (read it first in a new session).
Decisions with reasons: `docs/adr/`. Platform facts with sources: `docs/research/platform-facts.md`.

## Language
- Everything in the repository is English: code, comments, docs, ADRs, commit messages, scripts.
- The only exception is the Argentine Spanish (es-AR, Rioplatense voseo) localization of both apps. There is no
  Russian anywhere in the repository or the apps (no localization, no README.ru.md); `tools/check-language.sh`
  enforces "no Cyrillic in any tracked file".
- Chat with the owner is in Russian.

## Working mode
- Autonomous until release 0.1.0: decide, record the decision and its reason in `docs/adr/`, track progress in
  `docs/STATUS.md`. Stop only where the owner's hands are needed (devices, signing key, secrets); batch those actions
  and give exact instructions (what to open, what to tap, how to tell it worked).
- A stage closes only with green CI and a STATUS.md entry: what was done, what was verified and how, what remains a
  hypothesis. Never mark as done what was not verified. Label hypotheses as hypotheses. Never weaken tests.
- Small meaningful commits (Conventional Commits). Facts about Android, Wear OS and libraries are checked against
  current official documentation (permissions, foreground service types, exact alarms, Data Layer, tiles, vibration in
  bedtime mode), never from memory.

## Product boundaries (decided, do not revisit)
- Alarms: any number; each has a time ("not later than"), repeat, wake-up method and window. Four methods: exact time;
  light sleep (wake as soon as sleep is light inside the window); gentle early (soft vibrations once a minute in the last
  minutes of the window, then the normal alarm); both (wait for light sleep, else gentle vibrations).
- At the end of the window the alarm ALWAYS rings, independent of sensors, the tracking service and the phone.
- Tracking uses only the watch's own sensors (accelerometer, heart rate). No Health Connect, no OHealth.
- Night log per tracked night: 10-second features, detector decisions, trigger moment and reason, morning rating. Raw
  accelerometer samples are never stored.
- No INTERNET permission (a test checks the merged manifest), no accounts, analytics, ads, vendor SDKs, hypnograms or
  sleep statistics. Not a medical device (stated in README and the app).
- Package `io.github.alien2003.cotorra`, same `applicationId` and signature for watch and phone. License Apache-2.0.
- UI: Wear Compose Material 3 / Material 3 with system colours, system components only. Changes apply immediately (no
  Save button). Plain words in the UI (no "REM", "arousal", "hybrid"). English default, es-AR second.

## Hard rules
1. Work in WSL Ubuntu only inside the Cotorra folder. Install or change nothing outside it; if unavoidable, stop and ask.
2. Toolchains only through mise (`.mise.toml`). Caches and state in `.tooling/` (git-ignored): Android SDK, Gradle home,
   Android user home, venv. Docker only with the owner's consent.
3. `../PulseStages` and `../NightBaseline` are read-only: change nothing, commit nothing, run no builds or writing
   commands there. Never open or copy their secrets or keys. Read-only reference copies live in `.tooling/ref/`.
4. adb: only the Windows `adb.exe` through WSL interop (`ADB_WIN`). Never `./gradlew installDebug` or
   `connectedAndroidTest` in WSL. Install with `"$ADB_WIN" -s <device> install -r --user 0 "$(wslpath -w <apk>)"`.
5. **Phone and watch only with permission.** Before EVERY adb access (install, logs, screenshots, even `getprop`) tell
   the owner exactly what will be done and how long it takes, and wait for explicit permission. Never open other apps.
   Leave no persistent changes; afterwards report and clean up.
6. The owner's health data and night logs never reach git, CI, build logs or release texts. Raw data only in the
   git-ignored `.data/`. The repository holds only synthetic data and aggregates without raw values.
7. Secrets and keys never reach git (signing key in `.secrets/`, ignored). Keys are new, never from other projects.
   Publish nothing outside the Cotorra repository: no issues elsewhere, no posts, no emails.
8. The owner's personal data (name, email, serial numbers, absolute paths with a user name) never reaches the repository
   or external requests. git identity: `alien2003@users.noreply.github.com`. `tools/check-leaks.sh` and
   `tools/check-language.sh` run before every commit (`tools/githooks/pre-commit`) and in CI.
9. Never mark unverified work as done; never weaken tests.
10. Check API facts against current official docs.

## Time budget: the owner's computer stays free
Locally only editing and short checks; everything heavy runs on GitHub Actions.
- **Forbidden locally:** emulators (no AVDs at all); screenshot and Robolectric tests; full `test`, `check`, `lint`,
  `detekt` over the project; `assembleRelease`; building APKs for devices (APKs come from CI artifacts); dataset
  downloads, threshold fitting, any Walch run; any command longer than 3 minutes (interrupt it and move it to CI).
- **Allowed locally:** `ktlintFormat`; compiling one module; one unit-test class of a pure JVM module; git, `gh`, the
  leak and language scripts; installing a ready APK on a device and reading logs (hard rule 5).
- After any local Gradle run: `./gradlew --stop`.
- CI loop: small commit -> push to a branch -> `gh run watch` -> on failure `gh run view --log-failed` and report
  artifacts -> fix. Batch related changes into one push; do not push faster than CI completes.
- CI jobs are parallel and independent (lint, unit, screenshots, e2e-wear, e2e-phone, algo, apk). Full run of a branch
  <= 15 min wall clock; every job `timeout-minutes` <= 30; a job steadily over 10 min is sharded or path-filtered.
  `concurrency` cancels superseded branch runs (never on `main`); docs-only changes skip heavy jobs; only `main` writes
  the Gradle cache; actions pinned by SHA; `permissions: contents: read` by default.
- Screenshots render only in CI (Robolectric native graphics, synthetic data), uploaded as artifacts; `docs/screenshots`
  is updated by a `workflow_dispatch` workflow that opens a PR.
- Keep the table of actual CI job times in `docs/STATUS.md`; if a run grows, bring it back into budget first.

## Workflows (ultracode)
Substantive tasks run as workflows (research with cross-verification, multi-angle design + adversarial review,
parallel modules, sweeping checks, the "fix until CI is green" loop, release audit). Not for small edits or anything
that needs the owner's answer. Saved workflows live in `.claude/workflows/` (no user-name paths, no owner data).
Every agent prompt states these rules explicitly:
1. The local time budget above applies to every agent: no local Gradle builds/tests, emulators or datasets; verification
   only through CI.
2. No agent touches the phone or watch or runs adb. Devices only from the main session (hard rule 5).
3. Code-editing agents work in isolated git worktrees under `.claude/worktrees/` (git-ignored). Only the final agent or
   the main session commits and pushes: one push per workflow.
4. Agents stay inside the Cotorra folder, never read `.secrets/` or `.data/` (except an explicitly assigned night-log
   analysis whose results stay in `.data/`), and publish nothing.
5. Every agent returns a structured result (schema) marking each item verified or hypothesis.
- At most 6 concurrent agents (`CLAUDE_CODE_WORKFLOW_MAX_CONCURRENT_AGENTS=6`); more than 10 agents only for sweeping
  checks and research. Try a new workflow on a small slice first. Mechanical stages use a smaller model.
- On a usage limit: record the state in STATUS.md and resume the workflow after the reset.

## Reuse from past projects
See `../NightBaseline/docs/research/pulsestages-reuse.md` (read from its `origin/main`). Take: mise, editorconfig,
Gradle wrapper, version catalog, detekt, ktlint; CI, APK build, release, version and changelog scripts, dependabot,
network retries; module-graph and core-purity checks, `algo-cli`; `Stats`, `SignalFilters`; the personal range
"median ± MAD·1.4826"; `tools/train` (Walch download, accelerometer reading, resampling, LOSO, pre-registration);
synthetic generators, property tests, manifest and release-APK tests, en/es-AR parity; synthetic screenshots, demo data
in debug only; device-run scripts via `adb.exe`; Obtainium button for the phone APK.
Do not take: sleep-stage models, the Health Connect layer, OHealth logic, Sleep as Android integration, ColorOS styling
and the NightBaseline interaction framework, WorkManager as the alarm trigger.

## Modules
`:core-algo` (pure JVM: detector, schedule, next ring time with time zones and DST), `:algo-cli`, `:core-data` (alarm
model and serialization shared by both apps), `:wear`, `:phone`. Changes to the module set go through an ADR.

## Environment
- `mise exec -- <cmd>` provides Java 17, the Android SDK in `.tooling/android-sdk`, `GRADLE_USER_HOME`,
  `ADB_WIN=adb.exe`, `ANDROID_USER_HOME`.
- Repository: github.com/alien2003/Cotorra (public from the first commit).
