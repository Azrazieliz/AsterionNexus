package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.nio.file.Files

/** The real E09 Creator owns construction, independent execution, review,
 * rejection, exact-byte CAS and registration. Nexus only supplies separately
 * selected owner capabilities and a bounded durable host workspace.
 * No generated evidence or independent acceptance is manufactured here. */
internal object NexusNativeCreator {
    private val P=NexusCorpusProtocol
    private val jobId=Regex("[A-Za-z0-9_-]{1,128}")
    private val limitFields=setOf("maximumCandidateBytes","materializationMemoryBytes","maximumEvidenceBytes",
        "maximumInspectionBytes","maximumTasks","maximumStateBytes","maximumJournalBytes")
    private val budgetFields=setOf("work","read_bytes","output_bytes","memory_bytes","depth","branches")
    private val fields=setOf("creatorGrant","job","sourceNamespace","sourceRevision","acquisitionJob","acquisitionRequestDigest",
        "target","reviewer","approvedPlanDigest","limits","sessionBudget","perCallBudget")
    data class Grant(val raw:JSONObject,val job:String,val namespace:String,val profile:String,val expectedRevision:String?,
        val baselineSha:String?,val reviewer:JSONObject,val target:JSONObject,val sessionBudget:JSONObject,val perCallBudget:JSONObject,
        val limits:JSONObject,val approvedPlanDigest:String,val request:JSONObject)
    data class Selection(val grant:Grant,val targetKey:Uri,val reviewerFile:Uri)
    private fun budget(j:JSONObject):JSONObject{
        require(j.keys().asSequence().toSet()==budgetFields)
        for(field in budgetFields)P.integer(j,field,1,if(field=="depth")256L else Long.MAX_VALUE)
        return P.copy(j)
    }
    fun parse(text:String,g:NexusNativeAcquisition.Grant):Grant{
        val j=JSONObject(text)
        val accepted=if(j.has("downstream"))fields+"downstream" else fields
        require(j.keys().asSequence().toSet()==accepted&&j.get("creatorGrant")==true)
        val job=j.getString("job")
        require(jobId.matches(job)&&job!=g.job&&j.getString("sourceNamespace")==g.namespace&&j.getString("sourceRevision")==g.revision&&
            j.getString("acquisitionJob")==g.job&&j.getString("acquisitionRequestDigest")==P.digest(g.request)){
            "Creator grant must bind the exact signed acquisition objective and source revision"
        }
        val target=j.getJSONObject("target")
        val required=setOf("namespace","profile","expectedRevision","baselineSha256","authorityEpoch","ownerLabel","publicationGrant","obligations","preserve")
        require(target.keys().asSequence().toSet()==required)
        val namespace=target.getString("namespace");val profile=target.getString("profile")
        require(namespace==g.request.getString("namespace")&&namespace!=g.namespace&&profile==g.request.getString("derivative")&&
            profile.matches(Regex("[KE][0-9]{2}"))&&profile!="K07"){"Select the actual independent noncanonical target derivative"}
        val expected=if(target.isNull("expectedRevision"))null else target.getString("expectedRevision")
        val baseline=if(target.isNull("baselineSha256"))null else target.getString("baselineSha256")
        val mode=g.request.getString("mode")
        require(mode in setOf("original","reconstruction"))
        if(mode=="original")require(expected==null&&baseline==null){"New target must not replace an existing revision"}
        else{
            require(expected!=null&&baseline!=null&&P.sha.matches(expected)&&P.sha.matches(baseline))
            val existing=g.request.getJSONObject("constructionObjective").getJSONObject("existingFile")
            require(existing.getString("namespace")==namespace&&existing.getString("revision")==expected){
                "Reconstruction must refer to the exact existing independent signed parent"
            }
        }
        require(target.get("publicationGrant") is Boolean)
        P.integer(target,"authorityEpoch",0,Long.MAX_VALUE)
        P.text(target,"ownerLabel",512)
        val obligations=target.getJSONArray("obligations")
        val names=(0 until obligations.length()).map{obligations.getString(it)}
        require(names.isNotEmpty()&&names.distinct().size==names.size&&names.all{it.isNotBlank()}&&"profile_valid" in names)
        val preserve=target.getJSONArray("preserve")
        require(expected!=null||preserve.length()==0)
        for(i in 0 until preserve.length()){
            val row=preserve.getJSONObject(i)
            require(row.keys().asSequence().toSet()==setOf("id","pointer"))
            P.text(row,"id",512);require(row.getString("pointer").startsWith("/"))
        }
        val reviewer=j.getJSONObject("reviewer")
        require(reviewer.keys().asSequence().toSet()==setOf("namespace","revision","planObject","operation","requestRole","resultRole","maximumFileBytes"))
        val reviewerNamespace=P.text(reviewer,"namespace",256)
        require(reviewerNamespace!=namespace&&reviewerNamespace!=g.namespace&&P.sha.matches(reviewer.getString("revision")))
        for(field in listOf("planObject","operation","requestRole","resultRole"))P.text(reviewer,field,1024)
        P.integer(reviewer,"maximumFileBytes",1024,Long.MAX_VALUE)
        val trust=g.trust.trust.getJSONObject("trustedKeys")
        require(trust.has(namespace)&&trust.has(reviewerNamespace)){"Target and reviewer must already be in the exact acquisition opening trust"}
        j.optJSONObject("downstream")?.let{NexusDownstreamSources.validate(it,g,reviewerNamespace)}
        require(!j.has("downstream")||j.optJSONObject("downstream")!=null)
        val digest=j.getString("approvedPlanDigest");require(P.sha.matches(digest))
        val limits=j.getJSONObject("limits")
        require(limits.keys().asSequence().toSet()==limitFields)
        for(field in limitFields)P.integer(limits,field,1,Long.MAX_VALUE)
        // Local state retains its native framing bound; an owner-signed task allowance is not a fixed work population.
        require(limits.getLong("maximumStateBytes")<=64L*1024*1024&&
            limits.getLong("maximumJournalBytes")>=limits.getLong("maximumStateBytes")&&limits.getLong("maximumCandidateBytes")>=1024)
        val session=budget(j.getJSONObject("sessionBudget"));val call=budget(j.getJSONObject("perCallBudget"))
        for(field in budgetFields){
            require(call.getLong(field)<=session.getLong(field))
            if(g.trust.resources.has(field))require(session.getLong(field)<=g.trust.resources.getLong(field)){
                "Creator session exceeds the original owner resource ceiling"
            }
        }
        require(limits.getLong("materializationMemoryBytes")<=session.getLong("memory_bytes"))
        val request=JSONObject().put("target","selected").put("derivative",profile).put("identity",g.request.getString("identity"))
            .put("mode",mode).put("objective",g.request.getJSONObject("constructionObjective"))
            .put("evidence",JSONArray()).put("obligations",obligations).put("acquisitionJob",g.job).put("seed",g.request.get("seed"))
        return Grant(P.copy(j),job,namespace,profile,expected,baseline,P.copy(reviewer),P.copy(target),session,call,P.copy(limits),digest,request)
    }
    private fun directory(parent:File,name:String):File{
        val root=parent.canonicalFile
        val child=File(root,name)
        require(child.canonicalFile==child){"Unexpected private Creator path"}
        check(child.isDirectory||child.mkdirs()||child.isDirectory)
        return child
    }
    private fun root(c:Context)=directory(c.noBackupFilesDir,"nexus-native-creator")
    private fun workRoot(c:Context,g:NexusNativeAcquisition.Grant)=directory(directory(root(c),"work"),g.revision)
    private fun hostRoot(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant)=directory(directory(directory(root(c),"host"),g.revision),grant.job)
    private fun targetFile(c:Context,grant:Grant)=File(directory(root(c),"targets"),P.digest(grant.namespace)+".asterion")
    private fun syncReadbackDirectory(directory:File){
        val fd=Os.open(directory.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,0)
        try{
            require(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
            Os.fsync(fd)
        }finally{Os.close(fd)}
    }
    private fun hash(file:File,max:Long,signal:CancellationSignal):String{
        val length=file.length();require(length in 1..max)
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val block=ByteArray(128*1024);var total=0L
            while(true){
                signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                require(n>0&&n<=length-total);digest.update(block,0,n);total+=n
            }
            require(total==length&&file.length()==length)
        }
        return P.hex(digest.digest())
    }
    private fun inspectFile(file:File,g:NexusNativeAcquisition.Grant,grant:Grant,revision:String){
        val options=JSONObject(g.trust.trust.toString()).put("budget",grant.sessionBudget).put("revision",revision)
        NativePackage(file,options.toString()).use{native->
            val actual=JSONObject(native.request("{\"method\":\"capabilities\"}"))
            require(actual.getString("namespace")==grant.namespace&&actual.getString("profile")==grant.profile&&
                actual.getString("revision")==revision&&actual.getString("authority")=="Authorized"&&!actual.getBoolean("edit")){
                "Selected target is not the independently trusted exact signed revision"
            }
        }
    }
    /** Adopt an exact parent to a new private working target, never mutate
     * the selected document. A preexisting target must already be that parent;
     * a later native revision can never be overwritten by re-adoption. */
    fun adoptBaseline(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant,uri:Uri,signal:CancellationSignal){
        val expected=checkNotNull(grant.expectedRevision);val sha=checkNotNull(grant.baselineSha)
        val dest=targetFile(c,grant);val maximum=grant.limits.getLong("maximumCandidateBytes")
        NexusNativeHost.initialize(c)
        RandomAccessFile(File(dest.parentFile,dest.name+".host-adoption.lock"),"rw").use{handle->
            val lock=handle.channel.tryLock()?:throw IOException("Target baseline adoption already active")
            lock.use{
                if(dest.exists()){
                    require(dest.canonicalFile==dest&&hash(dest,maximum,signal)==sha){"A different target revision is retained; no overwrite authorized"}
                    inspectFile(dest,g,grant,expected);return
                }
                NexusNativeMigration.pinned(c,uri,signal,maximum){source->
                    val length=source.length()
                    require(length in 1..maximum&&length<=dest.parentFile!!.usableSpace/2)
                    val temporary=File.createTempFile("parent-",".part",dest.parentFile)
                    try{
                        source.inputStream().buffered().use{input->
                            temporary.outputStream().use{output->
                                val block=ByteArray(128*1024);var total=0L
                                while(true){
                                    signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                                    require(n>0&&n<=length-total);output.write(block,0,n);total+=n
                                }
                                require(total==length);output.fd.sync()
                            }
                        }
                        require(hash(temporary,maximum,signal)==sha){"Selected parent bytes do not match owner grant"}
                        inspectFile(temporary,g,grant,expected)
                        signal.throwIfCanceled()
                        // Hard link create-only is atomic; never overwrite a target
                        // that a concurrent native Creator has published.
                        // Android exposes no O_DIRECTORY constant. Open without
                        // following symlinks, then verify the descriptor is a
                        // directory before publishing and syncing its entry.
                        val directoryFd=Os.open(dest.parentFile!!.path,OsConstants.O_RDONLY or
                            OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,0)
                        try{
                            require(OsConstants.S_ISDIR(Os.fstat(directoryFd).st_mode)){"Unexpected target parent"}
                            Files.createLink(dest.toPath(),temporary.toPath())
                            Os.fsync(directoryFd)
                        }finally{Os.close(directoryFd)}
                    }finally{temporary.delete()}
                }
            }
        }
    }
    // Native authority scope includes target signing-key and reviewer paths.
    // Stable private aliases are recreated under a process-wide file lock,
    // with descriptors held for the exact operation. No private key bytes
    // are copied or retained; a killed process leaves only a stale symlink,
    // which is removed before the next native session is admitted.
    private fun removeAlias(alias:File){
        try{
            val stat=Os.lstat(alias.path)
            require(OsConstants.S_ISLNK(stat.st_mode)){"Unexpected private capability file"}
            Files.delete(alias.toPath())
        }catch(e:ErrnoException){if(e.errno!=OsConstants.ENOENT)throw e}
    }
    fun <T> withOpening(c:Context,g:NexusNativeAcquisition.Grant,selection:Selection,
                        dependencies:List<Uri>,signal:CancellationSignal,block:(JSONObject,File)->T):T{
        val grant=selection.grant;val host=hostRoot(c,g,grant);val target=targetFile(c,grant)
        require(target.canonicalFile==target)
        if(grant.expectedRevision!=null)require(target.isFile){"Adopt the exact signed parent before reconstruction"}
        return RandomAccessFile(File(host,"LOCK"),"rw").use{handle->
            val lock=handle.channel.tryLock()?:throw IOException("This native Creator job is already active")
            lock.use{
                val keyAlias=File(host,"target-key.fd")
                val reviewerAlias=File(host,"reviewer.fd")
                removeAlias(keyAlias);removeAlias(reviewerAlias)
                NexusNativeMigration.pinned(c,selection.targetKey,signal,32){key->
                    require(key.length()==32L){"Exact target-owner signing key required"}
                    NexusNativeMigration.pinned(c,selection.reviewerFile,signal,grant.reviewer.getLong("maximumFileBytes")){reviewer->
                        try{
                            Os.symlink(key.path,keyAlias.path);Os.symlink(reviewer.path,reviewerAlias.path)
                            val targetConfig=P.copy(grant.target)
                            targetConfig.remove("profile");targetConfig.remove("baselineSha256")
                            targetConfig.put("derivatives",JSONArray().put(grant.profile)).put("path",target.path).put("signingKeyFile",keyAlias.path)
                            val evaluator=P.copy(grant.reviewer)
                            evaluator.remove("maximumFileBytes");evaluator.put("file",reviewerAlias.path)
                            val config=P.copy(grant.limits).put("executionAuthorized",true).put("constructionGrant",true)
                                .put("journal",workRoot(c,g).path).put("targets",JSONObject().put("selected",targetConfig))
                                .put("evaluator",evaluator).put("approvedPlanDigest",grant.approvedPlanDigest)
                                .put("protectedGroups",g.configuration.getJSONArray("protectedGroups")).put("evidence",JSONObject())
                                .put("perCallBudget",grant.perCallBudget)
                                .put("nexusHostBinding",binding(g,grant,dependencies))
                            grant.raw.optJSONObject("downstream")?.let{NexusDownstreamSources.apply(c,it,config,signal)}
                            signal.throwIfCanceled()
                            block(config,target)
                        }finally{try{removeAlias(reviewerAlias)}finally{removeAlias(keyAlias)}}
                    }
                }
            }
        }
    }
    private fun binding(g:NexusNativeAcquisition.Grant,grant:Grant,dependencies:List<Uri>):String=
        P.digest(JSONObject().put("grant",grant.raw).put("acquisition",g.request)
            .put("construction",g.bindings).put("evaluation",g.evaluationBindings)
            .put("dependencies",JSONArray(dependencies.map{P.digest(it.toString())})))
    private fun journal(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant)=
        AtomicFile(File(hostRoot(c,g,grant),"creator-host-v2.json"))
    private fun read(file:AtomicFile):JSONObject?{
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
        return file.openRead().use{input->
            val extent=input.channel.size()
            val limit=NexusJournalWire.residentLimit(12)
            require(extent>0L){"Incomplete Creator host journal"}
            if(extent>limit.toLong())throw NexusResidentBudget.MemoryPressure()
            NexusJournalWire.admit(extent.toInt(),limit,12)
            val bytes=ByteArray(extent.toInt())
            var at=0
            while(at<bytes.size){
                val n=input.read(bytes,at,bytes.size-at);require(n>0){"Incomplete Creator host journal"}
                at+=n
            }
            require(input.read()==-1){"Creator host journal changed during reopening"}
            NexusJournalWire.decode(bytes,limit)
        }
    }
    private fun write(file:AtomicFile,state:JSONObject,beforeCommit:()->Unit={}){
        val text=state.toString()
        val extent=NexusJournalWire.utf8Extent(text)
        if(!NexusJournalWire.admitLocal(extent,4))throw NexusResidentBudget.MemoryPressure()
        val dir=checkNotNull(file.baseFile.parentFile)
        require(NexusPhoneBudget.spendable(dir)>=extent){"Insufficient private work storage for the retained Creator journal"}
        val bytes=P.utf8(text);require(bytes.size.toLong()==extent)
        val out=file.startWrite()
        try{
            val pending=NexusJournalWire.Pending(out,extent,{NexusPhoneBudget.spendable(dir)},{})
            pending.write(bytes);pending.finish();beforeCommit();file.finishWrite(out)
        }catch(e:Throwable){file.failWrite(out);throw e}
    }
    /** Historical UI evidence only. Never authorizes an operation or grants
     * continued access to a revoked corpus, evaluator or signing key. */
    fun retained(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant,dependencies:List<Uri>):JSONObject?{
        val state=read(journal(c,g,grant))?:return null
        if(state.optString("binding")!=binding(g,grant,dependencies))return null
        return JSONObject(state.toString()).put("historical",true)
    }
    internal fun requireObservedStep(operation:String,prior:JSONObject?,live:JSONObject){
        if(operation=="inspect")return
        require(prior!=null&&prior.isNull("pending")){"Inspect the signed Creator journal before another operation"}
        val receipt=prior.optJSONObject("receipt")?:error("Inspect the signed Creator journal first")
        for(field in listOf("job","producerRevision","sequence","phase","revision","published"))
            require(receipt.opt(field)==live.opt(field)){"Signed Creator state changed; inspect it again before advancing"}
    }
    /** Inspect the already published, independently verified revision. */
    fun inspectPublished(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant,dependencies:List<Uri>,receipt:JSONObject){
        val prior=read(journal(c,g,grant))?:error("Inspect the signed Creator journal first")
        require(prior.optString("binding")==binding(g,grant,dependencies)&&prior.isNull("pending"))
        val actual=checked(prior.getJSONObject("receipt"),g,grant)
        requireObservedStep("export",prior,receipt)
        require(actual.getBoolean("published")&&actual.optBoolean("publicationReadbackVerified")&&actual.getString("phase")=="complete")
        checkReview(actual,grant)
        val sha=actual.getString("publishedSha256");val bytes=actual.getLong("publishedBytes")
        require(sha==actual.getJSONObject("verification").getString("candidateSha256")&&bytes in 1..grant.limits.getLong("maximumCandidateBytes"))
        NexusPrivateReviewSource.launch(c,NexusPrivateReviewSource.Binding("published",P.digest(grant.namespace),
            grant.namespace,grant.profile,actual.getString("revision"),sha,bytes),g.trust.trust)
    }
    /** Persist an already independently published K01 to ordinary File
     * Creator storage, without needing a K07 registration or rewriting it. */
    fun retainPublishedCharacter(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant,dependencies:List<Uri>,
                                 receipt:JSONObject,signal:CancellationSignal):JSONObject{
        require(grant.profile=="K01")
        return retainPublishedKnowledge(c,g,grant,dependencies,receipt,signal)
    }

