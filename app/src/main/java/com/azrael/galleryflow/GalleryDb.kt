package com.azrael.galleryflow

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.asterion.nexus.NexusGalleryReceipt
import org.json.JSONArray

/** Persisted retry inventory is not an active transfer queue. Failed galleries
 * receive bounded, increasingly delayed retries so a broken publisher cannot
 * generate minute-by-minute network churn or starve other providers.
 */
internal object GalleryRetryBackoff {
    const val BASE_MS=60_000L
    const val MAX_MS=6L*60L*60L*1000L
    fun delayForFailure(attempt:Int):Long =
        (BASE_MS shl (attempt.coerceIn(1,12)-1)).coerceAtMost(MAX_MS)
}

/** The transfer engine rediscovers the selected detail on retry. Gallery
 * history never needs a signed payload or a private Referer. Opaque keys
 * preserve exact archive membership without changing owner hold IDs. */
internal object AdaptiveMediaHistory{
    private fun key(value:String)="adaptive-sha256:"+java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    fun archivePrefix(address:String)="archive:"+key(address)+"#"
    fun reference(value:String):String{
        if(value.startsWith("archive:")&&'#' in value){
            val parent=value.removePrefix("archive:").substringBefore('#')
            return archivePrefix(parent)+key(value.substringAfter('#'))
        }
        return if('?' in value||'#' in value)key(value) else value
    }
    fun preview(source:SourceId,value:String?):String?=value?.takeIf{
        source!=SourceId.ADAPTIVE||it.startsWith("https://")&&'?' !in it&&'#' !in it
    }

    /** The durable media id deliberately survives a publisher replacing
     * bytes under the same locator (including cancellation/skip decisions).
     * Evidence for the staged revision must not. Bind the actual original
     * and ordered comic members without writing any validators to history. */
    fun witness(media:MediaRef,location:Long,sha:String):String?{
        if(media.source!=SourceId.ADAPTIVE||media.url.startsWith("archive:"))return null
        val pages=media.illustratedPages.ifEmpty{listOf(media)}
        if(pages.none{it.observedTag!=null})return null
        if(location<=0L||!sha.matches(Regex("[0-9a-f]{64}")))throw EditionReview()
        val proof=JSONArray().put("adaptive-edition/1").put(media.galleryStableId)
            .put(media.stableId).put(location).put(sha)
        for(item in pages){
            if(item.observedTag!=null&&!GalleryRangePolicy.strong(item.observedTag))throw EditionReview()
            proof.put(item.stableId).put(item.observedTag.orEmpty()).put(item.observedResource.orEmpty())
        }
        return com.asterion.nexus.NexusOriginalStore.sourceKey(proof.toString())
    }
}

internal class EditionReview:AdapterException(EditionReview.MESSAGE){
    companion object{
        const val MARKER="adaptive-edition-review-v1"
        const val MESSAGE="Publisher edition changed or unverified. Earlier copy kept. Use Add a link to save the current edition separately."
    }
}

class GalleryDb(context: Context) : SQLiteOpenHelper(context.applicationContext, "galleryflow.db", null, 10) {
    private companion object {
        const val COVER_JOIN="""LEFT JOIN media cover ON cover.rowid=(
            SELECT m.rowid FROM media m WHERE m.source=g.source AND m.gallery_id=g.gallery_id
            AND m.content_uri IS NOT NULL AND m.state='complete' AND m.mime_type LIKE 'image/%'
            ORDER BY m.media_index,m.media_id LIMIT 1)"""
        const val ACTIVE_ENTITIES = "archived=0 AND source IN ('kiutaku','4khd','buondua','cosplaytele','everia','generic','adaptive')"
    }

