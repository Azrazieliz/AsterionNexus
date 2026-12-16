package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import java.io.InterruptedIOException
import java.util.Locale

/** Metadata received from the existing connected library, never image bytes. */
data class NexusArtworkCatalogEntry(
    val account: String,
    val path: String,
    val remoteId: Long,
    val uri: String,
    val folderUri: String,
    val parentUri: String,
    val filename: String,
    val mime: String,
    val bytes: Long,
    val modifiedAtMs: Long,
    val checksum: String = "",
    val eligible: Boolean = true,
    val intakeRevision: Long = 0L,
    val removed: Boolean = false,
)

/** Joins Nexus's existing catalogue to the retained Core image identities.
 * Pages and their cursor commit together. No resolver, network, decoder or
 * original-file operation exists in this store. Missing rows are retained. */
class NexusArtworkCatalogStore(private val database: LocalDatabase) {
    private val repository = LocalRepository(database)

    companion object {
        private const val AUTHORITY = "com.asterion.nexus.terabox.documents"
        /** The visual viewer needs an exact remote binding before either
         * preview or open. Legacy unbound cloud rows cannot occupy top-k
         * positions or contribute to a compatible-image count. */
        internal const val VISUAL_BINDING = """
            (i.uri NOT LIKE 'content://$AUTHORITY/%' OR EXISTS (
              SELECT 1 FROM nexus_artwork_catalog_bindings vb WHERE vb.image_id=i.image_id
              AND vb.remote_id>0 AND length(vb.checksum)=32 AND lower(vb.checksum) NOT GLOB '*[^a-f0-9]*'))
        """
        private val accountPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        internal fun createSchema(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_artwork_catalog_accounts (
                account TEXT PRIMARY KEY, authorized INTEGER NOT NULL DEFAULT 0,
                generation INTEGER NOT NULL DEFAULT 0, cursor_path TEXT NOT NULL DEFAULT '',
                complete INTEGER NOT NULL DEFAULT 0, rows_seen INTEGER NOT NULL DEFAULT 0,
                policy TEXT NOT NULL DEFAULT '', updated_at_ms INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_artwork_catalog_bindings (
                image_id INTEGER PRIMARY KEY REFERENCES images(image_id) ON DELETE CASCADE,
                account TEXT NOT NULL, path TEXT NOT NULL, remote_id INTEGER NOT NULL DEFAULT 0,
                checksum TEXT NOT NULL DEFAULT '', seen_generation INTEGER NOT NULL DEFAULT 0,
                authorized INTEGER NOT NULL DEFAULT 1, conflicted INTEGER NOT NULL DEFAULT 0, UNIQUE(account,path))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_artwork_catalog_conflicts (
                account TEXT NOT NULL,path TEXT NOT NULL,remote_id INTEGER NOT NULL,
                reason TEXT NOT NULL,updated_at_ms INTEGER NOT NULL, PRIMARY KEY(account,path))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_artwork_catalog_exclusions (
                image_id INTEGER PRIMARY KEY REFERENCES images(image_id) ON DELETE CASCADE,
                account TEXT NOT NULL,path TEXT NOT NULL,reason TEXT NOT NULL)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_artwork_excluded_source ON nexus_artwork_catalog_exclusions(account,path)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_nexus_artwork_remote ON nexus_artwork_catalog_bindings(account,remote_id) WHERE remote_id>0")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_artwork_seen ON nexus_artwork_catalog_bindings(account,seen_generation)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_artwork_catalog_roots (
                folder_uri TEXT PRIMARY KEY, account TEXT NOT NULL, path TEXT NOT NULL)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_artwork_roots ON nexus_artwork_catalog_roots(account)")
        }

        /** Shared by the real count and keyset selection queries. */
        internal const val ELIGIBLE_SCOPE = """
            NOT EXISTS (SELECT 1 FROM library_folders f WHERE f.folder_uri=i.folder_uri AND f.enabled=0)
            AND NOT EXISTS (SELECT 1 FROM nexus_artwork_catalog_exclusions ne WHERE ne.image_id=i.image_id)
            AND NOT EXISTS (SELECT 1 FROM nexus_artwork_catalog_bindings nb
                LEFT JOIN nexus_artwork_catalog_accounts na ON na.account=nb.account
                WHERE nb.image_id=i.image_id AND (nb.authorized=0 OR nb.conflicted=1 OR COALESCE(na.authorized,0)=0))
            AND NOT EXISTS (SELECT 1 FROM nexus_artwork_catalog_bindings nb
                JOIN nexus_artwork_catalog_roots nr ON nr.account=nb.account
                JOIN library_folders nf ON nf.folder_uri=nr.folder_uri AND nf.enabled=0
                WHERE nb.image_id=i.image_id AND (nr.path='/' OR nb.path=nr.path
                    OR substr(nb.path,1,length(nr.path)+1)=nr.path || '/'))
        """

        private fun documentId(uri: String): String? = runCatching {
            val parsed = Uri.parse(uri)
            if (parsed.authority != AUTHORITY) return@runCatching null
            runCatching { DocumentsContract.getDocumentId(parsed) }
                .getOrElse { DocumentsContract.getTreeDocumentId(parsed) }
        }.getOrNull()

        private fun scopedPath(uri: String): Pair<String, String>? = runCatching {
            val id = documentId(uri) ?: return@runCatching null
            if (!id.startsWith("tb3:")) return@runCatching null
            val account = id.substringAfter("tb3:").substringBefore(':')
            if (!accountPattern.matches(account)) return@runCatching null
            val encoded = id.substringAfter("tb3:$account:").substringBeforeLast('.')
            val path = String(Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
            if (!path.startsWith('/')) return@runCatching null
            account to path
        }.getOrNull()
        internal fun rememberFolderScope(db: SQLiteDatabase, folder: String) {
            val source = scopedPath(folder) ?: return
            db.execSQL("INSERT OR IGNORE INTO nexus_artwork_catalog_roots(folder_uri,account,path) VALUES(?,?,?)",
                arrayOf(folder, source.first, source.second))
        }
        private fun comparePaths(a: String, b: String): Int {
            // SQLite BINARY compares UTF-8 code points; UTF-16 String.compareTo
            // orders supplementary characters differently from some BMP names.
            var x = 0; var y = 0
            while (x < a.length && y < b.length) {
                val left = a.codePointAt(x); val right = b.codePointAt(y)
                if (left != right) return left.compareTo(right)
                x += Character.charCount(left); y += Character.charCount(right)
            }
            return (a.length - x).compareTo(b.length - y)
        }
    }

    private fun disabledFolders(): List<String> = database.readableDatabase.rawQuery(
        "SELECT folder_uri FROM library_folders WHERE enabled=0 ORDER BY folder_uri", null,
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    private fun disabled(account: String, path: String, folder: String, roots: List<String>): Boolean = roots.any { root ->
        if (root == folder) true else scopedPath(root)?.let { (scope, base) ->
            scope == account && (base == "/" || path == base || path.startsWith(base.trimEnd('/') + "/"))
        } == true
    }

    /** Authorization is independent of the file/hash identity; disconnection
     * excludes existing rows without deleting their metadata or decisions. */
    fun connectedAccounts(accounts: List<String>, keepGoing: () -> Boolean = { true }) {
        require(accounts.all(accountPattern::matches))
        val db = database.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            if (!keepGoing()) throw InterruptedIOException("Catalogue preparation interrupted")
            db.execSQL("UPDATE nexus_artwork_catalog_accounts SET authorized=0")
            for (account in accounts.distinct()) {
                db.execSQL("INSERT OR IGNORE INTO nexus_artwork_catalog_accounts(account) VALUES(?)", arrayOf(account))
                db.execSQL("UPDATE nexus_artwork_catalog_accounts SET authorized=1 WHERE account=?", arrayOf(account))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        rememberFolderScopes()
        adoptExistingScopedRows(keepGoing)
    }

    private fun rememberFolderScopes() {
        val db = database.writableDatabase
        val folders = db.rawQuery("SELECT folder_uri FROM library_folders", null).use {
            rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
        for (folder in folders) rememberFolderScope(db, folder)
    }

    /** One bounded keyset traversal reconciles prior tree/direct registrations.
     * Later per-image lookup uses the indexed binding or exact unique URI;
     * registering 300K images must never run 300K whole-table LIKE scans. */
    private fun adoptExistingScopedRows(keepGoing: () -> Boolean) {
        val db = database.writableDatabase
        var after = 0
        while (true) {
            if (!keepGoing() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Catalogue preparation interrupted")
            val rows = db.rawQuery(
                "SELECT i.image_id,i.uri FROM images i LEFT JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id " +
                    "LEFT JOIN nexus_artwork_catalog_exclusions e ON e.image_id=i.image_id " +
                    "WHERE i.image_id>? AND i.uri LIKE ? AND b.image_id IS NULL AND e.image_id IS NULL ORDER BY i.image_id LIMIT 256",
                arrayOf(after.toString(),"content://"+AUTHORITY+"/%"),
            ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getInt(0) to cursor.getString(1)) } }
            if (rows.isEmpty()) break
            db.beginTransactionNonExclusive()
            try {
                for ((id, uri) in rows) {
                    if (!keepGoing() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Catalogue preparation interrupted")
                    val source = scopedPath(uri) ?: continue
                    // Proven tb3 provenance remains valid when disconnected.
                    // Register it with default authorization=0 so an old Core
                    // row cannot bypass the connected-account scope gate.
                    db.execSQL("INSERT OR IGNORE INTO nexus_artwork_catalog_accounts(account) VALUES(?)", arrayOf(source.first))
                    val conflicting = db.rawQuery(
                        "SELECT image_id FROM nexus_artwork_catalog_bindings WHERE account=? AND path=?",
                        arrayOf(source.first, source.second),
                    ).use { it.moveToFirst() && it.getInt(0) != id }
                    if (conflicting) {
                        db.execSQL("UPDATE nexus_artwork_catalog_bindings SET authorized=0,conflicted=1 WHERE account=? AND path=?",
                            arrayOf(source.first, source.second))
                        db.execSQL("INSERT OR REPLACE INTO nexus_artwork_catalog_exclusions(image_id,account,path,reason) VALUES(?,?,?,?)",
                            arrayOf(id, source.first, source.second, "Ambiguous legacy source identity"))
                        db.execSQL("INSERT OR REPLACE INTO nexus_artwork_catalog_conflicts(account,path,remote_id,reason,updated_at_ms) VALUES(?,?,0,?,?)",
                            arrayOf(source.first, source.second, "Multiple existing scoped identities retained", System.currentTimeMillis()))
                        continue
                    }
                    db.execSQL("INSERT OR IGNORE INTO nexus_artwork_catalog_bindings(image_id,account,path) VALUES(?,?,?)",
                        arrayOf(id, source.first, source.second))
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            after = rows.last().first
        }
    }

    /** Legacy path-ordered partial callers restart their cursor. Production
     * delta intake below resumes committed revisions; neither partial mode
     * may reconcile absent bindings. */
    fun beginAccount(account: String, generation: Int, partial: Boolean = false, sourceRevision: Long? = null): String =
        beginAccountPolicy(account,generation,if(partial)"partial\n" else completePrefix(sourceRevision),partial,false)

    /** Partial delta cursors are ordered by the source's committed revision;
     * they cannot be reused by an absence reconciliation. */
    data class DeltaCursor(val revision:Long,val path:String){
        fun encoded()=if(revision<0)"" else "$revision:$path"
        companion object{
            fun parse(value:String):DeltaCursor=if(value.isEmpty())DeltaCursor(-1L,"")
                else DeltaCursor(value.substringBefore(':').toLong(),value.substringAfter(':'))
        }
    }
    fun beginDeltaAccount(account:String,generation:Int):DeltaCursor =
        DeltaCursor.parse(beginAccountPolicy(account,generation,"partial-delta\n",true,true))

    private fun stablePolicy() = "stable-delta\n"+disabledFolders().joinToString("\n")
    // Every legal source path starts with '/'. This sentinel is strictly
    // after every path at the completed revision, including Unicode names.
    private fun watermark(revision:Long)=DeltaCursor(revision,"\uFFFF")
    fun stableDeltaAlreadyComplete(account:String,generation:Int,revision:Long):Boolean =
        database.readableDatabase.rawQuery(
            "SELECT 1 FROM nexus_artwork_catalog_accounts WHERE account=? AND generation=? AND authorized=1 AND complete=1 AND policy=? AND cursor_path=?",
            arrayOf(account,generation.toString(),stablePolicy(),watermark(revision).encoded())
        ).use{it.moveToFirst()}

    /** One revision cursor survives both partial and completed directory
     * checks. Convert a proven legacy completion directly to a watermark;
     * only an unknown legacy cursor or changed explicit scope needs replay. */
    fun beginStableDeltaAccount(account:String,generation:Int):DeltaCursor {
        require(accountPattern.matches(account)&&generation>0)
        val policy=stablePolicy()
        val roots=policy.substringAfter('\n')
        val db=database.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            var saved=""
            db.rawQuery("SELECT generation,cursor_path,complete,policy,authorized FROM nexus_artwork_catalog_accounts WHERE account=?",arrayOf(account)).use{row->
                check(row.moveToFirst()&&row.getInt(4)==1){"Catalogue account is not authorized"}
                if(row.getInt(0)==generation){
                    val old=row.getString(3)
                    if(old==policy||old=="partial-delta\n"+roots)saved=row.getString(1)
                    else if(row.getInt(2)==1&&old.startsWith("complete\nsource_revision=")){
                        val source=old.substringAfter("source_revision=").substringBefore('\n').toLongOrNull()
                        if(source!=null&&source>=0&&old==completePrefix(source)+roots)saved=watermark(source).encoded()
                    }
                }
            }
            db.execSQL("UPDATE nexus_artwork_catalog_accounts SET generation=?,cursor_path=?,complete=0,policy=?,updated_at_ms=? WHERE account=?",
                arrayOf(generation,saved,policy,System.currentTimeMillis(),account))
            db.setTransactionSuccessful()
            return DeltaCursor.parse(saved)
        }finally{db.endTransaction()}
    }

    /** The caller holds the source catalogue revision lease. Absence of a
     * row in this delta is not deletion evidence; only removal events revoke
     * individual bindings. Retain all manual and recognition history. */
    fun finishStableDeltaAccount(account:String,generation:Int,revision:Long){
        require(revision>=0)
        val policy=stablePolicy()
        val db=database.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val cursor=db.rawQuery("SELECT cursor_path FROM nexus_artwork_catalog_accounts WHERE account=? AND authorized=1 AND generation=? AND policy=? AND complete=0",
                arrayOf(account,generation.toString(),policy)).use{row->
                check(row.moveToFirst()){"Catalogue delta or authorization changed"}
                DeltaCursor.parse(row.getString(0))
            }
            check(cursor.revision<=revision){"Catalogue revision regressed during intake"}
            db.execSQL("UPDATE nexus_artwork_catalog_accounts SET cursor_path=?,complete=1,updated_at_ms=? WHERE account=? AND generation=? AND authorized=1",
                arrayOf(watermark(revision).encoded(),System.currentTimeMillis(),account,generation))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    private fun completePrefix(revision:Long?) =
        "complete\n"+(revision?.let{"source_revision=$it\n"}?:"")

    private fun beginAccountPolicy(account:String,generation:Int,prefix:String,partial:Boolean,resumePartial:Boolean):String {
        require(accountPattern.matches(account) && generation > 0)
        val db = database.writableDatabase
        val policy = prefix + disabledFolders().joinToString("\n")
        db.beginTransactionNonExclusive()
        try {
            val cursor = db.rawQuery(
                "SELECT generation,cursor_path,complete,policy,authorized FROM nexus_artwork_catalog_accounts WHERE account=?",
                arrayOf(account),
            ).use { rows ->
                check(rows.moveToFirst() && rows.getInt(4) == 1) { "Catalogue account is not authorized" }
                if ((!partial||resumePartial) && rows.getInt(0) == generation && rows.getInt(2) == 0 && rows.getString(3) == policy)
                    rows.getString(1) else ""
            }
            if (cursor.isEmpty()) {
                // A fresh complete pass must prove every surviving binding again,
                // even if an earlier partial pass used this same generation.
                if (!partial) db.execSQL(
                    "UPDATE nexus_artwork_catalog_bindings SET seen_generation=0 WHERE account=?",
                    arrayOf(account),
                )
                db.execSQL(
                    "UPDATE nexus_artwork_catalog_accounts SET generation=?,cursor_path='',complete=0,rows_seen=0,policy=?,updated_at_ms=? WHERE account=?",
                    arrayOf(generation, policy, System.currentTimeMillis(), account),
                )
            }
            db.setTransactionSuccessful()
            return cursor
        } finally { db.endTransaction() }
    }

    data class PageResult(val registered: Int, val changed: Int, val excluded: Int, val conflicts: Int, val cursor: String)

    fun importPage(account: String, generation: Int, after: String, entries: List<NexusArtworkCatalogEntry>,
        keepGoing: () -> Boolean = { true }): PageResult = importOrderedPage(account,generation,after,entries,false,keepGoing)

    fun importDeltaPage(account:String,generation:Int,after:DeltaCursor,entries:List<NexusArtworkCatalogEntry>,
        keepGoing:()->Boolean={true}):PageResult = importOrderedPage(account,generation,after.encoded(),entries,true,keepGoing)

    private fun importOrderedPage(account:String,generation:Int,after:String,entries:List<NexusArtworkCatalogEntry>,
        delta:Boolean,keepGoing:()->Boolean):PageResult {
        require(entries.size in 1..256 && accountPattern.matches(account) && generation > 0)
        require(entries.all { it.account == account })
        if(delta){
            val cursor=DeltaCursor.parse(after)
            fun afterCursor(entry:NexusArtworkCatalogEntry,revision:Long,path:String)=
                entry.intakeRevision>revision||(entry.intakeRevision==revision&&comparePaths(entry.path,path)>0)
            require(entries.all{it.intakeRevision>=0}&&afterCursor(entries.first(),cursor.revision,cursor.path))
            require(entries.zipWithNext().all{(a,b)->afterCursor(b,a.intakeRevision,a.path)})
        }else{
            require(entries.zipWithNext().all { (a,b) -> comparePaths(a.path,b.path)<0 })
            require(comparePaths(entries.first().path,after)>0)
        }
        val roots = disabledFolders()
        val timestamp = System.currentTimeMillis()
        val db = database.writableDatabase
        var registered = 0
        var changed = 0
        var excluded = 0
        var conflicts = 0
        db.beginTransactionNonExclusive()
        try {
            val intakePolicy = db.rawQuery(
                "SELECT policy FROM nexus_artwork_catalog_accounts WHERE account=? AND authorized=1 AND generation=? AND cursor_path=? AND complete=0",
                arrayOf(account, generation.toString(), after),
            ).use { if (it.moveToFirst()) it.getString(0) else null }
            check(intakePolicy != null) { "Catalogue cursor or authorization changed" }
            val stable=intakePolicy.startsWith("stable-delta\n")
            check(delta==(stable||intakePolicy.startsWith("partial-delta\n"))){"Catalogue cursor kind changed"}
            val tail=intakePolicy.substringAfter('\n')
            val policyRoots=if(intakePolicy.startsWith("complete\nsource_revision="))tail.substringAfter('\n') else tail
            check(policyRoots==roots.joinToString("\n")){"Artwork scope policy changed during intake"}
            val seenGeneration = if (stable||intakePolicy.startsWith("complete\n")) generation else -generation
            for (entry in entries) {
                if (!keepGoing() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Catalogue preparation interrupted")
                require(entry.bytes > 0 && entry.filename.isNotBlank() && entry.mime.startsWith("image/"))
                require(entry.remoteId >= 0 && entry.modifiedAtMs >= 0 && entry.path.startsWith('/') &&
                    entry.path.split('/').drop(1).all { it.isNotBlank() && it != "." && it != ".." && '\\' !in it && it.none(Char::isISOControl) })
                require(entry.filename == entry.path.substringAfterLast('/'))
                require(scopedPath(entry.uri) == (account to entry.path))
                require(documentId(entry.uri)?.substringAfterLast('.')?.toLongOrNull() == entry.bytes)
                require(scopedPath(entry.folderUri)?.first == account && scopedPath(entry.parentUri)?.first == account)
                if(entry.removed){
                    check(stable){"Confirmed removals require stable revision intake"}
                    // Both identity and last location must match. A path
                    // reused by another file or a moved original is not revoked.
                    db.execSQL("UPDATE nexus_artwork_catalog_bindings SET authorized=0 WHERE account=? AND path=? AND remote_id=?",
                        arrayOf(account,entry.path,entry.remoteId))
                    excluded++
                    continue
                }
                val denied = !entry.eligible || disabled(account, entry.path, entry.folderUri, roots)
                val bindings = db.rawQuery(
                    "SELECT image_id,path,remote_id,checksum FROM nexus_artwork_catalog_bindings WHERE account=? AND (path=? OR (remote_id>0 AND remote_id=?)) LIMIT 2",
                    arrayOf(account, entry.path, entry.remoteId.toString()),
                ).use { rows -> buildList {
                    while (rows.moveToNext()) add(Binding(rows.getInt(0), rows.getString(1), rows.getLong(2), rows.getString(3)))
                } }
                val binding = bindings.firstOrNull()
                val ambiguousLegacy = db.rawQuery("SELECT 1 FROM nexus_artwork_catalog_exclusions WHERE account=? AND path=? LIMIT 1",
                    arrayOf(account, entry.path)).use { it.moveToFirst() }
                if (ambiguousLegacy || bindings.size > 1 || (binding != null && binding.remoteId > 0 && entry.remoteId > 0 && binding.remoteId != entry.remoteId)) {
                    conflicts++
                    excluded++
                    for (conflict in bindings) db.execSQL(
                        "UPDATE nexus_artwork_catalog_bindings SET authorized=0,conflicted=1,seen_generation=? WHERE image_id=?",
                        arrayOf(seenGeneration, conflict.id),
                    )
                    db.execSQL("INSERT OR REPLACE INTO nexus_artwork_catalog_conflicts(account,path,remote_id,reason,updated_at_ms) VALUES(?,?,?,?,?)",
                        arrayOf(account, entry.path, entry.remoteId, "Provider identity changed; previous recognition retained", timestamp))
                    // This individual original cannot inherit prior recognition.
                    // Its durable conflict does not block unrelated valid rows.
                    continue
                }
                val matchedId = binding?.id ?: existingDocument(entry.uri)
                val old = matchedId?.let { repository.getImageRecordsByIds(listOf(it)).firstOrNull() }
                if (denied || old?.active == 0) {
                    excluded++
                    if (binding != null) db.execSQL(
                        "UPDATE nexus_artwork_catalog_bindings SET authorized=0,seen_generation=? WHERE image_id=?",
                        arrayOf(seenGeneration, binding.id),
                    )
                    continue
                }
                val sourceChanged = old != null && (old.sizeBytes != entry.bytes ||
                    (entry.modifiedAtMs > 0 && (old.modifiedAtMs ?: old.lastModifiedMs ?: 0) != entry.modifiedAtMs) ||
                    (binding?.checksum?.isNotEmpty() == true && !binding.checksum.equals(entry.checksum,ignoreCase=true)))
                if (old != null && old.uri != entry.uri) {
                    check(repository.updateImagePathAndClearThumbnails(old.imageId, entry.uri, entry.filename,
                        entry.folderUri, entry.parentUri, entry.path.substringBeforeLast('/'), entry.path,
                        old.modifiedAtMs, old.uri)) { "Catalogue source identity conflicts with an existing record" }
                }
                repository.registerFolder(entry.folderUri)
                rememberFolderScope(db, entry.folderUri)
                val node = StorageNode(entry.uri, entry.filename, false, entry.bytes,
                    entry.modifiedAtMs.takeIf { it > 0 }, entry.parentUri)
                val metadata = ScanMetadata(null, null, old?.createdAtMs, node.lastModifiedMs, entry.bytes,
                    entry.filename.substringAfterLast('.', "").lowercase(Locale.ROOT), entry.mime,
                    null, null, null, entry.path.substringBeforeLast('/'), entry.path, timestamp)
                val result = repository.upsertImage(node, entry.folderUri, timestamp, timestamp * 1_000_000L + registered,
                    metadata, metadataText = old?.metadataText.orEmpty().ifBlank { entry.filename + " " + entry.path },
                    detectRename = false)
                check(result.imageId > 0 && (matchedId == null || result.imageId == matchedId))
                if (old == null) registered++
                if (sourceChanged) {
                    changed++
                    // A checksum replacement can keep the same ID, extent
                    // and provider clock. Fence the old fingerprint in this
                    // transaction; never erase owner edits or assign the old
                    // digest to that replacement. A full new observation
                    // writes a checked clock (zero for a checked unknown).
                    db.execSQL("UPDATE fusion_image_fingerprints SET source_modified_ms=-1 WHERE image_id=?",
                        arrayOf(result.imageId))
                    db.execSQL("""UPDATE images SET width=NULL,height=NULL,aspect_ratio=NULL,
                        resolution_text=NULL,orientation=NULL WHERE image_id=?""",arrayOf(result.imageId))
                    db.delete("thumbnail_cache", "image_uri IN (?,?)", arrayOf(old!!.uri, entry.uri))
                    db.delete("thumbnail_generation_state", "image_uri IN (?,?)", arrayOf(old.uri, entry.uri))
                    // A changed source never inherits the previous completed
                    // inference receipt; manual corrections remain untouched.
                    FusionResolutionStore(database).markAutomationState(result.imageId, "pending", false, false, false)
                }
                val values = ContentValues().apply {
                    put("image_id", result.imageId); put("account", account); put("path", entry.path)
                    put("remote_id", entry.remoteId.takeIf { it > 0 } ?: binding?.remoteId ?: 0L)
                    put("checksum", entry.checksum); put("seen_generation", seenGeneration); put("authorized", 1); put("conflicted", 0)
                }
                check(db.insertWithOnConflict("nexus_artwork_catalog_bindings", null, values, SQLiteDatabase.CONFLICT_REPLACE) > 0) {
                    "Catalogue binding could not be saved"
                }
                db.delete("nexus_artwork_catalog_conflicts", "account=? AND path=?", arrayOf(account, entry.path))
            }
            if (!keepGoing() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Catalogue preparation interrupted")
            val cursor = entries.last().let{if(delta)DeltaCursor(it.intakeRevision,it.path).encoded() else it.path}
            db.execSQL("UPDATE nexus_artwork_catalog_accounts SET cursor_path=?,rows_seen=rows_seen+?,updated_at_ms=? WHERE account=? AND generation=?",
                arrayOf(cursor, entries.size, timestamp, account, generation))
            db.setTransactionSuccessful()
            return PageResult(registered, changed, excluded, conflicts, cursor)
        } finally { db.endTransaction() }
    }

    private data class Binding(val id: Int, val path: String, val remoteId: Long, val checksum: String)

    /** Prior tree/length variants were reconciled once into the binding table.
     * Never merge a hash or an unscoped filename across accounts. */
    private fun existingDocument(uri: String): Int? {
        return database.readableDatabase.rawQuery(
            "SELECT image_id FROM images WHERE uri=?", arrayOf(uri),
        ).use { rows -> if (rows.moveToFirst()) rows.getInt(0) else null }
    }

    /** Only an unchanged, fully consumed source revision and unchanged
     * exclusion policy can skip the full reconciliation pass. Re-enabled or
     * newly adopted records force reconsideration rather than being hidden. */
    fun accountAlreadyComplete(account:String,generation:Int,sourceRevision:Long):Boolean{
        val policy=completePrefix(sourceRevision)+disabledFolders().joinToString("\n")
        return database.readableDatabase.rawQuery(
            """SELECT 1 FROM nexus_artwork_catalog_accounts a
                WHERE a.account=? AND a.generation=? AND a.authorized=1 AND a.complete=1 AND a.policy=?
                AND NOT EXISTS(SELECT 1 FROM nexus_artwork_catalog_bindings b JOIN images i ON i.image_id=b.image_id
                    WHERE b.account=a.account AND ((b.authorized=1 AND b.seen_generation<>a.generation)
                    OR (b.authorized=0 AND b.conflicted=0 AND b.seen_generation=a.generation AND i.active=1
                        AND NOT EXISTS(SELECT 1 FROM library_folders f WHERE f.folder_uri=i.folder_uri AND f.enabled=0)
                        AND NOT EXISTS(SELECT 1 FROM nexus_artwork_catalog_roots r JOIN library_folders f ON f.folder_uri=r.folder_uri
                            WHERE r.account=a.account AND f.enabled=0 AND (r.path='/' OR b.path=r.path
                                OR substr(b.path,1,length(r.path)+1)=r.path||'/'))))) LIMIT 1""".trimIndent(),
            arrayOf(account,generation.toString(),policy)).use{it.moveToFirst()}
    }

    fun finishAccount(account: String, generation: Int, sourceRevision:Long?=null) {
        val db = database.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val policy=completePrefix(sourceRevision)+disabledFolders().joinToString("\n")
            val current=db.rawQuery("SELECT policy FROM nexus_artwork_catalog_accounts WHERE account=? AND authorized=1 AND generation=? AND complete=0",
                arrayOf(account,generation.toString())).use{rows->rows.moveToFirst()&&rows.getString(0)==policy}
            check(current) { "Incomplete or superseded catalogue cannot reconcile missing artwork" }
            db.execSQL("UPDATE nexus_artwork_catalog_bindings SET authorized=0 WHERE account=? AND seen_generation<>?", arrayOf(account, generation))
            db.execSQL("UPDATE nexus_artwork_catalog_accounts SET complete=1,updated_at_ms=? WHERE account=? AND generation=? AND authorized=1",
                arrayOf(System.currentTimeMillis(), account, generation))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Selected-only files may have no catalogue row yet. For an existing
     * binding the live provider object must still be the one Fusion indexed. */
    fun matchesOriginal(imageId:Int, account:String, path:String, objectId:Long, checksum:String):Boolean =
        database.readableDatabase.rawQuery("SELECT account,path,remote_id,checksum,authorized,conflicted " +
                "FROM nexus_artwork_catalog_bindings WHERE image_id=?", arrayOf(imageId.toString())).use { row ->
            !row.moveToFirst() || (row.getString(0)==account && row.getString(1)==path &&
                (row.getLong(2)==0L || row.getLong(2)==objectId) &&
                (row.getString(3).isNullOrEmpty() || row.getString(3).equals(checksum,ignoreCase=true)) &&
                row.getInt(4)==1 && row.getInt(5)==0)
        }

    /** One already admitted Core identity. Neither a successful provider
     * response nor equal bytes authorize adopting a different object. */
    data class Relocation(val imageId:Int,val account:String,val objectId:Long,
        val bytes:Long,val checksum:String,val sha:String,val oldUri:String,
        val newUri:String,val folderUri:String,val parentUri:String)

    fun permitsRelocation(move:Relocation):Boolean=
        permitted(database.readableDatabase,move,false)

    private fun permitted(db:SQLiteDatabase,m:Relocation,reconcile:Boolean):Boolean{
        if(m.imageId<=0||m.objectId<=0||m.bytes<=0||!m.sha.matches(Regex("[0-9a-f]{64}"))||
            !m.checksum.matches(Regex("[0-9a-f]{32}")))return false
        val old=scopedPath(m.oldUri)?:return false
        val target=scopedPath(m.newUri)?:return false
        val folder=scopedPath(m.folderUri)?:return false
        val parent=target.second.substringBeforeLast('/').ifEmpty{"/"}
        if(old==target||listOf(old,target,folder).any{it.first!=m.account}||
            scopedPath(m.parentUri)!=(m.account to parent)||
            (folder.second!="/"&&!target.second.startsWith(folder.second+"/")))return false
        // Replay accepts either end of this exact receipt, including a
        // legacy move that updated the image URI but not the binding path.
        // Admission accepts only the checked source before dispatch.
        return db.rawQuery(
            """SELECT 1 FROM images i
                JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
                JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
                WHERE i.image_id=? AND i.active=1 AND i.size_bytes=? AND i.uri IN (?,?)
                AND b.account=? AND b.remote_id=? AND lower(b.checksum)=? AND b.path IN (?,?)
                AND f.sha256=? AND ${FusionArtworkOrder.currentFingerprint} AND $ELIGIBLE_SCOPE
                AND NOT EXISTS(SELECT 1 FROM nexus_artwork_catalog_conflicts x
                    WHERE x.account=b.account AND x.path IN (?,?))
                AND NOT EXISTS(SELECT 1 FROM nexus_artwork_catalog_exclusions x
                    WHERE x.account=b.account AND x.path=?)
                AND NOT EXISTS(SELECT 1 FROM nexus_artwork_catalog_bindings other
                    WHERE other.account=b.account AND other.path=? AND other.image_id<>i.image_id)
                AND NOT EXISTS(SELECT 1 FROM images other
                    WHERE other.uri=? AND other.image_id<>i.image_id)
                AND NOT EXISTS(SELECT 1 FROM library_folders l
                    WHERE l.enabled=0 AND l.folder_uri IN (?,?))
                AND NOT EXISTS(SELECT 1 FROM nexus_artwork_catalog_roots r
                    JOIN library_folders l ON l.folder_uri=r.folder_uri AND l.enabled=0
                    WHERE r.account=b.account AND (r.path='/' OR ?=r.path
                        OR substr(?,1,length(r.path)+1)=r.path || '/'))""".trimIndent(),
            arrayOf(m.imageId.toString(),m.bytes.toString(),m.oldUri,if(reconcile)m.newUri else m.oldUri,
                m.account,m.objectId.toString(),m.checksum,old.second,if(reconcile)target.second else old.second,
                m.sha,old.second,target.second,target.second,target.second,m.newUri,
                m.folderUri,m.parentUri,target.second,target.second)
        ).use{it.moveToFirst()}
    }

    /** Reconcile only an observed, read-back move or rollback. Keep the
     * object, fingerprint, grant, owner corrections and row ids intact.
     * Never create an account, folder permission or binding here. */
    fun reconcileRelocation(move:Relocation,relativePath:String,modifiedAtMs:Long):Boolean{
        if(modifiedAtMs<=0)return false
        val to=scopedPath(move.newUri)?.second?:return false
        val db=database.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(!permitted(db,move,true))return false
            val record=repository.getImageRecordsByIds(listOf(move.imageId)).singleOrNull()?:return false
            val folder=to.substringBeforeLast('/').substringAfterLast('/')
            val alreadyRecorded=record.uri==move.newUri&&record.folderUri==move.folderUri&&
                record.parentUri==move.parentUri&&record.modifiedAtMs==modifiedAtMs&&
                record.filename==to.substringAfterLast('/')&&record.relativePath==relativePath
            if(!alreadyRecorded&&!repository.updateImagePathAndClearThumbnails(move.imageId,move.newUri,
                    to.substringAfterLast('/'),move.folderUri,move.parentUri,folder,relativePath,
                    modifiedAtMs,record.uri))return false
            if(db.update("nexus_artwork_catalog_bindings",ContentValues().apply{put("path",to)},
                    "image_id=? AND account=? AND remote_id=? AND authorized=1 AND conflicted=0",
                    arrayOf(move.imageId.toString(),move.account,move.objectId.toString()))!=1)return false
            if(db.update("fusion_image_fingerprints",ContentValues().apply{put("source_modified_ms",modifiedAtMs)},
                    "image_id=? AND sha256=? AND source_size_bytes=?",
                    arrayOf(move.imageId.toString(),move.sha,move.bytes.toString()))!=1)return false
            rememberFolderScope(db,move.folderUri)
            if(!permitted(db,move,true))return false
            db.setTransactionSuccessful()
            return true
        }finally{db.endTransaction()}
    }

    data class StoredSelection(val imageId:Int,val uri:String,val manual:Int)

    /** Gallery revisions and intake's stable document ID can refer to the
     * same object. Only the live, fully identified and authorized binding
     * resolves that alias. Never use a filename, a path or a SHA alone. */
    fun storedSelection(selectedUri:String,catalogueUri:String,account:String,path:String,
                        objectId:Long,bytes:Long,checksum:String):StoredSelection? {
        if(objectId<=0L||bytes<=0L||!checksum.matches(Regex("[0-9a-f]{32}")))return null
        if(scopedPath(selectedUri)!=(account to path)||scopedPath(catalogueUri)!=(account to path))return null
        return database.readableDatabase.rawQuery(
            """SELECT i.image_id,i.uri,p.rating,p.metadata_json,
                    EXISTS(SELECT 1 FROM images other WHERE other.image_id<>i.image_id
                        AND other.uri IN (?,?))
                FROM nexus_artwork_catalog_bindings b
                JOIN images i ON i.image_id=b.image_id
                JOIN nexus_artwork_catalog_accounts a ON a.account=b.account
                LEFT JOIN fusion_image_profiles p ON p.image_id=i.image_id
                WHERE b.account=? AND b.path=? AND b.remote_id=? AND lower(b.checksum)=?
                AND b.authorized=1 AND b.conflicted=0 AND a.authorized=1
                AND i.size_bytes=? AND i.active=1 AND i.uri IN (?,?)
                AND $ELIGIBLE_SCOPE
                LIMIT 1""".trimIndent(),
            arrayOf(selectedUri,catalogueUri,account,path,objectId.toString(),checksum,
                bytes.toString(),selectedUri,catalogueUri)
        ).use { row ->
            if(!row.moveToFirst())return@use null
            check(row.getInt(4)==0){"Multiple Core identities require review"}
            val explicit=if(row.isNull(3))false else org.json.JSONObject(row.getString(3).ifBlank{"{}"})
                .optBoolean("precision_overall_set",false)
            val score=if(explicit&&!row.isNull(2))row.getInt(2).also{check(it in 0..100)} else -1
            StoredSelection(row.getInt(0),row.getString(1),score)
        }
    }

    /** A local preference can be attached without reading the whole original
     * only when a live provider receipt exactly matches this authorized
     * canonical binding. Empty/legacy identity fields are never proof. */
    fun matchesVerifiedBoundOriginal(imageId:Int, uri:String, account:String, path:String,
        objectId:Long, bytes:Long, checksum:String):Boolean {
        if(imageId<=0||objectId<=0||bytes<=0||!checksum.matches(Regex("[0-9a-f]{32}")))return false
        if(scopedPath(uri)!=(account to path))return false
        return database.readableDatabase.rawQuery(
            """SELECT 1 FROM nexus_artwork_catalog_bindings b
                JOIN images i ON i.image_id=b.image_id
                JOIN nexus_artwork_catalog_accounts a ON a.account=b.account
                WHERE b.image_id=? AND i.uri=? AND i.active=1 AND i.size_bytes=?
                AND b.account=? AND b.path=? AND b.remote_id=?
                AND lower(b.checksum)=? AND b.authorized=1 AND b.conflicted=0
                AND a.authorized=1
                AND $ELIGIBLE_SCOPE
                LIMIT 1""".trimIndent(),
            arrayOf(imageId.toString(),uri,bytes.toString(),account,path,objectId.toString(),checksum)
        ).use { it.moveToFirst() }
    }

    fun hasSourceConflict(imageId: Int): Boolean = database.readableDatabase.rawQuery(
        "SELECT EXISTS(SELECT 1 FROM nexus_artwork_catalog_bindings WHERE image_id=? AND conflicted=1) " +
            "OR EXISTS(SELECT 1 FROM nexus_artwork_catalog_exclusions WHERE image_id=?)",
        arrayOf(imageId.toString(), imageId.toString()),
    ).use { it.moveToFirst() && it.getInt(0) == 1 }

    /** Aggregate evidence only. Call after intake, never from a UI heartbeat. */
    fun statistics(): Map<String, Any> {
        val db = database.readableDatabase
        fun count(sql: String): Long = db.rawQuery(sql, null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        return mapOf(
            "core_total_images" to count("SELECT COUNT(*) FROM images"),
            "core_active_images" to count("SELECT COUNT(*) FROM images WHERE active=1"),
            "catalogue_bindings" to count("SELECT COUNT(*) FROM nexus_artwork_catalog_bindings"),
            "catalogue_conflicts" to count("SELECT COUNT(*) FROM nexus_artwork_catalog_conflicts"),
            "connected_accounts" to count("SELECT COUNT(*) FROM nexus_artwork_catalog_accounts WHERE authorized=1"),
            "complete_accounts" to count("SELECT COUNT(*) FROM nexus_artwork_catalog_accounts WHERE authorized=1 AND complete=1"),
            "core_eligible_pending" to FusionResolutionStore(database).countAutomationImages(false),
            "core_eligible_all" to FusionResolutionStore(database).countAutomationImages(true),
        )
    }
}
