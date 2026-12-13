# ADR 0002: Module graph

Date: 2026-12-13. Status: accepted.

## Decision
| Module | Kind | Contents | May depend on |
|---|---|---|---|
| `:core-data` | pure Kotlin/JVM | Alarm model (time, repeat, method, window), settings model, sync and night-log formats with `schemaVersion`, kotlinx-serialization | nothing |
| `:core-algo` | pure Kotlin/JVM | Next ring time (time zones, DST), wake-up window planning, detector (features, personal thresholds), `Stats`, `SignalFilters`, synthetic nights | `:core-data` |
| `:algo-cli` | JVM application | Offline runs of the detector over synthetic nights, Walch-derived feature files and night logs | `:core-algo`, `:core-data` |
| `:wear` | Android app (Wear OS) | The product: UI, alarm scheduling and ringing, tracking service, tile, complication, Data Layer | `:core-algo`, `:core-data` |
| `:phone` | Android app (phone) | Companion: list/edit, sync, `setAlarmClock`, AlarmClock intents, backup ring, bedtime check, night-log transfer | `:core-algo`, `:core-data` |
| `:spike-wear` | Android app (Wear OS), never released | X3 spike (stage 1): sensor rates, FGS lifetime, vibration, Data Layer probe. Own applicationId `io.github.alien2003.cotorra.spike` | nothing |
| `:spike-phone` | Android app (phone), never released | Phone side of the Data Layer probe; same applicationId as `:spike-wear` | nothing |

- `:core-data` and `:core-algo` stay pure JVM: no Android plugin and no `androidx.*`, `com.android.*`,
  `com.google.android.*` on their runtime classpath. Their tests are plain JUnit and fast.
- The root `verifyModuleGraph` task fails the build on any edge not listed above and on an Android plugin in a pure
  module; each pure module has `verifyPureJvmRuntimeClasspath`. Both run before the module tests in CI. Pattern taken
  from NightBaseline/PulseStages.
- `:core-data` is the shared language of the two apps: the same serialized alarm list is stored on the watch and sent
  through the Data Layer, so both apps decode it with one code path.

## Consequences
- Scheduling and detector logic are testable without Robolectric; Android modules only wire platform APIs.
- The spike never ships and cannot clash with the real app's data or alarms.

## Alternatives
- Alarm model inside `:core-algo`: rejected, the phone needs the model and its serialization without caring about the
  detector, and the night-log format is data, not algorithm.
- Spike as a build flavour of `:wear`: rejected, it would share the applicationId and could leave state behind.