    private val signalContext=context.applicationContext
    override fun onOpen(db:SQLiteDatabase) {
        super.onOpen(db)
        // Existing installed 31k+ retry rows must remain untouched; an
        // additive due-time index prevents repeated full-table sorting.
        if(!db.isReadOnly)db.execSQL("CREATE INDEX IF NOT EXISTS "+
            "idx_gallery_retries_due ON backfill_retries(source,entity_id,retry_after)")
        if(!db.isReadOnly){
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_gallery_directory ON entities(archived,display_name COLLATE NOCASE,source,entity_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_gallery_source_id ON entities(entity_id,archived,source)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_gallery_source_history ON galleries(source,entity_id,COALESCE(retrieved_at,0),gallery_id)")
            Prefs.scopeLegacyTags(signalContext,db)
        }
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE entities(
            source TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            display_name TEXT NOT NULL,
            canonical_url TEXT NOT NULL,
            kind TEXT NOT NULL,
            selected INTEGER NOT NULL DEFAULT 1,
            live_enabled INTEGER NOT NULL DEFAULT 1,
            archived INTEGER NOT NULL DEFAULT 0,
            live_cursor TEXT,
            backfill_page INTEGER NOT NULL DEFAULT 0,
            last_sync_at INTEGER,
            last_error TEXT,
            PRIMARY KEY(source, entity_id)
        )""")
        db.execSQL("""CREATE TABLE galleries(
            source TEXT NOT NULL,
            gallery_id TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            canonical_url TEXT NOT NULL,
            title TEXT NOT NULL,
            tags_json TEXT,
            published_at TEXT,
            retrieved_at INTEGER,
            media_count INTEGER NOT NULL DEFAULT 0,
            state TEXT NOT NULL DEFAULT 'unseen',
            last_error TEXT,
            PRIMARY KEY(source, gallery_id)
        )""")
        db.execSQL("""CREATE TABLE media(
            source TEXT NOT NULL,
            media_id TEXT NOT NULL,
            gallery_id TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            media_index INTEGER NOT NULL,
            url TEXT NOT NULL,
            normalized_url TEXT,
            referer TEXT,
            content_uri TEXT,
            filename TEXT,
            mime_type TEXT,
            bytes INTEGER,
            sha256 TEXT,
            publisher_revision TEXT,
            ahash64 TEXT,
            duplicate_of TEXT,
            state TEXT NOT NULL DEFAULT 'unseen',
            updated_at INTEGER NOT NULL,
            PRIMARY KEY(source, media_id)
        )""")
        db.execSQL("""CREATE TABLE identity_aliases(
            canonical_identity TEXT NOT NULL,
            source TEXT NOT NULL,
            source_entity_id TEXT NOT NULL,
            confidence TEXT NOT NULL DEFAULT 'explicit',
            PRIMARY KEY(source, source_entity_id)
        )""")
        db.execSQL("""CREATE TABLE events(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            event_type TEXT NOT NULL,
            payload_json TEXT NOT NULL,
            created_at INTEGER NOT NULL
        )""")
        db.execSQL("CREATE INDEX idx_media_hash ON media(sha256)")
        db.execSQL("CREATE INDEX idx_media_gallery ON media(source, gallery_id)")
        createRetryTable(db)
        createMigrationTables(db)
        createArchiveReceipts(db)
        GalleryHistory.create(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE entities ADD COLUMN backfill_page INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) createRetryTable(db)
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE entities ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
            // Retired bundled providers are no longer visible or scheduled.
            // Their historical catalogs, images, and metadata are preserved.
            db.execSQL("""
                UPDATE entities SET archived=1, selected=0, live_enabled=0
                WHERE source NOT IN ('kiutaku','generic')
            """.trimIndent())
        }
        if (oldVersion < 5) {
            // Unhide preserved records from the original Kyora providers.
            // Do not automatically re-enable background downloads.
            db.execSQL("""
                UPDATE entities SET archived=0
                WHERE source IN ('4khd','buondua','cosplaytele','4kgirl','everia')
            """.trimIndent())
        }
        if (oldVersion < 6) {
            // Consolidate historic 4KHD categories in the FOLLOWING view.
            // Album and cosplay history, media, errors, and saved cursors stay
            // in their original tables; do not drop or delete any records.
            // Preserve opt-out: if every old subscription is disabled, the
            // new shared provider is also disabled.
            db.execSQL("""
                INSERT OR IGNORE INTO entities(
                    source,entity_id,display_name,canonical_url,kind,
                    selected,live_enabled,archived)
                SELECT '4khd','site:all','4KHD','https://www.4khd.com/',
                    'site',MAX(selected),MAX(live_enabled),0
                FROM entities WHERE source='4khd' AND archived=0
                GROUP BY source
            """.trimIndent())
            db.execSQL("""
                UPDATE entities SET archived=1
                WHERE source='4khd' AND entity_id<>'site:all'
            """.trimIndent())
        }
        if (oldVersion < 7) createMigrationTables(db)
        if (oldVersion < 8) createArchiveReceipts(db)
        if (oldVersion < 9) {
            GalleryHistory.create(db)
            // The previous source,album primary key allowed one creator's
            // retry to overwrite another's. Migrate, including held retries,
            // in SQLiteOpenHelper's upgrade transaction. Never migrate a
            // mutable numeric offset into a claim of complete history.
            if(oldVersion>=3){
                db.execSQL("ALTER TABLE backfill_retries RENAME TO gallery_retries_before_scope")
                createRetryTable(db)
                val fields="source,entity_id,gallery_id,canonical_url,title,retry_after,attempts,last_error"
                db.execSQL("INSERT INTO backfill_retries("+fields+") SELECT "+fields+
                    " FROM gallery_retries_before_scope")
                check(db.rawQuery("SELECT (SELECT COUNT(*) FROM gallery_retries_before_scope)="+
                    "(SELECT COUNT(*) FROM backfill_retries)",null).use{it.moveToFirst()&&it.getInt(0)==1})
                db.execSQL("DROP TABLE gallery_retries_before_scope")
            }
        }
        // Old rows still open. Never invent their historical validator
        // from today's page, current URL, extent, dimensions or SHA.
        if(oldVersion<10)db.execSQL("ALTER TABLE media ADD COLUMN publisher_revision TEXT")
    }

    private fun createArchiveReceipts(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS archive_receipts(
            source TEXT NOT NULL,media_id TEXT NOT NULL,primary_sha256 TEXT NOT NULL,
            members_json TEXT NOT NULL,verified_at INTEGER NOT NULL,
            PRIMARY KEY(source,media_id))""")
    }

