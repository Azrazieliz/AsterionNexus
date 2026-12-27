package com.asterion.nexus

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.RandomAccessFile
import java.io.InterruptedIOException

/**
 * Disposable query projection of the existing authoritative AtomicFile move receipts.
 * A million-file Library must not visit every past rename receipt before each
 * new rename. The pre-write dirty marker is durable: a process death between
 * writing a receipt and indexing it forces one reconstruction, never a false
 * negative for a pending operation. All writers use the same cross-process lock.
 */
internal object NexusCloudMoveReceiptIndex {
    private val gate=Any()
    data class Row(val id:String,val account:String,val objectId:Long,val state:String,
                   val source:String,val destination:String)

    private fun row(move:NexusCloudOperations.Move)=Row(move.id,move.original.account,move.original.fsId,
        move.state,move.original.path,move.target)

    private fun insert(db:SQLiteDatabase,move:NexusCloudOperations.Move){
        val r=row(move)
        check(db.insertWithOnConflict("receipts",null,ContentValues().apply{
            put("id",r.id);put("account",r.account);put("object_id",r.objectId)
            put("state",r.state);put("source",r.source);put("destination",r.destination)
        },SQLiteDatabase.CONFLICT_REPLACE)>=0){"Move receipt index could not be updated"}
    }
    private inline fun <T> transaction(db:SQLiteDatabase,block:()->T):T {
        db.beginTransactionNonExclusive()
        try{
            val result=block();db.setTransactionSuccessful();return result
        }finally{db.endTransaction()}
    }
    private fun <T> access(root:File,all:((NexusCloudOperations.Move)->Unit)->Unit,
                           block:(SQLiteDatabase)->T):T=synchronized(gate){
        val lock=File(root,"projection.lock")
        RandomAccessFile(lock,"rw").use{handle->
            handle.channel.lock().use{
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Move receipt check stopped")
                SQLiteDatabase.openOrCreateDatabase(File(root,"projection.db"),null).use{db->
                    db.execSQL("CREATE TABLE IF NOT EXISTS projection_status(slot INTEGER PRIMARY KEY,ready INTEGER NOT NULL)")
                    db.execSQL("INSERT OR IGNORE INTO projection_status VALUES(1,0)")
                    db.execSQL("""CREATE TABLE IF NOT EXISTS receipts(id TEXT PRIMARY KEY,account TEXT NOT NULL,
                        object_id INTEGER NOT NULL,state TEXT NOT NULL,source TEXT NOT NULL,destination TEXT NOT NULL)""")
                    db.execSQL("CREATE INDEX IF NOT EXISTS receipt_identity ON receipts(account,object_id,state)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS receipt_pending ON receipts(account,state)")
                    val ready=db.rawQuery("SELECT ready FROM projection_status WHERE slot=1",null).use{
                        it.moveToFirst()&&it.getInt(0)==1
                    }
                    if(!ready)transaction(db){
                        db.delete("receipts",null,null)
                        all{move->
                            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Move receipt reconstruction stopped")
                            insert(db,move)
                        }
                        db.execSQL("UPDATE projection_status SET ready=1 WHERE slot=1")
                    }
                    block(db)
                }
            }
        }
    }

    /** Mark dirty before the original journal write; leave dirty if the
     * source write or derived update fails. The actual journal is authority. */
    fun <T> write(root:File,move:NexusCloudOperations.Move,
                  all:((NexusCloudOperations.Move)->Unit)->Unit,save:()->T):T=access(root,all){db->
        db.execSQL("UPDATE projection_status SET ready=0 WHERE slot=1")
        val result=save()
        transaction(db){
            insert(db,move)
            db.execSQL("UPDATE projection_status SET ready=1 WHERE slot=1")
        }
        result
    }

    private fun rows(db:SQLiteDatabase,where:String,args:Array<String>):List<Row> =
        db.rawQuery("SELECT id,account,object_id,state,source,destination FROM receipts WHERE "+where,args).use{cursor->
            buildList{while(cursor.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Move receipt check stopped")
                add(Row(cursor.getString(0),cursor.getString(1),cursor.getLong(2),cursor.getString(3),
                    cursor.getString(4),cursor.getString(5)))
            }}
        }

    fun pending(root:File,account:String,states:Set<String>,
                all:((NexusCloudOperations.Move)->Unit)->Unit):List<Row> = access(root,all){db->
        rows(db,"account=? AND state IN ("+states.joinToString(","){"?"}+")",(listOf(account)+states).toTypedArray())
    }

    fun objects(root:File,account:String,ids:Set<Long>,
                all:((NexusCloudOperations.Move)->Unit)->Unit):List<Row> = access(root,all){db->
        ids.chunked(500).flatMap{batch->
            rows(db,"account=? AND object_id IN ("+batch.joinToString(","){"?"}+")",
                (listOf(account)+batch.map(Long::toString)).toTypedArray())
        }
    }
}
