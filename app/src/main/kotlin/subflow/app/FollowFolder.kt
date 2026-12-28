package subflow.app

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException

internal class FollowFolder(private val resolver: ContentResolver, private val tree: Uri) {
    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    fun save(rule: AnimeFollowRule, file: DownloadedSubtitle): Uri {
        val anime = directory(root, folderName(rule.title) + " [AniList " + rule.animeId + "]")
        val season = directory(anime, "Temporada " + rule.season.toString().padStart(2, '0'))
        val existing = children(season).firstOrNull { it.first == file.name }?.second
        if (existing != null && runCatching { read(existing).contentEquals(file.bytes) }.getOrDefault(false)) return existing
        val target = DocumentsContract.createDocument(resolver, season, exportMime(file.name), file.name)
            ?: throw IOException("No se pudo crear " + file.name)
        try {
            val stream = resolver.openOutputStream(target, "w") ?: throw IOException("No se pudo escribir " + file.name)
            stream.use { it.write(file.bytes) }
            return target
        } catch (failure: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            throw failure
        }
    }

    fun read(uri: Uri): ByteArray = resolver.openInputStream(uri)?.use { stream ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            check(output.size() + count <= 32 * 1024 * 1024) { "El subtítulo supera 32 MiB" }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: throw IOException("No se pudo leer el subtítulo guardado")

    private fun directory(parent: Uri, name: String) =
        children(parent).firstOrNull {
            it.first == name && it.third == DocumentsContract.Document.MIME_TYPE_DIR
        }?.second ?: DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
        ?: throw IOException("No se pudo crear la carpeta " + name)

    private fun children(parent: Uri): List<Triple<String, Uri, String?>> {
        val fields = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        return resolver.query(children, fields, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Triple(cursor.getString(1), DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)),
                        cursor.getString(2)))
                }
            }
        } ?: throw IOException("No se pudo acceder a la carpeta de destino")
    }
}

private fun folderName(value: String) = value.map {
    if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it
}.joinToString("").trim(' ', '.').take(100).ifBlank { "Anime" }
