package app.waraqa.pdf

import app.waraqa.core.BinaryImage
import app.waraqa.core.Box
import app.waraqa.core.OcrLine
import app.waraqa.core.OcrPage
import app.waraqa.core.OcrWord
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import javax.imageio.ImageIO

/** Builds test inputs and locates the external PDF tools. */
object PdfFixtures {
    val outputDir: File = File("build/test-pdfs").also { it.mkdirs() }

    /** A venv holding pymupdf, pypdf, pypdfium2, pillow and numpy, named by WARAQA_PDF_TOOLS. Those checks skip without it. */
    val python: File = File(System.getenv("WARAQA_PDF_TOOLS") ?: "pdf-tools-not-configured", "bin/python")
    val verifier = File("src/test/python/verify_pdf.py")
    val qpdf = File("/opt/homebrew/bin/qpdf")
    val pdftotext = File("/opt/homebrew/bin/pdftotext")

    fun jpeg(width: Int, height: Int, gray: Boolean = false, seed: Long = 1): ByteArray {
        val type = if (gray) BufferedImage.TYPE_BYTE_GRAY else BufferedImage.TYPE_INT_RGB
        val image = BufferedImage(width, height, type)
        val g = image.createGraphics()
        g.color = Color(0xF4, 0xF1, 0xE8)
        g.fillRect(0, 0, width, height)
        val random = Random(seed)
        g.color = Color(0x20, 0x20, 0x40)
        var y = height / 12
        while (y < height - height / 12) {
            var x = width / 10
            while (x < width - width / 10) {
                val wordWidth = maxOf(1, width / 40) + random.nextInt(maxOf(1, width / 12))
                g.fillRect(x, y, wordWidth, maxOf(1, height / 90))
                x += wordWidth + maxOf(1, width / 60)
            }
            y += maxOf(1, height / 36)
        }
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "jpeg", it) }.toByteArray()
    }

    fun word(text: String, left: Float, top: Float, right: Float, bottom: Float, rtl: Boolean = false) =
        OcrWord(text, Box(left, top, right, bottom), rtl, 0.9f)

    /** Latin words left to right, an Arabic line, and a mixed line in Arabic reading order with a Latin word inside. */
    val sampleOcr = OcrPage(
        listOf(
            OcrLine(
                listOf(
                    word("Invoice", 0.10f, 0.10f, 0.25f, 0.13f),
                    word("number", 0.27f, 0.10f, 0.42f, 0.13f),
                    word("12345", 0.44f, 0.10f, 0.56f, 0.13f),
                ),
            ),
            OcrLine(
                listOf(
                    word("الفاتورة", 0.75f, 0.20f, 0.90f, 0.23f, rtl = true),
                    word("الضريبية", 0.57f, 0.20f, 0.73f, 0.23f, rtl = true),
                    word("مدفوعة", 0.43f, 0.20f, 0.55f, 0.23f, rtl = true),
                ),
            ),
            OcrLine(
                listOf(
                    word("نموذج", 0.78f, 0.30f, 0.90f, 0.33f, rtl = true),
                    word("PDF", 0.68f, 0.30f, 0.76f, 0.33f),
                    word("الجديد", 0.53f, 0.30f, 0.66f, 0.33f, rtl = true),
                    word("2026", 0.42f, 0.30f, 0.51f, 0.33f),
                ),
            ),
        ),
    )

    /** Words mixing directions and punctuation inside a single box. */
    val tricky = OcrPage(
        listOf(
            OcrLine(listOf(word("(نص)", 0.60f, 0.10f, 0.90f, 0.13f, rtl = true))),
            OcrLine(listOf(word("رقم123", 0.60f, 0.20f, 0.90f, 0.23f, rtl = true))),
            OcrLine(listOf(word("PDF-عربي", 0.10f, 0.30f, 0.40f, 0.33f))),
            OcrLine(listOf(word("كتاب،", 0.60f, 0.40f, 0.90f, 0.43f, rtl = true))),
            OcrLine(listOf(word("١٢٣٤", 0.60f, 0.50f, 0.90f, 0.53f, rtl = true))),
        ),
    )

    fun binary(width: Int, height: Int, pixel: (x: Int, y: Int) -> Boolean): BinaryImage {
        val rowBytes = (width + 7) / 8
        val bits = ByteArray(rowBytes * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (pixel(x, y)) {
                    val index = y * rowBytes + (x shr 3)
                    bits[index] = (bits[index].toInt() or (0x80 ushr (x and 7))).toByte()
                }
            }
        }
        return BinaryImage(width, height, bits)
    }

    /** Patterns chosen to reach every coding mode, long make-up runs, row edges and padding bits. */
    fun g4Patterns(): Map<String, BinaryImage> {
        val random = Random(42)
        val noise = { density: Double, w: Int, h: Int ->
            binary(w, h) { _, _ -> random.nextDouble() < density }
        }
        val blobs = run {
            val centres = List(60) { Triple(random.nextInt(1200), random.nextInt(1600), 8 + random.nextInt(60)) }
            binary(1200, 1600) { x, y ->
                centres.any { (cx, cy, r) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) < r * r }
            }
        }
        val text = binary(1654, 600) { x, y ->
            val line = y % 40
            line in 8..24 && (x * 7 + y / 3) % 23 < 9 && x in 100..1550
        }
        return linkedMapOf(
            "white" to binary(300, 200) { _, _ -> false },
            "black" to binary(300, 200) { _, _ -> true },
            "width1_black" to binary(1, 50) { _, y -> y % 2 == 0 },
            "width7" to binary(7, 40) { x, y -> (x + y) % 3 == 0 },
            "width8" to binary(8, 40) { x, y -> (x xor y) and 1 == 0 },
            "width9" to binary(9, 40) { x, y -> x * y % 5 == 0 },
            "height1" to binary(1000, 1) { x, _ -> x in 100..150 || x > 900 },
            "checker1" to binary(257, 257) { x, y -> (x + y) and 1 == 0 },
            "stripes_v" to binary(640, 64) { x, _ -> x / 3 % 2 == 0 },
            "stripes_h" to binary(640, 64) { _, y -> y / 3 % 2 == 0 },
            "shift_vertical" to binary(800, 200) { x, y -> (x + y) / 16 % 2 == 0 },
            "shift_large" to binary(800, 200) { x, y -> (x + y * 9) / 40 % 2 == 0 },
            "pass_mode" to binary(400, 60) { x, y -> if (y % 2 == 0) x % 40 in 10..20 else x % 80 in 60..70 },
            "edge_right" to binary(333, 120) { x, y -> x >= 333 - (y % 9) },
            "edge_left" to binary(333, 120) { x, y -> x <= y % 9 },
            "long_white_run" to binary(9000, 24) { x, y -> y % 6 == 0 && (x < 3 || x > 8990) },
            "long_black_run" to binary(9000, 24) { x, y -> y % 6 != 0 || (x > 2000 && x < 7300) },
            "makeup_white" to binary(2600, 64) { x, y -> x >= (y + 1) * 40 },
            "makeup_black" to binary(2600, 64) { x, y -> x < (y + 1) * 40 },
            "boundary_runs" to binary(5400, 16) { x, y ->
                val boundaries = intArrayOf(63, 64, 65, 1727, 1728, 1729, 1791, 1792, 2559, 2560, 2561, 5120)
                x < boundaries[y % boundaries.size]
            },
            "noise_05" to noise(0.05, 701, 503),
            "noise_50" to noise(0.5, 701, 503),
            "noise_95" to noise(0.95, 701, 503),
            "blobs" to blobs,
            "text_like" to text,
        )
    }
}
