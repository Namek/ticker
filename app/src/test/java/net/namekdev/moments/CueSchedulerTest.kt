package net.namekdev.moments

import org.junit.Assert.*
import org.junit.Test

class CueSchedulerTest {
    /**
     * Simulates elapsedRealtime vs uptimeMillis across CPU suspend:
     * when wakeLockHeld is false, uptime stops advancing and Handler jobs cannot run;
     * only ELAPSED_REALTIME_WAKEUP alarms wake the CPU.
     */
    private class DeepSleepHarness {
        var elapsedMillis = 0L
        var uptimeMillis = 0L
        var totalAwakeMillis = 0L
        var totalSleepMillis = 0L
        var wakeLockHeld = false
        var canScheduleAlarm = true
        var setAlarmSucceeds = true
        var alarmSetCount = 0
        var alarmCancelCount = 0
        var wakeHoldUntil = 0L
        var alarm: Pair<Long, Long>? = null
        val handlerJobs = mutableListOf<Pair<Long, Runnable>>()

        val scheduler = CueScheduler(
            now = { elapsedMillis },
            postDelayed = { delay, runnable -> handlerJobs.add(uptimeMillis + delay to runnable) },
            removeCallbacks = { runnable -> handlerJobs.removeAll { it.second === runnable } },
            canScheduleAlarm = { canScheduleAlarm },
            setExactAlarm = { triggerAt, generation ->
                alarmSetCount++
                if (setAlarmSucceeds) {
                    alarm = triggerAt to generation
                    true
                } else {
                    false
                }
            },
            cancelAlarm = {
                alarmCancelCount++
                alarm = null
            },
            acquireWakeLock = { wakeLockHeld = true },
            releaseWakeLock = { wakeLockHeld = false },
            wakeHoldUntilMillis = { wakeHoldUntil },
        )

        fun advanceTo(targetElapsed: Long) {
            while (elapsedMillis < targetElapsed) {
                val nextAlarmAt = alarm?.first
                val nextHandlerAt = if (wakeLockHeld && handlerJobs.isNotEmpty()) {
                    elapsedMillis + (handlerJobs.minOf { it.first } - uptimeMillis).coerceAtLeast(0)
                } else null
                val nextEvent = listOfNotNull(nextAlarmAt, nextHandlerAt).minOrNull()
                if (nextEvent == null || nextEvent > targetElapsed) {
                    advanceSpan(targetElapsed - elapsedMillis)
                    return
                }
                advanceSpan((nextEvent - elapsedMillis).coerceAtLeast(0))
                if (nextAlarmAt != null && elapsedMillis >= nextAlarmAt) {
                    val fired = alarm!!
                    alarm = null
                    scheduler.onAlarm(fired.second)
                } else if (wakeLockHeld && handlerJobs.isNotEmpty()) {
                    val due = handlerJobs.minBy { it.first }
                    if (due.first <= uptimeMillis) {
                        handlerJobs.remove(due)
                        due.second.run()
                    }
                }
            }
        }

        fun fireAlarmAt(atElapsed: Long) {
            val fired = requireNotNull(alarm) { "Expected an armed alarm" }
            alarm = null
            advanceSpan((atElapsed - elapsedMillis).coerceAtLeast(0))
            scheduler.onAlarm(fired.second)
        }

        fun fireHandlerEarlyAt(atElapsed: Long) {
            assertTrue("Wake lock must be held for Handler delivery", wakeLockHeld)
            val job = handlerJobs.minBy { it.first }
            handlerJobs.remove(job)
            advanceSpan((atElapsed - elapsedMillis).coerceAtLeast(0))
            job.second.run()
        }

        private fun advanceSpan(delta: Long) {
            if (delta <= 0) return
            elapsedMillis += delta
            if (wakeLockHeld) {
                uptimeMillis += delta
                totalAwakeMillis += delta
            } else {
                totalSleepMillis += delta
            }
        }
    }

