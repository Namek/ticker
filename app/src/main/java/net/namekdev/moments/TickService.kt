package net.namekdev.moments

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.io.FileDescriptor
import java.io.PrintWriter
import java.security.SecureRandom

enum class Phase { READY, LOADING, PLAYING, PAUSED, COMPLETE, STOPPED, FAILED }

data class SessionState(
    val phase: Phase = Phase.READY,
    val completed: Long = 0,
    val settings: TickSettings? = null,
    val startedAtMillis: Long? = null,
    val pausedAtMillis: Long? = null,
    val lastIntervalAtMillis: Long? = null,
) {
    val active: Boolean get() = phase == Phase.LOADING || phase == Phase.PLAYING || phase == Phase.PAUSED

    fun elapsedMillis(now: Long): Long = startedAtMillis?.let {
        ((pausedAtMillis ?: now) - it).coerceAtLeast(0)
    } ?: 0
}

class TickService : Service() {
    inner class LocalBinder : Binder() {
        val service: TickService get() = this@TickService
    }

    var state = SessionState()
        private set
    private val listeners = mutableSetOf<(SessionState) -> Unit>()
    private val handler = Handler(Looper.getMainLooper())
    private val serviceInstanceId = SecureRandom().nextLong()
    private var pool: SoundPool? = null
    private val soundIds = mutableMapOf<TickSound, Int>()
    private val pendingSoundIds = mutableSetOf<Int>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var foreground = false
    private var alarmReceiverRegistered = false
    private var lastStartId = 0
    private val loadTimeout = Runnable { finish(Phase.FAILED) }
    private val alarmReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_ALARM) return
            if (!intent.hasExtra(EXTRA_ALARM_INSTANCE) ||
                intent.getLongExtra(EXTRA_ALARM_INSTANCE, 0L) != serviceInstanceId
            ) return
            if (!intent.hasExtra(EXTRA_ALARM_GENERATION)) return
            scheduler.onAlarm(intent.getLongExtra(EXTRA_ALARM_GENERATION, -1L))
        }
    }
    private val scheduler = CueScheduler(
        now = SystemClock::elapsedRealtime,
        postDelayed = { delay, runnable -> handler.postDelayed(runnable, delay) },
        removeCallbacks = handler::removeCallbacks,
        canScheduleAlarm = ::canScheduleExactAlarms,
        setExactAlarm = ::setExactAlarm,
        cancelAlarm = ::cancelAlarm,
        acquireWakeLock = ::acquireWakeLock,
        releaseWakeLock = ::releaseWakeLock,
        wakeHoldUntilMillis = ::audioEndsAtMillis,
    )
    private val engine = TickEngine(
        now = SystemClock::elapsedRealtime,
        schedule = scheduler::schedule,
        cancelScheduled = scheduler::cancel,
        play = { sound ->
            if (sound == TickSound.NONE) true else try {
                (pool?.play(soundIds[sound] ?: 0, 1f, 1f, 1, 0, 1f) ?: 0) != 0
            } catch (_: RuntimeException) {
                false
            }
        },
        onIntervalCompleted = { count ->
            publish(state.copy(completed = count, lastIntervalAtMillis = SystemClock.elapsedRealtime()))
            updateNotification()
        },
        onFinished = { success -> finish(if (success) Phase.COMPLETE else Phase.FAILED) },
    )

    private fun audioEndsAtMillis(): Long = engine.audioEndsAtMillis

    internal fun setAlarmTimingForTest(
        thresholdMillis: Long = CueScheduler.ALARM_THRESHOLD_MILLIS,
        leadMillis: Long = CueScheduler.ALARM_LEAD_MILLIS,
    ) {
        scheduler.alarmThresholdMillis = thresholdMillis
        scheduler.alarmLeadMillis = leadMillis
    }

    override fun onCreate() {
        super.onCreate()
        cancelAlarm()
        registerAlarmReceiver()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag") // API 33+ passes RECEIVER_NOT_EXPORTED; API 26-32 lacks the flag overload and validates a random per-instance token.
    private fun registerAlarmReceiver() {
        val filter = IntentFilter(ACTION_ALARM)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(alarmReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(alarmReceiver, filter)
        }
        alarmReceiverRegistered = true
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    fun observe(listener: (SessionState) -> Unit) {
        listeners.add(listener)
        listener(state)
    }

    fun removeObserver(listener: (SessionState) -> Unit) {
        listeners.remove(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_START -> {
                if (state.active) {
                    // Satisfy a raced startForegroundService() without disrupting the active session.
                    try {
                        startForegroundPlayback()
                    } catch (_: RuntimeException) {
                        if (!foreground) finish(Phase.FAILED)
                    }
                } else {
                    val settings = parseStartSettings(intent)
                    if (settings != null) {
                        begin(settings)
                    } else {
                        // Fulfill startForegroundService()'s contract before stopping on Android 12+.
                        try {
                            startForegroundPlayback(immediate = false)
                        } catch (_: RuntimeException) {
                            // Proceeding to fail and release.
                        }
                        finish(Phase.FAILED)
                    }
                }
            }
            ACTION_STOP -> finish(Phase.STOPPED)
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
        }
        if (!state.active) stopSelf(startId)
        // Process death and reboot intentionally end the session.
        return START_NOT_STICKY
    }

    private fun parseStartSettings(intent: Intent): TickSettings? {
        val interval = intent.getIntExtra(EXTRA_INTERVAL, 0)
        val repeats = intent.getIntExtra(EXTRA_REPEATS, 0)
        val timeLimit = intent.getIntExtra(EXTRA_TIME_LIMIT, 600)
        if (interval <= 0 || repeats <= 0 || timeLimit <= 0) return null
        val sound = TickSound.fromId(intent.getStringExtra(EXTRA_SOUND))
        val boundarySound = TickSound.fromId(intent.getStringExtra(EXTRA_BOUNDARY_SOUND) ?: intent.getStringExtra(EXTRA_SOUND))
        val finishSound = TickSound.fromId(
            intent.getStringExtra(EXTRA_FINISH_SOUND)
                ?: intent.getStringExtra(EXTRA_BOUNDARY_SOUND)
                ?: intent.getStringExtra(EXTRA_SOUND),
        )
        val limitMode = if (intent.getBooleanExtra(EXTRA_TIME_MODE, false)) LimitMode.TIME else LimitMode.COUNT
        return TickSettings(interval, repeats, intent.getBooleanExtra(EXTRA_UNLIMITED, false), sound, limitMode, timeLimit, boundarySound, finishSound)
    }

    private fun startForegroundPlayback(immediate: Boolean = true) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification(immediate), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification(immediate))
        }
        foreground = true
    }

    @SuppressLint("WakelockTimeout") // Held only during loading, short cues, active audio tails, and pre-cue handoffs; released between long cues, on Pause, and on finish/onDestroy.
    private fun acquireWakeLock() {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                wakeLock = this
            }
        if (!lock.isHeld) lock.acquire()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    private fun canScheduleExactAlarms(): Boolean =
        Build.VERSION.SDK_INT < 31 || getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun setExactAlarm(triggerAtMillis: Long, generation: Long): Boolean {
        val manager = getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT >= 31 && !manager.canScheduleExactAlarms()) return false
        return try {
            manager.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAtMillis,
                alarmPendingIntent(generation),
            )
            true
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun cancelAlarm() {
        val existing = PendingIntent.getBroadcast(
            this,
            ALARM_REQUEST_CODE,
            Intent(ACTION_ALARM).setPackage(packageName),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        getSystemService(AlarmManager::class.java).cancel(existing)
        existing.cancel()
    }

    private fun alarmPendingIntent(generation: Long): PendingIntent = PendingIntent.getBroadcast(
        this,
        ALARM_REQUEST_CODE,
        Intent(ACTION_ALARM)
            .setPackage(packageName)
            .putExtra(EXTRA_ALARM_INSTANCE, serviceInstanceId)
            .putExtra(EXTRA_ALARM_GENERATION, generation),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun begin(settings: TickSettings) {
        publish(SessionState(Phase.LOADING, settings = settings))
        try {
            startForegroundPlayback()
            acquireWakeLock()
            val sounds = buildSet {
                add(settings.sound)
                add(settings.boundarySound)
                if (!settings.unlimited) add(settings.finishSound)
            } - TickSound.NONE
            if (sounds.isEmpty()) {
                startEngine(settings)
                return
            }
            // Three-second recordings can ring across the minimum one-second interval.
            val newPool = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            ).build()
            pool = newPool
            newPool.setOnLoadCompleteListener { loadedPool, loadedSound, status ->
                // SoundPool was created on the main looper. Identity rejects old session loads.
                if (pool !== loadedPool || state.phase != Phase.LOADING) return@setOnLoadCompleteListener
                if (status != 0 || !pendingSoundIds.remove(loadedSound)) {
                    finish(Phase.FAILED)
                } else if (pendingSoundIds.isEmpty()) {
                    handler.removeCallbacks(loadTimeout)
                    startEngine(settings)
                }
            }
            handler.postDelayed(loadTimeout, 10_000)
            for (sound in sounds) {
                val id = newPool.load(this, sound.audioRes, 1)
                if (id == 0) {
                    finish(Phase.FAILED)
                    return
                }
                soundIds[sound] = id
                pendingSoundIds.add(id)
            }
        } catch (_: RuntimeException) {
            finish(Phase.FAILED)
        }
    }

    private fun startEngine(settings: TickSettings) {
        engine.start(settings)
        if (engine.running) {
            publish(state.copy(phase = Phase.PLAYING, startedAtMillis = engine.startedAtMillis))
            updateNotification()
        }
    }

    private fun pause() {
        if (state.phase != Phase.PLAYING) return
        try {
            engine.pause()
            pool?.autoPause()
            releaseWakeLock()
            publish(state.copy(phase = Phase.PAUSED, pausedAtMillis = engine.pausedAtMillis, lastIntervalAtMillis = null))
            updateNotification()
        } catch (_: RuntimeException) {
            finish(Phase.FAILED)
        }
    }

    private fun resume() {
        if (state.phase != Phase.PAUSED) return
        try {
            pool?.autoResume()
            engine.resume()
            publish(state.copy(phase = Phase.PLAYING, startedAtMillis = engine.startedAtMillis, pausedAtMillis = null))
            updateNotification()
        } catch (_: RuntimeException) {
            finish(Phase.FAILED)
        }
    }

    private fun finish(phase: Phase) {
        releasePlayback()
        publish(state.copy(phase = phase))
        // A newer Start may already be queued in Android but not delivered to us yet.
        stopSelf(lastStartId)
    }

    private fun releasePlayback() {
        handler.removeCallbacks(loadTimeout)
        engine.stop()
        pool?.setOnLoadCompleteListener(null)
        pool?.release()
        pool = null
        soundIds.clear()
        pendingSoundIds.clear()
        releaseWakeLock()
        wakeLock = null
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    private fun publish(newState: SessionState) {
        state = newState
        listeners.toList().forEach { it(newState) }
    }

    private fun updateNotification() {
        // Playback and Pause must also work when notification permission is denied.
        val manager = getSystemService(NotificationManager::class.java)
        if (foreground && manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, notification())
    }

    private fun notification(immediate: Boolean = true): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TickService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(if (state.phase == Phase.PAUSED) R.string.notification_paused else R.string.notification_title))
            .setContentText(getString(R.string.notification_count, state.completed,
                formatInterval(state.settings?.intervalSeconds ?: 10)))
            .setContentIntent(open)
            .apply {
                if (state.phase == Phase.PLAYING || state.phase == Phase.PAUSED) {
                    val paused = state.phase == Phase.PAUSED
                    val action = if (paused) ACTION_RESUME else ACTION_PAUSE
                    val control = PendingIntent.getService(this@TickService, 2,
                        Intent(this@TickService, TickService::class.java).setAction(action),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null,
                        getString(if (paused) R.string.resume else R.string.pause), control).build())
                }
            }
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setShowWhen(false)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) {
                    setForegroundServiceBehavior(
                        if (immediate) Notification.FOREGROUND_SERVICE_IMMEDIATE else Notification.FOREGROUND_SERVICE_DEFERRED,
                    )
                }
            }
            .build()
    }

    override fun onDestroy() {
        releasePlayback()
        cancelAlarm()
        if (alarmReceiverRegistered) {
            unregisterReceiver(alarmReceiver)
            alarmReceiverRegistered = false
        }
        listeners.clear()
        super.onDestroy()
    }

    override fun dump(fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        writer.println("phase=${state.phase} completed=${state.completed} interval=${state.settings?.intervalSeconds} sound=${state.settings?.sound?.id} limitMode=${state.settings?.limitMode} timeLimit=${state.settings?.timeLimitSeconds}")
        writer.println("wakeLockHeld=${wakeLock?.isHeld == true} soundPoolLoaded=${pool != null} engineRunning=${engine.running} foreground=$foreground")
        writer.println("paused=${state.phase == Phase.PAUSED} elapsedMillis=${state.elapsedMillis(SystemClock.elapsedRealtime())} alarmScheduled=${scheduler.alarmScheduled}")
        writer.println("boundarySound=${state.settings?.boundarySound?.id} finishSound=${state.settings?.finishSound?.id} loadedSounds=${soundIds.keys.joinToString { it.id }}")
    }

    companion object {
        const val ACTION_START = "net.namekdev.moments.START"
        const val ACTION_STOP = "net.namekdev.moments.STOP"
        const val ACTION_PAUSE = "net.namekdev.moments.PAUSE"
        const val ACTION_RESUME = "net.namekdev.moments.RESUME"
        private const val ACTION_ALARM = "net.namekdev.moments.ALARM"
        private const val EXTRA_ALARM_INSTANCE = "alarm_instance"
        private const val EXTRA_ALARM_GENERATION = "alarm_generation"
        private const val ALARM_REQUEST_CODE = 3
        private const val WAKE_LOCK_TAG = "Moments:playback"
        const val EXTRA_INTERVAL = "interval"
        const val EXTRA_REPEATS = "repeats"
        const val EXTRA_UNLIMITED = "unlimited"
        const val EXTRA_SOUND = "sound"
        const val EXTRA_BOUNDARY_SOUND = "boundary_sound"
        const val EXTRA_FINISH_SOUND = "finish_sound"
        const val EXTRA_TIME_MODE = "time_mode"
        const val EXTRA_TIME_LIMIT = "time_limit"
        const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "playback"
    }
}