    /** K02 uses the same actual E09 independent review and readback
     * boundary as K01, without requiring any pre-existing Knowledge file. */
    fun retainPublishedKnowledge(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant,dependencies:List<Uri>,
                                 receipt:JSONObject,signal:CancellationSignal):JSONObject{
        require(grant.profile in setOf("K01","K02","K03","K04","K05","K06"))
        val host=hostRoot(c,g,grant)
        RandomAccessFile(File(host,"LOCK"),"rw").use{handle->
            (handle.channel.tryLock()?:throw IOException("Creator job is active")).use{
                val prior=read(journal(c,g,grant))?:error("Inspect the signed Creator journal first")
                require(prior.optString("binding")==binding(g,grant,dependencies)&&prior.isNull("pending"))
                val actual=checked(prior.getJSONObject("receipt"),g,grant)
                requireObservedStep("export",prior,receipt)
                require(actual.getBoolean("published")&&actual.optBoolean("publicationReadbackVerified")&&actual.getString("phase")=="complete")
                checkReview(actual,grant)
                val sha=actual.getString("publishedSha256");val bytes=actual.getLong("publishedBytes")
                require(sha==actual.getJSONObject("verification").getString("candidateSha256")&&bytes in 1..grant.limits.getLong("maximumCandidateBytes"))
                val file=NexusPublishedRevisionStore.readback(root(c),P.digest(grant.namespace),sha,bytes)
                return NexusKnowledgeFiles.retainIndependentCreatorKnowledge(c,file,g,grant,actual,signal).also{retained->
                    if(retained.optString("profile")=="K01")runCatching{NexusK07IntakeQueue.characterChanged(c,retained)}
                }
            }
        }
    }