    @Test fun shortDelaysUpToThresholdUseHandlerAndKeepWakeLockHeld() {
        for (delay in listOf(1_000L, 10_000L, CueScheduler.ALARM_THRESHOLD_MILLIS)) {
            val harness = DeepSleepHarness()
            val firedAt = mutableListOf<Long>()
            harness.scheduler.schedule(delay) { firedAt.add(harness.elapsedMillis) }
            assertFalse("delay=$delay must stay on Handler", harness.scheduler.alarmScheduled)
            assertNull(harness.alarm)
            assertTrue(harness.wakeLockHeld)
            assertEquals(0, harness.alarmSetCount)
            harness.advanceTo(delay - 1)
            assertTrue(firedAt.isEmpty())
            harness.advanceTo(delay)
            assertEquals(listOf(delay), firedAt)
            assertEquals(0L, harness.totalSleepMillis)
        }
    }

    @Test fun longSilentDelayArmsAlarmAndReleasesWakeLockImmediately() {
        val harness = DeepSleepHarness()
        harness.wakeLockHeld = true
        val firedAt = mutableListOf<Long>()
        harness.scheduler.schedule(120_000L) { firedAt.add(harness.elapsedMillis) }

        assertTrue(harness.scheduler.alarmScheduled)
        assertEquals(120_000L - CueScheduler.ALARM_LEAD_MILLIS, harness.alarm?.first)
        assertFalse("Silent long interval must release wake lock right away", harness.wakeLockHeld)
        assertTrue(harness.handlerJobs.isEmpty())

        harness.advanceTo(117_999L)
        assertFalse(harness.wakeLockHeld)
        assertEquals(0L, harness.uptimeMillis) // CPU stayed in deep sleep the whole gap.

        harness.advanceTo(118_000L)
        assertFalse(harness.scheduler.alarmScheduled)
        assertTrue("Pre-wake alarm must reacquire wake lock for final handoff", harness.wakeLockHeld)
        assertTrue(firedAt.isEmpty())

        harness.advanceTo(119_999L)
        assertTrue(firedAt.isEmpty())
        harness.advanceTo(120_000L)
        assertEquals(listOf(120_000L), firedAt)
        assertEquals(118_000L, harness.totalSleepMillis)
        assertEquals(2_000L, harness.totalAwakeMillis)
    }

    @Test fun longAudibleDelayHoldsWakeLockThroughAudioTailThenSleeps() {
        val harness = DeepSleepHarness()
        val gongTail = TickSound.GONG.completionMillis
        harness.wakeHoldUntil = gongTail
        val firedAt = mutableListOf<Long>()
        harness.scheduler.schedule(600_000L) { firedAt.add(harness.elapsedMillis) }

        assertTrue(harness.scheduler.alarmScheduled)
        assertTrue("Wake lock must stay held while Gong rings", harness.wakeLockHeld)
        harness.advanceTo(gongTail - 1)
        assertTrue(harness.wakeLockHeld)
        harness.advanceTo(gongTail)
        assertFalse("Wake lock must release once Gong drains", harness.wakeLockHeld)
        assertTrue(harness.scheduler.alarmScheduled)

        harness.advanceTo(600_000L)
        assertEquals(listOf(600_000L), firedAt)
        assertEquals(600_000L - gongTail - CueScheduler.ALARM_LEAD_MILLIS, harness.totalSleepMillis)
    }

    @Test fun lateAlarmDeliveryAfterTargetExecutesImmediately() {
        val harness = DeepSleepHarness()
        val firedAt = mutableListOf<Long>()
        harness.scheduler.schedule(120_000L) { firedAt.add(harness.elapsedMillis) }
        assertFalse(harness.wakeLockHeld)

        harness.fireAlarmAt(120_450L)
        assertEquals(listOf(120_450L), firedAt)
        assertTrue(harness.wakeLockHeld)
        assertFalse(harness.scheduler.alarmScheduled)
    }

