package app.waraqa.pdf

import app.waraqa.core.BinaryImage

/**
 * CCITT Group 4 (ITU-T T.6) encoder. Set bits in the image are coded as black pixels, so the result
 * decodes correctly with /BlackIs1 false on /DeviceGray, where a decoded 0 is black.
 */
internal object CcittG4 {
    fun encode(image: BinaryImage): ByteArray {
        val width = image.width
        require(width > 0 && image.height > 0) { "Empty image" }

        // A row has at most `width` colour changes; three sentinels follow them.
        var reference = IntArray(width + 3)
        var coding = IntArray(width + 3)
        reference.fill(width, 0, 3)

        val out = BitSink(maxOf(1024, image.rowBytes * image.height / 8))
        for (y in 0 until image.height) {
            val changes = findChanges(image.bits, y * image.rowBytes, width, coding)
            coding.fill(width, changes, changes + 3)
            encodeRow(reference, coding, width, out)
            val swap = reference
            reference = coding
            coding = swap
        }
        out.put(EOL_CODE, EOL_LENGTH)
        out.put(EOL_CODE, EOL_LENGTH)
        return out.finish()
    }

    /** Writes the positions where colour changes along a row, starting from white, and returns how many there are. */
    private fun findChanges(bits: ByteArray, rowStart: Int, width: Int, out: IntArray): Int {
        var count = 0
        var x = 0
        var invert = 0 // XOR mask that turns "pixel differs from current colour" into a set bit.
        while (x < width) {
            var index = rowStart + (x ushr 3)
            val inByte = ((bits[index].toInt() xor invert) and 0xFF) shl (x and 7) and 0xFF
            if (inByte != 0) {
                x += Integer.numberOfLeadingZeros(inByte) - 24
            } else {
                x = (x or 7) + 1
                index++
                while (x < width && (bits[index].toInt() xor invert) and 0xFF == 0) {
                    x += 8
                    index++
                }
                if (x >= width) break
                x += Integer.numberOfLeadingZeros((bits[index].toInt() xor invert) and 0xFF) - 24
            }
            if (x >= width) break // Padding bits after the last pixel of the row are not pixels.
            out[count++] = x
            invert = invert xor 0xFF
        }
        return count
    }

    private fun encodeRow(reference: IntArray, coding: IntArray, width: Int, out: BitSink) {
        var a0 = -1
        var black = false
        var a1Index = 0
        var b1Index = 0
        while (a0 < width) {
            val a1 = coding[a1Index]
            while (reference[b1Index] <= a0 && reference[b1Index] < width) b1Index += 2
            val b1 = reference[b1Index]
            val b2 = reference[b1Index + 1]

            if (b2 < a1) {
                out.put(PASS_CODE, PASS_LENGTH)
                a0 = b2
                continue
            }
            val offset = a1 - b1
            if (offset in -3..3) {
                out.put(VERTICAL_CODE[offset + 3], VERTICAL_LENGTH[offset + 3])
                a0 = a1
                a1Index++
                black = !black
                // Only one earlier change of the other colour can lie to the right of the new a0.
                b1Index = if (b1Index > 0) b1Index - 1 else b1Index + 1
            } else {
                val a2 = coding[a1Index + 1]
                out.put(HORIZONTAL_CODE, HORIZONTAL_LENGTH)
                putRun(out, a1 - maxOf(a0, 0), black)
                putRun(out, a2 - a1, !black)
                a0 = a2
                a1Index += 2
            }
        }
    }

    private fun putRun(out: BitSink, length: Int, black: Boolean) {
        val table = if (black) BLACK else WHITE
        var run = length
        while (run >= MAX_MAKEUP) {
            out.put(COMMON_MAKEUP.codes[COMMON_MAKEUP.size - 1], COMMON_MAKEUP.lengths[COMMON_MAKEUP.size - 1])
            run -= MAX_MAKEUP
        }
        if (run >= 64) {
            val multiple = run / 64 // 1..39, as 2560 was handled above.
            if (multiple <= table.makeup.size) {
                out.put(table.makeup.codes[multiple - 1], table.makeup.lengths[multiple - 1])
            } else {
                val common = multiple - table.makeup.size - 1
                out.put(COMMON_MAKEUP.codes[common], COMMON_MAKEUP.lengths[common])
            }
            run %= 64
        }
        out.put(table.terminating.codes[run], table.terminating.lengths[run])
    }

