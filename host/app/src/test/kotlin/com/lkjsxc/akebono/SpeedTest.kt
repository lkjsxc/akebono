package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.Pace
import com.lkjsxc.akebono.media.Speed
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedTest {
    private fun reading(frames: Long, seconds: Double, encoder: String = "c2.a", roundTrip: Double? = null) =
        Speed.Reading("H264", encoder, true, 720, 1600, frames, seconds, 30.0, roundTrip, false)

    @Test fun everyIntervalCountsOnItsOwn() {
        val speed = Speed()
        speed.add(reading(100, 0.5, roundTrip = 20.0))   // 5 ms each
        speed.add(reading(100, 0.5))                     // A still screen says nothing.
        speed.add(reading(200, 1.3, roundTrip = 30.0))   // 8 ms each
        speed.add(reading(10, 0.2, encoder = "c2.b"))    // 20 ms each, from new totals
        val result = speed.result()!!
        assertEquals(8.0, result.getDouble("encodeMs"), 0.0)
        assertEquals(20.0, result.getDouble("encodeWorstMs"), 0.0)
        assertEquals(25.0, result.getDouble("roundTripMs"), 0.0)
        assertEquals("c2.b", result.getString("encoder"))
    }

    @Test fun theViewerAddsOnlyItsNumbers() {
        val speed = Speed().apply { add(reading(100, 0.5)) }
        speed.seen(JSONObject().put("bufferMs", 3.5).put("decoder", "FFmpeg <b>").put("hardware", false).put("frames", "many").put("other", 1))
        val viewer = speed.result()!!.getJSONObject("viewer")
        assertEquals(setOf("bufferMs", "decoder", "hardware"), viewer.keys().asSequence().toSet())
        assertEquals("FFmpeg b", viewer.getString("decoder"))
    }

    @Test fun everySecondIsKeptOnBothSides() {
        val speed = Speed().apply {
            add(reading(100, 0.5))
            add(reading(160, 0.8).copy(atSeconds = 1.0), Pace.Sample(120, 9, 8, 0, 60, 5, 11, 3))
            add(reading(219, 1.1).copy(atSeconds = 2.02), Pace.Sample(118, 25, 17, 1, 59, 1, 18, 6))
        }
        speed.seen(JSONObject("""{"each":[[60,17,2,1,1005,235,61,60,0,1],[59,17,"x"],"y",[48,21,14]]}"""))
        val lines = speed.result()!!.let { r -> r.keys().asSequence().filter { it.startsWith("perSecond") }.map(r::getString).toSet() }
        assertEquals(setOf("1/1000/120/9/8/5/11/3/0/60/60/5.0/-/720x1600 2/1020/118/25/17/1/18/6/1/59/59/5.1/-/720x1600",
            "60/17/2/1/1005/235/61/60/0/1 48/21/14/-/-/-/-/-/-/-"), lines)
    }

    @Test fun theViewerIsToldOneSecondAtATime() {
        val sample = Pace.Sample(60, 18, 18, 0, 60, 3, 8, 1)
        val speed = Speed().apply { add(reading(100, 0.5), sample) }
        assertNull(speed.flow) // Totals since the start are not a second.
        speed.add(reading(140, 0.9), sample.copy(count = 58, gapMs = 20))
        val told = speed.flow!!
        assertEquals("flow", told.getString("k"))
        assertEquals(listOf(58, 40), listOf(told.getInt("screen"), told.getInt("sent")))
        assertEquals(10.0, told.getDouble("encodeMs"), 0.0)
        speed.add(reading(5, 0.1, encoder = "c2.b"), sample)
        assertNull(speed.flow)
    }

    @Test fun nothingSentIsNoResult() {
        assertNull(Speed().result())
        assertNull(Speed().apply { add(reading(0, 0.0)) }.result())
    }

    @Test fun idleReadingsDoNotEraseTheLastKnownSize() {
        val speed = Speed()
        speed.add(reading(1, .02))
        speed.add(reading(2, .04).copy(width = 1600, height = 720))
        repeat(5) { speed.add(reading(2, .04).copy(width = 0, height = 0)) }
        val result = speed.result()!!
        assertEquals(1600, result.getInt("width"))
        assertEquals(720, result.getInt("height"))
        val unknown = Speed().apply { add(reading(1, .02).copy(width = 0)) }.result()!!
        assertEquals(0, unknown.getInt("width"))
        assertEquals(0, unknown.getInt("height"))
    }

    @Test fun onlyTheNewestAreKept() {
        var all = JSONArray()
        for (i in 1..25) all = Speed.keep(all, JSONObject().put("n", i))
        assertEquals(20, all.length())
        assertEquals(25, all.getJSONObject(0).getInt("n"))
    }
}