    @Test fun earlyAlarmDeliveryNeverTriggersCallbackBeforeTarget() {
        // Moderately early alarm (within short-delay threshold) finishes via Handler.
        val moderate = DeepSleepHarness()
        val moderateFired = mutableListOf<Long>()
        moderate.scheduler.schedule(120_000L) { moderateFired.add(moderate.elapsedMillis) }
        moderate.fireAlarmAt(115_000L)
        assertTrue(moderateFired.isEmpty())
        assertTrue(moderate.wakeLockHeld)
        assertFalse(moderate.scheduler.alarmScheduled)
        moderate.advanceTo(119_999L)
        assertTrue(moderateFired.isEmpty())
        moderate.advanceTo(120_000L)
        assertEquals(listOf(120_000L), moderateFired)

        // Very early alarm (> threshold remaining) re-arms with a fresh generation and returns to sleep.
        val veryEarly = DeepSleepHarness()
        val veryEarlyFired = mutableListOf<Long>()
        veryEarly.scheduler.schedule(180_000L) { veryEarlyFired.add(veryEarly.elapsedMillis) }
        val firstGen = veryEarly.alarm!!.second
        veryEarly.fireAlarmAt(60_000L)
        assertTrue(veryEarlyFired.isEmpty())
        assertTrue(veryEarly.scheduler.alarmScheduled)
        assertFalse(veryEarly.wakeLockHeld)
        val secondGen = veryEarly.alarm!!.second
        assertNotEquals(firstGen, secondGen)
        // A duplicate delivery of the superseded generation must be ignored.
        veryEarly.scheduler.onAlarm(firstGen)
        assertFalse(veryEarly.wakeLockHeld)
        veryEarly.advanceTo(180_000L)
        assertEquals(listOf(180_000L), veryEarlyFired)
    }

    @Test fun earlyHandlerDeliveryRepostsUntilExactTarget() {
        val harness = DeepSleepHarness()
        val firedAt = mutableListOf<Long>()
        harness.scheduler.schedule(10_000L) { firedAt.add(harness.elapsedMillis) }
        harness.fireHandlerEarlyAt(9_985L)
        assertTrue("Callback must not run before targetAt", firedAt.isEmpty())
        assertEquals(1, harness.handlerJobs.size)
        harness.advanceTo(10_000L)
        assertEquals(listOf(10_000L), firedAt)
    }

    @Test fun staleAlarmGenerationsAreIgnoredWithoutAcquiringWakeLock() {
        val harness = DeepSleepHarness()
        val firedAt = mutableListOf<Long>()
        harness.scheduler.schedule(120_000L) { firedAt.add(harness.elapsedMillis) }
        val staleGen = harness.alarm!!.second

        harness.scheduler.cancel()
        assertFalse(harness.scheduler.alarmScheduled)
        assertEquals(1, harness.alarmCancelCount)

        harness.elapsedMillis = 120_000L
        harness.scheduler.onAlarm(staleGen)
        assertTrue(firedAt.isEmpty())
        assertFalse(harness.wakeLockHeld)

        // Even after scheduling a new alarm, the older generation must not fire it early.
        harness.scheduler.schedule(240_000L) { firedAt.add(harness.elapsedMillis) }
        harness.scheduler.onAlarm(staleGen)
        assertTrue(firedAt.isEmpty())
        assertFalse(harness.wakeLockHeld)
        assertTrue(harness.scheduler.alarmScheduled)
    }

    @Test fun cancelDuringAudioHoldCancelsAlarmAndPendingWakeLockRelease() {
        val harness = DeepSleepHarness()
        harness.wakeHoldUntil = 4_200L
        harness.scheduler.schedule(120_000L) {}
        assertTrue(harness.wakeLockHeld)
        assertTrue(harness.scheduler.alarmScheduled)
        val staleRelease = harness.handlerJobs.single().second

        harness.scheduler.cancel()
        assertFalse(harness.scheduler.alarmScheduled)
        assertTrue(harness.handlerJobs.isEmpty())

        // Reschedule a short cue and manually invoke the old release runnable to simulate a race.
        val firedAt = mutableListOf<Long>()
        harness.scheduler.schedule(5_000L) { firedAt.add(harness.elapsedMillis) }
        assertTrue(harness.wakeLockHeld)
        staleRelease.run()
        assertTrue("Stale release runnable must not release active wake lock", harness.wakeLockHeld)
        harness.advanceTo(5_000L)
        assertEquals(listOf(5_000L), firedAt)
    }

    @Test fun permissionDeniedOrSecurityFailureFallsBackToWakeLockAndHandler() {
        for (deniedByCheck in listOf(true, false)) {
            val harness = DeepSleepHarness()
            if (deniedByCheck) harness.canScheduleAlarm = false else harness.setAlarmSucceeds = false
            val firedAt = mutableListOf<Long>()
            harness.scheduler.schedule(120_000L) { firedAt.add(harness.elapsedMillis) }
            assertFalse(harness.scheduler.alarmScheduled)
            assertTrue("Fallback must keep wake lock held", harness.wakeLockHeld)
            harness.advanceTo(120_000L)
            assertEquals(listOf(120_000L), firedAt)
        }
    }

