package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ArtistRecord(
    val userId: String,
    val label: String?,
    val avatarUrl: String?,
    val previewJson: String?,
    val selected: Boolean,
    val liveEnabled: Boolean,
    val liveCursor: String?,
    val archiveStatus: String,
    val knownTotal: Int,
    val lastSyncAt: Long?,
    val lastError: String?
)

data class ArtistProgress(
    val done: Int,
    val partial: Int,
    val skipped: Int,
    val knownTotal: Int
) {
    val pending: Int
        get() = (knownTotal - done - skipped).coerceAtLeast(0)
}

class AppDb(context: Context) : SQLiteOpenHelper(context.applicationContext, "pixivdump.db", null, 6) {
    private val signalContext=context.applicationContext
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE artists(
                user_id TEXT PRIMARY KEY,
                label TEXT,
                enabled INTEGER NOT NULL DEFAULT 1,
                selected INTEGER NOT NULL DEFAULT 1,
                live_enabled INTEGER NOT NULL DEFAULT 1,
                live_cursor TEXT,
                archive_status TEXT NOT NULL DEFAULT 'NOT_STARTED',
                known_total INTEGER NOT NULL DEFAULT 0,
                last_sync_at INTEGER,
                last_error TEXT,
                avatar_url TEXT,
                preview_json TEXT
            )""".trimIndent())
        db.execSQL("""CREATE TABLE works(
                illust_id TEXT PRIMARY KEY,
                artist_id TEXT NOT NULL,
                title TEXT,
                state TEXT NOT NULL,
                page_count INTEGER NOT NULL DEFAULT 0,
                liked_marked INTEGER NOT NULL DEFAULT 0,
                bookmark_marked INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )""".trimIndent())
        db.execSQL("""CREATE TABLE pages(
                illust_id TEXT NOT NULL,
                page_index INTEGER NOT NULL,
                filename TEXT NOT NULL,
                saved INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(illust_id, page_index)
            )""".trimIndent())
        createPublicationAuthorization(db)
        createFollowingImport(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(
                "ALTER TABLE works ADD COLUMN bookmark_marked INTEGER NOT NULL DEFAULT 0"
            )
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE artists ADD COLUMN selected INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE artists ADD COLUMN live_enabled INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE artists ADD COLUMN live_cursor TEXT")
            db.execSQL(
                "ALTER TABLE artists ADD COLUMN archive_status TEXT NOT NULL DEFAULT 'NOT_STARTED'"
            )
            db.execSQL("ALTER TABLE artists ADD COLUMN known_total INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE artists ADD COLUMN last_sync_at INTEGER")
            db.execSQL("ALTER TABLE artists ADD COLUMN last_error TEXT")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE artists ADD COLUMN avatar_url TEXT")
            db.execSQL("ALTER TABLE artists ADD COLUMN preview_json TEXT")
        }
        if(oldVersion<5)createPublicationAuthorization(db)
        if(oldVersion<6)createFollowingImport(db)
    }
    private fun createFollowingImport(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_follow_runs(
            run_id TEXT PRIMARY KEY, owner TEXT NOT NULL, state TEXT NOT NULL,
            visibility TEXT NOT NULL, next_offset INTEGER NOT NULL,
            declared_total INTEGER NOT NULL, last_offset INTEGER NOT NULL,
            last_digest TEXT NOT NULL, public_verified INTEGER NOT NULL,
            added INTEGER NOT NULL, updated INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS pixiv_follow_runs_owner ON pixiv_follow_runs(owner,updated DESC)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_follow_seen(
            run_id TEXT NOT NULL, visibility TEXT NOT NULL, user_id TEXT NOT NULL,
            PRIMARY KEY(run_id,visibility,user_id)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS pixiv_follow_seen_identity ON pixiv_follow_seen(run_id,user_id)")
    }

    internal data class FollowRun(val id:String,val owner:String,val state:String,
        val visibility:String,val offset:Int,val total:Int,val lastOffset:Int,
        val lastDigest:String,val publicVerified:Boolean,val added:Int,val observed:Int)

    private fun followRun(db:SQLiteDatabase,id:String):FollowRun=
        db.rawQuery("""SELECT run_id,owner,state,visibility,next_offset,declared_total,
            last_offset,last_digest,public_verified,added,
            (SELECT COUNT(DISTINCT user_id) FROM pixiv_follow_seen WHERE run_id=r.run_id)
            FROM pixiv_follow_runs r WHERE run_id=?""",arrayOf(id)).use{c->
            check(c.moveToFirst()){"Following import receipt missing"}
            FollowRun(c.getString(0),c.getString(1),c.getString(2),c.getString(3),
                c.getInt(4),c.getInt(5),c.getInt(6),c.getString(7),
                c.getInt(8)==1,c.getInt(9),c.getInt(10))
        }

    internal fun beginFollowImport(owner:String):FollowRun{
        require(owner.matches(Regex("[0-9]+")))
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val retained=db.rawQuery("SELECT run_id FROM pixiv_follow_runs WHERE owner=? AND state='active' ORDER BY updated DESC LIMIT 1",arrayOf(owner))
                .use{if(it.moveToFirst())it.getString(0)else null}
            val id=retained?:java.util.UUID.randomUUID().toString().also{
                db.execSQL("INSERT INTO pixiv_follow_runs VALUES(?,?,'active','show',0,-1,-1,'',0,0,?)",
                    arrayOf(it,owner,System.currentTimeMillis()))
            }
            val run=followRun(db,id)
            db.setTransactionSuccessful()
            return run
        }finally{db.endTransaction()}
    }

    internal fun markFollowingChanged(run:FollowRun){
        writableDatabase.execSQL("UPDATE pixiv_follow_runs SET state='changed',updated=? WHERE run_id=? AND state='active'",
            arrayOf(System.currentTimeMillis(),run.id))
    }

    /** Metadata observations are not authorization for new downloads. Existing
     * selected/live flags, cursors, and owner-removed records are preserved. */
    private fun mergeObservedFollow(db:SQLiteDatabase,owner:String,artist:PixivApi.UserProfile):Boolean{
        val removed=db.rawQuery("SELECT 1 FROM removed_sources WHERE creator=? AND pixiv_account=?",arrayOf(artist.userId,owner)).use{it.moveToFirst()}
        if(removed)return false
        val preview=artist.previews.takeIf{it.isNotEmpty()}?.let(ArtworkPreviewCodec::encode)
        val inserted=db.insertWithOnConflict("artists",null,ContentValues().apply{
            put("user_id",artist.userId);put("label",artist.name);put("avatar_url",artist.imageUrl)
            put("preview_json",preview);put("enabled",1);put("selected",0);put("live_enabled",0)
        },SQLiteDatabase.CONFLICT_IGNORE)>=0
        updateArtistIdentity(artist.userId,artist.name,avatarUrl=artist.imageUrl,previewJson=preview)
        return inserted
    }

    internal fun commitFollowingObservation(run:FollowRun,page:PixivApi.FollowPage,guard:()->Unit):FollowRun{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            guard()
            check(followRun(db,run.id)==run&&run.state=="active"){"Following import checkpoint changed"}
            val total=if(run.total>=0)run.total else page.total
            if(run.total>=0&&page.total>=0&&run.total!=page.total)
                throw PixivFollowingChanged("Following count changed; retry to enumerate the new list")
            val next=Math.addExact(run.offset,page.profiles.size)
            if(total>=0&&(next>total||(page.profiles.isEmpty()&&next<total)))
                throw PixivFollowingChanged("Following count and page extent disagree")
            var added=run.added
            for(artist in page.profiles){
                guard()
                val seen=db.rawQuery("SELECT 1 FROM pixiv_follow_seen WHERE run_id=? AND visibility=? AND user_id=?",
                    arrayOf(run.id,run.visibility,artist.userId)).use{it.moveToFirst()}
                if(seen)throw PixivFollowingChanged("Following identities shifted or repeated; retry the changed list")
                db.execSQL("INSERT INTO pixiv_follow_seen VALUES(?,?,?)",arrayOf(run.id,run.visibility,artist.userId))
                if(mergeObservedFollow(db,run.owner,artist))added=Math.addExact(added,1)
            }
            val terminal=page.profiles.isEmpty()||(total>=0&&next==total)
            if(terminal&&total>=0){
                val count=android.database.DatabaseUtils.longForQuery(db,
                    "SELECT COUNT(*) FROM pixiv_follow_seen WHERE run_id=? AND visibility=?",arrayOf(run.id,run.visibility))
                if(count!=total.toLong())throw PixivFollowingChanged("Following identity count does not match the provider")
            }
            if(terminal&&run.visibility=="show"){
                db.execSQL("""UPDATE pixiv_follow_runs SET visibility='hide',next_offset=0,
                    declared_total=-1,last_offset=-1,last_digest='',public_verified=?,added=?,updated=? WHERE run_id=?""",
                    arrayOf(if(total>=0)1 else 0,added,System.currentTimeMillis(),run.id))
            }else{
                val state=if(!terminal)"active" else if(total>=0&&run.publicVerified)"complete" else "unconfirmed"
                db.execSQL("""UPDATE pixiv_follow_runs SET state=?,next_offset=?,declared_total=?,
                    last_offset=?,last_digest=?,added=?,updated=? WHERE run_id=?""",
                    arrayOf(state,next,total,run.offset,PixivFollowImport.digest(page),added,System.currentTimeMillis(),run.id))
            }
            guard()
            val result=followRun(db,run.id)
            db.setTransactionSuccessful()
            return result
        }finally{db.endTransaction()}
    }

    private fun createPublicationAuthorization(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS publication_settings(name TEXT PRIMARY KEY,value TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS removed_sources(creator TEXT NOT NULL,pixiv_account TEXT NOT NULL,PRIMARY KEY(creator,pixiv_account))")
        db.execSQL("""CREATE TABLE IF NOT EXISTS publication_grants(
            content_uri TEXT NOT NULL,upload_scope TEXT NOT NULL,filename TEXT NOT NULL,
            creator TEXT NOT NULL,origin TEXT NOT NULL,pixiv_account TEXT NOT NULL,
            automatic INTEGER NOT NULL,created_at INTEGER NOT NULL,
            PRIMARY KEY(content_uri,upload_scope,filename,creator,origin,pixiv_account,automatic))""")
        // Deliberately empty on upgrade: old work/page states are evidence of
        // bytes or bookmarks, not evidence of its acquisition authorization.
    }
    internal fun setPublicationSetting(name:String,value:String){
        writableDatabase.insertWithOnConflict("publication_settings",null,ContentValues().apply{
            put("name",name);put("value",value)
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
    internal fun changePublicationSession(change:()->Unit){
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{change();db.setTransactionSuccessful()}finally{db.endTransaction()}
    }
    private fun setting(name:String,fallback:String):String=readableDatabase.rawQuery(
        "SELECT value FROM publication_settings WHERE name=?",arrayOf(name)
    ).use{if(it.moveToFirst())it.getString(0) else fallback}
    internal fun currentPixivAccount():String=setting("account",SessionStore.pixivUserIdFromCookie(signalContext).orEmpty())
    internal fun sourceAllowed(grant:PixivSourceGrant):Boolean{
        if(!AppPower.enabled(signalContext))return false
        val account=currentPixivAccount()
        val authorized=grant.pixivAccount.isNotBlank()&&account==grant.pixivAccount&&
            setting("authorized",if(SessionStore.isLoggedIn(signalContext))"1" else "0")=="1"
        val artist=readableDatabase.rawQuery("SELECT selected,live_enabled FROM artists WHERE user_id=? AND enabled=1",arrayOf(grant.creator)).use{
            if(it.moveToFirst())(it.getInt(0)==1) to (it.getInt(1)==1) else null
        }
        val removed=readableDatabase.rawQuery("SELECT 1 FROM removed_sources WHERE creator=? AND pixiv_account=?",arrayOf(grant.creator,grant.pixivAccount)).use{it.moveToFirst()}
        return PixivSourcePolicy.allows(grant.origin,authorized,grant.automatic,
            setting("automatic",if(SessionStore.autoSync(signalContext))"1" else "0")=="1",
            artist!=null,artist?.first==true,artist?.second==true,removed,
            setting("feed",if(SessionStore.followingFeedEnabled(signalContext))"1" else "0")=="1")
    }
    internal fun commitPublicationGrant(uri:String,scope:String,name:String,grant:PixivSourceGrant,submit:()->Unit){
        require(scope.isNotBlank()&&name.isNotBlank())
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            if(SyncControl.isStopping()||!sourceAllowed(grant))
                throw com.asterion.nexus.ArtworkIngressDeferred("Pixiv artwork waiting for its source authorization")
            db.insertWithOnConflict("publication_grants",null,ContentValues().apply{
                put("content_uri",uri);put("upload_scope",scope);put("filename",name)
                put("creator",grant.creator);put("origin",grant.origin.name);put("pixiv_account",grant.pixivAccount)
                put("automatic",if(grant.automatic)1 else 0);put("created_at",System.currentTimeMillis())
            },SQLiteDatabase.CONFLICT_IGNORE)
            submit();db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    internal fun publicationAllowed(uri:String,scope:String,name:String):Boolean{
        val grants=mutableListOf<PixivSourceGrant>()
        readableDatabase.rawQuery("SELECT creator,origin,pixiv_account,automatic FROM publication_grants WHERE content_uri=? AND upload_scope=? AND filename=?",arrayOf(uri,scope,name)).use{c->
            while(c.moveToNext())runCatching{PixivSourceOrigin.valueOf(c.getString(1))}.getOrNull()?.let{
                grants+=PixivSourceGrant(c.getString(0),it,c.getString(2),c.getInt(3)==1)
            }
        }
        return grants.any(::sourceAllowed)
    }

    fun addArtist(
        userId: String,
        label: String? = null,
        liveCursor: String? = null,
        avatarUrl: String? = null,
        previewJson: String? = null
    ) {
        val values = ContentValues().apply {
            put("user_id", userId)
            put("label", label)
            put("enabled", 1)
            put("selected", 1)
            put("live_enabled", 1)
            put("live_cursor", liveCursor)
            put("archive_status", "NOT_STARTED")
            put("known_total", 0)
            put("avatar_url", avatarUrl)
            put("preview_json", previewJson)
        }
        writableDatabase.insertWithOnConflict(
            "artists",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        writableDatabase.delete("removed_sources","creator=? AND pixiv_account=?",arrayOf(userId,currentPixivAccount()))
        updateArtistIdentity(
            userId = userId,
            label = label,
            liveCursor = liveCursor,
            avatarUrl = avatarUrl,
            previewJson = previewJson
        )
    }

    /** Import only this verified page. Existing artist settings, archive
     * cursors and previously acquired originals are retained. */
    fun mergeFollowedArtists(page:List<PixivApi.UserProfile>){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val owner=currentPixivAccount()
            require(owner.isNotBlank()){"Verified Pixiv account required"}
            page.forEach{artist->mergeObservedFollow(db,owner,artist)}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    fun updateArtistIdentity(
        userId: String,
        label: String?,
        liveCursor: String? = null,
        avatarUrl: String? = null,
        previewJson: String? = null
    ) {
        val values = ContentValues()
        if (!label.isNullOrBlank()) values.put("label", label)
        if (!liveCursor.isNullOrBlank()) values.put("live_cursor", liveCursor)
        if (!avatarUrl.isNullOrBlank()) values.put("avatar_url", avatarUrl)
        if (!previewJson.isNullOrBlank()) values.put("preview_json", previewJson)
        if (values.size() > 0) {
            writableDatabase.update("artists", values, "user_id=?", arrayOf(userId))
        }
    }

    fun updateArtistPresentation(
        userId: String,
        avatarUrl: String? = null,
        previewJson: String? = null
    ) {
        val values = ContentValues()
        if (!avatarUrl.isNullOrBlank()) values.put("avatar_url", avatarUrl)
        if (!previewJson.isNullOrBlank()) values.put("preview_json", previewJson)
        if (values.size() > 0) {
            writableDatabase.update("artists", values, "user_id=?", arrayOf(userId))
        }
    }

    fun removeArtist(userId: String) {
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            db.insertWithOnConflict("removed_sources",null,ContentValues().apply{
                put("creator",userId);put("pixiv_account",currentPixivAccount())
            },SQLiteDatabase.CONFLICT_IGNORE)
            db.delete("artists", "user_id=?", arrayOf(userId));db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    fun setArtistSelected(userId: String, selected: Boolean) {
        writableDatabase.update(
            "artists",
            ContentValues().apply { put("selected", if (selected) 1 else 0) },
            "user_id=?",
            arrayOf(userId)
        )
    }

    fun setAllSelected(selected: Boolean) {
        writableDatabase.update(
            "artists",
            ContentValues().apply { put("selected", if (selected) 1 else 0) },
            "enabled=1",
            null
        )
    }

    fun setAllLiveEnabled(enabled:Boolean) {
        writableDatabase.update("artists",
            ContentValues().apply{put("live_enabled",if(enabled)1 else 0)},
            "enabled=1",null)
    }
    fun setArtistLiveEnabled(userId: String, enabled: Boolean) {
        writableDatabase.update(
            "artists",
            ContentValues().apply { put("live_enabled", if (enabled) 1 else 0) },
            "user_id=?",
            arrayOf(userId)
        )
    }

    fun setLiveCursor(userId: String, illustId: String?) {
        writableDatabase.update(
            "artists",
            ContentValues().apply {
                if (illustId == null) putNull("live_cursor") else put("live_cursor", illustId)
                put("last_sync_at", System.currentTimeMillis())
            },
            "user_id=?",
            arrayOf(userId)
        )
    }

    fun setArchiveMeta(
        userId: String,
        status: String,
        knownTotal: Int? = null,
        error: String? = null
    ) {
        val values = ContentValues().apply {
            put("archive_status", status)
            put("last_sync_at", System.currentTimeMillis())
            if (knownTotal != null) put("known_total", knownTotal)
            if (error == null) putNull("last_error") else put("last_error", error.take(400))
        }
        writableDatabase.update("artists", values, "user_id=?", arrayOf(userId))
    }

    fun setArtistError(userId: String, message: String?) {
        val values = ContentValues().apply {
            if (message == null) putNull("last_error") else put("last_error", message.take(400))
            put("last_sync_at", System.currentTimeMillis())
        }
        writableDatabase.update("artists", values, "user_id=?", arrayOf(userId))
    }

    fun markArtistChecked(userId: String) {
        writableDatabase.update(
            "artists",
            ContentValues().apply {
                put("last_sync_at", System.currentTimeMillis())
                putNull("last_error")
            },
            "user_id=?",
            arrayOf(userId)
        )
    }

    fun listArtists(): List<ArtistRecord> = listArtistsWhere("enabled=1")

    fun listSelectedArtists(): List<ArtistRecord> =
        listArtistsWhere("enabled=1 AND selected=1")

    fun listLiveArtists(): List<ArtistRecord> =
        listArtistsWhere("enabled=1 AND live_enabled=1")

    fun listSelectedLiveArtists(): List<ArtistRecord> =
        listArtistsWhere("enabled=1 AND selected=1 AND live_enabled=1")

    fun artist(userId: String): ArtistRecord? =
        listArtists().firstOrNull { it.userId == userId }

    fun clearArtistError(userId: String) {
        writableDatabase.update(
            "artists",
            ContentValues().apply { putNull("last_error") },
            "user_id=?",
            arrayOf(userId)
        )
    }

    fun clearTransientNetworkErrors() {
        writableDatabase.execSQL(
            """UPDATE artists SET last_error=NULL
               WHERE last_error LIKE '%Unable to resolve host%'
                  OR last_error LIKE '%Network is unreachable%'
                  OR last_error LIKE '%failed to connect%'"""
        )
    }

    data class ArtistPage(val rows:List<ArtistRecord>,val total:Int,val selected:Int,val page:Int,val size:Int)
    /** A bounded real artist page. Counts and order come from the same
     * database snapshot, not from an ever-growing Android view hierarchy. */
    fun readArtistPage(requestedPage:Int,pageSize:Int=20):ArtistPage{
        val size=pageSize.coerceIn(1,100)
        val db=readableDatabase
        db.beginTransactionNonExclusive()
        try{
            val counts=db.rawQuery("SELECT COUNT(*),COALESCE(SUM(CASE WHEN selected=1 THEN 1 ELSE 0 END),0) FROM artists WHERE enabled=1",null).use{c->
                check(c.moveToFirst());c.getInt(0) to c.getInt(1)
            }
            val page=requestedPage.coerceIn(0,((counts.first-1).coerceAtLeast(0))/size)
            val rows=listArtistsWhere("enabled=1","${page*size},$size")
            db.setTransactionSuccessful()
            return ArtistPage(rows,counts.first,counts.second,page,size)
        }finally{db.endTransaction()}
    }

    private fun listArtistsWhere(selection: String,limit:String?=null): List<ArtistRecord> {
        val out = mutableListOf<ArtistRecord>()
        readableDatabase.query(
            "artists",
            arrayOf(
                "user_id", "label", "avatar_url", "preview_json",
                "selected", "live_enabled", "live_cursor",
                "archive_status", "known_total", "last_sync_at", "last_error"
            ),
            selection,
            null,
            null,
            null,
            "COALESCE(label, user_id) COLLATE NOCASE ASC, user_id ASC",
            limit
        ).use { c ->
            while (c.moveToNext()) {
                out += ArtistRecord(
                    userId = c.getString(0),
                    label = c.getString(1),
                    avatarUrl = c.getString(2),
                    previewJson = c.getString(3),
                    selected = c.getInt(4) == 1,
                    liveEnabled = c.getInt(5) == 1,
                    liveCursor = c.getString(6),
                    archiveStatus = c.getString(7) ?: "NOT_STARTED",
                    knownTotal = c.getInt(8),
                    lastSyncAt = if (c.isNull(9)) null else c.getLong(9),
                    lastError = c.getString(10)
                )
            }
        }
        return out
    }

    fun artistProgress(userId: String, knownTotal: Int): ArtistProgress {
        var done = 0
        var partial = 0
        var skipped = 0
        readableDatabase.rawQuery(
            """SELECT state, COUNT(*) FROM works
               WHERE artist_id=?
               GROUP BY state""".trimIndent(),
            arrayOf(userId)
        ).use { c ->
            while (c.moveToNext()) {
                when (c.getString(0)) {
                    "DONE" -> done += c.getInt(1)
                    "SKIPPED_UGOIRA", "SKIPPED_TAG" -> skipped += c.getInt(1)
                    else -> partial += c.getInt(1)
                }
            }
        }
        return ArtistProgress(done, partial, skipped, knownTotal)
    }

    fun hasWorkRecord(illustId: String): Boolean {
        readableDatabase.query(
            "works",
            arrayOf("illust_id"),
            "illust_id=?",
            arrayOf(illustId),
            null,
            null,
            null,
            "1"
        ).use { c ->
            return c.moveToFirst()
        }
    }

    fun isWorkDoneAndBookmarked(illustId: String): Boolean {
        readableDatabase.query(
            "works",
            arrayOf("state", "bookmark_marked"),
            "illust_id=?",
            arrayOf(illustId),
            null,
            null,
            null
        ).use { c ->
            return c.moveToFirst() &&
                c.getString(0) == "DONE" &&
                c.getInt(1) == 1
        }
    }
    internal fun isWorkBookmarked(illustId:String):Boolean=readableDatabase.rawQuery(
        "SELECT bookmark_marked FROM works WHERE illust_id=?",arrayOf(illustId)
    ).use{it.moveToFirst()&&it.getInt(0)==1}

    /** Page identity belongs to the work. The old saved/state flags describe
     * the last sync and may refer to a different publication account. */
    internal fun requiredPageFilenames(illustId:String):List<String>?{
        val expected=workPageCount(illustId)?:return null
        if(expected<=0)return null
        val names=mutableListOf<String>()
        readableDatabase.rawQuery("SELECT page_index,filename FROM pages WHERE illust_id=? AND page_index>=0 AND page_index<? ORDER BY page_index ASC",
            arrayOf(illustId,expected.toString())).use{c->
            while(c.moveToNext()){
                if(c.getInt(0)!=names.size)return null
                names+=c.getString(1)
            }
        }
        return names.takeIf{it.size==expected}
    }

    fun workPageCount(illustId: String): Int? {
        readableDatabase.query(
            "works",
            arrayOf("page_count"),
            "illust_id=?",
            arrayOf(illustId),
            null,
            null,
            null
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else null
        }
    }

    fun savedPageFilenames(illustId: String): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.query(
            "pages",
            arrayOf("filename"),
            "illust_id=? AND saved=1",
            arrayOf(illustId),
            null,
            null,
            "page_index ASC"
        ).use { c ->
            while (c.moveToNext()) out += c.getString(0)
        }
        return out
    }

    fun upsertWork(
        illustId: String,
        artistId: String,
        title: String?,
        state: String,
        pageCount: Int
    ) {
        val values = ContentValues().apply {
            put("illust_id", illustId)
            put("artist_id", artistId)
            put("title", title)
            put("state", state)
            put("page_count", pageCount)
            put("updated_at", System.currentTimeMillis())
        }

        val updated = writableDatabase.update(
            "works",
            values,
            "illust_id=?",
            arrayOf(illustId)
        )
        if (updated == 0) {
            writableDatabase.insertOrThrow("works", null, values)
        }
    }

    fun setWorkState(
        illustId: String,
        state: String,
        bookmarkedMarked: Boolean? = null
    ) {
        val values = ContentValues().apply {
            put("state", state)
            put("updated_at", System.currentTimeMillis())
            if (bookmarkedMarked != null) {
                put("bookmark_marked", if (bookmarkedMarked) 1 else 0)
            }
        }
        writableDatabase.update(
            "works",
            values,
            "illust_id=?",
            arrayOf(illustId)
        )
        DownloadStateSignals.changed(signalContext)
    }

    fun isPageSaved(illustId: String, pageIndex: Int): Boolean {
        readableDatabase.query(
            "pages",
            arrayOf("saved"),
            "illust_id=? AND page_index=?",
            arrayOf(illustId, pageIndex.toString()),
            null,
            null,
            null
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) == 1
        }
    }

    fun markPageSaved(illustId: String, pageIndex: Int, filename: String) =
        recordPage(illustId,pageIndex,filename,true)

    fun markPagePending(illustId:String,pageIndex:Int,filename:String) =
        recordPage(illustId,pageIndex,filename,false)

    private fun recordPage(illustId:String,pageIndex:Int,filename:String,verified:Boolean) {
        val values = ContentValues().apply {
            put("illust_id", illustId)
            put("page_index", pageIndex)
            put("filename", filename)
            put("saved", if(verified)1 else 0)
        }
        writableDatabase.insertWithOnConflict(
            "pages",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        DownloadStateSignals.changed(signalContext)
    }
}
