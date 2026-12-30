package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.openlocal.office.core.SeekableZip
import java.io.*
import java.text.Normalizer
import java.util.zip.ZipEntry

/**
 * This index contains proofs, never a second copy of a cloud book. Only the
 * full SHA-checked + structurally inspected ZIP may supply it. A proof never
 * grants access to the original or permits publishing from a partial stream.
 */
internal object NexusEpubSourceSlices {
    internal const val DOM_MARKUP=8L*1024*1024 // bounded ordinary small-member DOM route

    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE epub_source_parts(
            source_sha TEXT NOT NULL, run TEXT NOT NULL, scope TEXT NOT NULL, part INTEGER NOT NULL,
            total INTEGER NOT NULL, exact_name TEXT NOT NULL, bytes INTEGER NOT NULL, crc INTEGER NOT NULL,
            member_sha TEXT NOT NULL, PRIMARY KEY(source_sha,part))""")
    }

    data class Scope(val remote:NexusRegistry.RemoteLocation,val key:String)

    fun scope(registry:NexusRegistry,item:NexusRegistry.Item):Scope? {
        val remote=NexusCloudRetention.archiveLocation(registry,item)?:return null
        val identity=listOf("epub-source/1",item.sha256,item.sourceKind,item.accountKey,
            item.locationId.toString(),remote.account,remote.fsId.toString(),remote.path,
            remote.md5,remote.length.toString()).joinToString("") { value -> value.length.toString()+":"+value }
        return Scope(remote,NexusLorePolicy.digest(identity))
    }

    data class Member(val index:Int,val count:Int,val exactName:String,val length:Long,
                      val crc:Long,val sha:String) {
        val path:String=Normalizer.normalize(exactName,Normalizer.Form.NFC)
        init{
            require(index in 0 until count && exactName.isNotBlank() &&
                length>=0 && crc in 0..0xffffffffL && sha.matches(Regex("[0-9a-f]{64}")))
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
        return NexusTranslationCheckpoint.member(entry,exactName,length,crc,input,stop,write)
    }

    fun markup(entry:ZipEntry,exactName:String,length:Long,crc:Long,expected:String?,
               input:InputStream,stop:()->Boolean):ByteArray {
        require(length in 0..DOM_MARKUP){"EPUB chapter exceeds translation budget"}
        val bytes=ByteArray(length.toInt())
        var at=0
        val digest=stream(entry,exactName,length,crc,input,stop){buffer,n->
            buffer.copyInto(bytes,at,0,n)
            at+=n
        }
        check(expected==null||digest==expected){"EPUB chapter no longer matches the verified original."}
        return bytes
    }

    /** Persist exact source-part proofs incrementally. A previously sealed
     * member under this same whole-source digest/run/custody can be reused
     * without decompression. No complete in-memory markup/member roster;
     * interruption leaves already verified rows useful. */
    fun retainPaged(db:SQLiteDatabase,source:String,revision:String,token:String,scope:Scope,
                   plan:NexusEpubPagePlan,session:NexusZipExtraction.PagedSession,stop:()->Boolean){
        val run=NexusProseReview.run(source,revision)
        fun owns()=db.rawQuery("SELECT 1 FROM jobs WHERE sha=? AND model=? AND run_token=? AND state='running'",
            arrayOf(source,revision,token)).use{it.moveToFirst()}
        db.beginTransactionNonExclusive()
        try{
            if(!owns())throw InterruptedException()
            db.delete("epub_source_parts","source_sha=? AND (run<>? OR scope<>?)",arrayOf(source,run,scope.key))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        for(index in 0 until plan.count){
            active(stop)
            val entry=plan.part(index)
            val old=selected(db,source,run,scope.key,index)
            if(old!=null){
                check(old.count==plan.count&&old.exactName==entry.originalPath()&&old.length==entry.length()&&old.crc==entry.crc()){
                    "The exact EPUB source-part inventory changed"
                }
                continue
            }
            val sha=session.proveOne(entry){stop()}
            active(stop)
            db.beginTransactionNonExclusive()
            try{
                if(!owns())throw InterruptedException()
                db.execSQL("""INSERT INTO epub_source_parts(source_sha,run,scope,part,total,exact_name,bytes,crc,member_sha)
                    VALUES(?,?,?,?,?,?,?,?,?)""",arrayOf<Any>(source,run,scope.key,index,plan.count,entry.originalPath(),entry.length(),entry.crc(),sha))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }

    class MemberStagingPressure:IOException("Waiting for selected EPUB member staging space")

    /** A large selected chapter is an exact member of a previously
     * verified complete source. Transfer that member once, check its SHA
     * and CRC, then let contextual parser passes reread its anonymous local
     * file descriptor. The full book and unrelated media are never retained
     * or acquired through this route. The remote lease ends before native
     * translation begins. */
    fun <T> withStagedMember(context:Context,item:NexusRegistry.Item,scope:Scope,member:Member,
                             work:File,stop:()->Boolean,body:(()->InputStream)->T):T{
        active(stop)
        if(member.length>NexusPhoneBudget.spendable(work))
            throw MemberStagingPressure()
        val file=File.createTempFile("epub-member-",".tmp",work)
        var anonymous=false
        try{
            FileOutputStream(file).use{output->
                FileInputStream(file).use{staged->
                    if(!file.delete())throw IOException("Cannot open anonymous EPUB member staging")
                    anonymous=true
                    var remaining=NexusPhoneBudget.spendable(work)
                    val digest=NexusCloudRetention.readSelectedRange(context,item,scope.remote){handle->
                        active(stop)
                        SeekableZip.exactMember(handle,member.exactName).use{zip->
                            val entry=zip.getEntry(member.exactName)?:throw IOException("EPUB chapter unavailable")
                            zip.getInputStream(entry).use{input->
                                stream(entry,member.exactName,member.length,member.crc,input,stop){bytes,n->
                                    active(stop)
                                    if(n>remaining)throw MemberStagingPressure()
                                    output.write(bytes,0,n);remaining-=n
                                }
                            }
                        }
                    }
                    if(digest!=member.sha||output.channel.size()!=member.length)
                        throw IOException("Selected EPUB chapter differs from its verified original")
                    output.flush()
                    // The same private immutable descriptor is re-read in
                    // sequence, never handed to concurrent parser passes.
                    fun open():InputStream{
                        active(stop);staged.channel.position(0)
                        return object:FilterInputStream(staged){override fun close(){}}
                    }
                    return body(::open)
                }
            }
        }finally{if(!anonymous)file.delete()}
    }

    fun read(context:Context,item:NexusRegistry.Item,scope:Scope,member:Member,stop:()->Boolean):ByteArray {
        active(stop)
        return NexusCloudRetention.readSelectedRange(context,item,scope.remote){handle->
            active(stop)
            // Exact-member mode scans the validated central directory in
            // bounded windows without retaining unrelated names/entries.
            SeekableZip.exactMember(handle,member.exactName).use{zip->
                val entry=zip.getEntry(member.exactName)?:throw IOException("EPUB chapter unavailable")
                zip.getInputStream(entry).use{
                    markup(entry,member.exactName,member.length,member.crc,member.sha,it,stop)
                }
            }
        }
    }
}
