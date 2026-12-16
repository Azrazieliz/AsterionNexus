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
    val lastError: String?,
    val pixivAccount: String = ""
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

class AppDb @JvmOverloads constructor(context: Context, private val pinnedAccount:String?=null) :
    SQLiteOpenHelper(context.applicationContext, "pixivdump.db", null, 10) {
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
        createAccountArtists(db)
        createArtistIndices(db)
        PixivBackfillPlan.schema(db)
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
        if(oldVersion<7){
            createAccountArtists(db)
            // Observed account membership is recoverable from exact import
            // receipts. Global historical flags/cursors are NOT transferable.
            db.execSQL("""INSERT OR IGNORE INTO pixiv_account_artists(owner,user_id,label,selected,live_enabled)
                SELECT r.owner,a.user_id,a.label,0,0 FROM pixiv_follow_seen s
                JOIN pixiv_follow_runs r ON r.run_id=s.run_id JOIN artists a ON a.user_id=s.user_id
                WHERE r.owner<>'' AND a.enabled=1 AND NOT EXISTS(
                    SELECT 1 FROM removed_sources m WHERE m.creator=a.user_id AND m.pixiv_account=r.owner)""")
            db.execSQL("""INSERT OR IGNORE INTO pixiv_account_artists(owner,user_id,label,selected,live_enabled)
                SELECT g.pixiv_account,a.user_id,a.label,0,0 FROM publication_grants g
                JOIN artists a ON a.user_id=g.creator WHERE g.pixiv_account<>'' AND a.enabled=1
                AND g.origin IN ('LIVE','SELECTED_LIVE','BACKFILL','SELECTED_BACKFILL') AND NOT EXISTS(
                    SELECT 1 FROM removed_sources m WHERE m.creator=a.user_id AND m.pixiv_account=g.pixiv_account)""")
            // Legacy bookmark flags and unattributed artists remain intact as
            // historical data; neither authorizes a different account.
        }
        if(oldVersion<8)PixivBackfillPlan.schema(db)
        if(oldVersion in 6..8){
            for(column in listOf("public_count","private_count","unique_count"))
                db.execSQL("ALTER TABLE pixiv_follow_runs ADD COLUMN "+column+" INTEGER NOT NULL DEFAULT 0")
            // One indexed migration, never repeated on every imported page.
            db.execSQL("""UPDATE pixiv_follow_runs SET
                public_count=(SELECT COUNT(*) FROM pixiv_follow_seen s WHERE s.run_id=pixiv_follow_runs.run_id AND visibility='show'),
                private_count=(SELECT COUNT(*) FROM pixiv_follow_seen s WHERE s.run_id=pixiv_follow_runs.run_id AND visibility='hide'),
                unique_count=(SELECT COUNT(DISTINCT user_id) FROM pixiv_follow_seen s WHERE s.run_id=pixiv_follow_runs.run_id)""")
        }
        if(oldVersion<9)createArtistIndices(db)
        if(oldVersion in 6..9)db.execSQL("ALTER TABLE pixiv_follow_runs ADD COLUMN last_problem TEXT")
    }
    private fun createArtistIndices(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS pixiv_artists_order ON pixiv_account_artists(owner,enabled,COALESCE(label,user_id) COLLATE NOCASE,user_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS pixiv_works_progress ON works(artist_id,state)")
    }
    private fun createAccountArtists(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_account_artists(
            owner TEXT NOT NULL,user_id TEXT NOT NULL,label TEXT,avatar_url TEXT,preview_json TEXT,
            enabled INTEGER NOT NULL DEFAULT 1,selected INTEGER NOT NULL DEFAULT 0,live_enabled INTEGER NOT NULL DEFAULT 0,
            live_cursor TEXT,archive_status TEXT NOT NULL DEFAULT 'NOT_STARTED',known_total INTEGER NOT NULL DEFAULT 0,
            last_sync_at INTEGER,last_error TEXT,PRIMARY KEY(owner,user_id)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS pixiv_account_artist_identity ON pixiv_account_artists(user_id)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_account_bookmarks(
            owner TEXT NOT NULL,illust_id TEXT NOT NULL,marked INTEGER NOT NULL,updated INTEGER NOT NULL,
            PRIMARY KEY(owner,illust_id)) WITHOUT ROWID""")
    }
    private val artistOwner:String by lazy {
        pinnedAccount?:SessionStore.verifiedAccount(signalContext)?.takeIf{it==currentPixivAccount()}.orEmpty()
    }
    private fun requireCurrentOwner(owner:String=artistOwner){
        check(owner.isNotBlank()&&currentPixivAccount()==owner&&
            SessionStore.verifiedAccount(signalContext)==owner){
            "Connect or restore the exact Pixiv account first"
        }
    }
    private fun updateArtistRow(values:ContentValues,userId:String){
        if(artistOwner.isNotBlank())writableDatabase.update("pixiv_account_artists",values,
            "owner=? AND user_id=?",arrayOf(artistOwner,userId))
    }
    fun setArtistSync(userId:String,enabled:Boolean){
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            requireCurrentOwner()
            check(db.update("pixiv_account_artists",ContentValues().apply{
                put("selected",if(enabled)1 else 0);put("live_enabled",if(enabled)1 else 0)
            },"owner=? AND user_id=?",arrayOf(artistOwner,userId))==1){"Artist is not followed by this account"}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Unattributed legacy rows are retained separately, not silently bound
     * to whichever account happens to log in after upgrade. */
    fun legacyUnassignedArtists():List<ArtistRecord> = readArtists(
        "SELECT user_id,label,NULL,NULL,0,0,NULL,archive_status,known_total,last_sync_at,last_error,'' FROM artists a "+
        "WHERE enabled=1 AND NOT EXISTS(SELECT 1 FROM pixiv_account_artists p WHERE p.user_id=a.user_id) "+
        "AND NOT EXISTS(SELECT 1 FROM removed_sources m WHERE m.creator=a.user_id) "+
        "ORDER BY COALESCE(label,user_id) COLLATE NOCASE,user_id",emptyArray())
    fun adoptLegacyArtist(userId:String){
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            requireCurrentOwner()
            val label=db.rawQuery("SELECT label FROM artists a WHERE user_id=? AND enabled=1 AND NOT EXISTS("+
                "SELECT 1 FROM pixiv_account_artists p WHERE p.user_id=a.user_id) AND NOT EXISTS("+
                "SELECT 1 FROM removed_sources m WHERE m.creator=a.user_id)",arrayOf(userId)).use{
                check(it.moveToFirst()){"Legacy subscription is no longer unassigned"};it.getString(0)
            }
            addArtist(userId,label=label,activate=false)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun createFollowingImport(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_follow_runs(
            run_id TEXT PRIMARY KEY, owner TEXT NOT NULL, state TEXT NOT NULL,
            visibility TEXT NOT NULL, next_offset INTEGER NOT NULL,
            declared_total INTEGER NOT NULL, last_offset INTEGER NOT NULL,
            last_digest TEXT NOT NULL, public_verified INTEGER NOT NULL,
            added INTEGER NOT NULL, updated INTEGER NOT NULL,
            public_count INTEGER NOT NULL DEFAULT 0,private_count INTEGER NOT NULL DEFAULT 0,
            unique_count INTEGER NOT NULL DEFAULT 0,last_problem TEXT)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS pixiv_follow_runs_owner ON pixiv_follow_runs(owner,updated DESC)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_follow_seen(
            run_id TEXT NOT NULL, visibility TEXT NOT NULL, user_id TEXT NOT NULL,
            PRIMARY KEY(run_id,visibility,user_id)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS pixiv_follow_seen_identity ON pixiv_follow_seen(run_id,user_id)")
    }

    internal data class FollowRun(val id:String,val owner:String,val state:String,
        val visibility:String,val offset:Int,val total:Int,val lastOffset:Int,
        val lastDigest:String,val publicVerified:Boolean,val added:Int,val observed:Int,
        val publicChanged:Boolean=false,val currentSeen:Int=0,val problem:PixivAccountIssue?=null)

    private fun followRun(db:SQLiteDatabase,id:String):FollowRun=
        db.rawQuery("""SELECT run_id,owner,state,visibility,next_offset,declared_total,
            last_offset,last_digest,public_verified,added,
            unique_count,CASE visibility WHEN 'show' THEN public_count ELSE private_count END,last_problem
            FROM pixiv_follow_runs r WHERE run_id=?""",arrayOf(id)).use{c->
            check(c.moveToFirst()){"Following import receipt missing"}
            FollowRun(c.getString(0),c.getString(1),c.getString(2),c.getString(3),
                c.getInt(4),c.getInt(5),c.getInt(6),c.getString(7),
                c.getInt(8)==1,c.getInt(9),c.getInt(10),c.getInt(8)<0,c.getInt(11),
                PixivAccountIssue.entries.firstOrNull{it.name==c.getString(12)})
        }

    internal fun beginFollowImport(owner:String):FollowRun{
        require(owner.matches(Regex("[0-9]+")))
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            requireCurrentOwner(owner)
            val retained=db.rawQuery("SELECT run_id FROM pixiv_follow_runs WHERE owner=? AND state='active' ORDER BY updated DESC LIMIT 1",arrayOf(owner))
                .use{if(it.moveToFirst())it.getString(0)else null}
            val id=retained?:java.util.UUID.randomUUID().toString().also{
                db.execSQL("""INSERT INTO pixiv_follow_runs(run_id,owner,state,visibility,next_offset,declared_total,
                    last_offset,last_digest,public_verified,added,updated) VALUES(?,?,'active','show',0,-1,-1,'',0,0,?)""",
                    arrayOf(it,owner,System.currentTimeMillis()))
            }
            val run=followRun(db,id)
            db.setTransactionSuccessful()
            return run
        }finally{db.endTransaction()}
    }

    internal fun latestFollowImport(owner:String):FollowRun?{
        requireCurrentOwner(owner)
        val db=readableDatabase
        val id=db.rawQuery("SELECT run_id FROM pixiv_follow_runs WHERE owner=? ORDER BY updated DESC,rowid DESC LIMIT 1",
            arrayOf(owner)).use{if(it.moveToFirst())it.getString(0) else null}?:return null
        return followRun(db,id).also{requireCurrentOwner(owner)}
    }

    /** Attach a fixed reason to this precise checkpoint, never an exception,
     * URL or new offset. A stale/other-account attempt cannot change it. */
    internal fun recordFollowingProblem(run:FollowRun,issue:PixivAccountIssue,guard:()->Unit):FollowRun?{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            guard()
            requireCurrentOwner(run.owner)
            if(run.state!="active"||followRun(db,run.id)!=run)return null
            check(db.update("pixiv_follow_runs",ContentValues().apply{
                put("last_problem",issue.name);put("updated",System.currentTimeMillis())
            },"run_id=? AND owner=? AND state='active'",arrayOf(run.id,run.owner))==1)
            guard()
            requireCurrentOwner(run.owner)
            return followRun(db,run.id).also{db.setTransactionSuccessful()}
        }finally{db.endTransaction()}
    }

    internal fun markFollowingChanged(run:FollowRun,guard:()->Unit):FollowRun{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            guard()
            requireCurrentOwner(run.owner)
            check(run.state=="active"&&followRun(db,run.id)==run){"Following checkpoint advanced during verification"}
            check(db.update("pixiv_follow_runs",ContentValues().apply{
                put("state","changed");putNull("last_problem");put("updated",System.currentTimeMillis())
            },"run_id=? AND owner=? AND state='active'",arrayOf(run.id,run.owner))==1)
            guard()
            requireCurrentOwner(run.owner)
            return followRun(db,run.id).also{db.setTransactionSuccessful()}
        }finally{db.endTransaction()}
    }

    /** Metadata observations are not authorization for new downloads. Existing
     * selected/live flags, cursors, and owner-removed records are preserved. */
    private fun mergeObservedFollow(db:SQLiteDatabase,owner:String,artist:PixivApi.UserProfile):Boolean{
        // This is a WITHOUT ROWID table. Android insert()'s last rowid
        // does not prove insertion; inspect identity inside the same writer.
        val inserted=db.rawQuery("""SELECT
            EXISTS(SELECT 1 FROM removed_sources WHERE creator=? AND pixiv_account=?),
            EXISTS(SELECT 1 FROM pixiv_account_artists WHERE owner=? AND user_id=?)""",
            arrayOf(artist.userId,owner,owner,artist.userId)).use{r->
            check(r.moveToFirst())
            if(r.getInt(0)!=0)return false
            r.getInt(1)==0
        }
        val preview=artist.previews.takeIf{it.isNotEmpty()}?.let(ArtworkPreviewCodec::encode)
        if(inserted)db.execSQL("""INSERT INTO pixiv_account_artists(owner,user_id,enabled,selected,live_enabled)
            VALUES(?,?,1,0,0)""",arrayOf(owner,artist.userId))
        val presentation=ContentValues().apply{
            if(artist.name.isNotBlank())put("label",artist.name)
            if(!artist.imageUrl.isNullOrBlank())put("avatar_url",artist.imageUrl)
            if(!preview.isNullOrBlank())put("preview_json",preview)
        }
        if(presentation.size()>0)db.update("pixiv_account_artists",presentation,"owner=? AND user_id=?",arrayOf(owner,artist.userId))
        return inserted
    }

    internal fun commitFollowingObservation(run:FollowRun,page:PixivApi.FollowPage,guard:()->Unit):FollowRun{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            guard()
            requireCurrentOwner(run.owner)
            check(followRun(db,run.id)==run&&run.state=="active"){"Following import checkpoint changed"}
            var added=run.added
            var newIds=0
            var observed=run.observed
            val artists=page.profiles.distinctBy{it.userId}
            for((i,artist) in artists.withIndex()){
                require(artist.userId.matches(Regex("[0-9]+"))){"Invalid followed account"}
                if(i%8==0)guard()
                val membership=db.rawQuery("SELECT visibility FROM pixiv_follow_seen WHERE run_id=? AND user_id=?",
                    arrayOf(run.id,artist.userId)).use{rows->buildSet{while(rows.moveToNext())add(rows.getString(0))}}
                if(run.visibility in membership)continue
                if(membership.isEmpty())observed=Math.addExact(observed,1)
                newIds++
                db.execSQL("INSERT INTO pixiv_follow_seen VALUES(?,?,?)",arrayOf(run.id,run.visibility,artist.userId))
                if(mergeObservedFollow(db,run.owner,artist))added=Math.addExact(added,1)
            }
            val unique=Math.addExact(run.currentSeen,newIds)
            val column=if(run.visibility=="show")"public_count" else "private_count"
            check(db.update("pixiv_follow_runs",ContentValues().apply{
                put(column,unique);put("unique_count",observed);putNull("last_problem")
            },"run_id=? AND owner=? AND state='active'",arrayOf(run.id,run.owner))==1)
            val step=PixivFollowImport.step(run.offset,run.total,page.total,page.profiles.size,newIds,unique)
            if(step.terminal){
                // Verify actual membership at each boundary. Counted
                // cursors alone never establish a complete import.
                db.rawQuery("""SELECT COUNT(DISTINCT user_id),
                    COALESCE(SUM(CASE WHEN visibility=? THEN 1 ELSE 0 END),0)
                    FROM pixiv_follow_seen WHERE run_id=?""",arrayOf(run.visibility,run.id)).use{evidence->
                    check(evidence.moveToFirst()&&evidence.getLong(0)==observed.toLong()&&
                        evidence.getLong(1)==unique.toLong()){"Following receipt extent changed"}
                }
            }
            val next=step.next
            val total=step.total
            if(step.terminal&&run.visibility=="show"){
                // Preserve public drift separately from unknown count and
                // continue with private follows rather than dropping them.
                val evidence=if(step.changed)-1 else if(total>=0)1 else 0
                db.execSQL("""UPDATE pixiv_follow_runs SET visibility='hide',next_offset=0,
                    declared_total=-1,last_offset=-1,last_digest='',public_verified=?,added=?,updated=? WHERE run_id=?""",
                    arrayOf(evidence,added,System.currentTimeMillis(),run.id))
            }else{
                val moved=step.terminal&&run.visibility=="hide"&&db.rawQuery(
                    """SELECT 1 FROM pixiv_follow_seen p JOIN pixiv_follow_seen h
                        ON p.run_id=h.run_id AND p.user_id=h.user_id
                        WHERE p.run_id=? AND p.visibility='show' AND h.visibility='hide' LIMIT 1""",
                    arrayOf(run.id)).use{it.moveToFirst()}
                val state=when{
                    !step.terminal->"active"
                    step.changed||run.publicChanged||moved->"changed"
                    total>=0&&run.publicVerified->"complete"
                    else->"unconfirmed"
                }
                db.execSQL("""UPDATE pixiv_follow_runs SET state=?,next_offset=?,declared_total=?,
                    last_offset=?,last_digest=?,added=?,updated=? WHERE run_id=?""",
                    arrayOf(state,next,total,run.offset,PixivFollowImport.digest(page),added,System.currentTimeMillis(),run.id))
            }
            guard()
            requireCurrentOwner(run.owner)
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
    internal fun accountPublicationSetting(owner:String,name:String):Boolean{
        require(name in setOf("automatic","feed"))
        return owner.isNotBlank()&&SessionStore.verifiedAccount(signalContext)==owner&&
            currentPixivAccount()==owner&&setting("authorized","0")=="1"&&setting("$name:$owner","0")=="1"
    }
    internal fun sourceAllowed(grant:PixivSourceGrant):Boolean{
        if(!AppPower.enabled(signalContext))return false
        val account=currentPixivAccount()
        val authorized=grant.pixivAccount.isNotBlank()&&account==grant.pixivAccount&&
            setting("authorized",if(SessionStore.isLoggedIn(signalContext))"1" else "0")=="1"&&
            SessionStore.verifiedAccount(signalContext)==account
        val artist=readableDatabase.rawQuery("SELECT selected,live_enabled FROM pixiv_account_artists WHERE owner=? AND user_id=? AND enabled=1",arrayOf(grant.pixivAccount,grant.creator)).use{
            if(it.moveToFirst())(it.getInt(0)==1) to (it.getInt(1)==1) else null
        }
        val removed=readableDatabase.rawQuery("SELECT 1 FROM removed_sources WHERE creator=? AND pixiv_account=?",arrayOf(grant.creator,grant.pixivAccount)).use{it.moveToFirst()}
        return PixivSourcePolicy.allows(grant.origin,authorized,grant.automatic,
            setting("automatic:"+grant.pixivAccount,"0")=="1",
            artist!=null,artist?.first==true,artist?.second==true,removed,
            setting("feed:"+grant.pixivAccount,"0")=="1")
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
        previewJson: String? = null,
        activate:Boolean=true
    ) {
        require(userId.matches(Regex("[0-9]+")))
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            requireCurrentOwner()
            val values=ContentValues().apply{
                put("owner",artistOwner);put("user_id",userId);put("label",label)
                put("enabled",1);put("selected",if(activate)1 else 0);put("live_enabled",if(activate)1 else 0)
                put("live_cursor",liveCursor);put("avatar_url",avatarUrl);put("preview_json",previewJson)
            }
            db.insertWithOnConflict("pixiv_account_artists",null,values,SQLiteDatabase.CONFLICT_IGNORE)
            db.delete("removed_sources","creator=? AND pixiv_account=?",arrayOf(userId,artistOwner))
            // A preview or a repeated follow must never advance the
            // existing live frontier. Only a newly inserted row can seed it.
            updateArtistIdentity(userId,label,null,avatarUrl,previewJson)
            requireCurrentOwner()
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Import only this verified page. Existing artist settings, archive
     * cursors and previously acquired originals are retained. */
    fun mergeFollowedArtists(page:List<PixivApi.UserProfile>){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val owner=artistOwner
            requireCurrentOwner(owner)
            page.forEach{artist->mergeObservedFollow(db,owner,artist)}
            requireCurrentOwner(owner)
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
            updateArtistRow(values,userId)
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
            updateArtistRow(values,userId)
        }
    }

    fun removeArtist(userId: String) {
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            requireCurrentOwner()
            db.insertWithOnConflict("removed_sources",null,ContentValues().apply{
                put("creator",userId);put("pixiv_account",artistOwner)
            },SQLiteDatabase.CONFLICT_IGNORE)
            db.delete("pixiv_account_artists","owner=? AND user_id=?",arrayOf(artistOwner,userId))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    fun setArtistSelected(userId: String, selected: Boolean) {
        requireCurrentOwner()
        updateArtistRow(ContentValues().apply{put("selected",if(selected)1 else 0)},userId)
    }

    fun setAllSelected(selected: Boolean) {
        requireCurrentOwner()
        writableDatabase.update("pixiv_account_artists",ContentValues().apply{put("selected",if(selected)1 else 0)},
            "owner=? AND enabled=1",arrayOf(artistOwner))
    }

    fun setAllLiveEnabled(enabled:Boolean) {
        requireCurrentOwner()
        writableDatabase.update("pixiv_account_artists",ContentValues().apply{put("live_enabled",if(enabled)1 else 0)},
            "owner=? AND enabled=1",arrayOf(artistOwner))
    }
    fun setArtistLiveEnabled(userId: String, enabled: Boolean) {
        requireCurrentOwner()
        updateArtistRow(ContentValues().apply{put("live_enabled",if(enabled)1 else 0)},userId)
    }

    fun setLiveCursor(userId: String, illustId: String?) {
        updateArtistRow(ContentValues().apply{
            if(illustId==null)putNull("live_cursor") else put("live_cursor",illustId)
            put("last_sync_at",System.currentTimeMillis())
        },userId)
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
        updateArtistRow(values,userId)
    }

    fun setArtistError(userId: String, message: String?) {
        val values = ContentValues().apply {
            if (message == null) putNull("last_error") else put("last_error", message.take(400))
            put("last_sync_at", System.currentTimeMillis())
        }
        updateArtistRow(values,userId)
    }

    fun markArtistChecked(userId: String) {
        updateArtistRow(ContentValues().apply{put("last_sync_at",System.currentTimeMillis());putNull("last_error")},userId)
    }

    fun listArtists(): List<ArtistRecord> = listArtistsWhere("enabled=1")

    fun listSelectedArtists(): List<ArtistRecord> =
        listArtistsWhere("enabled=1 AND selected=1")

    fun listLiveArtists(): List<ArtistRecord> =
        listArtistsWhere("enabled=1 AND live_enabled=1")

    fun listSelectedLiveArtists(): List<ArtistRecord> =
        listArtistsWhere("enabled=1 AND selected=1 AND live_enabled=1")

    fun artist(userId: String): ArtistRecord? =
        listArtistsWhere("enabled=1 AND user_id=?","1",arrayOf(userId)).firstOrNull()

    fun clearArtistError(userId: String) {
        updateArtistRow(ContentValues().apply{putNull("last_error")},userId)
    }

    fun clearTransientNetworkErrors() {
        writableDatabase.execSQL(
            """UPDATE pixiv_account_artists SET last_error=NULL
               WHERE owner=? AND (last_error LIKE '%Unable to resolve host%'
                  OR last_error LIKE '%Network is unreachable%'
                  OR last_error LIKE '%failed to connect%')""",arrayOf(artistOwner)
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
            val counts=db.rawQuery("SELECT COUNT(*),COALESCE(SUM(CASE WHEN selected=1 THEN 1 ELSE 0 END),0) FROM pixiv_account_artists WHERE owner=? AND enabled=1",arrayOf(artistOwner)).use{c->
                check(c.moveToFirst());c.getInt(0) to c.getInt(1)
            }
            val page=requestedPage.coerceIn(0,((counts.first-1).coerceAtLeast(0))/size)
            val rows=listArtistsWhere("enabled=1","${page*size},$size")
            db.setTransactionSuccessful()
            return ArtistPage(rows,counts.first,counts.second,page,size)
        }finally{db.endTransaction()}
    }

    private fun listArtistsWhere(selection:String,limit:String?=null,args:Array<String> = emptyArray()):List<ArtistRecord> =
        readArtists("SELECT user_id,label,avatar_url,preview_json,selected,live_enabled,live_cursor,"+
            "archive_status,known_total,last_sync_at,last_error,owner FROM pixiv_account_artists WHERE owner=? AND ("+
            selection+") ORDER BY COALESCE(label,user_id) COLLATE NOCASE,user_id"+(limit?.let{" LIMIT "+it}?:""),
            arrayOf(artistOwner)+args)
    /** Directory search visits only identity metadata. Retained previews,
     * avatars and live cursors are not loaded outside the visible window. */
    internal fun visitArtistDirectory(visit:(ArtistRecord)->Unit){
        if(artistOwner.isNotBlank()){
            requireCurrentOwner()
            readArtists("""SELECT user_id,label,NULL,NULL,selected,live_enabled,NULL,archive_status,
                known_total,last_sync_at,last_error,owner FROM pixiv_account_artists
                WHERE owner=? AND enabled=1""",arrayOf(artistOwner),visit)
            requireCurrentOwner()
        }
        readArtists("""SELECT user_id,label,NULL,NULL,0,0,NULL,archive_status,known_total,last_sync_at,last_error,''
            FROM artists a WHERE enabled=1 AND NOT EXISTS(SELECT 1 FROM pixiv_account_artists p WHERE p.user_id=a.user_id)
            AND NOT EXISTS(SELECT 1 FROM removed_sources m WHERE m.creator=a.user_id)""",emptyArray(),visit)
    }
    private fun readArtists(sql:String,args:Array<String>,visit:((ArtistRecord)->Unit)?=null):List<ArtistRecord>{
        val out=mutableListOf<ArtistRecord>()
        readableDatabase.rawQuery(sql,args).use{c->
            while (c.moveToNext()) {
                val row=ArtistRecord(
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
                    lastError = c.getString(10),
                    pixivAccount = c.getString(11)
                )
                if(visit==null)out+=row else visit(row)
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

    fun isWorkDoneAndBookmarked(illustId:String):Boolean=
        isWorkBookmarked(illustId)&&readableDatabase.rawQuery("SELECT state FROM works WHERE illust_id=?",arrayOf(illustId))
            .use{it.moveToFirst()&&it.getString(0)=="DONE"}
    internal fun isWorkBookmarked(illustId:String):Boolean=artistOwner.isNotBlank()&&readableDatabase.rawQuery(
        "SELECT marked FROM pixiv_account_bookmarks WHERE owner=? AND illust_id=?",arrayOf(artistOwner,illustId)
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
            // The legacy global bookmark field is historical only.
        }
        val database=writableDatabase
        database.beginTransactionNonExclusive()
        try{
            database.update("works",values,"illust_id=?",arrayOf(illustId))
            if(bookmarkedMarked!=null&&artistOwner.isNotBlank()){
                database.insertWithOnConflict("pixiv_account_bookmarks",null,ContentValues().apply{
                    put("owner",artistOwner);put("illust_id",illustId)
                    put("marked",if(bookmarkedMarked)1 else 0);put("updated",System.currentTimeMillis())
                },SQLiteDatabase.CONFLICT_REPLACE)
            }
            database.setTransactionSuccessful()
        }finally{database.endTransaction()}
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
