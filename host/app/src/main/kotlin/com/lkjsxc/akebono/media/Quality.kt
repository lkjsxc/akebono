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

    private inner class Number(val key: String, val usual: Int) {
        operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>) = saved.getInt(key, usual)
        operator fun setValue(owner: Any?, property: kotlin.reflect.KProperty<*>, value: Int) = saved.edit().putInt(key, value).apply()
    }
}
