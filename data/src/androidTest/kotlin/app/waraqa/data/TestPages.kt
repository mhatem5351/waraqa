package app.waraqa.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import app.waraqa.core.Box
import app.waraqa.core.CapturedPage
import app.waraqa.core.OcrLine
import app.waraqa.core.OcrPage
import app.waraqa.core.OcrWord
import app.waraqa.core.Point
import app.waraqa.core.Quad
import java.io.File
import java.util.Random

/** Camera-like pages: a sheet of printed text on a dark desk, with uneven light and sensor noise. */
object TestPages {
    /** Where the sheet sits in the frame, slightly in perspective. */
    val SHEET = Quad(Point(0.06f, 0.05f), Point(0.93f, 0.03f), Point(0.96f, 0.96f), Point(0.04f, 0.97f))

    private val ARABIC = listOf(
        "الفاتورة الضريبية رقم ١٢٣٤ بتاريخ اليوم مدفوعة بالكامل",
        "نرجو من السادة العملاء مراجعة البيانات المذكورة أدناه",
        "تم استلام المبلغ المذكور وسوف يتم إرسال نسخة إلى المدرسة",
        "شكرا لتعاملكم معنا ونأمل أن نراكم مرة أخرى في القريب",
    )
    private val ENGLISH = listOf(
        "Invoice number 12345 issued to the customer named below",
        "The quick brown fox jumps over the lazy dog near the bank",
        "Please keep this receipt for your records and tax purposes",
        "Payment terms are thirty days from the date of this notice",
    )

    fun write(file: File, seed: Long, width: Int = 3000, height: Int = 4000, jpegQuality: Int = 92): CapturedPage {
        val bitmap = draw(seed, width, height)
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, it) }
        } finally {
            bitmap.recycle()
        }
        return CapturedPage(file.path, width, height, SHEET)
    }

    fun draw(seed: Long, width: Int, height: Int): Bitmap {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(46, 38, 34))

        val sheet = Path().apply {
            moveTo(SHEET.topLeft.x * width, SHEET.topLeft.y * height)
            lineTo(SHEET.topRight.x * width, SHEET.topRight.y * height)
            lineTo(SHEET.bottomRight.x * width, SHEET.bottomRight.y * height)
            lineTo(SHEET.bottomLeft.x * width, SHEET.bottomLeft.y * height)
            close()
        }
        val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                Color.rgb(236, 232, 222), Color.rgb(196, 190, 178), Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(sheet, paper)

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(32, 30, 34)
            textSize = height / 62f
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        val left = width * 0.12f
        val right = width * 0.88f
        var y = height * 0.11f
        val lineStep = height / 42f
        while (y < height * 0.9f) {
            if (random.nextInt(3) == 0) {
                val line = ARABIC[random.nextInt(ARABIC.size)]
                canvas.drawText(line, right - text.measureText(line), y, text)
            } else {
                canvas.drawText(ENGLISH[random.nextInt(ENGLISH.size)], left, y, text)
            }
            y += lineStep
        }
        addNoise(bitmap, random)
        return bitmap
    }

    /** Luminance noise over small tiles, enough to make JPEG sizes behave like a real photo. */
    private fun addNoise(bitmap: Bitmap, random: Random) {
        val width = bitmap.width
        val row = IntArray(width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            var x = 0
            while (x < width) {
                val delta = random.nextInt(9) - 4
                val p = row[x]
                row[x] = Color.rgb(
                    (Color.red(p) + delta).coerceIn(0, 255),
                    (Color.green(p) + delta).coerceIn(0, 255),
                    (Color.blue(p) + delta).coerceIn(0, 255),
                )
                x++
            }
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
    }

    /** The result a fake engine reports: Arabic and English words, including a mixed line. */
    val SAMPLE_OCR = OcrPage(
        listOf(
            OcrLine(
                listOf(
                    OcrWord("Invoice", Box(0.10f, 0.10f, 0.25f, 0.13f), false, 0.9f),
                    OcrWord("number", Box(0.27f, 0.10f, 0.42f, 0.13f), false, 0.9f),
                    OcrWord("12345", Box(0.44f, 0.10f, 0.56f, 0.13f), false, 0.9f),
                ),
            ),
            OcrLine(
                listOf(
                    OcrWord("الفاتورة", Box(0.75f, 0.20f, 0.90f, 0.23f), true, 0.9f),
                    OcrWord("الضريبية", Box(0.57f, 0.20f, 0.73f, 0.23f), true, 0.9f),
                    OcrWord("مدفوعة", Box(0.43f, 0.20f, 0.55f, 0.23f), true, 0.9f),
                ),
            ),
            OcrLine(
                listOf(
                    OcrWord("نموذج", Box(0.78f, 0.30f, 0.90f, 0.33f), true, 0.9f),
                    OcrWord("PDF", Box(0.68f, 0.30f, 0.76f, 0.33f), false, 0.9f),
                    OcrWord("الجديد", Box(0.53f, 0.30f, 0.66f, 0.33f), true, 0.9f),
                ),
            ),
        ),
    )
}
