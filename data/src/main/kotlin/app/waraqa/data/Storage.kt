package app.waraqa.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/** The on-disk layout from ARCHITECTURE.md, plus the sidecars derived from it. */
internal class Layout(filesDir: File, cacheDir: File) {
    val documentsRoot = File(filesDir, "documents")
    val shareRoot = File(cacheDir, "share")
    val importRoot = File(cacheDir, "import")

    fun documentDir(documentId: String): File {
        require(Ids.isValid(documentId)) { "Bad document id" }
        return File(documentsRoot, documentId)
    }

    fun manifest(documentId: String) = File(documentDir(documentId), MANIFEST)
    fun original(documentId: String, pageId: String) = child(documentId, "pages", pageId, "jpg")
    fun render(documentId: String, pageId: String) = child(documentId, "render", pageId, "jpg")
    fun renderHigh(documentId: String, pageId: String) = child(documentId, "render", pageId, "high.jpg")
    fun renderSmall(documentId: String, pageId: String) = child(documentId, "render", pageId, "small.jpg")
    fun renderBinary(documentId: String, pageId: String) = child(documentId, "render", pageId, "bin")
    fun renderState(documentId: String, pageId: String) = child(documentId, "render", pageId, "state")
    fun thumb(documentId: String, pageId: String) = child(documentId, "thumb", pageId, "jpg")
    fun ocr(documentId: String, pageId: String) = child(documentId, "ocr", pageId, "json")
    fun ocrText(documentId: String, pageId: String) = child(documentId, "ocr", pageId, "txt")
    fun ocrAttempts(documentId: String, pageId: String) = child(documentId, "ocr", pageId, "attempts")

    fun createDocumentDirs(root: File) {
        for (name in SUBDIRECTORIES) {
            val dir = File(root, name)
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Can't create $dir")
        }
    }

    private fun child(documentId: String, directory: String, pageId: String, extension: String): File {
        require(Ids.isValid(pageId)) { "Bad page id" }
        return File(File(documentDir(documentId), directory), "$pageId.$extension")
    }

    companion object {
        const val MANIFEST = "manifest.json"
        const val NEW_PREFIX = ".new-"
        const val TRASH_PREFIX = ".trash-"
        val SUBDIRECTORIES = listOf("pages", "render", "thumb", "ocr")
    }
}

internal object Files {
    /**
     * Replaces [file] all at once: temp file, then rename. With [durable] the content reaches the disk before the rename,
     * so after a crash the file is either the old version or the new one, never a partial one.
     */
    inline fun writeAtomically(file: File, durable: Boolean = false, write: (OutputStream) -> Unit) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        try {
            FileOutputStream(temp).use { stream ->
                write(stream)
                stream.flush()
                if (durable) stream.fd.sync()
            }
            if (!temp.renameTo(file)) throw IOException("Can't replace $file")
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }

    fun writeAtomically(file: File, text: String, durable: Boolean = false) {
        writeAtomically(file, durable) { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    /** Renames when it can, otherwise copies, syncs and deletes the source. */
    fun move(from: File, to: File) {
        if (from.renameTo(to)) return
        val temp = File(to.parentFile, "${to.name}.tmp")
        try {
            from.inputStream().use { input ->
                FileOutputStream(temp).use { output ->
                    input.copyTo(output, 64 * 1024)
                    output.flush()
                    output.fd.sync()
                }
            }
            if (!temp.renameTo(to)) throw IOException("Can't move to $to")
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
        from.delete()
    }

    fun deleteAll(vararg files: File) {
        files.forEach { it.delete() }
    }
}

internal object Hashing {
    fun hash(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
            .take(10)
            .joinToString("") { byte ->
                val value = byte.toInt() and 0xFF
                "${HEX[value shr 4]}${HEX[value and 15]}"
            }

    private const val HEX = "0123456789abcdef"
}
