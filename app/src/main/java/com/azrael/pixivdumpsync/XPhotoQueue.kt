package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.asterion.nexus.NexusSavedOriginal
import java.net.URI

data class XSourceRecord(
    val url:String,val handle:String,val cursor:String?,val enabled:Boolean,
    val state:String,val error:String?,val updated:Long,
    val liveEnabled:Boolean=true,val backfillEnabled:Boolean=true,
    val historyComplete:Boolean=false,val userId:String?=null
)
data class XPhotoTask(val id:Long,val source:String,val photo:String,val state:String,
    val saved:String?,val attempts:Int,val error:String?,val updated:Long=0L,
    val publicationScope:String?=null)

internal data class XFollowedIdentity(val id:String,val handle:String)
internal data class XRetainedFollowingAccount(val id:String,val handle:String,val observed:Int,val total:Int?,
    val complete:Boolean,val inProgress:Boolean)
internal data class XRetainedFollowingMember(val account:String,val userId:String,val observedHandle:String,
    val localSource:XSourceRecord?,val observation:String)
internal data class XRetainedFollowingSnapshot(val account:XRetainedFollowingAccount,val members:List<XRetainedFollowingMember>)
internal data class XFollowingPageReceipt(val count:Int,val added:Int,val next:String,val total:Int?,
    val exhausted:Boolean,val complete:Boolean)

