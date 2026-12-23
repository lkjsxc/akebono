package com.lkjsxc.akebono.stream

import com.lkjsxc.akebono.moonlight.Controls
import com.lkjsxc.akebono.moonlight.InputEvent
import com.lkjsxc.akebono.moonlight.InputEvent.Phase
import org.json.JSONObject

/**
 * Turns Moonlight's mouse, touch and keyboard into the messages the browser viewer
 * sends. Android has no pointer for an app to move, so the left button is a finger,
 * the right one is Back and the middle one Home.
 * [shape] gives the screen's and the picture's width / height.
 */
class MoonlightInput(
    private val shape: () -> Pair<Float, Float>,
    private val later: (Long, () -> Unit) -> Unit,
    private val send: (JSONObject) -> Unit,
) : Controls {
    // Apart from the numbers browsers use, as both may be connected.
    private companion object { const val TOUCH = 200; const val MOUSE = 232; const val WHEEL = 233; const val PEN = 234 }
    private var x = .5f
    private var y = .5f
    private var held = false

    /** Where the finger that stands for the wheel is, while it is down. */
    private var wheel: Pair<Float, Float>? = null
    private var turns = 0

    @Synchronized override fun onInput(event: InputEvent) {
        when (event) {
            is InputEvent.MouseTo -> move(event.x, event.y)
            is InputEvent.MouseBy -> { val (_, picture) = shape(); move(x + event.dx / 1280f, y + event.dy / 1280f * picture) }
            is InputEvent.MouseButton -> when (event.button) {
                1 -> { held = event.down; finger(if (event.down) "d" else "u", MOUSE, x, y) }
                2 -> if (event.down) go("home")
                3, 4 -> if (event.down) go("back")
            }
            is InputEvent.Scroll -> scroll(event)
            is InputEvent.Touch -> touch(event.phase, TOUCH + (event.id and 31), event.x, event.y)
            is InputEvent.Pen -> touch(event.phase, PEN, event.x, event.y)
            is InputEvent.Text -> send(JSONObject().put("k", "text").put("s", event.text))
            is InputEvent.Key -> key(event)
            is InputEvent.Gamepad -> Unit // Android offers an app no way to press gamepad buttons.
            InputEvent.ReleaseAll -> { held = false; wheel = null; send(JSONObject().put("k", "x")) }
        }
    }

    private fun move(toX: Float, toY: Float) {
        x = toX.coerceIn(0f, 1f); y = toY.coerceIn(0f, 1f)
        if (held) finger("m", MOUSE, x, y)
    }

    private fun touch(phase: Phase, id: Int, x: Float, y: Float) = when (phase) {
        Phase.DOWN -> finger("d", id, x, y)
        Phase.MOVE -> finger("m", id, x, y)
        Phase.UP, Phase.CANCEL -> finger("u", id, x, y)
        Phase.CANCEL_ALL -> send(JSONObject().put("k", "x"))
        Phase.HOVER, Phase.LEAVE, Phase.BUTTON -> Unit
    }

    /** The screen sits centred in the picture with bars at two sides. */
    private fun finger(kind: String, id: Int, px: Float, py: Float) {
        val (screen, picture) = shape()
        val sx = if (screen < picture) (px - .5f) * picture / screen + .5f else px
        val sy = if (screen > picture) (py - .5f) * screen / picture + .5f else py
        if (kind == "d" && (sx !in 0f..1f || sy !in 0f..1f)) return
        send(JSONObject().put("k", kind).put("i", id).put("x", sx.coerceIn(0f, 1f).toDouble()).put("y", sy.coerceIn(0f, 1f).toDouble()))
    }

    /** The wheel is a finger that starts at the pointer, moves with each notch, and lifts when the wheel has been still. */
    private fun scroll(event: InputEvent.Scroll) {
        val dx = -event.horizontal / 120f * .12f
        val dy = event.vertical / 120f * .12f
        val (fromX, fromY) = wheel ?: (x to y).also { finger("d", WHEEL, x, y) }
        for (step in 1..4) finger("m", WHEEL, fromX + dx * step / 4, fromY + dy * step / 4)
        wheel = fromX + dx to fromY + dy
        val turn = ++turns
        // At the edge there is no way left; the next notch starts again from the pointer.
        if (fromX + dx !in 0f..1f || fromY + dy !in 0f..1f) liftWheel() else later(150) { synchronized(this) { if (turn == turns) liftWheel() } }
    }

    private fun liftWheel() {
        val (atX, atY) = wheel ?: return
        wheel = null
        finger("u", WHEEL, atX, atY)
    }

    private fun go(to: String) = send(JSONObject().put("k", "go").put("to", to))

    private fun key(event: InputEvent.Key) {
        if (!event.down) return
        val shift = event.modifiers and 1 != 0
        val command = event.modifiers and (2 or 4 or 8) != 0
        val typed = Keys.typed(event.code, shift)
        if (typed != null && !command) return send(JSONObject().put("k", "text").put("s", typed.toString()))
        if (event.code == 0x1b) return go("back")
        val code = Keys.android(event.code) ?: return
        // KeyEvent.META_SHIFT_ON, META_CTRL_ON, META_ALT_ON
        val meta = (if (shift) 1 else 0) or (if (event.modifiers and 2 != 0) 0x1000 else 0) or (if (event.modifiers and 4 != 0) 2 else 0)
        send(JSONObject().put("k", "key").put("c", code).put("meta", meta))
    }
}

/** Windows virtual key codes, US layout: Moonlight sends positions on that layout. */
object Keys {
    private val marks = mapOf(
        0xba to ";:", 0xbb to "=+", 0xbc to ",<", 0xbd to "-_", 0xbe to ".>", 0xbf to "/?", 0xc0 to "`~",
        0xdb to "[{", 0xdc to "\\|", 0xdd to "]}", 0xde to "'\"", 0x20 to "  ",
        0x6a to "**", 0x6b to "++", 0x6d to "--", 0x6e to "..", 0x6f to "//",
    )
    private val named = mapOf(
        0x08 to 67, 0x09 to 61, 0x0d to 66, 0x21 to 92, 0x22 to 93, 0x23 to 123, 0x24 to 122,
        0x25 to 21, 0x26 to 19, 0x27 to 22, 0x28 to 20, 0x2d to 124, 0x2e to 112,
    )

    fun typed(code: Int, shift: Boolean): Char? = when (code) {
        in 0x41..0x5a -> if (shift) code.toChar() else code.toChar().lowercaseChar()
        in 0x30..0x39 -> if (shift) ")!@#$%^&*("[code - 0x30] else code.toChar()
        in 0x60..0x69 -> '0' + (code - 0x60)
        else -> marks[code]?.get(if (shift) 1 else 0)
    }

    fun android(code: Int): Int? = when (code) {
        in 0x41..0x5a -> 29 + code - 0x41
        in 0x30..0x39 -> 7 + code - 0x30
        in 0x70..0x7b -> 131 + code - 0x70
        else -> named[code]
    }
}
