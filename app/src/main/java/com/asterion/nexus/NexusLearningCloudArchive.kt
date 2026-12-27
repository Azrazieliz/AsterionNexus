package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.azrael.pixivdumpsync.NduBoundUpload
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/** Owner-bound cold backup of accepted immutable executable packages.
 * Package and signed optimizer history remain distinct; no local edition is
 * evicted merely because an upload was requested. Ordinary creation continues
 * to use its best locally available edition. The exact remote bytes can
 * restore a missing retained package into a bounded private workspace.
 */
internal object NexusLearningCloudArchive {
    private val p=NexusCorpusProtocol
    private val C=NexusCloudTreeOrganization
    private const val folder="/Asterion Learning"
    private const val schema="nexus.accepted-learning-cloud-package/1"
    private val uploading=ReentrantLock()
    private val restores=ConcurrentHashMap<String,Any>()

    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-learning-cloud-archive").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun record(c:Context,pin:NexusPrivateReviewSource.Binding,scope:String):AtomicFile{
        require(p.uuid.matches(scope)&&p.sha.matches(pin.sha))
        return AtomicFile(File(root(c),"${pin.profile}-${pin.sha}-$scope.json").also{require(it.canonicalFile==it)})
    }
    private fun name(pin:NexusPrivateReviewSource.Binding)="nexus-${pin.sha}-${pin.profile}.asterion"
    private fun path(pin:NexusPrivateReviewSource.Binding)=folder+"/"+name(pin)
    private fun sync(dir:File){
        val fd=android.system.Os.open(dir.path,android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
    }
    private fun matches(row:JSONObject,pin:NexusPrivateReviewSource.Binding):Boolean=
        row.optString("schema")==schema&&row.optString("profile")==pin.profile&&
            row.optString("namespace")==pin.namespace&&row.optString("revision")==pin.revision&&
            row.optString("sha256")==pin.sha&&row.optLong("bytes")==pin.bytes&&
            row.optString("path")==path(pin)&&row.optLong("folderId")>0&&row.optLong("objectId")>0&&
            row.optLong("verifiedAt")>0&&row.optInt("verifiedParts")>0&&
            row.optString("verification")=="exact-ordered-source-part-sha256-readback"&&p.uuid.matches(row.optString("browser"))&&
            row.optString("md5").matches(Regex("[0-9a-f]{32}"))

    /** Same existing explicit TeraBox account only. No new credential, no
     * automatic account selection or implicit upload destination override. */
    fun schedule(c:Context,profile:String){
        require(profile in NexusIntegratedExecutables.profiles)
        if(NexusCloudPublication.directDestination(c)==null)return
        runCatching {
            val work=OneTimeWorkRequestBuilder<NexusLearningCloudArchiveWorker>()
                .setInputData(workDataOf("profile" to profile))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,1,TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(c).enqueueUniqueWork("nexus-learning-cloud-$profile",ExistingWorkPolicy.KEEP,work)
        }
    }
    fun scheduleAll(c:Context){for(profile in NexusIntegratedExecutables.profiles)schedule(c,profile)}

    private fun sidecar(receipt:AtomicFile,suffix:String)=AtomicFile(File(receipt.baseFile.path+suffix).also{
        require(it.canonicalFile==it)
    })
    private fun retainedPlan(receipt:AtomicFile,pin:NexusPrivateReviewSource.Binding,local:File,
                             signal:CancellationSignal,stop:AtomicBoolean):NduBoundUpload.Plan{
        val planFile=sidecar(receipt,".plan")
        val chunk=NduTeraboxClient.chunkSizeFor(pin.bytes)
        val saved=NexusPhoneReview.load(planFile,NduBoundUpload.MAX_JOURNAL_BYTES.toLong()+512L,true)
        if(saved!=null){
            require(saved.getString("schema")=="nexus.learning-archive-parts/1"&&saved.getString("sha256")==pin.sha&&
                saved.getLong("bytes")==pin.bytes&&saved.getInt("chunk")==chunk)
            val rows=saved.getJSONArray("parts");require(rows.length() in 1..1024)
            val parts=(0 until rows.length()).map{i->
                val row=rows.getJSONObject(i);val bytes=row.getInt("bytes")
                require(bytes==minOf(chunk.toLong(),pin.bytes-i.toLong()*chunk).toInt()&&bytes>0)
                val md5=row.getString("md5");val sha=row.getString("sha256")
                require(md5.matches(Regex("[0-9a-f]{32}"))&&p.sha.matches(sha))
                NduBoundUpload.Part(bytes,md5,sha)
            }
            return NduBoundUpload.Plan(pin.bytes,saved.getString("md5"),pin.sha,parts)
        }
        val plan=local.inputStream().buffered().use{
            NduBoundUpload.scan(it,pin.bytes,chunk,{signal.throwIfCanceled();stop.get()},pin.sha)
        }
        val row=JSONObject().put("schema","nexus.learning-archive-parts/1").put("sha256",pin.sha)
            .put("bytes",pin.bytes).put("chunk",chunk).put("md5",plan.md5)
            .put("parts",JSONArray(plan.parts.map{JSONObject().put("bytes",it.bytes).put("md5",it.md5).put("sha256",it.sha256)}))
        require(p.utf8(row.toString()).size<=NduBoundUpload.MAX_JOURNAL_BYTES)
        NexusPhoneReview.save(planFile,row,NduBoundUpload.MAX_JOURNAL_BYTES);return plan
    }
    /** Independently verify every exact original part at the same cloud
     * revision. The ordered roster was derived from the full accepted local
     * SHA before any upload. Matching every range proves the identical byte
     * stream while allowing cancellation/recovery without rereading an
     * already verified range. */
    private fun verifyParts(client:FgTeraboxClient,scope:String,pin:NexusPrivateReviewSource.Binding,node:NexusCloudTreeOrganization.Node,
                            plan:NduBoundUpload.Plan,receipt:AtomicFile,signal:CancellationSignal,active:()->Unit){
        val progressFile=sidecar(receipt,".readback")
        val binding=JSONObject().put("schema","nexus.learning-archive-readback/1").put("browser",scope)
            .put("path",path(pin)).put("sha256",pin.sha).put("objectId",node.id).put("modified",node.modified)
            .put("bytes",node.bytes).put("md5",plan.md5)
        val previous=NexusPhoneReview.load(progressFile,32L shl 10)
        var next=if(previous!=null&&p.same(previous.optJSONObject("binding")?:JSONObject(),binding))
            previous.getInt("nextPart").also{require(it in 0..plan.parts.size)} else 0
        var offset=plan.parts.take(next).sumOf{it.bytes.toLong()}
        val revision=FgCloudRevision.Selection(path(pin),node.id,node.bytes,node.modified,node.md5)
        val block=ByteArray(128*1024)
        while(next<plan.parts.size){
            active()
            val part=plan.parts[next];val sha=MessageDigest.getInstance("SHA-256");val md5=MessageDigest.getInstance("MD5")
            var remaining=part.bytes.toLong()
            client.openRangeStream(path(pin),offset,remaining,revision).use{input->
                while(remaining>0){
                    signal.throwIfCanceled();val n=input.read(block,0,minOf(remaining,block.size.toLong()).toInt())
                    require(n>0){"Truncated cloud archive range"};sha.update(block,0,n);md5.update(block,0,n);remaining-=n
                }
                require(input.read()==-1)
            }
            require(p.hex(sha.digest())==part.sha256&&p.hex(md5.digest())==part.md5){"Cloud archive part differs from exact local source"}
            revision.requireDetails(client.fileDetails(path(pin)))
            offset+=part.bytes;next++
            NexusPhoneReview.save(progressFile,JSONObject().put("binding",binding).put("nextPart",next),16 shl 10)
        }
        require(offset==pin.bytes);active();revision.requireDetails(client.fileDetails(path(pin)))
    }

    private fun one(c:Context,pin:NexusPrivateReviewSource.Binding,client:FgTeraboxClient,
                    account:NduSettings.UploadAccount,folderId:Long,stop:AtomicBoolean,signal:CancellationSignal){
        val scope=account.browserScope
        fun active(){
            signal.throwIfCanceled()
            NduBoundUpload.active{stop.get()}
            require(NexusCloudPublication.directDestination(c)==account.scope&&NduSettings.stillAuthorized(c,account)){
                "Learning archive account changed"
            }
            client.requireScope(scope)
            require(client.directoryIdentity(scope,folder)==folderId){"Learning archive folder changed"}
        }
        active()
        val receipt=record(c,pin,scope)
        val known=NexusPhoneReview.load(receipt,(8L shl 20)+512L,true)
        if(known!=null){
            if(NexusLearningCloudShards.matches(known,pin)){
                require(known.getString("browser")==scope&&known.getLong("folderId")==folderId)
                NexusLearningCloudShards.verifyManifest(root(c),known,pin,client,::active)
                return
            }
            require(matches(known,pin)&&known.getLong("folderId")==folderId)
            val at=C.locate(c,client,scope,path(pin),stop,folderId,refresh=true,allowed={ !signal.isCanceled })?:error("Verified archive is temporarily unavailable")
            val node=C.fileNode(client,scope,at,name(pin),false,stop)
            require(node.id==known.getLong("objectId")&&node.bytes==pin.bytes&&
                node.modified==known.getLong("modified")&&node.md5.equals(known.getString("md5"),true)){
                "Verified cloud learning archive changed"
            }
            return
        }
        val local=NexusIntegratedExecutables.file(c,pin,signal)
        require(local.canonicalFile==local&&Files.isRegularFile(local.toPath(),LinkOption.NOFOLLOW_LINKS)&&local.length()==pin.bytes)
        // Large packages use content-addressed immutable blocks instead of
        // the provider's single-object ceiling. Unchanged exact blocks are
        // shared across accepted revisions and profiles in this account.
        if(pin.bytes>=NexusLearningCloudShards.threshold){
            NexusLearningCloudShards.backup(c,root(c),receipt,pin,local,client,account,folderId,signal,stop,::active)
            return
        }
        val plan=retainedPlan(receipt,pin,local,signal,stop)
        active()
        val prior=C.locate(c,client,scope,path(pin),stop,folderId,refresh=true,allowed={ !signal.isCanceled })
        val at=if(prior!=null)prior else {
            val uploader=NduTeraboxClient(account.token,account.host)
            uploader.connect();active()
            // Content-addressed final name and existing resumable part
            // session avoid an unnecessary staging rename and repeat scan.
            val proof=uploader.uploadPinned(c,Uri.EMPTY,name(pin),folder,account.scope,plan,
                {signal.throwIfCanceled();stop.get()},{_,_->},destinationCheck=::active,
                openPrivate={signal.throwIfCanceled();local.inputStream()})
            require(proof.path==path(pin)&&proof.size==pin.bytes&&proof.fsId>0&&proof.hashVerified)
            (C.locate(c,client,scope,path(pin),stop,folderId,refresh=true,allowed={ !signal.isCanceled })?:error("Cloud archive has not reopened"))
                .also{require(it.id==proof.fsId)}
        }
        require(!at.folder&&at.bytes==pin.bytes)
        val verified=C.fileNode(client,scope,at,name(pin),false,stop)
        require(verified.md5.equals(plan.md5,true)&&verified.bytes==pin.bytes)
        verifyParts(client,scope,pin,verified,plan,receipt,signal,::active)
        active()
        NexusPhoneReview.save(receipt,JSONObject().put("schema",schema).put("profile",pin.profile)
            .put("namespace",pin.namespace).put("revision",pin.revision).put("sha256",pin.sha)
            .put("bytes",pin.bytes).put("browser",scope).put("upload",account.scope).put("folderId",folderId)
            .put("objectId",verified.id).put("modified",verified.modified).put("md5",verified.md5.lowercase())
            .put("path",path(pin)).put("verifiedAt",System.currentTimeMillis())
            .put("verification","exact-ordered-source-part-sha256-readback").put("verifiedParts",plan.parts.size),16 shl 10)
        // Only the metadata sidecars are redundant after full verification.
        sidecar(receipt,".plan").delete();sidecar(receipt,".readback").delete()
    }
    fun backup(c:Context,profile:String,stop:AtomicBoolean,signal:CancellationSignal):Boolean {
        val upload=NexusCloudPublication.directDestination(c)?:return true
        if(!uploading.tryLock())return false
        try{
            val pins=NexusIntegratedExecutables.archiveTargets(c,profile)
            if(pins.isEmpty())return true
            val scope=NduSettings.browserForReceipt(c,upload)?:return false
            val account=NduSettings.uploadAccount(c,scope)?.takeIf{it.scope==upload}?:return false
            val client=FgTeraboxClient.forScope(c,scope)
            fun active(){signal.throwIfCanceled();NduBoundUpload.active{stop.get()}
                require(NexusCloudPublication.directDestination(c)==upload&&NduSettings.stillAuthorized(c,account))
                client.requireScope(scope)}
            active()
            val existing=C.locate(c,client,scope,folder,stop,0L,refresh=true,allowed={ !signal.isCanceled })
            val folderId=if(existing!=null){require(existing.folder&&existing.id>0);existing.id}
                else client.createDirectorySelected(scope,"/",0L,folder.substringAfterLast('/')){
                    active();true
                }
            require(folderId>0&&client.directoryIdentity(scope,folder)==folderId)
            for(pin in pins){active();one(c,pin,client,account,folderId,stop,signal)}
            // A newer accepted combination may have arrived during transfer.
            // Retry the fresh roster, not an obsolete recorded job snapshot.
            return pins.map{it.sha}.toSet()==NexusIntegratedExecutables.archiveTargets(c,profile).map{it.sha}.toSet()
        }finally{uploading.unlock()}
    }

    /** Missing local package recovery, not an automatic local eviction.
     * Verify the exact remote provider pin and every restored byte, then
     * publish the private file atomically. The native opener verifies its
     * authorized signed contents separately. */
    fun restore(c:Context,pin:NexusPrivateReviewSource.Binding,target:File,signal:CancellationSignal):Boolean{
        NexusPrivateReviewSource.validate(pin);require(pin.kind=="integrated")
        val expected=File(c.noBackupFilesDir.canonicalFile,"nexus-integrated-executables/${pin.profile}/${pin.sha}.asterion")
        require(target==expected&&target.canonicalFile==target)
        val lock=restores.computeIfAbsent(pin.profile){Any()}
        return synchronized(lock){
            if(Files.exists(target.toPath(),LinkOption.NOFOLLOW_LINKS))return@synchronized false
            val rows=root(c).listFiles().orEmpty().filter{it.name.startsWith("${pin.profile}-${pin.sha}-")&&it.name.endsWith(".json")&&
                it.canonicalFile==it&&Files.isRegularFile(it.toPath(),LinkOption.NOFOLLOW_LINKS)}
                .mapNotNull{runCatching{NexusPhoneReview.load(AtomicFile(it),(8L shl 20)+512L,true)}.getOrNull()}
                .filter{matches(it,pin)||NexusLearningCloudShards.matches(it,pin)}.sortedByDescending{it.getLong("verifiedAt")}
            if(rows.isEmpty())return@synchronized false
            val parent=checkNotNull(target.parentFile)
            require(NexusPhoneBudget.spendable(parent)>=pin.bytes){"Not enough private storage to recover the accepted cloud edition"}
            val stop=AtomicBoolean(false)
            for(row in rows){
                signal.throwIfCanceled()
                val scope=row.getString("browser")
                val temp=File.createTempFile(".restore-${pin.profile}-",".part",parent)
                try{
                    val client=FgTeraboxClient.forScope(c,scope);client.requireScope(scope)
                    require(client.directoryIdentity(scope,folder)==row.getLong("folderId"))
                    if(NexusLearningCloudShards.matches(row,pin)){
                        FileOutputStream(temp).use{out->
                            NexusLearningCloudShards.restore(root(c),row,pin,client,signal,out){remaining->
                                require(NexusPhoneBudget.spendable(parent)>=remaining){"Phone storage changed during shared cloud recovery"}
                            }
                            out.fd.sync()
                        }
                        require(temp.length()==pin.bytes)
                        client.requireScope(scope);signal.throwIfCanceled();require(temp.setReadOnly())
                        if(Files.exists(target.toPath(),LinkOption.NOFOLLOW_LINKS))return@synchronized false
                        Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
                        sync(parent)
                        return@synchronized true
                    }
                    val at=C.locate(c,client,scope,path(pin),stop,row.getLong("folderId"),refresh=true,allowed={ !signal.isCanceled })?:continue
                    val node=C.fileNode(client,scope,at,name(pin),false,stop)
                    require(node.id==row.getLong("objectId")&&node.bytes==pin.bytes&&node.modified==row.getLong("modified")&&
                        node.md5.equals(row.getString("md5"),true))
                    val revision=FgCloudRevision.Selection(path(pin),node.id,node.bytes,node.modified,row.getString("md5"))
                    val digest=MessageDigest.getInstance("SHA-256");var remaining=pin.bytes
                    val block=ByteArray(128*1024)
                    client.openRangeStream(path(pin),0,pin.bytes,revision).use{input->
                        FileOutputStream(temp).use{out->
                            while(remaining>0){
                                signal.throwIfCanceled()
                                if((pin.bytes-remaining)%(128L shl 20)==0L)
                                    require(NexusPhoneBudget.spendable(parent)>=remaining){"Phone storage changed during cloud recovery"}
                                val n=input.read(block,0,minOf(remaining,block.size.toLong()).toInt())
                                require(n>0){"Cloud model package was truncated"};out.write(block,0,n);digest.update(block,0,n);remaining-=n
                            }
                            require(input.read()==-1);out.fd.sync()
                        }
                    }
                    require(temp.length()==pin.bytes&&p.hex(digest.digest())==pin.sha)
                    revision.requireDetails(client.fileDetails(path(pin)));client.requireScope(scope)
                    signal.throwIfCanceled();require(temp.setReadOnly())
                    // A concurrent native publication may already have
                    // installed this exact content-addressed path. Do not
                    // replace it or mark it trusted without its own check.
                    if(Files.exists(target.toPath(),LinkOption.NOFOLLOW_LINKS))return@synchronized false
                    Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
                    sync(parent)
                    return@synchronized true
                }catch(_:Exception){signal.throwIfCanceled()}
                finally{if(temp.exists())temp.delete()}
            }
            false
        }
    }
}

class NexusLearningCloudArchiveWorker(c:Context,params:WorkerParameters):Worker(c,params){
    private val signal=CancellationSignal()
    private val stop=AtomicBoolean()
    override fun onStopped(){stop.set(true);signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val profile=inputData.getString("profile")?:return Result.failure()
        val learning=NexusBackgroundLearningDemand.observe(applicationContext,signal)
        return try{
            // Keep regular checkpoint-sized upload/readback slices; all
            // completed parts survive interruption. A genuinely long slice
            // can use the same OS-aware delayed foreground admission.
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(applicationContext,"archive-$profile",profile))}
            if(NexusLearningCloudArchive.backup(applicationContext,profile,stop,signal))Result.success()else Result.retry()
        }catch(_:Exception){if(isStopped)Result.success()else Result.retry()}
        finally{learning.close();NexusBackgroundLearningDemand.afterDetached(applicationContext,learning.reason())}
    }
}