    private fun createMigrationTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS legacy_catalog_migrations(
            digest TEXT PRIMARY KEY, applied_at INTEGER NOT NULL,
            receipt_json TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS legacy_catalog_rows(
            digest TEXT NOT NULL, table_name TEXT NOT NULL, row_key TEXT NOT NULL,
            payload_json TEXT NOT NULL, applied_json TEXT,
            PRIMARY KEY(digest,table_name,row_key))""")
    }


    private fun createRetryTable(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS backfill_retries (
                source TEXT NOT NULL,
                entity_id TEXT NOT NULL,
                gallery_id TEXT NOT NULL,
                canonical_url TEXT NOT NULL,
                title TEXT NOT NULL,
                retry_after INTEGER NOT NULL DEFAULT 0,
                attempts INTEGER NOT NULL DEFAULT 0,
                last_error TEXT,
                PRIMARY KEY(source, entity_id, gallery_id)
            )
        """.trimIndent())
    }

    fun queueRetry(ref:GalleryRef,error:String)=queueRetry(ref,error,false)

    /** Keep the original slot and its receipt intact. A retry cannot prove
     * today's version from yesterday's bytes, so transfer an exact hold to
     * the existing retry inventory rather than waking network workers. */
    internal fun holdEdition(ref:GalleryRef):Boolean{
        require(ref.source==SourceId.ADAPTIVE)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(galleryCancelled(ref.source,ref.stableId))return false
            queueRetry(ref,EditionReview.MARKER,true)
            if(!editionHeld(ref))return false
            setGalleryState(ref.source,ref.stableId,TransferState.PERMANENT_ERROR,EditionReview.MESSAGE)
            setEntityError(ref.source,ref.entityStableId,EditionReview.MESSAGE)
            db.setTransactionSuccessful()
            return true
        }finally{db.endTransaction()}
    }

    private fun queueRetry(ref: GalleryRef, error: String, held:Boolean) {
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try {
            // Preserve every historical retry and the stable gallery identity.
            // The existing attempts column previously stayed at zero forever,
            // so 31k+ failures could each be retried again every minute.
            var previous=0
            db.rawQuery(
                "SELECT attempts,canonical_url,retry_after FROM backfill_retries "+
                    "WHERE source=? AND entity_id=? AND gallery_id=?",
                arrayOf(ref.source.wireName,ref.entityStableId,ref.stableId)
            ).use {
                if(it.moveToFirst()){
                    check(it.getString(1)==ref.canonicalUrl){"A previous retry refers to a different page"}
                    if(it.getLong(2)==Long.MAX_VALUE){
                        db.setTransactionSuccessful()
                        return
                    }
                    previous=it.getInt(0).coerceAtLeast(0)
                }
            }
            val attempts=(previous.toLong()+1L).coerceAtMost(12L).toInt()
            val row=ContentValues().apply {
                put("source",ref.source.wireName)
                put("entity_id",ref.entityStableId)
                put("gallery_id",ref.stableId)
                put("canonical_url",ref.canonicalUrl)
                put("title",ref.title)
                put("last_error",error.take(400))
                put("attempts",attempts)
                put("retry_after",if(held)Long.MAX_VALUE
                    else System.currentTimeMillis()+GalleryRetryBackoff.delayForFailure(attempts))
            }
            db.insertWithOnConflict(
                "backfill_retries",null,row,SQLiteDatabase.CONFLICT_IGNORE)
            check(db.update("backfill_retries",row,"source=? AND entity_id=? AND gallery_id=?",
                arrayOf(ref.source.wireName,ref.entityStableId,ref.stableId))==1)
            db.setTransactionSuccessful()
        }finally { db.endTransaction() }
    }

    /** Owner cancellation survives all automatic backfill and live scans.
     * Only an explicit tap may re-arm the same selected gallery.
     */
    fun galleryCancelled(source:SourceId,galleryId:String):Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM galleries WHERE source=? AND gallery_id=? "+
                "AND state='cancelled' LIMIT 1",
            arrayOf(source.wireName,galleryId)
        ).use{it.moveToFirst()}

    fun clearRetry(ref: GalleryRef) {
        // Cancel All preserves historical retry rows as owner-cancelled
        // inventory. A background scan must not erase that audit trail.
        if(galleryCancelled(ref.source,ref.stableId))return
        writableDatabase.delete("backfill_retries",
            "source=? AND entity_id=? AND gallery_id=? AND canonical_url=? AND retry_after<?",
            arrayOf(ref.source.wireName,ref.entityStableId,ref.stableId,ref.canonicalUrl,Long.MAX_VALUE.toString()))
    }

    internal fun rearmSelectedRetry(ref:GalleryRef) {
        writableDatabase.update("backfill_retries",ContentValues().apply{put("retry_after",0L)},
            "source=? AND entity_id=? AND gallery_id=? AND canonical_url=? AND retry_after=?",
            arrayOf(ref.source.wireName,ref.entityStableId,ref.stableId,ref.canonicalUrl,Long.MAX_VALUE.toString()))
    }

    internal fun ownsRetry(ref:GalleryRef):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM backfill_retries WHERE source=? AND entity_id=? AND gallery_id=? AND canonical_url=?",
        arrayOf(ref.source.wireName,ref.entityStableId,ref.stableId,ref.canonicalUrl)
    ).use{it.moveToFirst()}

    internal fun editionReviews(entity:String):Int=readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM backfill_retries WHERE source='adaptive' AND entity_id=? AND retry_after=? AND last_error=?",
        arrayOf(entity,Long.MAX_VALUE.toString(),EditionReview.MARKER)
    ).use{it.moveToFirst();it.getInt(0)}

    internal fun editionHeld(ref:GalleryRef):Boolean=ref.source==SourceId.ADAPTIVE&&readableDatabase.rawQuery(
        "SELECT 1 FROM backfill_retries WHERE source='adaptive' AND entity_id=? AND gallery_id=? AND canonical_url=? AND retry_after=? AND last_error=?",
        arrayOf(ref.entityStableId,ref.stableId,ref.canonicalUrl,Long.MAX_VALUE.toString(),EditionReview.MARKER)
    ).use{it.moveToFirst()}

    fun pendingRetries(entity: EntityRecord, limit: Int = 12): List<GalleryRef> {
        val result = mutableListOf<GalleryRef>()
        readableDatabase.query(
            "backfill_retries",
            arrayOf("gallery_id", "canonical_url", "title"),
            "source=? AND entity_id=? AND retry_after<=?",
            arrayOf(entity.source.wireName, entity.entityId,
                System.currentTimeMillis().toString()),
            null, null, "retry_after ASC", limit.coerceIn(1, 40).toString()
        ).use { cursor ->
            while (cursor.moveToNext()) result.add(
                GalleryRef(entity.source, cursor.getString(0), entity.entityId,
                    cursor.getString(1), cursor.getString(2)))
        }
        return result
    }

    fun retryCount(source: SourceId, entityId: String): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM backfill_retries WHERE source=? AND entity_id=? "+
                "AND retry_after<?",
            arrayOf(source.wireName, entityId, Long.MAX_VALUE.toString())
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** Register only missing parents. Existing, conflicting, and archived
     * records retain all of their choices, history and exact original URL. */
    internal fun insertPaused(db:SQLiteDatabase,entity:SourceEntity):Boolean{
        require(entity.source!=SourceId.FOUR_K_GIRL &&
            !com.azrael.pixivdumpsync.ProviderRetirement.isRetired(entity.canonicalUrl))
        return db.insertWithOnConflict("entities",null,ContentValues().apply{
            put("source",entity.source.wireName);put("entity_id",entity.stableId)
            put("display_name",entity.displayName);put("canonical_url",entity.canonicalUrl)
            put("kind",entity.kind);put("selected",0);put("live_enabled",0);put("archived",0)
        },SQLiteDatabase.CONFLICT_IGNORE)!=-1L
    }

    /** A one-shot command may never revive an archived subscription.
     * Explicitly saving that same address again can restore it, paused. */
    internal fun ensureManualEntity(entity:SourceEntity,restoreSaved:Boolean=false){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            insertPaused(db,entity)
            val archived=db.rawQuery("SELECT canonical_url,archived FROM entities WHERE source=? AND entity_id=? "+
                "AND kind=?",arrayOf(entity.source.wireName,entity.stableId,entity.kind)).use{c->
                check(c.moveToFirst()&&com.azrael.pixivdumpsync.SiteControls.sameRegistration(
                    c.getString(0),entity.canonicalUrl)){"Choose the saved registration again. Its original settings were preserved."}
                c.getInt(1)!=0
            }
            if(archived){
                check(restoreSaved){"Re-add the archived website first."}
                check(db.update("entities",ContentValues().apply{
                    put("selected",0);put("live_enabled",0);put("archived",0)
                },"source=? AND entity_id=? AND archived=1",arrayOf(entity.source.wireName,entity.stableId))==1)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    internal fun current(entity:EntityRecord,manual:Boolean,mode:SyncMode):Boolean{
        val condition=when{
            manual->""
            mode==SyncMode.LIVE->" AND selected=1 AND live_enabled=1"
            else->" AND selected=1"
        }
        return readableDatabase.rawQuery("SELECT 1 FROM entities WHERE source=? AND entity_id=? "+
            "AND canonical_url=? AND kind=? AND archived=0"+condition,
            arrayOf(entity.source.wireName,entity.entityId,entity.canonicalUrl,entity.kind)
        ).use{it.moveToFirst()}
    }

    fun addEntity(entity: SourceEntity, liveByDefault: Boolean = true) {
        require(entity.source!=SourceId.FOUR_K_GIRL &&
            !com.azrael.pixivdumpsync.ProviderRetirement.isRetired(entity.canonicalUrl)){
            "Retired provider; saved history retained"
        }
        val values = ContentValues().apply {
            put("source", entity.source.wireName)
            put("entity_id", entity.stableId)
            put("display_name", entity.displayName)
            put("canonical_url", entity.canonicalUrl)
            put("kind", entity.kind)
            put("selected", 1)
            put("live_enabled", if (liveByDefault) 1 else 0)
            put("archived", 0)
        }
        writableDatabase.insertWithOnConflict("entities", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        // Re-adding an archived site restores it; normal existing settings stay unchanged.
        writableDatabase.execSQL(
            "UPDATE entities SET archived=0, selected=1, live_enabled=? " +
                "WHERE source=? AND entity_id=? AND archived=1",
            arrayOf(if (liveByDefault) 1 else 0, entity.source.wireName, entity.stableId)
        )
        writableDatabase.update(
            "entities",
            ContentValues().apply {
                put("display_name", entity.displayName)
                put("canonical_url", entity.canonicalUrl)
                put("kind", entity.kind)
            },
            "source=? AND entity_id=?",
            arrayOf(entity.source.wireName, entity.stableId)
        )
    }

    data class GalleryCard(
        val source: SourceId, val galleryId: String, val title: String,
        val count: Int, val state: String, val firstUri: String?, val firstUrl:String?=null,
        val retrievedAt:Long=0L
    )
    data class GallerySeek(val stamp:Long,val id:String,val newer:Boolean)

    // Both listings use the same media row for cover locator, revision,
    // length and source. Never fall back to a publisher URL for a lost pin.
    private fun cover(c:android.database.Cursor,source:SourceId,gallery:String,offset:Int,
                      receipts:NexusGalleryReceipt):Pair<String?,String?>{
        val raw=c.getString(offset)?:return null to AdaptiveMediaHistory.preview(source,c.getString(offset+1))
        val selected=receipts.resolve(source.wireName+":"+gallery+":"+c.getString(8),raw,c.getString(9),c.getLong(10))
        return selected?.toString() to null
    }

    fun latestSelectedGalleries(limit:Int=24):List<Pair<String,GalleryCard>>{
        val cards=ArrayList<Pair<String,GalleryCard>>()
        val sql="""SELECT e.display_name,g.source,g.gallery_id,g.title,g.media_count,g.state,
          cover.content_uri,
          (SELECT m.url FROM media m WHERE m.source=g.source
           AND m.gallery_id=g.gallery_id ORDER BY m.media_index,m.media_id LIMIT 1),
          cover.media_id,cover.sha256,cover.bytes
          FROM galleries g JOIN entities e ON e.source=g.source AND e.entity_id=g.entity_id
          $COVER_JOIN
          WHERE e.selected=1 AND e.archived=0
          ORDER BY COALESCE(g.retrieved_at,0) DESC, g.gallery_id DESC LIMIT ?"""
        NexusGalleryReceipt(signalContext).use{receipts->
            readableDatabase.rawQuery(sql,arrayOf(limit.coerceIn(1,100).toString())).use{c->
                while(c.moveToNext()){
                    val source=SourceId.fromWire(c.getString(1))
                    val gallery=c.getString(2)
                    val (uri,url)=cover(c,source,gallery,6,receipts)
                    cards+=c.getString(0) to GalleryCard(
                        source,gallery,c.getString(3),c.getInt(4),c.getString(5),uri,url)
                }
            }
        }
        return cards
    }

    fun galleryCanonicalUrl(source:SourceId,galleryId:String):String? =
        readableDatabase.rawQuery(
            "SELECT canonical_url FROM galleries WHERE source=? AND gallery_id=? LIMIT 1",
            arrayOf(source.wireName,galleryId)
        ).use{c->if(c.moveToFirst())c.getString(0)else null}

    /** Keyset navigation through the whole signed-in site's archive. A row
     * limit is only a page boundary. A newer request returns nearest first. */
    fun galleryCards(entityId: String, limit: Int = 80,
                     source: SourceId,seek:GallerySeek?=null): List<GalleryCard> {
        val result=ArrayList<GalleryCard>()
        val order=if(seek?.newer==true)"ASC" else "DESC"
        val args=mutableListOf(entityId,source.wireName)
        val predicate=if(seek==null)"" else {
            val op=if(seek.newer)">" else "<"
            args+=seek.stamp.toString();args+=seek.stamp.toString();args+=seek.id
            " AND (COALESCE(g.retrieved_at,0) $op CAST(? AS INTEGER) "+
                "OR (COALESCE(g.retrieved_at,0)=CAST(? AS INTEGER) AND g.gallery_id $op ?))"
        }
        val sql="""
            SELECT g.source, g.gallery_id, g.title, g.media_count, g.state,
              cover.content_uri,
              (SELECT m.url FROM media m WHERE m.source=g.source
               AND m.gallery_id=g.gallery_id ORDER BY m.media_index,m.media_id LIMIT 1),
              COALESCE(g.retrieved_at,0),cover.media_id,cover.sha256,cover.bytes
            FROM galleries g $COVER_JOIN WHERE g.entity_id=? AND g.source=? $predicate
            ORDER BY COALESCE(g.retrieved_at,0) $order, g.gallery_id $order LIMIT ?
        """.trimIndent()
        args+=limit.coerceIn(1,100).toString()
        NexusGalleryReceipt(signalContext).use{receipts->
            readableDatabase.rawQuery(sql,args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()){
                    val gallery=cursor.getString(1)
                    val (uri,url)=cover(cursor,source,gallery,5,receipts)
                    result.add(GalleryCard(source,gallery,cursor.getString(2),cursor.getInt(3),
                        cursor.getString(4),uri,url,cursor.getLong(7)))
                }
            }
        }
        return result
    }

    /** Owner retired 4KGirl. Archive subscriptions and stop unfinished
     * requests without deleting gallery, media, retry history or saved files. */
    fun retireFourKGirl(){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val ids=mutableListOf<Pair<String,String>>()
            db.rawQuery("SELECT source,entity_id,canonical_url FROM entities WHERE archived=0",null)
                .use{c->
                    while(c.moveToNext()){
                        val host=runCatching{java.net.URI(c.getString(2)).host.orEmpty()
                            .lowercase(java.util.Locale.ROOT)}.getOrDefault("")
                        if(c.getString(0)=="4kgirl" || host=="4kgirl.com" ||
                            host.endsWith(".4kgirl.com"))ids+=c.getString(0) to c.getString(1)
                    }
                }
            for((source,id) in ids){
                db.execSQL("UPDATE entities SET archived=1,selected=0,live_enabled=0 WHERE source=? AND entity_id=?",
                    arrayOf(source,id))
                db.execSQL("UPDATE media SET state='cancelled' WHERE source=? AND entity_id=? AND state IN ('unseen','pending','downloading','partial','retrying')",
                    arrayOf(source,id))
                db.execSQL("UPDATE galleries SET state='cancelled',last_error='Source retired by owner' WHERE source=? AND entity_id=? AND state IN ('unseen','pending','downloading','partial','retrying')",
                    arrayOf(source,id))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    private val registrationColumns=arrayOf("source","entity_id","display_name","canonical_url","kind",
        "selected","live_enabled","live_cursor","last_sync_at","last_error")
    private fun registration(c:android.database.Cursor)=EntityRecord(
        SourceId.fromWire(c.getString(0)),c.getString(1),c.getString(2),c.getString(3),c.getString(4),
        c.getInt(5)==1,c.getInt(6)==1,c.getString(7),if(c.isNull(8))null else c.getLong(8),c.getString(9))
    private fun active(c:android.database.Cursor)=!com.azrael.pixivdumpsync.ProviderRetirement.isRetired(c.getString(3))

    data class DirectoryKey(val name:String,val source:String,val id:String,val previous:Boolean)
    data class DirectoryPage(val rows:List<EntityRecord>,val previous:Boolean,val next:Boolean,
        val covers:Map<Pair<SourceId,String>,String> = emptyMap())

    /** Optional all-registration total, streamed only when requested. No
     * full metadata result is needed to open a page or a single website. */
    fun directoryTotals():Pair<Long,Long>{
        var total=0L;var selected=0L
        readableDatabase.rawQuery("SELECT canonical_url,selected FROM entities WHERE "+ACTIVE_ENTITIES,null).use{c->
            while(c.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                if(!com.azrael.pixivdumpsync.ProviderRetirement.isRetired(c.getString(0))){
                    total++;if(c.getInt(1)==1)selected++
                }
            }
        }
        return total to selected
    }

    fun registrations(id:String,source:String?):List<EntityRecord>{
        val args=if(source==null)arrayOf(id) else arrayOf(id,source)
        return readableDatabase.query("entities",registrationColumns,
            ACTIVE_ENTITIES+" AND entity_id=?"+(if(source==null)"" else " AND source=?"),
            args,null,null,"source").use{c->buildList{while(c.moveToNext())if(active(c))add(registration(c))}}
    }

    /** Keyset ordered by the actual label and both identity fields, in both
     * directions. Filter retired URLs before charging a visible slot. */
    fun directoryPage(filter:String,key:DirectoryKey?,limit:Int,previews:Boolean):DirectoryPage{
        require(limit in 1..100&&filter.length<=180)
        val reverse=key?.previous==true
        val order=if(reverse)" DESC" else " ASC"
        val predicate=StringBuilder(ACTIVE_ENTITIES)
        val args=mutableListOf<String>()
        if(filter.isNotBlank()){
            predicate.append(" AND (instr(lower(display_name),lower(?))>0 OR instr(lower(canonical_url),lower(?))>0)")
            args+=filter;args+=filter
        }
        val rows=ArrayList<EntityRecord>(limit+1)
        var after=key
        while(rows.size<=limit){
            val marker=after
            val where=predicate.toString()+if(marker==null)"" else
                " AND (display_name COLLATE NOCASE,source,entity_id)"+(if(reverse)"<" else ">")+"(?,?,?)"
            val bound=if(marker==null)args else args+listOf(marker.name,marker.source,marker.id)
            var visited=0
            readableDatabase.query("entities",registrationColumns,where,bound.toTypedArray(),null,null,
                "display_name COLLATE NOCASE"+order+",source"+order+",entity_id"+order,(limit+1).toString()).use{c->
                while(c.moveToNext()){
                    visited++
                    after=DirectoryKey(c.getString(2),c.getString(0),c.getString(1),reverse)
                    if(active(c))rows+=registration(c)
                    if(rows.size>limit)break
                }
            }
            if(visited<limit+1||Thread.currentThread().isInterrupted)break
        }
        val shown=rows.take(limit)
        val covers=mutableMapOf<Pair<SourceId,String>,String>()
        if(previews)for(row in shown){
            if(Thread.currentThread().isInterrupted)break
            readableDatabase.rawQuery("""SELECT m.content_uri FROM galleries g JOIN media m ON
                m.source=g.source AND m.entity_id=g.entity_id AND m.gallery_id=g.gallery_id
                WHERE g.source=? AND g.entity_id=? AND m.state='complete'
                AND m.mime_type LIKE 'image/%' AND m.content_uri LIKE 'content://media/%'
                ORDER BY COALESCE(g.retrieved_at,0) DESC,g.gallery_id DESC,m.media_index,m.media_id LIMIT 1""",
                arrayOf(row.source.wireName,row.entityId)).use{c->
                if(c.moveToFirst())covers[row.source to row.entityId]=c.getString(0)
            }
        }
        return DirectoryPage(if(reverse)shown.asReversed() else shown,
            if(reverse)rows.size>limit else key!=null,if(reverse)key!=null else rows.size>limit,covers)
    }

    fun firstSelected(matches:(EntityRecord)->Boolean):EntityRecord?{
        readableDatabase.query("entities",registrationColumns,ACTIVE_ENTITIES+" AND selected=1",
            null,null,null,null).use{c->
            while(c.moveToNext())if(active(c)){
                val row=registration(c)
                if(matches(row))return row
            }
        }
        return null
    }
    fun listEntities():List<EntityRecord> = readableDatabase.query(
        "entities",registrationColumns,ACTIVE_ENTITIES,null,null,null,"display_name COLLATE NOCASE ASC,source,entity_id"
    ).use{c->buildList{while(c.moveToNext())if(active(c))add(registration(c))}}

    fun archiveEntity(source: SourceId, entityId: String) {
        writableDatabase.update("entities", ContentValues().apply {
            put("archived", 1)
            put("selected", 0)
            put("live_enabled", 0)
        }, "source=? AND entity_id=?", arrayOf(source.wireName, entityId))
    }

    /** Seed the original Kyora supported-site catalog once; no background sync starts.
     * Existing rows, enabled flags and user removals are respected. */
    fun seedCatalogOnce(context: Context) {
        val preferences=context.getSharedPreferences("kyora_catalog",Context.MODE_PRIVATE)
        if(preferences.getBoolean("canonical_six_seeded_20261031",false)) return
        writableDatabase.beginTransaction()
        try {
            for (entity in AdapterRegistry.defaultEntities()) {
                val row=ContentValues().apply {
                    put("source",entity.source.wireName)
                    put("entity_id",entity.stableId)
                    put("display_name",entity.displayName)
                    put("canonical_url",entity.canonicalUrl)
                    put("kind",entity.kind)
                    put("selected",0)
                    put("live_enabled",0)
                    put("archived",0)
                }
                writableDatabase.insertWithOnConflict("entities",null,row,SQLiteDatabase.CONFLICT_IGNORE)
            }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
        preferences.edit().putBoolean("canonical_six_seeded_20261031",true).apply()
    }

    fun setAllSelected(value:Boolean) {
        writableDatabase.execSQL("UPDATE entities SET selected=? WHERE $ACTIVE_ENTITIES",
            arrayOf(if(value)1 else 0))
    }
    fun setAllLiveEnabled(value:Boolean) {
        writableDatabase.execSQL("UPDATE entities SET live_enabled=? WHERE $ACTIVE_ENTITIES",
            arrayOf(if(value)1 else 0))
    }
    fun setSelected(source: SourceId, entityId: String, value: Boolean) =
        setEntityBoolean(source, entityId, "selected", value)

    fun setLiveEnabled(source: SourceId, entityId: String, value: Boolean) =
        setEntityBoolean(source, entityId, "live_enabled", value)

    private fun setEntityBoolean(source: SourceId, entityId: String, column: String, value: Boolean) {
        require(column == "selected" || column == "live_enabled")
        writableDatabase.update(
            "entities",
            ContentValues().apply { put(column, if (value) 1 else 0) },
            "source=? AND entity_id=?",
            arrayOf(source.wireName, entityId)
        )
    }

    fun setLiveCursor(source: SourceId, entityId: String, cursor: String?) {
        writableDatabase.update(
            "entities",
            ContentValues().apply {
                if (cursor == null) putNull("live_cursor") else put("live_cursor", cursor)
                put("last_sync_at", System.currentTimeMillis())
                putNull("last_error")
            },
            "source=? AND entity_id=?",
            arrayOf(source.wireName, entityId)
        )
    }

    fun setEntityError(source: SourceId, entityId: String, error: String?) {
        writableDatabase.update(
            "entities",
            ContentValues().apply {
                if (error == null) putNull("last_error") else put("last_error", error.take(500))
                put("last_sync_at", System.currentTimeMillis())
            },
            "source=? AND entity_id=?",
            arrayOf(source.wireName, entityId)
        )
    }

    fun upsertGallery(ref: GalleryRef, state: TransferState = TransferState.PENDING) {
        val values = ContentValues().apply {
            put("source", ref.source.wireName)
            put("gallery_id", ref.stableId)
            put("entity_id", ref.entityStableId)
            put("canonical_url", ref.canonicalUrl)
            put("title", ref.title)
            if (ref.publishedAt == null) putNull("published_at") else put("published_at", ref.publishedAt)
            put("state", state.dbValue)
        }
        val updated = writableDatabase.update(
            "galleries", values, "source=? AND gallery_id=?", arrayOf(ref.source.wireName, ref.stableId)
        )
        if (updated == 0) writableDatabase.insertOrThrow("galleries", null, values)
    }

    fun updateGalleryMeta(meta: GalleryMeta, mediaCount: Int) {
        writableDatabase.update(
            "galleries",
            ContentValues().apply {
                put("title", meta.title)
                put("canonical_url", meta.canonicalUrl)
                put("tags_json", JSONArray(meta.tags).toString())
                if (meta.publishedAt == null) putNull("published_at") else put("published_at", meta.publishedAt)
                put("retrieved_at", System.currentTimeMillis())
                put("media_count", mediaCount)
            },
            "source=? AND gallery_id=?",
            arrayOf(meta.source.wireName, meta.stableId)
        )
    }

    fun setGalleryState(source: SourceId, galleryId: String, state: TransferState, error: String? = null) {
        writableDatabase.update(
            "galleries",
            ContentValues().apply {
                put("state", state.dbValue)
                if (error == null) putNull("last_error") else put("last_error", error.take(500))
            },
            "source=? AND gallery_id=?",
            arrayOf(source.wireName, galleryId)
        )
    }

    fun upsertMedia(entityId: String, media: MediaRef) {
        val values = ContentValues().apply {
            put("source", media.source.wireName)
            put("media_id", media.stableId)
            put("gallery_id", media.galleryStableId)
            put("entity_id", entityId)
            put("media_index", media.index)
            // Resume uses the selected article to refresh its official link.
            // Neither a signed bridge URL nor extracted member's private
            // referrer belongs in a plaintext history row.
            val official=media.provider.equals("4KHD",true)
            if(media.source==SourceId.ADAPTIVE){
                put("url",AdaptiveMediaHistory.reference(media.url))
                put("normalized_url",AdaptiveMediaHistory.reference(media.normalizedUrl))
                putNull("referer")
            }else{
                put("url",if(official&&media.kind==MediaKind.ARCHIVE)media.normalizedUrl else media.url)
                put("normalized_url", media.normalizedUrl)
                put("referer",if(official)media.referer.substringBefore('?') else media.referer)
            }
            put("updated_at", System.currentTimeMillis())
        }
        val updated = writableDatabase.update(
            "media", values, "source=? AND media_id=?", arrayOf(media.source.wireName, media.stableId)
        )
        if (updated == 0) {
            values.put("state", TransferState.PENDING.dbValue)
            writableDatabase.insertOrThrow("media", null, values)
        }
    }

    /** Only an explicit owner-selected album tap may undo its previous
     * cancellation; automatic backfill and new-media scans never do so. */
    fun rearmCancelledSelectedAlbum(source:SourceId,albumUrl:String):Int {
        if(albumUrl.isBlank())return 0
        val changed=writableDatabase.update("media",ContentValues().apply{
            put("state",TransferState.PENDING.dbValue)
            put("updated_at",System.currentTimeMillis())
        },"source=? AND state='cancelled' AND content_uri IS NULL AND "+
            "gallery_id IN (SELECT gallery_id FROM galleries "+
            "WHERE source=? AND canonical_url=?)",
            arrayOf(source.wireName,source.wireName,albumUrl))
        if(changed>0)com.azrael.pixivdumpsync.DownloadStateSignals.changed(signalContext)
        return changed
    }

    /** Durable owner cancel for one queued/failed ORIGINAL. A saved file is
     * never touched; later site scans must not re-enqueue this exact media ID. */
    fun cancelUnfinishedMedia(source:String,mediaId:String):Boolean {
        if(source.isBlank() || mediaId.isBlank())return false
        val changed=writableDatabase.update("media",ContentValues().apply{
            put("state",TransferState.CANCELLED.dbValue)
            put("updated_at",System.currentTimeMillis())
        },"source=? AND media_id=? AND content_uri IS NULL AND "+
            "state IN ('pending','retrying','permanent_error','inaccessible')",
            arrayOf(source,mediaId))
        if(changed>0)com.azrael.pixivdumpsync.DownloadStateSignals.changed(signalContext)
        return changed>0
    }

    /** Cancel every unsaved waiting Gallery original, including records
     * beyond the UI's recent-row sample; never delete media or saved receipts. */
    fun cancelAllWaitingMedia():Int {
        val db=writableDatabase
        db.beginTransaction()
        val cancelled=try {
            val media=db.update("media",ContentValues().apply{
                put("state",TransferState.CANCELLED.dbValue)
                put("updated_at",System.currentTimeMillis())
            },"content_uri IS NULL AND state IN "+
                "('pending','retrying','permanent_error','inaccessible')",null)
            // A Cancel All action must also stop the 31k+ durable Gallery
            // retry records, not just hide 350 associated media rows.
            // Preserve the galleries and all completed MediaStore originals.
            // Do not delete 31k+ historic retries merely because the owner
            // cancelled pending work. Disable their due time permanently
            // until an exact gallery is deliberately selected again.
            val retries=db.update("backfill_retries",ContentValues().apply{
                put("retry_after",Long.MAX_VALUE)
            },"retry_after<?",arrayOf(Long.MAX_VALUE.toString()))
            val galleries=db.update("galleries",ContentValues().apply{
                put("state",TransferState.CANCELLED.dbValue)
            },"state IN ('pending','retrying','partial')",null)
            val queued=db.update("native_gallery_work",ContentValues().apply{
                put("handled",-1);putNull("title");putNull("published")
            },"handled=0",null)
            db.setTransactionSuccessful()
            media+retries+galleries+queued
        }finally{db.endTransaction()}
        if(cancelled>0)
            com.azrael.pixivdumpsync.DownloadStateSignals.changed(signalContext)
        return cancelled
    }

    /**
     * Acknowledges only an unsaved, terminal Gallery failure. Never delete
     * media, pages, downloads or staged bytes, and never touch pending or
     * active work. The exact source/media identity is mandatory.
     */
    fun acknowledgeTerminalMediaFailure(source:String,mediaId:String):Boolean {
        if(source.isBlank() || mediaId.isBlank())return false
        val affected=writableDatabase.update("media",ContentValues().apply{
            put("state",TransferState.SKIPPED.dbValue)
            put("updated_at",System.currentTimeMillis())
        },"source=? AND media_id=? AND "+
            "state IN ('permanent_error','inaccessible') AND content_uri IS NULL",
            arrayOf(source,mediaId))
        if(affected>0)
            com.azrael.pixivdumpsync.DownloadStateSignals.changed(signalContext)
        return affected>0
    }

    fun media(source: SourceId, mediaId: String): MediaRecord? = queryMedia(
        "source=? AND media_id=?", arrayOf(source.wireName, mediaId), "1"
    ).firstOrNull()

    /**
     * When a publisher's declared album count and scoped image list agree,
     * older whole-page scraping can still leave other sets in this gallery.
     * Detach those rows from the selected album; never delete owner files or
     * invent successful originals. They remain in the DB for audit/recovery.
     */
    fun detachUnverifiedSelectedAlbumMedia(
        source:SourceId,galleryId:String,verifiedMediaIds:Set<String>
    ):Int {
        require(verifiedMediaIds.isNotEmpty()){"No authoritative original list"}
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val stale=ArrayList<String>()
            db.rawQuery(
                "SELECT media_id FROM media WHERE source=? AND gallery_id=?",
                arrayOf(source.wireName,galleryId)
            ).use{cursor->
                while(cursor.moveToNext()){
                    val id=cursor.getString(0)
                    if(id !in verifiedMediaIds)stale+=id
                }
            }
            val reviewId="unverified:"+galleryId
            for(id in stale){
                db.execSQL("UPDATE media SET gallery_id=?,state='skipped' "+
                    "WHERE source=? AND gallery_id=? AND media_id=?",
                    arrayOf(reviewId,source.wireName,galleryId,id))
            }
            db.setTransactionSuccessful()
            return stale.size
        }finally{db.endTransaction()}
    }

    fun galleryMedia(source: SourceId, galleryId: String): List<MediaRecord> = queryMedia(
        "source=? AND gallery_id=?", arrayOf(source.wireName, galleryId), null, "media_index ASC"
    )

    private fun queryMedia(selection: String, args: Array<String>, limit: String?, orderBy: String? = null): List<MediaRecord> {
        val out = mutableListOf<MediaRecord>()
        readableDatabase.query(
            "media",
            arrayOf("source","media_id","gallery_id","entity_id","media_index","url","content_uri","filename","state","sha256","ahash64","duplicate_of","publisher_revision"),
            selection,args,null,null,orderBy,limit
        ).use { c ->
            while (c.moveToNext()) {
                out += MediaRecord(
                    SourceId.fromWire(c.getString(0)), c.getString(1), c.getString(2), c.getString(3),
                    c.getInt(4), c.getString(5), c.getString(6), c.getString(7),
                    stateFromDb(c.getString(8)), c.getString(9), c.getString(10), c.getString(11), c.getString(12)
                )
            }
        }
        return out
    }

    fun markMediaDownloading(media: MediaRef) =
        setMediaState(media.source, media.stableId, TransferState.DOWNLOADING)

    /** Called only for a fully checked, newly staged acquisition, before
     * its publication handoff. Reopening a retained copy is never evidence
     * of the revision now visible on the publisher's page. */
    internal fun stagedRevision(media:MediaRef,location:Long,sha:String){
        val witness=AdaptiveMediaHistory.witness(media,location,sha)
            ?:return requireRevision(media,location,sha)
        val changed=writableDatabase.update("media",ContentValues().apply{
            put("publisher_revision",witness)
        },"source='adaptive' AND gallery_id=? AND media_id=? AND state='downloading' AND "+
            "(publisher_revision=? OR (publisher_revision IS NULL AND content_uri IS NULL AND sha256 IS NULL))",
            arrayOf(media.galleryStableId,media.stableId,witness))
        if(changed!=1){
            if(this.media(media.source,media.stableId)?.state!=TransferState.DOWNLOADING)
                throw SyncCancelledException()
            throw EditionReview()
        }
    }

    internal fun markEditionReview(media:MediaRef){
        writableDatabase.update("media",ContentValues().apply{
            put("state",TransferState.PERMANENT_ERROR.dbValue)
            put("updated_at",System.currentTimeMillis())
        },"source='adaptive' AND gallery_id=? AND media_id=? AND state='downloading' AND content_uri IS NULL",
            arrayOf(media.galleryStableId,media.stableId))
    }

    internal fun requireRevision(media:MediaRef,location:Long,sha:String){
        if(media.source!=SourceId.ADAPTIVE||media.url.startsWith("archive:"))return
        val saved=this.media(media.source,media.stableId)
        if(saved?.state in setOf(TransferState.CANCELLED,TransferState.SKIPPED))
            throw SyncCancelledException()
        if(saved==null||saved.galleryId!=media.galleryStableId||
            saved.publisherRevision!=AdaptiveMediaHistory.witness(media,location,sha))throw EditionReview()
    }

    fun setMediaState(source: SourceId, mediaId: String, state: TransferState) {
        writableDatabase.update(
            "media",
            ContentValues().apply {
                put("state", state.dbValue)
                put("updated_at", System.currentTimeMillis())
            },
            "source=? AND media_id=?",
            arrayOf(source.wireName, mediaId)
        )
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(signalContext)
    }

    fun markMediaComplete(media: MediaRef, result: DownloadResult, duplicateOf: String? = null) {
        writeMediaReceipt(media,result,duplicateOf)
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(signalContext)
    }

    private fun writeMediaReceipt(media:MediaRef,result:DownloadResult,duplicateOf:String?){
        check(writableDatabase.update(
            "media",
            ContentValues().apply {
                put("content_uri", result.contentUri)
                put("filename", result.filename)
                put("mime_type", result.mimeType)
                put("bytes", result.bytes)
                put("sha256", result.sha256)
                if (result.aHash64 == null) putNull("ahash64") else put("ahash64", result.aHash64)
                if (duplicateOf == null) putNull("duplicate_of") else put("duplicate_of", duplicateOf)
                put("state", TransferState.COMPLETE.dbValue)
                put("updated_at", System.currentTimeMillis())
            },
            "source=? AND media_id=?",
            arrayOf(media.source.wireName, media.stableId)
        )==1){"Verified receipt has no canonical media row"}
    }

    internal data class ReceiptAcceptance(val entry:ExtractedDownload,val duplicateOf:String?,val newlyRecorded:Boolean)
    internal data class ReceiptCommit(val accepted:List<ReceiptAcceptance>,val held:Set<String>)

    /** Atomic local receipt set. A container cannot become COMPLETE while
     * only an arbitrary prefix of its member records has been committed.
     * Byte storage/outbox acceptance already happened before this transaction. */
    internal fun commitVerifiedReceipts(entityId:String,entries:List<ExtractedDownload>,
                                        archive:MediaRef?=null,archiveHash:String?=null):ReceiptCommit{
        require(entries.map{it.media.source to it.media.stableId}.distinct().size==entries.size)
        require((archive==null)==(archiveHash==null))
        if(archive!=null){
            require(archive.kind==MediaKind.ARCHIVE)
            require(entries.all{it.media.source==archive.source&&it.media.galleryStableId==archive.galleryStableId&&
                (it.media.stableId==archive.stableId||it.media.url.startsWith("archive:"+archive.normalizedUrl+"#"))})
        }
        val accepted=mutableListOf<ReceiptAcceptance>()
        val held=linkedSetOf<String>()
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            for(entry in entries){
                val media=entry.media
                val result=entry.result
                require(result.bytes>0&&result.sha256.matches(Regex("[0-9a-f]{64}"))&&result.contentUri.startsWith("content://"))
                val previous=this.media(media.source,media.stableId)
                if(previous?.state in setOf(TransferState.CANCELLED,TransferState.SKIPPED)){
                    held+=media.stableId
                    continue
                }
                upsertMedia(entityId,media)
                val duplicate=queryMedia("sha256=? AND state='complete' AND content_uri IS NOT NULL AND NOT(source=? AND media_id=?)",
                    arrayOf(result.sha256,media.source.wireName,media.stableId),"1","updated_at DESC").firstOrNull()
                val duplicateOf=duplicate?.let{it.source.wireName+":"+it.mediaId}
                // Deduplicate bytes, not the receipt's filename or obligation.
                writeMediaReceipt(media,result,duplicateOf)
                val newlyRecorded=previous==null||previous.state!=TransferState.COMPLETE||previous.sha256!=result.sha256||
                    previous.filename!=result.filename||previous.galleryId!=media.galleryStableId||
                    previous.contentUri!=result.contentUri&&NexusGalleryReceipt(signalContext).use{receipts->
                        receipts.resolve(media.source.wireName+":"+media.galleryStableId+":"+media.stableId,
                            previous.contentUri,previous.sha256,result.bytes)?.toString()!=result.contentUri
                    }
                accepted+=ReceiptAcceptance(entry,duplicateOf,newlyRecorded)
            }
            if(archive!=null&&archiveHash!=null){
                val primary=media(archive.source,archive.stableId)
                if(primary?.state==TransferState.COMPLETE&&primary.sha256==archiveHash){
                    val members=org.json.JSONObject()
                    for(entry in entries)if(entry.media.stableId!=archive.stableId)
                        members.put(entry.media.stableId,entry.result.sha256)
                    db.insertWithOnConflict("archive_receipts",null,ContentValues().apply{
                        put("source",archive.source.wireName);put("media_id",archive.stableId)
                        put("primary_sha256",archiveHash);put("members_json",members.toString())
                        put("verified_at",System.currentTimeMillis())
                    },SQLiteDatabase.CONFLICT_REPLACE).also{check(it!=-1L)}
                }else held+=archive.stableId
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(accepted.isNotEmpty())com.azrael.pixivdumpsync.DownloadStateSignals.changed(signalContext)
        return ReceiptCommit(accepted,held)
    }

    internal fun archiveReceipt(archive:MediaRef,primaryHash:String?):Map<String,String>?{
        if(primaryHash==null)return null
        return readableDatabase.rawQuery("SELECT members_json FROM archive_receipts WHERE source=? AND media_id=? AND primary_sha256=?",
            arrayOf(archive.source.wireName,archive.stableId,primaryHash)).use{c->
            if(!c.moveToFirst())null else{
                val members=org.json.JSONObject(c.getString(0))
                buildMap{val keys=members.keys();while(keys.hasNext()){
                    val key=keys.next();put(key,members.getString(key))
                }}
            }
        }
    }

    fun findCompleteByHash(hash: String): MediaRecord? =
        queryMedia("sha256=? AND state=? AND content_uri IS NOT NULL", arrayOf(hash, TransferState.COMPLETE.dbValue), "1", "updated_at DESC").firstOrNull()

    fun recordEvent(type: String, payloadJson: String) {
        writableDatabase.insertOrThrow(
            "events", null,
            ContentValues().apply {
                put("event_type", type)
                put("payload_json", payloadJson)
                put("created_at", System.currentTimeMillis())
            }
        )
    }

    /** Export a single consistent catalogue view directly into a private stream.
     * No session state, remote asset links, local locators, cursors or payloads.
     * Keep the provider, permission and readback steps OUT of the transaction. */
    internal fun exportRows(json: Boolean, signal: android.os.CancellationSignal,
                            visit: (String, android.database.Cursor) -> Unit) {
        val columns = linkedMapOf(
            "entities" to "source,entity_id,display_name,canonical_url,kind,selected,live_enabled,archived,backfill_page,last_sync_at",
            "galleries" to "source,entity_id,gallery_id,canonical_url,title,tags_json,published_at,retrieved_at,media_count,state",
            "media" to "source,media_id,gallery_id,entity_id,media_index,filename,mime_type,bytes,sha256,ahash64,duplicate_of,state,updated_at",
            "identity_aliases" to "canonical_identity,source,source_entity_id,confidence",
            "events" to "id,event_type,created_at"
        )
        val db = readableDatabase
        signal.throwIfCanceled()
        if (android.os.Build.VERSION.SDK_INT >= 35) db.beginTransactionReadOnly()
        else db.beginTransactionNonExclusive()
        try {
            for ((table, fields) in columns) {
                if (!json && table != "media") continue
                signal.throwIfCanceled()
                db.rawQuery("SELECT $fields FROM $table ORDER BY rowid", null, signal).use { visit(table, it) }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun stateFromDb(value: String): TransferState =
        TransferState.entries.firstOrNull { it.dbValue == value } ?: TransferState.UNSEEN
}
