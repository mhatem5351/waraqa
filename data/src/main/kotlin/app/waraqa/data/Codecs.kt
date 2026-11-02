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
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** manifest.json. A manifest that can't be understood throws, and the caller skips that document. */
internal object ManifestCodec {
    private const val VERSION = 1

    fun encode(document: Document): String {
        val pages = JSONArray()
        document.pages.forEach { page ->
            val quad = JSONArray()
            page.edit.quad.corners().forEach { corner ->
                quad.put(corner.x.exact())
                quad.put(corner.y.exact())
            }
            pages.put(
                JSONObject()
                    .put("id", page.id)
                    .put("w", page.widthPx)
                    .put("h", page.heightPx)
                    .put("quad", quad)
                    .put("rotation", page.edit.rotation.degrees)
                    .put("filter", page.edit.filter.name),
            )
        }
        return JSONObject()
            .put("v", VERSION)
            .put("id", document.id)
            .put("title", document.title)
            .put("created", document.createdAtMillis)
            .put("updated", document.updatedAtMillis)
            .put("pages", pages)
            .toString()
    }

    /** @throws JSONException if the content is partial, malformed or doesn't describe document [expectedId] */
    fun decode(json: String, expectedId: String): Document {
        val root = JSONObject(json)
        val id = root.getString("id")
        if (id != expectedId) throw JSONException("Manifest is for $id")
        val pagesJson = root.getJSONArray("pages")
        if (pagesJson.length() == 0) throw JSONException("Manifest has no pages")
        val pages = List(pagesJson.length()) { decodePage(pagesJson.getJSONObject(it)) }
        return Document(
            id = id,
            title = root.getString("title"),
            createdAtMillis = root.getLong("created"),
            updatedAtMillis = root.getLong("updated"),
            pages = pages,
        )
    }

    private fun decodePage(json: JSONObject): Page {
        val id = json.getString("id")
        if (!Ids.isValid(id)) throw JSONException("Bad page id")
        val width = json.getInt("w")
        val height = json.getInt("h")
        if (width <= 0 || height <= 0) throw JSONException("Bad page size")
        val quadJson = json.getJSONArray("quad")
        if (quadJson.length() != 8) throw JSONException("Bad quad")
        val v = FloatArray(8) { quadJson.getDouble(it).toFloat() }
        if (v.any { it.isNaN() || it.isInfinite() }) throw JSONException("Bad quad")
        val degrees = json.getInt("rotation")
        val rotation = Rotation.entries.firstOrNull { it.degrees == degrees } ?: throw JSONException("Bad rotation")
        // A filter name from a newer version falls back to AUTO, so the document still opens.
        val filter = PageFilter.entries.firstOrNull { it.name == json.optString("filter") } ?: PageFilter.AUTO
        return Page(
            id = id,
            widthPx = width,
            heightPx = height,
            edit = PageEdit(
                quad = Quad(Point(v[0], v[1]), Point(v[2], v[3]), Point(v[4], v[5]), Point(v[6], v[7])),
                rotation = rotation,
                filter = filter,
            ),
        )
    }
}

/** ocr/<pageId>.json. The key ties a result to the crop and rotation it was recognised under. */
internal object OcrCodec {
    class Stored(val key: String, val page: OcrPage)

    fun encode(key: String, page: OcrPage): String {
        val lines = JSONArray()
        page.lines.forEach { line ->
            val words = JSONArray()
            line.words.forEach { word ->
                words.put(
                    JSONObject()
                        .put("t", word.text)
                        .put(
                            "b",
                            JSONArray()
                                .put(word.box.left.exact())
                                .put(word.box.top.exact())
                                .put(word.box.right.exact())
                                .put(word.box.bottom.exact()),
                        )
                        .put("r", word.rightToLeft)
                        .put("c", word.confidence.exact()),
                )
            }
            lines.put(words)
        }
        return JSONObject().put("key", key).put("lines", lines).toString()
    }

    fun decode(json: String): Stored {
        val root = JSONObject(json)
        val linesJson = root.getJSONArray("lines")
        val lines = List(linesJson.length()) { i ->
            val wordsJson = linesJson.getJSONArray(i)
            OcrLine(
                List(wordsJson.length()) { j ->
                    val word = wordsJson.getJSONObject(j)
                    val box = word.getJSONArray("b")
                    OcrWord(
                        text = word.getString("t"),
                        box = Box(
                            box.getDouble(0).toFloat(),
                            box.getDouble(1).toFloat(),
                            box.getDouble(2).toFloat(),
                            box.getDouble(3).toFloat(),
                        ),
                        rightToLeft = word.getBoolean("r"),
                        confidence = word.getDouble("c").toFloat(),
                    )
                },
            )
        }
        return Stored(root.getString("key"), OcrPage(lines))
    }
}

/** The shortest decimal that reads back as the same Float, and never NaN, which org.json refuses. */
private fun Float.exact(): Double = if (isNaN() || isInfinite()) 0.0 else toString().toDouble()

internal object Ids {
    /** Ids become file names, so anything that could escape the document's directory is refused. */
    fun isValid(id: String): Boolean =
        id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' } && id[0] != '.'
}
