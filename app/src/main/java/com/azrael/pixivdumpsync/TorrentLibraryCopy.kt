package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.widget.Toast
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.asterion.nexus.NexusDownloadNotice
import com.asterion.nexus.NexusFileOpen
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusPhoneBudget
import com.asterion.nexus.NexusRegistry
import com.azrael.pixivdumpsync.TorrentVerifiedExport.Receipt
import java.io.FilterInputStream
import java.io.InterruptedIOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Export permission is for Downloads only. Keeping another local copy is an
 * explicit per-original choice. No cloud, follow, learning or app-install
 * authority is inferred, and a failed Library copy never replays the torrent. */
internal object TorrentLibraryCopy {
    private val types=mapOf(
        "png" to "image/png","jpg" to "image/jpeg","jpeg" to "image/jpeg","webp" to "image/webp",
        "gif" to "image/gif","avif" to "image/avif",
        "mp4" to "video/mp4","m4v" to "video/mp4","webm" to "video/webm","mov" to "video/quicktime",
        "mkv" to "video/x-matroska","avi" to "video/x-msvideo",
        "mp3" to "audio/mpeg","m4a" to "audio/mp4","ogg" to "audio/ogg","opus" to "audio/opus",
        "wav" to "audio/wav","flac" to "audio/flac","epub" to "application/epub+zip",
        "pdf" to "application/pdf","cbz" to "application/vnd.comicbook+zip"
    )
    internal fun mime(path:String):String?{
        if(!TorrentExportPathPolicy.valid(path)||TorrentContentRisk.reviewReason(path)!=null)return null
        return types[path.substringAfterLast('.',"").lowercase(Locale.ROOT)]
    }
    internal fun key(job:String,row:Receipt):String{
        require(job.matches(Regex("[0-9a-f]{24}"))&&!row.prepared)
        return "torrent-local:"+TorrentRelease.digest(
            listOf(job,row.path,row.uri,row.size.toString(),row.sha256).joinToString("\u0000").toByteArray())
    }
    internal fun saved(context:Context,source:String,row:Receipt):NexusRegistry.Item?{
        val registry=NexusRegistry(context)
        val item=registry.findSourceIdentity("torrent-local","device",source)?:return null
        check(item.sha256==row.sha256&&item.length==row.size)
        return item.takeIf{registry.verifyOriginal(it)}
    }