    @Test fun sixtyMinuteMeditationWithTenMinuteGongsSleepsBetweenCuesAndStaysOnGrid() {
        val harness = DeepSleepHarness()
        val ticks = mutableListOf<Long>()
        val sounds = mutableListOf<TickSound>()
        val finishes = mutableListOf<Boolean>()
        lateinit var engine: TickEngine
        val integratedScheduler = CueScheduler(
            now = { harness.elapsedMillis },
            postDelayed = { delay, runnable -> harness.handlerJobs.add(harness.uptimeMillis + delay to runnable) },
            removeCallbacks = { runnable -> harness.handlerJobs.removeAll { it.second === runnable } },
            canScheduleAlarm = { true },
            setExactAlarm = { triggerAt, generation ->
                harness.alarmSetCount++
                harness.alarm = triggerAt to generation
                true
            },
            cancelAlarm = {
                harness.alarmCancelCount++
                harness.alarm = null
            },
            acquireWakeLock = { harness.wakeLockHeld = true },
            releaseWakeLock = { harness.wakeLockHeld = false },
            wakeHoldUntilMillis = { engine.audioEndsAtMillis },
        )
        engine = TickEngine(
            now = { harness.elapsedMillis },
            schedule = integratedScheduler::schedule,
            cancelScheduled = integratedScheduler::cancel,
            play = { sound ->
                ticks.add(harness.elapsedMillis)
                sounds.add(sound)
                true
            },
            onIntervalCompleted = {},
            onFinished = {
                harness.wakeLockHeld = false
                finishes.add(it)
            },
        )

        fun advanceIntegrated(to: Long) {
            while (harness.elapsedMillis < to) {
                val nextAlarmAt = harness.alarm?.first
                val nextHandlerAt = if (harness.wakeLockHeld && harness.handlerJobs.isNotEmpty()) {
                    harness.elapsedMillis + (harness.handlerJobs.minOf { it.first } - harness.uptimeMillis).coerceAtLeast(0)
                } else null
                val nextEvent = listOfNotNull(nextAlarmAt, nextHandlerAt).minOrNull()
                if (nextEvent == null || nextEvent > to) {
                    val delta = to - harness.elapsedMillis
                    harness.elapsedMillis += delta
                    if (harness.wakeLockHeld) {
                        harness.uptimeMillis += delta
                        harness.totalAwakeMillis += delta
                    } else {
                        harness.totalSleepMillis += delta
                    }
                    return
                }
                val delta = (nextEvent - harness.elapsedMillis).coerceAtLeast(0)
                harness.elapsedMillis += delta
                if (harness.wakeLockHeld) {
                    harness.uptimeMillis += delta
                    harness.totalAwakeMillis += delta
                } else {
                    harness.totalSleepMillis += delta
                }
                if (nextAlarmAt != null && harness.elapsedMillis >= nextAlarmAt) {
                    val fired = harness.alarm!!
                    harness.alarm = null
                    integratedScheduler.onAlarm(fired.second)
                } else if (harness.wakeLockHeld && harness.handlerJobs.isNotEmpty()) {
                    val due = harness.handlerJobs.minBy { it.first }
                    if (due.first <= harness.uptimeMillis) {
                        harness.handlerJobs.remove(due)
                        due.second.run()
                    }
                }
            }
        }

        val tenMinutes = 600
        engine.start(TickSettings(tenMinutes, 6, sound = TickSound.BELL, boundarySound = TickSound.GONG))
        advanceIntegrated(3_600_000L + TickSound.GONG.completionMillis)

        assertEquals(
            listOf(0L, 600_000L, 1_200_000L, 1_800_000L, 2_400_000L, 3_000_000L, 3_600_000L),
            ticks,
        )
        assertEquals(
            listOf(TickSound.GONG, TickSound.BELL, TickSound.BELL, TickSound.BELL, TickSound.BELL, TickSound.BELL, TickSound.GONG),
            sounds,
        )
        assertEquals(listOf(true), finishes)
        assertFalse(engine.running)
        assertFalse(integratedScheduler.alarmScheduled)
        assertFalse(harness.wakeLockHeld)
        assertEquals(6, harness.alarmSetCount)
        assertTrue("CPU must sleep > 98% of a 60-minute meditation (slept ${harness.totalSleepMillis}ms)",
            harness.totalSleepMillis > 59L * 60_000L)
        assertTrue("uptimeMillis must diverge from elapsedRealtime during deep sleep",
            harness.uptimeMillis < 60_000L)
    }

