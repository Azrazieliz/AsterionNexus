package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.SeekableZip
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** In-memory schema fixture: no remote or owner material is needed. */
object NexusEpubRangeProofFixture {
    /** Exercise the real random-access descriptor adapter, not an already
     * populated ZipEntry. No provider, network or translation is required. */
    fun verifiedRange(context:android.content.Context){
        val source=File.createTempFile("epub-member-",".zip",context.cacheDir)
        try{
            val body="<p>海辺の道</p>".toByteArray(Charsets.UTF_8)
            val crc=CRC32().apply{update(body)}.value
            val digest=body.inputStream().use{NexusTranslationCheckpoint.sha(it){false}}
            val methods=listOf(ZipEntry.STORED,ZipEntry.DEFLATED)
            ZipOutputStream(source.outputStream()).use{zip->
                // At the largest window the first chapter's 46-byte
                // directory header starts 32 bytes before a range boundary.
                // The smaller preview budget must still refuse this index.
                val comment="x".repeat(32717)
                repeat(32){index->
                    val filler=ZipEntry(index.toString().padStart(4,'0'))
                    filler.comment=comment
                    zip.putNextEntry(filler)
                    zip.closeEntry()
                }
                methods.forEach{method->
                    val member=ZipEntry("OPS/$method.xhtml")
                    member.method=method
                    if(method==ZipEntry.STORED){
                        member.size=body.size.toLong()
                        member.compressedSize=body.size.toLong()
                        member.crc=crc
                    }
                    zip.putNextEntry(member)
                    zip.write(body)
                    zip.closeEntry()
                }
            }
            ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY).use{fd->
                check(runCatching{SeekableZip(fd,40,65536L).use{}}.isFailure)
                SeekableZip(fd).use{zip->
                    methods.forEach{method->
                        val name="OPS/$method.xhtml"
                        val entry=checkNotNull(zip.getEntry(name))
                        check(entry.method==method && entry.crc==crc)
                        fun chapter(checksum:Long)=zip.getInputStream(entry).use{
                            NexusEpubSourceSlices.markup(entry,name,body.size.toLong(),checksum,digest,it){false}
                        }
                        check(chapter(crc).contentEquals(body))
                        check(runCatching{chapter(crc xor 1L)}.isFailure)
                    }
                }
            }
        }finally{source.delete()}
    }

    fun verify(){
        SQLiteDatabase.create(null).use { db->
            NexusEpubSourceSlices.install(db)
            val member="0".repeat(64)
            db.execSQL("""INSERT INTO epub_source_parts(source_sha,run,scope,part,total,exact_name,bytes,crc,member_sha)
                VALUES('book','edition','current',1,3,'chapter.xhtml',22,99,?)""",arrayOf(member))
            fun lookup(source:String="book",revision:String="edition",account:String="current",index:Int=1)=
                NexusEpubSourceSlices.selected(db,source,revision,account,index)
            check(lookup()?.sha==member)
            check(lookup(source="different")==null)
            check(lookup(revision="stale")==null)
            check(lookup(account="changed")==null)
            check(lookup(index=2)==null)
            db.execSQL("UPDATE epub_source_parts SET total=1")
            check(runCatching { lookup() }.isFailure)
        }
    }
}
