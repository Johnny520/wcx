package com.Johnny.wcx.utils

import java.util.Locale

/**
 * Port of edge-tts 7.4.3 drm.py (Sec-MS-GEC v2 token).
 * Microsoft Edge TTS rejects the legacy v1 SHA-256 token with WebSocket 403;
 * v2 requires both the custom SHA-256/CS64 digest below and Sec-MS-GEC-Version=2-<Chromium>.
 */
internal object EdgeTtsDrm {
    private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val WIN_EPOCH = 11_644_473_600L
    private const val MASK = 0xFFFFFFFFL
    private const val SHA256_ADJUSTMENT = 0xc9dc06a7L
    private const val SIGMA0_ADJUSTMENT = 0x059c0b80L
    private const val SIGMA1_ADJUSTMENT = 0x000b92c0L
    private const val CS64_FACTOR = 0x82893933L
    private const val CS64_ADJUSTMENT0 = 0xf2f90b1aL
    private const val CS64_ADJUSTMENT1 = 0x0b1a0000L

    private val SHA256_INITIAL = longArrayOf(
        0x6a09e667L, 0xbb67ae85L, 0x3c6ef372L, 0xa54ff53aL, 0x510e527fL, 0x9b05688cL, 0x1f83d9abL, 0x5be0cd19L
    )

    private val SHA256_STATE = longArrayOf(
        0xfd9fbea2L, 0x91243ce7L, 0xbe499094L, 0xcd2e1e0aL, 0x6c006f49L, 0x04bd35abL, 0xfeb0a7e4L, 0x03effbd2L
    )

    private val SHA256_SCHEDULE = longArrayOf(
        0xeb24bf9eL, 0x1558691fL, 0xa0c09ee2L, 0x0cfa32baL, 0xa622ee8cL, 0xd1dd9491L, 0xc0dd25a0L, 0xf9e70ab6L, 0xf0c31573L, 0x7058ce4eL, 0x7188e606L, 0x00e5ab33L, 0xd258b060L, 0x72766564L
    )

    private val SHA256_ROUND_CONSTANTS = longArrayOf(
        0x428a2f98L, 0x71374491L, 0xb5c0fbcfL, 0xe9b5dba5L, 0x3956c25bL, 0x59f111f1L, 0x923f82a4L, 0xab1c5ed5L, 0xd807aa98L, 0x12835b01L, 0x243185beL, 0x550c7dc3L, 0x72be5d74L, 0x80deb1feL, 0x9bdc06a7L, 0xc19bf174L, 0xe49b69c1L, 0xefbe4786L, 0x0fc19dc6L, 0x240ca1ccL, 0x2de92c6fL, 0x4a7484aaL, 0x5cb0a9dcL, 0x76f988daL, 0x983e5152L, 0xa831c66dL, 0xb00327c8L, 0xbf597fc7L, 0xc6e00bf3L, 0xd5a79147L, 0x06ca6351L, 0x14292967L, 0x27b70a85L, 0x2e1b2138L, 0x4d2c6dfcL, 0x53380d13L, 0x650a7354L, 0x766a0abbL, 0x81c2c92eL, 0x92722c85L, 0xa2bfe8a1L, 0xa81a664bL, 0xc24b8b70L, 0xc76c51a3L, 0xd192e819L, 0xd6990624L, 0xf40e3585L, 0x106aa070L, 0x19a4c116L, 0x1e376c08L, 0x2748774cL, 0x34b0bcb5L, 0x391c0cb3L, 0x4ed8aa4aL, 0x5b9cca4fL, 0x682e6ff3L, 0x748f82eeL, 0x78a5636fL, 0x84c87814L, 0x8cc70208L, 0x90befffaL, 0xa4506cebL, 0xbef9a3f7L, 0xc67178f2L
    )

