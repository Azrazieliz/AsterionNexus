package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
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
        val exported=receipts(a,id)
        if(exported.isEmpty()){
            android.widget.Toast.makeText(a,"No exported originals found",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val names=exported.map { it.path.substringAfterLast('/')+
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
                       val prepared:Boolean=false)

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
            val uri=Uri.parse(row.uri)
            require(TorrentExportPathPolicy.valid(row.path) && paths.add(row.path) &&
                uris.add(row.uri) && row.size>=0 && row.sha256.matches(Regex("[a-f0-9]{64}")) &&
                uri.scheme=="content" && uri.authority==MediaStore.AUTHORITY &&
                uri.pathSegments.size==3 && uri.pathSegments[1]=="downloads" &&
                uri.lastPathSegment?.toLongOrNull()!=null && uri.query==null && uri.fragment==null
            ){"Export receipt is inconsistent; private originals retained"}
            row
        }
    }

    fun receipts(c:Context,id:String):List<Receipt> =
        runCatching { readLedger(c,id,false).filterNot{it.prepared} }.getOrDefault(emptyList())

    private fun pending(c:Context,uri:Uri):Boolean =
        c.contentResolver.query(uri,arrayOf(MediaStore.Downloads.IS_PENDING),null,null,null)
            ?.use{cursor->
                check(cursor.moveToFirst() && !cursor.isNull(0)){"The recorded export is unavailable"}
                val value=cursor.getInt(0)
                check(value in 0..1 && !cursor.moveToNext()){"Ambiguous export state"}
                value==1
            }?:throw IOException("Cannot read the recorded export state")

    private fun readBack(c:Context,row:Receipt):Boolean =
        c.contentResolver.openInputStream(Uri.parse(row.uri))?.use {
            TorrentExportIntegrity.matches(it,row.size,row.sha256)
        }?:false

    private fun stillPublished(c:Context,receipt:Receipt):Boolean=runCatching {
        !receipt.prepared && !pending(c,Uri.parse(receipt.uri)) && readBack(c,receipt)
    }.getOrDefault(false)

    /** PREPARED is durable *before* IS_PENDING is cleared. A failed update
     * can mean the provider committed without returning a result. In either
     * case retain the record and re-open this URI only on the next attempt. */
    private fun finishPrepared(c:Context,id:String,row:Receipt,
                               existing:MutableMap<String,Receipt>,checkActive:()->Unit){
        val uri=Uri.parse(row.uri)
        val hidden=pending(c,uri)
        check(!hidden || row.prepared){"Previously published export is no longer visible"}
        check(readBack(c,row)){"Export bytes changed; private original retained"}
        if(hidden){
            checkActive()
            val update=ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)}
            check(c.contentResolver.update(uri,update,null,null)==1){
                "Could not confirm publication. Retry to recheck this export."
            }
            check(!pending(c,uri) && readBack(c,row)){"Published export could not be verified"}
        }
        if(row.prepared){
            existing[row.path]=row.copy(prepared=false)
            save(c,id,existing.values.toList())
        }
    }

    private fun save(c:Context,id:String,receipts:List<Receipt>) {
        val json=JSONObject().apply {
            put("job",id)
            put("files",JSONArray().apply {
                receipts.forEach { row->
                    put(JSONObject().apply {
                        put("path",row.path);put("uri",row.uri)
                        put("size",row.size);put("sha256",row.sha256);put("prepared",row.prepared)
                    })
                }
            })
        }
        val atomic=android.util.AtomicFile(File(root(c),"$id.export.json"))
        val stream=atomic.startWrite()
        try{
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        }catch(t:Throwable){atomic.failWrite(stream);throw t}
        check(readLedger(c,id,true)==receipts){"Export receipt could not be retained"}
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
        val existing=readLedger(c,id,true).associateBy{it.path}.toMutableMap()
        fun checkActive(){
            if(Thread.currentThread().isInterrupted || TorrentTransfers.isMarkedCancelled(c,id) ||
                prefs.getBoolean("job_paused_$id",false))
                throw IOException("Export stopped. Previously published files retained.")
        }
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
            val old=existing[path]
            if(old!=null){
                check(old.size==size && old.sha256==expected &&
                    TorrentRelease.digest(source,::checkActive)==expected){"Selected original no longer matches the recorded export"}
                checkActive()
                finishPrepared(c,id,old,existing,::checkActive)
                done++;onProgress(done,selected.files.size);continue
            }
            val targetName=path.substringAfterLast('/')
            val parent=path.substringBeforeLast('/',"")
            val relative=Environment.DIRECTORY_DOWNLOADS+
                "/Asterion/Torrents/$id/"+
                if(parent.isEmpty())"" else "$parent/"
            val ext=targetName.substringAfterLast('.',"").lowercase(Locale.ROOT)
            val mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?:"application/octet-stream"
            val values=ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME,targetName)
                put(MediaStore.Downloads.MIME_TYPE,mime)
                put(MediaStore.Downloads.RELATIVE_PATH,relative)
                put(MediaStore.Downloads.IS_PENDING,1)
            }
            val resolver=c.contentResolver
            checkActive()
            val uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)
                ?:throw IOException("MediaStore rejected selected file: $targetName")
            var retaining=false
            try{
                val hash=MessageDigest.getInstance("SHA-256")
                val transferred=DigestInputStream(source.inputStream()
                    .buffered(131_072),hash).use{input->
                    resolver.openOutputStream(uri,"w")?.use{output->
                        val buffer=ByteArray(131_072)
                        var count=0L
                        while(true){
                            checkActive()
                            val read=input.read(buffer)
                            if(read<0)break
                            output.write(buffer,0,read)
                            count+=read
                            if(count>size)throw IOException("Original grew during export")
                        }
                        output.flush()
                        count
                    }?:throw IOException("Cannot write selected file")
                }
                require(transferred==size && source.length()==size){
                    "Selected torrent original changed during export"
                }
                val digest=hash.digest().joinToString(""){"%02x".format(it)}
                check(digest==expected){"Selected source changed since its private integrity review"}
                val prepared=Receipt(path,uri.toString(),size,digest,prepared=true)
                check(pending(c,uri) && readBack(c,prepared)){"Pending export failed readback"}
                checkActive()
                existing[path]=prepared
                // Do not delete the row after attempting any durable write:
                // even a readback failure can leave a committed intent.
                retaining=true
                save(c,id,existing.values.toList())
                finishPrepared(c,id,prepared,existing,::checkActive)
                done++
                onProgress(done,selected.files.size)
                DownloadStateSignals.changed(c)
            }catch(t:Throwable){
                if(!retaining)runCatching{if(pending(c,uri))resolver.delete(uri,null,null)}
                throw t
            }
        }
        return done
    }
}

internal object TorrentExportIntegrity {
    fun matches(input:InputStream,size:Long,expected:String):Boolean {
        if(size<0 || !expected.matches(Regex("[a-f0-9]{64}")))return false
        val hash=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(131_072)
        var remaining=size
        while(true){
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
