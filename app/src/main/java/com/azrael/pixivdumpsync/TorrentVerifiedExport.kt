package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * User-initiated export of SELECTED, piece-verified torrents from the private
 * quarantine. The transfer service must first produce its complete security
 * review and record QUARANTINED. This code never starts libtorrent/JNI, opens
 * an executable, or claims that piece hashes constitute a malware scan.
 *
 * Files are copied through MediaStore IS_PENDING and are published only after
 * exact readback and a durable URI-bound intent. A retry reconciles the same
 * pending or published row, never a look-alike filename or a size match.
 */
internal object TorrentVerifiedExport {
    private val jobPattern=Regex("[a-f0-9]{24}")
    private fun root(c:Context)=File(c.filesDir,"torrent-jobs")

    /** Only the owner's on-screen confirmation may start publishing files. */
    fun request(a:android.app.Activity,id:String) {
        if(!jobPattern.matches(id))return
        val app=a.applicationContext
        kotlin.concurrent.thread(name="torrent-review-selection"){
            val selection=runCatching{
                check(!TorrentWorkLease.busy(app,id))
                requireQuarantine(app,id)
                TorrentRelease.selected(app,id)
            }.getOrNull()
            a.runOnUiThread{
                if(a.isFinishing || a.isDestroyed)return@runOnUiThread
                if(selection==null){
                    android.widget.Toast.makeText(a,
                        "No current verification receipt. Refresh Downloads and resume verification.",
                        android.widget.Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val confirmation=selection.proof.confirmation()
                val files=selection.files
                val overview=files.take(4).joinToString("\n"){it.path.takeLast(100)}+
                    if(files.size>4)"\n… and ${files.size-4} more" else ""
                android.app.AlertDialog.Builder(a)
                    .setTitle("Export ${files.size} selected files?")
                    .setMessage(overview+"\n\nThe selected files passed BitTorrent piece hashes and "+
                        "a preliminary filename/archive review. They have NOT been "+
                        "scanned for malware. An executable or game installer may "+
                        "still be dangerous. Copy selected files to Downloads only "+
                        "if you trust their source. No file will be opened.")
                    .setNegativeButton("Keep quarantined",null)
                    .setPositiveButton("Export selected files"){_,_->
                        runCatching {
                            checkNotNull(a.startForegroundService(android.content.Intent(a,
                                TorrentTransferService::class.java)
                                .setAction(TorrentTransferService.EXPORT)
                                .putExtra("job",id).putExtra("release",confirmation)))
                        }.onFailure {
                            android.widget.Toast.makeText(a,
                                "Export not started. The selected files remain private.",
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    }.show()
            }
        }
    }

    private fun requireQuarantine(c:Context,id:String){
        val status=File(root(c),"$id.status")
        require(status.isFile && TorrentTransfers.classifyStatus(
            status.readText(),0L,0L,System.currentTimeMillis()) in setOf("QUARANTINED","EXPORTING")){
            "Torrent is not a completed, quarantined original"
        }
    }

    fun open(a:android.app.Activity,id:String) {
        val app=a.applicationContext
        kotlin.concurrent.thread(name="torrent-export-receipts"){
            val exported=receipts(app,id)
            a.runOnUiThread{
                if(!a.isFinishing && !a.isDestroyed)choose(a,id,exported)
            }
        }
    }

    private fun choose(a:android.app.Activity,id:String,exported:List<Receipt>){
        if(exported.isEmpty()){
            android.widget.Toast.makeText(a,"No exported originals found",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val names=exported.map { it.path+
            " · "+it.size+" bytes" }.toTypedArray()
        android.app.AlertDialog.Builder(a)
            .setTitle("Verified torrent files")
            .setItems(names){_,index->
                val item=exported[index]
                val ext=item.path.substringAfterLast('.',"")
                    .lowercase(Locale.ROOT)
                val mime=MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(ext)?:"application/octet-stream"
                // Reopen only the chosen output, off the UI thread; a torrent
                // can contain thousands of very large files.
                kotlin.concurrent.thread(name="torrent-export-readback"){
                    val verified=stillPublished(a.applicationContext,item)
                    if(verified&&TorrentLibraryCopy.mime(item.path)!=null){
                        TorrentLibraryCopy.review(a,id,item){openVerified(a,item,mime)}
                        return@thread
                    }
                    a.runOnUiThread{
                        if(a.isFinishing || a.isDestroyed)return@runOnUiThread
                        if(!verified){
                            android.widget.Toast.makeText(a,
                                "Export changed or is unavailable. The private original was not removed.",
                                android.widget.Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        openVerified(a,item,mime)
                    }
                }
            }.setNegativeButton("Close",null).show()
    }

    private fun openVerified(a:android.app.Activity,item:Receipt,mime:String) {
        runCatching {
            // Verification establishes original integrity, not a
            // right to launch an installer or an external handler.
            // Unsupported files remain exported and untouched.
            com.asterion.nexus.NexusFileOpen.openSaved(a,Uri.parse(item.uri),mime,
                item.path.substringAfterLast('/'))
        }.onFailure {
            android.widget.Toast.makeText(a,
                "Cannot open verified original: "+(it.message?:"native viewer unavailable"),
                android.widget.Toast.LENGTH_LONG).show()
        }
    }

    data class Receipt(val path:String,val uri:String,val size:Long,val sha256:String,
                       val prepared:Boolean=false,val ticket:String=""){
        init{
            require(TorrentExportPathPolicy.valid(path)&&size>=0L&&sha256.matches(Regex("[a-f0-9]{64}")))
            require(ticket.isEmpty()||prepared&&ticket.length==36&&java.util.UUID.fromString(ticket).toString()==ticket)
            if(uri.isEmpty())require(ticket.isNotEmpty())
            else{
                val parsed=Uri.parse(uri)
                require(parsed.scheme=="content"&&parsed.authority==MediaStore.AUTHORITY&&
                    parsed.pathSegments.size==3&&parsed.pathSegments[1]=="downloads"&&
                    parsed.lastPathSegment?.toLongOrNull()!=null&&parsed.query==null&&parsed.fragment==null)
            }
        }
    }

    private fun readLedger(c:Context,id:String,writer:Boolean):List<Receipt> {
        require(jobPattern.matches(id))
        val file=File(root(c),"$id.export.json")
        // Only the single service writer may recover AtomicFile backups.
        // Never translate a malformed or inaccessible ledger to “not exported”.
        val data=if(writer) {
            if(!file.exists() && !File(file.path+".bak").exists())return emptyList()
            android.util.AtomicFile(file).openRead().bufferedReader().use{it.readText()}
        }else file.readText()
        val ledger=JSONObject(data)
        require(ledger.getString("job")==id){"Export receipt belongs to a different job"}
        val items=ledger.getJSONArray("files")
        val paths=HashSet<String>()
        val uris=HashSet<String>()
        return (0 until items.length()).map { index->
            val item=items.getJSONObject(index)
            val row=Receipt(item.getString("path"),item.getString("uri"),
                item.getLong("size"),item.getString("sha256"),
                if(item.has("prepared"))item.getBoolean("prepared") else false)
            require(paths.add(row.path)&&uris.add(row.uri)){
                "Export receipt is inconsistent; private originals retained"
            }
            row
        }
    }

    fun receipts(c:Context,id:String):List<Receipt> =
        runCatching {
            require(jobPattern.matches(id))
            TorrentMediaJournal(c,id).use{
                if(it.imported())it.published() else readLedger(c,id,false).filterNot{row->row.prepared}
            }
        }.getOrDefault(emptyList())

    internal fun published(c:Context,id:String,uri:String):Receipt?{
        require(jobPattern.matches(id))
        return TorrentMediaJournal(c,id).use{
            if(it.imported())it.published(uri)
            else readLedger(c,id,false).singleOrNull{row->!row.prepared&&row.uri==uri}
        }
    }

    private fun pending(c:Context,uri:Uri):Boolean =
        c.contentResolver.query(uri,arrayOf(MediaStore.Downloads.IS_PENDING),null,null,null)
            ?.use{cursor->
                check(cursor.moveToFirst() && !cursor.isNull(0)){"The recorded export is unavailable"}
                val value=cursor.getInt(0)
                check(value in 0..1 && !cursor.moveToNext()){"Ambiguous export state"}
                value==1
            }?:throw IOException("Cannot read the recorded export state")

    private fun readBack(c:Context,row:Receipt,active:()->Unit={}):Boolean =
        c.contentResolver.openInputStream(Uri.parse(row.uri))?.use {
            TorrentExportIntegrity.matches(it,row.size,row.sha256,active)
        }?:false

    internal fun stillPublished(c:Context,receipt:Receipt,active:()->Unit={}):Boolean=runCatching {
        !receipt.prepared && !pending(c,Uri.parse(receipt.uri)) && readBack(c,receipt,active)
    }.getOrDefault(false)

    /** PREPARED is durable *before* IS_PENDING is cleared. A failed update
     * can mean the provider committed without returning a result. In either
     * case retain the record and re-open this URI only on the next attempt. */
    private fun finishPrepared(c:Context,row:Receipt,
                               journal:TorrentMediaJournal,checkActive:()->Unit){
        check(row.ticket.isEmpty()&&row.uri.isNotEmpty())
        val uri=Uri.parse(row.uri)
        val hidden=pending(c,uri)
        check(!hidden || row.prepared){"Previously published export is no longer visible"}
        check(readBack(c,row,checkActive)){"Export bytes changed; private original retained"}
        if(hidden){
            checkActive()
            val update=ContentValues().apply{
                put(MediaStore.Downloads.DISPLAY_NAME,row.path.substringAfterLast('/'))
                put(MediaStore.Downloads.IS_PENDING,0)
            }
            check(c.contentResolver.update(uri,update,null,null)==1){
                "Could not confirm publication. Retry to recheck this export."
            }
            check(!pending(c,uri) && readBack(c,row,checkActive)){"Published export could not be verified"}
        }
        if(row.prepared)journal.advance(row,row.copy(prepared=false))
    }

    /** Can only be invoked by the foreground service after the owner accepts
     * the real "not malware scanned" confirmation in the Activity.
     */
    fun publish(c:Context,id:String,confirmation:String,onProgress:(Int,Int)->Unit):Int {
        require(jobPattern.matches(id)){"Invalid torrent job"}
        requireQuarantine(c,id)
        val selected=TorrentRelease.selected(c,id,confirmation)
        val prefs=c.getSharedPreferences("torrent_transfers",Context.MODE_PRIVATE)
        val choice=TorrentDeferredSelection.read(id,prefs.all,deferred=false)
        check(choice!=null&&choice.folder==selected.proof.folder&&choice.indices==selected.proof.indices){
            "The owner-selected file choice has changed"
        }
        onProgress(0,selected.files.size)
        val destination=File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?:c.filesDir,"torrent-data/$id").canonicalFile
        fun checkActive(){
            if(Thread.currentThread().isInterrupted || TorrentTransfers.isMarkedCancelled(c,id) ||
                prefs.getBoolean("job_paused_$id",false))
                throw IOException("Export stopped. Previously published files retained.")
        }
        return TorrentMediaJournal(c,id).use{journal->
            journal.importLegacy{readLedger(c,id,true)}
            val pending=TorrentPendingCopy(c,id,journal)
            var done=0
            for((index,item) in selected.files.withIndex()){
                checkActive()
                val path=item.path
                val size=item.size
                val expected=selected.proof.hashes[index]
                require(size>=0L && TorrentExportPathPolicy.valid(path)){
                    "Unsafe torrent file path"
                }
                val source=File(destination,path).canonicalFile
                require(source.path.startsWith(destination.path+File.separator) &&
                    source.isFile && source.length()==size){
                    "Missing or incomplete selected torrent original: $path"
                }
                // Static review is NOT an antivirus scan; suspicious path or
                // archive structures are blocked before public publishing.
                val reviewResult=TorrentQuarantineGate.preliminaryReview(source,path)
                require(!reviewResult.startsWith("SUSPICIOUS")){
                    "Unsafe quarantine contents: $path"
                }
                val old=journal.current(path)
                if(old!=null){
                    check(old.size==size && old.sha256==expected){
                        "Recorded export does not match this selected original"
                    }
                    if(old.ticket.isEmpty())check(TorrentRelease.digest(source,::checkActive)==expected){
                        "Original changed since its private integrity review"
                    }
                }
                checkActive()
                val row=old?:journal.reserve(path,size,expected)
                val prepared=if(row.ticket.isNotEmpty())pending.resume(row,source,::checkActive) else row
                finishPrepared(c,prepared,journal,::checkActive)
                done++
                onProgress(done,selected.files.size)
                DownloadStateSignals.changed(c)
            }
            done
        }
    }
}

internal object TorrentExportIntegrity {
    fun matches(input:InputStream,size:Long,expected:String,active:()->Unit={}):Boolean {
        if(size<0 || !expected.matches(Regex("[a-f0-9]{64}")))return false
        val hash=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(131_072)
        var remaining=size
        while(true){
            active()
            if(Thread.currentThread().isInterrupted)throw IOException("Torrent readback interrupted")
            val count=input.read(buffer)
            if(count<0)break
            if(count==0 || count>remaining)return false
            hash.update(buffer,0,count)
            remaining-=count
        }
        return remaining==0L && hash.digest().joinToString(""){"%02x".format(it)}==expected
    }
}

internal object TorrentExportPathPolicy {
    /** Reject paths unsuitable for MediaStore or Android path segments.
     * Metadata was originally validated by BencodedTorrentManifest too.
     */
    fun valid(path:String):Boolean {
        if(path.isBlank() || path.length>4096 ||
            path.startsWith("/") || '\\' in path)return false
        val segments=path.split('/')
        return segments.size in 1..48 && segments.all { part->
            part.isNotBlank() && part!="." && part!=".." &&
            part.length<=255 && ':' !in part &&
            part.none { it.code<32 || it.code==127 || it=='\u202e' ||
                it=='\u202d' || it=='\u2066' || it=='\u2067' }
        }
    }
}
