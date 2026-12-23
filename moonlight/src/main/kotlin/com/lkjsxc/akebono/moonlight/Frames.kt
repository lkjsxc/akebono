package com.lkjsxc.akebono.moonlight

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Encoded frames on their way to the network. Never builds up delay: when the network falls behind, everything waiting is
 * dropped. The client cannot notice that, and each frame builds on the one before, so nothing follows until a key frame.
 */
internal class Frames(private val requestKeyFrame: () -> Unit) {
    private val waiting = ArrayBlockingQueue<Pair<ByteArray, Boolean>>(4)
    // Only the encoder's thread uses these two.
    private var needKey = true
    private var askedAt: Long? = null

    /** [now] is in milliseconds. */
    fun put(frame: ByteArray, key: Boolean, now: Long = System.nanoTime() / 1_000_000) {
        if (key) needKey = false
        if (!needKey) {
            if (waiting.offer(frame to key)) return
            waiting.clear()
            if (key) { waiting.offer(frame to true); return }
            needKey = true
            askedAt = null
        }
        // Frames already in the encoder still come out first; asking at each would bring several key frames.
        if (askedAt.let { it != null && now - it < 500 }) return
        askedAt = now
        requestKeyFrame()
    }

    fun take(ms: Long): Pair<ByteArray, Boolean>? = waiting.poll(ms, TimeUnit.MILLISECONDS)
}
