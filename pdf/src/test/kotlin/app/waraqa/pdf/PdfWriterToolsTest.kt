package app.waraqa.pdf

import app.waraqa.core.BinaryImage
import app.waraqa.core.OcrLine
import app.waraqa.core.OcrPage
import app.waraqa.pdf.PdfFixtures.jpeg
import app.waraqa.pdf.PdfFixtures.outputDir
import app.waraqa.pdf.PdfFixtures.word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Generates real files and checks them with real tools: qpdf, poppler, MuPDF, PDFium, libtiff.
 * Tests skip themselves when a tool is missing, so a clean machine still runs the rest.
 */
class PdfWriterToolsTest {
    companion object {
        private const val PAGE_W = 595f
        private const val PAGE_H = 842f

        @JvmStatic
        @BeforeClass
        fun headless() {
            System.setProperty("java.awt.headless", "true")
        }

        private fun run(vararg command: String): Pair<Int, String> {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue("Timed out: ${command.joinToString(" ")}", process.waitFor(300, TimeUnit.SECONDS))
            return process.exitValue() to output
        }

        private fun qpdfCheck(file: File) {
            assumeTrue("qpdf missing", PdfFixtures.qpdf.exists())
            val (code, output) = run(PdfFixtures.qpdf.path, "--check", file.path)
            assertEquals("qpdf --check failed for $file:\n$output", 0, code)
            assertTrue("qpdf warned for $file:\n$output", "No syntax or stream encoding errors" in output)
        }

        private fun verify(check: String, vararg args: String) {
            assumeTrue("PDF tools venv missing at ${PdfFixtures.python}", PdfFixtures.python.exists())
            val (code, output) = run(PdfFixtures.python.path, "-I", PdfFixtures.verifier.path, check, *args)
            println(output)
            assertEquals("$check failed:\n$output", 0, code)
        }

        private fun write(name: String, metadata: PdfMetadata = PdfMetadata(), body: PdfWriter.() -> Unit): File {
            val file = File(outputDir, name)
            FileOutputStream(file).buffered().use { stream -> PdfWriter(stream, metadata).use(body) }
            return file
        }
    }

    @Test
    fun writerAcceptsMixedPagesAndQpdfIsHappy() {
        val file = write("mixed.pdf", PdfMetadata("فاتورة (Invoice) \\ test", 1_793_000_000_000L)) {
            addPage(PdfPage(PdfImage.Jpeg(jpeg(620, 877), 620, 877, false), PAGE_W, PAGE_H, PdfFixtures.sampleOcr))
            addPage(PdfPage(PdfImage.Jpeg(jpeg(620, 877, gray = true), 620, 877, true), PAGE_W, PAGE_H))
            addPage(PdfPage(PdfImage.Binary(PdfFixtures.g4Patterns().getValue("text_like")), PAGE_W, 216f, PdfFixtures.sampleOcr))
        }
        qpdfCheck(file)
        verify("structure", file.path)
    }

    /** Set bits are black: every pattern must round-trip exactly through each decoder. */
    @Test
    fun g4DecodesIdenticallyInRealDecoders() {
        val dir = File(outputDir, "g4").also { it.mkdirs() }
        PdfFixtures.g4Patterns().forEach { (name, image) ->
            File(dir, "$name.bits").writeBytes(image.bits)
            // One point per pixel, so rendering at 72 dpi must reproduce the bits exactly.
            val file = File(dir, "$name.pdf")
            FileOutputStream(file).buffered().use { stream ->
                PdfWriter(stream).use { it.addPage(PdfPage(PdfImage.Binary(image), image.width.toFloat(), image.height.toFloat())) }
            }
            qpdfCheck(file)
            File(dir, "$name.size").writeText("${image.width} ${image.height}")
        }
        verify("g4", dir.path)
    }

