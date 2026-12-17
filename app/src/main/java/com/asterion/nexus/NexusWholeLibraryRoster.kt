package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.Signature
import java.util.UUID

/** Durable private journal. The SQLite book is an exact metadata roster and
 * Merkle index, not another original store, provider, trainer or queue. */
internal object NexusWholeLibraryRoster {
    private const val DATABASE = "nexus-whole-library-roster-v1.sqlite"
    private const val SCAN = 256
    private const val BUILDING = 0
    private const val READY = 1
    private const val APPROVED = 2
    private const val WITHDRAWN = 3
    private const val DRAFT_TTL = 24L * 60L * 60L * 1000L
    private const val METADATA_RESERVE = 256L * 1024
    private val w = NexusWholeLibraryWire
    private val sha = Regex("[0-9a-f]{64}")
    private val stamp = Regex("[0-9a-f]{32}:[0-9]{1,19}")
    private val record = "scope,owner_proof,local_proof,state"

    data class Proof(val scope: NexusWholeLibraryWire.Authority, val ownerProof: ByteArray)

    enum class Exclusion {
        PROTECTED_COMPARISON, LOCAL_ORIGINAL_CHANGED_OR_UNAVAILABLE, UNSUPPORTED_IMAGE
    }

    private fun database(c: Context, write: Boolean): SQLiteDatabase? {
        val file = File(c.noBackupFilesDir.canonicalFile, DATABASE)
        require(file.canonicalFile == file &&
            (!file.exists() || Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)))
        if (!write && !file.exists()) return null
        val mode = if (write) SQLiteDatabase.CREATE_IF_NECESSARY else SQLiteDatabase.OPEN_READONLY
        val db = SQLiteDatabase.openDatabase(file.path, null, mode or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
        try {
            if (write) {
                db.setForeignKeyConstraintsEnabled(true)
                if (db.version == 0) {
                    db.beginTransaction()
                    try {
                        if (db.version == 0) install(db)
                        db.setTransactionSuccessful()
                    } finally { db.endTransaction() }
                }
            }
            if (!write && db.version == 0) {
                db.close()
                return null
            }
            check(db.version == 1) { "Unsupported Library roster storage version." }
            return db
        } catch (failure: Throwable) {
            db.close()
            throw failure
        }
    }

