package com.lkjsxc.akebono.media

import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame.TextureBuffer

/**
 * The screen has one texture. From entry into the callback until the last reader gives it back, another picture cannot arrive.
 * Keep this time apart from gaps in Android's own timestamps. Either can extend across several readings.
 */
class Pace : SurfaceTextureHelper.FrameRefMonitor {
    data class Sample(val count: Int, val gapMs: Long, val sourceGapMs: Long, val repeats: Int, val selected: Int,
        val ageMs: Long, val heldMs: Long, val paintMs: Long)

    private var last = 0L
    private var stamp: Long? = null
    private var texture: Any? = null
    private var count = 0
    private var gap = 0L
    private var sourceGap = 0L
    private var repeats = 0
    private var selected = 0
    private var held = 0L
    private var paint = 0L

    /** False for a repeat: the same screen update may be requested again on joining or after a skip. */
    @Synchronized fun begin(buffer: Any, own: Long, now: Long): Boolean {
        val fresh = own != stamp
        if (last != 0L) gap = maxOf(gap, now - last)
        // A forced frame can have timestamp zero before the first screen update.
        stamp?.takeIf { it > 0L }?.let { sourceGap = maxOf(sourceGap, own - it) }
        if (!fresh) repeats++
        count++
        last = now
        stamp = own
        texture = buffer
        return fresh
    }

    @Synchronized fun selected(paintNs: Long) {
        selected++
        paint = maxOf(paint, paintNs)
    }

    override fun onNewBuffer(buffer: TextureBuffer) {}
    override fun onRetainBuffer(buffer: TextureBuffer) {}
    override fun onReleaseBuffer(buffer: TextureBuffer) {}
    override fun onDestroyBuffer(buffer: TextureBuffer) = released(buffer, System.nanoTime())

    @Synchronized fun released(buffer: Any, now: Long) {
        // Release can run on another thread just after the next callback has begun.
        if (texture !== buffer) return
        held = maxOf(held, now - last)
        texture = null
    }

    @Synchronized fun take(now: Long = System.nanoTime()): Sample {
        fun ms(ns: Long) = Math.round(ns / 1e6)
        val age = if (last == 0L) 0L else now - last
        if (texture != null) held = maxOf(held, age)
        val sample = Sample(count, ms(gap), ms(sourceGap), repeats, selected, ms(age), ms(held), ms(paint))
        count = 0; repeats = 0; selected = 0
        gap = 0; sourceGap = 0; held = 0; paint = 0
        return sample
    }

    @Synchronized fun reset() {
        last = 0; stamp = null; texture = null
        take()
    }
}