    @Test fun pauseAndResumeAcrossLongIntervalPreservesAudioTailAndShortRemainingWindow() {
        var elapsed = 0L
        var uptime = 0L
        var wakeLockHeld = false
        var alarm: Pair<Long, Long>? = null
        val handlerJobs = mutableListOf<Pair<Long, Runnable>>()
        val ticks = mutableListOf<Long>()
        lateinit var engine: TickEngine
        val scheduler = CueScheduler(
            now = { elapsed },
            postDelayed = { delay, runnable -> handlerJobs.add(uptime + delay to runnable) },
            removeCallbacks = { runnable -> handlerJobs.removeAll { it.second === runnable } },
            canScheduleAlarm = { true },
            setExactAlarm = { triggerAt, generation ->
                alarm = triggerAt to generation
                true
            },
            cancelAlarm = { alarm = null },
            acquireWakeLock = { wakeLockHeld = true },
            releaseWakeLock = { wakeLockHeld = false },
            wakeHoldUntilMillis = { engine.audioEndsAtMillis },
        )
        engine = TickEngine(
            now = { elapsed },
            schedule = scheduler::schedule,
            cancelScheduled = scheduler::cancel,
            play = { ticks.add(elapsed); true },
            onIntervalCompleted = {},
            onFinished = { wakeLockHeld = false },
        )

        fun advanceTo(to: Long) {
            while (elapsed < to) {
                val nextAlarmAt = alarm?.first
                val nextHandlerAt = if (wakeLockHeld && handlerJobs.isNotEmpty()) {
                    elapsed + (handlerJobs.minOf { it.first } - uptime).coerceAtLeast(0)
                } else null
                val nextEvent = listOfNotNull(nextAlarmAt, nextHandlerAt).minOrNull()
                if (nextEvent == null || nextEvent > to) {
                    val delta = to - elapsed
                    elapsed += delta
                    if (wakeLockHeld) uptime += delta
                    return
                }
                val delta = (nextEvent - elapsed).coerceAtLeast(0)
                elapsed += delta
                if (wakeLockHeld) uptime += delta
                if (nextAlarmAt != null && elapsed >= nextAlarmAt) {
                    val fired = alarm!!
                    alarm = null
                    scheduler.onAlarm(fired.second)
                } else if (wakeLockHeld && handlerJobs.isNotEmpty()) {
                    val due = handlerJobs.minBy { it.first }
                    if (due.first <= uptime) {
                        handlerJobs.remove(due)
                        due.second.run()
                    }
                }
            }
        }

        // Start 10-min interval with Gong, pause 1s into the Gong tail.
        engine.start(TickSettings(600, 2, sound = TickSound.GONG, boundarySound = TickSound.GONG))
        advanceTo(1_000L)
        assertTrue(wakeLockHeld)
        assertTrue(scheduler.alarmScheduled)
        engine.pause()
        wakeLockHeld = false
        assertFalse(scheduler.alarmScheduled)
        assertNull(alarm)

        // Stay paused 5 minutes, then resume: must hold wake lock for remaining 3.2s of Gong, then sleep.
        advanceTo(301_000L)
        engine.resume()
        assertTrue(scheduler.alarmScheduled)
        assertTrue(wakeLockHeld)
        advanceTo(301_000L + TickSound.GONG.completionMillis - 1_000L - 1)
        assertTrue(wakeLockHeld)
        advanceTo(301_000L + TickSound.GONG.completionMillis - 1_000L)
        assertFalse("Wake lock must release after resumed Gong finishes", wakeLockHeld)

        // First boundary hits at 300s pause + 600s interval = 900_000L.
        advanceTo(900_000L)
        assertEquals(listOf(0L, 900_000L), ticks)

        // Advance to 10s before second boundary, pause, wait 2 minutes, resume -> short delay stays on Handler.
        advanceTo(1_490_000L)
        assertFalse(wakeLockHeld)
        engine.pause()
        wakeLockHeld = false
        assertFalse(scheduler.alarmScheduled)
        advanceTo(1_610_000L)
        engine.resume()
        assertFalse("Remaining 10s must stay on Handler, not AlarmManager", scheduler.alarmScheduled)
        assertTrue(wakeLockHeld)
        advanceTo(1_620_000L + TickSound.GONG.completionMillis)
        assertEquals(listOf(0L, 900_000L, 1_620_000L), ticks)
        assertFalse(engine.running)
        assertFalse(wakeLockHeld)
    }

