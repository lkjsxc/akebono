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
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import org.json.JSONObject

/**
 * The events of one key, as (action, code, meta). A text field selects only while Shift itself is down:
 * it ignores the Shift that an arrow key claims in its meta state.
 */
internal fun strokes(code: Int, meta: Int): List<Triple<Int, Int, Int>> {
    val key = listOf(Triple(KeyEvent.ACTION_DOWN, code, meta), Triple(KeyEvent.ACTION_UP, code, meta))
    if (meta and KeyEvent.META_SHIFT_ON == 0) return key
    val shift = KeyEvent.KEYCODE_SHIFT_LEFT
    val without = meta and (KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON).inv()
    return listOf(Triple(KeyEvent.ACTION_DOWN, shift, meta)) + key + Triple(KeyEvent.ACTION_UP, shift, without)
}

/** Touches and types for paired viewers, and frames the screen when one connects and while one does so. */
class ControlService : AccessibilityService() {
    companion object {
        @Volatile var instance: ControlService? = null
            private set
        var onChange: (() -> Unit)? = null
    }

    private val main = Handler(Looper.getMainLooper())
    // Typing waits for the app being typed into, so it has a thread of its own.
    private val typing by lazy { Handler(HandlerThread("akebono-typing").apply { start() }.looper) }
    private val touches = Touches()
    private var frame: View? = null
    private var keyboardHidden = false

    override fun onServiceConnected() { instance = this; onChange?.invoke() }
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        onChange?.invoke()
        return false
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private var watched = false
    private val fade = Runnable { unframe() }

    /** The frame is part of the picture, so it does not stay around a game that is only watched: Android's own sign and the notification do. */
    fun watched(now: Boolean) = main.post {
        if (now == watched) return@post
        watched = now
        if (now) return@post frame()
        unframe()
        touches.releaseAll()
        softKeyboardController.showMode = SHOW_MODE_AUTO
        keyboardHidden = false
    }

    private fun frame() {
        main.removeCallbacks(fade)
        main.postDelayed(fade, 3000)
        if (frame != null) return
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
        getSystemService(WindowManager::class.java).addView(view, params)
        frame = view
    }

    private fun unframe() {
        main.removeCallbacks(fade)
        frame?.let(getSystemService(WindowManager::class.java)::removeView)
        frame = null
    }

    /** Whoever touched last. */
    private var toucher: Any? = null

    /** On the main thread, as is [forget], so nothing from a viewer is still on its way here once it is forgotten. */
    fun input(from: Any, m: JSONObject) {
        // akebono's own screens decide who may connect. A viewer may leave them, but not press or type there.
        if (MainActivity.shown && m.optString("k") != "go") return
        if (watched) frame()
        when (m.optString("k")) {
            "d", "m", "u" -> { toucher = from; touches.add(m.getString("k"), m.optInt("i"), m.optDouble("x"), m.optDouble("y")) }
            "x" -> touches.releaseAll()
            "go" -> when (m.optString("to")) {
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            }
            "text", "key" -> if (Build.VERSION.SDK_INT >= 33) {
                // Whoever types from afar has a keyboard; this one would only cover the picture.
                if (!keyboardHidden) keyboardHidden = softKeyboardController.setShowMode(SHOW_MODE_HIDDEN)
                typing.postAtTime({ if (!MainActivity.shown) type(m) }, from, SystemClock.uptimeMillis())
            }
        }
    }

    fun forget(from: Any) {
        typing.removeCallbacksAndMessages(from)
        if (toucher === from) { toucher = null; touches.drop() } // Not what another viewer is holding.
    }

    /** For akebono's own screens: ends a press that began before they appeared. */
    fun release() {
        touches.drop()
        // Somebody at the device may have to type here.
        softKeyboardController.showMode = SHOW_MODE_AUTO
        keyboardHidden = false
    }

    private var keyPending = false

    private fun type(m: JSONObject) {
        if (Build.VERSION.SDK_INT < 33) return
        val field = inputMethod?.currentInputConnection ?: return
        if (m.getString("k") == "text") {
            // A key takes one more step through the app's queue than text does. Two round trips let it land first.
            if (keyPending) repeat(2) { field.getSurroundingText(0, 0, 0) }
            keyPending = false
            field.commitText(m.optString("s").take(4000), 1, null)
            return
        }
        val now = SystemClock.uptimeMillis()
        for ((action, code, meta) in strokes(m.optInt("c"), m.optInt("meta"))) {
            field.sendKeyEvent(KeyEvent(now, now, action, code, 0, meta))
        }
        keyPending = true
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
                "u" -> fingers[id]?.let {
                    if (it.lifting) return@let
                    // A stroke that goes nowhere before the lift would take the speed out of a flick.
                    if ((it.ahead.lastOrNull() ?: (it.x to it.y)) != x to y) it.ahead += x to y
                    it.lifting = true
                }
            }
            pump()
        }

        /** Lifts what is pressed; what has not touched the screen yet never will. */
        fun drop() { fingers.values.removeIf { it.stroke == null }; releaseAll() }

        fun releaseAll() { fingers.values.forEach { it.lifting = true }; pump() }

        private fun pump() {
            if (busy || fingers.values.none { it.stroke == null || it.ahead.isNotEmpty() || it.lifting }) return
            val gesture = GestureDescription.Builder()
            val moving = fingers.values.any { it.stroke != null && it.ahead.isNotEmpty() }
            // Android cancels everything if a finger joins at the very start of a continued gesture.
            val joinAt = if (fingers.values.any { it.stroke != null }) 1L else 0L
            val duration = if (moving) 8L else 1L + joinAt
            val lifted = mutableListOf<Int>()
            for ((id, finger) in fingers) {
                val path = Path().apply { moveTo(finger.x, finger.y); lineTo(finger.x, finger.y) }
                for ((x, y) in finger.ahead) { path.lineTo(x, y); finger.x = x; finger.y = y }
                finger.ahead.clear()
                val more = !finger.lifting
                val stroke = finger.stroke?.continueStroke(path, 0, duration, more)
                    ?: GestureDescription.StrokeDescription(path, joinAt, duration - joinAt, more)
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
