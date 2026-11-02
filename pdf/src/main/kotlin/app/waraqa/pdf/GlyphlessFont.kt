package app.waraqa.pdf

import java.util.Base64

/**
 * The invisible-text font from Tesseract (src/api/pdf_ttf.h, Apache-2.0, (C) Google). The design is Ken Sharp's:
 * a Type0 font over a CIDFontType2 whose CIDToGIDMap sends every CID to glyph 1, with character codes that are
 * UTF-16 code units. Nothing is painted because the text is drawn with `3 Tr`.
 */
internal object GlyphlessFont {
    /** Advance of every character, in 1/1000 of the font size. Tesseract's kCharWidth is 2, so half an em. */
    const val ADVANCE = 500

    val TTF: ByteArray = Base64.getDecoder().decode(
        "AAEAAAAKAIAAAwAgT1MvMlbeyJQAAAEoAAAAYGNtYXAACgA0AAABkAAAAB5nbHlmFSJBJAAAAbgAAAAYaGVhZAt48WUAAACs" +
            "AAAANmhoZWEMAgQCAAAA5AAAACRobXR4BAAAAAAAAYgAAAAIbG9jYQAMAAAAAAGwAAAABm1heHAABAAFAAABCAAAACBuYW1l" +
            "8usW2gAAAdAAAABLcG9zdAABAAEAAAIcAAAAIAABAAAAAQAAsJRxEF8PPPUEBwgAAAAAAM+a/G4AAAAA1MOn8gAAAAAEAAgA" +
            "AAAAEAACAAAAAAAAAAEAAAgA//8AAAQAAAAAAAQAAAEAAAAAAAAAAAAAAAAAAAACAAEAAAACAAQAAQAAAAAAAQAAAAAAAAAA" +
            "AAAAAAAAAAAAAAMAAAGQAAUAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFAAEAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAABHT09H" +
            "AEAAAAAAAAH//wAAAAEAAYAAAAAAAAAAAAAAAAAAAAEAAAAAAAAEAAAAAAAAAgABAAAAAAAUAAMAAAAAABQABgAKAAAAAAAA" +
            "AAAAAAAAAAwAAAABAAAAAAQACAAAAwAAMSERIQQA/AAIAAAAAAMAKgAAAAMAAAAFABYAAAABAAAAAAAFAAsAFgADAAEECQAF" +
            "ABYAAABWAGUAcgBzAGkAbwBuACAAMQAuADBWZXJzaW9uIDEuMAAAAQAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAA==",
    )

    /** 65536 big-endian entries that all point at glyph 1. Acrobat refuses to extract text if they point at glyph 0. */
    fun cidToGidMap(): ByteArray =
        ByteArray(2 shl 16) { index -> if (index % 2 == 1) 1 else 0 }

    /**
     * Character codes are UTF-16 code units, except supplementary characters, each of which gets a private-use code
     * and an explicit entry here. The ranges stay within one high byte, as the CMap format requires, and leave out
     * surrogates and the private-use area so nothing maps to a lone surrogate.
     */
    fun toUnicodeCMap(supplementary: Map<Int, Int>): ByteArray {
        val highBytes = (0x00..0xD7) + (0xF9..0xFF)
        val body = StringBuilder(8192)
        body.append(
            "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n" +
                "/CIDSystemInfo\n<<\n  /Registry (Adobe)\n  /Ordering (UCS)\n  /Supplement 0\n>> def\n" +
                "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n" +
                "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n",
        )
        highBytes.chunked(100).forEach { chunk ->
            body.append(chunk.size).append(" beginbfrange\n")
            chunk.forEach { high ->
                val hex = hex2(high)
                body.append('<').append(hex).append("00> <").append(hex).append("FF> <").append(hex).append("00>\n")
            }
            body.append("endbfrange\n")
        }
        supplementary.entries.chunked(100).forEach { chunk ->
            body.append(chunk.size).append(" beginbfchar\n")
            chunk.forEach { (codePoint, code) ->
                val offset = codePoint - 0x10000
                body.append('<').append(hex4(code)).append("> <")
                    .append(hex4(0xD800 + (offset shr 10)))
                    .append(hex4(0xDC00 + (offset and 0x3FF)))
                    .append(">\n")
            }
            body.append("endbfchar\n")
        }
        body.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
        return body.toString().toByteArray(Charsets.US_ASCII)
    }

    private const val HEX = "0123456789ABCDEF"

    private fun hex2(value: Int) = "${HEX[value shr 4 and 15]}${HEX[value and 15]}"

    private fun hex4(value: Int) = hex2(value shr 8 and 255) + hex2(value and 255)
}
