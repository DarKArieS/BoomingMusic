package com.mardous.booming.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.mardous.booming.extensions.hasR
import java.io.File
import java.io.InputStream

/**
 * Access to files in shared storage through folders the user granted with the
 * system folder picker (persisted tree URIs of the external storage provider).
 *
 * Besides writing, this is also how files inside ".hidden" folders are read: MediaStore
 * doesn't index them, so with only READ_MEDIA_AUDIO the app can see those folders but
 * not the files in them.
 */
object DocumentTreeAccess {

    private const val AUTHORITY = "com.android.externalstorage.documents"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var readableTreesCache: List<Uri>? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        readableTreesCache = null
    }

    /** Forget the cached list of granted folders (call after granting/releasing one). */
    fun invalidate() {
        readableTreesCache = null
    }

    private fun readableTrees(context: Context): List<Uri> =
        readableTreesCache ?: context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission && it.uri.authority == AUTHORITY }
            .map { it.uri }
            .filter { runCatching { DocumentsContract.getTreeDocumentId(it) }.isSuccess }
            .also { readableTreesCache = it }

    private fun readableTreeCovering(context: Context, docId: String): Uri? =
        readableTrees(context).firstOrNull { covers(DocumentsContract.getTreeDocumentId(it), docId) }

    /** Inverse of [documentIdOf]: `primary:Music/a.mp3` -> `/storage/emulated/0/Music/a.mp3`. */
    private fun pathOf(docId: String): String? {
        val volume = docId.substringBefore(':', missingDelimiterValue = "")
        if (volume.isEmpty()) return null
        val root = if (volume == "primary") {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        val relative = docId.substringAfter(':').trim('/')
        return if (relative.isEmpty()) root else "$root/$relative"
    }

    /** Whether any folder in [path] (excluding the file name) starts with '.'. */
    fun isInHiddenFolder(path: String): Boolean =
        path.substringBeforeLast('/').split('/').any { it.length > 1 && it.startsWith(".") && it != ".." }

    /** Whether a granted folder lets us read [folder] and everything below it. */
    fun hasReadAccess(context: Context, folder: File): Boolean =
        documentIdOf(folder)?.let { readableTreeCovering(context, it) } != null

    /**
     * True when [folder] is or contains a ".hidden" folder whose files we can't read yet:
     * no all-files access and no granted folder covering it.
     */
    fun needsReadAccess(folder: File): Boolean {
        val context = appContext ?: return false
        if (hasR() && Environment.isExternalStorageManager()) return false
        if (hasReadAccess(context, folder)) return false
        if (isInHiddenFolder(folder.absolutePath + "/")) return true
        return folder.walkTopDown().any { it != folder && it.isDirectory && it.name.startsWith(".") }
    }

    /** A readable document URI for [file] under one of the granted folders, or null. */
    fun findReadableDocumentUri(context: Context, file: File): Uri? {
        val docId = documentIdOf(file) ?: return null
        val tree = readableTreeCovering(context, docId) ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(tree, docId)
    }

    fun findReadableDocumentUri(file: File): Uri? =
        appContext?.let { findReadableDocumentUri(it, file) }

    /** Size and last-modified time (ms) of a document, or null if it can't be read. */
    fun queryFileInfo(context: Context, documentUri: Uri): Pair<Long, Long>? = runCatching {
        val projection = arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        context.contentResolver.query(documentUri, projection, null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) to c.getLong(1) else null
        }
    }.getOrNull()

    /** Whether the file at [path] exists, also checking through granted folders. */
    fun exists(path: String): Boolean {
        val file = File(path)
        if (file.exists()) return true
        val context = appContext ?: return false
        val uri = findReadableDocumentUri(context, file) ?: return false
        return queryFileInfo(context, uri) != null
    }

    /**
     * Paths of every file below [folder] (recursively) listed through a granted folder,
     * keeping those accepted by [filter]. Empty if no granted folder covers [folder].
     */
    fun listFilesRecursively(context: Context, folder: File, filter: (String) -> Boolean): List<String> {
        val rootDocId = documentIdOf(folder) ?: return emptyList()
        val tree = readableTreeCovering(context, rootDocId) ?: return emptyList()
        val result = mutableListOf<String>()
        val pending = ArrayDeque(listOf(rootDocId))
        while (pending.isNotEmpty()) {
            for (child in queryChildren(context, tree, pending.removeLast()).orEmpty()) {
                if (child.isDirectory) {
                    pending.add(child.docId)
                } else if (filter(child.path)) {
                    result.add(child.path)
                }
            }
        }
        return result
    }

    class Entry(val name: String, val path: String, val isDirectory: Boolean, val docId: String = "")

    private fun queryChildren(context: Context, tree: Uri, docId: String): List<Entry>? = runCatching {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val projection = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val childId = c.getString(0) ?: continue
                    val path = pathOf(childId) ?: continue
                    val name = c.getString(2) ?: path.substringAfterLast('/')
                    add(Entry(name, path, c.getString(1) == Document.MIME_TYPE_DIR, childId))
                }
            }
        }
    }.getOrNull()

    /**
     * Children of [dir]. Inside ".hidden" folders the app only sees subfolders, not files,
     * so there they are listed through a granted folder when one covers [dir].
     */
    fun listChildren(dir: File): List<Entry> {
        val context = appContext
        if (context != null && isInHiddenFolder(dir.absolutePath + "/")) {
            val docId = documentIdOf(dir)
            val tree = docId?.let { readableTreeCovering(context, it) }
            if (tree != null) {
                queryChildren(context, tree, docId)?.let { return it }
            }
        }
        return dir.listFiles()?.map { Entry(it.name, it.absolutePath, it.isDirectory) }.orEmpty()
    }

    /** Opens [file] for reading, through a granted folder if the app can't see it directly. */
    fun openInputStream(file: File): InputStream? {
        if (file.isFile && file.canRead()) return file.inputStream()
        val context = appContext ?: return null
        val uri = findReadableDocumentUri(context, file) ?: return null
        return context.contentResolver.openInputStream(uri)
    }

    /** Document id of [file] in the external storage provider, e.g. `primary:Music/a.lrc`. */
    private fun documentIdOf(file: File): String? {
        val path = file.absolutePath
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath
        if (path == primaryRoot || path.startsWith("$primaryRoot/")) {
            return "primary:" + path.removePrefix(primaryRoot).trimStart('/')
        }
        // Removable volumes: /storage/XXXX-XXXX/...
        val match = Regex("^/storage/([^/]+)(?:/(.*))?$").find(path) ?: return null
        val volume = match.groupValues[1]
        if (volume == "emulated" || volume == "self") return null
        return volume + ":" + match.groupValues[2]
    }

    private fun covers(treeDocId: String, docId: String): Boolean {
        if (treeDocId.substringBefore(':') != docId.substringBefore(':')) return false
        val treePath = treeDocId.substringAfter(':').trimEnd('/')
        val docPath = docId.substringAfter(':')
        return treePath.isEmpty() || docPath == treePath || docPath.startsWith("$treePath/")
    }

    /** A writable document URI for [file] under one of the granted folders, or null. */
    fun findDocumentUri(context: Context, file: File): Uri? {
        val docId = documentIdOf(file) ?: return null
        val tree = context.contentResolver.persistedUriPermissions
            .filter { it.isWritePermission && it.uri.authority == AUTHORITY }
            .map { it.uri }
            .filter { runCatching { DocumentsContract.getTreeDocumentId(it) }.isSuccess }
            .firstOrNull { covers(DocumentsContract.getTreeDocumentId(it), docId) }
            ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(tree, docId)
    }

    /** Where the folder picker should open for granting access to [folder]. */
    fun initialUriFor(folder: File?): Uri? {
        val docId = folder?.let { documentIdOf(it) } ?: return null
        return DocumentsContract.buildDocumentUri(AUTHORITY, docId)
    }

    fun persist(context: Context, treeUri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        readableTreesCache = null
    }
}
