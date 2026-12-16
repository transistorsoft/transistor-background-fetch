# CHANGELOG

## Unreleased
* [Changed] `status()` answers `STATUS_DENIED` (1) when the user has restricted the app's background activity
  (Android 9+, `ActivityManager.isBackgroundRestricted()`); it answered `STATUS_AVAILABLE` (2) unconditionally.
  From about a minute after a restricted app leaves the foreground, Android holds its jobs and alarms, and runs them
  once the user lifts the restriction. Apps on the plugins' `4.1.+` default get this without a plugin release
  (React Native 4.4.1+, Capacitor 8.1.1+, Flutter 1.6.1+, Cordova 7.3.0+), and older releases that depend on `+`
  may too. In those apps `status()` and `start()` answer `STATUS_DENIED`, Flutter's `configure()` resolves it, and
  Cordova's `configure()` rejects with it, as it already does on iOS (WO-015).
* [Added] `BackgroundFetch.STATUS_RESTRICTED` (0) and `STATUS_DENIED` (1), beside `STATUS_AVAILABLE`. Android never
  answers `STATUS_RESTRICTED` (WO-015).
* [Fixed] A run that JobScheduler stops (`onStopJob`) gets one `onTimeout`. The SDK's own 60 s timer no longer hands
  the app a second one for the same run, and the stop no longer times out a run whose timer already did. The stopped
  run stays open for the app's `finish(taskId)`. If the app never finishes it, the next run of its taskId releases it:
  that run's `finish(taskId)` used to end the stopped run instead. An app that finishes as soon as it is timed out, as
  the plugins' default `onTimeout` does, already saw one timeout. `- onStopJob` now logs the taskId and, on Android
  12+, the stop reason (WO-016).
* [Fixed] Outside headless mode, the SDK finishes a run that the app has not finished 5 s after the SDK handed it a
  timeout, and logs a warning that names the taskId. An app whose WebView page Android has frozen in the background
  (Cordova, Capacitor) cannot finish until the user opens it again: its run kept JobScheduler's wake lock until then,
  and a run that lasted 10 minutes or more counted as a timed-out job against the app's JobScheduler quota. A
  `finish(taskId)` that the app calls later does nothing. A run that JobScheduler stops therefore stays open for the
  app's `finish(taskId)` for those 5 s, no longer until the next run of its taskId (WO-017).
* [Fixed] A one-shot task (`scheduleTask`, `periodic: false`) whose run JobScheduler stops is delivered again when
  JobScheduler runs it again, so a one-shot's `onTimeout` is not always its last event. A `finish(taskId)` of the
  stopped run, the app's own in `onTimeout` (as each plugin's default `onTimeout` does) or the SDK's 5 s after the
  timeout (above), ended the task: JobScheduler's next run of it was then cancelled as it started, and the app got an
  `onTimeout` for a run it never received. The finish of a run that was not stopped ends the task, as before, and
  `stop(taskId)` now cancels a run that JobScheduler still holds. A run that arrives for a task the SDK no longer has
  ends there, with a warning, and the app gets no `onTimeout` for it (WO-019).

## 4.1.0 &mdash; 2026-04-15
* Upgrade build/publish pipeline; Sonatype Central Portal
* Update to Gradle 8
* Log JobScheduler jobId to facilitate simulating scheduleTask events with adb shell

> Releases before 4.1.0 shared a single changelog with iOS; see
> [CHANGELOG-iOS.md](CHANGELOG-iOS.md) for the combined pre-4.1.0 history.
