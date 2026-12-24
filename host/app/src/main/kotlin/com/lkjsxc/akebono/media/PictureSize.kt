package com.lkjsxc.akebono.media

import kotlin.math.roundToInt

/**
 * The size in which the screen is sent: its own if the encoder keeps up with that, so that every pixel arrives as it was drawn. The shape is kept
 * to the pixel that encoders allow (even sides): Android fills any other shape up with black bars and softens the whole picture to fit it.
 */
object PictureSize {
    private val smaller = listOf(2560, 1920, 1600, 1280)

    fun of(width: Int, height: Int, most: Int = 0, able: (Int, Int) -> Boolean): Pair<Int, Int> {
        val long = maxOf(width, height)
        fun at(side: Int): Pair<Int, Int> {
            fun even(value: Int) = (value.toDouble() * side / long / 2).roundToInt() * 2
            return even(width) to even(height)
        }
        val top = if (most in 1 until long) most else long
        val sizes = (listOf(top) + smaller.filter { it < top }).map(::at)
        return sizes.firstOrNull { (x, y) -> able(x, y) } ?: sizes.last()
    }
}
