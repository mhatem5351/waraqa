package app.waraqa.imaging

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.waraqa.core.PageFilter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutoFilterTest {
    private val w = 1500
    private val h = 2100
    private val paper = Color.rgb(236, 232, 222)

    @Test
    fun textOnlyPageIsBw() {
        assertEquals(PageFilter.BW, Imaging.resolveAutoFilter(TestScenes.textPage(w, h, paper)))
    }

    @Test
    fun textOnlyPageUnderShadowIsStillBw() {
        val page = TestScenes.textPage(w, h, paper)
        TestScenes.applyShadow(page, 1f, 0.5f)
        TestScenes.addNoise(page, 2f)
        assertEquals(PageFilter.BW, Imaging.resolveAutoFilter(page))
    }

    @Test
    fun aWarmCastAloneIsNotColour() {
        val page = TestScenes.textPage(w, h, Color.rgb(240, 222, 180))
        assertEquals(PageFilter.BW, Imaging.resolveAutoFilter(page))
    }

    @Test
    fun colourStampMakesItColour() {
        val page = TestScenes.textPage(w, h, paper)
        TestScenes.drawStamp(page, w * 0.72f, h * 0.8f, 150f, Color.rgb(200, 30, 40))
        assertEquals(PageFilter.COLOR, Imaging.resolveAutoFilter(page))
    }

    @Test
    fun colourPhotoMakesItColour() {
        val page = TestScenes.textPage(w, h, paper)
        TestScenes.drawPhoto(page, 300, 700, 800, 600)
        assertEquals(PageFilter.COLOR, Imaging.resolveAutoFilter(page))
    }

    @Test
    fun greyPhotoIsNeverBw() {
        val page = TestScenes.textPage(w, h, paper)
        TestScenes.drawPhoto(page, 300, 700, 800, 600, colourful = false)
        assertEquals(PageFilter.GREY, Imaging.resolveAutoFilter(page))
    }

    @Test
    fun blankPageIsNotBw() {
        assertEquals(PageFilter.GREY, Imaging.resolveAutoFilter(TestScenes.blank(w, h, paper)))
    }

    @Test
    fun faintPencilIsNotBw() {
        val page = TestScenes.textPage(w, h, paper, Color.rgb(170, 168, 162))
        assertEquals(PageFilter.GREY, Imaging.resolveAutoFilter(page))
    }

    @Test
    fun darkSlideIsNotBw() {
        val page = TestScenes.textPage(w, h, Color.rgb(24, 26, 30), Color.WHITE)
        assertEquals(PageFilter.GREY, Imaging.resolveAutoFilter(page))
    }
}
