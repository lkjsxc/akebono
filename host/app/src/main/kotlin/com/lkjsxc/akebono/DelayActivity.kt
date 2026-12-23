package com.lkjsxc.akebono

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import com.lkjsxc.akebono.media.MediaTiming

/**
 * The far end of the delay measurement: black turns white, and back, the moment
 * a touch arrives. Only adb can open it.
 */
class DelayActivity : Activity() {
    override fun onResume() {
        super.onResume()
        MediaTiming.testing(true)
    }

    override fun onPause() {
        MediaTiming.testing(false)
        super.onPause()
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        var white = false
        val view = View(this).apply { setBackgroundColor(Color.BLACK) }
        view.viewTreeObserver.addOnDrawListener { MediaTiming.draw() }
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                MediaTiming.touch()
                white = !white
                view.setBackgroundColor(if (white) Color.WHITE else Color.BLACK)
            }
            true
        }
        setContentView(view)
    }
}