    /** Extraction in logical order at the right place, including a mixed line, in every engine we can run. */
    @Test
    fun textLayerExtractsInLogicalOrderAtTheRightPlace() {
        val file = write("text.pdf") {
            addPage(PdfPage(PdfImage.Jpeg(jpeg(1240, 1754), 1240, 1754, false), PAGE_W, PAGE_H, PdfFixtures.sampleOcr))
        }
        qpdfCheck(file)
        verify("text", file.path)
    }

    @Test
    fun mixedDirectionWordsKeepTheirLogicalText() {
        val file = write("tricky.pdf") {
            addPage(PdfPage(PdfImage.Jpeg(jpeg(620, 877), 620, 877, false), PAGE_W, PAGE_H, PdfFixtures.tricky))
        }
        qpdfCheck(file)
        verify("tricky", file.path)
    }

    /** The text layer must not change a single rendered pixel. */
    @Test
    fun textLayerIsInvisible() {
        val image = jpeg(1240, 1754)
        val plain = write("invisible_plain.pdf") {
            addPage(PdfPage(PdfImage.Jpeg(image, 1240, 1754, false), PAGE_W, PAGE_H))
        }
        val withText = write("invisible_text.pdf") {
            addPage(PdfPage(PdfImage.Jpeg(image, 1240, 1754, false), PAGE_W, PAGE_H, PdfFixtures.sampleOcr))
        }
        qpdfCheck(withText)
        verify("invisible", plain.path, withText.path)
    }

    @Test
    fun jpegBytesAreEmbeddedVerbatimAndSizesMatch() {
        val images = List(10) { jpeg(1654, 2339, gray = it % 2 == 1, seed = it.toLong()) }
        val file = write("sizes.pdf") {
            images.forEachIndexed { i, bytes ->
                addPage(PdfPage(PdfImage.Jpeg(bytes, 1654, 2339, i % 2 == 1), PAGE_W, PAGE_H))
            }
        }
        qpdfCheck(file)
        val pdf = file.readBytes()
        images.forEach { assertTrue("JPEG not found verbatim", indexOf(pdf, it) >= 0) }
        val overhead = pdf.size - images.sumOf { it.size }
        assertTrue("Overhead too big: $overhead", overhead in 1..10 * 1024)
    }

    /** A wrong flag in the file's dictionary, or Android's habit of writing three-component grey JPEGs, must not corrupt the page. */
    @Test
    fun jpegColourSpaceComesFromTheFrameHeader() {
        val colourBytes = jpeg(100, 140)
        val colour = JpegHeader.parse(colourBytes)!!
        assertEquals(listOf(100, 140, 3), listOf(colour.widthPx, colour.heightPx, colour.components))
        val grey = JpegHeader.parse(jpeg(50, 70, gray = true))!!
        assertEquals(1, grey.components)

        val file = write("colour_mismatch.pdf") {
            addPage(PdfPage(PdfImage.Jpeg(colourBytes, 1, 1, grayscale = true), 100f, 140f))
        }
        qpdfCheck(file)
        val pdf = String(file.readBytes(), Charsets.ISO_8859_1)
        assertTrue("/DeviceRGB" in pdf)
        assertTrue("/Width 100" in pdf)
    }

    @Test(expected = IllegalArgumentException::class)
    fun notAJpegIsRejected() {
        PdfWriter(ByteArrayOutputStream()).addPage(PdfPage(PdfImage.Jpeg(ByteArray(64), 8, 8, false), 10f, 10f))
    }

