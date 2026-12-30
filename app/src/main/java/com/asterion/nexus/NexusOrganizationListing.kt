package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** Fresh, single-directory evidence for organization. Never reuse this temporary
 * duplicate detector as a catalogue, a permission grant or a provider receipt.
 * Reductions may be consumed only if the entire scan returned successfully. */
internal object NexusOrganizationListing {
    data class Child(val path:String,val name:String,val id:Long,val folder:Boolean,val raw:JSONObject)

    fun walk(c:Context,cloud:FgTeraboxClient,scope:String,parent:String,stop:()->Boolean,
             expectedParentId:Long?=null,refresh:Boolean=false,
             visit:(Int,Child)->Unit){
        fun active(){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Folder check stopped")
        }
        active()
        val epoch=cloud.directoryObservationEpoch(scope,parent)
        val id=cloud.directoryIdentity(scope,parent)
        check(expectedParentId==null||expectedParentId==id){"Parent identity changed before verification"}
        fun checkFolder(){
            active()
            check(cloud.directoryObservationEpoch(scope,parent)==epoch){"Folder changed during verification"}
        }
        scan(c,parent,stop,{page->
            checkFolder()
            (if(refresh)cloud.refreshDirectoryPage(parent,page) else cloud.listPage(parent,page)).also{checkFolder()}
        },visit)
        checkFolder()
        check(cloud.directoryIdentity(scope,parent)==id){"Folder identity changed during verification"}
        checkFolder()
    }

    /** Reject an ambiguous directory rather than inferring a missing subtitle,
     * available sequence number or successful deletion from a partial response. */
    internal fun child(parent:String,row:JSONObject):Child{
        val path=row.getString("path")
        val name=row.getString("server_filename")
        val id=objectId(row)
        val kind=integer(row,"isdir")
        check((!row.has("errno")||integer(row,"errno")==0L)&&id>0&&kind in 0L..1L&&
            path==NexusCloudOperations.target(parent,name)){"Malformed or out-of-folder cloud listing"}
        return Child(path,name,id,kind==1L,row)
    }
    fun objectId(row:JSONObject)=integer(row,"fs_id")
    private fun integer(row:JSONObject,key:String):Long{
        // JSONObject.getLong also rounds decimal strings through double.
        // Do not collapse distinct 64-bit cloud IDs when verifying absence.
        val value=row.get(key)
        return when(value){
            is Long -> value
            is Int -> value.toLong()
            is String -> value.toLongOrNull()?:error("Invalid provider identity")
            else -> error("Invalid provider identity")
        }
    }

    internal fun scan(c:Context,parent:String,stop:()->Boolean,load:(Int)->JSONArray,visit:(Int,Child)->Unit){
        fun active(){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Folder check stopped")
        }
        val count=FgTeraboxClient.pageSize()
        Seen(c).use{seen->
            // Only a genuinely exhausted provider page proves completion.
            // Repeated entries, interruption, or a real representation limit
            // fail closed; folder cardinality is never an artificial ceiling.
            var page=1
            while(true){
                active()
                val raw=load(page)
                active()
                check(raw.length()<=count){"Unexpected folder page size"}
                val rows=List(raw.length()){child(parent,raw.getJSONObject(it))}
                seen.accept(rows)
                for(row in rows){
                    active()
                    visit(page,row)
                }
                if(rows.size<count)return
                page=Math.incrementExact(page)
            }
        }
    }

    /** Small folders need no disk allocation. Larger ones spill only direct
     * names and exact identities into a disposable app-private cache. No
     * SQLite transaction spans a provider request or a callback. */
    private class Seen(private val c:Context):Closeable{
        private val names=HashMap<String,Long>()
        private val ids=HashSet<Long>()
        private var disk:SQLiteDatabase?=null
        private var file:File?=null

        fun accept(rows:List<Child>){
            if(disk==null&&names.size+rows.size<=2*FgTeraboxClient.pageSize()){
                for(row in rows)check(names.put(row.name,row.id)==null&&ids.add(row.id)){
                    "Repeated entry in cloud listing"
                }
                return
            }
            if(disk==null){
                val budget=NexusPhoneBudget.spendable(c.cacheDir)/4
                if(budget<64*1024L)throw IOException("Free storage to check this folder")
                val path=File.createTempFile("nexus-folder-check-",".db",c.cacheDir)
                file=path
                val db=SQLiteDatabase.openOrCreateDatabase(path,null)
                disk=db
                db.setMaximumSize(budget)
                db.execSQL("CREATE TABLE seen(id INTEGER PRIMARY KEY,name TEXT NOT NULL UNIQUE)")
            }
            val db=checkNotNull(disk)
            if(NexusPhoneBudget.spendable(c.cacheDir)<=0L)throw IOException("Folder verification storage exhausted")
            db.beginTransactionNonExclusive()
            try{
                db.compileStatement("INSERT INTO seen(id,name) VALUES(?,?)").use{insert->
                    fun add(id:Long,name:String){
                        insert.bindLong(1,id)
                        insert.bindString(2,name)
                        insert.executeInsert()
                    }
                    names.forEach{(name,id)->add(id,name)}
                    rows.forEach{add(it.id,it.name)}
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            names.clear()
            ids.clear()
        }
        override fun close(){
            try{disk?.close()}finally{file?.let{SQLiteDatabase.deleteDatabase(it)}}
        }
    }
}
