package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.openlocal.office.core.BookArchive
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.Locale
import org.json.JSONObject

/** Complete ordered markup roster, not a copy of the archive/member names
 * in Java heap. Actual reader spine comes first, remaining markup follows
 * original central-directory order. */
internal class NexusEpubPagePlan(private val scratch:NexusSpreadsheetStream.Scratch,
                                 private val db:SQLiteDatabase,
                                 private val roster:NexusZipExtraction.Roster):Closeable{
    var count=0;private set
    var spineCount=0;private set
    var readerSpineCount=0;private set
    fun spineMember(index:Int):String{
        require(index in 0 until readerSpineCount)
        val ordinal=db.rawQuery("SELECT archive_ord FROM spine WHERE seq=?",arrayOf(index.toString())).use{
            check(it.moveToFirst());it.getInt(0)
        }
        return roster.file(ordinal).originalPath()
    }
    private var proofWrites=0
    fun putProof(archiveOrdinal:Int,row:JSONObject){
        require(archiveOrdinal in 0 until roster.fileCount())
        db.execSQL("INSERT INTO proofs(archive_ord,proof) VALUES(?,?)",arrayOf<Any>(archiveOrdinal,row.toString()))
        if(++proofWrites%512==0)NexusSpreadsheetStream.available(scratch.directory)
    }
    fun proof(archiveOrdinal:Int):JSONObject?=db.rawQuery("SELECT proof FROM proofs WHERE archive_ord=?",arrayOf(archiveOrdinal.toString())).use{
        if(it.moveToFirst())JSONObject(it.getString(0))else null
    }
    fun part(index:Int):NexusZipExtraction.PagedEntry{
        require(index in 0 until count)
        val ordinal=db.rawQuery("SELECT archive_ord FROM parts WHERE part=?",arrayOf(index.toString())).use{
            check(it.moveToFirst());it.getInt(0)
        }
        return roster.file(ordinal)
    }
    fun partForArchive(ordinal:Int):Int?=db.rawQuery("SELECT part FROM parts WHERE archive_ord=?",arrayOf(ordinal.toString())).use{
        if(it.moveToFirst())it.getInt(0) else null
    }
    private fun add(entry:NexusZipExtraction.PagedEntry,spine:Boolean){
        val old=partForArchive(entry.ordinal())
        if(old!=null){
            if(spine)throw IOException("The actual source spine is ambiguous")
            return
        }
        db.execSQL("INSERT INTO parts(part,archive_ord) VALUES(?,?)",arrayOf<Any>(count,entry.ordinal()))
        count=Math.addExact(count,1)
    }
    override fun close(){try{db.close()}finally{scratch.close()}}
    companion object{
        private fun markup(entry:NexusZipExtraction.PagedEntry)=entry.path().substringAfterLast('.',"").lowercase(Locale.ROOT) in
            setOf("xhtml","html","htm","opf","ncx")
        fun open(c:Context,source:File,roster:NexusZipExtraction.Roster,contextual:Boolean,stop:()->Boolean,
                 repeatedSpine:Boolean=false):NexusEpubPagePlan{
            val scratch=NexusSpreadsheetStream.Scratch(c,"epub-translation-plans")
            var db:SQLiteDatabase?=null
            var success=false
            try{
                val sql=SQLiteDatabase.openOrCreateDatabase(File(scratch.directory,"parts.sqlite"),null)
                db=sql
                sql.execSQL("PRAGMA temp_store=FILE");sql.execSQL("PRAGMA cache_size=-4096")
                sql.execSQL("CREATE TABLE parts(part INTEGER PRIMARY KEY,archive_ord INTEGER UNIQUE NOT NULL)")
                sql.execSQL("CREATE TABLE spine(seq INTEGER PRIMARY KEY,archive_ord INTEGER NOT NULL)")
                sql.execSQL("CREATE TABLE proofs(archive_ord INTEGER PRIMARY KEY,proof TEXT NOT NULL)")
                val plan=NexusEpubPagePlan(scratch,sql,roster)
                fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()}
                var writes=0
                fun admit(entry:NexusZipExtraction.PagedEntry,spine:Boolean){
                    active();plan.add(entry,spine)
                    if(++writes%512==0){
                        sql.setTransactionSuccessful();sql.endTransaction()
                        NexusSpreadsheetStream.available(scratch.directory);sql.beginTransactionNonExclusive()
                    }
                }
                sql.beginTransactionNonExclusive()
                try{
                    if(contextual){
                        BookArchive(c,Uri.fromFile(source),true,null,BookArchive.DescriptorSource{
                            android.os.ParcelFileDescriptor.open(source,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                        }).use{book->
                            require(book.chapterCount()>0){"The actual EPUB reader has no source spine"}
                            for(i in 0 until book.chapterCount()){
                                active()
                                val member=checkNotNull(book.chapterMember(i))
                                val entry=roster.find(member)?:throw IOException("Actual source spine member unavailable")
                                require(markup(entry)){"Actual EPUB reader chapter is unsupported markup"}
                                // Download may retain a repeated actual spine
                                // member as a repeated reading position while
                                // translating its immutable markup only once.
                                sql.execSQL("INSERT INTO spine(seq,archive_ord) VALUES(?,?)",arrayOf<Any>(i,entry.ordinal()))
                                plan.readerSpineCount=Math.addExact(plan.readerSpineCount,1)
                                admit(entry,!repeatedSpine)
                            }
                            plan.spineCount=plan.count
                        }
                    }
                    for(i in 0 until roster.fileCount()){
                        active();val entry=roster.file(i)
                        if(markup(entry)||repeatedSpine&&entry.path().substringAfterLast('.',"").equals("svg",true))admit(entry,false)
                    }
                    require(plan.count>0){"EPUB contains no supported markup"}
                    sql.setTransactionSuccessful()
                }finally{if(sql.inTransaction())sql.endTransaction()}
                success=true;return plan
            }finally{if(!success){try{db?.close()}finally{scratch.close()}}}
        }
    }
}
