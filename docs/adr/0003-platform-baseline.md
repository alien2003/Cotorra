# ADR 0003: Platform baseline

Date: 2026-12-13. Status: accepted. Facts and sources: `docs/research/platform-facts.md`.

## Decision
- **SDK levels.** targetSdk 36 (Wear OS 6 = Android 16). compileSdk 37.0 (platform already used by past projects;
  avoids AAR metadata failures of newer AndroidX artifacts). Watch minSdk 34 (Wear OS 5): the owner's X3 is on Wear
  OS 6, and one older level keeps the app usable on common watches while limiting permission branches to
  `BODY_SENSORS` (34-35) versus `health.READ_HEART_RATE` (36+). Phone minSdk 31 (Android 12, exact-alarm permission
  model).
- **JDK 21** for the build and the tests: Robolectric 4.18.1 runs SDK 36 only on Java 21.
- **Wear UI stack:** Wear Compose 1.7.2 (stable; 1.8 alphas raise compileSdk), classic Tiles 1.6.2 with ProtoLayout
  Material 3 1.4.2, `watchface-complications-data-source-ktx` 1.3.0, `wear-ongoing` 1.1.1. No Horologist (no
  release targets Wear Compose 1.7). No dependency injection framework and no KSP: the apps are small, manual wiring
  keeps the build fast.
- **One applicationId** `io.github.alien2003.cotorra` and one signing key for watch and phone: the Data Layer only
  connects apps with the same package and signature. Namespaces differ (`...cotorra.wear`, `...cotorra.phone`).
- **No network:** `INTERNET` and `ACCESS_NETWORK_STATE` are removed with `tools:node="remove"` in both manifests,
  checked by `ManifestTest` (Robolectric, merged debug manifest) and by the CI `apk` job (debug APKs with aapt2,
  merged release manifests).
- **Exact alarms:** `USE_EXACT_ALARM` (granted at install, not revocable, allowed for alarm-clock apps), with
  `canScheduleExactAlarms()` checked before every `setAlarmClock`. Re-registration on boot (including locked boot with
  device-protected storage), package replace, time and time-zone change. Details in stage 3.
- **Ringing path on the watch:** full-screen intents are not supported on Wear OS and background activity launch from
  an alarm `PendingIntent` is denied, so the alarm receiver starts a foreground service (`systemExempted`, allowed by the
  exact-alarm permission) that posts a `CATEGORY_ALARM` notification with an Ongoing Activity and vibrates with
  `USAGE_ALARM`. Whether the ringing activity can be brought to the front on the X3 is a spike question
  (`docs/research/x3-spike.md`). Hypothesis until verified on the device.
- **Night tracking:** a `health`-type foreground service. Accelerometer through `SensorManager` with batching; heart
  rate source chosen by the spike.

## Consequences
- Two minSdk levels to test; the permission split is isolated in one place per app.
- The ringing path does not depend on activity launch privileges; the spike decides whether the screen can turn on by
  itself.

## Alternatives
- minSdk 36 on the watch: simplest, but excludes most watches for no product gain. Rejected.
- Hilt + KSP as in NightBaseline: rejected for build time and complexity.
