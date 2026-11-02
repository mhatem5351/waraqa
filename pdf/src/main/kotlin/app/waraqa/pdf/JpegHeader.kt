package app.waraqa.pdf

/** The frame header of a JPEG. Android's encoder writes three components even for grey pages, so check rather than assume. */
class JpegHeader(val widthPx: Int, val heightPx: Int, val components: Int) {
    companion object {
        /** Returns null if [bytes] does not hold a readable JPEG frame header. */
        fun parse(bytes: ByteArray, length: Int = bytes.size): JpegHeader? {
            if (length < 4 || u8(bytes, 0) != 0xFF || u8(bytes, 1) != 0xD8) return null
            var i = 2
            while (i + 3 < length) {
                if (u8(bytes, i) != 0xFF) return null
                val marker = u8(bytes, i + 1)
                when {
                    marker == 0xFF -> i++ // Fill byte.
                    marker == 0x01 || marker in 0xD0..0xD8 -> i += 2 // No payload.
                    marker == 0xDA || marker == 0xD9 -> return null // Scan or end of image before any frame.
                    else -> {
                        val segment = (u8(bytes, i + 2) shl 8) or u8(bytes, i + 3)
                        if (segment < 2) return null
                        // SOF0..SOF15, except DHT (C4), JPG (C8) and DAC (CC), which share the range.
                        if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                            if (i + 9 >= length) return null
                            val height = (u8(bytes, i + 5) shl 8) or u8(bytes, i + 6)
                            val width = (u8(bytes, i + 7) shl 8) or u8(bytes, i + 8)
                            val components = u8(bytes, i + 9)
                            return if (width > 0 && height > 0) JpegHeader(width, height, components) else null
                        }
                        i += 2 + segment
                    }
                }
            }
            return null
        }

        private fun u8(bytes: ByteArray, index: Int) = bytes[index].toInt() and 0xFF
    }
}
