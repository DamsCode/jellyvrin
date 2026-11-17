package com.quest.jellyvrin

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Works out the room's textures on a background thread. A texture is tens of thousands of pixels, and doing the sums
 * on the thread that draws the frame made every repaint a hitch; now that thread only hands the job over and, a little
 * later, takes the finished picture.
 *
 * There is one job at a time for each [key] (a kind of texture): while one is being worked out, [submit] says no and the
 * caller tries again next time with fresher numbers, instead of queueing up stale ones. The jobs share one thread.
 */
class TexturePainter {
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "TexturePainter").also { it.isDaemon = true } }
    private val busy = ConcurrentHashMap<String, AtomicBoolean>()
    private val finished = ConcurrentHashMap<String, Any>()

    private fun flag(key: String) = busy.getOrPut(key) { AtomicBoolean(false) }

    /** Whether a job of this kind is being worked out right now. */
    fun isBusy(key: String): Boolean = flag(key).get()

    /** Start [compute] for [key] unless one is already running; true if it was started. */
    fun submit(key: String, compute: () -> Any): Boolean {
        val flag = flag(key)
        if (!flag.compareAndSet(false, true)) return false
        try {
            worker.execute {
                try {
                    finished[key] = compute()
                } catch (e: Exception) {
                    try {
                        android.util.Log.w("TexturePainter", "A texture of kind $key could not be worked out: ${e.message}")
                    } catch (_: RuntimeException) {
                        // no logging where there is no Android (unit tests)
                    }
                } finally {
                    flag.set(false)
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            flag.set(false)
            return false
        }
        return true
    }

    /** The finished picture of this kind, if there is one: each is handed over once. */
    fun take(key: String): Any? = finished.remove(key)

    /** Forget pictures that are finished and not yet taken. */
    fun clear() {
        finished.clear()
    }
}
