package com.lkjsxc.akebono.media

import android.content.Context

/** What the person set for the picture in a browser. Zero and empty mean automatic. */
class Quality(context: Context) {
    private val saved = context.getSharedPreferences("picture", Context.MODE_PRIVATE)
    var mbps by Number("mbps", 0)
    /** The longer side in pixels. */
    var side by Number("side", 0)
    var fps by Number("fps", 60)
    var h264Only by Number("h264", 0)
    /** How long a browser keeps pictures so as to show them on their beat, in ms. Zero shows each at once. */
    var hold by Number("hold", USUAL_HOLD)

    private inner class Number(val key: String, val usual: Int) {
        operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>) = saved.getInt(key, usual)
        operator fun setValue(owner: Any?, property: kotlin.reflect.KProperty<*>, value: Int) = saved.edit().putInt(key, value).apply()
    }

    companion object {
        /** What may be typed. More than this no browser link has use for, and less shows nothing. */
        val MBPS = 1..150
        val HOLD = 0..500 // web/link.js keeps to the same.
        const val USUAL_HOLD = 10 // The least that took most pictures back onto their beat, see README.
        const val LEAST_SIDE = 320
        const val LEAST_FPS = 5
    }
}
