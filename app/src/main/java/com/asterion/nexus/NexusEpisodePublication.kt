package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduCloudScheduler
import com.azrael.pixivdumpsync.NduSettings
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** The renderer and cloud transfer are independent durable lifecycles.
 * Reopening/retrying a failed upload never needs to reacquire or assemble
 * the episode sources again. */
internal object NexusEpisodePublication {
    data class Destination(val browser:String,val parent:String,val folderId:Long?=null,val upload:String?=null,
                           val policy:Long=0L)
    private fun file(c:Context,item:NexusRegistry.Item):AtomicFile {
        require(item.locationId>0&&NexusAssemblyRequest.HEX.matches(item.sha256))
        val root=File(c.noBackupFilesDir,"episode-publications")
        check(root.isDirectory||root.mkdirs()||root.isDirectory)
        return AtomicFile(File(root,"${item.sha256}-${item.locationId}.json"))
    }
    fun read(c:Context,item:NexusRegistry.Item):Destination?{
        val target=file(c,item)
        if(!target.baseFile.isFile)return null
        val row=JSONObject(String(target.readFully(),Charsets.UTF_8))
        check(row.getString("sha")==item.sha256&&row.getLong("location")==item.locationId&&row.getString("name")==item.displayName)
        return Destination(row.getString("browser"),row.getString("parent"),
            row.optLong("folder").takeIf{it>0},row.optString("upload").takeIf{it.isNotBlank()},row.optLong("policy"))
    }
    @Synchronized fun retain(c:Context,item:NexusRegistry.Item,browser:String,parent:String):Destination{
        val prior=read(c,item)
        if(prior!=null){check(prior.browser==browser&&prior.parent==parent){"Saved assembly destination changed"};return prior}
        val row=Destination(browser,parent)
        write(c,item,row);return row
    }
    @Synchronized private fun write(c:Context,item:NexusRegistry.Item,destination:Destination){
        val data=JSONObject().put("sha",item.sha256).put("location",item.locationId).put("name",item.displayName)
            .put("browser",destination.browser).put("parent",destination.parent)
            .put("folder",destination.folderId?:0L).put("upload",destination.upload.orEmpty()).put("policy",destination.policy)
        val target=file(c,item)
        val out=target.startWrite()
        try{out.write(data.toString().toByteArray(Charsets.UTF_8));target.finishWrite(out)}
        catch(e:Exception){target.failWrite(out);throw e}
    }
    /** User retry reopens the same output, authority and folder id; it may
     * re-admit its own pending transfer, but never changes the filename or
     * replaces a different remote original. */
    fun prepare(c:Context,item:NexusRegistry.Item,explicitRetry:Boolean,stop:()->Boolean):NduCloudQueue.NexusPublication{
        val prior=checkNotNull(read(c,item)){"No saved assembly destination"}
        val folder=NexusPhoneUpload.approvedFolder(c,prior.browser,prior.parent,prior.folderId,stop)
        check(prior.upload==null||prior.upload==folder.upload){"Saved TeraBox upload account changed"}
        check(prior.policy==0L||prior.policy==folder.policy||explicitRetry){"Reconnect and retry this saved upload once"}
        write(c,item,prior.copy(folderId=folder.id,upload=folder.upload,policy=folder.policy))
        NexusEpisodeSubtitleAssembly.publish(c,item,folder,explicitRetry,stop)
        val replacement=NexusEpisodeReplacement.load(c,item)
        val uri=NexusLibraryProvider.uriFor(c,item.sha256).toString()
        val remoteName=replacement?.stageName?:item.displayName
        // A completely verified staged edition can be finalized after
        // eviction of its temporary local MP4; never re-render or reopen
        // another digest alias merely to renew the exact folder approval.
        if(replacement!=null){
            val existing=NduCloudQueue(c).use{it.phonePublication(uri,folder.upload,remoteName,folder.id)}
            if(existing!=null&&existing.receiptValid&&existing.sha256==item.sha256&&existing.size==item.length){
                NexusEpisodeReplacement.schedule(c,item);NexusEpisodeRetirementScheduler.schedule(c,item);NduCloudScheduler.requestImmediate(c);return existing
            }
        }
        val edition=NexusPhoneUpload.edition(c,NexusLibraryProvider.uriForItem(c,item)).let{
            if(replacement!=null)it.copy(name=remoteName)else it
        }
        if(explicitRetry&&!stop())NduCloudQueue(c).use{queue->
            val old=queue.phonePublication(NexusLibraryProvider.uriFor(c,item.sha256).toString(),
                folder.upload,edition.name,folder.id)
            if(old!=null&&old.destination==folder.path&&old.editionLocation==item.locationId&&
                old.error!=NduCloudQueue.PHONE_NAME_HOLD&&old.state!="CANCELLED"){
                val action=when{
                    old.state=="PAUSED"->NduCloudQueue.PublicationAction.RESUME
                    old.state in setOf("PENDING","VERIFY_PENDING")||old.state=="VERIFIED"&&!old.receiptValid->
                        NduCloudQueue.PublicationAction.RETRY
                    else->null
                }
                if(action!=null)queue.command(old,action,folder.policy)
            }
        }
        val row=NexusPhoneUpload.prepare(c,folder,edition,stop){_,_->}
        NduCloudScheduler.requestImmediate(c)
        if(replacement!=null)NexusEpisodeReplacement.schedule(c,item)
        NexusEpisodeRetirementScheduler.schedule(c,item)
        return row
    }
    fun row(c:Context,item:NexusRegistry.Item):NduCloudQueue.NexusPublication?{
        val dest=read(c,item)?:return null
        val folder=dest.folderId?:return null
        val scope=dest.upload?:return null
        return NduCloudQueue(c).use{queue->queue.phonePublication(NexusLibraryProvider.uriFor(c,item.sha256).toString(),
            scope,NexusEpisodeReplacement.load(c,item)?.stageName?:item.displayName,folder)}
    }
    fun verified(c:Context,item:NexusRegistry.Item)=row(c,item)?.let{
        it.state=="VERIFIED"&&it.receiptValid&&it.sha256==item.sha256&&it.size==item.length&&
            (read(c,item)?.let{dest->NexusEpisodeSubtitleAssembly.verified(c,item,dest)}==true)&&
            (NexusEpisodeReplacement.load(c,item)?.let{replacement->replacement.completed&&it.path==replacement.prior.path}?:true)
    }==true
    fun status(c:Context,item:NexusRegistry.Item):String{
        val row=row(c,item)
        val publication=when{
            row==null->"Saved MP4 · TeraBox upload pending"
            verified(c,item)->"Saved and verified in TeraBox"
            row.state=="VERIFIED"&&read(c,item)?.let{!NexusEpisodeSubtitleAssembly.verified(c,item,it)}==true->
                "Video verified · subtitle publication pending"
            row.state=="VERIFIED"&&NexusEpisodeReplacement.load(c,item)!=null->
                NexusEpisodeReplacement.load(c,item)?.problem?:"New MP4 verified · preserving and updating the previous assembly"
            row.error==NduCloudQueue.PHONE_NAME_HOLD->"Saved MP4 · destination contains another file; previous assembly retained"
            row.state=="CANCELLED"->"Saved MP4 · upload cancelled"
            row.state=="PAUSED"->"Saved MP4 · upload paused"
            else->"Saved MP4 · upload "+row.state.lowercase()
        }
        val retirement=NexusEpisodeRetirement.status(c,item)
        return if(retirement.isNullOrBlank())publication else "$publication · $retirement"
    }
    fun offer(a:Activity,item:NexusRegistry.Item){
        val prior=runCatching{read(a.applicationContext,item)}.getOrNull()
        if(prior==null){NexusPhoneUploadActions.offerEdition(a,NexusLibraryProvider.uriForItem(a,item));return}
        val stop=AtomicBoolean(false)
        val dialog=AlertDialog.Builder(a).setTitle("Upload saved MP4")
            .setMessage(item.displayName+"\n"+prior.parent)
            .setNegativeButton("Cancel",null).setCancelable(false).show()
        val thread=Thread{
            val result=runCatching{
                prepare(a.applicationContext,item,true,stop::get)
                status(a.applicationContext,item)
            }
            a.runOnUiThread{
                if(stop.get()||a.isFinishing||a.isDestroyed)return@runOnUiThread
                dialog.dismiss()
                AlertDialog.Builder(a).setTitle("TeraBox")
                    .setMessage(result.getOrElse{"Saved MP4 retained. "+(it.message?:"Upload unavailable")})
                    .setPositiveButton("Close",null).show()
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{stop.set(true);thread.interrupt();dialog.dismiss()}
        thread.start()
    }
}
