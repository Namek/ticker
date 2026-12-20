package net.namekdev.moments

/**
 * Schedules engine cues using a wake lock + Handler for short delays, and AlarmManager
 * (ELAPSED_REALTIME_WAKEUP) with the wake lock released for longer gaps so the CPU can sleep.
 * All calls run on the service's main thread.
 */
class CueScheduler(
    private val now: () -> Long,
    private val postDelayed: (Long, Runnable) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit,
    private val canScheduleAlarm: () -> Boolean,
    private val setExactAlarm: (triggerAtMillis: Long, generation: Long) -> Boolean,
    private val cancelAlarm: () -> Unit,
    private val acquireWakeLock: () -> Unit,
    private val releaseWakeLock: () -> Unit,
    private val wakeHoldUntilMillis: () -> Long,
    internal var alarmThresholdMillis: Long = ALARM_THRESHOLD_MILLIS,
    internal var alarmLeadMillis: Long = ALARM_LEAD_MILLIS,
) {
    var alarmScheduled = false
        private set
    private var generation = 0L
    private var targetAtMillis = 0L
    private var pendingAction: (() -> Unit)? = null
    private var activeRunnable: Runnable? = null
    private var releaseWakeLockRunnable: Runnable? = null

    fun schedule(delayMillis: Long, action: () -> Unit) {
        cancel()
        val current = now()
        val targetAt = current + delayMillis.coerceAtLeast(0)
        val token = ++generation
        targetAtMillis = targetAt
        pendingAction = action
        scheduleNext(current, targetAt, token)
    }

    fun onAlarm(alarmGeneration: Long) {
        if (!alarmScheduled || alarmGeneration != generation) return
        alarmScheduled = false
        releaseWakeLockRunnable?.let(removeCallbacks)
        releaseWakeLockRunnable = null
        acquireWakeLock()
        val current = now()
        val left = targetAtMillis - current
        if (left > 0) {
            scheduleNext(current, targetAtMillis, ++generation)
        } else {
            val callback = pendingAction
            pendingAction = null
            callback?.invoke()
        }
    }

    fun cancel() {
        generation++
        pendingAction = null
        activeRunnable?.let(removeCallbacks)
        activeRunnable = null
        releaseWakeLockRunnable?.let(removeCallbacks)
        releaseWakeLockRunnable = null
        if (alarmScheduled) {
            alarmScheduled = false
            cancelAlarm()
        }
    }

    private fun scheduleNext(current: Long, targetAt: Long, token: Long) {
        val remaining = (targetAt - current).coerceAtLeast(0)
        val wakeHoldUntil = wakeHoldUntilMillis()
        val alarmTriggerAt = targetAt - alarmLeadMillis
        if (remaining > alarmThresholdMillis &&
            alarmTriggerAt > maxOf(current, wakeHoldUntil) &&
            canScheduleAlarm() &&
            setExactAlarm(alarmTriggerAt, token)
        ) {
            alarmScheduled = true
            val holdMillis = (wakeHoldUntil - current).coerceAtLeast(0)
            if (holdMillis == 0L) {
                releaseWakeLock()
            } else {
                acquireWakeLock()
                val release = Runnable {
                    if (generation == token && alarmScheduled) {
                        releaseWakeLockRunnable = null
                        releaseWakeLock()
                    }
                }
                releaseWakeLockRunnable = release
                postDelayed(holdMillis, release)
            }
        } else {
            alarmScheduled = false
            acquireWakeLock()
            val runnable = Runnable {
                if (generation != token) return@Runnable
                activeRunnable = null
                val nowMillis = now()
                val left = targetAt - nowMillis
                if (left > 0) {
                    scheduleNext(nowMillis, targetAt, token)
                } else {
                    val callback = pendingAction
                    pendingAction = null
                    callback?.invoke()
                }
            }
            activeRunnable = runnable
            postDelayed(remaining, runnable)
        }
    }

    companion object {
        const val ALARM_THRESHOLD_MILLIS = 60_000L
        const val ALARM_LEAD_MILLIS = 2_000L
    }
}
