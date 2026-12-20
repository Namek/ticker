package net.namekdev.moments

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper

/**
 * Screen-owned preview player. Never starts the playback service or takes audio focus.
 * Reuses a single SoundPool with cached decoded sound IDs for instant auditioning across
 * both the main-screen preview buttons and the sound picker modal, using a brief fade-out
 * when interrupting a ringing stream to avoid audible clicks.
 */
class SoundPreview(private val context: Context, private val onFailure: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var pool: SoundPool? = null
    private val soundIds = mutableMapOf<TickSound, Int>()
    private val loadedIds = mutableSetOf<Int>()
    private var streamId = 0
    private val fadeRunnables = mutableSetOf<Runnable>()
    private var pendingEnd: Runnable? = null
    private var pendingTimeout: Runnable? = null

    val active: Boolean get() = sound != null
    var playing = false
        private set
    var sound: TickSound? = null
        private set
    var onStateChanged: (() -> Unit)? = null
    internal val poolForTest: SoundPool? get() = pool

    fun play(target: TickSound) {
        clearTimers()
        val existingPool = pool
        if (existingPool != null && streamId != 0) {
            fadeOutStream(existingPool, streamId)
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
        val activePool = ensurePool() ?: return
        try {
            val cachedId = soundIds[target]
            if (cachedId != null && cachedId in loadedIds) {
                startPlayback(activePool, cachedId, target)
            } else {
                val id = cachedId ?: activePool.load(context, target.audioRes, 1).also {
                    if (it == 0) {
                        fail()
                        return
                    }
                    soundIds[target] = it
                }
                scheduleTimeout { fail() }
                if (id in loadedIds) {
                    clearTimers()
                    startPlayback(activePool, id, target)
                }
            }
        } catch (_: RuntimeException) {
            fail()
        }
    }

    fun stop(immediate: Boolean = false) {
        val hadState = playing || sound != null
        clearTimers()
        val activePool = pool
        val oldStream = streamId
        streamId = 0
        playing = false
        sound = null
        if (activePool != null && oldStream != 0) {
            if (immediate) {
                cancelFades()
                safeStopStream(activePool, oldStream)
            } else {
                fadeOutStream(activePool, oldStream)
            }
        } else if (immediate) {
            cancelFades()
        }
        if (hadState) onStateChanged?.invoke()
    }

    fun release() {
        val hadState = playing || sound != null
        clearTimers()
        cancelFades()
        val oldPool = pool
        pool = null
        soundIds.clear()
        loadedIds.clear()
        streamId = 0
        playing = false
        sound = null
        if (oldPool != null) {
            oldPool.setOnLoadCompleteListener(null)
            safeRelease(oldPool)
        }
        if (hadState) onStateChanged?.invoke()
    }

    private fun ensurePool(): SoundPool? {
        pool?.let { return it }
        return try {
            val newPool = SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            pool = newPool
            newPool.setOnLoadCompleteListener { loadedPool, loadedId, status ->
                if (pool !== loadedPool) return@setOnLoadCompleteListener
                val target = sound
                val expectedId = target?.let { soundIds[it] }
                if (status != 0) {
                    soundIds.entries.removeAll { it.value == loadedId }
                    if (loadedId == expectedId) fail()
                    return@setOnLoadCompleteListener
                }
                loadedIds.add(loadedId)
                if (target != null && loadedId == expectedId) {
                    clearTimers()
                    startPlayback(loadedPool, loadedId, target)
                }
            }
            newPool
        } catch (_: RuntimeException) {
            fail()
            null
        }
    }

    private fun startPlayback(targetPool: SoundPool, soundId: Int, target: TickSound) {
        try {
            val startedStream = targetPool.play(soundId, 1f, 1f, 1, 0, 1f)
            if (startedStream == 0) {
                fail()
                return
            }
            streamId = startedStream
            playing = true
            onStateChanged?.invoke()
            val endTask = Runnable {
                pendingEnd = null
                if (pool === targetPool && streamId == startedStream) {
                    streamId = 0
                    playing = false
                    sound = null
                    onStateChanged?.invoke()
                }
            }
            pendingEnd = endTask
            handler.postDelayed(endTask, target.completionMillis)
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private fun fadeOutStream(targetPool: SoundPool, oldStream: Int) {
        stepFade(targetPool, oldStream, stepIndex = 0)
    }

    private fun stepFade(targetPool: SoundPool, oldStream: Int, stepIndex: Int) {
        val runnable = object : Runnable {
            override fun run() {
                fadeRunnables.remove(this)
                if (pool !== targetPool) return
                try {
                    if (stepIndex < FADE_STEPS.size) {
                        val vol = FADE_STEPS[stepIndex]
                        targetPool.setVolume(oldStream, vol, vol)
                        stepFade(targetPool, oldStream, stepIndex + 1)
                    } else {
                        targetPool.stop(oldStream)
                    }
                } catch (_: RuntimeException) {
                    // Ignore fade errors on stopped or released streams.
                }
            }
        }
        fadeRunnables.add(runnable)
        handler.postDelayed(runnable, FADE_STEP_MILLIS)
    }

    private fun cancelFades() {
        for (runnable in fadeRunnables.toList()) handler.removeCallbacks(runnable)
        fadeRunnables.clear()
    }

    private fun safeStopStream(targetPool: SoundPool, targetStream: Int) {
        try {
            targetPool.stop(targetStream)
        } catch (_: RuntimeException) {
            // Ignore cleanup errors on already-stopped streams.
        }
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

    private fun fail() {
        release()
        onFailure()
    }

    companion object {
        private val FADE_STEPS = floatArrayOf(0.72f, 0.42f, 0.18f, 0f)
        private const val FADE_STEP_MILLIS = 8L
    }
}
