package com.lkjsxc.akebono

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import org.json.JSONObject

/** Touches and types for paired viewers, and frames the screen while one is connected. */
class ControlService : AccessibilityService() {
    companion object {
        @Volatile var instance: ControlService? = null
            private set
        var onChange: (() -> Unit)? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private val touches = Touches()
    private var frame: View? = null

    override fun onServiceConnected() { instance = this; onChange?.invoke() }
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        onChange?.invoke()
        return false
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun showFrame(show: Boolean) = main.post {
        val windows = getSystemService(WindowManager::class.java)
        if (show && frame == null) {
            val view = View(this).apply {
                background = GradientDrawable().apply {
                    setStroke((3 * resources.displayMetrics.density).toInt(), Color.rgb(0xD8, 0x43, 0x2B))
                }
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
            windows.addView(view, params)
            frame = view
        } else if (!show) {
            frame?.let(windows::removeView)
            frame = null
            touches.releaseAll()
        }
    }

    fun input(m: JSONObject) = main.post {
        when (m.optString("k")) {
            "d", "m", "u" -> touches.add(m.getString("k"), m.optInt("i"), m.optDouble("x"), m.optDouble("y"))
            "x" -> touches.releaseAll()
            "go" -> when (m.optString("to")) {
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            }
            "text" -> if (Build.VERSION.SDK_INT >= 33) {
                inputMethod?.currentInputConnection?.commitText(m.optString("s").take(4000), 1, null)
            }
            "key" -> if (Build.VERSION.SDK_INT >= 33) {
                val code = m.optInt("c")
                val meta = m.optInt("meta")
                val now = android.os.SystemClock.uptimeMillis()
                inputMethod?.currentInputConnection?.let {
                    it.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
                    it.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
                }
            }
        }
    }

    /**
     * Turns a live stream of pointer events into gestures. Android accepts one
     * gesture at a time, so each carries all movement since the one before and
     * continues its strokes: a drag follows the finger instead of replaying later.
     */
    private inner class Touches {
        private inner class Finger(var x: Float, var y: Float) {
            val ahead = ArrayDeque<Pair<Float, Float>>()
            var stroke: GestureDescription.StrokeDescription? = null
            var lifting = false
        }

        private val fingers = linkedMapOf<Int, Finger>()
        private var busy = false
        private val screen = Point()

        fun add(kind: String, id: Int, nx: Double, ny: Double) {
            if (nx.isNaN() || ny.isNaN()) return
            @Suppress("DEPRECATION")
            getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(screen)
            val x = (nx.coerceIn(0.0, 1.0) * (screen.x - 1)).toFloat()
            val y = (ny.coerceIn(0.0, 1.0) * (screen.y - 1)).toFloat()
            when (kind) {
                "d" -> if (id !in fingers && fingers.size < GestureDescription.getMaxStrokeCount()) fingers[id] = Finger(x, y)
                "m" -> fingers[id]?.let { if (!it.lifting) it.ahead += x to y }
                "u" -> fingers[id]?.let { if (!it.lifting) { it.ahead += x to y; it.lifting = true } }
            }
            pump()
        }

        fun releaseAll() { fingers.values.forEach { it.lifting = true }; pump() }

        private fun pump() {
            if (busy || fingers.values.none { it.stroke == null || it.ahead.isNotEmpty() || it.lifting }) return
            val gesture = GestureDescription.Builder()
            val moving = fingers.values.any { it.stroke != null && it.ahead.isNotEmpty() }
            val duration = if (moving) 8L else 1L
            val lifted = mutableListOf<Int>()
            for ((id, finger) in fingers) {
                val path = Path().apply { moveTo(finger.x, finger.y); lineTo(finger.x, finger.y) }
                for ((x, y) in finger.ahead) { path.lineTo(x, y); finger.x = x; finger.y = y }
                finger.ahead.clear()
                val more = !finger.lifting
                val stroke = finger.stroke?.continueStroke(path, 0, duration, more)
                    ?: GestureDescription.StrokeDescription(path, 0, duration, more)
                finger.stroke = stroke
                if (!more) lifted += id
                gesture.addStroke(stroke)
            }
            lifted.forEach(fingers::remove)
            busy = dispatchGesture(gesture.build(), object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { busy = false; pump() }
                // The person touching the phone wins: drop what was held.
                override fun onCancelled(d: GestureDescription?) { busy = false; fingers.clear() }
            }, main)
            if (!busy) fingers.clear()
        }
    }
}