class XPhotoQueue internal constructor(private val context:Context,private val captureOwner:()->String?):SQLiteOpenHelper(context,"asterion_x_photos.sqlite",null,14) {
    constructor(context:Context):this(context,XCaptureSelection::currentOwner)
    private fun indexTransfers(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS x_photo_source_queue ON photos(source,status,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS x_photo_publication ON photos(saved_uri,publication_scope,status,id)")
    }
    private fun createCaptureGrants(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS x_capture_grants(
            photo_id INTEGER NOT NULL, owner TEXT NOT NULL, route TEXT NOT NULL,
            post_url TEXT NOT NULL, observed_at INTEGER NOT NULL,
            PRIMARY KEY(photo_id,owner,route,post_url)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS x_capture_owner ON x_capture_grants(owner,photo_id)")
    }
    private fun createFollowingJournal(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS x_sources_handle_lookup ON sources(lower(handle))")
        db.execSQL("""CREATE TABLE IF NOT EXISTS following_import(
            account TEXT PRIMARY KEY, owner TEXT NOT NULL, first_digest TEXT NOT NULL,
            next_cursor TEXT NOT NULL, declared_total INTEGER, observed INTEGER NOT NULL,
            newly_added INTEGER NOT NULL,revision TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS following_seen(
            account TEXT NOT NULL, user_id TEXT NOT NULL, handle TEXT NOT NULL,
            PRIMARY KEY(account,user_id)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS x_following_seen_handle ON following_seen(account,lower(handle))")
        db.execSQL("""CREATE TABLE IF NOT EXISTS following_cursors(
            account TEXT NOT NULL, cursor TEXT NOT NULL,
            PRIMARY KEY(account,cursor)) WITHOUT ROWID""")
    }
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE sources(
            url TEXT PRIMARY KEY, handle TEXT, cursor TEXT,
            state TEXT NOT NULL DEFAULT 'queued', last_error TEXT,
            updated INTEGER NOT NULL DEFAULT 0,
            live_enabled INTEGER NOT NULL DEFAULT 1,
            backfill_enabled INTEGER NOT NULL DEFAULT 1,
            history_complete INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE photos(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            source TEXT NOT NULL, post_id TEXT NOT NULL,
            photo_url TEXT NOT NULL UNIQUE,
            status TEXT NOT NULL DEFAULT 'queued',
            saved_uri TEXT, publication_scope TEXT, publication_modes INTEGER NOT NULL DEFAULT 3, acquisition_modes INTEGER NOT NULL DEFAULT 0, automatic INTEGER NOT NULL DEFAULT 1, attempts INTEGER NOT NULL DEFAULT 0,
            error TEXT, updated INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX photo_queue_idx ON photos(status,id)")
        indexTransfers(db)
        createFollowingJournal(db)
        createFollowingReceipts(db)
        XFollowIdentityStore.schema(db)
        createCaptureGrants(db)
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<2){
            db.execSQL("ALTER TABLE sources ADD COLUMN live_enabled INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE sources ADD COLUMN backfill_enabled INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE sources ADD COLUMN history_complete INTEGER NOT NULL DEFAULT 0")
        }
        if(oldVersion<4)db.execSQL("ALTER TABLE photos ADD COLUMN publication_scope TEXT")
        if(oldVersion<5)db.execSQL("ALTER TABLE photos ADD COLUMN acquisition_modes INTEGER NOT NULL DEFAULT 0")
        if(oldVersion<6)db.execSQL("ALTER TABLE photos ADD COLUMN automatic INTEGER NOT NULL DEFAULT 1")
        if(oldVersion<8)createFollowingJournal(db)
        if(oldVersion<9)createFollowingReceipts(db)
        if(oldVersion in 8..11){
            db.execSQL("ALTER TABLE following_import ADD COLUMN revision TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE following_import SET revision=lower(hex(randomblob(16)))")
        }
        if(oldVersion<12)XFollowIdentityStore.schema(db)
        if(oldVersion<10)XFollowIdentityStore.recoverLegacy(db)
        if(oldVersion<11)createCaptureGrants(db)
        if(oldVersion<13)db.execSQL("ALTER TABLE photos ADD COLUMN publication_modes INTEGER NOT NULL DEFAULT 3")
        if(oldVersion<14)indexTransfers(db)
        if(oldVersion<3){
            // Owner-confirmed false-positive X import from the previous
            // recommendations-blind importer. Preserve completed originals,
            // halt pending tasks, then remove this un-followed subscription.
            db.execSQL("""UPDATE photos SET status='paused',
                error='Incorrect X following import removed'
                WHERE lower(source) IN
                  (SELECT lower(url) FROM sources WHERE lower(handle)='bcgame')
                  AND status NOT IN ('done','paused')""")
            db.execSQL("DELETE FROM sources WHERE lower(handle)='bcgame'")
        }
    }
    private fun createFollowingReceipts(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS following_receipts(
            receipt_id TEXT PRIMARY KEY,account TEXT NOT NULL,owner TEXT NOT NULL,
            first_digest TEXT NOT NULL,declared_total INTEGER,observed INTEGER NOT NULL,
            newly_added INTEGER NOT NULL,confirmed INTEGER NOT NULL,created_at INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS following_receipt_members(
            receipt_id TEXT NOT NULL,user_id TEXT NOT NULL,handle TEXT NOT NULL,
            PRIMARY KEY(receipt_id,user_id)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS following_receipts_account ON following_receipts(account,created_at DESC)")
    }
    fun addSource(value:String):Boolean=addSource(value,true)
    fun addPausedSource(value:String):Boolean=addSource(value,false)

    private fun addSource(value:String,activate:Boolean):Boolean {
        val profile=XProfileUrlPolicy.parse(value)?:return false
        // Old owner subscriptions can use twitter.com or mixed-case URLs.
        // Never add the same handle a second time under a new hostname;
        // don't migrate existing records or disturb their saved cursors.
        val already=readableDatabase.rawQuery(
            "SELECT 1 FROM sources WHERE lower(handle)=? LIMIT 1",
            arrayOf(profile.handle)).use{it.moveToFirst()}
        if(already||XFollowIdentityStore.identity(readableDatabase,profile.canonical)!=null)return false
        val row=ContentValues().apply{
            put("url",profile.canonical)
            put("handle",profile.handle)
            if(!activate){put("state","disabled");put("live_enabled",0);put("backfill_enabled",0)}
            put("updated",System.currentTimeMillis())
        }
        return writableDatabase.insertWithOnConflict(
            "sources",null,row,SQLiteDatabase.CONFLICT_IGNORE)>0
    }
    /** A profile selection may enable one mode, not every mode that was
     * set before its master switch was turned off. Keep prior history and
     * never remap an old URL under a changed publisher handle. */
    internal fun retainVerifiedProfile(profile:XProfileUrlPolicy.Profile,observed:XFollowedIdentity,
                                       live:Boolean,history:Boolean):String{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        val url:String
        try{
            url=XFollowIdentityStore.retainPublic(db,profile,observed)
            if(live||history){
                val disabled=db.rawQuery("SELECT state FROM sources WHERE url=?",arrayOf(url)).use{c->
                    check(c.moveToFirst());c.getString(0)=="disabled"
                }
                check(db.update("sources",ContentValues().apply{
                    if(live||disabled)put("live_enabled",if(live)1 else 0)
                    if(history||disabled)put("backfill_enabled",if(history)1 else 0)
                    if(history)put("history_complete",0)
                    put("state","queued");putNull("last_error")
                    put("updated",System.currentTimeMillis())
                },"url=? AND lower(handle)=?",arrayOf(url,profile.handle))==1)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(live)context.getSharedPreferences("asterion_x_live",0).edit().putBoolean(url,true).apply()
        return url
    }

    /** Commit one authorized Following page atomically. Preserve the settings
     * and cursors of existing subscriptions and never remove them on import. */
    fun mergeFollowedPage(handles:Collection<String>):Int{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val count=handles.distinctBy{it.lowercase(java.util.Locale.ROOT)}
                .count{addSource("https://x.com/"+it,false)}
            db.setTransactionSuccessful()
            return count
        }finally{db.endTransaction()}
    }
    private data class FollowingState(val owner:String,val first:String,val next:String,val total:Int?,
        val observed:Int,val added:Int)
    private fun followingState(db:SQLiteDatabase,account:String):FollowingState?=
        db.rawQuery("SELECT owner,first_digest,next_cursor,declared_total,"+
            "(SELECT COUNT(*) FROM following_seen WHERE account=following_import.account),newly_added "+
            "FROM following_import WHERE account=?",
            arrayOf(account)).use{c->if(!c.moveToFirst())null else FollowingState(c.getString(0),c.getString(1),
                c.getString(2),if(c.isNull(3))null else c.getInt(3),c.getInt(4),c.getInt(5))}
    private fun clearFollowingJournal(db:SQLiteDatabase,account:String){
        for(table in listOf("following_seen","following_cursors","following_import"))
            db.delete(table,"account=?",arrayOf(account))
    }
    private fun retainFollowingReceipt(db:SQLiteDatabase,account:String,owner:String,digest:String,
                                       total:Int?,observed:Int,added:Int,complete:Boolean){
        val actual=android.database.DatabaseUtils.longForQuery(db,
            "SELECT COUNT(*) FROM following_seen WHERE account=?",arrayOf(account))
        check(actual==observed.toLong()){"Following receipt does not match retained member extent"}
        val receiptId=java.util.UUID.randomUUID().toString()
        db.execSQL("INSERT INTO following_receipts VALUES(?,?,?,?,?,?,?,?,?)",
            arrayOf(receiptId,account,owner,digest,total,observed,added,if(complete)1 else 0,System.currentTimeMillis()))
        db.execSQL("INSERT INTO following_receipt_members SELECT ?,user_id,handle FROM following_seen WHERE account=?",
            arrayOf(receiptId,account))
    }

    /** The actual subscriptions, numeric identity observations, consumed
     * cursor and next cursor commit together. No full seen-list serialization
     * per page and no unbounded in-memory accumulated handle set. */
    internal fun commitFollowingPage(account:String,owner:String,firstDigest:String,cursor:String,
        users:List<XFollowedIdentity>,next:String,terminal:Boolean,total:Int?,
        current:()->Unit={}):XFollowingPageReceipt{
        current()
        require(XFollowIdentityStore.validId(account)&&XFollowingImportPolicy.isFollowedAccount(owner,true))
        require(firstDigest.matches(Regex("[0-9a-f]{64}"))&&cursor.length<=8192&&next.length<=8192)
        require(users.size<=2048&&users.map{it.id}.distinct().size==users.size&&
            users.map{it.handle.lowercase(java.util.Locale.ROOT)}.distinct().size==users.size&&users.all{
            XFollowIdentityStore.validId(it.id)&&it.id!=account&&!it.handle.equals(owner,true)&&
                XFollowingImportPolicy.isFollowedAccount(it.handle,true)
        })
        require(total==null||total>=0)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            current()
            val old=followingState(db,account)
            if(cursor.isEmpty()&&old!=null&&old.owner.equals(owner,true)&&old.first==firstDigest&&
                old.next.isNotEmpty()){
                // The first page revalidates the exact previously retained
                // request. Its continuation was already committed atomically.
                require(old.total==null||total==null||old.total==total){"Following count changed; reopen the authenticated list"}
                if(old.total==null&&total!=null){
                    require(old.observed<=total){"Following count smaller than the retained observation"}
                    db.execSQL("UPDATE following_import SET declared_total=? WHERE account=?",arrayOf(total,account))
                }
                val receipt=XFollowingPageReceipt(old.observed,old.added,old.next,old.total?:total,false,false)
                current()
                db.setTransactionSuccessful()
                return receipt
            }
            if(cursor.isEmpty()){
                // An opaque first-page cursor can expire or the account list
                // can change. Preserve the interrupted observation as an
                // incomplete historical receipt before starting its successor.
                if(old!=null)retainFollowingReceipt(db,account,old.owner,old.first,old.total,old.observed,old.added,false)
                clearFollowingJournal(db,account)
            }else require(old!=null&&old.owner.equals(owner,true)&&old.first==firstDigest&&old.next==cursor){
                "Following continuation no longer matches the retained import"
            }
            val prior=if(cursor.isEmpty())null else old
            val known=prior?.total?:total
            require(prior?.total==null||total==null||prior.total==total){"Following count changed; reopen the authenticated list"}
            if(!terminal){
                require(next.isNotEmpty()&&next!=cursor){"Following continuation did not advance"}
                val repeated=db.rawQuery("SELECT 1 FROM following_cursors WHERE account=? AND cursor=?",
                    arrayOf(account,next)).use{it.moveToFirst()}
                require(!repeated){"Following continuation repeated a retained page"}
            }
            var observed=prior?.observed?:0
            var added=prior?.added?:0
            for(user in users){
                current()
                // WITHOUT ROWID tables do not report the inserted identity
                // through SQLite's last_insert_rowid(). Test membership under
                // the same writer transaction and count only actual new IDs.
                val existing=db.rawQuery("SELECT handle FROM following_seen WHERE account=? AND user_id=?",
                    arrayOf(account,user.id)).use{if(it.moveToFirst())it.getString(0)else null}
                val conflicting=db.rawQuery("SELECT 1 FROM following_seen WHERE account=? AND lower(handle)=? AND user_id<>? LIMIT 1",
                    arrayOf(account,user.handle.lowercase(java.util.Locale.ROOT),user.id)).use{it.moveToFirst()}
                require(!conflicting){"Following identity changed during import; reopen the authenticated list"}
                if(existing==null){
                    db.execSQL("INSERT INTO following_seen(account,user_id,handle) VALUES(?,?,?)",
                        arrayOf(account,user.id,user.handle))
                    observed=Math.addExact(observed,1)
                }else if(!existing.equals(user.handle,true)){
                    // A handle change is not authority to replace another
                    // retained subscription or move its history. Restart the
                    // observed enumeration and keep the existing follows.
                    throw IllegalStateException("Following account changed its handle; reopen the authenticated list")
                }
                if(XFollowIdentityStore.importObserved(db,user))added=Math.addExact(added,1)
            }
            if(cursor.isNotEmpty()){
                db.insertOrThrow("following_cursors",null,ContentValues().apply{put("account",account);put("cursor",cursor)})
            }
            require(known==null||observed<=known){"Following list exceeds its declared count; reopen the authenticated list"}
            val complete=terminal&&known!=null&&observed==known
            if(terminal){
                // Keep terminal observations, including unconfirmed extents.
                // The next explicit import creates a new enumeration, not a
                // deletion or reassignment of previously observed identities.
                retainFollowingReceipt(db,account,owner,firstDigest,known,observed,added,complete)
                clearFollowingJournal(db,account)
            }else{
                val state=ContentValues().apply{
                    put("account",account);put("owner",owner);put("first_digest",firstDigest)
                    put("next_cursor",if(terminal)"" else next)
                    if(known==null)putNull("declared_total")else put("declared_total",known)
                    put("observed",observed);put("newly_added",added)
                    put("revision",java.util.UUID.randomUUID().toString())
                }
                check(db.insertWithOnConflict("following_import",null,state,SQLiteDatabase.CONFLICT_REPLACE)>=0){
                    "Unable to retain Following continuation"
                }
            }
            current()
            db.setTransactionSuccessful()
            return XFollowingPageReceipt(observed,added,if(terminal)"" else next,known,terminal,complete)
        }finally{db.endTransaction()}
    }
    /** Account Following is an authenticated observation, not the global
     * device's public X photo watch list. Never claim these receipts identify
     * the currently signed-in WebView session or authorize a transfer. */
    private data class RetainedSelection(val account:XRetainedFollowingAccount,val receipt:String?,val revision:String)
    private fun retainedSelection(db:SQLiteDatabase,account:String):RetainedSelection?{
        val active=db.rawQuery("SELECT owner,observed,declared_total,revision FROM following_import WHERE account=?",arrayOf(account)).use{r->
            if(r.moveToFirst())RetainedSelection(XRetainedFollowingAccount(account,r.getString(0),r.getInt(1),
                if(r.isNull(2))null else r.getInt(2),false,true),null,"active:"+r.getString(3))else null
        }
        if(active!=null)return active
        return db.rawQuery("SELECT receipt_id,owner,observed,declared_total,confirmed FROM following_receipts WHERE account=? ORDER BY rowid DESC LIMIT 1",
            arrayOf(account)).use{r->if(r.moveToFirst())RetainedSelection(XRetainedFollowingAccount(account,r.getString(1),r.getInt(2),
                if(r.isNull(3))null else r.getInt(3),r.getInt(4)==1,false),r.getString(0),"saved:"+r.getString(0))else null}
    }
    internal fun retainedFollowingAccounts():List<XRetainedFollowingAccount>{
        val db=readableDatabase;db.beginTransactionNonExclusive()
        try{
            val ids=db.rawQuery("SELECT account FROM following_import UNION SELECT account FROM following_receipts",null).use{r->
                buildList{while(r.moveToNext())add(r.getString(0))}
            }
            val result=ids.mapNotNull{retainedSelection(db,it)?.account}.sortedWith(compareBy({it.handle.lowercase(java.util.Locale.ROOT)},{it.id}))
            db.setTransactionSuccessful();return result
        }finally{db.endTransaction()}
    }
    internal fun retainedFollowingSnapshot(account:String):XRetainedFollowingSnapshot?{
        val members=mutableListOf<XRetainedFollowingMember>()
        val selected=visitRetainedFollowing(account){members+=it}?:return null
        return XRetainedFollowingSnapshot(selected,
            members.sortedWith(compareBy({it.observedHandle.lowercase(java.util.Locale.ROOT)},{it.userId})))
    }

    /** No long-lived writer lock during directory reads. A page committed
     * during enumeration changes the revision; the caller discards that
     * provider window rather than mixing observations across imports. */
    internal fun visitRetainedFollowing(account:String,visit:(XRetainedFollowingMember)->Unit):XRetainedFollowingAccount?{
        val db=readableDatabase
        val selected=retainedSelection(db,account)?:return null
        val table=if(selected.receipt==null)"following_seen" else "following_receipt_members"
        val key=if(selected.receipt==null)"account" else "receipt_id"
        val sql="""SELECT m.user_id,m.handle,s.url,s.handle,s.cursor,s.state,s.last_error,s.updated,
            s.live_enabled,s.backfill_enabled,s.history_complete
            FROM $table m LEFT JOIN sources s ON s.url=(
                SELECT b.source FROM x_source_identity b JOIN sources a ON a.url=b.source
                WHERE b.user_id=m.user_id ORDER BY b.bound_at,b.source LIMIT 1)
            WHERE m.$key=? AND m.user_id>? ORDER BY m.user_id LIMIT 96"""
        var after=""
        var count=0
        while(true){
            var read=0
            db.rawQuery(sql,arrayOf(selected.receipt?:account,after)).use{r->
                while(r.moveToNext()){
                    read++;count++;after=r.getString(0)
                    val local=if(r.isNull(2))null else XSourceRecord(r.getString(2),r.getString(3).orEmpty(),r.getString(4),
                        r.getString(5)!="disabled",r.getString(5),r.getString(6),r.getLong(7),r.getInt(8)==1,r.getInt(9)==1,r.getInt(10)==1,after)
                    visit(XRetainedFollowingMember(account,after,r.getString(1),local,selected.revision))
                }
            }
            if(read<96)break
        }
        check(count==selected.account.observed&&retainedSelection(db,account)==selected){
            "Following observation changed. Refresh to see the new page."
        }
        return selected.account
    }
    /** Explicitly prepare a local, paused PUBLIC watch from a retained
     * numeric identity; never reuse an account's following as authorization. */
    internal fun preparePublicWatch(member:XRetainedFollowingMember):String{
        val account=member.account
        val userId=member.userId
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            val selected=retainedSelection(db,account)?:error("Following account observation unavailable")
            check(selected.revision==member.observation){"Following list changed. Review this account again."}
            val table=if(selected.receipt==null)"following_seen" else "following_receipt_members"
            val key=if(selected.receipt==null)"account" else "receipt_id"
            val handle=db.rawQuery("SELECT handle FROM $table WHERE $key=? AND user_id=?",arrayOf(selected.receipt?:account,userId)).use{r->
                check(r.moveToFirst()){"This identity is not in the selected retained account observation"};r.getString(0)
            }
            check(handle==member.observedHandle){"Following identity changed"}
            fun linked()=db.rawQuery("SELECT b.source FROM x_source_identity b JOIN sources s ON s.url=b.source WHERE b.user_id=? ORDER BY b.bound_at,b.source LIMIT 1",arrayOf(userId)).use{r->
                if(r.moveToFirst())r.getString(0)else null
            }
            val existing=linked()
            check(existing==member.localSource?.url){"Public tracking changed. Check this account again."}
            // Opening an existing watch may not relabel it from an older
            // account's historical Following observation.
            if(existing==null)XFollowIdentityStore.importObserved(db,XFollowedIdentity(userId,handle),restoreRemoved=true)
            val source=existing?:checkNotNull(linked())
            db.setTransactionSuccessful();return source
        }finally{db.endTransaction()}
    }
    /** Read one bounded keyset at a time; scheduled passes and exact
     * profile actions never inflate every retained cursor on the phone. */
    internal fun visitSources(after:String="",target:String?=null,visit:(XSourceRecord)->Boolean){
        val sql="""SELECT s.url,s.handle,s.cursor,s.state,s.last_error,s.updated,s.live_enabled,
            s.backfill_enabled,s.history_complete,b.user_id FROM sources s
            LEFT JOIN x_source_identity b ON b.source=s.url WHERE """+
            (if(target==null)"s.url>?" else "s.url=?")+" ORDER BY s.url LIMIT 64"
        var cursor=after
        while(true){
            var count=0
            readableDatabase.rawQuery(sql,arrayOf(target?:cursor)).use{c->
                while(c.moveToNext()){
                    val state=c.getString(3)
                    cursor=c.getString(0)
                    count++
                    if(!visit(XSourceRecord(cursor,c.getString(1).orEmpty(),c.getString(2),
                        state!="disabled",state,c.getString(4),c.getLong(5),
                        c.getInt(6)==1,c.getInt(7)==1,c.getInt(8)==1,c.getString(9))))return
                }
            }
            if(target!=null||count<64)return
        }
    }
    internal fun scanBatch(after:String,target:String?,automatic:Boolean,selection:XPhotoRun,limit:Int):List<XSourceRecord>{
        require(limit>0)
        if(selection.transfersOnly)return emptyList()
        val prefs=context.getSharedPreferences("asterion_x_live",0)
        val rows=mutableListOf<XSourceRecord>()
        visitSources(after,target){row->
            val live=selection.live&&row.liveEnabled&&(!automatic||prefs.getBoolean(row.url,true))
            val older=selection.history&&row.backfillEnabled&&!row.historyComplete
            if(row.enabled&&(live||older))rows+=row
            rows.size<limit
        }
        return rows
    }
    fun allSources():List<XSourceRecord>{
        val rows=mutableListOf<XSourceRecord>()
        visitSources{rows+=it;true}
        return rows.sortedByDescending{it.updated}
    }
    internal fun identity(source:String):String?=XFollowIdentityStore.identity(readableDatabase,source)
    internal fun frontier(source:String)=XFollowIdentityStore.frontier(readableDatabase,source)
    internal fun bindProfile(source:String,id:String,handle:String){
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{XFollowIdentityStore.resolve(db,source,id,handle);db.setTransactionSuccessful()}
        finally{db.endTransaction()}
    }
    internal fun commitTimelinePage(source:String,id:String,route:String,expected:String?,next:String?,
                                    historical:Boolean,requestedModes:Int,observations:List<XFollowIdentityStore.Observation>){
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            require(XFollowIdentityStore.identity(db,source)==id){"X subscription identity changed"}
            val modes=db.rawQuery("SELECT state,live_enabled,backfill_enabled,history_complete FROM sources WHERE url=?",arrayOf(source)).use{
                require(it.moveToFirst()&&it.getString(0)!="disabled"){"X source paused"}
                requestedModes and ((if(it.getInt(1)==1)1 else 0) or (if(it.getInt(2)==1&&it.getInt(3)==0)2 else 0))
            }
            require(modes!=0&&(!historical||modes and 2!=0)){"X source authorization changed"}
            XFollowIdentityStore.record(db,source,id,observations)
            for(o in observations)addPhoto(source,o.postId,o.url,modes)
            if(historical)XFollowIdentityStore.advance(db,source,id,route,expected,next)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Mode toggles persist independently and never erase the history cursor. */
    fun setMode(url:String,mode:String,enabled:Boolean)=changeMode(url,mode,enabled,false)
    private fun changeMode(url:String,mode:String,enabled:Boolean,restart:Boolean){
        require(mode in setOf("live_enabled","backfill_enabled"))
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val prior=db.rawQuery("SELECT state,live_enabled,backfill_enabled FROM sources WHERE url=?",arrayOf(url)).use{r->
                if(!r.moveToFirst())return
                Triple(r.getString(0)!="disabled",r.getInt(1)==1,r.getInt(2)==1)
            }
            // Explicitly switching on one mode of a master-paused watch
            // must not wake its formerly active sibling.
            val keepSibling=prior.first||!enabled
            val live=if(mode=="live_enabled")enabled else prior.second&&keepSibling
            val older=if(mode=="backfill_enabled")enabled else prior.third&&keepSibling
            check(db.update("sources",ContentValues().apply{
                put("live_enabled",if(live)1 else 0)
                put("backfill_enabled",if(older)1 else 0)
                put("state",if((prior.first||enabled)&&(live||older))"queued" else "disabled")
                if(restart){put("history_complete",0);putNull("last_error")}
                put("updated",System.currentTimeMillis())
            },"url=?",arrayOf(url))==1)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(mode=="live_enabled")context.getSharedPreferences("asterion_x_live",0)
            .edit().putBoolean(url,enabled).apply()
    }
    fun setAllEnabled(enabled:Boolean){
        writableDatabase.execSQL("""UPDATE sources SET state=CASE WHEN ?=1 AND
            (live_enabled=1 OR backfill_enabled=1) THEN 'queued' ELSE 'disabled' END,updated=?""",
            arrayOf(if(enabled)1 else 0,System.currentTimeMillis()))
    }
    fun setEnabled(url:String,enabled:Boolean){
        writableDatabase.execSQL("""UPDATE sources SET state=CASE WHEN ?=1 AND
            (live_enabled=1 OR backfill_enabled=1) THEN 'queued' ELSE 'disabled' END,updated=? WHERE url=?""",
            arrayOf(if(enabled)1 else 0,System.currentTimeMillis(),url))
    }
    fun backfill(url:String)=changeMode(url,"backfill_enabled",true,true)
    internal fun liveEnabled(url:String):Boolean=readableDatabase.rawQuery(
        "SELECT live_enabled,state FROM sources WHERE url=?",arrayOf(url)).use{
        it.moveToFirst()&&it.getInt(0)==1&&it.getString(1)!="disabled"
    }
    fun wantsBackfill(url:String):Boolean=
        readableDatabase.rawQuery(
            "SELECT backfill_enabled,history_complete,state FROM sources WHERE url=?",
            arrayOf(url)).use{cursor->
            cursor.moveToFirst() && cursor.getInt(0)==1 &&
                cursor.getInt(1)==0 && cursor.getString(2)!="disabled"
        }
    fun markSourceError(url:String,message:String){
        writableDatabase.update("sources",ContentValues().apply{
            put("last_error",message.take(300))
            put("updated",System.currentTimeMillis())
        },"url=?",arrayOf(url))
    }
    fun clearError(url:String) {
        writableDatabase.execSQL(
            "UPDATE sources SET last_error=NULL, updated=? WHERE url=?",
            arrayOf(System.currentTimeMillis(),url)
        )
    }
    fun retryFailed(url:String):Int {
        val values=ContentValues().apply{
            put("status","queued");putNull("error")
            put("updated",System.currentTimeMillis())
        }
        return writableDatabase.update("photos",values,
            "source=? AND status='error'",arrayOf(url))
    }
    fun removeSource(url:String){
        // Stop any unfinished transfer belonging to a removed subscription,
        // while retaining already saved original files and history.
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.execSQL("""UPDATE photos SET status='paused',
                error='X following source removed'
                WHERE source=? AND status NOT IN ('done','paused','publication_pending')""",
                arrayOf(url))
            db.delete("sources","url=?",arrayOf(url))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun sources():List<Triple<String,String,String?>> {
        val result=ArrayList<Triple<String,String,String?>>()
        readableDatabase.rawQuery(
            "SELECT url,handle,cursor FROM sources WHERE state!='disabled' ORDER BY updated ASC",null)
            .use{c->while(c.moveToNext())result.add(Triple(c.getString(0),c.getString(1),c.getString(2)))}
        return result
    }
    fun cursor(source:String,handle:String,next:String?,error:String?=null){
        val cv=ContentValues().apply{
            put("handle",handle);put("updated",System.currentTimeMillis())
            if(next==null)putNull("cursor")else put("cursor",next)
            if(error==null){
                putNull("last_error")
                put("history_complete",if(next==null)1 else 0)
            }else put("last_error",error.take(300))
        }
        writableDatabase.update("sources",cv,"url=?",arrayOf(source))
    }
    fun addPhoto(source:String,post:String,url:String,modes:Int=0):Boolean{
        require(modes in 0..3)
        val cv=ContentValues().apply{
            put("source",source);put("post_id",post);put("photo_url",url);put("acquisition_modes",modes)
            put("updated",System.currentTimeMillis())
        }
        val db=writableDatabase
        val inserted=db.insertWithOnConflict("photos",null,cv,SQLiteDatabase.CONFLICT_IGNORE)>0
        // A rediscovered image may be eligible under both independent modes.
        if(!inserted && modes!=0)db.execSQL("UPDATE photos SET acquisition_modes=acquisition_modes | ? WHERE photo_url=? AND source=?",arrayOf(modes,url,source))
        return inserted
    }
    /** Admit the exact captured post, independently of public-watch modes.
     * A rediscovered photo reuses its existing queue identity and bytes. */
    internal fun addCapturedPhoto(observation:XCaptureSelection.Observation):Boolean{
        check(captureOwner()==observation.owner){"X capture account changed"}
        val route=checkNotNull(XCaptureSelection.route(observation.route))
        val post=checkNotNull(XCaptureSelection.post(observation.post))
        val photo=XOriginalPhotoSelection.original(observation.photo)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            addPhoto(post,post.substringAfterLast('/'),photo)
            val id=db.rawQuery("SELECT id FROM photos WHERE photo_url=?",arrayOf(photo)).use{c->check(c.moveToFirst());c.getLong(0)}
            val values=ContentValues().apply{
                put("photo_id",id);put("owner",observation.owner);put("route",route);put("post_url",post);put("observed_at",System.currentTimeMillis())
            }
            check(captureOwner()==observation.owner){"X capture account changed before admission"}
            // This table is WITHOUT ROWID. last_insert_rowid() can belong
            // to a different insertion, so inspect the exact key in-transaction.
            val added=!db.rawQuery("SELECT 1 FROM x_capture_grants WHERE photo_id=? AND owner=? AND route=? AND post_url=?",
                arrayOf(id.toString(),observation.owner,route,post)).use{it.moveToFirst()}
            if(added)db.insertOrThrow("x_capture_grants",null,values)
            db.setTransactionSuccessful();return added
        }finally{db.endTransaction()}
    }
    private fun captureAllows(id:Long,owner:String?=captureOwner()):Boolean{
        if(owner==null)return false
        return readableDatabase.rawQuery("SELECT 1 FROM x_capture_grants WHERE photo_id=? AND owner=? LIMIT 1",arrayOf(id.toString(),owner)).use{it.moveToFirst()}
    }
    private fun allowsModes(modes:Int,live:Boolean,backfill:Boolean):Boolean=
        if(modes==0)live && backfill
        else (modes and 1 != 0 && live) || (modes and 2 != 0 && backfill)

    fun sourceAllowsTransfer(source:String,automatic:Boolean,photoId:Long?=null,run:XPhotoRun=XPhotoRun.ALL):Boolean {
        if(run.photo!=null&&photoId!=run.photo)return false
        if(run.captured&&photoId!=null&&captureAllows(photoId))return true
        val modes=if(photoId==null)3 else readableDatabase.rawQuery(
            "SELECT acquisition_modes FROM photos WHERE id=? AND source=?",arrayOf(photoId.toString(),source)
        ).use{if(it.moveToFirst())it.getInt(0) else return false}
        return readableDatabase.rawQuery("SELECT state,live_enabled,backfill_enabled FROM sources WHERE url=?",arrayOf(source)).use{c->
            if(!c.moveToFirst() || c.getString(0)=="disabled")return@use false
            val live=run.live&&c.getInt(1)==1 && (!automatic || context.getSharedPreferences("asterion_x_live",0).getBoolean(source,true))
            val backfill=run.history&&c.getInt(2)==1
            // Legacy rows have unknown provenance. Preserve them, but only
            // drain automatically if both possible authorizations are present.
            // A subsequent authorized scan records their actual provenance.
            allowsModes(modes,live,backfill)
        }
    }
    fun next(targetSource:String?=null,automatic:Boolean=false,run:XPhotoRun=XPhotoRun.ALL):XPhotoTask? {
        val owner=if(run.captured)captureOwner() else null
        val sql="""SELECT photos.id,photos.source,photos.photo_url,photos.status,photos.saved_uri,photos.attempts,photos.error,photos.updated,
            photos.acquisition_modes,sources.live_enabled,sources.backfill_enabled,
            EXISTS(SELECT 1 FROM x_capture_grants g WHERE g.photo_id=photos.id AND g.owner=?)
            FROM photos LEFT JOIN sources ON sources.url=photos.source
            WHERE photos.status='queued' AND photos.id>? AND ((sources.state!='disabled'
                AND ((photos.acquisition_modes=0 AND sources.live_enabled=1 AND sources.backfill_enabled=1 AND ${run.modes}=3)
                  OR ((photos.acquisition_modes & ${run.modes} & 1)!=0 AND sources.live_enabled=1)
                  OR ((photos.acquisition_modes & ${run.modes} & 2)!=0 AND sources.backfill_enabled=1)))
                OR EXISTS(SELECT 1 FROM x_capture_grants g WHERE g.photo_id=photos.id AND g.owner=?))
            """+(if(targetSource!=null)" AND photos.source=?" else "")+
                (if(run.photo!=null)" AND photos.id=?" else "")+" ORDER BY photos.id LIMIT 96"
        val prefs=context.getSharedPreferences("asterion_x_live",0)
        var after=0L
        while(true){
            var count=0
            val args=listOf(owner.orEmpty(),after.toString(),owner.orEmpty())+listOfNotNull(targetSource,run.photo?.toString())
            readableDatabase.rawQuery(sql,args.toTypedArray()).use{c->
                while(c.moveToNext()){
                    count++;after=c.getLong(0)
                    val source=c.getString(1)
                    val live=run.live&&c.getInt(9)==1 && (!automatic || prefs.getBoolean(source,true))
                    if((!run.captured||c.getInt(11)!=1)&&!allowsModes(c.getInt(8),live,run.history&&c.getInt(10)==1))continue
                    return XPhotoTask(after,source,c.getString(2),c.getString(3),c.getString(4),c.getInt(5),c.getString(6),c.getLong(7))
                }
            }
            if(count<96)return null
        }
    }
    // A mode change is reversible; retain the queue record, not a permanent
    // individual pause. If the owner removed/paused it concurrently, leave that state alone.
    fun deferAuthorization(id:Long,attempt:Int?=null){
        if(attempt!=null){
            finishAttempt(id,attempt,"queued","Waiting for source authorization")
            return
        }
        writableDatabase.update("photos",ContentValues().apply{
            put("status","queued");put("updated",System.currentTimeMillis())
            put("error","Waiting for source authorization")
        },"id=? AND status='running'",arrayOf(id.toString()))
    }
    fun markPublicationPending(id:Long,uri:String,scope:String){
        require(scope.isNotBlank())
        writableDatabase.update("photos",ContentValues().apply{
            put("status","publication_pending");put("saved_uri",uri);put("publication_scope",scope)
            put("updated",System.currentTimeMillis());putNull("error")
        },"id=? AND status='running'",arrayOf(id.toString()))
    }
    /** Source changes and the final handoff contend on the SAME SQLite write
     * transaction. Network transfer runs before this short transaction. A
     * late disable or individual pause cannot register a new publication. */
    internal fun commitPublication(id:Long,uri:String,scope:String,automatic:Boolean,attempt:Int?=null,
                                   run:XPhotoRun=XPhotoRun.ALL,submit:()->Unit){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val source=db.rawQuery("SELECT source FROM photos WHERE id=? AND status='running'"+
                (if(attempt==null)"" else " AND attempts=?"),
                if(attempt==null)arrayOf(id.toString()) else arrayOf(id.toString(),attempt.toString())).use{
                if(it.moveToFirst())it.getString(0) else null
            }?:throw java.util.concurrent.CancellationException("X image is no longer active")
            if(!AppPower.enabled(context)||!sourceAllowsTransfer(source,automatic,id,run))
                throw java.util.concurrent.CancellationException("X source authorization changed before publication")
            // Write the binding before enqueue so authorization/recovery can
            // inspect it in this transaction. Rollback retains a retryable task.
            markPublicationPending(id,uri,scope)
            db.execSQL("UPDATE photos SET automatic=?,publication_modes=? WHERE id=?",arrayOf(if(automatic)1 else 0,run.modes,id))
            submit()
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    internal fun publicationAllowed(uri:String,scope:String):Boolean{
        if(!AppPower.enabled(context))return false
        return readableDatabase.rawQuery("SELECT id,source,automatic,publication_modes FROM photos WHERE saved_uri=? AND publication_scope=? AND status IN ('publication_pending','done')",
            arrayOf(uri,scope)).use{c->
            while(c.moveToNext()){
                val modes=c.getInt(3)
                if(modes in 1..3&&sourceAllowsTransfer(c.getString(1),c.getInt(2)!=0,c.getLong(0),XPhotoRun(modes)))
                    return@use true
            }
            false
        }
    }
    fun markPublished(uri:String,scope:String)=NduCloudQueue(context).use{queue->
        acceptReceipt(queue,uri,scope)
    }
    private fun acceptReceipt(queue:NduCloudQueue,uri:String,scope:String){
        if(queue.receiptForPublication(uri,scope,"x")==null)return
        writableDatabase.update("photos",ContentValues().apply{
            put("status","done");put("updated",System.currentTimeMillis());putNull("error")
        },"saved_uri=? AND publication_scope=? AND status='publication_pending'",arrayOf(uri,scope))
    }
    fun reconcilePublications(){
        val top=android.database.DatabaseUtils.longForQuery(readableDatabase,
            "SELECT COALESCE(MAX(id),0) FROM photos WHERE status='publication_pending'",null)
        if(top<=0)return
        var after=0L
        NduCloudQueue(context).use{queue->
            while(after<top&&!Thread.currentThread().isInterrupted){
                val pending=readableDatabase.rawQuery("""SELECT id,saved_uri,publication_scope FROM photos
                    WHERE status='publication_pending' AND saved_uri IS NOT NULL AND publication_scope IS NOT NULL
                    AND id>? AND id<=? ORDER BY id LIMIT 64""",arrayOf(after.toString(),top.toString())).use{c->
                    buildSet{while(c.moveToNext()){after=c.getLong(0);add(c.getString(1) to c.getString(2))}}
                }
                if(pending.isEmpty())break
                for((uri,scope) in pending)acceptReceipt(queue,uri,scope)
            }
        }
    }
    fun recover(){writableDatabase.execSQL("UPDATE photos SET status='queued' WHERE status='running'");reconcilePublications()}
    /** Claim the observed queued attempt atomically. A pause/dismiss or
     * another worker between next() and claim() must win over this snapshot. */
    internal fun claim(id:Long,expectedAttempts:Int?=null):Boolean =
        writableDatabase.compileStatement("UPDATE photos SET status='running',attempts=attempts+1,updated=?,error=NULL WHERE id=? AND status='queued'"+
            (if(expectedAttempts==null)"" else " AND attempts=?")).use{statement->
            statement.bindLong(1,System.currentTimeMillis())
            statement.bindLong(2,id)
            if(expectedAttempts!=null)statement.bindLong(3,expectedAttempts.toLong())
            statement.executeUpdateDelete()>0
        }
    internal fun isRunning(id:Long,attempt:Int):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM photos WHERE id=? AND status='running' AND attempts=?",
        arrayOf(id.toString(),attempt.toString())).use{it.moveToFirst()}
    /** Late results belong only to their own running attempt. In particular
     * they cannot undo pause/dismiss, a resumed attempt, or publication. */
    internal fun finishAttempt(id:Long,attempt:Int,state:String,error:String?=null):Boolean{
        require(state in setOf("queued","paused","error"))
        return writableDatabase.update("photos",ContentValues().apply{
            put("status",state);put("updated",System.currentTimeMillis())
            if(error==null)putNull("error") else put("error",error.take(500))
        },"id=? AND status='running' AND attempts=?",arrayOf(id.toString(),attempt.toString()))>0
    }
    fun change(id:Long,state:String,saved:String?=null,error:String?=null):Boolean{
        if(state=="running")return claim(id)
        require(state in setOf("queued","paused","error"))
        val cv=ContentValues().apply{
            put("status",state);put("updated",System.currentTimeMillis())
            if(saved!=null)put("saved_uri",saved)
            if(error==null)putNull("error")else put("error",error.take(500))
        }
        val previous=if(state=="paused")"status IN ('queued','running','error','publication_pending')" else "status='running'"
        return writableDatabase.update("photos",cv,"id=? AND "+previous,arrayOf(id.toString()))>0
    }
    fun retry(id:Long):Boolean=writableDatabase.update("photos",ContentValues().apply{
        put("status","queued");put("updated",System.currentTimeMillis());putNull("error")
    },"id=? AND status IN ('paused','error')",arrayOf(id.toString()))>0
    /** Stop/hide queued, paused or completed photo work without touching
     * source follows, saved originals or the file system.
     */
    fun dismiss(id:Long):Boolean =
        writableDatabase.update("photos",ContentValues().apply{
            put("status","dismissed");put("updated",System.currentTimeMillis())
        },"id=? AND status!='running' AND status!='dismissed'",
            arrayOf(id.toString()))>0

    fun retryDueFailures():Int{
        val now=System.currentTimeMillis()
        var queued=0
        readableDatabase.rawQuery(
            "SELECT id,attempts,updated,error FROM photos WHERE status='error' AND attempts<6",
            null).use{c->
            while(c.moveToNext()){
                val id=c.getLong(0)
                val attempts=c.getInt(1)
                val updated=runCatching{c.getString(2)?.toLongOrNull() ?: 0L}.getOrDefault(0L)
                val age=now-updated
                val error=c.getString(3).orEmpty()
                if(Regex("(?i)\\b(?:401|402|403|404|410)\\b|unauthorized|not found")
                    .containsMatchIn(error))continue
                if(age>=((30_000L shl attempts.coerceIn(0,6))
                        .coerceAtMost(6L*60*60_000L))){
                    // This is an automatic retry, never the owner's explicit
                    // Resume action. Do not revive a pause/dismiss that won
                    // while this query was being read, or a newer failure.
                    queued+=writableDatabase.update("photos",ContentValues().apply{
                        put("status","queued");put("updated",now);putNull("error")
                    },"id=? AND status='error' AND updated=?",arrayOf(id.toString(),updated.toString()))
                }
            }
        }
        return queued
    }
    fun counts():Map<String,Int>{
        val map=mutableMapOf<String,Int>()
        readableDatabase.rawQuery("SELECT status,COUNT(*) FROM photos GROUP BY status",null).use{c->
            while(c.moveToNext())map[c.getString(0)]=c.getInt(1)
        }
        return map
    }
    fun recent(limit:Int=100):List<XPhotoTask> = listForDownloads(emptyList(),limit)

    /** A recorded completion is reviewed against its exact photo, scope and
     * digest. Listing history does not open a cloud or publisher descriptor. */
    internal fun savedEvidence(shown:XPhotoTask,recheck:Boolean=false):NexusSavedOriginal.Evidence{
        val value=shown.saved
        if(shown.state!="done"||value.isNullOrBlank())return NexusSavedOriginal.unavailable
        if(recheck&&!readableDatabase.rawQuery(
            "SELECT 1 FROM photos WHERE id=? AND source=? AND photo_url=? AND status='done' AND saved_uri=? "+
                "AND COALESCE(publication_scope,'')=? AND attempts=? AND CAST(COALESCE(updated,0) AS INTEGER)=?",
            arrayOf(shown.id.toString(),shown.source,shown.photo,value,shown.publicationScope.orEmpty(),
                shown.attempts.toString(),shown.updated.toString())).use{it.moveToFirst()})
            throw NexusSavedOriginal.Changed()
        return try{
            val uri=Uri.parse(value)
            if(uri.scheme!="content"||uri.authority!=context.packageName+".library")
                return NexusSavedOriginal.device(context,uri)
            val sha=uri.lastPathSegment?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
                ?:return NexusSavedOriginal.unavailable
            val scope=shown.publicationScope?.takeIf{it.isNotBlank()}?:return NexusSavedOriginal.unavailable
            if(uri!=NexusLibraryProvider.uriFor(context,sha))return NexusSavedOriginal.unavailable
            val registry=NexusRegistry(context)
            val source=XOriginalPhotoSelection.original(shown.photo)
            val original=registry.findSourceRevision("downloader/x",scope,source,sha)
                ?.takeIf{it.mime.startsWith("image/")}?:return NexusSavedOriginal.unavailable
            val route=registry.galleryRouteForLocation(original.locationId)
            if(route!=null&&(route.accountScope!=scope||route.category!="x"))return NexusSavedOriginal.unavailable
            NexusSavedOriginal.registered(context,registry,original,sha,original.length,
                NexusSavedOriginal.Reservation(scope,"x",route?.destination))
        }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
        catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){NexusSavedOriginal.unavailable}
    }

    fun listForDownloads(states:List<String>,limit:Int):List<XPhotoTask>{
        val out=ArrayList<XPhotoTask>()
        val where=if(states.isEmpty())"" else " AND status IN ("+states.joinToString(","){"?"}+")"
        readableDatabase.rawQuery("""SELECT id,source,photo_url,status,saved_uri,attempts,error,updated,publication_scope
            FROM photos WHERE status!='dismissed'"""+where+" ORDER BY id DESC LIMIT ?",
            (states+limit.coerceIn(1,1000).toString()).toTypedArray()).use{c->
            while(c.moveToNext()){
                // Older database rows may have NULL / text timestamps. Android
                // CursorWindow.getLong can throw here and crash the entire X screen.
                val updated=runCatching { c.getString(7)?.toLongOrNull() ?: 0L }
                    .getOrDefault(0L)
                out.add(XPhotoTask(c.getLong(0),c.getString(1),
                    c.getString(2),c.getString(3),c.getString(4),c.getInt(5),
                    c.getString(6),updated,c.getString(8)))
            }
        }
        return out
    }
}
