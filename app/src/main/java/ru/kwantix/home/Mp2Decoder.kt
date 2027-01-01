package ru.kwantix.home

import kotlin.math.cos

/**
 * Декодер MPEG-1/2 Audio Layer II (MP2).
 *
 * Это порт на Kotlin библиотеки kjmp2 1.1 (Copyright (C) 2006-2013
 * Martin J. Fiedler <martin.fiedler@gmx.net>), распространяемой по
 * лицензии zlib. Порт является изменённой версией: глобальные буферы
 * оригинала перенесены в поля экземпляра класса, добавлена проверка
 * границ входного буфера и чтение заголовка для определения параметров.
 *
 * Лицензия zlib (текст оригинала):
 *   This software is provided 'as-is', without any express or implied
 *   warranty. In no event will the authors be held liable for any damages
 *   arising from the use of this software.
 *   Permission is granted to anyone to use this software for any purpose,
 *   including commercial applications, and to alter it and redistribute it
 *   freely, subject to the following restrictions:
 *   1. The origin of this software must not be misrepresented; you must not
 *      claim that you wrote the original software. If you use this software
 *      in a product, an acknowledgment in the product documentation would
 *      be appreciated but is not required.
 *   2. Altered source versions must be plainly marked as such, and must not
 *      be misrepresented as being the original software.
 *   3. This notice may not be removed or altered from any source
 *      distribution.
 *
 * Декодер выдаёт всегда 1152 стерео-кадра (2304 short) на MP2-фрейм,
 * даже для моно-потоков. Не потокобезопасен: один экземпляр на рендерер.
 */
