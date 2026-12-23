package com.lkjsxc.akebono.moonlight

/** Reed-Solomon over GF(2^8), polynomial 0x11d. Parity shard j is the sum of matrix[j][i] * data shard i. */
internal class Fec(private val matrix: Array<IntArray>) {
    /** The Cauchy matrix the client uses for video. */
    constructor(data: Int, parity: Int) : this(Array(parity) { j -> IntArray(data) { i -> inverse((parity + i) xor j) } })

    fun parity(data: List<ByteArray>, size: Int): List<ByteArray> = matrix.map { row ->
        val out = ByteArray(size)
        for ((i, shard) in data.withIndex()) {
            val table = PRODUCTS[row[i]]
            for (k in 0 until minOf(size, shard.size)) out[k] = (out[k].toInt() xor table[shard[k].toInt() and 255].toInt()).toByte()
        }
        out
    }

    companion object {
        private val exp = IntArray(510)
        private val log = IntArray(256)
        init {
            var x = 1
            for (i in 0 until 255) {
                exp[i] = x; exp[i + 255] = x; log[x] = i
                x = x shl 1
                if (x > 255) x = x xor 0x11d
            }
        }
        fun multiply(a: Int, b: Int) = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]
        fun inverse(a: Int) = exp[255 - log[a]]
        private val PRODUCTS = Array(256) { a -> ByteArray(256) { b -> multiply(a, b).toByte() } }

        /** Audio always uses four data and two parity shards with these fixed factors. */
        val audio = Fec(arrayOf(intArrayOf(0x77, 0x40, 0x38, 0x0e), intArrayOf(0xc7, 0xa7, 0x0d, 0x6c)))
    }
}
