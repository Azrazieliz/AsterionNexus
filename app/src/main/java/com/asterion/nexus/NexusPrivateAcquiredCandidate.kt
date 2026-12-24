package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale

/** Host admission of the actual signed E09 candidate handoff into the
 * existing nativeStageCandidate constructor. No local synthesis, file-code
 * supplied destination, independent acceptance or publication authority. */
internal object NexusPrivateAcquiredCandidate {
    private val P=NexusCorpusProtocol
    data class Grant(val namespace:String,val profile:String,val trust:JSONObject,val maximumBytes:Long,val epoch:Long)
    data class Authorization(val grant:Grant,val key:Uri)
    fun parse(text:String,g:NexusNativeAcquisition.Grant):Grant{
        val value=JSONObject(text)
        require(value.keys().asSequence().toSet()==setOf("privateMaterializationGrant","namespace","profile",
            "trust","maximumCandidateBytes","authorityEpoch")){"Exact independent private candidate grant required"}
        require(value.get("privateMaterializationGrant")==true&&g.request.optString("mode")=="original"){
            "Only independently created portable candidates are supported here. Existing-revision reconstruction needs its separate native target CAS."
        }
        val namespace=value.getString("namespace");val profile=value.getString("profile")
        require(namespace==g.request.getString("namespace")&&namespace!=g.namespace&&profile==g.request.getString("derivative")){
            "The target owner and derivative must match the actual E09 job, not its producer"
        }
        require(profile.matches(Regex("[KE][0-9]{2}"))&&profile!="K07"){"Canonical K07 must use its dedicated authority workflow"}
        val trust=NexusNativeDocumentSession.validatedTrust(value.getJSONObject("trust").toString())
        require(trust.getJSONObject("trustedKeys").has(namespace)){"Independent target public trust is missing"}
        return Grant(namespace,profile,trust,P.integer(value,"maximumCandidateBytes",1024,Long.MAX_VALUE),
            P.integer(value,"authorityEpoch",0,Long.MAX_VALUE))
    }
    private fun root(c:Context)=File(c.noBackupFilesDir,"nexus-e09-private-candidates").canonicalFile.apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
    private fun hash(file:File,max:Long,signal:CancellationSignal):String{
        val size=file.length();require(size in 1..max&&file.isFile)
        val digest=MessageDigest.getInstance("SHA-256");var received=0L
        file.inputStream().buffered().use{input->
            val block=ByteArray(128*1024)
            while(true){
                signal.throwIfCanceled()
                val n=input.read(block);if(n<0)break
                require(n>0&&n<=size-received){"Private candidate extent changed"}
                digest.update(block,0,n);received+=n
            }
        }
        require(received==size&&file.length()==size)
        return digest.digest().joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
    }
    /** The only permissible path-bearing chunks are the exact verified
     * candidate-span descriptors returned by the native signed E09 job.
     * Inline chunks retain their actual bytes and content digest. */
    internal fun chunks(native:JSONArray,work:File):JSONArray{
        val output=JSONArray();require(native.length() in 1..100_000)
        for(i in 0 until native.length()){
            val row=native.getJSONObject(i)
            val result=JSONObject().put("kind",P.integer(row,"kind",0,65535))
            if(row.has("path")){
                val digest=row.getString("expectedDigest")
                require(P.sha.matches(digest)&&P.sha.matches(row.getString("expectedSha256"))&&row.get("hostMaterialized")==true)
                require(!row.has("bytes")&&!row.has("offset")){"Native private candidate span must have exact complete extent"}
                val expected=File(work,"candidate-span-"+digest).absoluteFile
                val path=File(row.getString("path"))
                require(path.absolutePath==expected.absolutePath&&path.canonicalFile==expected&&path.isFile){
                    "Native handoff references a file outside its exact acquisition candidate spans"
                }
                val length=P.integer(row,"length",1,Long.MAX_VALUE)
                require(path.length()==length)
                result.put("path",expected.path).put("length",length).put("expectedSha256",row.getString("expectedSha256"))
                    .put("expectedDigest",digest)
            }else{
                require(!row.has("hostMaterialized")&&!row.has("acquisitionSpan")&&!row.has("acquisitionCandidateSpan")&&!row.has("offset"))
                val raw=row.get("bytes")
                val bytes=if(raw is JSONObject)raw.getJSONArray("nativeBytes")else raw as JSONArray
                require(bytes.length() in 1..16*1024*1024)
                val octets=ByteArray(bytes.length()){index->
                    val n=bytes.get(index)
                    require(n is Number&&n.toDouble()==n.toInt().toDouble()&&n.toInt() in 0..255)
                    n.toInt().toByte()
                }
                val actual=sha(octets)
                if(row.has("expectedSha256"))require(row.getString("expectedSha256")==actual)
                result.put("bytes",bytes).put("expectedSha256",actual)
                val nativeDigest=when{row.has("expectedDigest")->row.getString("expectedDigest")
                    row.has("chunk")->row.getString("chunk");else->null}
                nativeDigest?.let{require(P.sha.matches(it));result.put("expectedDigest",it)}
            }
            output.put(result)
        }
        return output
    }
    internal fun construction(native:JSONObject,grant:Grant,work:File,binding:JSONObject,stage:File,target:File,key:File):JSONObject{
        require(native.getString("namespace")==grant.namespace&&native.getString("derivative")==grant.profile&&native.get("portableClosure")==true)
        require(native.optJSONArray("assetTransfers")?.length()==0){"Native acquired asset closure is not materialized"}
        val records=native.getJSONObject("records")
        require(records.keys().asSequence().toSet()==setOf("objects","assertions","relations","mechanisms"))
        val id=native.getString("profile_id")
        val exports=native.getJSONObject("exports")
        val root=records.getJSONObject("objects").getJSONObject(id)
        require(root.getString("type")=="asterion:profile"&&exports.getJSONObject("asterion.profile").getString("object")==id&&
            P.same(root.getJSONObject("payload"),JSONObject().put("content",native.getJSONObject("content"))
                .put("data",native.getJSONObject("data")).put("operations",native.getJSONObject("operations")))){
            "Native profile is not the exact complete operative projection"
        }
        require(native.optJSONArray("validationReceipts")?.length() in listOf(null,0)){"Unaccepted closure cannot supply a validation receipt"}
        val discovery=when(val value=native.opt("discovery")){
            null,JSONObject.NULL->JSONObject()
            is JSONObject->P.copy(value)
            else->throw IOException("Native discovery projection is not an object")
        }
        require(!discovery.has("nexusAcquisitionBinding"))
        discovery.put("nexusAcquisitionBinding",binding)
        val q=JSONObject(grant.trust.toString()).put("method","nativeStageCandidate").put("construct",true).put("edit",true)
            .put("namespace",grant.namespace).put("profile",grant.profile).put("path",target.path).put("stagingPath",stage.path)
            .put("signingKeyFile",key.path).put("maximumCandidateBytes",grant.maximumBytes).put("authorityEpoch",grant.epoch)
            .put("records",records).put("chunks",chunks(native.getJSONArray("chunks"),work)).put("exports",exports)
            .put("discovery",discovery)
        for(field in listOf("ownedRoots","evidenceRoots","dependencies")){
            native.optJSONArray(field)?.let{q.put(field,it)}
        }
        return q
    }
    /** A standing owner ceiling is not an allocation request. Retain the
     * actual current storage reserve and admit a finite materialization slice;
     * the signed source target, exact chunk set and final byte verification do
     * not change. A smaller actual candidate need not have the owner's entire
     * originally available volume free at the end of training. */
    internal fun candidateWorkspace(ownerCeiling:Long,usable:Long):Long{
        require(ownerCeiling>0&&usable>=0)
        return minOf(ownerCeiling,usable/2,NexusPhoneBudget.spendableFrom(usable))
    }
    fun stage(c:Context,runtime:NativePackage,g:NexusNativeAcquisition.Grant,auth:Authorization,
              native:JSONObject,result:JSONObject,work:File,audit:JSONObject,signal:CancellationSignal,
              requireCurrent:()->Unit):JSONObject{
        val grant=auth.grant
        require(audit.getBoolean("allThreePartitionsAdmitted")&&audit.getBoolean("sourceIdentityDisjoint")&&
            result.getString("state")=="unaccepted-native-closure"&&result.getBoolean("acquisitionPerformed")&&
            !result.getBoolean("accepted")&&!result.getBoolean("qualityVerified")&&!result.getBoolean("sealedTruthConsumed"))
        val binding=JSONObject().put("sourceNamespace",g.namespace).put("sourceRevision",g.revision).put("job",g.job)
            .put("requestDigest",result.getString("requestDigest")).put("projectionDigest",result.getString("returnedProjectionSha256"))
            .put("partitionAuditId",audit.getString("auditId")).put("targetNamespace",grant.namespace).put("profile",grant.profile)
            .put("targetTrustDigest",P.digest(grant.trust)).put("maximumCandidateBytes",grant.maximumBytes).put("authorityEpoch",grant.epoch)
        require(P.digest(native.toString())==binding.getString("projectionDigest"))
        val id=P.digest(binding)
        val dir=root(c);val stage=File(dir,id+".asterion");val target=File(dir,"unpublished-"+id+".asterion")
        RandomAccessFile(File(dir,id+".lock"),"rw").use{handle->
            val lock=handle.channel.tryLock()?:throw IOException("Candidate materialization is already active")
            lock.use{
                require(!target.exists()){"Private target was unexpectedly published; no overwrite is authorized"}
                var nativeReceipt:JSONObject?=null
                if(!stage.exists()){
                    val available=candidateWorkspace(grant.maximumBytes,dir.usableSpace)
                    require(available>=1024){"Insufficient actual free workspace for the acquired candidate"}
                    val workspace=grant.copy(maximumBytes=available)
                    val jobRoot=File(work,g.job).canonicalFile
                    require(jobRoot.parentFile==work.canonicalFile)
                    nativeReceipt=NexusNativeMigration.pinned(c,auth.key,signal,32){keyPath->
                        require(keyPath.length()==32L){"Exact independent target signing key required"}
                        signal.throwIfCanceled()
                        val encoded=construction(native,workspace,jobRoot,binding,stage,target,keyPath).toString()
                        requireCurrent()
                        JSONObject(runtime.request(encoded))
                    }
                    val receipt=checkNotNull(nativeReceipt)
                    require(receipt.getString("candidateFile")==stage.path&&receipt.getString("targetPath")==target.path&&
                        receipt.getString("state")=="private_unpublished_candidate"&&receipt.get("published")==false&&
                        receipt.get("nativeProfileValid")==true&&receipt.get("closureVerified")==true&&receipt.get("empiricalReleaseVerified")==false&&
                        receipt.getString("namespace")==grant.namespace&&receipt.getString("profile")==grant.profile&&receipt.getLong("candidateBytes") in 1..available)
                }
                // Independent trusted read-only reopen also recovers a
                // process death after the native create-only commit. It never
                // substitutes for the missing materialization budget receipt.
                require(stage.canonicalFile==stage&&stage.isFile)
                val options=JSONObject(grant.trust.toString())
                val inspection=NativePackage.openEmbedded(stage,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{candidate->
                    val capabilities=JSONObject(candidate.request("{\"method\":\"capabilities\"}"))
                    require(capabilities.getString("authority")=="Authorized"&&capabilities.getString("namespace")==grant.namespace&&
                        capabilities.getString("profile")==grant.profile&&!capabilities.getBoolean("edit"))
                    JSONObject(candidate.request("{\"method\":\"inspect\"}")).also{
                        require(it.getString("revision")==capabilities.getString("revision")&&
                            P.same(it.getJSONObject("discovery").getJSONObject("nexusAcquisitionBinding"),binding))
                    }
                }
                val digest=hash(stage,grant.maximumBytes,signal)
                nativeReceipt?.let{
                    require(it.getString("candidateSha256")==digest&&it.getLong("candidateBytes")==stage.length()&&
                        it.getString("revision")==inspection.getString("revision"))
                }
                signal.throwIfCanceled()
                return JSONObject().put("protocol","nexus-private-acquired-candidate/1").put("id",id)
                    .put("namespace",grant.namespace).put("profile",grant.profile).put("revision",inspection.getString("revision"))
                    .put("sha256",digest).put("bytes",stage.length()).put("binding",binding)
                    .put("signedCandidateReopened",true).put("nativeMaterializationReceiptObserved",nativeReceipt!=null)
                    .put("canonicalWrite",false).put("published",false).put("accepted",false).put("qualityVerified",false)
                    .put("state","private_unpublished_candidate")
            }
        }
    }
    /** Inspect actual signed bytes, without enabling computation or publication. */
    fun inspect(c:Context,receipt:JSONObject,grant:Grant){
        require(receipt.getString("protocol")=="nexus-private-acquired-candidate/1"&&
            receipt.getBoolean("signedCandidateReopened")&&!receipt.getBoolean("published")&&!receipt.getBoolean("accepted"))
        val binding=receipt.getJSONObject("binding")
        require(P.digest(binding)==receipt.getString("id")&&
            binding.getString("targetTrustDigest")==P.digest(grant.trust)&&binding.getString("targetNamespace")==grant.namespace&&
            receipt.getString("namespace")==grant.namespace&&receipt.getString("profile")==grant.profile&&
            receipt.getLong("bytes")<=grant.maximumBytes)
        NexusPrivateReviewSource.launch(c,NexusPrivateReviewSource.Binding("candidate",receipt.getString("id"),
            grant.namespace,grant.profile,receipt.getString("revision"),receipt.getString("sha256"),receipt.getLong("bytes")),grant.trust)
    }
    /** User-selected new document or exact admitted recovery destination; retain the private candidate on
     * any failure and check the returned provider bytes before success. */
    fun export(c:Context,receipt:JSONObject,uri:Uri,protected:List<Uri>,signal:CancellationSignal,resume:Boolean=false){
        require(uri.scheme=="content"&&receipt.getString("protocol")=="nexus-private-acquired-candidate/1"&&
            receipt.get("published")==false&&receipt.get("accepted")==false)
        val id=receipt.getString("id");require(P.sha.matches(id))
        val file=File(root(c),id+".asterion")
        NexusVerifiedNativeExport.copy(c,file,receipt.getLong("bytes"),receipt.getString("sha256"),uri,protected,signal,
            "private:"+id+":"+receipt.getString("revision"),resume)
    }
}
