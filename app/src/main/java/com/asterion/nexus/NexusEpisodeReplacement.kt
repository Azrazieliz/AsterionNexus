package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A specifically approved extension transaction. A replacement is staged
 * and completely uploaded first. Only the exact earlier generated output is
 * then relocated to a reserved recovery name; the verified new edition
 * takes the canonical name. No arbitrary original is deleted or overwritten.
 */
internal object NexusEpisodeReplacement {
    data class Prior(val browser:String,val path:String,val id:Long,val bytes:Long,val md5:String,val sha:String){
        init{require(id>0&&bytes>0&&md5.matches(Regex("[a-f0-9]{32}"))&&NexusAssemblyRequest.HEX.matches(sha))}
        fun remote()=NexusCloudOperations.Remote(browser,id,path,bytes,md5)
    }
    data class Bound(val prior:Prior,val stageName:String,val backupName:String,
                     val oldMove:String?=null,val newMove:String?=null,val problem:String?=null,val completed:Boolean=false)
    private fun root(c:Context):File=File(c.noBackupFilesDir,"episode-replacements").apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    private fun approval(c:Context,pin:String):AtomicFile {
        require(NexusAssemblyRequest.HEX.matches(pin))
        return AtomicFile(File(root(c),"approval-$pin.json"))
    }
    private fun bound(c:Context,item:NexusRegistry.Item):AtomicFile{
        require(NexusAssemblyRequest.HEX.matches(item.sha256)&&item.locationId>0)
        return AtomicFile(File(root(c),"output-${item.sha256}-${item.locationId}.json"))
    }
    private fun json(prior:Prior)=JSONObject().put("browser",prior.browser).put("path",prior.path)
        .put("id",prior.id).put("bytes",prior.bytes).put("md5",prior.md5).put("sha",prior.sha)
    private fun prior(row:JSONObject)=Prior(row.getString("browser"),row.getString("path"),row.getLong("id"),
        row.getLong("bytes"),row.getString("md5"),row.getString("sha"))
    private fun read(file:AtomicFile):JSONObject?=if(file.baseFile.isFile)JSONObject(String(file.readFully(),Charsets.UTF_8))else null
    @Synchronized private fun write(file:AtomicFile,row:JSONObject){
        val out=file.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
    }
    @Synchronized fun approve(c:Context,pin:String,old:Prior){
        val retained=checkNotNull(NexusRegistry(c).remote(old.browser,old.id))
        check(retained.path==old.path&&retained.length==old.bytes&&retained.md5==old.md5&&retained.sha256==old.sha&&retained.verifiedAt>0L)
        val file=approval(c,pin)
        val existing=read(file)
        if(existing!=null){check(prior(existing)==old){"Replacement approval changed"};return}
        write(file,json(old))
    }
    private fun memberships(c:Context,sha:String):NexusEpisodeMembership.Assembly?{
        val registry=NexusRegistry(c)
        val ids=registry.retainedResultIndex().use{helper->
            helper.readableDatabase.rawQuery("SELECT id FROM locations WHERE sha256=? AND account_key='device' AND source_kind IN ('nexus-assembly','nexus-video-edit')",
                arrayOf(sha)).use{r->buildList{while(r.moveToNext())add(r.getLong(0))}}
        }
        return ids.mapNotNull{registry.findLocation(it,sha)?.let{item->NexusEpisodeMembership.read(c,item)}}.distinct().singleOrNull()
    }
    @Synchronized fun bind(c:Context,pin:String?,item:NexusRegistry.Item){
        if(pin==null)return
        val old=read(approval(c,pin))?.let(::prior)?:return
        check(old.sha!=item.sha256&&old.path.substringAfterLast('/')==item.displayName)
        val earlier=checkNotNull(memberships(c,old.sha)){"Earlier exact episode membership unavailable"}
        val result=checkNotNull(NexusEpisodeMembership.read(c,item)){"New episode membership unavailable"}
        val before=earlier.members.map{Triple(it.season,it.number,it.sha)}.toSet()
        val after=result.members.map{Triple(it.season,it.number,it.sha)}.toSet()
        check(after.size>before.size&&after.containsAll(before)){"An extension must preserve the complete previous episode set"}
        val existing=load(c,item)
        if(existing!=null){check(existing.prior==old);return}
        save(c,item,Bound(old,".nexus-assembly-${item.sha256}.mp4",".nexus-previous-${old.sha}.mp4"))
    }
    fun load(c:Context,item:NexusRegistry.Item):Bound?{
        val row=read(bound(c,item))?:return null
        check(row.getString("output")==item.sha256&&row.getLong("location")==item.locationId)
        return Bound(prior(row.getJSONObject("prior")),row.getString("stage"),row.getString("backup"),
            row.optString("oldMove").takeIf{it.isNotBlank()},row.optString("newMove").takeIf{it.isNotBlank()},
            row.optString("problem").takeIf{it.isNotBlank()},row.optBoolean("completed"))
    }
    @Synchronized fun save(c:Context,item:NexusRegistry.Item,row:Bound){
        val existing=load(c,item)
        if(existing!=null)check(existing.prior==row.prior&&existing.stageName==row.stageName&&existing.backupName==row.backupName)
        write(bound(c,item),JSONObject().put("output",item.sha256).put("location",item.locationId)
            .put("prior",json(row.prior)).put("stage",row.stageName).put("backup",row.backupName)
            .put("oldMove",row.oldMove.orEmpty()).put("newMove",row.newMove.orEmpty()).put("problem",row.problem.orEmpty())
            .put("completed",row.completed))
    }
    fun schedule(c:Context,item:NexusRegistry.Item){
        if(load(c,item)==null)return
        val request=OneTimeWorkRequestBuilder<NexusEpisodeReplacementWorker>()
            .setInputData(workDataOf("sha" to item.sha256,"location" to item.locationId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30L,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("episode-replacement-${item.sha256}-${item.locationId}",
            ExistingWorkPolicy.KEEP,request)
    }

    /** Return false while transfer/receipt is pending. Reconcile already
     * dispatched moves instead of sending them twice after an interruption. */
    fun finalize(c:Context,item:NexusRegistry.Item,stop:()->Boolean):Boolean{
        var state=checkNotNull(load(c,item))
        // The certified source-retirement transaction may subsequently
        // remove the previous assembly's exact backup. A settled name
        // transaction must not attempt to recreate that backup or move again.
        if(state.completed){NexusEpisodeRetirementScheduler.schedule(c,item);return true}
        val transfer=NexusEpisodePublication.row(c,item)?:return false
        if(transfer.state!="VERIFIED"||!transfer.receiptValid||transfer.sha256!=item.sha256||
            transfer.size!=item.length||transfer.fsId==null||transfer.fsId<=0||
            transfer.md5?.matches(Regex("[0-9a-f]{32}"))!=true)return false
        val destination=checkNotNull(NexusEpisodePublication.read(c,item))
        val folder=NexusPhoneUpload.folder(c,destination.browser,destination.parent,destination.folderId)
        check(folder.browser==state.prior.browser&&folder.upload==transfer.scope&&
            state.prior.path==NexusCloudOperations.target(folder.path,item.displayName))
        // The one-off upload's authority, app power and exact folder still
        // govern both verified relocations. Reconnect alone is not consent
        // to use a different place or replace a new object.
        val account=checkNotNull(NduSettings.uploadAccount(c,folder.browser))
        val power=AppPower.ticket(c)
        fun active():Boolean = !stop()&&!Thread.currentThread().isInterrupted&&AppPower.current(c,power)&&
            NduSettings.stillAuthorized(c,account)&&NduSettings.policyEpoch(c)==folder.policy&&
            destination.policy==folder.policy
        if(!active())return false
        val client=NduTeraboxClient.forAccount(c,account).also{it.connect()}
        val canonical=state.prior.path
        val stage=NexusCloudOperations.target(folder.path,state.stageName)
        val backup=NexusCloudOperations.target(folder.path,state.backupName)
        fun readPath(path:String):com.azrael.pixivdumpsync.NduRemoteReceipt?{
            check(active());return client.remoteOriginalReceipt(path)
        }
        fun old(row:com.azrael.pixivdumpsync.NduRemoteReceipt?)=row!=null&&row.fsId==state.prior.id&&
            row.size==state.prior.bytes&&row.remoteMd5.equals(state.prior.md5,true)
        fun fresh(row:com.azrael.pixivdumpsync.NduRemoteReceipt?)=row!=null&&row.fsId==transfer.fsId&&
            row.size==item.length&&row.remoteMd5.equals(transfer.md5,true)
        fun remember(next:Bound){state=next;save(c,item,next)}
        // A stage upload is never by itself proof that the common name is
        // ready. Only the exact final object and preserved previous version
        // discharge this transaction.
        state.oldMove?.let{id->
            val move=NexusCloudOperations.reconcile(c,id)
            when(move.state){
                "MOVED"->Unit
                "CANCELLED"->remember(state.copy(oldMove=null))
                else->return false
            }
        }
        state.newMove?.let{id->
            val move=NexusCloudOperations.reconcile(c,id)
            when(move.state){
                "MOVED"->Unit
                "CANCELLED"->remember(state.copy(newMove=null))
                else->return false
            }
        }
        if(fresh(readPath(canonical))){
            check(old(readPath(backup))){"Previous verified assembly has not been preserved"}
            remember(state.copy(completed=true,problem=null))
            NexusEpisodeRetirementScheduler.schedule(c,item)
            com.azrael.pixivdumpsync.NduCloudScheduler.requestImmediate(c)
            return true
        }
        val original=readPath(canonical)
        if(original!=null){
            check(old(original)&&readPath(backup)==null){"The old assembly or reserved recovery name changed; no replacement made"}
            check(fresh(readPath(stage))){"New edition has not been verified at its staging path"}
            val move=NexusCloudOperations.moveTracked(c,state.prior.remote(),folder.path,state.backupName,
                {prepared->remember(state.copy(oldMove=prepared.id,problem=null))},::active)
            if(move.state!="MOVED")return false
        }
        check(readPath(canonical)==null&&old(readPath(backup))){"The original assembly is not safely preserved"}
        val staged=checkNotNull(readPath(stage))
        check(fresh(staged)){"The new verified assembly staging changed"}
        val newOriginal=NexusCloudOperations.Remote(folder.browser,staged.fsId,stage,staged.size,checkNotNull(staged.remoteMd5))
        val move=NexusCloudOperations.moveTracked(c,newOriginal,folder.path,item.displayName,
            {prepared->remember(state.copy(newMove=prepared.id,problem=null))},::active)
        if(move.state!="MOVED")return false
        val completed=fresh(readPath(canonical))&&old(readPath(backup))
        if(completed){
            remember(state.copy(completed=true,problem=null))
            NexusEpisodeRetirementScheduler.schedule(c,item)
            com.azrael.pixivdumpsync.NduCloudScheduler.requestImmediate(c)
        }
        return completed
    }
}

internal class NexusEpisodeReplacementWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p){
    override suspend fun doWork():Result{
        val c=applicationContext
        val sha=inputData.getString("sha")?:return Result.failure()
        val item=NexusRegistry(c).findLocation(inputData.getLong("location",0L),sha)?:return Result.failure()
        return try{
            val row=runInterruptible(Dispatchers.IO){NexusEpisodePublication.row(c,item)}
            if(row?.state in setOf("CANCELLED","PAUSED")||
                com.azrael.pixivdumpsync.NduCloudQueue.reviewRequired(row?.error))Result.success()
            else if(runInterruptible(Dispatchers.IO){NexusEpisodeReplacement.finalize(c,item){isStopped}})Result.success()
            else Result.retry()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            NexusEpisodeReplacement.load(c,item)?.let{row->
                NexusEpisodeReplacement.save(c,item,row.copy(problem=e.message?:"TeraBox replacement pending"))
            }
            if(e is IllegalArgumentException||e is IllegalStateException)Result.failure()
            else Result.retry()
        }
    }
}