    @Test fun longIntervalWithShortFinalTimeLimitTransitionsCleanlyToHandler() {
        var elapsed = 0L
        var uptime = 0L
        var wakeLockHeld = false
        var alarm: Pair<Long, Long>? = null
        val handlerJobs = mutableListOf<Pair<Long, Runnable>>()
        val ticks = mutableListOf<Long>()
        val finishes = mutableListOf<Boolean>()
        lateinit var engine: TickEngine
        val scheduler = CueScheduler(
            now = { elapsed },
            postDelayed = { delay, runnable -> handlerJobs.add(uptime + delay to runnable) },
            removeCallbacks = { runnable -> handlerJobs.removeAll { it.second === runnable } },
            canScheduleAlarm = { true },
            setExactAlarm = { triggerAt, generation ->
                alarm = triggerAt to generation
                true
            },
            cancelAlarm = { alarm = null },
            acquireWakeLock = { wakeLockHeld = true },
            releaseWakeLock = { wakeLockHeld = false },
            wakeHoldUntilMillis = { engine.audioEndsAtMillis },
        )
        engine = TickEngine(
            now = { elapsed },
            schedule = scheduler::schedule,
            cancelScheduled = scheduler::cancel,
            play = { ticks.add(elapsed); true },
            onIntervalCompleted = {},
            onFinished = {
                wakeLockHeld = false
                finishes.add(it)
            },
        )

        fun advanceTo(to: Long) {
            while (elapsed < to) {
                val nextAlarmAt = alarm?.first
                val nextHandlerAt = if (wakeLockHeld && handlerJobs.isNotEmpty()) {
                    elapsed + (handlerJobs.minOf { it.first } - uptime).coerceAtLeast(0)
                } else null
                val nextEvent = listOfNotNull(nextAlarmAt, nextHandlerAt).minOrNull()
                if (nextEvent == null || nextEvent > to) {
                    val delta = to - elapsed
                    elapsed += delta
                    if (wakeLockHeld) uptime += delta
                    return
                }
                val delta = (nextEvent - elapsed).coerceAtLeast(0)
                elapsed += delta
                if (wakeLockHeld) uptime += delta
                if (nextAlarmAt != null && elapsed >= nextAlarmAt) {
                    val fired = alarm!!
                    alarm = null
                    scheduler.onAlarm(fired.second)
                } else if (wakeLockHeld && handlerJobs.isNotEmpty()) {
                    val due = handlerJobs.minBy { it.first }
                    if (due.first <= uptime) {
                        handlerJobs.remove(due)
                        due.second.run()
                    }
                }
            }
        }

        // 2-minute interval, 2m 10s time limit -> first 2m sleeps via AlarmManager, final 10s uses Handler.
        engine.start(TickSettings(120, 99, sound = TickSound.CLOCK, limitMode = LimitMode.TIME, timeLimitSeconds = 130))
        assertTrue(scheduler.alarmScheduled)
        advanceTo(120_000L)
        assertEquals(listOf(0L, 120_000L), ticks)
        assertFalse("Final 10s window must stay on Handler", scheduler.alarmScheduled)
        assertTrue(wakeLockHeld)
        advanceTo(130_000L + TickSound.CLOCK.completionMillis)
        assertEquals(listOf(0L, 120_000L, 130_000L), ticks)
        assertEquals(listOf(true), finishes)
        assertFalse(engine.running)
        assertFalse(wakeLockHeld)
    }
}