    private fun install(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE rosters (
            id TEXT PRIMARY KEY NOT NULL, profile TEXT NOT NULL, state INTEGER NOT NULL CHECK(state BETWEEN 0 AND 3),
            begun INTEGER NOT NULL, manifest BLOB CHECK(length(manifest) BETWEEN 1 AND 2048),
            address TEXT UNIQUE CHECK(length(address)=64), scope BLOB CHECK(length(scope) BETWEEN 1 AND 4096),
            owner_proof BLOB CHECK(length(owner_proof) BETWEEN 8 AND 128),
            local_proof BLOB CHECK(length(local_proof) BETWEEN 8 AND 128),
            expires INTEGER)""")
        db.execSQL("CREATE INDEX roster_state_profile ON rosters(state,profile,expires,begun DESC)")
        db.execSQL("""CREATE TABLE sources (
            roster TEXT NOT NULL REFERENCES rosters(id) ON DELETE CASCADE,
            ordinal INTEGER NOT NULL CHECK(ordinal>0), location INTEGER NOT NULL CHECK(location>0),
            sha TEXT NOT NULL CHECK(length(sha)=64), bytes INTEGER NOT NULL CHECK(bytes>0), mime TEXT NOT NULL,
            pin TEXT NOT NULL, title TEXT NOT NULL,
            PRIMARY KEY(roster,ordinal), UNIQUE(roster,sha), UNIQUE(roster,location)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE tree (
            roster TEXT NOT NULL REFERENCES rosters(id) ON DELETE CASCADE,
            level INTEGER NOT NULL CHECK(level BETWEEN 0 AND 63), position INTEGER NOT NULL CHECK(position>=0),
            hash TEXT NOT NULL CHECK(length(hash)=64),
            PRIMARY KEY(roster,level,position)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE decisions (
            roster TEXT NOT NULL, ordinal INTEGER NOT NULL,
            disposition TEXT NOT NULL, sha TEXT NOT NULL CHECK(length(sha)=64),
            PRIMARY KEY(roster,ordinal),
            FOREIGN KEY(roster,ordinal) REFERENCES sources(roster,ordinal) ON DELETE RESTRICT) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX indexed_teaching ON decisions(sha) WHERE disposition='EXPOSED'")
        db.version = 1
    }

    private fun <T> SQLiteDatabase.transaction(body: () -> T): T {
        beginTransaction()
        try {
            return body().also { setTransactionSuccessful() }
        } finally { endTransaction() }
    }

    private fun enough(c: Context, signal: CancellationSignal) {
        signal.throwIfCanceled()
        if (NexusPhoneBudget.spendable(c.noBackupFilesDir) < METADATA_RESERVE)
            throw NexusLibraryLearningApproval.Unavailable("Free some phone space to record this Library roster.")
    }

    private fun authorityPin(address:String) = address.also { require(sha.matches(it) && it.any { digit -> digit != '0' }) }
    private fun rosterId(id:String) = id.also { require(UUID.fromString(it).toString() == it) }

    /** Active or previously approved rows are never removed. Expired staging
     * is incomplete metadata only; retire it in bounded slices. */
    private fun cleanStaging(db: SQLiteDatabase, now: Long) {
        val cutoff = (now - DRAFT_TTL).coerceAtLeast(0L).toString()
        val expired = db.rawQuery("SELECT id FROM rosters WHERE state IN (0,1) AND begun<? ORDER BY begun LIMIT 1",
            arrayOf(cutoff)).use { rows -> if (rows.moveToFirst()) rows.getString(0) else null } ?: return
        db.execSQL("DELETE FROM sources WHERE roster=? AND ordinal IN (SELECT ordinal FROM sources WHERE roster=? LIMIT 1024)",
            arrayOf(expired,expired))
        db.execSQL("DELETE FROM tree WHERE roster=? AND (level,position) IN (SELECT level,position FROM tree WHERE roster=? LIMIT 1024)",
            arrayOf(expired,expired))
        db.execSQL("DELETE FROM rosters WHERE id=? AND NOT EXISTS(SELECT 1 FROM sources s WHERE s.roster=rosters.id) " +
            "AND NOT EXISTS(SELECT 1 FROM tree t WHERE t.roster=rosters.id)", arrayOf(expired))
    }

    private data class Candidate(val item: NexusRegistry.Item, val omission: NexusWholeLibraryWire.Omission?)

    private fun candidate(rows: Cursor): Candidate {
        val name = rows.getString(2)
        val state = rows.getInt(7)
        val reason = when (state) {
            0 -> null
            1 -> NexusWholeLibraryWire.Omission.CLOUD_ONLY
            2 -> NexusWholeLibraryWire.Omission.GENERATED_OR_UNPUBLISHED
            3 -> NexusWholeLibraryWire.Omission.UNSUPPORTED_TYPE_OR_EXTENT
            4 -> NexusWholeLibraryWire.Omission.LOCAL_BYTES_MISSING
            else -> error("Invalid Library eligibility result")
        }
        return Candidate(NexusRegistry.Item(rows.getLong(0), rows.getString(1), name, rows.getString(3),
            rows.getString(4), rows.getString(5), rows.getLong(6)), reason)
    }

    /** No document or network opens. The frontier fences enumeration only;
     * later unrelated imports do not invalidate this immutable roster. */
    fun capture(c: Context, profile: String, maximum: Long, signal: CancellationSignal,
                progress: (Long) -> Unit): NexusWholeLibraryWire.Manifest {
        val mode = NexusLibraryLearningApproval.Profile.parse(profile)
        if (!NexusLibraryLearningApproval.supports(profile))
            throw NexusLibraryLearningApproval.Unavailable("This tool has no approved Library learning intake.")
        NexusCreatorSpans.range(maximum)
        enough(c, signal)
        val id = UUID.randomUUID().toString()
        val begun = System.currentTimeMillis()
        val registry = NexusRegistry(c.applicationContext)
        return checkNotNull(database(c, write = true)).use { db ->
            db.transaction {
                cleanStaging(db,begun)
                db.insertOrThrow("rosters",null,ContentValues().apply {
                    put("id",id);put("profile",profile);put("state",BUILDING);put("begun",begun)
                })
            }
            var ordinal = 0L
            var eligibleBytes = 0L
            var considered = 0L
            val omitted = LongArray(NexusWholeLibraryWire.Omission.entries.size)
            val page = ArrayList<NexusWholeLibraryWire.Source>(w.PAGE_SIZE)
            val pinned = registry.corpusReadDatabase().use { source ->
                val prior = frontier(source)
                val highest = source.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null,signal).use { rows ->
                    require(rows.moveToFirst()); rows.getLong(0)
                }
                checkSnapshot(prior, source)
                val types = mode.mime.sorted()
                val binds = types.joinToString(",") { "?" }
                val sql = """
                    SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length,
                    CASE
                      WHEN l.source_kind='cloud-verified' THEN 1
                      WHEN l.source_kind LIKE 'nexus-%'
                        OR EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256)
                        OR EXISTS(SELECT 1 FROM content_relations r WHERE r.output_sha=o.sha256) THEN 2
                      WHEN o.mime NOT IN ($binds) OR o.byte_length NOT BETWEEN CAST(? AS INTEGER) AND CAST(? AS INTEGER) THEN 3
                      WHEN EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256) THEN 4
                      ELSE 0 END
                    FROM locations l JOIN originals o ON o.sha256=l.sha256
                    WHERE l.id>CAST(? AS INTEGER) AND l.id<=CAST(? AS INTEGER)
                    ORDER BY l.id LIMIT ?
                """.trimIndent()
                var after = 0L
                while (after < highest) {
                    enough(c,signal)
                    checkSnapshot(prior,source)
                    val args = (types + listOf(mode.minimumSourceBytes.toString(),mode.maximumSourceBytes.toString(),
                        after.toString(),highest.toString(),SCAN.toString())).toTypedArray()
                    val batch = source.rawQuery(sql,args,signal).use { rows ->
                        buildList { while (rows.moveToNext()) { signal.throwIfCanceled(); add(candidate(rows)) } }
                    }
                    checkSnapshot(prior,source)
                    if (batch.isEmpty()) break
                    db.transaction {
                        for (row in batch) {
                            signal.throwIfCanceled()
                            considered = Math.addExact(considered,1)
                            val item = row.item
                            val reason = row.omission ?: when {
                                seen(db,id,item.sha256,signal) -> NexusWholeLibraryWire.Omission.DUPLICATE_BYTES
                                !locallyPresent(registry,item) -> NexusWholeLibraryWire.Omission.LOCAL_BYTES_MISSING
                                else -> null
                            }
                            if (reason != null) {
                                omitted[reason.ordinal] = Math.addExact(omitted[reason.ordinal],1)
                                continue
                            }
                            ordinal = Math.addExact(ordinal,1)
                            eligibleBytes = Math.addExact(eligibleBytes,item.length)
                            val name = item.displayName.map { if(it.isISOControl()) ' ' else it }.joinToString("").trim()
                                .ifEmpty { "Library original" }
                            val pinnedRow = NexusWholeLibraryWire.Source(ordinal,
                                NexusLibraryLearningApproval.Pin.capture(item),name)
                            addSource(db,id,pinnedRow)
                            page.add(pinnedRow)
                            if (page.size == w.PAGE_SIZE) {
                                addLeaf(db,id,page)
                                page.clear()
                            }
                        }
                    }
                    after = batch.last().item.locationId
                    progress(considered)
                }
                checkSnapshot(prior,source)
                prior to highest
            }
            if (ordinal == 0L)
                throw NexusLibraryLearningApproval.Unavailable("No eligible local ${mode.format} originals are saved in Library.")
            if (page.isNotEmpty()) db.transaction { addLeaf(db,id,page) }
            val root = finishTree(c,db,id,w.pages(ordinal),signal)
            val totals = NexusWholeLibraryWire.Omissions(omitted[0],omitted[1],omitted[2],omitted[3],omitted[4])
            val captured = System.currentTimeMillis()
            require(Math.addExact(ordinal,totals.total) == considered)
            val manifest = NexusWholeLibraryWire.Manifest(id,profile,pinned.first,pinned.second,captured,
                ordinal,eligibleBytes,totals,maximum,root)
            signal.throwIfCanceled()
            db.transaction {
                check(db.update("rosters",ContentValues().apply {
                    put("manifest",manifest.bytes());put("state",READY);put("begun",captured)
                },"id=? AND state=0",arrayOf(id)) == 1)
            }
            manifest
        }
    }

    private fun frontier(source:SQLiteDatabase):String {
        val proof=NexusCorpusProofRevision.stamp(source)
        if(!stamp.matches(proof))
            throw NexusLibraryLearningApproval.Unavailable("No local Library catalogue is ready to review.")
        val relations=NexusRelationRevision.stamp(source)
        if(!relations.startsWith("epoch-v1:"))
            throw NexusLibraryLearningApproval.Unavailable("Open Library once to finish updating the current catalogue.")
        return w.digest((proof+"\n"+relations).toByteArray(Charsets.UTF_8))
    }
    private fun checkSnapshot(prior: String, source: SQLiteDatabase) {
        if (frontier(source) != prior)
            throw NexusLibraryLearningApproval.Unavailable("Library changed while capturing this roster. Refresh once to review the current scope.")
    }

    private fun locallyPresent(registry: NexusRegistry, item: NexusRegistry.Item): Boolean =
        try { registry.original(item); true } catch (_: IOException) { false }

    private fun seen(db:SQLiteDatabase,id:String,digest:String,signal:CancellationSignal) =
        db.rawQuery("SELECT 1 FROM sources WHERE roster=? AND sha=?",arrayOf(id,digest),signal).use { it.moveToFirst() }

    private fun addSource(db:SQLiteDatabase,id:String,source:NexusWholeLibraryWire.Source) {
        val pin=source.pin
        db.insertOrThrow("sources",null,ContentValues().apply {
            put("roster",id);put("ordinal",source.ordinal);put("location",pin.locationId);put("sha",pin.sha256)
            put("bytes",pin.length);put("mime",pin.mime);put("pin",pin.registeredSelectionKey);put("title",source.displayName)
        })
    }

    private fun addNode(db:SQLiteDatabase,id:String,level:Int,position:Long,digest:String) {
        db.insertOrThrow("tree",null,ContentValues().apply {
            put("roster",id);put("level",level);put("position",position);put("hash",digest)
        })
    }

    private fun addLeaf(db:SQLiteDatabase,id:String,page:List<NexusWholeLibraryWire.Source>) {
        val index=w.pageOf(page.first().ordinal)
        addNode(db,id,0,index,w.leaf(id,index,page))
    }

    private fun node(db:SQLiteDatabase,id:String,level:Int,position:Long,signal:CancellationSignal):String =
        db.rawQuery("SELECT hash FROM tree WHERE roster=? AND level=CAST(? AS INTEGER) AND position=CAST(? AS INTEGER)",
            arrayOf(id,level.toString(),position.toString()),signal).use { rows ->
            check(rows.moveToFirst()) { "An exact Library roster page proof is missing." }
            rows.getString(0)
        }

    private fun finishTree(c:Context,db:SQLiteDatabase,id:String,pages:Long,signal:CancellationSignal):String {
        var width=pages
        var level=0
        while(width>1) {
            val next=(width-1)/2+1
            var index=0L
            while(index<next) {
                enough(c,signal)
                db.transaction {
                    val end=minOf(next,Math.addExact(index,128L))
                    while(index<end) {
                        signal.throwIfCanceled()
                        val left=Math.multiplyExact(index,2L)
                        val a=node(db,id,level,left,signal)
                        val b=if(left+1<width)node(db,id,level,left+1,signal) else a
                        addNode(db,id,level+1,index,w.parent(a,b))
                        index++
                    }
                }
            }
            width=next
            level++
        }
        return node(db,id,level,0,signal)
    }

    private fun manifest(db:SQLiteDatabase,id:String,signal:CancellationSignal):NexusWholeLibraryWire.Manifest =
        db.rawQuery("SELECT manifest FROM rosters WHERE id=? AND state>=1",arrayOf(rosterId(id)),signal).use { rows ->
            if(!rows.moveToFirst())throw NexusLibraryLearningApproval.Unavailable("This Library review is no longer available.")
            NexusWholeLibraryWire.Manifest.read(rows.getBlob(0)).also { require(it.id==id) }
        }

    fun manifest(c:Context,id:String,signal:CancellationSignal):NexusWholeLibraryWire.Manifest =
        checkNotNull(database(c,false)).use { manifest(it,id,signal) }

    private fun source(row:Cursor):NexusWholeLibraryWire.Source =
        NexusWholeLibraryWire.Source(row.getLong(0),NexusLibraryLearningApproval.Pin(
            row.getLong(1),row.getString(2),row.getLong(3),row.getString(4),row.getString(5)),row.getString(6))

    private fun page(db:SQLiteDatabase,manifest:NexusWholeLibraryWire.Manifest,index:Long,
                     signal:CancellationSignal, witnesses: MutableList<NexusWholeLibraryWire.Sibling>?=null):List<NexusWholeLibraryWire.Source> {
        val after=w.firstOf(index)
        val rows=db.rawQuery("SELECT ordinal,location,sha,bytes,mime,pin,title FROM sources "+
            "WHERE roster=? AND ordinal>=CAST(? AS INTEGER) ORDER BY ordinal LIMIT ?",
            arrayOf(manifest.id,after.toString(),w.PAGE_SIZE.toString()),signal).use { found ->
            buildList { while(found.moveToNext()) { signal.throwIfCanceled(); add(source(found)) } }
        }
        check(w.verify(manifest,index,rows) { level,position ->
            node(db,manifest.id,level,position,signal).also {
                witnesses?.add(NexusWholeLibraryWire.Sibling(level,position,it))
            }
        }) {
            "The saved Library roster cannot be authenticated."
        }
        return rows
    }

    fun witness(c:Context,manifest:NexusWholeLibraryWire.Manifest,index:Long,
                signal:CancellationSignal):Pair<List<NexusWholeLibraryWire.Source>,List<NexusWholeLibraryWire.Sibling>> =
        checkNotNull(database(c,false)).use { db ->
            require(this.manifest(db,manifest.id,signal)==manifest && index in 0 until manifest.pages)
            val proof=ArrayList<NexusWholeLibraryWire.Sibling>()
            val sources=page(db,manifest,index,signal,proof)
            sources to proof
        }

    /** At most two canonical leaves in memory for any owner UI/runtime page.
     * Cursor zero is the beginning, then only use the last consumed ordinal. */
    fun range(c:Context,manifest:NexusWholeLibraryWire.Manifest,afterOrdinal:Long,limit:Int,
              signal:CancellationSignal):List<NexusWholeLibraryWire.Source> {
        require(afterOrdinal in 0..manifest.eligibleCount && limit in 1..w.PAGE_SIZE)
        if(afterOrdinal==manifest.eligibleCount)return emptyList()
        return checkNotNull(database(c,false)).use { db ->
            require(this.manifest(db,manifest.id,signal)==manifest)
            val requested=minOf(limit.toLong(),manifest.eligibleCount-afterOrdinal).toInt()
            val out=ArrayList<NexusWholeLibraryWire.Source>(requested)
            val first=w.pageOf(afterOrdinal+1)
            val last=w.pageOf(afterOrdinal+requested)
            for(index in first..last) {
                val rows=page(db,manifest,index,signal)
                for(row in rows)if(row.ordinal>afterOrdinal&&row.ordinal<=afterOrdinal+requested)out.add(row)
            }
            check(out.size==requested)
            out
        }
    }

    private fun exactSelected(db:SQLiteDatabase,manifest:NexusWholeLibraryWire.Manifest,
                              rows:List<NexusWholeLibraryWire.Source>,signal:CancellationSignal) {
        require(rows.size in 1..w.PAGE_SIZE && rows.zipWithNext().all { (left,right) -> left.ordinal < right.ordinal })
        require(rows.first().ordinal>0 && rows.last().ordinal<=manifest.eligibleCount)
        for((index,selected) in rows.groupBy { w.pageOf(it.ordinal) }) {
            val enrolled=page(db,manifest,index,signal)
            for(row in selected) {
                signal.throwIfCanceled()
                check(enrolled[(row.ordinal-w.firstOf(index)).toInt()]==row) { "A Library row changed after approval." }
            }
        }
    }

    private fun signedBytes(raw:ByteArray,proof:ByteArray)=
        "nexus.whole-library-ledger-proof/1\n".toByteArray(Charsets.UTF_8)+raw+proof

    fun save(c:Context,authority:NexusWholeLibraryWire.Authority,ownerProof:ByteArray,
             signal:CancellationSignal):String {
        enough(c,signal)
        val raw=authority.bytes()
        val address=w.digest(raw)
        val local=NexusExecutableKeys.sign(signedBytes(raw,ownerProof))
        checkNotNull(database(c,true)).use { db ->
            db.transaction {
                val prior=manifest(db,authority.manifest.id,signal)
                require(prior==authority.manifest)
                signal.throwIfCanceled()
                check(db.update("rosters",ContentValues().apply {
                    put("address",address);put("scope",raw);put("owner_proof",ownerProof);put("local_proof",local)
                    put("expires",authority.expiresAt);put("state",APPROVED)
                },"id=? AND state=1", arrayOf(prior.id))==1) {
                    "This exact Library review has already been approved or withdrawn."
                }
                check(proof(db,address,signal).scope==authority)
            }
        }
        return address
    }

    private fun proof(row:Cursor,address:String):Proof {
        if(row.getInt(3)==WITHDRAWN)
            throw NexusLibraryLearningApproval.Unavailable("Library learning permission was withdrawn.")
        check(row.getInt(3)==APPROVED)
        val raw=row.getBlob(0)
        val owner=row.getBlob(1)
        val local=row.getBlob(2)
        require(raw.size in 1..4096 && owner.size in 8..128 && local.size in 8..128 && w.digest(raw)==address)
        check(Signature.getInstance("SHA256withECDSA").run {
            initVerify(NexusExecutableKeys.operator());update(signedBytes(raw,owner));verify(local)
        }) { "Saved Library learning receipt authentication changed." }
        return Proof(NexusWholeLibraryWire.Authority.read(raw),owner)
    }

    private fun proof(db:SQLiteDatabase,address:String,signal:CancellationSignal) =
        db.rawQuery("SELECT $record FROM rosters WHERE address=?",arrayOf(authorityPin(address)),signal).use { rows ->
            if(!rows.moveToFirst())throw NexusLibraryLearningApproval.Unavailable("This Library approval is not saved on the phone.")
            proof(rows,address)
        }

    fun proof(c:Context,address:String,signal:CancellationSignal):Proof =
        checkNotNull(database(c,false)).use { proof(it,address,signal) }

    fun active(c:Context,profile:String,now:Long,signal:CancellationSignal):List<Pair<String,Proof>> {
        val db=database(c,false)?:return emptyList()
        return db.use {
            db.rawQuery("SELECT $record,address FROM rosters "+
                "WHERE profile=? AND state=2 AND expires>CAST(? AS INTEGER) ORDER BY begun DESC,address",
                arrayOf(profile,now.toString()),signal).use { rows ->
                buildList {
                    while(rows.moveToNext()) {
                        signal.throwIfCanceled()
                        val id=rows.getString(4)
                        add(id to proof(rows,id))
                    }
                }
            }
        }
    }

    fun withdraw(c:Context,address:String,signal:CancellationSignal) {
        checkNotNull(database(c,true)).use { db ->
            db.transaction {
                val old=db.rawQuery("SELECT state FROM rosters WHERE address=?",arrayOf(authorityPin(address)),signal)
                    .use { rows -> if(rows.moveToFirst())rows.getInt(0) else null }
                if(old==WITHDRAWN)return@transaction
                proof(db,address,signal)
                signal.throwIfCanceled()
                check(db.update("rosters",ContentValues().apply { put("state",WITHDRAWN) },
                    "address=? AND state=2",arrayOf(address))==1)
            }
        }
    }

    /** Source disposition is separate from signed authorization. Only an
     * exact owner roster ordinal can be excluded or recorded as exposed.
     * No assumption about future additions enters the existing grant. */
    fun recordDecisions(c:Context,address:String,manifest:NexusWholeLibraryWire.Manifest,
                        decisions:List<Pair<NexusWholeLibraryWire.Source,Exclusion?>>,signal:CancellationSignal) {
        enough(c,signal)
        checkNotNull(database(c,true)).use { db ->
            db.transaction {
                val sealed=proof(db,address,signal).scope
                require(sealed.manifest==manifest && sealed.current(System.currentTimeMillis()))
                exactSelected(db,manifest,decisions.map { it.first },signal)
                for((row,status) in decisions) {
                    signal.throwIfCanceled()
                    val prior=db.rawQuery("SELECT disposition,sha FROM decisions WHERE roster=? AND ordinal=CAST(? AS INTEGER)",
                        arrayOf(manifest.id,row.ordinal.toString()),signal).use {
                        if(it.moveToFirst())it.getString(0) to it.getString(1) else null
                    }
                    val state=status?.name?:"EXPOSED"
                    if(prior!=null) {
                        require(prior.second==row.pin.sha256 && (prior.first==state || prior.first=="EXPOSED")) {
                            "This exact Library original already has a retained exclusion."
                        }
                        // A later unavailable source cannot erase former teaching.
                        continue
                    }
                    db.insertOrThrow("decisions",null,ContentValues().apply {
                        put("roster",manifest.id);put("ordinal",row.ordinal);put("sha",row.pin.sha256);put("disposition",state)
                    })
                }
                signal.throwIfCanceled()
            }
        }
    }

    /** Called under the same evidence custody lease for actual enrollment
     * and in existing cross-profile held-out admission. Only enrolled use,
     * not every file that was potentially available, is negative evidence. */
    fun containsTeaching(c:Context,hashes:Set<String>,signal:CancellationSignal):Boolean {
        if(hashes.isEmpty())return false
        val db=database(c,false)?:return false
        return db.use {
            hashes.asSequence().chunked(128).any { slice ->
                signal.throwIfCanceled()
                slice.forEach(::authorityPin)
                val binds=slice.joinToString(",") { "?" }
                db.rawQuery("SELECT 1 FROM decisions WHERE disposition='EXPOSED' AND sha IN ($binds) LIMIT 1",
                    slice.toTypedArray(),signal).use { it.moveToFirst() }
            }
        }
    }

    fun excluded(c:Context,manifest:NexusWholeLibraryWire.Manifest,signal:CancellationSignal):Map<Exclusion,Long> =
        checkNotNull(database(c,false)).use { db ->
            db.rawQuery("SELECT disposition,COUNT(*) FROM decisions "+
                "WHERE roster=? AND disposition<>'EXPOSED' GROUP BY disposition",arrayOf(manifest.id),signal).use { rows ->
                buildMap {
                    while(rows.moveToNext()) {
                        signal.throwIfCanceled()
                        put(Exclusion.valueOf(rows.getString(0)),rows.getLong(1))
                    }
                }
            }
        }
}
