package app.waraqa.imaging

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.waraqa.core.PageFilter
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FilterTest {
    private val w = 1500
    private val h = 2100
    private val paper = Color.rgb(236, 232, 220)

    private fun marginStats(bitmap: Bitmap): List<ToneStats> = listOf(
        bitmap.toneStats(10, 10, w - 10, (h * 0.10).toInt()),
        bitmap.toneStats(10, (h * 0.90).toInt(), w - 10, h - 10),
        bitmap.toneStats(10, 10, (w * 0.10).toInt(), h - 10),
        bitmap.toneStats((w * 0.90).toInt(), 10, w - 10, h - 10),
    )

    private fun shadowed(): Bitmap = TestScenes.textPage(w, h, paper).also {
        TestScenes.applyShadow(it, 1f, 0.35f)
        TestScenes.addNoise(it, 2f)
    }

    @Test
    fun colourFilterFlattensAShadowGradient() {
        val before = shadowed()
        val after = Imaging.applyFilter(before, PageFilter.COLOR)
        val rangeBefore = marginStats(before).maxOf { it.range }
        val statsAfter = marginStats(after)
        assertTrue("shadow must be visible in the input, range $rangeBefore", rangeBefore > 80)
        for (s in statsAfter) {
            assertTrue("paper should be white, $s", s.mean > 250)
            assertTrue("paper should be uniform, $s", s.std < 2.0)
            assertTrue("no dark patches left, $s", s.min > 225)
        }
    }

    @Test
    fun greyFilterFlattensAndHasNoColour() {
        val before = shadowed()
        TestScenes.drawStamp(before, w * 0.7f, h * 0.8f, 150f, Color.RED)
        val after = Imaging.applyFilter(before, PageFilter.GREY)
        for (s in marginStats(after).take(2)) {
            assertTrue("paper should be white, $s", s.mean > 250 && s.std < 2.0)
        }
        for (c in after.pixelArray()) {
            if (Color.red(c) != Color.green(c) || Color.green(c) != Color.blue(c)) throw AssertionError("Colour left in GREY")
        }
    }

    @Test
    fun filtersKeepPaperCastOutWithoutShiftingNeutralInk() {
        val before = TestScenes.textPage(w, h, Color.rgb(238, 226, 196))
        val after = Imaging.applyFilter(before, PageFilter.COLOR)
        val c = after.getPixel(30, 30)
        assertTrue("cream paper becomes white, was ${Integer.toHexString(c)}", Color.red(c) >= 252 && Color.green(c) >= 252 && Color.blue(c) >= 250)
        // Text darkest pixels stay neutral: the cast is removed everywhere, not painted in.
        var darkest = 255
        var darkestColour = 0
        for (i in after.pixelArray()) {
            val l = (Color.red(i) + Color.green(i) + Color.blue(i)) / 3
            if (l < darkest) {
                darkest = l
                darkestColour = i
            }
        }
        val spread = maxOf(Color.red(darkestColour), Color.green(darkestColour), Color.blue(darkestColour)) -
            minOf(Color.red(darkestColour), Color.green(darkestColour), Color.blue(darkestColour))
        assertTrue("ink darkest $darkest with spread $spread", darkest < 30 && spread < 10)
    }

    @Test
    fun colourStampSurvivesColourFilter() {
        val before = TestScenes.textPage(w, h, paper)
        TestScenes.drawStamp(before, w * 0.72f, h * 0.78f, 170f, Color.rgb(200, 30, 40))
        TestScenes.drawStamp(before, w * 0.3f, h * 0.78f, 120f, Color.rgb(30, 60, 190))
        TestScenes.applyShadow(before, 1f, 0.6f)
        val after = Imaging.applyFilter(before, PageFilter.COLOR)

        val red = after.getPixel((w * 0.72f + 170f).toInt(), (h * 0.78f).toInt())
        assertTrue("red ink stays red, ${Integer.toHexString(red)}", Color.red(red) > 170 && Color.green(red) < 90 && Color.blue(red) < 100)
        val blue = after.getPixel((w * 0.3f - 120f).toInt(), (h * 0.78f).toInt())
        assertTrue("blue ink stays blue, ${Integer.toHexString(blue)}", Color.blue(blue) > 160 && Color.red(blue) < 90 && Color.green(blue) < 110)
    }

    @Test
    fun photoOnAPageKeepsItsTonesAndNoHaloAppears() {
        val before = TestScenes.blank(w, h, paper)
        val px = (w * 0.25f).toInt()
        val py = (h * 0.35f).toInt()
        val pw = (w * 0.5f).toInt()
        val ph = (h * 0.3f).toInt()
        TestScenes.drawPhoto(before, px, py, pw, ph)
        TestScenes.applyShadow(before, 0.9f, 0.7f)
        val after = Imaging.applyFilter(before, PageFilter.COLOR)

        // Relative to the paper level, the photo should look like it did, not like paper.
        val beforePixels = before.toneStats(px + 5, py + 5, px + pw - 5, py + ph - 5, step = 4)
        val afterPixels = after.toneStats(px + 5, py + 5, px + pw - 5, py + ph - 5, step = 4)
        assertTrue("photo washed out: $beforePixels -> $afterPixels", afterPixels.mean < 190)
        assertTrue("photo flattened: $beforePixels -> $afterPixels", afterPixels.std > beforePixels.std * 0.9)

        var dotAB = 0.0
        var dotA = 0.0
        var dotB = 0.0
        var y = py + 5
        while (y < py + ph - 5) {
            var x = px + 5
            while (x < px + pw - 5) {
                val a = before.luma(x, y) - beforePixels.mean
                val b = after.luma(x, y) - afterPixels.mean
                dotAB += a * b
                dotA += a * a
                dotB += b * b
                x += 4
            }
            y += 4
        }
        val correlation = dotAB / sqrt(dotA * dotB)
        assertTrue("photo correlation $correlation", correlation > 0.97)

        // Halo check, on all four sides: paper right next to the photo matches paper further away.
        val far = after.toneStats(10, 10, w - 10, 100).mean
        for (beside in listOf(
            after.toneStats(px - 30, py + 40, px - 8, py + ph - 40, step = 2),
            after.toneStats(px + pw + 8, py + 40, px + pw + 30, py + ph - 40, step = 2),
            after.toneStats(px + 40, py - 30, px + pw - 40, py - 8, step = 2),
            after.toneStats(px + 40, py + ph + 8, px + pw - 40, py + ph + 30, step = 2),
        )) {
            assertEquals("paper by the photo, $beside", far, beside.mean, 4.0)
            assertTrue("no dark or bright band, $beside", beside.range <= 12)
        }
    }

    @Test
    fun brightPartOfAPhotoKeepsItsTint() {
        val before = TestScenes.blank(w, h, paper)
        val px = (w * 0.25f).toInt()
        val py = (h * 0.35f).toInt()
        val pw = (w * 0.5f).toInt()
        val ph = (h * 0.3f).toInt()
        TestScenes.drawPhoto(before, px, py, pw, ph)
        TestScenes.applyShadow(before, 0.9f, 0.7f)
        val after = Imaging.applyFilter(before, PageFilter.COLOR)
        // The disc in the photo is cream, a little darker than paper in blue. It must not turn into paper.
        val disc = after.getPixel(px + (pw * 0.7f).toInt(), py + (ph * 0.25f).toInt())
        assertTrue("disc colour ${Integer.toHexString(disc)}", Color.red(disc) - Color.blue(disc) > 12)
    }

    @Test
    fun darkPanelLeavesNoBrightHaloAndStaysDark() {
        val before = TestScenes.blank(w, h, paper)
        val panel = android.graphics.Canvas(before)
        panel.drawRect(400f, 600f, 1100f, 1200f, android.graphics.Paint().apply { color = Color.rgb(25, 25, 30) })
        val after = Imaging.applyFilter(before, PageFilter.COLOR)
        assertTrue("panel stays dark", after.luma(750, 900) < 50)
        assertTrue("paper by the panel is the same white as far paper", abs(after.luma(392, 900) - after.luma(40, 40)) <= 3)
    }

    @Test
    fun fullPagePhotoIsNotDestroyed() {
        val before = TestScenes.blank(w, h)
        TestScenes.drawPhoto(before, 0, 0, w, h)
        val after = Imaging.applyFilter(before, PageFilter.COLOR)
        val a = before.toneStats(0, 0, w, h, step = 5)
        val b = after.toneStats(0, 0, w, h, step = 5)
        assertEquals("mean tone is preserved", a.mean, b.mean, 25.0)
        assertTrue("contrast is preserved: $a -> $b", b.std > a.std * 0.8)
    }

    @Test
    fun darkSlideStaysDark() {
        val before = TestScenes.textPage(w, h, Color.rgb(24, 26, 30), Color.WHITE)
        val after = Imaging.applyFilter(before, PageFilter.COLOR)
        assertTrue("background stays dark", after.toneStats(10, 10, w - 10, 100).mean < 70)
    }

    @Test
    fun originalIsAnUntouchedCopy() {
        val before = shadowed()
        val after = Imaging.applyFilter(before, PageFilter.ORIGINAL)
        assertNotSame(before, after)
        assertArrayEquals(before.pixelArray(), after.pixelArray())
    }

    @Test
    fun autoAppliesTheResolvedFilter() {
        val page = TestScenes.textPage(800, 1100, paper)
        val auto = Imaging.applyFilter(page, PageFilter.AUTO)
        val direct = Imaging.applyFilter(page, Imaging.resolveAutoFilter(page))
        assertArrayEquals(direct.pixelArray(), auto.pixelArray())
    }
}
