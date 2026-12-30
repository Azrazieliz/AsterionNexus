package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.system.Os
import androidx.annotation.WorkerThread
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Source for both selecting Knowledge and training from Library. The page is
 * provider metadata, never a pixel source. A stage is private to the caller
 * and has no import, publication or offline-pin side effects. A complete
 * authenticated provider read can retain cloud-only integrity custody. */
internal object NexusCloudOriginals {
    data class Entry(
        val name: String, val path: String, val directory: Boolean, val uri: Uri,
        val size: Long, val mime: String, val objectId: Long
    )
    data class Page(val entries: List<Entry>, val hasMore: Boolean)

    @WorkerThread
    fun accounts(context: Context): List<String> =
        NexusCloudAccess.browseDirectory(context).accounts.map { it.scope }

    @WorkerThread
    fun page(context: Context, scope: String, folder: String, page: Int): Page {
        val client = FgTeraboxClient.forScope(context, scope)
        val rows = client.browseDirectoryPage(folder, page)
        val seen = HashSet<String>()
        val entries = buildList {
            for (i in 0 until rows.length()) {
                if (Thread.currentThread().isInterrupted) throw NexusCloudReadback.Stopped()
                val row = rows.getJSONObject(i)
                val path = row.getString("path")
                val name = path.substringAfterLast('/')
                check(NexusFolderPolicy.directChild(folder, path) && seen.add(path) &&
                    row.optString("server_filename", name) == name && row.optInt("errno", 0) == 0) {
                    "TeraBox returned an inconsistent folder page"
                }
                val id = FgCloudRevision.number(row, "fs_id", 0)
                val size = FgCloudRevision.number(row, "size", -1)
                val folderRow = when (FgCloudRevision.number(row, "isdir", -1)) {
                    1L -> true
                    0L -> false
                    else -> throw IOException("Unconfirmed TeraBox item type")
                }
                val modified = FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row, "server_mtime", 0))
                val md5 = FgCloudRevision.checksum(row.opt("md5") as? String)
                val uri = when {
                    folderRow -> FgTeraboxDocumentsProvider.folderUriForAccount(scope, path)
                    size < 0 -> throw IOException("Missing TeraBox file extent")
                    else -> FgTeraboxDocumentsProvider.uriForAccountVersion(scope, path, size, id.toString(), modified, md5)
                }
                val mime = if (folderRow) android.provider.DocumentsContract.Document.MIME_TYPE_DIR
                    else FgTeraboxClient.mime(name)
                add(Entry(name, path, folderRow, uri, size, mime, id))
            }
        }
        client.requireScope(scope)
        return Page(entries, rows.length() >= FgTeraboxClient.pageSize())
    }

    /** Keyset search of the full retained account, including folders that the
     * user has never opened. Only observed, versioned files are selectable.
     * Live folder browsing above remains independent of index coverage. */
    @WorkerThread
    fun knowledge(context: Context, scope: String, afterPath: String = ""): Page {
        val client = FgTeraboxClient.forScope(context, scope)
        return FgTeraboxSearchIndex(context, client, scope, null).use { index ->
            val start = index.previewFrontier()
            if (start.generation <= 0) return@use Page(emptyList(), false)
            val rows = ArrayList<Entry>()
            index.metadata().rawQuery(
                """SELECT path,name,size,fs_id,modified,checksum FROM objects o
                    WHERE scope=? AND generation=? AND folder=0 AND path>? AND size>0
                    AND fs_id>0 AND modified>0 AND lower(name) LIKE '%.asterion'
                    AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope
                    AND s.generation=o.generation AND s.path=o.path)
                    ORDER BY path COLLATE BINARY LIMIT 101""",
                arrayOf(scope, start.generation.toString(), afterPath)
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val path = cursor.getString(0)
                    val name = cursor.getString(1)
                    val size = cursor.getLong(2)
                    val id = cursor.getLong(3)
                    val uri = FgTeraboxDocumentsProvider.uriForAccountVersion(scope, path, size,
                        id.toString(), cursor.getLong(4), FgCloudRevision.checksum(cursor.getString(5)))
                    rows.add(Entry(name, path, false, uri, size, NexusAsterionPackage.MIME, id))
                }
            }
            client.requireScope(scope)
            check(index.previewFrontier().generation == start.generation) { "TeraBox catalogue changed" }
            Page(rows.take(100), rows.size > 100)
        }
    }

    /** Stream one pinned object. Re-open from zero on a CDN prefix, and
     * check the selected object both before and after the last byte. The
     * final filename cannot replace another file, even on a duplicate job. */
    @WorkerThread
    fun stage(context: Context, uri: Uri, destination: File, maximumBytes: Long = Long.MAX_VALUE,
              stop: () -> Boolean = { false }): String {
        val actualUri=FgTeraboxDocumentsProvider.currentExactReadUri(context,uri)
        val source = FgTeraboxDocumentsProvider.scopedFile(actualUri)
        val requested = FgTeraboxDocumentsProvider.revisionForUri(actualUri)
            ?: throw IOException("Refresh the folder to recover this file’s exact revision")
        require(requested.size==source.size&&source.size in 1..maximumBytes){
            "The exact original is empty or exceeds the approved original byte limit."
        }
        val dir = checkNotNull(destination.parentFile).canonicalFile
        val root = context.dataDir.canonicalFile
        require(dir.path.startsWith(root.path + File.separator) && dir.isDirectory &&
            File(dir, destination.name).canonicalFile.parentFile == dir && !destination.exists())
        val client = FgTeraboxClient.forScope(context, source.scope)
        val pin = NexusViewerOriginalPin()
        fun active() {
            if (stop() || Thread.currentThread().isInterrupted) throw NexusCloudReadback.Stopped()
            client.requireScope(source.scope)
        }
        fun current(): NexusViewerOriginalPin.Bound {
            active()
            val row = client.selectedFileMetadata(source.path)
            active()
            return pin.bind(source.scope, source.path, source.size, requested, row)
        }
        val selection = current()
        val reader = NexusVerifiedImageSource(context, client, selection)
        val scratch = File.createTempFile("verified-", ".part", dir)
        try {
            fun transfer(complete:Boolean,parts:Boolean):Pair<String,Boolean> {
                val sha = MessageDigest.getInstance("SHA-256")
                var remoteEof=false
                scratch.outputStream().use { out ->
                    if (source.size > NexusPhoneBudget.spendable(dir))
                        throw IOException("Free space to read this original")
                    reader.open(whole = complete, byParts = parts,verifiedRemoteEof={remoteEof=true}) { current() }.use { input ->
                        val buffer = ByteArray(256 * 1024)
                        var received=0L
                        while (true) {
                            active()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) throw IOException("TeraBox original stalled")
                            if(n>source.size-received)throw IOException("TeraBox returned more than the selected original")
                            sha.update(buffer, 0, n)
                            out.write(buffer, 0, n);received+=n
                        }
                        if(received!=source.size)throw IOException("The exact TeraBox original was incomplete")
                    }
                    out.fd.sync()
                }
                return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) } to remoteEof
            }
            val result = if(selection.hasChecksum &&
                source.size<=com.openlocal.office.core.FgRounderOriginalPreviews.MAX_ORIGINAL_PREVIEW_BYTES) {
                NexusCloudReadback.recoverBoundedOriginal(stop,{current()},::transfer)
            } else NexusCloudReadback.retryFresh(true,stop,{current()}){complete->transfer(complete,false)}
            active()
            check(scratch.length() == requested.size) { "Original size changed while staging" }
            // The same successful stream supplied the staged SHA and the
            // provider checksum/EOF proof. No second source read or local
            // Registry original. A pinned local read may not create proof.
            if(result.second&&selection.hasChecksum){
                try{
                    val registry=NexusRegistry(context)
                    val revision=selection.qualifiedRevision()
                    val prior=registry.remote(source.scope,revision.objectId)
                    if(prior==null||prior.path!=revision.path||!registry.hasVerifiedCloudLocation(prior)){
                        registry.registerVerifiedRemote(result.first,source.scope,revision.objectId,revision.path,
                            revision.size,selection.md5,FgTeraboxClient.mime(revision.path),revision.path.substringAfterLast('/'))
                    }
                    registry.resolveCloudObjectRating(source.scope,revision.objectId,revision.size,revision.modified,selection.md5,result.first)
                }catch(e:Exception){
                    if(stop()||Thread.currentThread().isInterrupted||e is java.io.InterruptedIOException||e is java.util.concurrent.CancellationException)throw e
                    android.util.Log.w("NexusCloudOriginals","Exact temporary read verified; Registry receipt deferred",e)
                }
            }
            active()
            Os.link(scratch.path, File(dir, destination.name).path)
            return result.first
        } finally {
            scratch.delete()
        }
    }
}
