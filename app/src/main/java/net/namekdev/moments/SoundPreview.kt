package net.namekdev.moments

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper

/**
 * Screen-owned preview player. Never starts the playback service or takes audio focus.
 * Uses a brief volume ramp-down when interrupting a ringing stream to avoid audible clicks,
 * and supports a reusable SoundPool session while the sound picker modal is open.
 */
class SoundPreview(private val context: Context, private val onFailure: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var pool: SoundPool? = null
    private var streamId = 0
    private var sessionPool: SoundPool? = null
    private val sessionSoundIds = mutableMapOf<TickSound, Int>()
    private val sessionLoadedIds = mutableSetOf<Int>()
    private val fadingPools = mutableSetOf<SoundPool>()
    private val fadeRunnables = mutableSetOf<Runnable>()
    private var pendingEnd: Runnable? = null
    private var pendingTimeout: Runnable? = null

    val active: Boolean get() = pool != null || sound != null
    var playing = false
        private set
    var sound: TickSound? = null
        private set
    var onStateChanged: (() -> Unit)? = null

    fun beginSession() {
        stop()
        if (sessionPool != null) return
        try {
            val newPool = createPool(maxStreams = 4)
            sessionPool = newPool
            newPool.setOnLoadCompleteListener { loadedPool, loadedId, status ->
                if (sessionPool !== loadedPool) return@setOnLoadCompleteListener
                val target = sound
                val expectedId = target?.let { sessionSoundIds[it] }
                if (status != 0) {
                    if (loadedId == expectedId) failSessionPlayback()
                    return@setOnLoadCompleteListener
                }
                sessionLoadedIds.add(loadedId)
                if (target != null && loadedId == expectedId) {
                    clearTimers()
                    startInPool(loadedPool, loadedId, target, isSession = true)
                }
            }
        } catch (_: RuntimeException) {
            sessionPool = null
        }
    }

    fun endSession(immediate: Boolean = false) {
        val hadState = sound != null || playing || pool != null
        clearTimers()
        val oldSession = sessionPool
        val oldStream = streamId
        sessionPool = null
        sessionSoundIds.clear()
        sessionLoadedIds.clear()
        streamId = 0
        playing = false
        sound = null
        if (oldSession != null) {
            oldSession.setOnLoadCompleteListener(null)
            if (immediate || oldStream == 0) {
                safeRelease(oldSession)
            } else {
                fadeOutAndRelease(oldSession, oldStream)
            }
        }
        if (immediate) releaseFadingPools()
        if (hadState) onStateChanged?.invoke()
    }

    fun play(sound: TickSound) {
        val activeSession = sessionPool
        if (activeSession != null) {
            playInSession(activeSession, sound)
            return
        }
        stop()
        if (sound == TickSound.NONE) return
        this.sound = sound
        onStateChanged?.invoke()
        try {
            val newPool = createPool(maxStreams = 2)
            pool = newPool
            newPool.setOnLoadCompleteListener { loadedPool, id, status ->
                if (pool !== loadedPool) return@setOnLoadCompleteListener
                clearTimers()
                if (status != 0) {
                    fail()
                } else {
                    startInPool(loadedPool, id, sound, isSession = false)
                }
            }
            scheduleTimeout { fail() }
            if (newPool.load(context, sound.audioRes, 1) == 0) fail()
        } catch (_: RuntimeException) {
            fail()
        }
    }

    fun stop(immediate: Boolean = false) {
        if (sessionPool != null) {
            endSession(immediate)
            return
        }
        val hadState = pool != null || playing || this.sound != null
        clearTimers()
        val oldPool = pool
        val oldStream = streamId
        pool = null
        streamId = 0
        playing = false
        sound = null
        if (oldPool != null) {
            oldPool.setOnLoadCompleteListener(null)
            if (immediate || oldStream == 0) {
                safeRelease(oldPool)
            } else {
                fadeOutAndRelease(oldPool, oldStream)
            }
        }
        if (immediate) releaseFadingPools()
        if (hadState) onStateChanged?.invoke()
    }

    private fun playInSession(activeSession: SoundPool, target: TickSound) {
        clearTimers()
        if (streamId != 0) {
            fadeOutStream(activeSession, streamId)
            streamId = 0
        }
        if (target == TickSound.NONE) {
            val hadState = playing || sound != null
            playing = false
            sound = null
            if (hadState) onStateChanged?.invoke()
            return
        }
        playing = false
        sound = target
        onStateChanged?.invoke()
        try {
            val cachedId = sessionSoundIds[target]
            if (cachedId != null && cachedId in sessionLoadedIds) {
                startInPool(activeSession, cachedId, target, isSession = true)
            } else {
                val id = cachedId ?: activeSession.load(context, target.audioRes, 1).also {
                    if (it == 0) {
                        failSessionPlayback()
                        return
                    }
                    sessionSoundIds[target] = it
                }
                scheduleTimeout { failSessionPlayback() }
                if (id in sessionLoadedIds) {
                    clearTimers()
                    startInPool(activeSession, id, target, isSession = true)
                }
            }
        } catch (_: RuntimeException) {
            failSessionPlayback()
        }
    }

    private fun startInPool(targetPool: SoundPool, soundId: Int, target: TickSound, isSession: Boolean) {
        try {
            val startedStream = targetPool.play(soundId, 1f, 1f, 1, 0, 1f)
            if (startedStream == 0) {
                if (isSession) failSessionPlayback() else fail()
                return
            }
            streamId = startedStream
            playing = true
            onStateChanged?.invoke()
            val endTask = Runnable {
                pendingEnd = null
                if (isSession) {
                    if (sessionPool === targetPool && streamId == startedStream) {
                        streamId = 0
                        playing = false
                        sound = null
                        onStateChanged?.invoke()
                    }
                } else {
                    stop(immediate = true)
                }
            }
            pendingEnd = endTask
            handler.postDelayed(endTask, target.completionMillis)
        } catch (_: RuntimeException) {
            if (isSession) failSessionPlayback() else fail()
        }
    }

    private fun fadeOutStream(targetPool: SoundPool, oldStream: Int) {
        stepFade(targetPool, oldStream, stepIndex = 0, releaseAfter = false)
    }

    private fun fadeOutAndRelease(targetPool: SoundPool, oldStream: Int) {
        fadingPools.add(targetPool)
        stepFade(targetPool, oldStream, stepIndex = 0, releaseAfter = true)
    }

    private fun stepFade(targetPool: SoundPool, oldStream: Int, stepIndex: Int, releaseAfter: Boolean) {
        val runnable = object : Runnable {
            override fun run() {
                fadeRunnables.remove(this)
                if (releaseAfter && targetPool !in fadingPools) return
                if (!releaseAfter && sessionPool !== targetPool) return
                try {
                    if (stepIndex < FADE_STEPS.size) {
                        val vol = FADE_STEPS[stepIndex]
                        targetPool.setVolume(oldStream, vol, vol)
                        stepFade(targetPool, oldStream, stepIndex + 1, releaseAfter)
                    } else {
                        targetPool.stop(oldStream)
                        if (releaseAfter && fadingPools.remove(targetPool)) {
                            safeRelease(targetPool)
                        }
                    }
                } catch (_: RuntimeException) {
                    if (releaseAfter && fadingPools.remove(targetPool)) safeRelease(targetPool)
                }
            }
        }
        fadeRunnables.add(runnable)
        handler.postDelayed(runnable, FADE_STEP_MILLIS)
    }

    private fun releaseFadingPools() {
        for (runnable in fadeRunnables.toList()) handler.removeCallbacks(runnable)
        fadeRunnables.clear()
        for (old in fadingPools.toList()) safeRelease(old)
        fadingPools.clear()
    }

    private fun safeRelease(targetPool: SoundPool) {
        try {
            targetPool.release()
        } catch (_: RuntimeException) {
            // Ignore cleanup errors on already-released SoundPools.
        }
    }

    private fun scheduleTimeout(action: () -> Unit) {
        val task = Runnable {
            pendingTimeout = null
            action()
        }
        pendingTimeout = task
        handler.postDelayed(task, 10_000)
    }

    private fun clearTimers() {
        pendingEnd?.let(handler::removeCallbacks)
        pendingEnd = null
        pendingTimeout?.let(handler::removeCallbacks)
        pendingTimeout = null
    }

    private fun failSessionPlayback() {
        clearTimers()
        streamId = 0
        playing = false
        sound = null
        onStateChanged?.invoke()
        onFailure()
    }

    private fun fail() {
        stop(immediate = true)
        onFailure()
    }

    private fun createPool(maxStreams: Int): SoundPool = SoundPool.Builder()
        .setMaxStreams(maxStreams)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()

    companion object {
        private val FADE_STEPS = floatArrayOf(0.72f, 0.42f, 0.18f, 0f)
        private const val FADE_STEP_MILLIS = 8L
    }
}
