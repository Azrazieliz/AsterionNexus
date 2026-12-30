package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean

/** Independent ordinary Gallery book intake. It consumes only the existing
 * incremental TeraBox metadata, then verifies each exact source once. The
 * ordinary Registry→BookIndex→translation path owns subsequent work. No
 * Library browsing, rating, preference support or Core inference is needed. */
internal object NexusExistingGalleryBooks {
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_existing_gallery_books.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE pending(scope TEXT NOT NULL,path TEXT NOT NULL,id INTEGER NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,
                checksum TEXT NOT NULL,name TEXT NOT NULL,mime TEXT NOT NULL,attempt INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(scope,path))""")
            db.execSQL("CREATE INDEX pending_due ON pending(scope,retry_at,path)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown book intake ledger")
    }
    private data class Frontier(val generation:Int,val revision:Long,val path:String)
    private data class Task(val scope:String,val path:String,val id:Long,val bytes:Long,val modified:Long,val checksum:String,
                            val name:String,val mime:String,val attempt:Int)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Existing book intake paused")}
    private fun eligible(path:String,name:String,mime:String):Boolean{
        if(!NexusBookIndex.privateTextSupported(mime,name))return false
        val parent=path.substringBeforeLast('/',"")
        return NexusFolderPolicy.visible("Books",path,mime,false)||
            mime in setOf("application/zip","application/x-zip-compressed")&&NexusFolderPolicy.bookLocation(parent)
    }
    private fun args(t:Task)=arrayOf(t.scope,t.path,t.id.toString(),t.bytes.toString(),t.modified.toString(),t.checksum)
    private const val EXACT="scope=? AND path=? AND id=? AND bytes=? AND modified=? AND checksum=?"
    private fun defer(db:SQLiteDatabase,t:Task){
        val delay=(60_000L shl t.attempt.coerceAtMost(10)).coerceAtMost(24L*60L*60_000L)
        db.execSQL("UPDATE pending SET attempt=attempt+1,retry_at=? WHERE $EXACT",arrayOf<Any>(System.currentTimeMillis()+delay,t.scope,t.path,t.id,t.bytes,t.modified,t.checksum))
    }
    @JvmStatic fun advance(c:Context,cancelled:AtomicBoolean):Boolean {
        val stop={cancelled.get()||Thread.currentThread().isInterrupted}
        if(stop())return false
        val accounts=FgTeraboxClient.accounts(c).filter{FgTeraboxClient.retainedScopeActive(c,it.scope)}.distinctBy{it.scope}
        var more=false
        Store(c).use{h->
            val db=h.writableDatabase
            for(account in accounts){
                active(stop)
                try{
                    val client=FgTeraboxClient.forScope(c,account.scope)
                    FgTeraboxSearchIndex(c,client,account.scope,null).use indexUse@{index->
                        val inventory=index.previewFrontier();if(inventory.generation<=0)return@indexUse
                        val prior=db.rawQuery("SELECT generation,revision,path FROM frontier WHERE scope=?",arrayOf(account.scope)).use{r->
                            if(r.moveToFirst())Frontier(r.getInt(0),r.getLong(1),r.getString(2))else null}
                        val cursor=prior?.takeIf{it.generation==inventory.generation}?:Frontier(inventory.generation,-1L,"")
                        val rows=index.galleryBookMetadataPage(inventory.generation,cursor.revision,cursor.path,128)
                        if(rows.isNotEmpty()){
                            db.beginTransactionNonExclusive()
                            try{
                                for(entry in rows){
                                    active(stop);val row=entry.media;val mime=FgTeraboxClient.mime(row.name)
                                    if(!eligible(row.path,row.name,mime))continue
                                    db.execSQL("""INSERT INTO pending(scope,path,id,bytes,modified,checksum,name,mime) VALUES(?,?,?,?,?,?,?,?)
                                        ON CONFLICT(scope,path) DO UPDATE SET id=excluded.id,bytes=excluded.bytes,modified=excluded.modified,
                                        checksum=excluded.checksum,name=excluded.name,mime=excluded.mime,attempt=0,retry_at=0
                                        WHERE pending.id<>excluded.id OR pending.bytes<>excluded.bytes OR pending.modified<>excluded.modified
                                            OR pending.checksum<>excluded.checksum OR pending.name<>excluded.name OR pending.mime<>excluded.mime""",
                                        arrayOf(row.scope,row.path,row.objectId.toLongOrNull()?:0L,row.size,FgCloudRevision.canonicalMillis(row.modified),row.checksum.orEmpty(),row.name,mime))
                                }
                                val edge=rows.last()
                                db.execSQL("INSERT OR REPLACE INTO frontier VALUES(?,?,?,?)",arrayOf(account.scope,inventory.generation,edge.revision,edge.media.path))
                                db.setTransactionSuccessful();more=true
                            }finally{db.endTransaction()}
                        }
                    }
                    val task=db.rawQuery("""SELECT scope,path,id,bytes,modified,checksum,name,mime,attempt FROM pending
                        WHERE scope=? AND retry_at<=? ORDER BY retry_at,path LIMIT 1""",arrayOf(account.scope,System.currentTimeMillis().toString())).use{r->
                        if(r.moveToFirst())Task(r.getString(0),r.getString(1),r.getLong(2),r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getString(7),r.getInt(8))else null
                    }?:continue
                    try{
                        active(stop)
                        val current=FgTeraboxSearchIndex(c,client,account.scope,null).use{index->
                            val f=index.previewFrontier()
                            (f.generation>0&&index.galleryAssessmentCurrent(f.generation,task.path,task.id,task.bytes,task.modified,task.checksum.ifEmpty{null})) to f.complete}
                        if(!current.first){
                            if(current.second)db.delete("pending",EXACT,args(task))else defer(db,task)
                            more=true;continue
                        }
                        if(task.id<=0||task.bytes<=0||task.modified<=0){defer(db,task);more=true;continue}
                        val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(task.scope,task.path,task.bytes,task.id.toString(),task.modified,task.checksum.ifEmpty{null})
                        val remote=NexusCloudOperations.Remote(task.scope,task.id,task.path,task.bytes,task.checksum)
                        val registry=NexusRegistry(c)
                        val item=NexusCloudIdentity.verifiedRegistration(c,remote)?:NexusCloudIdentity.verifySelectedResumable(
                            c,uri,task.name,task.mime,remote.takeIf{task.checksum.isNotEmpty()},stop){_,_->}
                        active(stop)
                        // A prior verified original may predate automatic
                        // book intake; enqueue the exact item idempotently.
                        // Registration creates no local original or offline pin.
                        check(registry.findLocation(item.locationId,item.sha256)!=null)
                        NexusBookIndex(c).enqueueAutomatic(item)
                        db.delete("pending",EXACT,args(task));more=true
                    }catch(failure:Exception){
                        active(stop);defer(db,task);more=true
                        android.util.Log.w("NexusExistingGalleryBooks","Verified book source pending",failure)
                    }
                }catch(failure:Exception){
                    active(stop)
                    android.util.Log.w("NexusExistingGalleryBooks","Retained metadata pending for account",failure)
                }
            }
        }
        return more
    }
}
