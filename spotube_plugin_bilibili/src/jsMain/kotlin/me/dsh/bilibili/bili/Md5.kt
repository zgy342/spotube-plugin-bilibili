package me.dsh.bilibili.bili

/**
 * Minimal MD5 (RFC 1321) so the plugin does not depend on the host CryptoAPI.
 * Only used for Bilibili's WBI `w_rid` signature.
 */
internal object Md5 {
    private val S = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    )

    private val K = IntArray(64) { i ->
        val v = kotlin.math.abs(kotlin.math.sin((i + 1).toDouble())) * 4294967296.0
        v.toLong().toInt()
    }

    fun hex(input: ByteArray): String {
        val digest = digest(input)
        val sb = StringBuilder(32)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v shr 4])
            sb.append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    fun hex(input: String): String = hex(input.encodeToByteArray())

    private fun digest(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8L
        val padLen = ((56 - (input.size + 1) % 64) + 64) % 64
        val msg = ByteArray(input.size + 1 + padLen + 8)
        input.copyInto(msg, 0)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            msg[msg.size - 8 + i] = ((bitLen ushr (8 * i)) and 0xFF).toByte()
        }

        var a0 = 0x67452301
        var b0 = 0xefcdab89.toInt()
        var c0 = 0x98badcfe.toInt()
        var d0 = 0x10325476

        val m = IntArray(16)
        var offset = 0
        while (offset < msg.size) {
            for (i in 0 until 16) {
                val j = offset + i * 4
                m[i] = (msg[j].toInt() and 0xFF) or
                    ((msg[j + 1].toInt() and 0xFF) shl 8) or
                    ((msg[j + 2].toInt() and 0xFF) shl 16) or
                    ((msg[j + 3].toInt() and 0xFF) shl 24)
            }

            var a = a0
            var b = b0
            var c = c0
            var d = d0

            for (i in 0 until 64) {
                var f: Int
                val g: Int
                when (i) {
                    in 0..15 -> {
                        f = (b and c) or (b.inv() and d)
                        g = i
                    }
                    in 16..31 -> {
                        f = (d and b) or (d.inv() and c)
                        g = (5 * i + 1) % 16
                    }
                    in 32..47 -> {
                        f = b xor c xor d
                        g = (3 * i + 5) % 16
                    }
                    else -> {
                        f = c xor (b or d.inv())
                        g = (7 * i) % 16
                    }
                }

                f += a + K[i] + m[g]
                a = d
                d = c
                c = b
                b += rotl(f, S[i])
            }

            a0 += a
            b0 += b
            c0 += c
            d0 += d
            offset += 64
        }

        val out = ByteArray(16)
        val words = intArrayOf(a0, b0, c0, d0)
        for (i in 0 until 4) {
            val w = words[i]
            out[i * 4] = (w and 0xFF).toByte()
            out[i * 4 + 1] = ((w ushr 8) and 0xFF).toByte()
            out[i * 4 + 2] = ((w ushr 16) and 0xFF).toByte()
            out[i * 4 + 3] = ((w ushr 24) and 0xFF).toByte()
        }
        return out
    }

    private fun rotl(x: Int, c: Int): Int = (x shl c) or (x ushr (32 - c))

    private const val HEX = "0123456789abcdef"
}
