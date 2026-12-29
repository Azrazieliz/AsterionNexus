package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import org.asterion.runtime.FusionArchiveMigration
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** An owner-selected host grant, not an intelligence format or a second
 * taxonomy. The original signed K07 runtime validates every source member,
 * projection page, namespace and counter. Staging conveys no activation grant. */
internal object NexusNativeMigration {
    private const val JSON_LIMIT=8*1024*1024
    private val digest=Regex("[0-9a-f]{64}")
    data class Grant(val trust:NexusNativeTaskOptions.Admission,val namespace:String,val baseline:String,
                     val source:JSONObject,val header:JSONObject,val maximumArchiveBytes:Long,
                     val reviewAuthority:String?=null)
    fun readText(c:Context,uri:Uri,signal:CancellationSignal,limit:Int=JSON_LIMIT):String{
        require(uri.scheme=="content")
        val bytes=ByteArrayOutputStream()
        val fd=c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Selected input unavailable")
        ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            val block=ByteArray(64*1024)
            while(true){
                signal.throwIfCanceled()
                val n=input.read(block)
                if(n<0)break
                require(n>0&&n<=limit-bytes.size()){"Selected JSON exceeds the admitted native page bound"}
                bytes.write(block,0,n)
            }
        }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    }
    fun parse(text:String):Grant{
        val value=JSONObject(text)
        require(value.keys().asSequence().toSet()-"reviewAuthority"==setOf("trust","namespace","baseline","source","header","maximumArchiveBytes")){
            "Select the exact owner migration grant: trust, namespace, baseline, source, header and maximumArchiveBytes"
        }
        val trust=NexusNativeTaskOptions.parse(value.getJSONObject("trust").toString())
        val namespace=value.getString("namespace")
        val baseline=value.getString("baseline")
        val source=value.getJSONObject("source")
        val header=value.getJSONObject("header")
        require(namespace.isNotBlank()&&namespace.length<=256&&digest.matches(baseline))
        require(source.getString("contract")=="asterion.fusion-legacy-json/1"&&source.getBoolean("completeEnumeration")&&NexusNativeTaskOptions.positiveInteger(source,"entryCount")>0)
        for(field in listOf("archiveSha256","headerDigest","projectionChain"))require(digest.matches(source.getString(field)))
        val members=header.getJSONObject("legacyMembers")
        require(members.length() in 1..100000)
        require(members.keys().asSequence().all{key->
            key.length in 1..1024&&!key.contains('\\')&&!key.contains('\u0000')&&
                key.split('/').none{it.isEmpty()||it=="."||it==".."}
        })
        val max=NexusNativeTaskOptions.positiveInteger(value,"maximumArchiveBytes")
        val reviewer=if(value.has("reviewAuthority")){
            val name=value.get("reviewAuthority")
            require(name is String&&name!=namespace&&trust.trust.getJSONObject("trustedKeys").has(name)){
                "The reviewer must be separately enrolled under the selected public trust roots"
            }
            name
        }else null
        return Grant(trust,namespace,baseline,source,header,max,reviewer)
    }

    private fun root(c:Context)=File(c.filesDir,"asterion-documents").canonicalFile
    fun workingPackages(c:Context):List<File>{
        val dir=root(c)
        return dir.listFiles()?.filter{it.isFile&&it.canonicalFile.parentFile==dir&&it.name.endsWith(".asterion",true)}
            ?.sortedBy{it.name.lowercase()}?:emptyList()
    }
    private fun local(c:Context,file:File):File=file.canonicalFile.also{
        require(it.parentFile==root(c)&&it.isFile&&it.name.endsWith(".asterion",true)){
            "Migration writes only to the owner's selected local native working package"
        }
    }

    /** Explicitly adopt one portable native K07 file as a working package.
     * The original provider file is unchanged. This is not a copy of the
     * media corpus. The verified signed baseline is checked before publish. */
    fun importWorking(c:Context,uri:Uri,grant:Grant,signal:CancellationSignal):File =
        importWorkingPackage(c,uri,"K07",grant.namespace,grant.baseline,grant.trust,signal)

    internal fun requireBaseline(actual:JSONObject,profile:String,namespace:String,baseline:String){
        require(actual.getString("profile")==profile&&actual.getString("namespace")==namespace&&
            actual.getString("revision")==baseline&&actual.getString("authority")=="Authorized"&&
            !actual.getBoolean("edit")){
            "Selected working file is not the independently authorized exact signed baseline"
        }
    }

    private fun inspectBaseline(c:Context,file:File,profile:String,namespace:String,baseline:String,
                                trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal){
        signal.throwIfCanceled()
        require(file.isFile&&file.canonicalFile==file&&file.parentFile==root(c)){
            "Native working file must be a regular private package"
        }
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->
            NativePackage.openEmbedded(file,trust.trust.toString(),client).use{runtime->
                signal.setOnCancelListener(runtime::cancel)
                try{
                    signal.throwIfCanceled()
                    requireBaseline(JSONObject(runtime.request("{\"method\":\"capabilities\"}")),profile,namespace,baseline)
                    signal.throwIfCanceled()
                }finally{signal.setOnCancelListener(null)}
            }
        }
    }

    internal fun exactWorkingName(profile:String,revision:String):String{
        require(profile in setOf("K07","E09","E01","E02","E03","E04","E05")&&digest.matches(revision))
        return profile+"-"+revision+".asterion"
    }
    /** The internally signed image source is an exact private working file,
     * not a ready installed executable and not copied from Creator. */
    @Synchronized internal fun commitImageSeed(c:Context,stage:File,profile:String,namespace:String,revision:String,
        trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal):File{
        require(profile in setOf("E01","E02")&&stage.parentFile==root(c)&&stage.isFile&&stage.canonicalFile==stage)
        inspectBaseline(c,stage,profile,namespace,revision,trust,signal)
        val target=File(root(c),exactWorkingName(profile,revision))
        if(!target.exists())android.system.Os.link(stage.path,target.path)
        inspectBaseline(c,target,profile,namespace,revision,trust,signal)
        require(stage.delete())
        return target
    }
    /** Geometry keeps the staged hard link until the private source index
     * has been atomically saved, so a process exit cannot lose the seed. */
    @Synchronized internal fun commitGeometrySeed(c:Context,stage:File,namespace:String,revision:String,
        trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal):File{
        require(stage.parentFile==root(c)&&stage.isFile&&stage.canonicalFile==stage)
        inspectBaseline(c,stage,"E03",namespace,revision,trust,signal)
        val target=File(root(c),exactWorkingName("E03",revision))
        if(!target.exists())android.system.Os.link(stage.path,target.path)
        inspectBaseline(c,target,"E03",namespace,revision,trust,signal)
        return target
    }
    @Synchronized internal fun commitAnimationSeed(c:Context,stage:File,namespace:String,revision:String,
        trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal):File{
        require(stage.parentFile==root(c)&&stage.isFile&&stage.canonicalFile==stage)
        inspectBaseline(c,stage,"E04",namespace,revision,trust,signal)
        val target=File(root(c),exactWorkingName("E04",revision))
        if(!target.exists())android.system.Os.link(stage.path,target.path)
        inspectBaseline(c,target,"E04",namespace,revision,trust,signal)
        return target
    }
    @Synchronized internal fun commitSoundSeed(c:Context,stage:File,namespace:String,revision:String,
        trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal):File{
        require(stage.parentFile==root(c)&&stage.isFile&&stage.canonicalFile==stage)
        inspectBaseline(c,stage,"E05",namespace,revision,trust,signal)
        val target=File(root(c),exactWorkingName("E05",revision))
        if(!target.exists())android.system.Os.link(stage.path,target.path)
        inspectBaseline(c,target,"E05",namespace,revision,trust,signal)
        return target
    }
    /** Existing private files can be selected automatically only after the
     * actual native signature, profile, namespace and revision are verified. */
    internal fun retainedBaseline(c:Context,profile:String,namespace:String,revision:String,
                                 trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal):File?{
        val target=File(root(c),exactWorkingName(profile,revision))
        if(!target.exists())return null
        inspectBaseline(c,target,profile,namespace,revision,trust,signal)
        NexusNativeWorkingSource.source(c,target,namespace,revision)
        return target
    }

    internal fun importWorkingPackage(c:Context,uri:Uri,profile:String,namespace:String,baseline:String,
                                      trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal):File{
        require(profile in setOf("K07","E09","E01","E02")&&digest.matches(baseline))
        require(uri.scheme=="content")
        val dir=root(c)
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val dest=File(dir,exactWorkingName(profile,baseline))
        return NexusNativeWorkingSource.adopt(c,uri,dest,profile,namespace,baseline,signal){branch->
            inspectBaseline(c,branch,profile,namespace,baseline,trust,signal)
        }
    }

    internal fun <T> pinned(c:Context,uri:Uri,signal:CancellationSignal,max:Long,block:(File)->T):T{
        require(uri.scheme=="content")
        return (c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Selected original unavailable")).use{fd->
            val stat=Os.fstat(fd.fileDescriptor)
            require(OsConstants.S_ISREG(stat.st_mode)&&stat.st_size in 1..max){"Selected source must expose an admitted seekable original"}
            Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_CUR)
            signal.throwIfCanceled()
            block(File("/proc/self/fd/"+fd.fd))
        }
    }

    /** Reopen the actual current signed head on each bounded operation. The
     * native writer checks expected revision under its own publication lock.
     * No private signing key is copied, persisted in preferences or logged. */
    @Synchronized private fun <T> session(c:Context,file:File,grant:Grant,key:Uri,signal:CancellationSignal,
                            transfer:JSONObject?=null,intake:JSONObject?=null,living:JSONObject?=null,block:(NativePackage,JSONObject)->T):T{
        val target=local(c,file)
        NexusNativeWorkingSource.source(c,target,grant.namespace,grant.baseline)
        NexusNativeHost.initialize(c)
        return pinned(c,key,signal,32){keyPath->
            require(keyPath.length()==32L){"Select the exact owner 32-byte signing key"}
            val host=NexusNativeTaskOptions.durable(c,grant.baseline,grant.trust)
                .put("taskGrant",false).put("executionAuthorized",false)
                .put("canonicalMigration",JSONObject().put("migrationGrant",true)
                    .put("namespace",grant.namespace).put("baseline",grant.baseline).put("source",grant.source))
            if(transfer!=null){
                val migration=host.getJSONObject("canonicalMigration")
                for(field in transfer.keys())migration.put(field,transfer.get(field))
            }
            if(living!=null){
                val operation=living.getString("operation")
                require(operation in setOf("families","resolve-series","get-character","get-tag","roster-bindings-page","roster-postings-page","roster-legacy-checks","refine-tag-relationships","set-character-attribute","add-tag","add-series","refresh-series-source","register-character","conflict-character-association"))
                host.put("k07LivingIndex",JSONObject().put("namespace",grant.namespace).put("request",living)
                    .put("write",operation in setOf("add-tag","add-series","refresh-series-source","register-character","set-character-attribute","refine-tag-relationships","conflict-character-association")))
            }
            val options=JSONObject(grant.trust.trust.toString()).put("edit",true).put("compute",true)
                .put("signingKeyFile",keyPath.path).put("taskRuntime",host)
            val conflict=living?.takeIf{it.optString("operation")=="conflict-character-association"}
            val dependency=intake?.getJSONObject("source")?:conflict?.getJSONObject("source")
            if(dependency!=null){
                val source=dependency
                val row=NexusKnowledgeFiles.resolve(c,source.getString("namespace"),source.getString("sha256"))
                val pin=NexusKnowledgeFiles.binding(row);require(pin.profile=="K01"&&pin.revision==source.getString("revision"))
                val sourceTrust=NexusKnowledgeFiles.admission(c,pin).trust
                val roots=options.getJSONObject("trustedKeys");val ns=pin.namespace
                fun strings(a:org.json.JSONArray?)=(0 until (a?.length()?:0)).map{a!!.getString(it).lowercase()}
                roots.put(ns,org.json.JSONArray((strings(roots.optJSONArray(ns))+strings(sourceTrust.getJSONObject("trustedKeys").getJSONArray(ns))).distinct()))
                options.put("revokedKeys",org.json.JSONArray((strings(options.optJSONArray("revokedKeys"))+strings(sourceTrust.optJSONArray("revokedKeys"))).distinct()))
                val epochs=options.optJSONObject("minimumEpochs")?:JSONObject()
                epochs.put(ns,maxOf(epochs.optLong(ns),sourceTrust.optJSONObject("minimumEpochs")?.optLong(ns)?:0L));options.put("minimumEpochs",epochs)
                options.put("dependencies",org.json.JSONArray().put(JSONObject().put("path",NexusKnowledgeFiles.file(c,pin).path).put("revision",pin.revision)))
                if(intake!=null)host.put("independentK01Intake",JSONObject().put("source",source).put("commit",intake.optBoolean("commit")))
                if(conflict!=null){
                    require(NexusCorpusProtocol.same(NexusKnowledgeAutonomy.correction(c,row,signal)?:error("Current exact owner correction missing"),conflict.getJSONObject("correction")))
                    host.put("k07ConflictDemotion",JSONObject().put("request",conflict).put("verifiedSource",source))
                }
            }
            NexusNativeHost.configureTrustedCompute(c,options,grant.trust)
            NexusCorpusClient.embedded(c).use{client->
                NativePackage.openEmbedded(target,options.toString(),client).use{runtime->
                    val actual=JSONObject(runtime.request("{\"method\":\"capabilities\"}"))
                    require(actual.getString("profile")=="K07"&&actual.getString("namespace")==grant.namespace&&
                        actual.getBoolean("edit")&&actual.getString("authority")=="Authorized"){"Exact authorized writable K07 required"}
                    val status=FusionArchiveMigration.status(runtime)
                    require(status.getString("namespace")==grant.namespace&&digest.matches(status.getString("revision")))
                    if(!status.isNull("pending"))require(NexusMigrationFrontier.sourceMatches(status,grant.source)){
                        "The selected signed migration stage belongs to a different source grant"
                    }
                    signal.throwIfCanceled()
                    signal.setOnCancelListener(runtime::cancel)
                    try{block(runtime,status)}finally{signal.setOnCancelListener(null)}
                }
            }
        }
    }
    fun status(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal)=session(c,file,g,key,s){_,status->status}
    internal fun independentIntake(c:Context,file:File,g:Grant,key:Uri,source:JSONObject,series:String?,preview:String?,s:CancellationSignal):JSONObject{
        val verified=NexusK01IdentificationIntake.read(c,source,s)
        require(verified.getString("state")=="source-verified-registration-pending")
        val authorization=JSONObject().put("source",source).put("commit",preview!=null)
        return session(c,file,g,key,s,intake=authorization){runtime,status->
            require(status.getJSONObject("nativeMigration").getString("mode")=="local-k07")
            val q=JSONObject().put("method","nativeIndependentK01Intake").put("expected",status.getString("revision"))
                .put("source",source).put("operation",if(preview==null)"preview" else "commit")
            if(!series.isNullOrBlank())q.put("series",series)
            if(preview!=null)q.put("preview",preview)
            JSONObject(runtime.request(q.toString()))
        }
    }

    internal fun living(c:Context,file:File,g:Grant,key:Uri,request:JSONObject,s:CancellationSignal):JSONObject=
        session(c,file,g,key,s,living=request){runtime,status->
            require(status.getJSONObject("nativeMigration").getString("mode")=="local-k07")
            if(request.optString("operation")=="conflict-character-association"){
                require(status.getString("revision")==request.getString("expectedCatalogRevision"))
                val source=request.getJSONObject("source")
                val row=NexusKnowledgeFiles.resolve(c,source.getString("namespace"),source.getString("sha256"))
                require(NexusCorpusProtocol.same(NexusKnowledgeAutonomy.correction(c,row,s)?:error("Current exact owner correction missing"),request.getJSONObject("correction")))
            }
            val q=JSONObject().put("method","nativeK07LivingIndex").put("expected",status.getString("revision")).put("request",request)
            JSONObject(runtime.request(q.toString()))
        }

    private fun reviewed(g:Grant,inputs:NexusK07Review.Inputs)=JSONObject()
        .put("reviewAuthority",requireNotNull(g.reviewAuthority){"A separately enrolled reviewer is required"})
        .put("installedReview",inputs.statement).put("installedEvidence",inputs.binding)
    internal fun checkReview(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal,ready:String,inputs:NexusK07Review.Inputs)=
        session(c,file,g,key,s,reviewed(g,inputs)){runtime,status->
            NexusK07Review.ready(g,status,ready,inputs.binding)
            FusionArchiveMigration.verifyInstalledReview(runtime,ready,g.source).also{
                require(it.getString("schema")=="asterion.k07-transfer-preflight/1"&&
                    it.getString("revision")==ready&&it.getString("namespace")==g.namespace&&
                    it.getString("issuer")==g.reviewAuthority&&digest.matches(it.getString("reviewDigest"))&&
                    digest.matches(it.getString("requiredFreezeReceipt"))&&!it.getBoolean("activationAuthorized")&&
                    !it.getBoolean("authorityTransferred"))
            }
        }
    internal fun publishReviewed(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal,ready:String,
                                inputs:NexusK07Review.Inputs,freeze:String):String{
        val authorization=reviewed(g,inputs).put("activationGrant",true)
            .put("legacyWriterFrozen",true).put("freezeReceipt",freeze)
        return session(c,file,g,key,s,authorization){runtime,status->
            NexusK07Review.ready(g,status,ready,inputs.binding)
            var published:String?=null
            NexusK07Review.whileExact(c,freeze,s,inputs){
                published=FusionArchiveMigration.activate(runtime,ready,g.source,freeze).getString("revision")
            }
            requireNotNull(published).also{require(digest.matches(it)&&it!=ready)}
        }
    }
    internal fun rollbackReviewed(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal,expected:String,freeze:String):String{
        val permission=JSONObject().put("rollbackGrant",true).put("legacyWriterFrozen",true)
            .put("freezeReceipt",freeze).put("activationRevision",expected)
        return session(c,file,g,key,s,permission){runtime,status->
            require(status.getString("revision")==expected)
            // Hold the installed writer reservations through the signed head switch,
            // not just a preflight that releases them before native publication.
            NexusK07WriterBoundary.whileProtected(c,freeze,s::throwIfCanceled){
                NexusPhoneBudget.ready(c,s)
                FusionArchiveMigration.rollback(runtime,expected,g.source).getString("revision")
                    .also{require(digest.matches(it)&&it!=expected)}
            }
        }
    }
    private fun recovering(g:Grant,statement:JSONObject)=JSONObject()
        .put("reviewAuthority",requireNotNull(g.reviewAuthority)).put("recoveryReview",statement)
    internal fun checkRecovery(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal,head:String,statement:JSONObject)=
        session(c,file,g,key,s,recovering(g,statement)){runtime,status->
            require(status.getString("revision")==head)
            FusionArchiveMigration.verifyRecoveryReview(runtime,head,g.source).also{
                NexusK07Recovery.verifyProof(g,status,it)
            }
        }
    internal fun transition(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal,expected:String,freeze:String,
                            receipt:String,approved:NexusK07Recovery.Approval?):String{
        val permission=if(approved==null)JSONObject() else recovering(g,approved.statement)
        val operation=approved?.proof?.getString("operation")?:"pause-native"
        val review=approved?.proof?.getString("reconciliationReceipt")
        permission.put("recoveryGrant",true).put("legacyWriterFrozen",true).put("freezeReceipt",freeze)
            .put("recoveryRevision",expected).put("recoveryReceipt",receipt)
        if(approved!=null)permission.put("resumeGrant",true).put("reconciliationReceipt",review)
        return session(c,file,g,key,s,permission){runtime,status->
            require(status.getString("revision")==expected)
            if(approved==null)require(status.getJSONObject("nativeMigration").getString("mode")=="local-k07")
            else{
                val proof=FusionArchiveMigration.verifyRecoveryReview(runtime,expected,g.source)
                NexusK07Recovery.verifyProof(g,status,proof)
                require(NexusCorpusProtocol.same(proof,approved.proof)){"The recovery review changed. Confirm it again."}
            }
            NexusK07WriterBoundary.whileProtected(c,freeze,s::throwIfCanceled){
                NexusPhoneBudget.ready(c,s)
                FusionArchiveMigration.recover(runtime,operation,expected,g.source,receipt,review)
                    .getString("revision").also{require(digest.matches(it)&&it!=expected)}
            }
        }
    }
    fun begin(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal)=NexusK07Transfer.beforeTransfer(c){
        session(c,file,g,key,s){runtime,status->
            require(status.isNull("pending")&&status.isNull("nativeMigration")&&status.getString("revision")==g.baseline){
                "A different or completed migration exists, or the approved baseline changed"
            }
            FusionArchiveMigration.begin(runtime,g.baseline,g.source,g.header)
        }
    }
    private fun cursorKey(file:File,g:Grant)="archive:"+file.name+":"+g.baseline+":"+g.source.getString("headerDigest")
    internal fun archiveIndexBytes(grantedMemory:Long,heapRoom:Long):Long{
        // Independent of the chosen ZIP length. Leave room for the grant,
        // native page, UI, currently decoded stream and recovery metadata.
        val bytes=minOf(grantedMemory/4,heapRoom/4)
        require(bytes>=128L*1024){"Insufficient working memory for the original ZIP directory"}
        return bytes
    }
    private const val ORIGINAL_ARCHIVE_SHA="f895e4ee3083f91203205f1d4269cdfb7da81b4648408078f643bf5f67dd9bf3"
    fun bundledOriginal(g:Grant)=g.source.optString("archiveSha256")==ORIGINAL_ARCHIVE_SHA
    internal fun <T> withArchive(c:Context,g:Grant,archive:Uri?,s:CancellationSignal,block:(File)->T):T{
        if(archive!=null)return pinned(c,archive,s,g.maximumArchiveBytes,block)
        require(bundledOriginal(g)){"Select the exact original ZIP for this migration grant"}
        val temp=File.createTempFile("k07-owner-original-",".zip",c.cacheDir)
        try{
            val hash=java.security.MessageDigest.getInstance("SHA-256")
            c.assets.open("k07/Jsons.zip").use{input->temp.outputStream().use{out->
                val bytes=ByteArray(32768);var count=0L
                while(true){s.throwIfCanceled();val n=input.read(bytes);if(n<0)break
                    count+=n;require(count<=g.maximumArchiveBytes);hash.update(bytes,0,n);out.write(bytes,0,n)}
            }}
            require(NexusCorpusProtocol.hex(hash.digest())==ORIGINAL_ARCHIVE_SHA){"Bundled owner archive changed"}
            return block(temp)
        }finally{temp.delete()}
    }
    private fun <T> verifiedArchive(c:Context,g:Grant,archive:Uri?,s:CancellationSignal,
                                    block:(FusionArchiveMigration.VerifiedArchive,List<String>)->T):T{
        NexusPhoneBudget.ready(c,s)
        val members=g.header.getJSONObject("legacyMembers")
        val order=NexusMigrationFrontier.order(members)
        val vm=Runtime.getRuntime()
        val maximum=archiveIndexBytes(g.trust.resources.getLong("memory_bytes"),
            vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))
        return withArchive(c,g,archive,s){path->
            FusionArchiveMigration.openVerifiedArchive(path,g.source,members,g.maximumArchiveBytes,maximum,s).use{verified->
                block(verified,order)
            }
        }
    }
    fun retainArchive(c:Context,file:File,g:Grant,key:Uri,archive:Uri?,s:CancellationSignal)=
        verifiedArchive(c,g,archive,s){verified,order->retainSlice(c,file,g,key,verified,order,null,s)}

    private fun retainSlice(c:Context,file:File,g:Grant,key:Uri,archive:FusionArchiveMigration.VerifiedArchive,
                            order:List<String>,expectedHead:String?,s:CancellationSignal)=session(c,file,g,key,s){runtime,status->
        require(expectedHead==null||status.getString("revision")==expectedHead){"The signed native stage changed between archive pages"}
        val pending=status.getJSONObject("pending")
        require(pending.getString("phase")=="receiving"&&pending.getLong("nextOrdinal")==0L)
        val prefs=c.getSharedPreferences("native_k07_migration_frontiers",Context.MODE_PRIVATE)
        val k=cursorKey(file,g)
        val members=g.header.getJSONObject("legacyMembers")
        require(order.isNotEmpty())
        val sourceDigest=NexusCorpusProtocol.digest(g.source)
        val head=status.getString("revision")
        val count=pending.getLong("legacySourceCount")
        require(count in 0L..members.length().toLong())
        val old=prefs.getString(k,null)?.let{runCatching{JSONObject(it)}.getOrNull()}
        val frontier=NexusMigrationFrontier.usable(old,g.namespace,g.baseline,sourceDigest,order,count,head){revision->
            // Corrections and signed partial progress can advance the head.
            // Use an actual signed ancestry witness, not a local count guess.
            s.throwIfCanceled()
            try{NexusMigrationFrontier.ancestor(JSONObject(runtime.request(
                "{\"method\":\"history\",\"limit\":256}")),head,revision)}
            catch(e:IOException){s.throwIfCanceled();false}
        }
        if(frontier?.optBoolean("complete")==true)
            return@session JSONObject().put("status","Original ZIP frontier already retained; inspect native member and correction counts")
                .put("revision",head).put("complete",true).put("authorityActivated",false)
        val after=frontier?.getString("after")
        // If a crash loses the receipt, the native retain-member operation
        // independently rechecks original bytes and is idempotent.
        val receipt=archive.retainMembers(runtime,head,after,16)
        val bound=NexusMigrationFrontier.bind(receipt,g.namespace,g.baseline,sourceDigest,order,after,16)
        check(prefs.edit().putString(k,bound.toString()).commit()){"Native commit retained; reopen and resume the exact member inventory"}
        receipt
    }
    /** Explicit foreground continuation. Reopen each actual committed
     * signed head and use the exact retained original-member frontier.
     * An interrupted request never advances a host-only counter. */
    @Synchronized fun retainArchiveAll(c:Context,file:File,g:Grant,key:Uri,archive:Uri?,s:CancellationSignal,
                                       progress:(JSONObject)->Unit):JSONObject{
        var live=status(c,file,g,key,s)
        progress(live)
        return verifiedArchive(c,g,archive,s){verified,order->
            var last=-1
            while(true){
                NexusPhoneBudget.ready(c,s)
                val pending=live.getJSONObject("pending")
                require(pending.getString("phase")=="receiving"&&pending.getLong("nextOrdinal")==0L)
                val receipt=retainSlice(c,file,g,key,verified,order,live.getString("revision"),s)
                val next=status(c,file,g,key,s)
                NexusMigrationFrontier.retentionStep(live,next,g.source,receipt.getString("revision"))
                progress(next)
                live=next
                if(receipt.getBoolean("complete"))break
                val index=order.binarySearch(receipt.getString("after"))
                require(index>last){"Native archive member frontier did not advance; inspect signed status"}
                last=index
            }
            live
        }
    }

    /** Corrections remain separately selected original files. Native K07
     * independently validates each exact member under the immutable grant. */
    @Synchronized fun retainSelectedCorrections(c:Context,file:File,g:Grant,key:Uri,selected:Map<String,Uri>,
                                                s:CancellationSignal,progress:(JSONObject)->Unit):JSONObject{
        val members=g.header.getJSONObject("legacyMembers")
        require(selected.isNotEmpty()&&selected.keys.all{members.optJSONObject(it)?.optString("container")=="correction-file"})
        var live=status(c,file,g,key,s);progress(live)
        for(member in selected.keys.sorted()){
            s.throwIfCanceled()
            val receipt=retainCorrection(c,file,g,key,member,selected.getValue(member),s)
            val next=status(c,file,g,key,s)
            NexusMigrationFrontier.retentionStep(live,next,g.source,receipt.getString("revision"))
            live=next;progress(live)
        }
        return live
    }
    fun retainCorrection(c:Context,file:File,g:Grant,key:Uri,member:String,correction:Uri,s:CancellationSignal)=
        session(c,file,g,key,s){runtime,status->
            val manifest=g.header.getJSONObject("legacyMembers")
            val entry=manifest.getJSONObject(member)
            require(entry.getString("container")=="correction-file")
            val pending=status.getJSONObject("pending")
            require(pending.getString("phase")=="receiving"&&pending.getLong("nextOrdinal")==0L)
            pinned(c,correction,s,entry.getLong("bytes")){path->
                FusionArchiveMigration.retainCorrection(runtime,path,g.source,manifest,member,status.getString("revision"),s)
            }
        }
    fun page(c:Context,file:File,g:Grant,key:Uri,uri:Uri,s:CancellationSignal)=session(c,file,g,key,s){runtime,status->
        val pending=status.getJSONObject("pending")
        require(pending.getString("phase")=="receiving")
        require(pending.getLong("legacySourceCount")==g.header.getJSONObject("legacyMembers").length().toLong()){
            "Retain every exact original and correction member before projection"
        }
        val ordinal=pending.getLong("nextOrdinal")
        FusionArchiveMigration.projectionPage(runtime,status.getString("revision"),g.source,ordinal,readText(c,uri,s))
    }
    /** Reject only an unactivated native staging branch. The native signed
     * history and original Fusion source are preserved; never activate here. */
    fun abort(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal)=NexusK07Transfer.beforeTransfer(c){
        session(c,file,g,key,s){runtime,status->
            require(status.isNull("nativeMigration")&&NexusMigrationFrontier.sourceMatches(status,g.source)){
                "Only the matching unactivated staging operation may be rejected here"
            }
            val receipt=FusionArchiveMigration.abort(runtime,status.getString("revision"),g.source)
            check(c.getSharedPreferences("native_k07_migration_frontiers",Context.MODE_PRIVATE).edit()
                .remove(cursorKey(file,g)).commit()){"Native rejection retained; reopen to inspect signed status"}
            receipt
        }
    }
    fun verify(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal)=session(c,file,g,key,s){runtime,status->
        require(NexusMigrationFrontier.canVerify(status,g.source,g.header.getJSONObject("legacyMembers").length().toLong())){
            "Retain the complete declared original population and projection before native verification"
        }
        FusionArchiveMigration.verify(runtime,status.getString("revision"),g.source,64)
    }
    @Synchronized fun verifyAll(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal,progress:(JSONObject)->Unit):JSONObject{
        var live=status(c,file,g,key,s);progress(live)
        val count=g.header.getJSONObject("legacyMembers").length().toLong()
        while(live.optJSONObject("pending")?.optString("phase")!="ready"){
            s.throwIfCanceled()
            require(NexusMigrationFrontier.canVerify(live,g.source,count)){"Native stage is not ready for verification"}
            val receipt=verify(c,file,g,key,s)
            val next=status(c,file,g,key,s)
            NexusMigrationFrontier.verificationStep(live,next,g.source,count,receipt.getString("revision"))
            live=next;progress(live)
        }
        // Ready means staging verified by the native runtime, never activated.
        require(live.isNull("nativeMigration")&&NexusMigrationFrontier.sourceMatches(live,g.source))
        return live
    }
}