    private val SHA256_BLOCK_CONSTANTS = longArrayOf(
        0x428a2f98L, 0x71374491L, 0xb5c0fbcfL, 0xe9b5dba5L, 0x3956c25bL, 0x59f111f1L, 0x923f82a4L, 0xab1c5ed5L, 0xd807aa98L, 0x12835b01L, 0x243185beL, 0x550c7dc3L, 0x72be5d74L, 0x80deb1feL, 0xc9dc06a7L, 0xc19bf174L, 0xe49b69c1L, 0xefbe4786L, 0x0fc19dc6L, 0x240ca1ccL, 0x2de92c6fL, 0x4a7484aaL, 0x5cb0a9dcL, 0x76f988daL, 0x983e5152L, 0xa831c66dL, 0xb00327c8L, 0xbf597fc7L, 0xc6e00bf3L, 0xd5a79147L, 0x06ca6351L, 0x14292967L, 0x27b70a85L, 0x2e1b2138L, 0x4d2c6dfcL, 0x53380d13L, 0x650a7354L, 0x766a0abbL, 0x81c2c92eL, 0x92722c85L, 0xa2bfe8a1L, 0xa81a664bL, 0xc24b8b70L, 0xc76c51a3L, 0xd192e819L, 0xd6990624L, 0xf40e3585L, 0x106aa070L, 0x19a4c116L, 0x1e376c08L, 0x2748774cL, 0x34b0bcb5L, 0x391c0cb3L, 0x4ed8aa4aL, 0x5b9cca4fL, 0x682e6ff3L, 0x748f82eeL, 0x78a5636fL, 0x84c87814L, 0x8cc70208L, 0x90befffaL, 0xa4506cebL, 0xbef9a3f7L, 0xc67178f2L
    )

    private val CS64_COEFFICIENTS = arrayOf(
        0xe82e91b1L to 0xb32700d0L, 0x44de24c6L to 0x88dff51dL,
        0x3beb65bcL to 0x29514038L, 0xc89c5933L to 0xb328cbdfL,
        0x8d1ec211L to 0xd405b4d5L, 0x314ef5d5L to 0x26e55f3cL,
        0xe92491b1L to 0x607801c6L, 0xf0a5b9d5L to 0x82b2c1fbL,
        0x06064cf3L to 0xfa51a3daL, 0xda79fa60L to 0x207cc464L,
        0xbed20560L to 0x3c3c74f3L, 0x89f9c9f8L to 0xd2d14b61L,
        0x35fa38c6L to 0xbb04a2c1L, 0xcb49e3c6L to 0xc5626167L
    )

    @Volatile
    private var clockSkewSeconds: Double = 0.0

    fun setClockSkewSeconds(skew: Double) {
        clockSkewSeconds = skew
    }

    fun getClockSkewSeconds(): Double = clockSkewSeconds

    /** Generates the Sec-MS-GEC v2 token "<cs64>-<sha256>" for the current (skew-corrected) time. */
    fun generateSecMsGec(): String = generateSecMsGecAt(
        System.currentTimeMillis() / 1000.0 + clockSkewSeconds
    )

