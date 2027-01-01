package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.system.Os
import com.openlocal.office.core.SeekableZip
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/** A private projection of an already SHA-verified complete CBZ. It does
 * not contain dialogue or pixels and cannot authorize access. Each read
 * rejoins the exact local file or authorized remote revision. Volume
 * acceptance still rehashes the complete independent files. */
internal object NexusComicPageIndex {
    data class Selection(val report:NexusComicArchiveReport.Summary,val row:NexusComicArchiveReport.Page,
                         val chain:String,val proof:JSONObject,val preview:Bitmap)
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

    /** Private originals may be removed after publication, so never
     * implicitly change to another copy between checking and drawing a page. */
    private fun <T> localPage(registry:NexusRegistry,item:NexusRegistry.Item,
                              read:(ParcelFileDescriptor)->T):T {
        fun current():File{
            val row=registry.findLocation(item.locationId,item.sha256)
            check(row!=null && row.sourceKind==item.sourceKind && row.accountKey==item.accountKey &&
                row.mime==item.mime && row.length==item.length && !registry.isPublicationStaging(item.sha256)){
                "The selected draft changed. Reopen it from the Library."
            }
            return registry.original(row)
        }
        return ParcelFileDescriptor.open(current(),ParcelFileDescriptor.MODE_READ_ONLY).use{fd->
            val before=Os.fstat(fd.fileDescriptor)
            fun confirm(){
                val now=Os.lstat(current().absolutePath)
                check(now.st_dev==before.st_dev && now.st_ino==before.st_ino && now.st_size==item.length &&
                    before.st_size==item.length && now.st_mtime==before.st_mtime && now.st_ctime==before.st_ctime){
                    "The local draft changed. Reopen it from the Library."
                }
            }
            confirm()
            read(fd).also{confirm()}
        }
    }

    /** Legacy drafts without a projection, moving publication stages and
     * providers without seek support keep the full-file verification path.
     * A changed selected revision or failed receipt must never be bypassed. */
    fun read(app:Context,item:NexusRegistry.Item,index:Int,stop:()->Boolean):Selection? {
        var owned:Bitmap?=null
        try{return verified(app,item,index,stop){stored,proof,_,open->
            val page=NexusRasterEdition.raster(app,false){open()}
            owned=page
            active(stop)
            Selection(stored.report,stored.row,stored.chain,proof,page)
        }}catch(e:Throwable){owned?.recycle();throw e}
    }

    /** Exact retained receipt and PNG member. The visitor borrows the same
     * verified archive descriptor and must finish before it closes; no
     * preview bitmap or whole historical archive is needed for rebinding. */
    internal fun <T> verified(app:Context,item:NexusRegistry.Item,index:Int,stop:()->Boolean,
                            visit:(Header,JSONObject,Long,()->java.io.InputStream)->T):T? {
        val registry=NexusRegistry(app)
        val draft=item.sha256
        val local=item.sourceKind!="cloud-verified" && registry.localPresent(item)
        if(local && registry.isPublicationStaging(draft))return null
        val stored=NexusTranslationQueue.DB(app).use{selected(it.readableDatabase,draft,index)}?:return null
        active(stop)
        val report=stored.report
        val row=stored.row
        require(registry.translationSourceMatches(draft,report.source,report.revision)){"Draft lineage changed"}
        val stem=String.format(Locale.ROOT,"%05d",index+1)
        fun inspect(handle:ParcelFileDescriptor):T?{
            val opened=try{SeekableZip(handle)}catch(e:IOException){
                if(!local && (e.cause as? android.system.ErrnoException)?.errno==android.system.OsConstants.ESPIPE)
                    return null
                throw e
            }
            return opened.use{zip->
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
                check(!image.isDirectory && image.size in 1L..NexusComicResources.PAGE_BYTES)
                fun bytesForPage()=NexusReaderBooks.Bounded(zip.getInputStream(image),image.size,{active(stop)},{},{})
                check(bytesForPage().use{NexusTranslationCheckpoint.sha(it,stop)}==row.image){
                    "The selected English page changed."
                }
                // Consume only the same checked member under this exact
                // descriptor, not a second archive or mutable ordinal.
                active(stop)
                visit(stored,proof,image.size){bytesForPage()}.also{active(stop)}
            }
        }
        val result=if(local)localPage(registry,item,::inspect) else{
                val remote=NexusCloudRetention.archiveLocation(registry,item)?:return null
                NexusCloudRetention.readSelectedRange(app,item,remote,::inspect)
            }
        active(stop)
        check(registry.translationSourceMatches(draft,report.source,report.revision)){"Draft lineage changed"}
        return result
    }
}
