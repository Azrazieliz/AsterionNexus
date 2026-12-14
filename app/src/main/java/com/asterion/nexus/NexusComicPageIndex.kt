package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.openlocal.office.core.SeekableZip
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/** A private projection of an already SHA-verified complete CBZ. It does
 * not contain dialogue or pixels and cannot authorize access. A chosen
 * remote copy must still be resolved, authorized and rechecked per read. */
internal object NexusComicPageIndex {
    data class Selection(val report:NexusComicArchiveReport.Summary,val row:NexusComicArchiveReport.Page,
                         val chain:String,val proof:JSONObject)
    internal data class Header(val report:NexusComicArchiveReport.Summary,val row:NexusComicArchiveReport.Page,
                              val chain:String)
    private val sha=Regex("[a-f0-9]{64}")
    private const val MAX_RECEIPT=8L*1024*1024
    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE comic_page_sets(draft TEXT PRIMARY KEY,source TEXT NOT NULL,
            revision TEXT NOT NULL,pages INTEGER NOT NULL,letters INTEGER NOT NULL,
            unresolved INTEGER NOT NULL,sequence TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE comic_page_members(draft TEXT NOT NULL,page INTEGER NOT NULL,
            width INTEGER NOT NULL,height INTEGER NOT NULL,image TEXT NOT NULL,receipt TEXT NOT NULL,
            PRIMARY KEY(draft,page)) WITHOUT ROWID""")
    }

    private fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Page review closed")
    }
    /** Populate once at the final sealed handoff, or after an older draft's
     * full proof has been checked on first review. A cache failure never
     * invalidates a good independent draft or a prior committed page set. */
    fun remember(app:Context,archive:File,draft:String,source:String,revision:String,count:Int,stop:()->Boolean){
        if(count<=0 || count*2L+1>250000L || !sha.matches(draft) || !sha.matches(source))return
        try{
            active(stop)
            if(NexusPhoneBudget.spendable(app.noBackupFilesDir)<count*640L+1024*1024)return
            var checkedAt=android.os.SystemClock.elapsedRealtime()
            val checkCapture={
                val now=android.os.SystemClock.elapsedRealtime()
                if(now-checkedAt>=100L){active(stop);checkedAt=now}
                Thread.currentThread().isInterrupted
            }
            NexusTranslationQueue.DB(app).use{helper->
                val db=helper.writableDatabase
                if(db.rawQuery("SELECT 1 FROM comic_page_sets WHERE draft=? AND source=? AND revision=?",
                    arrayOf(draft,source,revision)).use{it.moveToFirst()})return
                ZipFile(archive).use{zip->
                    db.beginTransactionNonExclusive()
                    try{
                        val chain=NexusComicAcceptance.Sequence()
                        db.delete("comic_page_members","draft=?",arrayOf(draft))
                        val report=db.compileStatement("""INSERT INTO comic_page_members
                            (draft,page,width,height,image,receipt) VALUES(?,?,?,?,?,?)""").use{insert->
                            insert.bindString(1,draft)
                            NexusComicArchiveReport.read(zip,checkCapture){page->
                                chain.add(page.number,page.receipt)
                                insert.bindLong(2,page.number.toLong());insert.bindLong(3,page.width.toLong())
                                insert.bindLong(4,page.height.toLong());insert.bindString(5,page.image)
                                insert.bindString(6,page.receipt);insert.execute()
                            }
                        }
                        check(report!=null && report.source==source && report.revision==revision && report.count==count)
                        db.execSQL("""INSERT OR REPLACE INTO comic_page_sets
                            (draft,source,revision,pages,letters,unresolved,sequence) VALUES(?,?,?,?,?,?,?)""",
                            arrayOf(draft,source,revision,count,report.replaced,report.unresolved,chain.finish()))
                        active(stop)
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                }
            }
        }catch(e:InterruptedIOException){throw e}
        catch(e:InterruptedException){throw e}
        catch(_:Exception){active(stop)} // Full immutable verification remains available.
    }

    internal fun selected(db:SQLiteDatabase,draft:String,index:Int):Header? =
        db.rawQuery("""SELECT s.source,s.revision,s.pages,s.letters,s.unresolved,s.sequence,
            p.width,p.height,p.image,p.receipt FROM comic_page_sets s
            JOIN comic_page_members p ON p.draft=s.draft WHERE s.draft=? AND p.page=?""",
            arrayOf(draft,index.toString())).use{c->
            if(!c.moveToFirst())return@use null
            val report=NexusComicArchiveReport.Summary(c.getString(0),c.getString(1),c.getInt(2),c.getInt(3),c.getInt(4))
            val row=NexusComicArchiveReport.Page(index,c.getInt(6),c.getInt(7),c.getString(8),c.getString(9))
            val chain=c.getString(5)
            require(index in 0 until report.count && row.width>0 && row.height>0 &&
                listOf(report.source,row.image,row.receipt,chain).all{sha.matches(it)})
            Header(report,row,chain)
        }

    /** Only a provider that cannot seek may fall back to whole-file intake.
     * A changed selected revision or failed receipt must never be bypassed. */
    fun read(app:Context,item:NexusRegistry.Item,index:Int,stop:()->Boolean):Selection? {
        val registry=NexusRegistry(app)
        val draft=item.sha256
        if(item.sourceKind!="cloud-verified" && registry.localPresent(item))return null
        val remote=NexusCloudRetention.archiveLocation(registry,item)?:return null
        val stored=NexusTranslationQueue.DB(app).use{selected(it.readableDatabase,draft,index)}?:return null
        active(stop)
        val report=stored.report
        val row=stored.row
        require(registry.translationSourceMatches(draft,report.source,report.revision)){"Draft lineage changed"}
        val stem=String.format(Locale.ROOT,"%05d",index+1)
        return NexusCloudRetention.readSelectedRange(app,item,remote){handle->
            val opened=try{SeekableZip(handle)}catch(e:IOException){
                if(e.cause is android.system.ErrnoException &&
                    (e.cause as android.system.ErrnoException).errno==android.system.OsConstants.ESPIPE)
                    return@readSelectedRange null
                throw e
            }
            opened.use{zip->
                check(zip.size()==item.length)
                val receipt=checkNotNull(zip.getEntry("nexus-review/pages/$stem.json")){"Missing page evidence"}
                check(!receipt.isDirectory && receipt.size in 1L..MAX_RECEIPT)
                val bytes=ByteArray(receipt.size.toInt())
                zip.getInputStream(receipt).use{input->
                    var pos=0
                    while(pos<bytes.size){
                        active(stop)
                        val n=input.read(bytes,pos,minOf(65536,bytes.size-pos))
                        check(n>0){"Incomplete page evidence"}
                        pos+=n
                    }
                    check(input.read()==-1)
                }
                val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
                check(digest==row.receipt){"Comic review evidence changed"}
                val proof=JSONObject(String(bytes,Charsets.UTF_8))
                check(proof.getString("source")==report.source && proof.getString("revision")==report.revision &&
                    proof.getInt("page")==index && proof.getString("sha256")==row.image &&
                    proof.getInt("width")==row.width && proof.getInt("height")==row.height){"Review page differs from the selected draft"}
                val image=checkNotNull(zip.getEntry("$stem.png")){"Missing reviewed image"}
                check(!image.isDirectory && image.size in 1L..NexusComicResources.PAGE_BYTES &&
                    zip.getInputStream(image).use{NexusTranslationCheckpoint.sha(it,stop)}==row.image){
                    "The selected English page changed."
                }
                active(stop)
                Selection(report,row,stored.chain,proof)
            }
        }
    }
}
