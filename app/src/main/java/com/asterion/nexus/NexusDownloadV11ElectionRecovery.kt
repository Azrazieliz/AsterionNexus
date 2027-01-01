package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduRemoteReceipt
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.openlocal.office.core.FgDownloadNetwork
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Reconcile the exact previous delivery without initiating another upload,
 * creating folders, moving remote stages, or reviving a stopped objective.
 * Only local receipt/index admission and read-only provider verification
 * happen here. The shared store separately compare-and-sets the dead election. */
internal object NexusDownloadV11ElectionRecovery {
    sealed interface Outcome {
        data class Verified(val receipt:NexusDownloadV11Contract.Receipt):Outcome
        data object NoWrite:Outcome
        data class Pending(val reason:String):Outcome
    }
    private fun digest(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString(""){"%02x".format(it)}
    fun deliveryKey(work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output,sha:String)=
        digest("delivery\n"+work.id+"\n"+output.module+"\n"+output.relativePath+"\n"+output.memberIds.sorted().joinToString("\n")+"\n"+sha)
    private fun root(context:Context)=File(context.noBackupFilesDir,"nexus-download-v11-publication")
    private fun journal(context:Context,key:String):AtomicFile{
        require(key.matches(Regex("[0-9a-f]{64}")))
        val dir=root(context)
        require(dir.canonicalFile==dir)
        val file=File(dir,key+".json")
        require(file.canonicalFile==file)
        return AtomicFile(file)
    }
    private fun read(file:AtomicFile):JSONObject?{
        val base=file.baseFile
        if(!base.exists()&&!File(base.path+".bak").exists()&&!File(base.path+".new").exists())return null
        return JSONObject(file.openRead().bufferedReader().use{it.readText()})
    }
    private fun save(file:AtomicFile,state:JSONObject){
        val out=file.startWrite()
        try{out.write(state.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(failure:Throwable){file.failWrite(out);throw failure}
    }
    private fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Publication recovery stopped")
    }
    private fun receipt(row:JSONObject)=NexusDownloadV11Contract.Receipt(row.getString("account"),row.getString("path"),
        row.getLong("remoteId"),row.getLong("bytes"),row.getString("sha256"),row.getString("checksum"))
    private fun exact(e:NexusDownloadV11Store.PendingContentElection,r:NexusDownloadV11Contract.Receipt)=
        r.account==e.account&&r.bytes==e.bytes&&r.sha256.equals(e.sha256,true)&&r.remoteId>0&&r.checksum.matches(Regex("[0-9a-fA-F]{32}"))
    private fun json(r:NexusDownloadV11Contract.Receipt,modified:Long,name:String,mime:String)=JSONObject()
        .put("account",r.account).put("path",r.path).put("remoteId",r.remoteId).put("bytes",r.bytes)
        .put("sha256",r.sha256).put("checksum",r.checksum).put("modified",modified).put("name",name).put("mime",mime)
    private fun proofKey(r:NexusDownloadV11Contract.Receipt)=digest("remote\n"+r.account+"\n"+r.remoteId+"\n"+r.sha256)

    fun reconcile(context:Context,election:NexusDownloadV11Store.PendingContentElection,stop:()->Boolean):Outcome{
        val c=context.applicationContext
        val key=election.deliveryKey
        if(!key.matches(Regex("[0-9a-f]{64}")))return Outcome.Pending("Exact previous delivery journal unavailable")
        return try{
            NexusPublicationLock.withObjectLock(c.filesDir,"v11-delivery",key,{stop()}){
                active(stop)
                val journal=journal(c,key)
                val state=read(journal)?:return@withObjectLock Outcome.NoWrite
                require(state.getString("account")==election.account&&state.getString("sha256")==election.sha256&&
                    state.getLong("bytes")==election.bytes){"Previous delivery journal differs from elected original"}
                val prior=state.optJSONObject("receipt")
                if(prior!=null){
                    val r=receipt(prior);require(exact(election,r))
                    if(!NexusDownloadV11Publication.verify(c,r,stop))return@withObjectLock Outcome.Pending("Retained publication needs verification")
                    val current=NexusRegistry(c).remote(r.account,r.remoteId)
                        ?:return@withObjectLock Outcome.Pending("Retained publication registry unavailable")
                    require(current.sha256==r.sha256&&current.length==r.bytes&&current.md5.equals(r.checksum,true))
                    return@withObjectLock Outcome.Verified(r.copy(path=current.path))
                }
                // The normal publisher commits the folder reservation and
                // write-started marker before invoking the bytes transport.
                // A missing marker on an older journal is uncertainty, not
                // proof of unstarted I/O once its folder was resolved.
                if(state.opt("fileWriteStarted")==false)return@withObjectLock Outcome.NoWrite
                if(!state.has("folderId")){
                    if(state.optBoolean("fileWriteStarted"))return@withObjectLock Outcome.Pending("Inconsistent previous publication journal")
                    return@withObjectLock Outcome.NoWrite
                }
                // This is a Download operation, not an ordinary Gallery
                // read. It can run independently of runClaim's publisher
                // and therefore must obtain its own attested route before
                // any provider metadata, folder or full-original request.
                // Local NoWrite decisions above intentionally need no route.
                FgDownloadNetwork.begin(c).use{network->
                network.checkCurrent()
                val owner=FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired||it.browser!=election.account}
                    ?:return@withObjectLock Outcome.Pending("Permanent Library account unavailable")
                val account=NduSettings.uploadAccount(c,owner.browser)?.takeIf{it.scope==owner.upload&&
                    it.cipherIdentity==owner.generation&&NduSettings.stillAuthorized(c,it)}
                    ?:return@withObjectLock Outcome.Pending("Permanent Library authorization unavailable")
                val cloud=FgTeraboxClient.forScope(c,election.account)
                val recordedFolder=state.getString("folder");val folderId=state.getLong("folderId")
                val recordedBase=state.getString("base");val baseId=state.getLong("baseId")
                val name=state.getString("name");val mime=state.getString("mime")
                val recordedPath=state.optString("finalPath").ifBlank{state.optString("chosenFinalPath")}
                val recordedName=state.optString("finalName").ifBlank{state.optString("chosenFinalName")}
                val finalName=recordedName.ifBlank{recordedPath.substringAfterLast('/').ifBlank{NduTeraboxClient.safeFileName(name)}}
                require(NduTeraboxClient.safeFileName(finalName)==finalName)
                val originalFinal=NexusCloudOperations.target(recordedFolder,finalName)
                require(recordedPath.isBlank()||recordedPath==originalFinal){"Previous exact destination changed"}
                // A verified folder rename can relocate an already-written
                // object. The old journal remains immutable; only read-only
                // evidence for its exact provider IDs and leaf is accepted.
                fun locate(path:String,id:Long,hint:String?=null):String?{
                    active(stop);network.checkCurrent();require(NduSettings.stillAuthorized(c,account))
                    if(cloud.existingDirectory(path)&&cloud.directoryIdentity(election.account,path)==id)return path
                    if(hint!=null&&hint!=path&&cloud.existingDirectory(hint)&&cloud.directoryIdentity(election.account,hint)==id)return hint
                    return NexusPublicationFolders.relocatedV11Folder(c,cloud,election.account,path,id)
                }
                val base=locate(recordedBase,baseId)?:return@withObjectLock Outcome.Pending("Previous verified category folder not yet located")
                val relative=state.getString("relative")
                val derived=if(relative.isBlank())base else base.trimEnd('/')+"/"+relative
                val folder=if(folderId==baseId)base else locate(recordedFolder,folderId,derived)
                    ?:return@withObjectLock Outcome.Pending("Previous verified delivery folder not yet located")
                require(folder==base||folder.startsWith(base.trimEnd('/')+"/")){"Previous folder is outside its verified category"}
                val finalPath=NexusCloudOperations.target(folder,finalName)
                fun current(){
                    active(stop)
                    network.checkCurrent()
                    require(NduSettings.stillAuthorized(c,account))
                    cloud.requireScope(election.account)
                    require(cloud.directoryIdentity(election.account,base)==baseId&&cloud.directoryIdentity(election.account,folder)==folderId)
                }
                current()
                // If a started write has no verified final object, preserve
                // its exact unresolved obligation. A filemetas failure or
                // even one proved-absent final path does not prove that no
                // staged/async upload exists. Never send another request.
                if(cloud.confirmedPathAbsent(election.account,finalPath)){
                    // Read-only recovery of an already-created private
                    // stage. Keep it tied to its exact original delivery;
                    // a verified stage is not a permanent Library result.
                    val stageName=NexusCloudPublication.pinnedStageName(folderId,election.sha256,finalName)
                    val stagePath=NexusCloudOperations.target(folder,stageName)
                    val recordedStage=state.optString("stagePath")
                    require(recordedStage.isBlank()||recordedStage==NexusCloudOperations.target(recordedFolder,stageName)){"Previous staged destination changed"}
                    if(cloud.confirmedPathAbsent(election.account,stagePath))
                        return@withObjectLock Outcome.Pending("Previous started publication has no verified final or stage yet")
                    val staged=cloud.selectedFileMetadata(stagePath)
                    require(staged.getString("path")==stagePath&&staged.getLong("size")==election.bytes)
                    val stageId=com.openlocal.office.core.FgCloudRevision.number(staged,"fs_id",-1L);val stageMd5=staged.getString("md5").lowercase()
                    val stageModified=staged.getLong("server_mtime")
                    require(stageId>0&&stageModified>0&&stageMd5.matches(Regex("[0-9a-f]{32}")))
                    val stagePin=NexusViewerOriginalPin().bind(election.account,stagePath,election.bytes,null,staged)
                    stagePin.requireRetained(election.account,stagePath,stageId,election.bytes,stageMd5)
                    val previous=state.optJSONObject("verifiedStage")
                    val stageReceipt=NexusDownloadV11Contract.Receipt(election.account,stagePath,stageId,election.bytes,election.sha256,stageMd5)
                    val unchanged=previous!=null&&receipt(previous)==stageReceipt&&previous.optLong("modified")==stageModified
                    if(!unchanged)NexusCloudPublication.provePrivateV11(c,election.account,
                        NduRemoteReceipt(stagePath,election.bytes,stageId,stageMd5,System.currentTimeMillis(),stageModified),election.sha256,stop)
                    current()
                    stagePin.revision.requireDetails(cloud.selectedFileMetadata(stagePath))
                    network.checkCurrent()
                    state.put("verifiedStage",json(stageReceipt,stageModified,stageName,mime));save(journal,state)
                    return@withObjectLock Outcome.Pending("Previous exact stage verified; only its owning delivery may resume")
                }
                val row=cloud.selectedFileMetadata(finalPath)
                require(row.getString("path")==finalPath&&row.getLong("size")==election.bytes)
                val id=com.openlocal.office.core.FgCloudRevision.number(row,"fs_id",-1L);val md5=row.getString("md5").lowercase()
                val modified=row.getLong("server_mtime")
                require(id>0&&modified>0&&md5.matches(Regex("[0-9a-f]{32}")))
                val selected=NexusViewerOriginalPin().bind(election.account,finalPath,election.bytes,null,row)
                selected.requireRetained(election.account,finalPath,id,election.bytes,md5)
                val remote=NduRemoteReceipt(finalPath,election.bytes,id,md5,System.currentTimeMillis(),modified)
                NexusCloudPublication.provePrivateV11(c,election.account,remote,election.sha256,stop)
                val r=NexusDownloadV11Contract.Receipt(election.account,finalPath,id,election.bytes,election.sha256,md5)
                NexusPublicationLock.withFolderLock(c.filesDir,election.account,folder,{stop()}){
                    current()
                    val latest=cloud.selectedFileMetadata(finalPath)
                    selected.revision.requireDetails(latest)
                    current()
                    // This is local admission of the actual already-present
                    // approved final, after full content SHA readback.
                    NexusRegistry(c).registerVerifiedRemote(r.sha256,r.account,r.remoteId,r.path,r.bytes,r.checksum,mime,finalName)
                    FgTeraboxSearchIndex(c,cloud,r.account,null).use{it.noteVerifiedFile(r.account,r.path,r.bytes,r.remoteId,r.checksum,modified,null)}
                    val proof=json(r,modified,finalName,mime)
                    save(this.journal(c,proofKey(r)),proof)
                    state.put("receipt",proof)
                    if(finalPath!=originalFinal)state.put("verifiedRelocatedFinal",finalPath)
                    save(journal,state)
                    NexusCloudPublication.forgetPrivateV11(c,r.account,r.remoteId,r.sha256)
                    NexusPreviewPreparation.onCatalogueChanged(c)
                    com.azrael.pixivdumpsync.DownloadStateSignals.changed(c)
                }
                Outcome.Verified(r)
                }
            }
        }catch(interrupted:InterruptedIOException){
            // A revoked/missing Control lease or a transient readback
            // interruption is not a new upload opportunity. A real stop
            // still interrupts the worker; otherwise durably defer this
            // one exact journal while other module lanes may continue.
            active(stop)
            Outcome.Pending("Protected publication recovery interrupted; exact journal retained")
        }
        catch(interrupted:InterruptedException){Thread.currentThread().interrupt();throw interrupted}
        catch(_:Exception){active(stop);Outcome.Pending("Previous exact publication remains unresolved")}
    }
}
