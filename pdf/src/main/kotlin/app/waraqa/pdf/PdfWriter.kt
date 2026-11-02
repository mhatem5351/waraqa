package app.waraqa.pdf

import app.waraqa.core.BinaryImage
import app.waraqa.core.OcrPage
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

sealed interface PdfImage {
    /** JPEG bytes embedded unchanged as /DCTDecode. [grayscale] selects DeviceGray or DeviceRGB. */
    class Jpeg(val bytes: ByteArray, val widthPx: Int, val heightPx: Int, val grayscale: Boolean) : PdfImage

    /** Encoded as CCITT Group 4. */
    class Binary(val image: BinaryImage) : PdfImage
}

/**
 * @param widthPt page width in points (1/72 inch)
 * @param heightPt page height in points
 * @param ocr optional invisible text layer. Word boxes are normalised to the page.
 */
class PdfPage(val image: PdfImage, val widthPt: Float, val heightPt: Float, val ocr: OcrPage? = null)

class PdfMetadata(val title: String? = null, val creationMillis: Long? = null)

/** Writes a PDF incrementally, so memory use stays bounded regardless of page count. */
class PdfWriter(output: OutputStream, private val metadata: PdfMetadata = PdfMetadata()) : AutoCloseable {
    private val out = CountingStream(output)
    private var offsets = LongArray(64)
    private var objectCount = 0
    private val kids = ArrayList<Int>()
    private val encoder = TextEncoder()
    private val catalogObject = newObject()
    private val pagesObject = newObject()
    private var fontObject = 0
    private var toUnicodeObject = 0
    private var closed = false

