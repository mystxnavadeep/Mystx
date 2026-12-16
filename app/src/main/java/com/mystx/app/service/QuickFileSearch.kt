package com.mystx.app.service

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.Locale

/** Searches only metadata inside explicitly granted Storage Access Framework folders. */
internal object QuickFileSearch {
    data class Hit(val name: String, val mime: String, val uri: Uri, val folder: String)
    data class Result(val hits: List<Hit>, val limited: Boolean, val inaccessible: Int)
    private data class Folder(val tree: Uri, val id: String, val path: String, val depth: Int)
    const val MAX_VISITED = 5_000
    const val MAX_RESULTS = 100
    private const val MAX_DEPTH = 20

    fun matches(name: String, query: String): Boolean {
        val terms = query.trim().lowercase(Locale.ROOT).split(Regex("""\s+""")).filter { it.isNotBlank() }
        val lower = name.lowercase(Locale.ROOT)
        return terms.isNotEmpty() && terms.all { lower.contains(it) }
    }

    fun grantedFolders(context: Context): List<Uri> = context.contentResolver.persistedUriPermissions
        .filter { it.isReadPermission && it.uri.scheme == "content" && it.uri.pathSegments.firstOrNull() == "tree" && it.uri.pathSegments.size >= 2 }.map { it.uri }.distinct()

    suspend fun search(context: Context, trees: List<Uri>, query: String): Result = withContext(Dispatchers.IO) {
        if (query.isBlank() || query.length > 200) return@withContext Result(emptyList(), false, 0)
        val granted = grantedFolders(context).toSet()
        val queue = ArrayDeque<Folder>()
        val seen = HashSet<Pair<Uri, String>>()
        val hits = ArrayList<Hit>()
        var inaccessible = 0
        var visited = 0
        var limited = false
        for (tree in trees.distinct()) {
            if (tree !in granted) { inaccessible++; continue }
            try {
                val id = DocumentsContract.getTreeDocumentId(tree)
                queue.add(Folder(tree, id, id.substringAfterLast(':').ifBlank { "Selected folder" }, 0))
            } catch (_: IllegalArgumentException) { inaccessible++ }
        }
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            if (visited >= MAX_VISITED || hits.size >= MAX_RESULTS) { limited = true; break }
            val folder = queue.removeFirst()
            if (!seen.add(folder.tree to folder.id)) continue
            try {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder.tree, folder.id)
                val cursor = context.contentResolver.query(children, columns, null, null, null)
                if (cursor == null) { inaccessible++; continue }
                cursor.use {
                    while (it.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        if (visited >= MAX_VISITED || hits.size >= MAX_RESULTS) { limited = true; break }
                        visited++
                        val id = it.getString(0) ?: continue
                        val name = it.getString(1)?.takeIf { n -> n.isNotBlank() } ?: continue
                        val mime = it.getString(2) ?: "application/octet-stream"
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (folder.depth < MAX_DEPTH) queue.add(Folder(folder.tree, id, folder.path + "/" + name, folder.depth + 1))
                            else limited = true
                        } else if (matches(name, query)) {
                            val uri = DocumentsContract.buildDocumentUriUsingTree(folder.tree, id)
                            hits.add(Hit(name, mime, uri, folder.path))
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { inaccessible++ }
        }
        Result(hits.distinctBy { it.uri }.sortedBy { it.name.lowercase(Locale.ROOT) }, limited, inaccessible)
    }
}
