package com.lkjsxc.akebono

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.sin

/** Debug builds only: reports what arrives, as JSON in the log under "try", and plays a 1 kHz tone. For tools/try.mjs. */
class TryActivity : Activity() {
    private var tone: AudioTrack? = null

    private fun say(kind: String, fill: JSONObject.() -> Unit) { Log.i("try", JSONObject().put("k", kind).apply(fill).toString()) }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val field = EditText(this).apply {
            textSize = 24f
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable) = say("text") {
                    put("n", s.length).put("hash", s.toString().hashCode())
                    if (s.length < 1000) put("s", s.toString()) // The log cuts an entry at about 4000 bytes.
                }
            })
        }
        val pad = View(this).apply {
            setBackgroundColor(0xFFDCD4C6.toInt())
            setOnTouchListener { v, e ->
                val at = IntArray(2).also(v::getLocationOnScreen)
                say("touch") {
                    put("a", MotionEvent.actionToString(e.actionMasked)).put("t", e.eventTime - e.downTime)
                    put("p", JSONArray((0 until e.pointerCount).map { JSONArray(listOf(e.getX(it).toInt() + at[0], e.getY(it).toInt() + at[1])) }))
                    put("n", e.historySize + 1)
                }
                true
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(field, LinearLayout.LayoutParams(-1, -2))
            addView(pad, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        field.requestFocus()
        val rate = 48_000
        val wave = ShortArray(rate) { (sin(2 * PI * 1000 * it / rate) * 12_000).toInt().toShort() }
        tone = AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(wave.size * 2)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .build().apply { write(wave, 0, wave.size); setLoopPoints(0, wave.size, -1); play() }
        say("ready") {}
    }

    override fun onDestroy() { super.onDestroy(); tone?.release() }
}