    init {
        // The comment's high bytes tell transfer tools that the file is binary.
        out.write(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x35, 0x0A, 0x25, -34, -83, -66, -21, 0x0A))
    }

    fun addPage(page: PdfPage) {
        check(!closed) { "Writer is closed" }
        require(page.widthPt > 0f && page.heightPt > 0f) { "Page size must be positive" }

        val imageObject = writeImage(page.image)

        val content = StringBuilder(256)
        content.append("q ").appendNumber(page.widthPt.toDouble()).append(" 0 0 ")
            .appendNumber(page.heightPt.toDouble()).append(" 0 0 cm /Im0 Do Q\n")
        val hasText = page.ocr != null &&
            TextLayer.append(content, page.ocr, page.widthPt, page.heightPt, encoder)
        val contentObject = writeDeflatedStream("", content.toString().toByteArray(Charsets.US_ASCII))

        val resources = StringBuilder("<< /XObject << /Im0 ").append(imageObject).append(" 0 R >>")
        if (hasText) resources.append(" /Font << /F0 ").append(ensureFont()).append(" 0 R >>")
        resources.append(" >>")

        val pageDict = StringBuilder("<< /Type /Page /Parent ").append(pagesObject).append(" 0 R /MediaBox [0 0 ")
            .appendNumber(page.widthPt.toDouble()).append(' ').appendNumber(page.heightPt.toDouble())
            .append("] /Resources ").append(resources)
            .append(" /Contents ").append(contentObject).append(" 0 R >>")
        val pageObject = newObject()
        writeDictObject(pageObject, pageDict.toString())
        kids.add(pageObject)
    }

    /** Writes the cross-reference table and trailer, then flushes. Does not close the underlying stream. */
    override fun close() {
        if (closed) return
        closed = true

        if (toUnicodeObject != 0) {
            writeDeflatedStream("", GlyphlessFont.toUnicodeCMap(encoder.supplementary), toUnicodeObject)
        }

        val kidsList = StringBuilder("<< /Type /Pages /Count ").append(kids.size).append(" /Kids [")
        kids.forEach { kidsList.append(it).append(" 0 R ") }
        kidsList.append("] >>")
        writeDictObject(pagesObject, kidsList.toString())
        writeDictObject(catalogObject, "<< /Type /Catalog /Pages $pagesObject 0 R >>")

        val infoObject = newObject()
        writeDictObject(infoObject, infoDict())

        val xrefOffset = out.count
        val xref = StringBuilder(32 + 20 * (objectCount + 1))
        xref.append("xref\n0 ").append(objectCount + 1).append("\n0000000000 65535 f \n")
        for (number in 1..objectCount) {
            val offset = offsets[number].toString()
            repeat(10 - offset.length) { xref.append('0') }
            xref.append(offset).append(" 00000 n \n")
        }
        val id = fileId()
        xref.append("trailer\n<< /Size ").append(objectCount + 1)
            .append(" /Root ").append(catalogObject).append(" 0 R /Info ").append(infoObject)
            .append(" 0 R /ID [<").append(id).append("> <").append(id).append(">] >>\nstartxref\n")
            .append(xrefOffset).append("\n%%EOF\n")
        out.write(ascii(xref))
        out.flush()
    }

    private fun writeImage(image: PdfImage): Int = when (image) {
        is PdfImage.Jpeg -> {
            // The frame header is the truth: a dictionary that disagrees with it renders as garbage.
            val header = requireNotNull(JpegHeader.parse(image.bytes)) { "Not a readable JPEG" }
            val colorSpace = when (header.components) {
                1 -> "/DeviceGray"
                3 -> "/DeviceRGB"
                else -> throw IllegalArgumentException("Unsupported JPEG with ${header.components} components")
            }
            writeStreamObject(
                "/Type /XObject /Subtype /Image /Width ${header.widthPx} /Height ${header.heightPx} " +
                    "/ColorSpace $colorSpace /BitsPerComponent 8 /Filter /DCTDecode",
                image.bytes,
            )
        }

        is PdfImage.Binary -> {
            val source = image.image
            val encoded = CcittG4.encode(source)
            // Set bits were coded as black runs. BlackIs1 false decodes those to 0, which is black in DeviceGray.
            writeStreamObject(
                "/Type /XObject /Subtype /Image /Width ${source.width} /Height ${source.height} " +
                    "/ColorSpace /DeviceGray /BitsPerComponent 1 /Filter /CCITTFaxDecode " +
                    "/DecodeParms << /K -1 /Columns ${source.width} /Rows ${source.height} /BlackIs1 false >>",
                encoded,
            )
        }
    }

    /** Writes the font on first use, so a file with no text layer doesn't carry it. */
    private fun ensureFont(): Int {
        if (fontObject != 0) return fontObject

        val cidToGid = writeDeflatedStream("", GlyphlessFont.cidToGidMap())
        val ttf = GlyphlessFont.TTF
        val fontFile = writeStreamObject("/Length1 ${ttf.size}", ttf)
        val descriptor = newObject()
        writeDictObject(
            descriptor,
            "<< /Type /FontDescriptor /FontName /GlyphLessFont /Flags 5 /FontBBox [0 0 ${GlyphlessFont.ADVANCE} 1000] " +
                "/ItalicAngle 0 /Ascent 1000 /Descent -1 /CapHeight 1000 /StemV 80 /FontFile2 $fontFile 0 R >>",
        )
        val descendant = newObject()
        writeDictObject(
            descendant,
            "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /GlyphLessFont " +
                "/CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> " +
                "/FontDescriptor $descriptor 0 R /DW ${GlyphlessFont.ADVANCE} /CIDToGIDMap $cidToGid 0 R >>",
        )
        // Written at close because it lists the supplementary characters met along the way.
        toUnicodeObject = newObject()
        fontObject = newObject()
        writeDictObject(
            fontObject,
            "<< /Type /Font /Subtype /Type0 /BaseFont /GlyphLessFont /Encoding /Identity-H " +
                "/DescendantFonts [$descendant 0 R] /ToUnicode $toUnicodeObject 0 R >>",
        )
        return fontObject
    }

    private fun infoDict(): String {
        val info = StringBuilder("<< /Producer (Waraqa)")
        metadata.title?.takeIf { it.isNotEmpty() }?.let { title ->
            info.append(" /Title <FEFF")
            title.forEach { info.appendHex4(it.code) }
            info.append('>')
        }
        metadata.creationMillis?.let { millis ->
            val date = pdfDate(millis)
            info.append(" /CreationDate (").append(date).append(") /ModDate (").append(date).append(')')
        }
        return info.append(" >>").toString()
    }

    private fun pdfDate(millis: Long): String {
        val t = Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC)
        val date = StringBuilder("D:").append(t.year)
        listOf(t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second).forEach {
            if (it < 10) date.append('0')
            date.append(it)
        }
        return date.append('Z').toString()
    }

    private fun fileId(): String {
        val digest = MessageDigest.getInstance("MD5")
        digest.update((metadata.title ?: "").toByteArray(Charsets.UTF_8))
        digest.update("${metadata.creationMillis}/${out.count}/$objectCount".toByteArray(Charsets.US_ASCII))
        return digest.digest().joinToString("") { byte ->
            val value = byte.toInt() and 0xFF
            "${HEX[value shr 4]}${HEX[value and 15]}"
        }
    }

    private fun newObject(): Int {
        objectCount++
        if (objectCount >= offsets.size) offsets = offsets.copyOf(offsets.size * 2)
        return objectCount
    }

    private fun writeDictObject(number: Int, dict: String) {
        offsets[number] = out.count
        out.write(ascii("$number 0 obj\n$dict\nendobj\n"))
    }

    private fun writeStreamObject(dictEntries: String, data: ByteArray, number: Int = newObject()): Int {
        offsets[number] = out.count
        out.write(ascii("$number 0 obj\n<< $dictEntries /Length ${data.size} >>\nstream\n"))
        out.write(data)
        out.write(ENDSTREAM)
        return number
    }

    private fun writeDeflatedStream(dictEntries: String, data: ByteArray, number: Int = newObject()): Int {
        val compressed = ByteArrayOutputStream(maxOf(64, data.size / 3))
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            DeflaterOutputStream(compressed, deflater).use { it.write(data) }
        } finally {
            deflater.end()
        }
        val separator = if (dictEntries.isEmpty()) "" else " "
        return writeStreamObject("$dictEntries$separator/Filter /FlateDecode", compressed.toByteArray(), number)
    }

    private fun ascii(text: CharSequence): ByteArray = text.toString().toByteArray(Charsets.US_ASCII)

    private class CountingStream(private val delegate: OutputStream) {
        var count = 0L
            private set

        fun write(bytes: ByteArray) {
            delegate.write(bytes)
            count += bytes.size
        }

        fun flush() = delegate.flush()
    }

    private companion object {
        const val HEX = "0123456789abcdef"
        val ENDSTREAM = "\nendstream\nendobj\n".toByteArray(Charsets.US_ASCII)
    }
}