    private class BitSink(initialCapacity: Int) {
        private var bytes = ByteArray(initialCapacity)
        private var size = 0
        private var accumulator = 0L
        private var bitCount = 0

        fun put(code: Int, length: Int) {
            accumulator = (accumulator shl length) or code.toLong()
            bitCount += length
            while (bitCount >= 8) {
                if (size == bytes.size) bytes = bytes.copyOf(size * 2)
                bitCount -= 8
                bytes[size++] = (accumulator ushr bitCount).toByte()
            }
        }

        fun finish(): ByteArray {
            if (bitCount > 0) put(0, 8 - bitCount)
            return bytes.copyOf(size)
        }
    }

    private class CodeTable(spec: String) {
        val codes: IntArray
        val lengths: IntArray
        val size: Int get() = codes.size

        init {
            val entries = spec.trim().split(Regex("\\s+"))
            codes = IntArray(entries.size) { entries[it].toInt(2) }
            lengths = IntArray(entries.size) { entries[it].length }
        }
    }

    private class ColourTables(val terminating: CodeTable, val makeup: CodeTable)

    private const val MAX_MAKEUP = 2560

    private const val PASS_CODE = 0b0001
    private const val PASS_LENGTH = 4
    private const val HORIZONTAL_CODE = 0b001
    private const val HORIZONTAL_LENGTH = 3
    private const val EOL_CODE = 1
    private const val EOL_LENGTH = 12

    // Indexed by a1 - b1 + 3: VL3, VL2, VL1, V0, VR1, VR2, VR3.
    private val VERTICAL_CODE = intArrayOf(0b0000010, 0b000010, 0b010, 0b1, 0b011, 0b000011, 0b0000011)
    private val VERTICAL_LENGTH = intArrayOf(7, 6, 3, 1, 3, 6, 7)

    // T.4 tables 2 and 3. Terminating codes are for runs 0..63, make-up codes for 64, 128, ... 1728.
    private val WHITE = ColourTables(
        CodeTable(
            """
            00110101 000111 0111 1000 1011 1100 1110 1111 10011 10100 00111 01000 001000 000011 110100 110101
            101010 101011 0100111 0001100 0001000 0010111 0000011 0000100 0101000 0101011 0010011 0100100
            0011000 00000010 00000011 00011010 00011011 00010010 00010011 00010100 00010101 00010110 00010111
            00101000 00101001 00101010 00101011 00101100 00101101 00000100 00000101 00001010 00001011 01010010
            01010011 01010100 01010101 00100100 00100101 01011000 01011001 01011010 01011011 01001010 01001011
            00110010 00110011 00110100
            """,
        ),
        CodeTable(
            """
            11011 10010 010111 0110111 00110110 00110111 01100100 01100101 01101000 01100111 011001100 011001101
            011010010 011010011 011010100 011010101 011010110 011010111 011011000 011011001 011011010 011011011
            010011000 010011001 010011010 011000 010011011
            """,
        ),
    )

    private val BLACK = ColourTables(
        CodeTable(
            """
            0000110111 010 11 10 011 0011 0010 00011 000101 000100 0000100 0000101 0000111 00000100 00000111
            000011000 0000010111 0000011000 0000001000 00001100111 00001101000 00001101100 00000110111
            00000101000 00000010111 00000011000 000011001010 000011001011 000011001100 000011001101 000001101000
            000001101001 000001101010 000001101011 000011010010 000011010011 000011010100 000011010101
            000011010110 000011010111 000001101100 000001101101 000011011010 000011011011 000001010100
            000001010101 000001010110 000001010111 000001100100 000001100101 000001010010 000001010011
            000000100100 000000110111 000000111000 000000100111 000000101000 000001011000 000001011001
            000000101011 000000101100 000001011010 000001100110 000001100111
            """,
        ),
        CodeTable(
            """
            0000001111 000011001000 000011001001 000001011011 000000110011 000000110100 000000110101
            0000001101100 0000001101101 0000001001010 0000001001011 0000001001100 0000001001101 0000001110010
            0000001110011 0000001110100 0000001110101 0000001110110 0000001110111 0000001010010 0000001010011
            0000001010100 0000001010101 0000001011010 0000001011011 0000001100100 0000001100101
            """,
        ),
    )

    // Runs 1792, 1856, ... 2560, shared by both colours.
    private val COMMON_MAKEUP = CodeTable(
        """
        00000001000 00000001100 00000001101 000000010010 000000010011 000000010100 000000010101 000000010110
        000000010111 000000011100 000000011101 000000011110 000000011111
        """,
    )
}
