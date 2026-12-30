package com.kaiser.rivet.workspace

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SafWorkspace(
    private val resolver: ContentResolver,
    val tree: Uri,
    private val appContext: Context? = null,
) {
    internal fun contextOrNull(): Context? = appContext ?: runCatching {
        ContentResolver::class.java.getDeclaredField("mContext").apply { isAccessible = true }.get(resolver) as? Context
    }.getOrNull()

    private val mutations = Mutex()
    private val providerIo = Dispatchers.IO.limitedParallelism(2)
    private val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)

    private fun requireGrant(): Boolean {
        if (tree.scheme != "content" || !DocumentsContract.isTreeUri(tree)) fail(WorkspaceFailure.Reason.PERMISSION)
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == tree && it.isReadPermission }
            ?: fail(WorkspaceFailure.Reason.PERMISSION)
        return grant.isWritePermission
    }
    private fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    private fun rootId(): String = DocumentsContract.getTreeDocumentId(tree)

    suspend fun stat(path: WorkspacePath): WorkspaceEntry = io { resolve(path) }
    suspend fun displayName(): String = io {
        resolver.query(uri(rootId()), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.trim()?.takeIf {
                it.isNotEmpty() && '/' !in it && '\\' !in it && it.length <= 100
            } else null
        } ?: "Selected project"
    }
    suspend fun listDirectory(path: WorkspacePath): List<WorkspaceEntry> = io { children(resolve(path)) }

    suspend fun listDirectoryPage(path: WorkspacePath, offset: Int, limit: Int): List<WorkspaceEntry> = io {
        require(offset >= 0 && limit > 0)
        childQuery(resolve(path), limit, offset = offset)
    }
    suspend fun isRootEmpty(): Boolean = io {
        val root = resolve(WorkspacePath.ROOT)
        if (!root.directory) fail(WorkspaceFailure.Reason.NOT_DIRECTORY)
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root.documentId)
        signalled { signal ->
            resolver.query(childUri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, signal)?.use { cursor ->
                if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) ||
                    !cursor.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrEmpty()) {
                    fail(WorkspaceFailure.Reason.PROVIDER)
                }
                !cursor.moveToFirst()
            } ?: fail(WorkspaceFailure.Reason.PROVIDER)
        }
    }

    suspend fun readTextFile(path: WorkspacePath): TextSnapshot = io {
        val entry = resolve(path)
        WorkspaceText.snapshot(path, read(entry, WorkspaceText.MAX_BYTES), entry.modifiedTime)
    }

    // One slice of a text file, with the whole-file hash so a later write can still
    // verify it. Only the slice is retained, so a document larger than the editable
    // bound can be paged. Byte offsets snap to character boundaries.
    data class TextRegion(val text: String, val sha256: String, val size: Long,
                          val start: Long, val end: Long, val modifiedTime: Long?)

    suspend fun readTextRegion(path: WorkspacePath, offset: Long, maxBytes: Int): TextRegion = io {
        require(offset >= 0 && maxBytes > 0 && maxBytes <= WorkspaceText.MAX_BYTES)
        val entry = resolve(path)
        if (entry.directory) fail(WorkspaceFailure.Reason.NOT_FILE)
        if (WorkspaceText.isBinaryMime(entry.mimeType, entry.path.name)) fail(WorkspaceFailure.Reason.BINARY)
        val context = currentCoroutineContext()
        val activeInput = AtomicReference<ParcelFileDescriptor.AutoCloseInputStream?>()
        signalled(onCancel = { activeInput.getAndSet(null)?.close() }) { signal ->
            val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "r", signal)
                ?: fail(WorkspaceFailure.Reason.PROVIDER)
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                activeInput.set(input)
                val region = readWorkspaceTextRegion(input, offset, maxBytes) { context.ensureActive() }
                TextRegion(region.text, region.sha256, region.size, region.start, region.end, entry.modifiedTime)
            }
        }
    }
    suspend fun readProjectInstruction(path: WorkspacePath, maxBytes: Int): String = io {
        require(maxBytes in 1..WorkspaceText.MAX_BYTES)
        val entry = resolve(path)
        WorkspaceText.decode(read(entry, maxBytes))
    }
    suspend fun readCreatedFile(path: WorkspacePath): TextSnapshot = io {
        val entry = resolve(path)
        val bytes = read(entry, WorkspaceText.MAX_BYTES, checkMime = false)
        TextSnapshot(path, "", WorkspaceText.sha256(bytes), bytes.size.toLong(), entry.modifiedTime)
    }

    data class BinaryFingerprint(val size: Long, val sha256: String)

    // Runtime copies use the same SAF resolution and cancellation boundary as
    // editor reads, but never decode or retain the file in memory.
    suspend fun copyFileTo(path: WorkspacePath, output: OutputStream,
                           maxBytes: Long? = null): BinaryFingerprint = io {
        require(maxBytes == null || maxBytes >= 0)
        stream(resolve(path), output, maxBytes)
    }

    internal suspend fun readForUpload(path: WorkspacePath, output: OutputStream?, limit: Long):
        Pair<WorkspaceEntry, BinaryFingerprint> = io {
        val entry = resolve(path)
        entry to stream(entry, output, limit)
    }

    suspend fun fingerprint(path: WorkspacePath): BinaryFingerprint = io {
        stream(resolve(path), null)
    }

    internal suspend fun listDirectory(parent: WorkspaceEntry): List<WorkspaceEntry> = io { children(parent) }

    internal suspend fun fingerprint(entry: WorkspaceEntry, buffer: ByteArray): BinaryFingerprint = io {
        stream(entry, null, buffer = buffer)
    }

    internal suspend fun copyFileTo(entry: WorkspaceEntry, output: OutputStream, buffer: ByteArray): BinaryFingerprint =
        io { stream(entry, output, buffer = buffer) }

    // The approval is allowed to promise an Undo copy only if the provider will let
    // Rivet read the document. Opening it and reading one byte catches a revoked or
    // provider-side refusal without copying the whole file twice.
    suspend fun canRead(path: WorkspacePath): Boolean = io {
        val entry = resolve(path)
        if (entry.directory) fail(WorkspaceFailure.Reason.NOT_FILE)
        val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "r")
            ?: fail(WorkspaceFailure.Reason.PROVIDER)
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.read() }
        true
    }

    suspend fun observeStructural(path: WorkspacePath, recursive: Boolean): WorkspaceStructuralStamp = io {
        val entry = resolve(path)
        structuralStamp(entry, resolve(path.parent()), recursive)
    }

    private suspend fun requireStructural(path: WorkspacePath, expected: WorkspaceStructuralStamp): WorkspaceEntry {
        return try {
            val entry = resolve(path)
            val actual = structuralStamp(entry, resolve(path.parent()), expected.recursive)
            if (actual != expected || resolve(path).documentId != entry.documentId) {
                fail(WorkspaceFailure.Reason.STALE_TARGET)
            }
            entry
        } catch (failure: WorkspaceFailure) {
            if (failure.reason in setOf(WorkspaceFailure.Reason.MISSING, WorkspaceFailure.Reason.NOT_DIRECTORY,
                    WorkspaceFailure.Reason.DUPLICATE)) fail(WorkspaceFailure.Reason.STALE_TARGET)
            throw failure
        }
    }

    private suspend fun structuralStamp(entry: WorkspaceEntry, parent: WorkspaceEntry,
                                        recursive: Boolean): WorkspaceStructuralStamp {
        val state = if (entry.directory) {
            if (!recursive) null else {
                val digest = MessageDigest.getInstance("SHA-256")
                val seen = mutableSetOf<String>()
                fun field(value: String) {
                    val encoded = value.toByteArray(Charsets.UTF_8)
                    digest.update(byteArrayOf((encoded.size ushr 24).toByte(), (encoded.size ushr 16).toByte(),
                        (encoded.size ushr 8).toByte(), encoded.size.toByte()))
                    digest.update(encoded)
                }
                suspend fun visit(node: WorkspaceEntry) {
                    if (!seen.add(node.documentId)) {
                        fail(WorkspaceFailure.Reason.LIMIT)
                    }
                    field(node.path.value)
                    field(node.documentId)
                    field(if (node.directory) "directory" else "file")
                    if (node.directory) children(node).forEach { visit(it) }
                    else {
                        val fingerprint = stream(node, null)
                        field(fingerprint.size.toString())
                        field(fingerprint.sha256)
                    }
                }
                visit(entry)
                digest.digest().toHex()
            }
        } else {
            val fingerprint = stream(entry, null)
            "${fingerprint.size}:${fingerprint.sha256}"
        }
        return WorkspaceStructuralStamp(entry.documentId, parent.documentId, entry.directory, state, recursive)
    }

    suspend fun writeFileFrom(path: WorkspacePath, input: InputStream, expectedSha256: String,
                              expectedDocumentId: String? = null): BinaryFingerprint = io {
        mutations.withLock {
            val entry = resolve(path)
            if (expectedDocumentId != null && entry.documentId != expectedDocumentId) {
                fail(WorkspaceFailure.Reason.CONFLICT)
            }
            if (entry.directory) fail(WorkspaceFailure.Reason.NOT_FILE)
            if (!entry.capabilities.write) fail(WorkspaceFailure.Reason.UNSUPPORTED)
            val rollback = RollbackBuffer(entry.size, SAF_ROLLBACK_BYTES)
            if (stream(entry, rollback).sha256 != expectedSha256) fail(WorkspaceFailure.Reason.CONFLICT)
            val original = rollback.take() ?: fail(WorkspaceFailure.Reason.REPLACE_TOO_LARGE)
            currentCoroutineContext().ensureActive()
            // Opening "rwt" truncates and SAF has no atomic replace, so keep the
            // previous bytes until the new content is verified.
            withContext(NonCancellable) {
                var truncated = false
                val written = MessageDigest.getInstance("SHA-256")
                var count = 0L
                try {
                    val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "rwt")
                        ?: fail(WorkspaceFailure.Reason.WRITE)
                    truncated = true
                    ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            output.write(buffer, 0, size)
                            written.update(buffer, 0, size)
                            count += size
                        }
                        output.flush()
                    }
                    val writtenDigest = written.digest().toHex()
                    val updatedEntry = resolve(path)
                    // Avoid re-reading bytes we just hashed on write when provider metadata agrees;
                    // still fall back to full read-back verification if size is missing or mismatched.
                    val verified = if (updatedEntry.size != null && updatedEntry.size == count) {
                        BinaryFingerprint(count, writtenDigest)
                    } else {
                        stream(updatedEntry, null)
                    }
                    if (verified.size != count || verified.sha256 != writtenDigest) {
                        fail(WorkspaceFailure.Reason.WRITE)
                    }
                    verified
                } catch (e: Exception) {
                    if (truncated) restore(entry, original)
                    if (e is CancellationException || e is WorkspaceFailure) throw e
                    fail(WorkspaceFailure.Reason.WRITE)
                }
            }
        }
    }

    suspend fun writeTextFile(path: WorkspacePath, content: String, expectedHash: String): TextSnapshot =
        writeTextFile(path, content, expectedHash, beforeReplace = {})

    internal suspend fun writeTextFile(path: WorkspacePath, content: String, expectedHash: String,
                                       beforeReplace: suspend () -> Unit): TextSnapshot = io {
        mutations.withLock { write(path, content, expectedHash, beforeReplace) }
    }
    suspend fun applyTextPatch(path: WorkspacePath, expectedHash: String, edits: List<TextEdit>): TextSnapshot = io {
        mutations.withLock {
            val entry = resolve(path)
            val bytes = read(entry, WorkspaceText.MAX_BYTES)
            WorkspaceText.requireHash(bytes, expectedHash)
            val replacement = WorkspaceText.patch(WorkspaceText.decode(bytes), edits)
            write(path, replacement, expectedHash)
        }
    }

    private suspend fun write(path: WorkspacePath, content: String, expectedHash: String,
                              beforeReplace: suspend () -> Unit = {}): TextSnapshot {
        val bytes = WorkspaceText.encode(content)
        val entry = resolve(path)
        if (entry.directory || !entry.capabilities.write) fail(WorkspaceFailure.Reason.UNSUPPORTED)
        val original = read(entry, WorkspaceText.MAX_BYTES)
        WorkspaceText.requireHash(original, expectedHash)
        beforeReplace()
        currentCoroutineContext().ensureActive()
        // SAF has no portable compare-and-swap or atomic replace. Opening "rwt"
        // truncates, so keep the previous bytes to put back if the write fails.
        return withContext(NonCancellable) {
            var truncated = false
            try {
                val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "rwt")
                    ?: fail(WorkspaceFailure.Reason.WRITE)
                truncated = true
                ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { it.write(bytes); it.flush() }
                val updated = resolve(path)
                val actual = read(updated, WorkspaceText.MAX_BYTES)
                if (!actual.contentEquals(bytes)) fail(WorkspaceFailure.Reason.WRITE)
                WorkspaceText.snapshot(path, actual, updated.modifiedTime)
            } catch (e: Exception) {
                if (truncated) restore(entry, original)
                if (e is CancellationException) throw e
                fail(WorkspaceFailure.Reason.WRITE)
            }
        }
    }

    // A text MIME can append .txt; extension lookup can also misclassify source
    // files (for example .ts as video). Let the requested name stand on its own.
    internal suspend fun publishNewFile(
        path: WorkspacePath,
        input: InputStream,
        expected: BinaryFingerprint,
    ): Boolean = io {
        mutations.withLock {
            requireNonRoot(path)
            val parent = resolve(path.parent())
            if (!parent.directory) fail(WorkspaceFailure.Reason.NOT_DIRECTORY)
            if (!parent.capabilities.create) fail(WorkspaceFailure.Reason.UNSUPPORTED)
            absent(parent, path.name)
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                val temporary = ".rivet-${java.util.UUID.randomUUID()}.tmp"
                val created = DocumentsContract.createDocument(
                    resolver, uri(parent.documentId), "application/octet-stream", temporary,
                ) ?: fail(WorkspaceFailure.Reason.PROVIDER)
                var cleanup: WorkspaceEntry? = returnedChild(parent, created)
                try {
                    val entry = requireNotNull(cleanup)
                    if (!entry.capabilities.rename) return@withContext false
                    if (!entry.capabilities.write) fail(WorkspaceFailure.Reason.UNSUPPORTED)
                    val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "rwt")
                        ?: fail(WorkspaceFailure.Reason.WRITE)
                    val written = MessageDigest.getInstance("SHA-256")
                    var count = 0L
                    ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            output.write(buffer, 0, size)
                            written.update(buffer, 0, size)
                            count += size
                        }
                        output.flush()
                    }
                    val writtenFingerprint = BinaryFingerprint(count, written.digest().toHex())
                    if (writtenFingerprint != expected) fail(WorkspaceFailure.Reason.WRITE)
                    // Only re-read over SAF if the provider cannot confirm the exact byte count.
                    val createdMeta = returnedChild(parent, created)
                    if (createdMeta.size == null || createdMeta.size != count) {
                        if (stream(createdMeta, null) != expected) fail(WorkspaceFailure.Reason.WRITE)
                    }
                    absent(parent, path.name)
                    val moved = DocumentsContract.renameDocument(resolver, uri(entry.documentId), path.name)
                        ?: fail(WorkspaceFailure.Reason.PROVIDER)
                    val published = returnedChild(parent, moved)
                    cleanup = published
                    if (published.path != path) fail(WorkspaceFailure.Reason.WRITE)
                    cleanup = null
                    true
                } finally {
                    cleanup?.let { entry ->
                        if (!DocumentsContract.deleteDocument(resolver, uri(entry.documentId)) ||
                            childQuery(parent, 1) { it.documentId == entry.documentId }.isNotEmpty()) {
                            fail(WorkspaceFailure.Reason.PROVIDER)
                        }
                    }
                }
            }
        }
    }

    suspend fun createFile(path: WorkspacePath): WorkspaceEntry = create(path, "application/octet-stream")
    suspend fun createFileWithParents(path: WorkspacePath): WorkspaceEntry = create(path, "application/octet-stream", createParents = true)
    suspend fun createDirectory(path: WorkspacePath): WorkspaceEntry = create(path, Document.MIME_TYPE_DIR)

    internal data class ToolFileCreation(
        val entry: WorkspaceEntry,
        val snapshot: TextSnapshot?,
        val inspectionError: WorkspaceFailure.Reason? = null,
    )

    internal suspend fun createToolFile(path: WorkspacePath, content: String?): ToolFileCreation {
        val bytes = content?.let(WorkspaceText::encode)
        var created: Uri? = null
        try {
            return io {
                mutations.withLock {
                    requireNonRoot(path)
                    createParentsLocked(path)
                    val entry = createLocked(path, "application/octet-stream") { created = it }
                    currentCoroutineContext().ensureActive()
                    if (bytes == null) {
                        return@withLock try {
                            ToolFileCreation(entry, readCreatedFile(entry.path))
                        } catch (failure: WorkspaceFailure) {
                            ToolFileCreation(entry, null, failure.reason)
                        }
                    }
                    if (!entry.capabilities.write) fail(WorkspaceFailure.Reason.UNSUPPORTED)
                    val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "rwt")
                        ?: fail(WorkspaceFailure.Reason.WRITE)
                    ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output -> output.write(bytes) }
                    val actual = read(entry, WorkspaceText.MAX_BYTES, checkMime = false)
                    if (!actual.contentEquals(bytes)) fail(WorkspaceFailure.Reason.WRITE)
                    ToolFileCreation(entry, WorkspaceText.snapshot(entry.path, actual, entry.modifiedTime))
                }
            }
        } catch (failure: Exception) {
            created?.let { document ->
                withContext(NonCancellable + providerIo) {
                    mutations.withLock {
                        try {
                            if (!DocumentsContract.deleteDocument(resolver, document)) fail(WorkspaceFailure.Reason.PROVIDER)
                        } catch (cleanup: Exception) {
                            failure.addSuppressed(cleanup)
                            android.util.Log.w("RivetWorkspace", "Could not roll back an unfinished file creation", cleanup)
                        }
                    }
                }
            }
            throw failure
        }
    }

    private suspend fun create(path: WorkspacePath, mime: String,
                               createParents: Boolean = false): WorkspaceEntry = io {
        mutations.withLock {
            requireNonRoot(path)
            if (createParents) createParentsLocked(path)
            createLocked(path, mime)
        }
    }

    private suspend fun createParentsLocked(path: WorkspacePath) {
        // resolve() is suspend, but CreateParents.missing takes a plain
        // predicate — probe existence first, then hand it a set lookup.
        val existing = mutableSetOf<WorkspacePath>()
        var probe = WorkspacePath.ROOT
        for (segment in path.segments.dropLast(1)) {
            probe = probe.child(segment)
            val entry = try {
                resolve(probe)
            } catch (e: WorkspaceFailure) {
                if (e.reason != WorkspaceFailure.Reason.MISSING) throw e
                null
            }
            if (entry != null) {
                if (!entry.directory) fail(WorkspaceFailure.Reason.NOT_DIRECTORY)
                existing += probe
            }
        }
        val missing = CreateParents.missing(path) { it in existing }
        for (parent in missing) createLocked(parent, Document.MIME_TYPE_DIR)
    }

    private suspend fun createLocked(path: WorkspacePath, mime: String, onCreated: (Uri) -> Unit = {}): WorkspaceEntry {
        val parent = resolve(path.parent())
        if (!parent.directory) fail(WorkspaceFailure.Reason.NOT_DIRECTORY)
        if (!parent.capabilities.create) fail(WorkspaceFailure.Reason.UNSUPPORTED)
        absent(parent, path.name)
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            val created = DocumentsContract.createDocument(resolver, uri(parent.documentId), mime, path.name)
                ?: fail(WorkspaceFailure.Reason.PROVIDER)
            onCreated(created)
            val confirmed = returnedChild(parent, created)
            if (mime != Document.MIME_TYPE_DIR && confirmed.path.name != path.name &&
                confirmed.capabilities.rename && childQuery(parent, 1) { it.path.name == path.name }.isEmpty()) {
                // One correction, within the same approved create. A refusal must
                // not turn a successful create into a retry that duplicates it.
                val renamed = try {
                    DocumentsContract.renameDocument(resolver, uri(confirmed.documentId), path.name)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (renamed != null) onCreated(renamed)
                returnedChild(parent, renamed ?: uri(confirmed.documentId))
            } else confirmed
        }
    }

    suspend fun delete(path: WorkspacePath, approved: WorkspaceStructuralStamp? = null) =
        delete(path, null, false, approved)

    suspend fun deleteIfUnchanged(path: WorkspacePath, expected: BinaryFingerprint?) =
        delete(path, expected, true, null)

    internal suspend fun deleteIfUnchanged(path: WorkspacePath, expected: BinaryFingerprint?, documentId: String) =
        delete(path, expected, true, null, documentId)

    private suspend fun delete(path: WorkspacePath, expected: BinaryFingerprint?, requireEmpty: Boolean,
                               approved: WorkspaceStructuralStamp?, expectedId: String? = null) = io {
        mutations.withLock {
            requireNonRoot(path)
            val entry = if (approved == null) resolve(path) else requireStructural(path, approved)
            if (expectedId != null && entry.documentId != expectedId) fail(WorkspaceFailure.Reason.CONFLICT)
            if (!entry.capabilities.delete) fail(WorkspaceFailure.Reason.UNSUPPORTED)
            if (entry.directory) {
                if (requireEmpty && childQuery(entry, 1).isNotEmpty()) fail(WorkspaceFailure.Reason.CONFLICT)
            } else if (requireEmpty) {
                if (expected == null || stream(entry, null) != expected) fail(WorkspaceFailure.Reason.CONFLICT)
            }
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                if (!DocumentsContract.deleteDocument(resolver, uri(entry.documentId))) fail(WorkspaceFailure.Reason.PROVIDER)
                if (childQuery(resolve(path.parent()), 1) { it.documentId == entry.documentId }.isNotEmpty()) {
                    fail(WorkspaceFailure.Reason.PROVIDER)
                }
            }
        }
    }

    suspend fun rename(path: WorkspacePath, newName: String,
                       approved: WorkspaceStructuralStamp? = null): WorkspaceEntry = io {
        mutations.withLock {
            requireNonRoot(path)
            WorkspacePath.validateName(newName)
            val entry = if (approved == null) resolve(path) else requireStructural(path, approved)
            if (!entry.capabilities.rename) fail(WorkspaceFailure.Reason.UNSUPPORTED)
            val parent = resolve(path.parent())
            absent(parent, newName)
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                val renamed = DocumentsContract.renameDocument(resolver, uri(entry.documentId), newName)
                    ?: fail(WorkspaceFailure.Reason.PROVIDER)
                returnedChild(parent, renamed)
            }
        }
    }

    // Destination is an existing directory; the provider preserves the source name.
    suspend fun move(source: WorkspacePath, destination: WorkspacePath,
                     approvedSource: WorkspaceStructuralStamp? = null,
                     approvedDestination: WorkspaceStructuralStamp? = null): WorkspaceEntry = io {
        mutations.withLock {
            requireNonRoot(source)
            val entry = if (approvedSource == null) resolve(source) else requireStructural(source, approvedSource)
            if (destination.isWithin(source) || destination == source.parent()) fail(WorkspaceFailure.Reason.INVALID_PATH)
            val target = if (approvedDestination == null) resolve(destination)
                else requireStructural(destination, approvedDestination)
            if (!target.directory) fail(WorkspaceFailure.Reason.NOT_DIRECTORY)
            if (!entry.capabilities.move || !target.capabilities.create) fail(WorkspaceFailure.Reason.UNSUPPORTED)
            val parent = resolve(source.parent())
            // Reject provider aliases as well as lexical descendants.
            for (depth in 0..destination.segments.size) {
                val ancestor = WorkspacePath.parse(destination.segments.take(depth).joinToString("/"))
                if (resolve(ancestor).documentId == entry.documentId) fail(WorkspaceFailure.Reason.INVALID_PATH)
            }
            absent(target, source.name)
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                val moved = DocumentsContract.moveDocument(resolver, uri(entry.documentId), uri(parent.documentId), uri(target.documentId))
                    ?: fail(WorkspaceFailure.Reason.PROVIDER)
                val confirmed = returnedChild(target, moved)
                if (childQuery(parent, 1) { it.documentId == entry.documentId }.isNotEmpty()) fail(WorkspaceFailure.Reason.PROVIDER)
                confirmed
            }
        }
    }

    suspend fun search(query: String, startPath: WorkspacePath = WorkspacePath.ROOT,
        limits: SearchLimits = SearchLimits()): SearchReport = io {
        searchWorkspace(query, resolve(startPath), limits,
            { directory, cap -> io { children(directory, cap) } },
            { entry, cap -> io { read(entry, cap) } })
    }

    private suspend fun absent(parent: WorkspaceEntry, name: String) {
        if (childQuery(parent, 1) { it.path.name == name }.isNotEmpty()) fail(WorkspaceFailure.Reason.DUPLICATE)
    }
    private suspend fun returnedChild(parent: WorkspaceEntry, returned: Uri): WorkspaceEntry {
        if (returned.authority != tree.authority) fail(WorkspaceFailure.Reason.PROVIDER)
        val id = DocumentsContract.getDocumentId(returned)
        return childQuery(parent, 2) { it.documentId == id }.singleOrNull()
            ?: fail(WorkspaceFailure.Reason.PROVIDER)
    }

    private suspend fun resolve(path: WorkspacePath): WorkspaceEntry {
        val root = query(uri(rootId()), WorkspacePath.ROOT, false, 1).singleOrNull()
            ?: fail(WorkspaceFailure.Reason.MISSING)
        var entry = root
        val seen = mutableSetOf(root.documentId)
        for (segment in path.segments) {
            val matches = childQuery(entry, 2) { it.path.name == segment }
            if (matches.isEmpty()) fail(WorkspaceFailure.Reason.MISSING)
            if (matches.size != 1) fail(WorkspaceFailure.Reason.DUPLICATE)
            entry = matches.single()
            if (!seen.add(entry.documentId)) fail(WorkspaceFailure.Reason.INVALID_PATH)
        }
        return entry
    }
    private suspend fun children(parent: WorkspaceEntry, cap: Int = Int.MAX_VALUE): List<WorkspaceEntry> =
        childQuery(parent, cap).sortedWith(WorkspaceEntry.ORDER)

    private suspend fun childQuery(
        parent: WorkspaceEntry, cap: Int, offset: Int = 0, select: (WorkspaceEntry) -> Boolean = { true },
    ): List<WorkspaceEntry> {
        if (!parent.directory) fail(WorkspaceFailure.Reason.NOT_DIRECTORY)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent.documentId)
        return query(uri, parent.path, true, cap, offset, select)
    }

    private suspend fun query(
        target: Uri, path: WorkspacePath, childQuery: Boolean, cap: Int,
        offset: Int = 0, select: (WorkspaceEntry) -> Boolean = { true },
    ): List<WorkspaceEntry> {
        val writable = requireGrant()
        val context = currentCoroutineContext()
        return signalled { signal ->
            resolver.query(target, projection, null, signal)?.use { cursor ->
                if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) ||
                    !cursor.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrEmpty()) {
                    fail(WorkspaceFailure.Reason.PROVIDER)
                }
                val indices = projection.map(cursor::getColumnIndex)
                fun string(column: Int): String? = indices[column].takeIf { it >= 0 }?.let {
                    if (cursor.isNull(it)) null else cursor.getString(it)
                }
                fun number(column: Int): Long? = indices[column].takeIf { it >= 0 }?.let {
                    if (cursor.isNull(it)) null else cursor.getLong(it)
                }
                val entries = mutableListOf<WorkspaceEntry>()
                if (offset > 0 && !cursor.moveToPosition(offset - 1)) return@use entries
                while (entries.size < cap && cursor.moveToNext()) {
                    context.ensureActive()
                    val id = string(0) ?: fail(WorkspaceFailure.Reason.PROVIDER)
                    val name = string(1) ?: fail(WorkspaceFailure.Reason.PROVIDER)
                    val mime = string(2) ?: "application/octet-stream"
                    val flags = number(5)?.toInt() ?: 0
                    fun flag(value: Int) = writable && flags and value != 0
                    val entryPath = if (childQuery) path.child(name) else path
                    val directory = mime == Document.MIME_TYPE_DIR
                    val entry = WorkspaceEntry(entryPath, id, directory, mime,
                        number(3)?.takeIf { it >= 0 },
                        number(4)?.takeIf { it > 0 },
                        WorkspaceCapabilities(
                            create = directory && flag(Document.FLAG_DIR_SUPPORTS_CREATE),
                            write = !directory && flag(Document.FLAG_SUPPORTS_WRITE),
                            delete = !entryPath.isRoot && flag(Document.FLAG_SUPPORTS_DELETE),
                            rename = !entryPath.isRoot && flag(Document.FLAG_SUPPORTS_RENAME),
                            move = !entryPath.isRoot && flag(Document.FLAG_SUPPORTS_MOVE)))
                    if (select(entry)) entries.add(entry)
                }
                entries
            } ?: fail(WorkspaceFailure.Reason.PROVIDER)
        }
    }

    private suspend fun read(entry: WorkspaceEntry, limit: Int, checkMime: Boolean = true): ByteArray {
        requireGrant()
        if (entry.directory) fail(WorkspaceFailure.Reason.NOT_FILE)
        if (checkMime && WorkspaceText.isBinaryMime(entry.mimeType, entry.path.name)) fail(WorkspaceFailure.Reason.BINARY)
        if (entry.size != null && entry.size > limit) fail(WorkspaceFailure.Reason.TOO_LARGE)
        val context = currentCoroutineContext()
        val activeInput = AtomicReference<ParcelFileDescriptor.AutoCloseInputStream?>()
        return signalled(onCancel = { activeInput.getAndSet(null)?.close() }) { signal ->
            val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "r", signal)
                ?: fail(WorkspaceFailure.Reason.PROVIDER)
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                activeInput.set(input)
                context.ensureActive()
                WorkspaceText.readBounded(input, limit) { context.ensureActive() }
            }
        }
    }

    private suspend fun stream(
        entry: WorkspaceEntry,
        output: OutputStream?,
        limitBytes: Long? = null,
        buffer: ByteArray = ByteArray(64 * 1024),
    ): BinaryFingerprint {
        if (entry.directory) fail(WorkspaceFailure.Reason.NOT_FILE)
        val context = currentCoroutineContext()
        val activeInput = AtomicReference<ParcelFileDescriptor.AutoCloseInputStream?>()
        return signalled(onCancel = { activeInput.getAndSet(null)?.close() }) { signal ->
            val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "r", signal)
                ?: fail(WorkspaceFailure.Reason.PROVIDER)
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                activeInput.set(input)
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                while (true) {
                    context.ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    if (limitBytes != null && count + size > limitBytes) fail(WorkspaceFailure.Reason.LIMIT)
                    digest.update(buffer, 0, size)
                    output?.write(buffer, 0, size)
                    count += size
                }
                BinaryFingerprint(count, digest.digest().toHex())
            }
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private suspend fun <T> signalled(onCancel: () -> Unit = {}, block: (CancellationSignal) -> T): T = coroutineScope {
        val signal = CancellationSignal()
        val cancellation = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally {
                signal.cancel()
                try { onCancel() } catch (_: java.io.IOException) { }
            }
        }
        try { block(signal) } finally { cancellation.cancel() }
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(providerIo) {
        try {
            requireGrant()
            block()
        } catch (e: CancellationException) { throw e
        } catch (e: WorkspaceFailure) { throw e
        } catch (_: SecurityException) { fail(WorkspaceFailure.Reason.PERMISSION)
        } catch (_: FileNotFoundException) { fail(WorkspaceFailure.Reason.MISSING)
        } catch (_: UnsupportedOperationException) { fail(WorkspaceFailure.Reason.UNSUPPORTED)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            fail(WorkspaceFailure.Reason.PROVIDER)
        }
    }

    // Puts back the bytes that were there before a failed write. Best effort: a
    // failed restore must not hide the write failure the caller needs to see.
    private suspend fun restore(entry: WorkspaceEntry, original: ByteArray?) {
        if (original == null) return
        try {
            val descriptor = resolver.openFileDescriptor(uri(entry.documentId), "rwt") ?: return
            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { it.write(original); it.flush() }
        } catch (_: Exception) { }
    }

    private fun requireNonRoot(path: WorkspacePath) {
        if (path.isRoot) fail(WorkspaceFailure.Reason.ROOT)
    }

    private fun fail(reason: WorkspaceFailure.Reason): Nothing = throw WorkspaceFailure(reason)

}

internal const val SAF_ROLLBACK_BYTES = 8 * 1024 * 1024

private class RollbackBuffer(size: Long?, private val limit: Int) : OutputStream() {
    private val bytes = ByteArrayOutputStream(
        if (size != null && size in 0..limit.toLong()) size.toInt() else 0,
    )
    private var overflowed = false

    override fun write(b: Int) {
        if (bytes.size() >= limit) overflowed = true else bytes.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        val room = limit - bytes.size()
        if (len > room) {
            overflowed = true
            if (room > 0) bytes.write(b, off, room)
        } else {
            bytes.write(b, off, len)
        }
    }

    fun take(): ByteArray? = if (overflowed) null else bytes.toByteArray()
}
