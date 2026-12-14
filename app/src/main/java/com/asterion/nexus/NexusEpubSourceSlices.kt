package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.openlocal.office.core.SeekableZip
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * This index contains proofs, never a second copy of a cloud book. Only the
 * full SHA-checked + structurally inspected ZIP may supply it. A proof never
 * grants access to the original or permits publishing from a partial stream.
 */
internal object NexusEpubSourceSlices {
    private const val MAX_MARKUP=8L*1024*1024 // existing single DOM processing envelope

    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE epub_source_parts(
            source_sha TEXT NOT NULL, run TEXT NOT NULL, scope TEXT NOT NULL, part INTEGER NOT NULL,
            total INTEGER NOT NULL, exact_name TEXT NOT NULL, bytes INTEGER NOT NULL, crc INTEGER NOT NULL,
            member_sha TEXT NOT NULL, PRIMARY KEY(source_sha,part))""")
    }

    data class Scope(val remote:NexusRegistry.RemoteLocation,val key:String)

    fun scope(registry:NexusRegistry,item:NexusRegistry.Item):Scope? {
        val remote=(if(item.sourceKind=="cloud-verified")registry.exactVerifiedCloudLocation(item)
            else registry.evictedLocation(item))?:return null
        if(remote.length!=item.length||remote.sha256!=item.sha256||remote.fsId<=0||
            !remote.md5.matches(Regex("[0-9a-f]{32}")))return null
        val identity=listOf("epub-source/1",item.sha256,item.sourceKind,item.accountKey,
            item.locationId.toString(),remote.account,remote.fsId.toString(),remote.path,
            remote.md5,remote.length.toString()).joinToString("") { value -> value.length.toString()+":"+value }
        return Scope(remote,NexusLorePolicy.digest(identity))
    }

    data class Member(val index:Int,val count:Int,val exactName:String,val length:Long,
                      val crc:Long,val sha:String) {
        val path:String=Normalizer.normalize(exactName,Normalizer.Form.NFC)
        init{
            require(index in 0 until count && count<=10_000 && exactName.isNotBlank() &&
                length in 0..MAX_MARKUP && crc in 0..0xffffffffL && sha.matches(Regex("[0-9a-f]{64}")))
        }
    }

    fun selected(db:SQLiteDatabase,source:String,run:String,scope:String,index:Int):Member? {
        return db.rawQuery("""SELECT total,exact_name,bytes,crc,member_sha FROM epub_source_parts
            WHERE source_sha=? AND run=? AND scope=? AND part=?""",
            arrayOf(source,run,scope,index.toString())).use { row ->
            if(!row.moveToFirst())null else Member(index,row.getInt(0),row.getString(1),row.getLong(2),
                row.getLong(3),row.getString(4))
        }
    }

    private fun active(stop:()->Boolean) {
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
    }

    /** Bounded by the inspected uncompressed extent even when a header lies.
     * CRC checks the archive declaration. SHA binds the member used by this
     * chapter translation to the bytes of its admitted complete original. */
    fun stream(entry:ZipEntry,exactName:String,length:Long,crc:Long,input:InputStream,
               stop:()->Boolean,write:(ByteArray,Int)->Unit):String {
        check(length>=0 && entry.name==exactName && entry.size==length && entry.crc==crc && !entry.isDirectory) {
            "The selected EPUB member changed."
        }
        val sha=MessageDigest.getInstance("SHA-256")
        val checksum=CRC32()
        val block=ByteArray(65536)
        var read=0L
        while(true){
            active(stop)
            val n=input.read(block)
            if(n<0)break
            check(n>0 && n<=length-read){"EPUB entry exceeded its inspected extent."}
            checksum.update(block,0,n)
            sha.update(block,0,n)
            write(block,n)
            read+=n
        }
        check(read==length && checksum.value==crc){"EPUB member is incomplete or changed."}
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun markup(entry:ZipEntry,exactName:String,length:Long,crc:Long,expected:String?,
               input:InputStream,stop:()->Boolean):ByteArray {
        require(length in 0..MAX_MARKUP){"EPUB chapter exceeds translation budget"}
        val bytes=ByteArray(length.toInt())
        var at=0
        val digest=stream(entry,exactName,length,crc,input,stop){buffer,n->
            buffer.copyInto(bytes,at,0,n)
            at+=n
        }
        check(expected==null||digest==expected){"EPUB chapter no longer matches the verified original."}
        return bytes
    }

    fun retain(db:SQLiteDatabase,source:String,revision:String,token:String,scope:Scope,
               files:List<NexusZipExtraction.Entry>,zip:ZipFile,stop:()->Boolean) {
        require(files.size in 1..10_000)
        val run=NexusProseReview.run(source,revision)
        // Hash outside the queue writer. A pause must be able to invalidate
        // this invocation before the complete new map becomes visible.
        val rows=files.mapIndexed{index,file->
            active(stop)
            require(file.length in 0..MAX_MARKUP){"EPUB chapter exceeds translation budget"}
            val entry=zip.getEntry(file.originalPath)?:throw IOException("Missing EPUB markup")
            val digest=zip.getInputStream(entry).use{
                stream(entry,file.originalPath,file.length,file.crc,it,stop){_,_->}
            }
            Member(index,files.size,file.originalPath,file.length,file.crc,digest)
        }
        active(stop)
        db.beginTransactionNonExclusive()
        try{
            if(!db.rawQuery("SELECT 1 FROM jobs WHERE sha=? AND model=? AND run_token=? AND state='running'",
                    arrayOf(source,revision,token)).use{it.moveToFirst()})throw InterruptedException()
            db.delete("epub_source_parts","source_sha=?",arrayOf(source))
            db.compileStatement("""INSERT INTO epub_source_parts(
                source_sha,run,scope,part,total,exact_name,bytes,crc,member_sha) VALUES(?,?,?,?,?,?,?,?,?)""").use{insert->
                for(row in rows){
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    insert.bindString(1,source);insert.bindString(2,run);insert.bindString(3,scope.key)
                    insert.bindLong(4,row.index.toLong());insert.bindLong(5,row.count.toLong())
                    insert.bindString(6,row.exactName);insert.bindLong(7,row.length)
                    insert.bindLong(8,row.crc);insert.bindString(9,row.sha)
                    insert.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    fun read(context:Context,item:NexusRegistry.Item,scope:Scope,member:Member,stop:()->Boolean):ByteArray {
        active(stop)
        return NexusCloudRetention.readSelectedRange(context,item,scope.remote){handle->
            active(stop)
            SeekableZip(handle).use{zip->
                val entry=zip.getEntry(member.exactName)?:throw IOException("EPUB chapter unavailable")
                zip.getInputStream(entry).use{
                    markup(entry,member.exactName,member.length,member.crc,member.sha,it,stop)
                }
            }
        }
    }
}
