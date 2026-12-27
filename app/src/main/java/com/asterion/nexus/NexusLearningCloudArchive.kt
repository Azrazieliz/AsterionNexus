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
 * Package and signed optimizer history remain distinct; only independently
 * verified superseded local archive copies may be reclaimed. Ordinary creation continues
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
            WorkManager.getInstance(c).enqueueUniqueWork("nexus-learning-cloud-$profile",ExistingWorkPolicy.APPEND_OR_REPLACE,work)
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
    private fun verifyParts(client:FgTeraboxClient,scope:String,pin:NexusPrivateReviewSource.Binding,revision:FgCloudRevision.Selection,
                            plan:NduBoundUpload.Plan,receipt:AtomicFile,signal:CancellationSignal,active:()->Unit){
        val progressFile=sidecar(receipt,".readback")
        val binding=JSONObject().put("schema","nexus.learning-archive-readback/1").put("browser",scope)
            .put("path",path(pin)).put("sha256",pin.sha).put("objectId",revision.objectId).put("modified",revision.modified)
            .put("bytes",revision.size).put("md5",plan.md5)
        val previous=NexusPhoneReview.load(progressFile,32L shl 10)
        var next=if(previous!=null&&p.same(previous.optJSONObject("binding")?:JSONObject(),binding))
            previous.getInt("nextPart").also{require(it in 0..plan.parts.size)} else 0
        var offset=plan.parts.take(next).sumOf{it.bytes.toLong()}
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
            revision.requireDetails(client.selectedFileDetails(path(pin)))
            offset+=part.bytes;next++
            NexusPhoneReview.save(progressFile,JSONObject().put("binding",binding).put("nextPart",next),16 shl 10)
        }
        require(offset==pin.bytes);active();revision.requireDetails(client.selectedFileDetails(path(pin)))
    }

    private const val receiptRoom=(8L shl 20)+512L
    private fun receiptName(sha:String,pin:NexusPrivateReviewSource.Binding)="nexus-$sha-${pin.profile}-${pin.sha}-receipt.bin"
    /** A remotely retained model must have its exact ordered reconstruction
     * roster on the same account, not only unnamed byte blocks and a local
     * cache. A separate signed link binds the actual remote manifest bytes. */
    private fun publishReceipt(c:Context,pin:NexusPrivateReviewSource.Binding,receipt:AtomicFile,client:FgTeraboxClient,
                               account:NduSettings.UploadAccount,folderId:Long,signal:CancellationSignal,stop:AtomicBoolean,active:()->Unit){
        val local=receipt.baseFile
        require(local.canonicalFile==local&&local.length() in 1..receiptRoom)
        val plan=local.inputStream().buffered().use{
            NduBoundUpload.scan(it,local.length(),NduTeraboxClient.chunkSizeFor(local.length()),{signal.throwIfCanceled();stop.get()})
        }
        val name=receiptName(plan.sha256,pin);val path="$folder/$name"
        val link=sidecar(receipt,".remote")
        val known=NexusPhoneReview.load(link,32L shl 10)
        if(known!=null){
            require(known.getString("schema")=="nexus.retained-cloud-receipt-anchor/1"&&
                known.getString("browser")==account.browserScope&&known.getLong("folderId")==folderId&&
                known.getString("name")==name&&known.getString("sha256")==plan.sha256&&known.getLong("bytes")==plan.bytes)
            active()
            FgCloudRevision.Selection(path,known.getLong("objectId"),plan.bytes,known.getLong("modified"),plan.md5)
                .requireDetails(client.selectedFileDetails(path))
            return
        }
        active()
        val uploader=NduTeraboxClient.forAccount(c,account);uploader.connect();active()
        val accepted=uploader.uploadPinned(c,Uri.EMPTY,name,folder,account.scope,plan,
            {signal.throwIfCanceled();stop.get()},{_,_->},destinationCheck=active,openPrivate={local.inputStream()})
        val details=client.selectedFileDetails(path)
        val revision=FgCloudRevision.Selection(path,FgCloudRevision.number(details,"fs_id",-1L),plan.bytes,
            FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(details,"server_mtime",-1L)),plan.md5)
        revision.requireDetails(details)
        require(accepted.path==path&&accepted.size==plan.bytes&&accepted.fsId==revision.objectId&&accepted.hashVerified)
        val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024);var remaining=plan.bytes
        client.openRangeStream(path,0,remaining,revision).use{input->
            while(remaining>0){
                signal.throwIfCanceled();val n=input.read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt())
                require(n>0);digest.update(buffer,0,n);remaining-=n
            }
            require(input.read()==-1)
        }
        require(p.hex(digest.digest())==plan.sha256){"Cloud archive reconstruction receipt differs"}
        revision.requireDetails(client.selectedFileDetails(path));active()
        NexusPhoneReview.save(link,JSONObject().put("schema","nexus.retained-cloud-receipt-anchor/1")
            .put("browser",account.browserScope).put("folderId",folderId).put("name",name)
            .put("sha256",plan.sha256).put("bytes",plan.bytes).put("objectId",revision.objectId)
            .put("modified",revision.modified),16 shl 10)
    }
    /** Recover missing local metadata only for the previously pinned package,
     * the explicitly selected account and the operator's original signature.
     * Cloud filenames or unverified remote JSON are never accepted as a
     * local activation or permission. */
    private fun recoverReceipt(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        // Remote restoration is read-only. Pausing outbound publications
        // must not revoke the already bound filesystem or its old receipts.
        val owner=com.openlocal.office.core.FgPermanentStorage.checked(c)?.takeUnless{it.expired}?:return null
        val scope=owner.browser;val upload=owner.upload
        val account=NduSettings.uploadAccount(c,scope)?.takeIf{it.scope==upload&&it.cipherIdentity==owner.generation}?:return null
        val client=FgTeraboxClient.forScope(c,scope);client.requireScope(scope)
        val folderId=client.directoryIdentity(scope,folder);require(folderId>0)
        val wanted=Regex("nexus-([0-9a-f]{64})-${pin.profile}-${pin.sha}-receipt\\.bin")
        val candidates=ArrayList<NexusOrganizationListing.Child>()
        NexusOrganizationListing.walk(c,client,scope,folder,{signal.isCanceled},folderId,refresh=true){_,row->
            if(!row.folder&&wanted.matches(row.name))candidates.add(row)
        }
        for(row in candidates){
            signal.throwIfCanceled();require(NduSettings.stillAuthorized(c,account))
            val hash=checkNotNull(wanted.matchEntire(row.name)).groupValues[1]
            val size=FgCloudRevision.number(row.raw,"size",-1L)
            if(size !in 1..receiptRoom)continue
            val temp=File.createTempFile(".cloud-receipt-",".part",root(c))
            try{
                val details=client.selectedFileDetails(row.path)
                val md5=FgCloudRevision.checksum(details.optString("md5"))?:continue
                val exact=FgCloudRevision.Selection(row.path,row.id,size,
                    FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(details,"server_mtime",-1L)),md5)
                exact.requireDetails(details)
                val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024);var remaining=size
                client.openRangeStream(row.path,0,size,exact).use{input->
                    FileOutputStream(temp).use{out->
                        while(remaining>0){
                            signal.throwIfCanceled();val n=input.read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt())
                            require(n>0);digest.update(buffer,0,n);out.write(buffer,0,n);remaining-=n
                        }
                        require(input.read()==-1);out.fd.sync()
                    }
                }
                if(p.hex(digest.digest())!=hash)continue
                val body=NexusPhoneReview.load(AtomicFile(temp),receiptRoom,true)?:continue
                if(!(matches(body,pin)||NexusLearningCloudShards.matches(body,pin))||
                    body.optString("browser")!=scope||body.optLong("folderId")!=folderId)continue
                exact.requireDetails(client.selectedFileDetails(row.path));client.requireScope(scope)
                require(com.openlocal.office.core.FgPermanentStorage.current(c)?.let{it.generation==owner.generation&&!it.expired}==true&&
                    NduSettings.stillAuthorized(c,account))
                val target=record(c,pin,scope);val out=target.startWrite()
                try{temp.inputStream().use{it.copyTo(out)};signal.throwIfCanceled();target.finishWrite(out)}
                catch(error:Throwable){target.failWrite(out);throw error}
                sync(root(c));return body
            }catch(_:Exception){signal.throwIfCanceled()}
            finally{temp.delete()}
        }
        return null
    }

    private fun one(c:Context,pin:NexusPrivateReviewSource.Binding,client:FgTeraboxClient,
                    account:NduSettings.UploadAccount,folderId:Long,stop:AtomicBoolean,signal:CancellationSignal){
        val scope=account.browserScope
        fun active(){
            signal.throwIfCanceled()
            NduBoundUpload.active{stop.get()}
            require(com.azrael.pixivdumpsync.AppPower.enabled(c)&&NexusCloudPublication.directDestination(c)==account.scope&&NduSettings.stillAuthorized(c,account)){
                "Learning archive account changed or paused"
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
                publishReceipt(c,pin,receipt,client,account,folderId,signal,stop,::active)
                return
            }
            require(matches(known,pin)&&known.getLong("folderId")==folderId)
            FgCloudRevision.Selection(path(pin),known.getLong("objectId"),pin.bytes,known.getLong("modified"),known.getString("md5"))
                .requireDetails(client.selectedFileDetails(path(pin)))
            publishReceipt(c,pin,receipt,client,account,folderId,signal,stop,::active)
            return
        }
        val local=if(pin.kind=="knowledge")NexusKnowledgeFiles.file(c,pin) else NexusIntegratedExecutables.file(c,pin,signal)
        require(local.canonicalFile==local&&Files.isRegularFile(local.toPath(),LinkOption.NOFOLLOW_LINKS)&&local.length()==pin.bytes)
        // Large packages use content-addressed immutable blocks instead of
        // the provider's single-object ceiling. Unchanged exact blocks are
        // shared across accepted revisions and profiles in this account.
        if(pin.bytes>=NexusLearningCloudShards.threshold){
            NexusLearningCloudShards.backup(c,root(c),receipt,pin,local,client,account,folderId,signal,stop,::active)
            publishReceipt(c,pin,receipt,client,account,folderId,signal,stop,::active)
            return
        }
        val plan=retainedPlan(receipt,pin,local,signal,stop)
        active()
        // The existing exact-content upload session already reopens a
        // matching final object and rejects conflicts without replacing it.
        // No repeated complete archive-folder enumeration is required.
        val uploader=NduTeraboxClient.forAccount(c,account)
        uploader.connect();active()
        val proof=uploader.uploadPinned(c,Uri.EMPTY,name(pin),folder,account.scope,plan,
            {signal.throwIfCanceled();stop.get()},{_,_->},destinationCheck=::active,
            openPrivate={signal.throwIfCanceled();local.inputStream()})
        require(proof.path==path(pin)&&proof.size==pin.bytes&&proof.fsId>0&&proof.hashVerified)
        val details=client.selectedFileDetails(path(pin))
        val verified=FgCloudRevision.Selection(path(pin),proof.fsId,pin.bytes,
            FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(details,"server_mtime",-1L)),plan.md5)
        verified.requireDetails(details)
        verifyParts(client,scope,pin,verified,plan,receipt,signal,::active)
        active()
        NexusPhoneReview.save(receipt,JSONObject().put("schema",schema).put("profile",pin.profile)
            .put("namespace",pin.namespace).put("revision",pin.revision).put("sha256",pin.sha)
            .put("bytes",pin.bytes).put("browser",scope).put("upload",account.scope).put("folderId",folderId)
            .put("objectId",verified.objectId).put("modified",verified.modified).put("md5",plan.md5)
            .put("path",path(pin)).put("verifiedAt",System.currentTimeMillis())
            .put("verification","exact-ordered-source-part-sha256-readback").put("verifiedParts",plan.parts.size),16 shl 10)
        // Only the metadata sidecars are redundant after full verification.
        sidecar(receipt,".plan").delete();sidecar(receipt,".readback").delete()
        publishReceipt(c,pin,receipt,client,account,folderId,signal,stop,::active)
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
            // Reclaim only app-owned superseded local archive copies for
            // which both the package and its remote reconstruction receipt
            // were already independently verified. Never upload arbitrary
            // old trials to justify discarding them; never delete cloud data.
            for(pin in NexusIntegratedExecutables.supersededArchiveTargets(c,profile)){
                active()
                val receipt=record(c,pin,scope)
                if(!receipt.baseFile.isFile||!sidecar(receipt,".remote").baseFile.isFile)continue
                try{
                    one(c,pin,client,account,folderId,stop,signal)
                    active()
                    NexusIntegratedExecutables.reclaimSupersededArchive(c,pin,signal){
                        !signal.isCanceled&&!stop.get()&&NexusCloudPublication.directDestination(c)==upload&&
                            NduSettings.stillAuthorized(c,account)
                    }
                }catch(_:Exception){signal.throwIfCanceled()}
            }
            // A newer accepted combination may have arrived during transfer.
            // Retry the fresh roster, not an obsolete recorded job snapshot.
            return pins.map{it.sha}.toSet()==NexusIntegratedExecutables.archiveTargets(c,profile).map{it.sha}.toSet()
        }finally{uploading.unlock()}
    }

    /** The same immutable exact-byte archive and signed receipt authority
     * also stores issued Knowledge. No second upload account, no private
     * draft export, no local file eviction or semantic re-lowering. */
    internal fun backupKnowledge(c:Context,pin:NexusPrivateReviewSource.Binding,scope:String,
                                 stop:AtomicBoolean,signal:CancellationSignal):Boolean{
        NexusPrivateReviewSource.validate(pin);require(pin.kind=="knowledge")
        val upload=NexusCloudPublication.directDestination(c)?:return false
        val account=NduSettings.uploadAccount(c,scope)?.takeIf{it.scope==upload}?:return false
        if(!uploading.tryLock())return false
        try{
            val client=FgTeraboxClient.forScope(c,scope)
            fun active(){signal.throwIfCanceled();NduBoundUpload.active{stop.get()}
                require(com.azrael.pixivdumpsync.AppPower.enabled(c)&&NexusCloudPublication.directDestination(c)==upload&&
                    NduSettings.stillAuthorized(c,account));client.requireScope(scope)}
            active()
            val existing=C.locate(c,client,scope,folder,stop,0L,refresh=true,allowed={ !signal.isCanceled })
            val folderId=if(existing!=null){require(existing.folder&&existing.id>0);existing.id}
                else client.createDirectorySelected(scope,"/",0L,folder.substringAfterLast('/')){active();true}
            require(folderId>0&&client.directoryIdentity(scope,folder)==folderId)
            one(c,pin,client,account,folderId,stop,signal)
            active();return true
        }finally{uploading.unlock()}
    }

    /** Explicit on-demand inventory; no background rescans or transfers.
     * Classification uses independently verified signed receipt identity
     * and actual provider object/extent/clock. Unproven files remain
     * unclassified. All active scope and predecessor pins are frozen and
     * rechecked around one complete directory observation. */
    fun measure(c:Context,signal:CancellationSignal):NexusLearningCloudFootprint.Result?{
        val upload=NexusCloudPublication.directDestination(c)?:return null
        val scope=NduSettings.browserForReceipt(c,upload)?:return null
        val account=NduSettings.uploadAccount(c,scope)?.takeIf{it.scope==upload}?:return null
        val client=FgTeraboxClient.forScope(c,scope);client.requireScope(scope)
        fun activePins()=NexusIntegratedExecutables.profiles.flatMap{profile->
            signal.throwIfCanceled();NexusIntegratedExecutables.archiveTargets(c,profile)
        }.toSet()
        val active=activePins()
        val folderId=client.directoryIdentity(scope,folder);require(folderId>0)
        val directory=root(c)
        val records=ArrayList<Pair<NexusPrivateReviewSource.Binding,JSONObject>>()
        for(file in directory.listFiles().orEmpty()){
            signal.throwIfCanceled()
            if(!file.name.matches(Regex("E0[1-9]-[0-9a-f]{64}-${scope}\\.json"))||
                file.canonicalFile!=file||!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))continue
            val row=runCatching{NexusPhoneReview.load(AtomicFile(file),receiptRoom,true)}.getOrNull()?:continue
            val pin=runCatching{NexusPrivateReviewSource.Binding("integrated",row.getString("sha256"),row.getString("namespace"),
                row.getString("profile"),row.getString("revision"),row.getString("sha256"),row.getLong("bytes")).also{
                NexusPrivateReviewSource.validate(it)
            }}.getOrNull()?:continue
            if(row.optString("browser")==scope&&row.optLong("folderId")==folderId&&record(c,pin,scope).baseFile==file&&
                (matches(row,pin)||NexusLearningCloudShards.matches(row,pin)))records.add(pin to row)
        }
        val absent=active-records.map{it.first}.toSet()
        val result=NexusLearningCloudFootprint.Accumulator(absent.size,absent.fold(0L){sum,pin->Math.addExact(sum,pin.bytes)})
        for((pin,row) in records){
            signal.throwIfCanceled()
            val required=pin in active
            if(NexusLearningCloudShards.matches(row,pin)){
                NexusLearningCloudShards.footprintReferences(directory,row,pin).forEach{result.retain(it,required)}
            }else result.retain(NexusLearningCloudFootprint.Reference(path(pin),pin.bytes,
                NexusLearningCloudFootprint.Pin(row.getLong("objectId"),row.getLong("modified"))),required)
            // Count actual manifest bytes too, even if its remote anchor
            // is absent. Only an exact signed provider anchor is classified.
            val local=record(c,pin,scope)
            val manifest=local.baseFile
            val sha=manifest.inputStream().buffered().use{input->
                val hash=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024)
                while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break;if(n>0)hash.update(buffer,0,n)}
                p.hex(hash.digest())
            }
            val name=receiptName(sha,pin)
            val anchor=runCatching{NexusPhoneReview.load(sidecar(local,".remote"),32L shl 10)}.getOrNull()?.takeIf{
                it.optString("schema")=="nexus.retained-cloud-receipt-anchor/1"&&it.optString("name")==name&&
                    it.optString("sha256")==sha&&it.optString("browser")==scope&&it.optLong("folderId")==folderId&&it.optLong("bytes")==manifest.length()
            }
            result.retain(NexusLearningCloudFootprint.Reference("$folder/$name",manifest.length(),
                anchor?.let{NexusLearningCloudFootprint.Pin(it.getLong("objectId"),it.getLong("modified"))}),required)
        }
        NexusOrganizationListing.walk(c,client,scope,folder,{signal.isCanceled},folderId,refresh=true){_,row->
            val bytes=if(row.folder)0 else FgCloudRevision.number(row.raw,"size",-1L)
            val mtime=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row.raw,"server_mtime",-1L))
            result.observe(row.path,bytes,row.folder,row.id,mtime)
        }
        signal.throwIfCanceled();require(NexusCloudPublication.directDestination(c)==upload&&NduSettings.stillAuthorized(c,account))
        require(activePins()==active){"Accepted combination changed during cloud measurement; measure again"}
        return result.finish()
    }

    /** Missing local archive package recovery.
     * Verify the exact remote provider pin and every restored byte, then
     * publish the private file atomically. The native opener verifies its
     * authorized signed contents separately. */
    fun restore(c:Context,pin:NexusPrivateReviewSource.Binding,target:File,signal:CancellationSignal):Boolean{
        NexusPrivateReviewSource.validate(pin);require(pin.kind=="integrated"||pin.kind=="knowledge")
        val expected=if(pin.kind=="knowledge")File(c.noBackupFilesDir.canonicalFile,"nexus-knowledge/${p.digest(pin.namespace)}/${pin.sha}.asterion")
            else File(c.noBackupFilesDir.canonicalFile,"nexus-integrated-executables/${pin.profile}/${pin.sha}.asterion")
        require(target==expected&&target.canonicalFile==target)
        val lock=restores.computeIfAbsent(pin.profile){Any()}
        return synchronized(lock){
            if(Files.exists(target.toPath(),LinkOption.NOFOLLOW_LINKS))return@synchronized false
            var rows=root(c).listFiles().orEmpty().filter{it.name.startsWith("${pin.profile}-${pin.sha}-")&&it.name.endsWith(".json")&&
                it.canonicalFile==it&&Files.isRegularFile(it.toPath(),LinkOption.NOFOLLOW_LINKS)}
                .mapNotNull{runCatching{NexusPhoneReview.load(AtomicFile(it),(8L shl 20)+512L,true)}.getOrNull()}
                .filter{matches(it,pin)||NexusLearningCloudShards.matches(it,pin)}.sortedByDescending{it.getLong("verifiedAt")}
            if(rows.isEmpty()){
                val recovered=try{recoverReceipt(c,pin,signal)}catch(_:Exception){signal.throwIfCanceled();null}
                if(recovered==null)return@synchronized false
                rows=listOf(recovered)
            }
            val parent=checkNotNull(target.parentFile)
            require(NexusPhoneBudget.spendable(parent)>=pin.bytes){"Not enough private storage to recover the accepted cloud edition"}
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
                    val revision=FgCloudRevision.Selection(path(pin),row.getLong("objectId"),pin.bytes,row.getLong("modified"),row.getString("md5"))
                    revision.requireDetails(client.selectedFileDetails(path(pin)))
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
                    revision.requireDetails(client.selectedFileDetails(path(pin)));client.requireScope(scope)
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
