package com.lkjsxc.akebono.moonlight

import com.lkjsxc.akebono.moonlight.InputEvent.Phase
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads the body of an input message. Unknown kinds give null. */
internal object InputReader {
    fun read(body: ByteArray): InputEvent? {
        val b = ByteBuffer.wrap(body)
        val size = b.int
        if (size < 4 || size > b.remaining()) return null
        b.limit(4 + size)
        b.order(ByteOrder.LITTLE_ENDIAN)
        val kind = b.int
        return when (kind) {
            3, 4 -> { b.get(); val code = b.short.toInt() and 0xff; InputEvent.Key(code, kind == 3, b.get().toInt() and 15) }
            5 -> big(b) {
                val x = short.toFloat(); val y = short.toFloat(); short
                val w = short.toFloat(); val h = short.toFloat()
                if (w <= 0 || h <= 0) null else InputEvent.MouseTo((x / w).coerceIn(0f, 1f), (y / h).coerceIn(0f, 1f))
            }
            7 -> big(b) { InputEvent.MouseBy(short.toInt(), short.toInt()) }
            8, 9 -> InputEvent.MouseButton(b.get().toInt(), kind == 8)
            0x0a -> big(b) { InputEvent.Scroll(short.toInt(), 0) }
            0x55000001 -> big(b) { InputEvent.Scroll(0, short.toInt()) }
            0x17 -> InputEvent.Text(String(ByteArray(b.remaining()).also(b::get)).trimEnd('\u0000'))
            0x0c -> {
                b.short; val index = b.short.toInt(); b.short; b.short
                val low = b.short.toInt() and 0xffff
                val left = b.get().toInt() and 255; val right = b.get().toInt() and 255
                val axes = List(4) { b.short.toInt() }
                b.short
                val high = if (b.remaining() >= 2) b.short.toInt() and 0xffff else 0
                InputEvent.Gamepad(index, low or (high shl 16), left, right, axes)
            }
            0x55000002 -> {
                val phase = phase(b.get()) ?: return null
                b.get(); b.short
                InputEvent.Touch(phase, b.int, share(b.float), share(b.float), share(b.float))
            }
            0x55000003 -> {
                val phase = phase(b.get()) ?: return null
                b.get(); b.short
                InputEvent.Pen(phase, share(b.float), share(b.float), share(b.float))
            }
            else -> null
        }
    }

    private inline fun <T> big(b: ByteBuffer, read: ByteBuffer.() -> T): T = b.order(ByteOrder.BIG_ENDIAN).read()
    private fun phase(value: Byte) = Phase.entries.getOrNull(value.toInt())
    private fun share(value: Float) = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
}
