package com.lkjsxc.akebono

import com.lkjsxc.akebono.moonlight.InputEvent
import com.lkjsxc.akebono.stream.MoonlightInput
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MoonlightInputTest {
    @Test fun quickWheelNotchesAreOneDrag() {
        val sent = mutableListOf<JSONObject>()
        val waiting = mutableListOf<() -> Unit>()
        val input = MoonlightInput({ 1f to 1f }, { _, run -> waiting += run }, { sent += it })
        repeat(2) { input.onInput(InputEvent.Scroll(-120, 0)) }
        waiting.forEach { it() }
        assertEquals("dmmmmmmmmu", sent.joinToString("") { it.getString("k") })
        assertEquals(.5 - .24, sent.last().getDouble("y"), 1e-4)
    }
}
