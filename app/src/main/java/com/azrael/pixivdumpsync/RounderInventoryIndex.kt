package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import com.asterion.nexus.NexusBookChoice
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusRegistry
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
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
    /** Reject oversized or hostile snapshots before allocating their full
     * body. InputStream.readBytes() read unbounded data first and only then
     * checked 16 MiB, risking OOM on a 12GB shared-device workload. */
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
        SQLiteOpenHelper(ctx,"asterion_rounder_inventory.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE inventory(
                work_key TEXT NOT NULL,volume INTEGER NOT NULL,
                format TEXT NOT NULL,remote_id TEXT NOT NULL,
                remote_path TEXT NOT NULL,last_seen INTEGER NOT NULL,
                PRIMARY KEY(work_key,volume,format,remote_id))""")
            db.execSQL("CREATE INDEX inv_work ON inventory(work_key,volume,format)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,next:Int){}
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

    fun importSnapshot(ctx:Context,stream:InputStream):Int{
        val bytes=boundedSnapshot(stream)
        require(bytes.size>=2){"Invalid or empty inventory"}
        val root=JSONObject(String(bytes,Charsets.UTF_8))
        require(root.optString("source")=="asterion-rounder" &&
            root.optInt("version")==1){"Expected Rounder inventory v1"}
        val entries=root.getJSONArray("items")
        require(entries.length()<=200_000)
        val clean=LinkedHashMap<String,ContentValues>()
        for(i in 0 until entries.length()){
            val row=entries.getJSONObject(i)
            if(!row.optBoolean("confirmed"))continue
            val work=Mp4SeriesRules.normalize(row.optString("work"))
            val volume=row.optInt("volume",0)
            val kind=row.optString("format").uppercase()
            val remoteId=row.optString("remote_id").take(240)
            val path=row.optString("remote_path").take(1200)
            val expectedExtension=if(kind=="EPUB")".epub" else ".zip"
            val safePath=path.startsWith("/") && !path.contains('\\') &&
                !path.any{it.code<32} && path.split('/').none{
                    it=="." || it==".."
                } && path.endsWith(expectedExtension,ignoreCase=true)
            if(work.isBlank() || volume !in 1..999 ||
                kind !in setOf("EPUB","ZIP") ||
                remoteId.isBlank() || !safePath)continue
            val key=work+"|"+volume+"|"+kind+"|"+remoteId
            if(clean.containsKey(key))continue
            clean[key]=ContentValues().apply{
                put("work_key",work);put("volume",volume)
                put("format",kind);put("remote_id",remoteId)
                put("remote_path",path);put("last_seen",System.currentTimeMillis())
            }
        }
        Db(ctx).use{store->
            val db=store.writableDatabase
            db.beginTransaction()
            try {
                db.delete("inventory",null,null)
                for(row in clean.values)db.insertOrThrow("inventory",null,row)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        return clean.size
    }
}