    /** Called off-main after SHA readback of the chosen exported original. */
    fun review(a:Activity,job:String,row:Receipt,open:()->Unit){
        val c=a.applicationContext
        val source=key(job,row)
        val previous=runCatching{saved(c,source,row)}.getOrNull()
        val manager=WorkManager.getInstance(c)
        val last=runCatching{manager.getWorkInfosForUniqueWork(source).get(5,TimeUnit.SECONDS)}.getOrNull()
        val task=last?.firstOrNull{!it.state.isFinished}
        val failure=last?.firstOrNull{it.state==WorkInfo.State.FAILED}?.outputData?.getString("problem")
        val state=when{
            previous!=null->"A verified local copy is in Library."
            task!=null->"Saving a local copy. You can stop this copy without removing the export."
            failure!=null->failure
            else->"Keep in Library saves a separate local copy. It does not upload or replace the original."
        }
        a.runOnUiThread{
            if(a.isFinishing||a.isDestroyed)return@runOnUiThread
            AlertDialog.Builder(a).setTitle(row.path.substringAfterLast('/'))
                .setMessage("${row.size} bytes · Not malware-scanned.\n\n$state")
                .setNegativeButton("Close",null)
                .setPositiveButton("Open export"){_,_->open()}.apply{
                    when{
                        previous!=null->setNeutralButton("Open Library copy"){_,_->
                            runCatching{NexusFileOpen.openSaved(a,NexusLibraryProvider.uriForItem(c,previous),
                                previous.mime,previous.displayName)}.onFailure{
                                Toast.makeText(a,"Reopen Library to check this copy",Toast.LENGTH_LONG).show()
                            }
                        }
                        task!=null->setNeutralButton("Stop copy"){_,_->manager.cancelWorkById(task.id)}
                        else->setNeutralButton(if(failure==null)"Keep in Library" else "Retry copy"){_,_->
                            val request=OneTimeWorkRequestBuilder<TorrentLibraryCopyWorker>()
                                .setInputData(workDataOf("job" to job,"uri" to row.uri,"source" to source)).build()
                            kotlin.concurrent.thread(name="torrent-keep-original"){
                                val retained=runCatching{
                                    manager.enqueueUniqueWork(source,ExistingWorkPolicy.KEEP,request)
                                        .result.get(15,TimeUnit.SECONDS)
                                }.isSuccess
                                a.runOnUiThread{
                                    if(!a.isFinishing&&!a.isDestroyed)Toast.makeText(a,
                                        if(retained)"Library copy requested. Select this export again to check it."
                                        else "Copy not confirmed. Reopen this export before retrying.",
                                        Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }.show()
        }
    }
}

class TorrentLibraryCopyWorker(c:Context,params:WorkerParameters):Worker(c,params){
    override fun doWork():Result{
        fun failed(message:String)=Result.failure(workDataOf("problem" to message))
        val c=applicationContext
        val job=inputData.getString("job")?.takeIf{it.matches(Regex("[0-9a-f]{24}"))}
            ?:return failed("Choose this export again.")
        val source=inputData.getString("source")?:return failed("Missing export receipt.")
        val uri=inputData.getString("uri")?:return failed("Missing export address.")
        return try{
            val row=TorrentVerifiedExport.published(c,job,uri)
                ?:return failed("The recorded original is no longer available.")
            check(TorrentLibraryCopy.key(job,row)==source)
            val type=TorrentLibraryCopy.mime(row.path)?:return failed("Unsupported original type.")
            val channel="nexus-local-originals"
            val notifications=c.getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(NotificationChannel(channel,"Library copies",NotificationManager.IMPORTANCE_LOW))
            val notice=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Nexus · Saving a Library copy")
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true).setOngoing(true)
                .setContentIntent(NexusDownloadNotice.source(c,com.asterion.nexus.NexusNoticeSource.TORRENTS))
                .addAction(Notification.Action.Builder(null,"Stop copy",
                    WorkManager.getInstance(c).createCancelPendingIntent(id)).build()).build()
            setForegroundAsync(ForegroundInfo(0x20000000 or (id.hashCode() and 0xfffffff),
                notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get(15,TimeUnit.SECONDS)
            fun active(){
                if(isStopped||Thread.currentThread().isInterrupted||TorrentTransfers.isMarkedCancelled(c,job))
                    throw InterruptedIOException("Library copy stopped")
            }
            active()
            if(TorrentLibraryCopy.saved(c,source,row)!=null)return Result.success()
            if(row.size>NexusPhoneBudget.spendable(c.filesDir))
                return failed("Not enough free phone storage for the Library copy. The export is unchanged.")
            val location=Uri.parse(uri)
            val name=row.path.substringAfterLast('/')
            if(!TorrentVerifiedExport.stillPublished(c,row,::active))
                return failed("The export changed or is unavailable. Original retained.")
            val format=OriginalFileReceipt.verifyUri(c,location,name)
            if(!format.valid||format.bytes!=row.size)
                return failed("This file does not match its named format. It was not added.")
            if(type=="application/epub+zip"){
                val matches=c.contentResolver.openInputStream(location)?.use{input->
                    java.util.zip.ZipInputStream(input.buffered()).use{archive->
                        val first=archive.nextEntry
                        if(first?.name!="mimetype")false else{
                            val bytes=ByteArray(20)
                            java.io.DataInputStream(archive).readFully(bytes)
                            archive.read()==-1&&bytes.contentEquals(type.toByteArray(Charsets.US_ASCII))
                        }
                    }
                }
                if(matches!=true)return failed("EPUB type could not be verified.")
            }
            active()
            val registry=NexusRegistry(c)
            c.contentResolver.openInputStream(location)?.use{input->
                val checked=object:FilterInputStream(input){
                    override fun read(b:ByteArray,off:Int,len:Int):Int{
                        active()
                        return super.read(b,off,len)
                    }
                    override fun read():Int{active();return super.read()}
                }
                registry.ingest(checked,name,type,"torrent-local","device",source,row.size,row.sha256)
            }?:return failed("Export could not be reopened.")
            checkNotNull(TorrentLibraryCopy.saved(c,source,row))
            DownloadStateSignals.changed(c)
            Result.success()
        }catch(_:Exception){
            failed("Local copy not confirmed. The Downloads export has not been removed.")
        }
    }
}
