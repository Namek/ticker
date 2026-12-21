# Moments

An offline Android meditation interval timer. Kotlin, native Android views, one app module, and no network permission. Android 8 or newer. Application ID `net.namekdev.moments`.

## Screenshots

| Settings | Timer |
| --- | --- |
| <img src="docs/screenshots/settings.png" alt="Moments settings screen" width="280"> | <img src="docs/screenshots/timer.png" alt="Moments timer screen" width="280"> |

## Build a release APK

Use JDK 21 and an Android SDK with platform 36 and build tools 35.0.0 installed. The project pins Gradle 8.13, Android Gradle Plugin 8.13.2, and Kotlin 2.3.21. Compile and target SDK are 36; minimum SDK is 26. Java and Kotlin bytecode target 17.

On macOS:

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export ANDROID_HOME=/path/to/android-sdk
./gradlew testReleaseUnitTest lintRelease assembleRelease
mkdir -p dist
cp app/build/outputs/apk/release/app-release-unsigned.apk dist/moments-release.apk
```

Alternatively, put `sdk.dir=/path/to/android-sdk` in a local, untracked `local.properties`. Android Studio can create it. The first build downloads dependencies; the app itself is entirely offline. Use `--offline` for subsequent builds if all dependencies are cached.

The release APK is `dist/moments-release.apk`. It is unsigned; Android requires a signature before installation.

To build an Android App Bundle, run `./gradlew bundleRelease` with the same JDK and SDK. The output is `app/build/outputs/bundle/release/app-release.aab`. This repository does not configure release signing, so the bundle also needs signing before uploading to Play Console.

The application ID is now `net.namekdev.moments`. Android treats this as a separate app from earlier builds using `net.namekdev.ticker`; their saved settings do not transfer automatically. Both apps can be installed at the same time.

## Use

The defaults are a 10-second interval, Count mode with 10 intervals, and Clock tick for all three sound choices. Choose **Count**, **Time**, or **Unlimited** at the top. Count means full intervals: an interval of 10 seconds and a count of 3 lasts 30 seconds. Time uses minutes and seconds, initially 10 minutes, and can end between intervals. For example, a 25-second limit with a 10-second interval plays at 0, 10, 20, and 25 seconds.

Count, Time, and Unlimited are mutually exclusive modes. Inputs and buttons retain 48 dp touch targets. The total-time preview updates as you edit, shows "No time limit" in Unlimited, and asks you to check invalid settings. The interval dial displays minutes and seconds (`MM:SS`) with a `min : sec` label, steps by one second with minus/plus, and opens a sage-themed minutes-and-seconds picker modal when tapped (minimum 1 second). Count accepts whole numbers from 1 to 2147483647. Time limit accepts whole minutes and 0–59 seconds, with a total from 1 to 2147483647 seconds. Invalid edits show an error and never overwrite saved valid values. Every valid setting saves automatically in SharedPreferences: interval, count, time limit, selected mode, Unlimited, and all three sound choices. They survive closing, force-stop, and reboot, even if you never press Begin. Unlimited hides the limit inputs while retaining their values. Select either finite mode to show its saved limit again.

The settings screen uses a sage palette, tabs with number, clock, and infinity icons and a selection underline, a large tappable `MM:SS` interval dial with minus/plus controls, and flat sound rows in light and dark themes. Each sound label sits just above its selected value. Count and Time share a reserved limit area, so the sound choices stay at the same height when switching between Count, Time, and Unlimited. Minus/plus controls stop at the same numeric bounds. Portrait sizes the dial to the available viewport height, with tighter spacing so Begin remains visible on denser phone displays. Controls retain 48 dp touch targets. Landscape places the tabs beside the title and the dial beside the other settings; large text keeps a scrollable vertical layout. Begin opens playback, where Pause/Resume is the primary action. Wider windows center the controls. The launcher uses an [adaptive icon with a monochrome layer](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive) for themed icons. The interface uses native Android views with no UI library or runtime dependency.

Separate **Start**, **Intervals**, and **Finish** pickers open a rounded, sage-themed modal listing **No sound** and 15 real acoustic recordings, ordered from short rhythmic cues to resonant meditation cues: Clock tick, Electric wall clock, Wooden temple block, Wood block, Water drop, Soft drum, Kalimba, Triangle, Tongue drum, Chime, Soft bell, Low bell, Tingsha cymbals, Singing bowl, and Gong. The active sound is highlighted with a pill background and checkmark (switching to a speaker icon while previewing). Tapping any option inside the modal previews it without closing or overwriting your saved choice; tap **Done** to save it, or **Cancel**, `×`, Back, or outside to dismiss without changes. Tapping the circular sound icon on the left of any row previews its selected sound directly without opening the picker. **Start** plays once when the session starts, **Intervals** plays at boundaries between start and finish, and **Finish** plays once at a finite session's natural end. Unlimited plays Start once and then Intervals until stopped, dimming and disabling Finish while preserving its saved choice. Stop cancels immediately without a finish cue. Each choice can be silent independently; the timer and visual cues still run. When all active choices are No sound, no audio is loaded. Selecting No sound stops any preview. All three choices save automatically and are locked during playback. Upgrading from earlier versions migrates the previous Start / finish sound into both Start and Finish (and from single-sound builds into all three). Changing sounds, starting a session, rotating, or leaving the screen cancels the preview. Restoring settings never starts a preview. The recordings are bundled offline and loudness-matched for balanced, clear playback; [sources, creators, and public-domain licenses](audio-sources/CREDITS.md) are included. Media volume controls playback volume; the app does not change the device volume.

Begin opens a playback screen with a large centered timer, low-glare **Keep screen on** and **Interval flash** toggles, Pause, and Stop (in landscape, the two toggles tuck neatly into the top bar to preserve vertical room for the timer). A smaller interval countdown appears above the main timer. It resets at each boundary, freezes while paused, and shortens to the remaining time if a time limit ends before the next full interval. The background is pure black between cues, including behind the system bars, in both light and dark themes and while paused. When **Interval flash** is on (the default), each completed interval flashes muted red for 300 ms and the final boundary flashes muted green, using brightness contrast against black so the cues remain visible in grayscale; turning **Interval flash** off keeps the display pure black on every cue for dark-room or photosensitive sessions. There is no flash when beginning a session, and missed flashes are not replayed when reopening the app. Flashes do not wake a locked screen. When **Keep screen on** is enabled (off by default), the playback screen stays awake past Android's default screen timeout while playing, and releases the keep-awake flag automatically when paused, stopped, finished, or closed (while still allowing manual screen lock via the power button). Both display toggles apply immediately during playback and are remembered automatically across sessions, force-stop, and reboot without adding controls to the setup screen.

The main timer grows up to 96 sp and scales down to fit longer durations or narrow screens. Settings follow the system theme. Finite sessions count down to zero; Interval count mode also shows a small intervals-left label. Unlimited shows elapsed time counting up and continues until stopped. A session starts after all distinct active recordings load, or immediately when all active choices are No sound. Finite sessions hold 00:00 until the finish sound and any earlier ringing tail drain, with at least 300 ms for a silent finish flash, then return to settings. The settings screen shows a playback error only if something goes wrong.

Pause freezes both timers, interval progress, and any sound still ringing. Resume continues the same session from that point, preserving the remaining fraction of the interval without playing an extra starting sound. Pausing the final sound also pauses completion until resumed. Pause becomes available once playback starts. Paused sessions survive rotation, reopening, and screen lock; settings stay locked until the session ends.

Stop inside the app asks for confirmation. Choose Keep going, or Keep paused during a pause, to keep the session. Choose Stop to end it and return to configuration. Beginning another session resets both the timer and counter. Configuration is hidden during playback. The timer survives rotation, reopening, and screen lock because its monotonic start time belongs to the service.

Playback uses media volume and never requests audio focus, so it can mix with music or podcasts. It continues when you rotate, leave the app, dismiss its recent task, or lock the screen. Reopen Moments to see the active session. Process termination, force-stop, or reboot ends playback. Settings survive those events.

Android 13 and newer ask for notification permission when beginning the first valid session. Playback starts regardless of the answer. The silent ongoing notification has Pause/Resume and Stop actions. Stop in the notification ends the session immediately. If notifications are denied, these controls remain available inside the app.

## Timing and lifecycle

The displayed digits and next refresh use the same elapsed-time sample. Refreshes use absolute second boundaries; if drawing runs late, the display catches up immediately instead of holding an old digit until the following second. Android can still delay drawing while the main thread is busy.

Interval sounds and flashes use the same timer callback. The playback screen updates its flash directly on each cue without rebuilding the settings UI. Each recorded sample has a strong attack within its first 20 ms with quiet intros trimmed. Display refresh and device audio output latency can still produce a physical offset, especially with Bluetooth, so this is not a guarantee of hardware-level synchronization.

`TickService` owns the SoundPool, foreground notification, cue scheduler, partial wake lock, and session state. The activity binds to it for state updates. The service is non-exported, declares `mediaPlayback`, and returns `START_NOT_STICKY`. On `ACTION_START`, it always fulfills Android's foreground-service start contract before handling invalid or raced commands. There is no boot receiver or persisted playback session.

The timer uses `SystemClock.elapsedRealtime()`. For delays up to one minute (including audio tail drains), `TickService` holds a partial wake lock and schedules via `Handler`. For delays longer than one minute, `TickService` schedules an `ELAPSED_REALTIME_WAKEUP` exact alarm (`setExactAndAllowWhileIdle` via `USE_EXACT_ALARM` on Android 13+ / `SCHEDULE_EXACT_ALARM` on Android 12, falling back to the wake lock if unavailable) shortly before the cue, releases the partial wake lock once any active sound tail drains so the CPU can enter deep sleep, and reacquires it on wakeup for the final handoff. Interval boundaries and the finite end time stay anchored to the session start, shifted forward by the duration of each pause. A late callback plays at most one sound and schedules one future boundary; missed slots are skipped. Completed and remaining interval counts follow elapsed time, including skipped slots. A callback arriving at or after the end plays the final sound once and finishes without extending the deadline or showing negative time. A time limit that falls on an interval boundary produces one ending cue. Long sound tails may overlap at short intervals without delaying the next boundary; SoundPool allows four simultaneous streams.

Pause cancels scheduled callbacks and pending alarms, pauses SoundPool streams with `autoPause()`, and releases the partial wake lock. The foreground service and loaded sounds remain available for Resume, which uses `autoResume()` and schedules the remaining delay (reacquiring the wake lock for short windows or remaining audio tails, or arming an alarm for longer gaps). Duplicate Pause, Resume, and Start commands do not reset the session. Stale callbacks and alarm deliveries cannot play after Pause or Stop.

Recreate the edited mono 44.1 kHz PCM WAVs with `python3 scripts/prepare_sounds.py` and FFmpeg. Source recordings are in `audio-sources/`; ordinary builds need only the checked-in WAVs. Short cues run 140–280 ms (Electric wall clock, Clock tick, Wood block, Water drop, Wooden temple block), medium cues run 1.2–2.5 seconds (Soft drum, Triangle, Kalimba, Tongue drum), and resonant cues run 2.9–4 seconds (Tingsha cymbals, Soft bell, Chime, Low bell, Singing bowl, Gong). Every sample removes DC offset, uses gentle high-pass filtering and targeted EQ for clarity without harshness, matches perceived loudness using BS.1770 momentary loudness (sustained cues) or 100 ms K-weighted RMS (short impulses), applies smooth attack and cosine-power tail fades, and enforces a `-1.0 dBTP` true-peak ceiling so overlapping tails at 1–2 second intervals stay below clipping. Every decoded sample stays well below SoundPool's one-megabyte limit. Actual loudness also depends on media volume and the speaker.

SoundPool does not provide an end-of-playback callback. After the final boundary, the app waits for the finish sample and any earlier ringing sample to reach their duration plus a 200 ms output drain margin before releasing audio. A silent finish still leaves the final flash visible for 300 ms. Previews use the same completion margin. This is timer-based completion, not a hardware audio timestamp. Android scheduling and output devices can add latency.

Stop, finite completion, load timeout, playback failure, and service destruction cancel callbacks and pending alarms, invalidate old callbacks, release SoundPool and the wake lock, and remove the foreground notification. An old SoundPool load callback cannot restart a stopped session. Duplicate Start commands are ignored.

## Test on an emulator

Start an Android 16 emulator, then select its serial explicitly:

```sh
adb devices
ANDROID_SERIAL=emulator-5580 ./gradlew connectedDebugAndroidTest
python3 scripts/emulator_smoke.py --serial emulator-5580
```

The Python smoke test requires Python 3 and ADB on `PATH`, plus the app and test APKs built by `connectedDebugAndroidTest`. It refuses physical-device serials. It clears Moments' data on that emulator, exercises the real notification permission dialog, Pause/Resume and Stop controls in the app and notification shade, and checks both countdown modes. It checks screen-off playback and paused state, wake lock release and reacquisition, reopening, process termination, and reboot. Settings survive while process termination or reboot ends the session. A native instrumentation probe in the test APK reads the current accessibility tree without waiting for the continuously updating timer to become idle. This probe is absent from the delivered app APK.

Unit tests cover immediate playback, full interval counts and the ending sound, time limits on and between boundaries, limits shorter than an interval, unlimited mode, cancellation before the end and during its tail, stale callbacks, timing drift, delayed callbacks past the deadline, each sound's completion and one-second cadence, playback failure, numeric bounds, countdown overflow and formatting, unknown sound fallback, and every WAV's duration, decoded size, and signal level. Instrumentation covers fixed sound-row positions and settings fitting in portrait and landscape, compact 360 × 640 and 320 × 640 dp viewports, resizing and an unclipped Begin button, stepper bounds and playback locking, count/time validation and persistence, mutually exclusive modes and hidden limit inputs in Unlimited, countdown direction and zero during the final sound, intervals-left visibility, native dropdown previews and same-item replay, rapid preview replacement while loading, preview cancellation on Start/rotation/reopening, sound restoration, playback and cleanup for every sound, rotation and reopening during countdown, elapsed time in Unlimited, timer reset, confirming and canceling Stop, confirmation restoration, completion during confirmation, rapid Start/Stop, duplicate starts, queued restarts after all clients unbind, stopping while SoundPool loads, screen-off playback, notification Stop, and resource cleanup.

Pause tests cover remaining interval fractions, both finite limits, repeated pauses in Unlimited, paused final sounds, stale and duplicate commands, late callbacks after resuming, Stop while paused, rotation, reopening, screen lock, notification controls, and wake lock cleanup.

Silent-mode tests check preview cancellation, no SoundPool allocation, interval countdowns, red and green flashes in both finite modes, and pausing/reopening in Unlimited. The ADB smoke test also checks every saved setting after force-stop and reboot, including No sound and the inactive finite limits.

Separate-sound tests cover legacy preference migration, independent previews and persistence, preloading both recordings, silent choices in either position, start/end routing in Count and Time modes, Unlimited, delayed callbacks past the deadline, and preserving longer interval tails through a silent finish and pause.

Reports are written to:

- `app/build/reports/tests/testReleaseUnitTest/index.html`
- `app/build/reports/androidTests/connected/debug/index.html`
- `app/build/reports/lint-results-release.html`

Inspect a running session with:

```sh
adb -s emulator-5580 shell dumpsys activity service net.namekdev.moments/.TickService
adb -s emulator-5580 shell dumpsys power
```

## Install on an Android device

After signing the release APK, enable USB debugging, connect the device, accept its debugging prompt, and use its serial from `adb devices`:

```sh
adb -s DEVICE_SERIAL install -r dist/moments-release.apk
adb -s DEVICE_SERIAL shell am start -n net.namekdev.moments/.MainActivity
```

Testing for this delivery uses only the emulator.

## Android references

- [AGP 8.13 compatibility and Kotlin 2.3 support](https://developer.android.com/build/releases/agp-8-13-0-release-notes)
- [Media playback foreground service requirements](https://developer.android.com/develop/background-work/services/fgs/service-types#media)
- [Notification permission behavior](https://developer.android.com/develop/ui/views/notifications/notification-permission)
- [SoundPool loading, playback and release](https://developer.android.com/reference/android/media/SoundPool)