    @Test
    fun supplementaryAndCombiningCharactersSurvive() {
        val file = write("unicode.pdf") {
            addPage(
                PdfPage(
                    PdfImage.Jpeg(jpeg(620, 877), 620, 877, false),
                    PAGE_W,
                    PAGE_H,
                    OcrPage(
                        listOf(
                            OcrLine(listOf(word("𝐀BC", 0.1f, 0.1f, 0.4f, 0.13f))), // 𝐀BC, mathematical bold A.
                            OcrLine(listOf(word("😀end", 0.1f, 0.2f, 0.4f, 0.23f))),
                            OcrLine(listOf(word("café", 0.1f, 0.3f, 0.4f, 0.33f))),
                            OcrLine(listOf(word("مُحَمَّد", 0.5f, 0.4f, 0.9f, 0.43f, rtl = true))),
                            // Bidi marks and a lone surrogate go; the word stays.
                            OcrLine(listOf(word("‏نص\uD83D", 0.5f, 0.5f, 0.9f, 0.53f, rtl = true))),
                            // Nothing printable left, so the word is skipped rather than emitted empty.
                            OcrLine(listOf(word("‎", 0.5f, 0.6f, 0.9f, 0.63f))),
                            OcrLine(listOf(word("degenerate", 0.5f, 0.7f, 0.5f, 0.7f))),
                        ),
                    ),
                ),
            )
        }
        qpdfCheck(file)
        verify("unicode", file.path)
    }

    /** An Arabic default locale must not leak Arabic digits or separators into the file. */
    @Test
    fun outputDoesNotDependOnDefaultLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            val file = write("locale_ar.pdf", PdfMetadata("عنوان", 1_793_000_000_000L)) {
                addPage(PdfPage(PdfImage.Jpeg(jpeg(620, 877), 620, 877, false), 595.28f, 841.89f, PdfFixtures.sampleOcr))
            }
            qpdfCheck(file)
            verify("text", file.path)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun aDocumentWithNoTextHasNoFont() {
        val file = write("no_text.pdf") {
            addPage(PdfPage(PdfImage.Jpeg(jpeg(62, 87), 62, 87, false), PAGE_W, PAGE_H, OcrPage(emptyList())))
        }
        qpdfCheck(file)
        assertTrue("GlyphLessFont" !in String(file.readBytes(), Charsets.ISO_8859_1))
    }

    /** Streaming: 2,000 pages of 1 MB each would exhaust the test heap if image bytes were retained. */
    @Test
    fun imageBytesAreNotRetained() {
        val bytes = jpeg(16, 16)
        val padded = bytes + ByteArray(1024 * 1024)
        val heap = Runtime.getRuntime().maxMemory()
        val pages = (heap / padded.size * 3).toInt().coerceAtMost(20_000)
        var written = 0L
        val counting = object : OutputStream() {
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        }
        PdfWriter(counting).use { writer ->
            repeat(pages) { writer.addPage(PdfPage(PdfImage.Jpeg(padded, 16, 16, false), 10f, 10f)) }
        }
        assertTrue(written >= pages * padded.size.toLong())
    }

    @Test
    fun manyPagesProduceAValidXref() {
        val small = jpeg(16, 16)
        val file = write("many.pdf") {
            repeat(1500) { addPage(PdfPage(PdfImage.Jpeg(small, 16, 16, false), 100f, 100f)) }
        }
        qpdfCheck(file)
    }

    @Test
    fun closeIsIdempotentAndLeavesTheStreamOpen() {
        var closed = false
        val stream = object : ByteArrayOutputStream() {
            override fun close() { closed = true }
        }
        val writer = PdfWriter(stream)
        writer.addPage(PdfPage(PdfImage.Binary(BinaryImage(8, 1, ByteArray(1))), 8f, 1f))
        writer.close()
        val size = stream.size()
        writer.close()
        assertEquals(size, stream.size())
        assertTrue(!closed)
    }

    @Test
    fun numbersAreFixedPointAscii() {
        fun text(value: Double) = StringBuilder().appendNumber(value).toString()
        assertEquals("0", text(0.0))
        assertEquals("12.5", text(12.5))
        assertEquals("-3.04", text(-3.04))
        assertEquals("100", text(99.9999))
        assertEquals("0.001", text(0.001))
        assertEquals("100000", text(1e5))
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
