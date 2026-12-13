# ADR 0005: Alarm model and schedule

Date: 2026-12-13. Status: accepted (design; implementation in stage 2, platform wiring in stage 3).

Scope: the persisted alarm model and settings (`:core-data`), and the pure schedule logic in `:core-algo`
(`io.github.alien2003.cotorra.algo.schedule`): which occurrence of which alarm comes next, its deadline, window and
tracking start in a given time zone, and what happens on DST, time-zone and manual clock changes. The Android side
(registering `setAlarmClock`, receivers for boot / time / time-zone change) only calls these functions; it holds no
schedule logic of its own (stage 3).

Tags used below: **[owner]** a product fact decided by the owner (CLAUDE.md, stage-2 task); **[decision]** decided
here, with the reason; **[start value]** a number chosen now that may change without a new ADR (recorded in
STATUS.md when it does); **[verified source]** a checked fact; **[hypothesis]** not verified.

## 1. Terms

| Term | Meaning |
|---|---|
| deadline | The alarm's time, read as "not later than". Local wall-clock time `hour:minute` on a local date. **[owner]** |
| window | `[deadline - windowMinutes, deadline)` in real elapsed time (instants), 15 / 30 / 45 min. Smart methods may ring inside it. **[owner]** |
| window start | `deadline - windowMinutes` (instant arithmetic, not wall-clock arithmetic). |
| tracking start | `windowStart - 45 min` (instant arithmetic): sensors start here; the 45 min before the window are the calibration segment (ADR 0006). **[owner]** |
| occurrence | One concrete ring of an alarm, identified by `(alarmId, date)`, where `date` is the **local date of the deadline**. |
| handled | An occurrence that is finished: dismissed after ringing, skipped, marked missed, ended `UNANSWERED` (5), or cancelled by the user ("I'm awake", disable, delete). An edit never handles an occurrence (5). A handled occurrence never rings again. |
| ring | The full alarm (strong vibration, optional sound) shown by the ringing service. Gentle pulses (ADR 0006) are not a ring. |

## 2. Data model (`:core-data`, kotlinx-serialization, `Schema.json`)

All documents carry `schemaVersion` (`Schema.VERSION`, currently 1). Unknown keys are ignored, defaults are written
(existing `Schema.json`). Instants are serialized as epoch milliseconds (`Long`, UTC); local dates as ISO
`yyyy-MM-dd` strings; days of week as ISO numbers 1 (Monday) .. 7 (Sunday).

### 2.1 `Alarm`

