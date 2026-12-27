package dev.melodify.uranophilelab.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.Player
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

object SleepTimerManager {
    interface SleepTimerListener {
        fun onTimerTick(remainingSeconds: Long)
        fun onTimerFinished()
        fun onTimerCancelled()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<WeakReference<SleepTimerListener>>()

    var isTimerActive: Boolean = false
        private set

    var remainingSeconds: Long = 0L
        private set

    var isEndOfTrack: Boolean = false
        private set

    private var initialTrackIdAtStart: String? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isTimerActive) return

            if (isEndOfTrack) {
                val player = MusicPlayerManager.player
                val currentId = MusicPlayerManager.MUSIC_ID
                if (player == null || player.playbackState == Player.STATE_ENDED || (initialTrackIdAtStart != null && currentId != initialTrackIdAtStart)) {
                    triggerFinish()
                    return
                }
                if (player.duration > 0 && player.currentPosition >= 0) {
                    remainingSeconds = ((player.duration - player.currentPosition) / 1000L).coerceAtLeast(0L)
                    notifyTick(remainingSeconds)
                }
                handler.postDelayed(this, 1000)
                return
            }

            remainingSeconds--
            notifyTick(remainingSeconds)

            if (remainingSeconds <= 0) {
                triggerFinish()
            } else {
                handler.postDelayed(this, 1000)
            }
        }
    }

    fun addListener(listener: SleepTimerListener) {
        listeners.removeAll { it.get() == null || it.get() === listener }
        listeners.add(WeakReference(listener))
        if (isTimerActive) {
            listener.onTimerTick(remainingSeconds)
        }
    }

    fun removeListener(listener: SleepTimerListener) {
        listeners.removeAll { it.get() == null || it.get() === listener }
    }

    fun startTimer(context: Context?, minutes: Int) {
        cancelTimer()
        if (minutes <= 0) return

        isTimerActive = true
        isEndOfTrack = false
        remainingSeconds = minutes * 60L

        notifyTick(remainingSeconds)
        handler.postDelayed(tickRunnable, 1000)

        context?.let {
            Toast.makeText(it, "Sleep timer set for $minutes minutes", Toast.LENGTH_SHORT).show()
        }
    }

    fun startEndOfTrackTimer(context: Context?) {
        cancelTimer()
        isTimerActive = true
        isEndOfTrack = true
        initialTrackIdAtStart = MusicPlayerManager.MUSIC_ID

        val player = MusicPlayerManager.player
        remainingSeconds = if (player != null && player.duration > 0 && player.currentPosition >= 0) {
            ((player.duration - player.currentPosition) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }

        notifyTick(remainingSeconds)
        handler.postDelayed(tickRunnable, 1000)

        context?.let {
            Toast.makeText(it, "Music will stop at the end of this track", Toast.LENGTH_SHORT).show()
        }
    }

    fun cancelTimer() {
        handler.removeCallbacks(tickRunnable)
        val wasActive = isTimerActive
        isTimerActive = false
        isEndOfTrack = false
        remainingSeconds = 0L
        initialTrackIdAtStart = null

        if (wasActive) {
            for (ref in listeners) {
                val listener = ref.get()
                if (listener == null) {
                    listeners.remove(ref)
                } else {
                    try {
                        listener.onTimerCancelled()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    fun finishEndOfTrackNow(): Boolean {
        if (!isTimerActive || !isEndOfTrack) return false
        triggerFinish()
        return true
    }

    private fun triggerFinish() {
        handler.removeCallbacks(tickRunnable)
        isTimerActive = false
        isEndOfTrack = false
        remainingSeconds = 0L

        try {
            val player = MusicPlayerManager.player
            if (player != null && player.isPlaying) {
                player.pause()
            }
            MusicPlayerManager.showNotification()
            MusicPlayerManager.updateWidget()
        } catch (_: Exception) {}

        MusicPlayerManager.appContext?.let {
            Toast.makeText(it, "Sleep timer completed. Playback paused.", Toast.LENGTH_LONG).show()
        }

        for (ref in listeners) {
            val listener = ref.get()
            if (listener == null) {
                listeners.remove(ref)
            } else {
                try {
                    listener.onTimerFinished()
                } catch (_: Exception) {}
            }
        }
    }

    private fun notifyTick(seconds: Long) {
        for (ref in listeners) {
            val listener = ref.get()
            if (listener == null) {
                listeners.remove(ref)
            } else {
                try {
                    listener.onTimerTick(seconds)
                } catch (_: Exception) {}
            }
        }
    }

    fun getFormattedRemainingTime(): String {
        if (!isTimerActive) return "Off"
        if (isEndOfTrack) return "End of Track"
        val m = remainingSeconds / 60
        val s = remainingSeconds % 60
        return String.format("%02d:%02d", m, s)
    }
}
