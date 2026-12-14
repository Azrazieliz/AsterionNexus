package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.nexus.NexusBookChoice
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusRegistry
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.util.JsonReader
import android.util.JsonToken
import com.asterion.nexus.NexusPhoneBudget
import com.azrael.galleryflow.LegacySourceImporter
import java.io.InputStreamReader
import java.util.UUID
import java.io.InputStream
import java.io.ByteArrayOutputStream

/** Read-only v1 discovery hints. Does not interpret filenames.
 * Rounder may export this JSON structure without exposing cloud credentials:
 * { "source":"asterion-rounder", "version":1, "items":[
 *   {"work":"Series title","volume":23,"format":"EPUB",
 *    "remote_id":"opaque provider ID","remote_path":"/Books/...",
 *    "confirmed":true} ] }
 * No unverified or ambiguous entry can suppress an actual download.
 */
object RounderInventoryIndex {
    /** Legacy in-memory consumer bound. The production picker below never
     * requests a whole body and is not limited to this representation. */
    internal fun boundedSnapshot(stream:InputStream):ByteArray=stream.use{input->
        val output=ByteArrayOutputStream()
        val chunk=ByteArray(64*1024)
        while(true){
            val n=input.read(chunk)
            if(n<0)break
            if(n==0)continue
            require(output.size().toLong()+n<=16_000_000L){
                "Rounder inventory exceeds 16 MiB"
            }
            output.write(chunk,0,n)
        }
        output.toByteArray()
    }
    private class Db(ctx:Context):
        SQLiteOpenHelper(ctx,"asterion_rounder_inventory.sqlite",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE inventory(
                work_key TEXT NOT NULL,volume INTEGER NOT NULL,
                format TEXT NOT NULL,remote_id TEXT NOT NULL,
                remote_path TEXT NOT NULL,last_seen INTEGER NOT NULL,
                PRIMARY KEY(work_key,volume,format,remote_id))""")
            db.execSQL("CREATE INDEX inv_work ON inventory(work_key,volume,format)")
            addReview(db)
        }
        private fun addReview(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE review_rows(work_key TEXT NOT NULL,volume INTEGER NOT NULL,
                format TEXT NOT NULL,PRIMARY KEY(work_key,volume,format))""")
            db.execSQL("""CREATE TABLE review_header(one INTEGER PRIMARY KEY CHECK(one=1),ticket TEXT NOT NULL,
                created INTEGER NOT NULL,seen INTEGER NOT NULL,eligible INTEGER NOT NULL,distinct_count INTEGER NOT NULL)""")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,next:Int){if(old<2)addReview(db)}
    }
    /** A v1 "confirmed" flag has no scoped content proof or source binding.
     * It may guide the owner's review but can never advance a volume. */
    fun hasLegacyHint(ctx:Context,work:String,volume:Int,type:String):Boolean{
        if(volume<1 || type !in setOf("EPUB","ZIP"))return false
        return Db(ctx).use{db->
            db.readableDatabase.rawQuery(
                "SELECT 1 FROM inventory WHERE work_key=? AND volume=? AND format=? LIMIT 1",
                arrayOf(Mp4SeriesRules.normalize(work),volume.toString(),type)
            ).use{it.moveToFirst()}
        }
    }
    fun hintCount(ctx:Context):Int=Db(ctx).use{db->
        db.readableDatabase.rawQuery("SELECT COUNT(*) FROM (SELECT 1 FROM inventory "+
            "GROUP BY work_key,volume,format)",null).use{
            if(it.moveToFirst())it.getInt(0) else 0
        }
    }
    enum class Presence { VERIFIED, NOT_LINKED, UNAVAILABLE }

    /** Consult the canonical acquisition receipt, not a name, a provider id
     * supplied by an export, the old PRESENT bit, or a downloader claim.
     * The caller has already scoped candidate to this exact subscription. */
    internal fun published(ctx:Context, work:Mp4Follow, candidate:Mp4OrderedCandidate):Presence {
        val category=when(work.type){"EPUB"->"books";"ZIP"->"comics";else->return Presence.UNAVAILABLE}
        if(candidate.volume !in work.firstVolume..999)return Presence.UNAVAILABLE
        val registry=NexusRegistry(ctx)
        val scope=NexusCloudPublication.uploadScope(ctx)
        val original=sequenceOf(scope,"device").filterNotNull().distinct().mapNotNull{account->
            registry.findSourceIdentity("downloader/"+category,account,candidate.url)
        }.firstOrNull()?:return Presence.NOT_LINKED
        if(!NexusBookChoice.accepts(work.type,original.mime)||original.length<=0L||
            (work.type=="ZIP"&&original.mime=="application/zip"))return Presence.UNAVAILABLE
        val edition=NexusBookChoice.snapshot(registry,original,NexusBookChoice.scope(ctx))?:return Presence.UNAVAILABLE
        return try{
            edition.requireCurrent(ctx,work.type)
            val selected=registry.findSourceIdentity("downloader/"+category,original.accountKey,candidate.url)
            if(selected!=null&&edition.matches(selected)&&scope==NexusCloudPublication.uploadScope(ctx))
                Presence.VERIFIED else Presence.UNAVAILABLE
        }catch(_:Exception){Presence.UNAVAILABLE}
    }

    internal data class Hint(val key:String,val volume:Int,val format:String)
    internal data class Review(val ticket:String,val created:Long,val seen:Long,val eligible:Long,val distinct:Long)
    internal data class View(val active:Long,val review:Review?)

    /** Only normalized title, number and type survive the read. A provider
     * path from a v1 inventory cannot authorize a later read or transfer. */
    internal fun hint(work:String,number:Int,format:String,remoteId:String,path:String):Hint? {
        if(work.length !in 1..512 || number !in 1..999 || format.length !in 3..4 ||
            remoteId.length !in 1..240 || remoteId.isBlank() || remoteId.any{it.isISOControl()} ||
            path.length !in 2..1200 || !path.startsWith("/") || path.contains('\\') ||
            path.any{it.isISOControl()} || path.split('/').any{it=="."||it==".."})return null
        val kind=format.uppercase(java.util.Locale.ROOT)
        val suffix=when(kind){"EPUB"->".epub";"ZIP"->".zip";else->return null}
        if(!path.endsWith(suffix,true))return null
        val key=Mp4SeriesRules.normalize(work)
        return if(key.isBlank())null else Hint(key,number,kind)
    }

    private fun item(reader:JsonReader):Hint? {
        if(reader.peek()!=JsonToken.BEGIN_OBJECT){reader.skipValue();return null}
        val fields=HashMap<String,String>()
        var valid=true
        reader.beginObject()
        while(reader.hasNext()){
            val name=reader.nextName()
            val value=when(name){
                "confirmed" -> if(reader.peek()==JsonToken.BOOLEAN)reader.nextBoolean().toString() else null
                "volume","remote_id" -> if(reader.peek()==JsonToken.NUMBER||reader.peek()==JsonToken.STRING)reader.nextString() else null
                "work","format","remote_path" -> if(reader.peek()==JsonToken.STRING)reader.nextString() else null
                else->{reader.skipValue();continue}
            }
            if(value==null){valid=false;reader.skipValue()}
            else if(fields.put(name,value)!=null)valid=false
        }
        reader.endObject()
        if(!valid||fields["confirmed"]!="true")return null
        return hint(fields["work"].orEmpty(),fields["volume"]?.toIntOrNull()?:return null,fields["format"].orEmpty(),
            fields["remote_id"].orEmpty(),fields["remote_path"].orEmpty())
    }

    private fun review(db:SQLiteDatabase):Review?=db.rawQuery(
        "SELECT ticket,created,seen,eligible,distinct_count FROM review_header WHERE one=1",null
    ).use{if(it.moveToFirst())Review(it.getString(0),it.getLong(1),it.getLong(2),it.getLong(3),it.getLong(4))else null}

    internal fun status(ctx:Context):View=Db(ctx).use{store->
        val db=store.readableDatabase
        db.rawQuery("""SELECT (SELECT count(*) FROM (SELECT 1 FROM inventory GROUP BY work_key,volume,format)),
            ticket,created,seen,eligible,distinct_count FROM (SELECT 1) LEFT JOIN review_header ON one=1""",null).use{
            check(it.moveToFirst())
            View(it.getLong(0),if(it.isNull(1))null else Review(it.getString(1),it.getLong(2),it.getLong(3),it.getLong(4),it.getLong(5)))
        }
    }

    /** Stage exactly the chosen stream, not a file name to reopen later.
     * One pending review at a time; missing headers, cancellation or interruption
     * roll back staging without replacing previously accepted review hints. */
    internal fun prepare(ctx:Context,stream:InputStream,signal:CancellationSignal):Review=Db(ctx).use{store->
        val db=store.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            check(review(db)==null)
            db.delete("review_rows",null,null)
            var seen=0L
            var eligible=0L
            var distinct=0L
            var source=false;var version=false;var items=false
            val space=ctx.getDatabasePath("asterion_rounder_inventory.sqlite").parentFile!!
            check(NexusPhoneBudget.spendable(space)>0)
            db.compileStatement("INSERT OR IGNORE INTO review_rows(work_key,volume,format) VALUES(?,?,?)").use{insert->
                JsonReader(LegacySourceImporter.TokenGuard(InputStreamReader(stream,Charsets.UTF_8.newDecoder()))).use{reader->
                    reader.beginObject()
                    while(reader.hasNext()){
                        signal.throwIfCanceled()
                        when(reader.nextName()){
                            "source"->{require(!source && reader.peek()==JsonToken.STRING && reader.nextString()=="asterion-rounder");source=true}
                            "version"->{require(!version && reader.peek()==JsonToken.NUMBER && reader.nextString()=="1");version=true}
                            "items"->{
                                require(!items);items=true
                                reader.beginArray()
                                while(reader.hasNext()){
                                    signal.throwIfCanceled()
                                    if(seen%256L==0L)check(NexusPhoneBudget.spendable(space)>0)
                                    seen=Math.addExact(seen,1L)
                                    val row=item(reader)?:continue
                                    eligible++
                                    insert.bindString(1,row.key);insert.bindLong(2,row.volume.toLong());insert.bindString(3,row.format)
                                    if(insert.executeInsert()!=-1L)distinct++
                                }
                                reader.endArray()
                            }
                            else->reader.skipValue()
                        }
                    }
                    reader.endObject()
                    require(reader.peek()==JsonToken.END_DOCUMENT && source && version && items && distinct>0L)
                }
            }
            val snapshot=Review(UUID.randomUUID().toString(),System.currentTimeMillis(),seen,eligible,distinct)
            db.execSQL("INSERT INTO review_header VALUES(1,?,?,?,?,?)",
                arrayOf(snapshot.ticket,snapshot.created,snapshot.seen,snapshot.eligible,snapshot.distinct))
            signal.throwIfCanceled()
            db.setTransactionSuccessful()
            snapshot
        }finally{db.endTransaction()}
    }

    internal fun decide(ctx:Context,shown:View,replace:Boolean)=Db(ctx).use{store->
        val expected=checkNotNull(shown.review)
        val db=store.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            check(review(db)==expected)
            if(replace){
                val active=db.rawQuery("SELECT count(*) FROM (SELECT 1 FROM inventory GROUP BY work_key,volume,format)",null)
                    .use{check(it.moveToFirst());it.getLong(0)}
                check(active==shown.active)
                val size=ctx.getDatabasePath("asterion_rounder_inventory.sqlite")
                require(NexusPhoneBudget.spendable(size.parentFile!!)>size.length())
                db.delete("inventory",null,null)
                db.execSQL("""INSERT INTO inventory(work_key,volume,format,remote_id,remote_path,last_seen)
                    SELECT work_key,volume,format,'','',? FROM review_rows""",arrayOf(expected.created))
                check(db.rawQuery("SELECT count(*) FROM inventory",null).use{it.moveToFirst() && it.getLong(0)==expected.distinct})
            }
            db.delete("review_rows",null,null)
            db.delete("review_header",null,null)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
}