    /** Deterministic entry point for tests; [unixSeconds] is the skew-corrected Unix epoch. */
    fun generateSecMsGecAt(unixSeconds: Double): String {
        var ticks = unixSeconds.toLong() + WIN_EPOCH
        ticks -= ticks % 300
        val windowsTicks = ticks * 10_000_000L
        val salt = "$windowsTicks$TRUSTED_CLIENT_TOKEN".toByteArray(Charsets.US_ASCII)
        val digest = sha256Digest(salt)
        val (cs64, sha256) = cs64Digest(salt, digest)
        val cs64Hex = (leHex32(cs64) + leHex32(sha256)).uppercase(Locale.US)
        val shaHex = digest.joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xFF) }
            .uppercase(Locale.US)
        return "$cs64Hex-$shaHex"
    }

    private fun leHex32(value: Long): String = buildString(8) {
        val word = value and MASK
        for (i in 0 until 4) append("%02x".format(Locale.US, (word ushr (8 * i)) and 0xFF))
    }

    private fun rol16(value: Long): Long {
        val v = value and MASK
        return ((v shl 16) or (v ushr 16)) and MASK
    }

    private fun sigma0(value: Long): Long =
        ((value ushr 7) xor (value shl 25) xor (value ushr 18) xor (value shl 14) xor (value ushr 3)) and MASK

    private fun sigma1(value: Long): Long =
        ((value ushr 17) xor (value shl 15) xor (value ushr 19) xor (value shl 13) xor (value ushr 10)) and MASK

    private fun le32(data: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 0 until 4) {
            val index = offset + i
            if (index < data.size) result = result or ((data[index].toLong() and 0xFF) shl (8 * i))
        }
        return result and MASK
    }

    private fun be32(data: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 0 until 4) {
            val index = offset + i
            if (index < data.size) result = (result shl 8) or (data[index].toLong() and 0xFF)
        }
        return result and MASK
    }

    private fun be24(data: ByteArray, offset: Int): Long =
        ((data[offset].toLong() and 0xFF) shl 16) or
            ((data[offset + 1].toLong() and 0xFF) shl 8) or
            (data[offset + 2].toLong() and 0xFF)

    private fun wordsLe4Even(data: ByteArray): LongArray {
        val wordCount = (data.size + 3) / 4
        val count = if (wordCount % 2 == 0) wordCount else wordCount + 1
        val words = LongArray(count)
        for (i in 0 until wordCount) words[i] = le32(data, i * 4)
        return words
    }

    private fun expandSchedule(words: LongArray, firstWord: Int) {
        for (index in firstWord until 64) {
            val x = words[index - 2]
            val y = words[index - 15]
            val s1 = (x ushr 17) xor (x shl 15) xor (x ushr 19) xor (x shl 13) xor (x ushr 10)
            val s0 = (y ushr 7) xor (y shl 25) xor (y ushr 18) xor (y shl 14) xor (y ushr 3)
            words[index] = (s1 + words[index - 7] + s0 + words[index - 16]) and MASK
        }
    }

    private fun sha256Rounds(state: LongArray, words: LongArray, firstRound: Int): LongArray {
        var a = state[0]; var b = state[1]; var c = state[2]; var d = state[3]
        var e = state[4]; var f = state[5]; var g = state[6]; var h = state[7]
        val constants = if (firstRound == 14) SHA256_BLOCK_CONSTANTS else SHA256_ROUND_CONSTANTS
        for (index in firstRound until 64) {
            val rotE = e * 0x100000001L
            val rotA = a * 0x100000001L
            val t1 = (h + ((rotE ushr 6) xor (rotE ushr 11) xor (rotE ushr 25)) +
                (g xor (e and (f xor g))) + constants[index] + words[index])
            val t2 = ((rotA ushr 2) xor (rotA ushr 13) xor (rotA ushr 22)) +
                ((a and b) or (c and (a or b)))
            val oldA = a; val oldB = b; val oldC = c; val oldD = d; val oldE = e; val oldF = f; val oldG = g
            a = (t1 + t2) and MASK
            b = oldA
            c = oldB
            d = oldC
            e = (oldD + t1) and MASK
            f = oldE
            g = oldF
            h = oldG
        }
        return longArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun sha256Init(data: ByteArray): LongArray {
        val words = LongArray(64)
        words[14] = be24(data, 0)
        words[15] = be32(data, 3)
        for (index in 16 until 30) {
            var value = SHA256_SCHEDULE[index - 16]
            if (index - 2 >= 14) {
                value += if (index == 16) sigma1(words[index - 2]) xor SIGMA1_ADJUSTMENT
                else sigma1(words[index - 2])
            }
            if (index - 7 >= 14) value += words[index - 7]
            if (index - 15 >= 14) {
                value += if (index == 29) sigma0(words[index - 15]) xor SIGMA0_ADJUSTMENT
                else sigma0(words[index - 15])
            }
            words[index] = value and MASK
        }
        words[30] = (sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14] +
            SHA256_ADJUSTMENT - SHA256_ROUND_CONSTANTS[14]) and MASK
        expandSchedule(words, 31)
        val working = sha256Rounds(SHA256_STATE, words, 14)
        return LongArray(8) { (SHA256_INITIAL[it] + working[it]) and MASK }
    }

    private fun sha256Digest(data: ByteArray): ByteArray {
        require(data.size >= 7) { "Token salt must contain at least seven bytes" }
        val length = 57 + data.size
        val padZeros = Math.floorMod(55 - length, 64)
        val padded = ByteArray(data.size - 7 + 1 + padZeros + 8)
        var p = 0
        System.arraycopy(data, 7, padded, 0, data.size - 7)
        p += data.size - 7
        padded[p++] = 0x80.toByte()
        p += padZeros
        val bitLength = length * 8L
        for (i in 7 downTo 0) padded[p++] = (bitLength ushr (8 * i)).toByte()
        var state = sha256Init(data.copyOfRange(0, 7))
        var offset = 0
        while (offset < padded.size) {
            val words = LongArray(64)
            for (i in 0 until 16) words[i] = be32(padded, offset + 4 * i)
            expandSchedule(words, 16)
            val working = sha256Rounds(state, words, 0)
            for (i in 0 until 8) state[i] = (state[i] + working[i]) and MASK
            offset += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            val v = state[i]
            out[4 * i] = (v ushr 24).toByte()
            out[4 * i + 1] = (v ushr 16).toByte()
            out[4 * i + 2] = (v ushr 8).toByte()
            out[4 * i + 3] = v.toByte()
        }
        return out
    }

    private fun cs64Digest(data: ByteArray, digest: ByteArray): Pair<Long, Long> {
        val keyA = le32(digest, 0) or 1L
        val keyB = le32(digest, 4) or 1L
        val factors = longArrayOf((keyA * CS64_FACTOR) and MASK, (keyB * CS64_FACTOR) and MASK)
        val terms = ArrayList<Long>()
        val offsets = ArrayList<Long>()
        for (i in CS64_COEFFICIENTS.indices) {
            terms.add((CS64_COEFFICIENTS[i].first * factors[i % 2]) and MASK)
            offsets.add(CS64_COEFFICIENTS[i].second)
        }
        val salted = ByteArray(data.size + 1)
        System.arraycopy(data, 0, salted, 1, data.size)
        val words = wordsLe4Even(salted)
        for (index in words.indices) {
            val word = words[index]
            var term = word * (if (index % 2 == 0) keyA else keyB)
            var offset = rol16(word) * (if (index % 2 == 0) 0xEF0569FBL else 0xC31713DBL)
            if (index == 0) {
                term += CS64_ADJUSTMENT0 * factors[0]
                offset += CS64_ADJUSTMENT1
            }
            terms.add(term and MASK)
            offsets.add(offset and MASK)
        }
        var swapAcc = 0L
        var swapLast = 0L
        var state = 0L
        var acc = 0L
        var index = 0
        while (index < terms.size) {
            val x = terms[index]
            val y = terms[index + 1]
            var t = rol16((offsets[index] + x) and MASK)
            var q = (t * 0x76F50F34L) and MASK
            swapAcc += (rol16(q) * 0xC3EFEA97L + q) and MASK
            t = rol16((offsets[index + 1] + y) and MASK)
            q = (t * 0x1881CE3CL) and MASK
            swapLast = (rol16(q) * 0x35BD1EC9L + q) and MASK
            swapAcc = (swapAcc + swapLast) and MASK

            state = (state * keyA + x) and MASK
            state = (rol16(state) * 0xCF98B111L) and MASK
            state = (rol16(state) * 0x87085B9FL) and MASK
            state = (rol16(state) * 0x12CEB96DL) and MASK
            state = (rol16(state) * 0x257E1D83L) and MASK
            acc += state
            t = (state * keyB + y) and MASK
            t = (rol16(t) * 0xA27416F5L) and MASK
            t = (rol16(t) * 0xD38396FFL) and MASK
            state = (rol16((rol16(t) * 0x7C932B89L) and MASK) * 0xBFA49F69L) and MASK
            acc = (acc + state) and MASK
            index += 2
        }
        return (swapLast xor state) to (swapAcc xor acc)
    }
}
