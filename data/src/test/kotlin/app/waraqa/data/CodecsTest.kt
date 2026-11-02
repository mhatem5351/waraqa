package app.waraqa.data

import app.waraqa.core.Box
import app.waraqa.core.Document
import app.waraqa.core.OcrLine
import app.waraqa.core.OcrPage
import app.waraqa.core.OcrWord
import app.waraqa.core.Page
import app.waraqa.core.PageEdit
import app.waraqa.core.PageFilter
import app.waraqa.core.Point
import app.waraqa.core.Quad
import app.waraqa.core.Rotation
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CodecsTest {
    private val document = Document(
        id = "doc-1",
        title = "فاتورة \"مهمة\" / test\n",
        createdAtMillis = 1_793_000_000_123L,
        updatedAtMillis = 1_793_000_000_456L,
        pages = listOf(
            Page("p1", 3000, 4000, PageEdit()),
            Page(
                "p2",
                1200,
                1600,
                PageEdit(
                    quad = Quad(Point(0.1f, 0.2f), Point(0.9f, 0.1234567f), Point(0.8999999f, 1e-5f), Point(1f / 3f, 0.7f)),
                    rotation = Rotation.CW270,
                    filter = PageFilter.BW,
                ),
            ),
        ),
    )

    @Test
    fun manifestRoundTripsExactly() {
        assertEquals(document, ManifestCodec.decode(ManifestCodec.encode(document), "doc-1"))
    }

    @Test
    fun everyFilterAndRotationRoundTrips() {
        for (filter in PageFilter.entries) {
            for (rotation in Rotation.entries) {
                val doc = document.copy(pages = listOf(Page("p", 1, 1, PageEdit(rotation = rotation, filter = filter))))
                assertEquals(doc, ManifestCodec.decode(ManifestCodec.encode(doc), "doc-1"))
            }
        }
    }

    @Test
    fun anyTruncationIsRejectedRatherThanMisread() {
        val json = ManifestCodec.encode(document)
        for (length in 0 until json.length) {
            assertThrows("Truncated at $length", JSONException::class.java) {
                ManifestCodec.decode(json.substring(0, length), "doc-1")
            }
        }
    }

    @Test
    fun malformedManifestsAreRejected() {
        val good = JSONObject(ManifestCodec.encode(document))
        fun mangled(block: JSONObject.() -> Unit) = JSONObject(good.toString()).apply(block).toString()
        val cases = listOf(
            "",
            "null",
            "[]",
            "{}",
            mangled { remove("pages") },
            mangled { remove("title") },
            mangled { put("id", "someone-else") },
            mangled { put("pages", org.json.JSONArray()) },
            mangled { getJSONArray("pages").getJSONObject(0).put("w", 0) },
            mangled { getJSONArray("pages").getJSONObject(0).put("rotation", 45) },
            mangled { getJSONArray("pages").getJSONObject(0).put("id", "../../etc") },
            mangled { getJSONArray("pages").getJSONObject(0).remove("quad") },
            mangled { getJSONArray("pages").getJSONObject(0).put("quad", org.json.JSONArray().put(1.0)) },
        )
        for (json in cases) {
            assertThrows(json, JSONException::class.java) { ManifestCodec.decode(json, "doc-1") }
        }
    }

    @Test
    fun anUnknownFilterFallsBackToAuto() {
        val json = JSONObject(ManifestCodec.encode(document))
        json.getJSONArray("pages").getJSONObject(1).put("filter", "HOLOGRAM")
        assertEquals(PageFilter.AUTO, ManifestCodec.decode(json.toString(), "doc-1").pages[1].edit.filter)
    }

    @Test
    fun ocrRoundTrips() {
        val page = OcrPage(
            listOf(
                OcrLine(
                    listOf(
                        OcrWord("الفاتورة", Box(0.5f, 0.1f, 0.9f, 0.123456f), true, 0.97f),
                        OcrWord("\"PDF\"\n😀", Box(0f, 0f, 1f, 1f), false, 0f),
                    ),
                ),
                OcrLine(emptyList()),
            ),
        )
        val stored = OcrCodec.decode(OcrCodec.encode("key1", page))
        assertEquals("key1", stored.key)
        assertEquals(page, stored.page)
    }

    @Test
    fun corruptOcrIsRejected() {
        assertThrows(JSONException::class.java) { OcrCodec.decode("{\"key\":\"x\",\"lines\":[[") }
    }

    @Test
    fun idsThatCouldEscapeTheDirectoryAreInvalid() {
        for (id in listOf("", ".", "..", "../x", "a/b", "a\\b", ".hidden", "x".repeat(65))) {
            assertEquals(id, false, Ids.isValid(id))
        }
        assertEquals(true, Ids.isValid("3f2c1a7e-7d44-4d7e-9a57-2b57f6cf1c7e"))
    }
}