    /** A separately reviewed, published E09 Executable can be explicitly used
     * as the first or basic ordinary edition. The old bootstrap route is not
     * fabricated, and an existing compared activation still requires its
     * established independent replacement/rollback procedure. */
    fun retainPublishedArtwork(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant,dependencies:List<Uri>,
                               receipt:JSONObject,signal:CancellationSignal):NexusIntegratedExecutables.Revision{
        require(grant.profile in NexusE09ArtworkAdmission.publishedProfiles&&g.request.getString("derivative")==grant.profile&&grant.target.getBoolean("publicationGrant"))
        val host=hostRoot(c,g,grant)
        RandomAccessFile(File(host,"LOCK"),"rw").use{handle->
            (handle.channel.tryLock()?:throw IOException("Creator job is active")).use{
                val prior=read(journal(c,g,grant))?:error("Inspect the signed Creator journal first")
                require(prior.optString("binding")==binding(g,grant,dependencies)&&prior.isNull("pending"))
                val actual=checked(prior.getJSONObject("receipt"),g,grant)
                requireObservedStep("export",prior,receipt)
                require(actual.getBoolean("published")&&actual.optBoolean("publicationReadbackVerified")&&actual.getString("phase")=="complete")
                checkReview(actual,grant)
                val sha=actual.getString("publishedSha256");val bytes=actual.getLong("publishedBytes");val revision=actual.getString("revision")
                require(sha==actual.getJSONObject("verification").getString("candidateSha256")&&bytes in 1..grant.limits.getLong("maximumCandidateBytes"))
                val file=NexusPublishedRevisionStore.readback(root(c),P.digest(grant.namespace),sha,bytes)
                val pin=NexusPrivateReviewSource.Binding("published",P.digest(grant.namespace),grant.namespace,grant.profile,revision,sha,bytes)
                val admission=g.trust.copy(accelerationQualifications=null)
                NexusNativeHost.initialize(c);inspectFile(file,g,grant,revision)
                val options=P.copy(admission.trust).put("revision",revision).put("compute",false).put("edit",false).put("preservedBaselineSha256",sha)
                NexusNativeTaskOptions.applyOpeningGrant(options,admission);NexusResidentBudget.requireOpening(c,options)
                val route=NativePackage.openEmbedded(file,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                    signal.setOnCancelListener(native::cancel)
                    try{
                        val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                        val report=closure.getJSONObject("report");val manifest=report.getString("signedManifestChunk")
                        require(closure.getBoolean("complete")&&P.sha.matches(manifest)&&report.getString("namespace")==pin.namespace&&
                            report.getString("revision")==revision&&report.getString("profile")==grant.profile&&report.getLong("physicalBytes")==bytes&&
                            report.getLong("committedBytes")==bytes&&report.getLong("ignoredTailBytes")==0L)
                        require(JSONObject(native.request("""{"method":"derivativeValidate"}""")).getString("state")=="structurally-admissible")
                        NexusE09ArtworkAdmission.inspect(native,pin,manifest)
                    }finally{signal.setOnCancelListener(null)}
                }
                val proof=JSONObject().put("schema",NexusE09ArtworkAdmission.publicationSchema(grant.profile)).put("namespace",pin.namespace)
                    .put("revision",revision).put("candidateSha256",sha).put("bytes",bytes).put("producerNamespace",g.namespace)
                    .put("producerRevision",g.revision).put("routeDigest",route).put("verification",actual.getJSONObject("verification"))
                NexusE09ArtworkAdmission.requirePublication(proof,pin);signal.throwIfCanceled()
                return NexusIntegratedExecutables.learningLease(c,grant.profile){
                    NexusIntegratedExecutables.install(c,grant.profile,file,admission,signal,creatorArtwork=proof)
                }
            }
        }
    }