internal class Mp2FrameDecoder {
    companion object {
        const val SAMPLES_PER_FRAME = 1152
        const val PCM_SHORTS_PER_FRAME = SAMPLES_PER_FRAME * 2
        const val MAX_FRAME_SIZE = 1440

        private const val STEREO = 0
        private const val JOINT_STEREO = 1
        private const val DUAL_CHANNEL = 2
        private const val MONO = 3

        private val SAMPLE_RATES = intArrayOf(
            44100, 48000, 32000, 0,
            22050, 24000, 16000, 0
        )

        private val BITRATES = intArrayOf(
            32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384,
            8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160
        )

        private val SCF_BASE = intArrayOf(0x02000000, 0x01965FEA, 0x01428A30)

        // quantizer lookup, step 1: bitrate classes
        private val QUANT_LUT_STEP1 = arrayOf(
            intArrayOf(0, 0, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2),
            intArrayOf(0, 0, 0, 0, 0, 0, 1, 1, 1, 2, 2, 2, 2, 2)
        )

        private const val QUANT_TAB_A = 27 or 64
        private const val QUANT_TAB_B = 30 or 64
        private const val QUANT_TAB_C = 8
        private const val QUANT_TAB_D = 12

        private val QUANT_LUT_STEP2 = arrayOf(
            intArrayOf(QUANT_TAB_C, QUANT_TAB_C, QUANT_TAB_D),
            intArrayOf(QUANT_TAB_A, QUANT_TAB_A, QUANT_TAB_A),
            intArrayOf(QUANT_TAB_B, QUANT_TAB_A, QUANT_TAB_B)
        )

        // (upper 4 bits: nbal, lower 4 bits: row index)
        private val QUANT_LUT_STEP3 = arrayOf(
            intArrayOf(0x44, 0x44) + IntArray(10) { 0x34 },
            intArrayOf(0x43, 0x43, 0x43) + IntArray(8) { 0x42 } +
                IntArray(12) { 0x31 } + IntArray(7) { 0x20 },
            intArrayOf(0x45, 0x45, 0x45, 0x45) + IntArray(7) { 0x34 } +
                IntArray(19) { 0x24 }
        )

        private val QUANT_LUT_STEP4 = arrayOf(
            intArrayOf(0, 1, 2, 17),
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 17),
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 17),
            intArrayOf(0, 1, 3, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17),
            intArrayOf(0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 17),
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15)
        )

        private class QuantizerSpec(val nlevels: Int, val grouping: Boolean, val cwBits: Int)

        // Индекс в таблице = номер квантователя - 1.
        private val QUANTIZER_TABLE = arrayOf(
            QuantizerSpec(3, true, 5),
            QuantizerSpec(5, true, 7),
            QuantizerSpec(7, false, 3),
            QuantizerSpec(9, true, 10),
            QuantizerSpec(15, false, 4),
            QuantizerSpec(31, false, 5),
            QuantizerSpec(63, false, 6),
            QuantizerSpec(127, false, 7),
            QuantizerSpec(255, false, 8),
            QuantizerSpec(511, false, 9),
            QuantizerSpec(1023, false, 10),
            QuantizerSpec(2047, false, 11),
            QuantizerSpec(4095, false, 12),
            QuantizerSpec(8191, false, 13),
            QuantizerSpec(16383, false, 14),
            QuantizerSpec(32767, false, 15),
            QuantizerSpec(65535, false, 16)
        )

        // N[i][j] as 8-bit fixed-point: (int)(256.0 * cos(((16+i)*((j<<1)+1))*0.0490873852123405))
        private val N: Array<IntArray> = Array(64) { i ->
            IntArray(32) { j ->
                (256.0 * cos(((16 + i) * ((j shl 1) + 1)) * 0.0490873852123405)).toInt()
            }
        }

    private val D = intArrayOf(
        0, 0, 0, 0, 0, 0, 0, -1, -1, -1, -1, -2,
        -2, -3, -3, -4, -4, -5, -6, -6, -7, -8, -9, -10,
        -12, -13, -15, -16, -18, -20, -23, -25, -28, -30, -34, -37,
        -40, -44, -48, -52, -57, -62, -67, -72, -78, -84, -90, -96,
        -103, -110, -116, -124, -131, -138, -146, -153, -160, -168, -175, -182,
        -189, -195, -201, -207, 213, 218, 222, 225, 227, 228, 228, 227,
        224, 221, 215, 208, 200, 189, 177, 163, 146, 127, 106, 83,
        57, 29, -1, -35, -71, -110, -152, -196, -243, -293, -346, -400,
        -458, -518, -580, -644, -710, -778, -847, -918, -990, -1063, -1136, -1209,
        -1282, -1355, -1427, -1497, -1566, -1633, -1697, -1758, -1816, -1869, -1918, -1961,
        -2000, -2031, -2056, -2074, -2084, -2086, -2079, -2062, 2037, 2000, 1952, 1893,
        1822, 1739, 1644, 1535, 1414, 1280, 1131, 970, 794, 605, 402, 185,
        -44, -287, -544, -813, -1094, -1387, -1691, -2005, -2329, -2662, -3003, -3350,
        -3704, -4062, -4424, -4787, -5152, -5516, -5878, -6236, -6588, -6934, -7270, -7596,
        -7909, -8208, -8490, -8754, -8997, -9218, -9415, -9584, -9726, -9837, -9915, -9958,
        -9965, -9934, -9862, -9749, -9591, -9388, -9138, -8839, -8491, -8091, -7639, -7133,
        6574, 5959, 5288, 4561, 3776, 2935, 2037, 1082, 70, -997, -2121, -3299,
        -4532, -5817, -7153, -8539, -9974, -11454, -12979, -14547, -16154, -17798, -19477, -21188,
        -22928, -24693, -26481, -28288, -30111, -31946, -33790, -35639, -37488, -39335, -41175, -43005,
        -44820, -46616, -48389, -50136, -51852, -53533, -55177, -56777, -58332, -59837, -61288, -62683,
        -64018, -65289, -66493, -67628, -68691, -69678, -70589, -71419, -72168, -72834, -73414, -73907,
        -74312, -74629, -74855, -74991, 75038, 74992, 74856, 74630, 74313, 73908, 73415, 72835,
        72169, 71420, 70590, 69679, 68692, 67629, 66494, 65290, 64019, 62684, 61289, 59838,
        58333, 56778, 55178, 53534, 51853, 50137, 48390, 46617, 44821, 43006, 41176, 39336,
        37489, 35640, 33791, 31947, 30112, 28289, 26482, 24694, 22929, 21189, 19478, 17799,
        16155, 14548, 12980, 11455, 9975, 8540, 7154, 5818, 4533, 3300, 2122, 998,
        -69, -1081, -2036, -2934, -3775, -4560, -5287, -5958, 6574, 7134, 7640, 8092,
        8492, 8840, 9139, 9389, 9592, 9750, 9863, 9935, 9966, 9959, 9916, 9838,
        9727, 9585, 9416, 9219, 8998, 8755, 8491, 8209, 7910, 7597, 7271, 6935,
        6589, 6237, 5879, 5517, 5153, 4788, 4425, 4063, 3705, 3351, 3004, 2663,
        2330, 2006, 1692, 1388, 1095, 814, 545, 288, 45, -184, -401, -604,
        -793, -969, -1130, -1279, -1413, -1534, -1643, -1738, -1821, -1892, -1951, -1999,
        2037, 2063, 2080, 2087, 2085, 2075, 2057, 2032, 2001, 1962, 1919, 1870,
        1817, 1759, 1698, 1634, 1567, 1498, 1428, 1356, 1283, 1210, 1137, 1064,
        991, 919, 848, 779, 711, 645, 581, 519, 459, 401, 347, 294,
        244, 197, 153, 111, 72, 36, 2, -28, -56, -82, -105, -126,
        -145, -162, -176, -188, -199, -207, -214, -220, -223, -226, -227, -227,
        -226, -224, -221, -217, 213, 208, 202, 196, 190, 183, 176, 169,
        161, 154, 147, 139, 132, 125, 117, 111, 104, 97, 91, 85,
        79, 73, 68, 63, 58, 53, 49, 45, 41, 38, 35, 31,
        29, 26, 24, 21, 19, 17, 16, 14, 13, 11, 10, 9,
        8, 7, 7, 6, 5, 5, 4, 4, 3, 3, 2, 2,
        2, 2, 1, 1, 1, 1, 1, 1,
    )

        fun headerSampleRate(frame: ByteArray, offset: Int = 0): Int {
            if (frame.size - offset < 4) return 0
            val b0 = frame[offset].toInt() and 0xFF
            val b1 = frame[offset + 1].toInt() and 0xFF
            val b2 = frame[offset + 2].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xF6) != 0xF4 || (b2 - 0x10) >= 0xE0) return 0
            val idx = (((b1 and 0x08) shr 1) xor 4) + ((b2 shr 2) and 3)
            return SAMPLE_RATES[idx]
        }
    }

    private val v = Array(2) { IntArray(1024) }
    private var voffs = 0
    private val allocation = Array(2) { arrayOfNulls<QuantizerSpec>(32) }
    private val scfsi = Array(2) { IntArray(32) }
    private val scalefactor = Array(2) { Array(32) { IntArray(3) } }
    private val sample = Array(2) { Array(32) { IntArray(3) } }
    private val u = IntArray(512)

    private var frame: ByteArray = ByteArray(0)
    private var framePos = 0
    private var frameLen = 0
    private var bitWindow = 0
    private var bitsInWindow = 0

    fun reset() {
        for (ch in 0..1) v[ch].fill(0)
        voffs = 0
    }

    private fun showBits(bitCount: Int): Int = bitWindow ushr (24 - bitCount)

    private fun getBits(bitCount: Int): Int {
        if (bitCount == 0) return 0
        val result = showBits(bitCount)
        bitWindow = (bitWindow shl bitCount) and 0xFFFFFF
        bitsInWindow -= bitCount
        while (bitsInWindow < 16) {
            val byte = if (framePos < frameLen) frame[framePos].toInt() and 0xFF else 0
            framePos++
            bitWindow = bitWindow or (byte shl (16 - bitsInWindow))
            bitsInWindow += 8
        }
        return result
    }

    private fun readAllocation(sb: Int, b2Table: Int): QuantizerSpec? {
        var tableIdx = QUANT_LUT_STEP3[b2Table][sb]
        tableIdx = QUANT_LUT_STEP4[tableIdx and 15][getBits(tableIdx ushr 4)]
        return if (tableIdx != 0) QUANTIZER_TABLE[tableIdx - 1] else null
    }

    private fun readSamples(q: QuantizerSpec?, sfIn: Int, out: IntArray) {
        if (q == null) {
            out[0] = 0
            out[1] = 0
            out[2] = 0
            return
        }
        val sf: Int
        if (sfIn == 63) {
            sf = 0
        } else {
            val shift = sfIn / 3
            sf = (SCF_BASE[sfIn % 3] + ((1 shl shift) shr 1)) shr shift
        }
        val nlevels = q.nlevels
        if (q.grouping) {
            var value = getBits(q.cwBits)
            out[0] = value % nlevels
            value /= nlevels
            out[1] = value % nlevels
            out[2] = value / nlevels
        } else {
            for (idx in 0..2) out[idx] = getBits(q.cwBits)
        }
        val scale = 65536 / (nlevels + 1)
        val adj = ((nlevels + 1) shr 1) - 1
        for (idx in 0..2) {
            val value = (adj - out[idx]) * scale
            out[idx] = (value * (sf shr 12) +
                ((value * (sf and 4095) + 2048) shr 12)) shr 12
        }
    }

    /**
     * Декодирует один полный MP2-фрейм из [src] (начиная с [offset]) в [pcm].
     * Возвращает размер фрейма в байтах или 0, если заголовок некорректен.
     * В [pcm] записывается [PCM_SHORTS_PER_FRAME] значений (стерео, 16 бит).
     */
    fun decodeFrame(src: ByteArray, offset: Int, length: Int, pcm: ShortArray, pcmOffset: Int = 0): Int {
        if (length < 4) return 0
        val b0 = src[offset].toInt() and 0xFF
        val b1 = src[offset + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF6) != 0xF4) return 0

        frame = src
        framePos = offset + 3
        frameLen = offset + length
        bitWindow = (src[offset + 2].toInt() and 0xFF) shl 16
        bitsInWindow = 8

        var bitRateIndexMinus1 = getBits(4) - 1
        if (bitRateIndexMinus1 > 13) return 0
        var samplingFrequency = getBits(2)
        if (samplingFrequency == 3) return 0
        if ((b1 and 0x08) == 0) {
            samplingFrequency += 4
            bitRateIndexMinus1 += 14
        }
        val paddingBit = getBits(1)
        getBits(1)
        val mode = getBits(2)

        val bound: Int
        if (mode == JOINT_STEREO) {
            bound = (getBits(2) + 1) shl 2
        } else {
            getBits(2)
            bound = if (mode == MONO) 0 else 32
        }
        getBits(4)
        if ((b1 and 1) == 0) getBits(16)

        val frameSize = (144000 * BITRATES[bitRateIndexMinus1] /
            SAMPLE_RATES[samplingFrequency]) + paddingBit
        if (frameSize > length) return 0

        var tableIdx: Int
        var sblimit: Int
        if ((samplingFrequency and 4) != 0) {
            tableIdx = 2
            sblimit = 30
        } else {
            tableIdx = if (mode == MONO) 0 else 1
            tableIdx = QUANT_LUT_STEP1[tableIdx][bitRateIndexMinus1]
            tableIdx = QUANT_LUT_STEP2[tableIdx][samplingFrequency]
            sblimit = tableIdx and 63
            tableIdx = tableIdx ushr 6
        }
        val boundClamped = if (bound > sblimit) sblimit else bound

        for (sb in 0 until boundClamped) {
            for (ch in 0..1) allocation[ch][sb] = readAllocation(sb, tableIdx)
        }
        for (sb in boundClamped until sblimit) {
            val q = readAllocation(sb, tableIdx)
            allocation[0][sb] = q
            allocation[1][sb] = q
        }

        val nch = if (mode == MONO) 1 else 2
        for (sb in 0 until sblimit) {
            for (ch in 0 until nch) {
                if (allocation[ch][sb] != null) scfsi[ch][sb] = getBits(2)
            }
            if (mode == MONO) scfsi[1][sb] = scfsi[0][sb]
        }

        for (sb in 0 until sblimit) {
            for (ch in 0 until nch) {
                if (allocation[ch][sb] != null) {
                    val sfs = scalefactor[ch][sb]
                    when (scfsi[ch][sb]) {
                        0 -> {
                            sfs[0] = getBits(6)
                            sfs[1] = getBits(6)
                            sfs[2] = getBits(6)
                        }
                        1 -> {
                            sfs[0] = getBits(6)
                            sfs[1] = sfs[0]
                            sfs[2] = getBits(6)
                        }
                        2 -> {
                            sfs[0] = getBits(6)
                            sfs[1] = sfs[0]
                            sfs[2] = sfs[0]
                        }
                        else -> {
                            sfs[0] = getBits(6)
                            sfs[1] = getBits(6)
                            sfs[2] = sfs[1]
                        }
                    }
                }
            }
            if (mode == MONO) {
                for (part in 0..2) scalefactor[1][sb][part] = scalefactor[0][sb][part]
            }
        }

        var outBase = pcmOffset
        for (part in 0..2) {
            for (gr in 0..3) {
                for (sb in 0 until boundClamped) {
                    for (ch in 0..1) {
                        readSamples(allocation[ch][sb], scalefactor[ch][sb][part], sample[ch][sb])
                    }
                }
                for (sb in boundClamped until sblimit) {
                    readSamples(allocation[0][sb], scalefactor[0][sb][part], sample[0][sb])
                    val s0 = sample[0][sb]
                    val s1 = sample[1][sb]
                    s1[0] = s0[0]
                    s1[1] = s0[1]
                    s1[2] = s0[2]
                }
                for (ch in 0..1) {
                    for (sb in sblimit until 32) {
                        val s = sample[ch][sb]
                        s[0] = 0
                        s[1] = 0
                        s[2] = 0
                    }
                }

                for (idx in 0..2) {
                    voffs = (voffs - 64) and 1023
                    val base = voffs
                    for (ch in 0..1) {
                        val vc = v[ch]
                        val sc = sample[ch]
                        for (i in 0..63) {
                            var sum = 0
                            val ni = N[i]
                            for (j in 0..31) {
                                sum += ni[j] * sc[j][idx]
                            }
                            vc[base + i] = (sum + 8192) shr 14
                        }
                        for (i in 0..7) {
                            val uRow = i shl 6
                            val vRow = base + (i shl 7)
                            for (j in 0..31) {
                                u[uRow + j] = vc[(vRow + j) and 1023]
                                u[uRow + j + 32] = vc[(vRow + j + 96) and 1023]
                            }
                        }
                        for (i in 0..511) {
                            u[i] = (u[i] * D[i] + 32) shr 6
                        }
                        val chPos = outBase + ((idx shl 6) or ch)
                        for (j in 0..31) {
                            var sum = 0
                            for (i in 0..15) {
                                sum -= u[(i shl 5) + j]
                            }
                            sum = (sum + 8) shr 4
                            if (sum < -32768) sum = -32768
                            if (sum > 32767) sum = 32767
                            pcm[chPos + (j shl 1)] = sum.toShort()
                        }
                    }
                }
                outBase += 192
            }
        }
        return frameSize
    }
}