| Field | Type | Default (new alarm) | Rules |
|---|---|---|---|
| `id` | `String` | random UUID v4, lowercase, generated on the device that creates the alarm | Immutable. Unique across devices (UUID). **[decision]** no central counter is possible between watch and phone. |
| `hour` | `Int` | 7 (first alarm only, then from the user's pick) | 0..23 |
| `minute` | `Int` | 0 | 0..59 |
| `repeatDays` | `List<Int>` | from template (2.3) | Sorted, unique, each 1..7. Empty = once. See 3. |
| `method` | `WakeMethod` | from template | `EXACT`, `LIGHT_SLEEP`, `GENTLE`, `BOTH` **[owner]** |
| `windowMinutes` | `Int` | from template | One of 15, 30, 45. Kept (not reset) when the method is `EXACT`, so switching back restores it; ignored by the schedule for `EXACT`. UI: the window picker is hidden when `method = EXACT` **[owner]** (stage-3 screenshot test of the EXACT edit screen, STATUS.md). |
| `sound` | `Boolean` | from template | Strong vibration always; sound only when true. **[owner]** |
| `soundUri` | `String?` | from template | `null` = the system default alarm sound with the bundled fallback (platform-facts section 4). Only meaningful when `sound`. |
| `enabled` | `Boolean` | `true` | |
| `onceDate` | `String?` (local date) | set on save | Only for once-alarms: the local date of the pinned occurrence (3.2). `null` for repeating alarms. |
| `skipDate` | `String?` (local date) | `null` | Skip once (4). |
| `createdAt` | `Long` | now | Epoch ms, never changed. |
| `lastModifiedAt` | `Long` | now | Epoch ms. Set on every user change to `max(now, previous + 1)` so it strictly grows on one device even if the clock went back. Used for sync (2.5). |
| `modifiedBy` | `DeviceRole` | `WATCH` or `PHONE` | Device of the last change; tie-breaker in sync. |
| `deleted` | `Boolean` | `false` | Tombstone for sync; a deleted alarm is never scheduled. Tombstones are purged 30 days **[start value]** after `lastModifiedAt`. |

No label field in v1 **[decision]**: not among the owner's product facts; a later field is a compatible addition
(unknown keys are ignored by older readers).

Validation (`Alarm.validate(): List<String>`, used by the decoder and by tests): ranges above, `windowMinutes` in
{15, 30, 45}, `onceDate != null` iff `repeatDays` is empty and the alarm is enabled, `skipDate == null` for once-alarms.
A document with an invalid alarm keeps the valid alarms and reports the invalid one (never crash, never drop silently:
the error is logged and shown as "1 alarm could not be read").

### 2.2 `Settings` (one per installation, synced)

| Field | Type | Default | Notes |
|---|---|---|---|
| `snoozeMinutes` | `Int` | 10 **[start value]** | One of 5, 10, 15, 20. **[owner]** "snooze length setting" |
| `sensitivity` | `Sensitivity` | `NORMAL` | `LOW`, `NORMAL`, `HIGH` (ADR 0006, section 5). **[owner]** |
| `ringTimeoutMinutes` | `Int` | 10 **[start value]** | An unattended ring auto-snoozes after this long; after 3 **[start value]** auto-snoozes in a row, counted only from the first ring at or after the deadline, it stops and the occurrence is handled with outcome `UNANSWERED` (rules in section 5: an auto-snooze never moves or cancels the deadline ring). **[decision]** a ring that never stops drains the battery of a watch lying on a table. |
| `template` | `AlarmTemplate` | see 2.3 | |
| `lastCreatedAlarmId` | `String?` | `null` | Id of the most recently created alarm (2.3). |
| `lastModifiedAt`, `modifiedBy` | as in `Alarm` | | Sync of the whole settings object. |

### 2.3 New alarm template **[owner]**

"A new alarm copies all fields except time from the last created one." `AlarmTemplate` = `repeatDays`, `method`,
`windowMinutes`, `sound`, `soundUri`. **[decision]** "the last created one" is read as that alarm **as it is now**:
- On creation, `Settings.lastCreatedAlarmId` = the new alarm's id and `Settings.template` = its template fields.
- On every edit of the alarm with id `lastCreatedAlarmId`, `Settings.template` is updated to its current template
  fields (edits of other alarms do not touch it).
- On deletion of that alarm, `Settings.template` keeps its last values (`lastCreatedAlarmId` stays as it is and
  simply no longer resolves), so the template survives deletion.
- A new alarm copies the current template fields of the alarm `lastCreatedAlarmId` if it exists and is not deleted,
  else `Settings.template`. (Both give the same result while the template is kept in step; the lookup is a guard
  against a missed update, e.g. after sync.)

A new alarm gets: fresh `id`, the user's time, the template fields, `enabled = true`, `skipDate = null`, new
timestamps.

Template of a fresh installation **[decision]**: `repeatDays = []` (once), `method = EXACT`, `windowMinutes = 30`,
`sound = false`, `soundUri = null`. Reason: EXACT works without sensor permissions, so the first alarm works before
any permission dialog; the smart methods are a deliberate choice.

### 2.4 Runtime state (watch-local, not part of the user's alarm document)

`OccurrenceState` per alarm id, persisted in device-protected storage (platform-facts section 1, direct boot):

| Field | Type | Meaning |
|---|---|---|
| `armedSince` | `Long` (epoch ms) | Set to now when the alarm is created, enabled, or its `hour`, `minute` or `repeatDays` change. Occurrences with `deadline <= armedSince` never ring. Clock moved back: on `TIME_SET` and at boot, if `now < armedSince`, then `armedSince = now` (`lastHandledDate` is kept, so a handled date still cannot ring twice) **[decision]**: otherwise an RTC reset or a manual mistake that puts the clock days back would silently suppress every occurrence until the clock catches up. |
| `lastHandledDate` | `String?` (local date) | Latest handled occurrence date. Only occurrences with `date > lastHandledDate` are candidates. |
| `active` | `ActiveOccurrence?` | The occurrence currently tracked / in its window / ringing / snoozed: `date`, `phase` (`TRACKING`, `RINGING`, `SNOOZED`), `snoozeUntil`, `autoSnoozes`, `ringStartedAt` (start of the current ring; a `RINGING` without it, past its ring timeout, or carried over a process start is a dead ring and never blocks a ring entry point), `manualSnooze` (the snooze end replaces the deadline alarm, section 5). |

Sync of runtime state to the phone (backup ring) is stage 5 and needs its own ADR.

### 2.5 Sync rule (for stage 5, fixed now so the fields exist)

Per alarm, last writer wins on the whole record: the record with the larger `lastModifiedAt` wins; equal values ->
`WATCH` wins **[decision]** (the watch is the product). Tombstones take part like any record. Settings likewise as one
record. Clock skew between watch and phone can make an older edit win **[hypothesis]**: acceptable for a single owner;
both devices normally take time from the phone's network time.

### 2.6 Documents

`AlarmList` = `{ "schemaVersion": 1, "alarms": [Alarm...], "settings": Settings }`. One document is stored on the
watch and is the sync payload (ADR 0002). Example:

```json
{"schemaVersion":1,
 "alarms":[{"id":"3f0c...","hour":7,"minute":0,"repeatDays":[1,2,3,4,5],"method":"BOTH","windowMinutes":30,
            "sound":false,"soundUri":null,"enabled":true,"onceDate":null,"skipDate":null,
            "createdAt":1765600000000,"lastModifiedAt":1765600000000,"modifiedBy":"WATCH","deleted":false}],
 "settings":{"snoozeMinutes":10,"sensitivity":"NORMAL","ringTimeoutMinutes":10,
             "template":{"repeatDays":[1,2,3,4,5],"method":"BOTH","windowMinutes":30,"sound":false,"soundUri":null},
             "lastCreatedAlarmId":"3f0c...",
             "lastModifiedAt":1765600000000,"modifiedBy":"WATCH"}}
```

## 3. Repeat semantics **[owner]** + **[decision]**

### 3.1 Kinds
`RepeatKind` is derived from `repeatDays`, never stored: `[]` = ONCE; `[1,2,3,4,5]` = WEEKDAYS (Monday to Friday,
independent of locale **[decision]**); all seven = EVERY_DAY; anything else = CUSTOM. The UI offers the four kinds;
choosing CUSTOM with exactly the weekdays shows as WEEKDAYS (same stored value).

The day of week always refers to the **local date of the deadline**, never of the window or tracking start. A Monday
00:10 alarm with a 30-min window tracks from Sunday 22:55.

### 3.2 Once-alarms
When a once-alarm is saved enabled (created, enabled, or time changed), `onceDate` is pinned to the date of the first
deadline after now (3.3 resolution in the current zone). After that occurrence is handled the alarm is disabled
(`enabled = false`, `onceDate = null`). Pinning makes the target date explicit and syncable and stops a once-alarm
from drifting to "tomorrow" after the watch was off. **[decision]**

### 3.3 Resolving a local deadline to an instant (`ZoneId`) **[decision]**
Alarms keep **local wall-clock time**: 07:00 means 07:00 in whatever zone the watch is in on that date.
`deadlineInstant(date, hour, minute, zone)`:

- normal: the unique instant whose local time is `date hour:minute`;
- **DST overlap** (the local time exists twice): the **earlier** instant (earlier offset). Reason: "not later than".
  The occurrence rings once, never at both instants. (This equals `ZonedDateTime.of`'s default.) Exception: if the
  earlier instant is `<= armedSince` and the later instant is `> armedSince` (the alarm was set or enabled during the
  second pass of the repeated hour, e.g. at 01:20 second offset for 01:30), the **later** instant is used for that
  date; it still rings only once. Otherwise an alarm set 10 minutes ahead would move to the next allowed day.
- **DST gap** (the local time does not exist) of at most 3 h **[decision]**: the **instant of the transition** (the
  first instant after the gap, for example 03:00 new offset for 02:30 in a 02:00 -> 03:00 gap). Reason: it is the
  latest instant whose wall clock is not later than the requested time. Note: `ZonedDateTime.of` would give 03:30
  (shift by the gap length), which is later than the deadline; the implementation must handle gaps explicitly via
  `ZoneRules.getTransition`.
- **Gap longer than 3 h** (a skipped local day, e.g. `Pacific/Apia` 2011-12-30, where 2011-12-29 24:00 is followed by
  2011-12-31 00:00): the local date has **no occurrence** for that time and is skipped as if not allowed by
  `repeatDays` (a once-alarm pinned to it moves to the next date). Reason: the transition instant would be local
  midnight of the next date, a full ring hours before the next date's own deadline. Real DST gaps are 30 min to 2 h;
  only date-line changes exceed 3 h **[hypothesis, from the zones listed in 8]**.

All further times are instant arithmetic: `windowStart = deadline - windowMinutes`, `trackingStart = windowStart -
45 min`. The window therefore always lasts its full length in real minutes, even across a DST change.

Time-zone rules: the JVM tzdb in tests and the device tzdb at runtime may differ by version **[hypothesis]**; tests
use fixed historical and future transitions that both contain (section 8).

## 4. Skip once **[owner]**

- Repeating alarm: "Skip once" sets `skipDate` = date of the next candidate occurrence at the moment of the action
  (if an occurrence is active, that one). The skipped occurrence is handled (`lastHandledDate = skipDate`) and never
  tracked or rung. "Undo skip" before its deadline clears `skipDate` and restores `lastHandledDate` to its previous
  value (kept in memory of the action; if unavailable, the day before `skipDate`). `skipDate` is cleared automatically
  once the next candidate is after it.
- Once-alarm: there is no skip; the action is "turn off" (`enabled = false`).
- Editing `hour`, `minute` or `repeatDays` clears `skipDate` (an edit is a new intent); editing method, window or
  sound keeps it.
- Skipping an occurrence whose tracking already runs stops tracking; its night log ends with outcome `SKIPPED`.

## 5. Snooze, dismiss, ring timeout

- Dismiss: the occurrence is handled. All its pending system alarms (deadline, snooze, gentle) are cancelled.
- Manual snooze (user action): the next ring is at `now + snoozeMinutes`, registered with `setAlarmClock`; it replaces
  the deadline alarm of that occurrence. Snooze may pass the deadline (user's choice). No limit on manual snoozes.
  **[decision]**
- The deadline alarm of an occurrence stays registered until the user dismisses or manually snoozes a ring of that
  occurrence, even after a smart ring started: if the ringing service dies, the deadline still rings. **[decision]**
- Unattended ring (auto-snooze, not a user action) **[owner]** "always rings at the end of the window":
  - it stops after `ringTimeoutMinutes` and rings again at `min(now + snoozeMinutes, deadline)`;
  - it never replaces or cancels the deadline alarm; an auto-snooze ring that falls on the deadline is the deadline
    ring (one ring);
  - the auto-snooze counter starts only at the first ring at or after the deadline; after 3 auto-snoozes counted
    from there the ring stops with outcome `UNANSWERED` (2.2). So `UNANSWERED` can never happen before the deadline
    has rung. Example: window 45, snooze 5, timeout 10, smart ring 06:15 unattended -> rings 06:15-06:25,
    06:30-06:40, 06:45-06:55, 07:00 (deadline, counter starts) -07:10, 07:15-07:25, 07:30-07:40, 07:45-07:55, then
    `UNANSWERED`.
- Ring entry points (deadline, snooze end, smart decision, late ring) all go through one function that, under one lock
  on the occurrence state, first checks that the occurrence is not handled and not already `RINGING`. The deadline
  alarm firing while the same occurrence is `RINGING` is a no-op: no restart, no reset of the ring timeout or of
  `autoSnoozes` (ADR 0006, section 9). **[decision]**
- "I'm awake" during gentle pulses (ADR 0006) = dismiss: the occurrence is handled and the deadline ring is cancelled.
  This is the only way, besides dismiss, manual snooze, skip, disable and delete, that the deadline ring of an
  occurrence does not happen at its deadline; all are user actions. Sensors can never cancel a deadline ring.
  **[owner]**
- Edit during an active occurrence **[decision]** (an edit never handles an occurrence):
  - `sound` / `soundUri`: nothing changes except the sound of the coming ring.
  - `method` or `windowMinutes`: the deadline is kept. The occurrence's tracking stops (`TRACKING_STOP` reason
    `EDIT`; its night log ends with outcome `RESCHEDULED`) and the occurrence is re-planned per 6.2 with
    `L = deadline - now` and a new night log.
  - `hour`, `minute` or `repeatDays`: the alarm is re-armed (`armedSince = now`, `skipDate` cleared, section 4); the
    active occurrence ends as above with `RESCHEDULED` and the candidate is recomputed (6.1). The old deadline is
    replaced by the new time the user chose (a user action), never silently dropped.

## 6. Next-ring computation (pure functions in `:core-algo`)

```
data class Occurrence(
    val alarmId: String, val date: LocalDate,
    val deadline: Instant, val windowStart: Instant, val trackingStart: Instant,
    val plan: TrackingPlan,        // FULL, SHORT_CALIBRATION, NONE (6.2)
    val effectiveMethod: WakeMethod // plan NONE: EXACT, or GENTLE (pulses only, no sensors) for GENTLE/BOTH (6.2)
)
fun candidate(alarm: Alarm, state: OccurrenceState, zone: ZoneId): Occurrence?          // earliest unhandled
fun next(alarms, states, now: Instant, zone: ZoneId): ScheduleResult                     // what to do now
```

### 6.1 Candidate occurrence
For an enabled, non-deleted alarm: iterate local dates `d` upward from the start date
`s = max(localDate(armedSince, zone) - 1 day, lastHandledDate + 1 day)` (at most 16 dates; more means a bug) and
return the first `d` with:
`d > lastHandledDate` (if set), `d` allowed by `repeatDays` (or `d == onceDate` for once-alarms), `d != skipDate`, and
`deadlineInstant(d) > armedSince`. Window and tracking start follow 3.3 (`EXACT`: `windowStart = trackingStart =
deadline`).

Search overrun **[decision]**: in tests, more than 16 dates throws. In production, `next(...)` catches the failure per
alarm, logs it, extends the search for that alarm to 400 days, and if still nothing is found shows "Alarm 07:00 could
not be scheduled" and continues with the other alarms. A defect in one alarm must never stop scheduling of the others.

`next(...)` then classifies each candidate against `now`:
- `deadline > now`: **upcoming**. The Android side registers `setAlarmClock(deadline)` and, for smart methods, an exact
  alarm at `max(trackingStart, now)` that starts tracking; for `GENTLE` / `BOTH` also one
  `setExactAndAllowWhileIdle` alarm at `deadline - G` that starts the pulse player if it is not already running, so
  the pulses do not depend on the tracking service (ADR 0006, sections 8 and 10). While an occurrence is tracking, a
  watchdog exact alarm about every 5 min restarts the tracking service if it died (ADR 0006, section 10).
- `deadline <= now`, not handled: **overdue**, see 6.3.

### 6.2 Alarm saved less than `window + 45 min` before its deadline
Let `L = deadline - now` when the occurrence is first planned (save, enable, boot, clock change), `W` the window:

| L | Plan | Behaviour |
|---|---|---|
| `L >= W + 45 min` | `FULL` | Normal. |
| `W + 10 min <= L < W + 45 min` | `SHORT_CALIBRATION` | Tracking starts immediately; the window is unchanged; the calibration segment is what remains before the window (10 to 45 min). |
| `L < W + 10 min` | `NONE` | No sensors for this occurrence; it rings at the deadline. `LIGHT_SLEEP`: behaves as `EXACT`. `GENTLE` / `BOTH`: if `L >= G` (gentle length, ADR 0006 section 8) the gentle pulses are kept from `deadline - G` (no deep extension, no response ring; `effectiveMethod = GENTLE`), else `EXACT`. The UI says "Too close to track sleep: rings at 07:00". The next occurrences of a repeating alarm are normal. |

10 min = the detector's minimum calibration length (ADR 0006, section 4) **[start value]**. Reason: the window is the
owner's promise ("not later than", "inside the window"); shortening the calibration is better than shifting the
window, and too little calibration must not produce a smart decision.

The plan is fixed once tracking of the occurrence has started **[decision]**. Only a `TIME_SET` / `TIMEZONE_CHANGED`
that moves the deadline (row "active" of 6.3) or a method / window edit (section 5) re-plans it. An app start, a
service restart or a boot during tracking resumes the occurrence with its plan (ADR 0006, section 10); it is not a new
"first planning".

### 6.3 Overdue occurrences, boot, clock and time-zone changes **[decision]**
Triggers for recomputation: app start, boot (`LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED`), `MY_PACKAGE_REPLACED`,
`ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` (only where `SCHEDULE_EXACT_ALARM` is declared), `TIME_SET`,
`TIMEZONE_CHANGED`, any edit, every handled occurrence. Which events really remove registered alarms
(platform-facts section 1, **[verified]** against developer.android.com and AOSP `AlarmManagerService`): reboot and
power-off clear all alarms; a force-stop removes all of the app's alarms, and from Android 15 the first launch after a
force-stop delivers `BOOT_COMPLETED`; revoking `SCHEDULE_EXACT_ALARM` deletes exact alarms and kills the app (the
grant broadcast is sent on grant only; `USE_EXACT_ALARM` is not revocable); an app update keeps alarms while the app
still holds an exact-alarm permission, re-registration on `MY_PACKAGE_REPLACED` is a guard. Re-registration is
idempotent (same `PendingIntent` replaces). Each recomputes all candidates from the stored model and
state with the **current** zone (alarms keep wall-clock time, so after a zone change 07:00 means 07:00 local).

| Situation | Rule |
|---|---|
| Overdue after a **clock or zone change** while the device was running (the candidate was upcoming before the change), `now - deadline <= 60 min` **[start value]** | Ring now (`LATE_RING`, method EXACT). It would have rung; a late ring is better than none for a sleeping person. |
| Overdue at **boot / app start** (device was off or the app dead at the deadline), `now - deadline <= 60 min` **[start value]** | Ring now (`LATE_RING`). |
| Either case, more than 60 min late | No ring; notification "Missed alarm 07:00"; the occurrence is handled with outcome `MISSED`. Example: flight Los Angeles -> London, landing 13:00 London: the 07:00 occurrence is 6 h past and is `MISSED`, not rung. |
| Several overdue dates of one alarm (e.g. clock moved forward 3 days, or off for days) | All overdue dates are handled; at most one ring (or one missed notice) per alarm per recomputation. |
| Clock or zone change while the occurrence is **active** (tracking) and the new `deadline > now` | Same occurrence `(alarmId, date)`, instants recomputed. If `now < new trackingStart` tracking stops (night log outcome `RESCHEDULED`) and restarts at the new tracking start. Otherwise tracking continues; the window / gentle phase use the new instants; the night log records a `CLOCK_CHANGE` event. Plan rules of 6.2 apply to a recomputed occurrence whose deadline moved (it can become `SHORT_CALIBRATION` or `NONE`). |
| Clock set **back** after an occurrence was handled | `lastHandledDate` prevents a second ring of the same date. An occurrence rings at most once. |

Detection of "running before the change" uses the persisted `active` / last scheduled instant, not wall-clock
arithmetic.

### 6.4 Several alarms whose windows overlap **[decision]**
- Every enabled alarm has its own deadline ring; overlap never removes a deadline.
- One tracking session serves all overlapping occurrences: sensors start at the earliest `trackingStart` and stop after
  the last of them is handled. Each occurrence has its own calibration segment (its own 45 min before its own window,
  from the shared epoch stream) and its own method state machine (ADR 0006, section 9). One night log per occurrence.
- Order: occurrences sort by `(deadline, createdAt, id)`.
- Deadlines that are equal instants ring as one ring listing both alarms; one dismiss handles both.
- A deadline of another occurrence that falls inside a ring joins it (the ringing screen lists it; dismiss handles
  every occurrence in the ring).
- While any occurrence is `RINGING` or `SNOOZED`, every other occurrence that is inside its window (or enters it
  during that time) behaves as `EXACT` for the rest of its window (reason `USER_AWAKE`): the person is awake or being
  woken, and a smart trigger would only fire on the movement of the ring, the snooze or getting up. The same holds
  after the ring is dismissed for every occurrence already inside its window then. Their deadlines still ring
  unless the user dismisses them from the list. An occurrence whose window starts after the first ring was dismissed
  is tracked normally.
- Only one gentle-pulse sequence runs at a time: the occurrence with the earliest deadline owns it; another
  occurrence's gentle phase starts when the first is handled.

## 7. Consequences
- The schedule is a pure function of (alarms, runtime state, now, zone): testable without Android, deterministic.
- Platform code (stage 3) only maps `ScheduleResult` to `setAlarmClock` / exact alarms and reacts to broadcasts.
- `setAlarmClock` takes an epoch-millisecond trigger time; DST and zone handling therefore all happen here, and a
  re-registration is needed on `TIME_SET` and `TIMEZONE_CHANGED` (ADR 0003).

## 8. Invariants to property-test (`:core-algo` tests, 200 seeds each, no library)

Generators: random alarms (all fields), random `now` between 2020 and 2035, zones from the list
`UTC, Europe/Madrid, America/New_York, America/Argentina/Buenos_Aires, America/Sao_Paulo (historic midnight DST),
Australia/Lord_Howe (30-min DST), Asia/Kathmandu (+05:45), Europe/Dublin (negative DST in tzdb), Pacific/Apia
(skipped day 2011-12-30)`, plus targeted `now` values within +-2 days of each transition.

1. **Future**: an upcoming candidate has `deadline > max(now, armedSince)`.
2. **Wall clock**: `deadline` in the zone has local time `hour:minute`, except in a gap of at most 3 h, where it
   equals the transition instant and the requested time lies inside the gap; a date whose time lies in a gap longer
   than 3 h is never a candidate.
3. **Overlap**: when the local time is ambiguous, the deadline is the earlier of the two instants, unless the earlier
   instant is `<= armedSince` and the later one `> armedSince`, in which case it is the later one; never both.
4. **Repeat**: the deadline's local day of week is in `repeatDays`; for once-alarms the date is `onceDate`.
5. **Minimality**: no allowed, unhandled, unskipped date between `armedSince` and the candidate has a deadline in
   `(armedSince, candidate.deadline)`.
6. **Bound**: a repeating candidate's date lies within 8 local days of the start date `s` of 6.1 (9 in
   `Pacific/Apia`). Overdue dates are handled one by one (6.3), so a long-off device never needs a longer search.
7. **Window**: `deadline - windowStart == windowMinutes` and `windowStart - trackingStart == 45 min` as `Duration`s
   (EXACT: all three equal); `trackingStart < windowStart < deadline` for smart methods.
8. **Plan**: the plan of 6.2 matches `deadline - now` exactly at the boundaries (`W + 45`, `W + 10` minutes).
9. **Skip**: with `skipDate = d` the candidate equals the candidate computed with `lastHandledDate = d`.
10. **At most once**: for any sequence of clock changes (forward, back, zone changes) applied to a handled occurrence,
    it is never returned again.
11. **Monotonic**: with unchanged model and state, `candidate.deadline` does not depend on `now`, and handling the
    candidate always yields a later deadline.
12. **Zone change**: after a zone change the candidate's local time in the new zone is `hour:minute` (rule 2).
13. **Purity**: results are identical under three different JVM default time zones and locales (`TimeZone.setDefault`
    in the test) and across repeated calls.
14. **Overlap ordering**: `next` returns occurrences sorted by `(deadline, createdAt, id)`; equal deadlines merge.
15. **Smart never late**: for any detector decision sequence (ADR 0006), with injected delivery lateness of 0 to
    120 s, every acted-on detector action has wall time `< deadline` (later actions are dropped,
    `LATE_DECISION_DROPPED`), and a deadline ring exists for every unhandled occurrence.
16. **Serialization**: encode/decode round trip is identity; a document with an unknown field decodes; a document
    with one invalid alarm decodes the others; `lastModifiedAt` strictly grows on every edit.
17. **Template**: a new alarm equals the **current** state of the last created alarm (or `Settings.template` if it
    was deleted) on all template fields, also after that alarm was edited, and differs only in id, time and
    timestamps.
18. **Always rings at the deadline**: for any unattended sequence (no user action) starting from a smart ring, a
    snooze end or nothing, with any `snoozeMinutes`, `ringTimeoutMinutes` and window, a ring is active at the deadline
    instant, and `UNANSWERED` is only reached after it.
19. **Clock back**: with the clock moved back 2 days before `armedSince`, the next allowed date after
    `lastHandledDate` still rings, and no handled date rings again.

Plus fixed-example tests for each row of the tables in 6.2 and 6.3, and: an eastward flight across many hours
(Los Angeles -> London, `MISSED`, no ring); a manual forward clock jump of 3 h (`MISSED` when more than 60 min past);
an alarm set at 01:20 (second offset) for 01:30 in the repeated hour of `America/New_York` (rings at the later
01:30, once); `Pacific/Apia` 2011-12-30 07:00 (no ring at 2011-12-31 00:00; the 2011-12-31 occurrence rings at
07:00); a search overrun in production mode (other alarms still scheduled); edits of sound, method and time during
tracking (section 5).

## 9. Alternatives
- Store the deadline as an instant (UTC): rejected, alarms must follow the local clock after travel and DST.
- `ZonedDateTime.of` gap behaviour (shift forward): rejected, it rings after the requested "not later than" time.
- Per-alarm independent tracking sessions: rejected, double sensor cost and two streams that disagree.
- Cancelling the other overlapping alarms after a dismiss: rejected, it would break "the alarm always rings".
- A label field in v1: deferred, not requested.