    /** Export only the actual independently reviewed and published native
     * revision, not a candidate or reconstructed host approximation. */
    fun exportPublished(c:Context,g:NexusNativeAcquisition.Grant,grant:Grant,dependencies:List<Uri>,
                        receipt:JSONObject,uri:Uri,protected:List<Uri>,signal:CancellationSignal,resume:Boolean=false){
        val host=hostRoot(c,g,grant)
        RandomAccessFile(File(host,"LOCK"),"rw").use{handle->
            val lock=handle.channel.tryLock()?:throw IOException("Creator job is active")
            lock.use{
                val prior=read(journal(c,g,grant))?:error("Inspect the signed Creator journal first")
                require(prior.optString("binding")==binding(g,grant,dependencies)&&prior.isNull("pending"))
                val actual=checked(prior.getJSONObject("receipt"),g,grant)
                requireObservedStep("export",prior,receipt)
                require(actual.getBoolean("published")&&actual.optBoolean("publicationReadbackVerified")&&
                    actual.getString("phase")=="complete"){"Complete signed publication and registration before export"}
                checkReview(actual,grant)
                val sha=actual.getString("publishedSha256");val bytes=actual.getLong("publishedBytes")
                require(sha==actual.getJSONObject("verification").getString("candidateSha256")&&
                    bytes in 1..grant.limits.getLong("maximumCandidateBytes"))
                val file=NexusPublishedRevisionStore.readback(root(c),P.digest(grant.namespace),sha,bytes)
                NexusNativeHost.initialize(c)
                inspectFile(file,g,grant,actual.getString("revision"))
                NexusVerifiedNativeExport.copy(c,file,bytes,sha,uri,protected,signal,
                    "published:"+g.job+":"+grant.namespace+":"+actual.getString("revision"),resume)
            }
        }
    }
    internal fun checkReview(value:JSONObject,grant:Grant){
        val review=value.getJSONObject("verification")
        require(review.get("independent")==true&&review.get("actualExecution")==true&&
            review.getString("verifierNamespace")==grant.reviewer.getString("namespace")&&
            review.getString("verifierRevision")==grant.reviewer.getString("revision")&&
            review.getString("candidateRevision")==value.getString("revision")&&
            P.sha.matches(review.getString("candidateSha256"))){"Independent native review does not bind this actual candidate"}
        val witnesses=review.getJSONObject("witnesses")
        val obligations=grant.target.getJSONArray("obligations")
        require(witnesses.length()>0&&witnesses.keys().asSequence().all{witnesses.getJSONObject(it).getString("verdict")=="true"})
        for(i in 0 until obligations.length())require(witnesses.has(obligations.getString(i)))
    }
    internal fun dispatch(operation:String,live:JSONObject,grant:Grant):String{
        val phase=live.getString("phase")
        return when(operation){
            "inspect"->"inspect"
            "cancel"->"cancel"
            "advance"->{
                require(phase!="publication"){"Independent review completed; publication needs separate explicit confirmation"}
                "advance"
            }
            "publish"->{
                require(grant.target.get("publicationGrant")==true&&phase=="publication"&&!live.getBoolean("published")){
                    "No current explicitly granted pending publication"
                }
                checkReview(live,grant);"advance"
            }
            else->throw IllegalArgumentException("Invalid Creator operation")
        }
    }
    private fun checked(value:JSONObject,g:NexusNativeAcquisition.Grant,grant:Grant):JSONObject{
        require(value.getString("protocol")=="asterion.native-creator/1"&&value.getString("job")==grant.job&&
            value.getString("producerNamespace")==g.namespace&&value.getString("producerRevision")==g.revision&&
            value.getString("derivative")==grant.profile&&value.get("protectedTruthExposed")==false)
        P.integer(value,"sequence",0,Long.MAX_VALUE)
        val phase=value.getString("phase")
        require(phase in setOf("retained","construction","fitting","assembly","materialization","inspection","verification","succession",
            "review","publication","registration","complete","cancelled","rejected","memory-enrollment"))
        if(!value.isNull("namespace"))require(value.getString("namespace")==grant.namespace)
        if(!value.isNull("revision"))require(P.sha.matches(value.getString("revision")))
        if(value.getBoolean("published"))checkReview(value,grant)
        return value
    }
    fun run(c:Context,runtime:NativePackage,g:NexusNativeAcquisition.Grant,selection:Selection,target:File,
            operation:String,audit:NexusCorpusPartition.Stamp,signal:CancellationSignal,scopeBinding:String,
            continueUntilBoundary:Boolean=false,onProgress:(JSONObject)->Unit={},requireEvaluation:()->Unit):JSONObject{
        require(!continueUntilBoundary||operation=="advance")
        val grant=selection.grant
        require(audit.receipt.getBoolean("allThreePartitionsAdmitted")&&audit.receipt.getBoolean("sourceIdentityDisjoint"))
        fun current(){
            signal.throwIfCanceled()
            NexusNativeAcquisition.requireLiveGrant(g)
            NexusCorpusPartition.assertCurrent(c,audit,signal)
            requireEvaluation()
            NexusNativeAcquisition.requireLiveGrant(g)
            signal.throwIfCanceled()
        }
        fun invoke(op:String):JSONObject{
            current()
            val q=JSONObject().put("method","nativeCreator").put("job",grant.job).put("operation",op)
            if(op=="start")q.put("request",grant.request)
            val actual=checked(JSONObject(runtime.request(q.toString())),g,grant)
            current()
            return actual
        }
        val journal=journal(c,g,grant)
        var prior=read(journal)
        require(prior?.optString("binding")?.let{it==scopeBinding}!=false){"Creator host journal belongs to another exact grant"}
        fun intent(op:String,live:JSONObject?){
            // Commit the operation intent before the first native mutation.
            // A failed/uncertain return leaves it pending until explicit
            // signed inspection, never authorizing an implicit second slice.
            val next=JSONObject().put("binding",scopeBinding).put("pending",op)
                .put("receipt",prior?.optJSONObject("receipt")?:JSONObject.NULL)
                .put("observedSequence",live?.opt("sequence")?:JSONObject.NULL)
            write(journal,next)
        }
        fun retain(result:JSONObject):JSONObject{
            // Never mistake an independently admitted candidate for a published
            // working file; the real native summary controls the phase.
            val receipt=JSONObject()
            for(field in listOf("protocol","job","phase","constructionPhase","sequence","producerNamespace","producerRevision","derivative",
                "namespace","revision","published","previewAvailable","inspection","completedTasks","verification","status","protectedTruthExposed"))
                if(result.has(field))receipt.put(field,result.get(field))
            receipt.put("partitionAuditId",audit.receipt.getString("auditId")).put("nativeAuthority",true)
            if(result.getBoolean("published")){
                val expected=result.getJSONObject("verification").getString("candidateSha256")
                require(target==targetFile(c,grant)&&target.canonicalFile==target)
                val published=NexusPublishedRevisionStore.retainReadback(root(c),P.digest(grant.namespace),expected,
                    grant.limits.getLong("maximumCandidateBytes"),signal::throwIfCanceled,::syncReadbackDirectory){file->
                    inspectFile(file,g,grant,result.getString("revision"))
                }
                receipt.put("publicationReadbackVerified",true).put("publishedBytes",published.length()).put("publishedSha256",expected)
            }
    
            val saved=JSONObject().put("binding",scopeBinding).put("pending",JSONObject.NULL).put("receipt",receipt)
            write(journal,saved,::current);prior=saved
            return receipt
        }
        if(operation=="start"){
            val native=JSONObject(runtime.request(JSONObject().put("method","nativeAcquisition").put("operation","inspect").put("job",g.job).toString()))
            val state=NexusAcquisitionReceipts.validate(native,"inspect",g.job,g.namespace,g.revision,g.request,g.bindings,g.pageSize,"","")
            require(state.getString("phase")=="complete"&&state.getBoolean("candidateReady")){"Complete the actual signed acquisition before starting native Creator"}
            require(prior==null||prior!!.isNull("pending")||prior!!.optString("pending")=="start"){
                "Inspect the signed Creator journal to recover the interrupted operation"
            }
            intent("start",null);return retain(invoke("start"))
        }
        var live=invoke("inspect")
        requireObservedStep(operation,prior,live)
        if(operation=="inspect")return retain(live)
        if(!continueUntilBoundary){
            val op=dispatch(operation,live,grant)
            intent(operation,live)
            return retain(invoke(op))
        }
        // Each returned slice is persisted before the next native request.
        // Never cross publication or another explicit authority boundary.
        var latest=retain(live)
        onProgress(JSONObject(latest.toString()))
        while(NexusNativeAdvancePolicy.creatorContinues(live)){
            signal.throwIfCanceled()
            intent("advance",live)
            val next=invoke(dispatch("advance",live,grant))
            val progressed=NexusNativeAdvancePolicy.creatorProgress(live,next)
            live=next
            latest=retain(live)
            onProgress(JSONObject(latest.toString()))
            if(!progressed)break
        }
        return latest
    }
}
