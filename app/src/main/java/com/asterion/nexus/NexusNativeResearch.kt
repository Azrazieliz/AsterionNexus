package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.asterion.runtime.NexusResearch
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/** Native E09 owner opening. The application supplies its actual Library,
 * exact selected original-use grants, and separately selected signing keys.
 * It does not interpret research findings or allocate canonical identities. */
internal object NexusNativeResearch {
    private val P=NexusCorpusProtocol
    private val digest=Regex("[0-9a-f]{64}")
    private val bounds=mapOf("maximumActions" to 16384L,"maximumSources" to 4096L,
        "maximumHits" to 4096L,"maximumWindows" to 4096L,"maximumCandidates" to 4096L,
        "maximumOriginalBytes" to (1L shl 34))
    private const val MIB=1024L*1024
    data class Grant(val trust:NexusNativeTaskOptions.Admission,val namespace:String,val revision:String,
        val research:JSONObject,val sources:List<NexusResearchSourceAuthority.Grant>,
        val hostPublicKey:String,val pageSize:Int,val receiptBytes:Long,val metadataBytes:Long,
        val identity:String)
    private fun exactFields(j:JSONObject,required:Set<String>,optional:Set<String> = emptySet()){
        val keys=j.keys().asSequence().toSet()
        require(keys.containsAll(required)&&keys.all{it in required||it in optional}){"Unexpected or incomplete native research grant"}
    }
    private fun positive(j:JSONObject,key:String,maximum:Long=Long.MAX_VALUE):Long=
        NexusNativeTaskOptions.positiveInteger(j,key).also{require(it<=maximum){"Resource ceiling exceeded: "+key}}
    private fun label(j:JSONObject,key:String,limit:Int=4096):String=
        P.text(j,key,limit).also{require(it.none{ch->ch.isISOControl()})}
    fun parse(text:String):Grant{
        val j=JSONObject(text)
        exactFields(j,setOf("trust","namespace","revision","research","sources","hostPublicKey",
            "pageSize","maximumReceiptBytes","maximumMetadataBytes"))
        val trust=NexusNativeTaskOptions.parse(j.getJSONObject("trust").toString())
        val namespace=label(j,"namespace",256)
        val revision=label(j,"revision",64);require(digest.matches(revision))
        val r=j.getJSONObject("research")
        exactFields(r,bounds.keys+setOf("executionAuthorized","researchGrant","hostIssuer","networkScope",
            "linguisticProvider","taxonomy","maximumStateBytes","maximumJournalBytes"),setOf("nexusOriginalCapture","ownerSubmissionGrant",
            "canonicalAdmissionGrant","portraitProvider","portraitTaxonomy","portraitCharacters","portraitCalibrationCapture","webOriginalCapture"))
        require(r.get("executionAuthorized")==true&&r.get("researchGrant")==true)
        val issuer=label(r,"hostIssuer",256);label(r,"networkScope")
        for((name,maximum) in bounds)positive(r,name,maximum)
        require(positive(r,"maximumJournalBytes",trust.maximumStoreBytes)>=positive(r,"maximumStateBytes",64*MIB))
        for(flag in listOf("ownerSubmissionGrant","canonicalAdmissionGrant"))
            if(r.has(flag))require(r.get(flag) is Boolean)
        require(!r.optBoolean("canonicalAdmissionGrant")||r.optBoolean("ownerSubmissionGrant"))
        for(name in listOf("linguisticProvider","taxonomy"))r.getJSONObject(name)
        if(r.has("portraitProvider")&&!r.isNull("portraitProvider")){
            r.getJSONObject("portraitProvider");r.getJSONObject("portraitTaxonomy");r.getJSONArray("portraitCharacters")
        }
        // Files accepts local, HTTPS or mixed grants. Never silently
        // drop an explicitly requested transport if its opening fails.
        val local=r.has("nexusOriginalCapture")
        require(local||r.has("webOriginalCapture")){"Explicit research transport required"}
        if(local){
            val capture=r.getJSONObject("nexusOriginalCapture")
            exactFields(capture,setOf("maximumCacheBytes","maximumReadWork","chunkBytes","maximumTextWindowScalars"))
            positive(capture,"maximumCacheBytes",1L shl 36)
            positive(capture,"maximumReadWork")
            require(positive(capture,"chunkBytes",1L shl 20)>=4096)
            positive(capture,"maximumTextWindowScalars",65536)
        }
        if(r.has("webOriginalCapture"))NexusResearchWebAuthority.validate(r.getJSONObject("webOriginalCapture"),r.getLong("maximumOriginalBytes"))
        r.optJSONObject("portraitCalibrationCapture")?.let{q->
            exactFields(q,setOf("enabled","consumerNamespace","maximumFileBytes","maximumRecords","maximumReadWork"))
            require(q.get("enabled")==true);label(q,"consumerNamespace",256)
            positive(q,"maximumFileBytes",64*MIB);positive(q,"maximumRecords",4096);positive(q,"maximumReadWork")
        }
        val pub=label(j,"hostPublicKey",64).lowercase();require(digest.matches(pub))
        val keys=trust.trust.getJSONObject("trustedKeys").getJSONArray(issuer)
        val revoked=trust.trust.optJSONArray("revokedKeys")?:JSONArray()
        require((0 until keys.length()).any{keys.getString(it).equals(pub,true)}&&
            (0 until revoked.length()).none{revoked.getString(it).equals(pub,true)}){"Host signer not approved by selected trust roots"}
        val sources=j.getJSONArray("sources")
        require(sources.length()<=64&&(sources.length()>0)==local){
            "Supply exact Library sources for local capture and an empty source list for HTTPS-only research"
        }
        val grants=(0 until sources.length()).map{NexusResearchSourceAuthority.parse(sources.getJSONObject(it))}
        require(grants.map{it.id}.distinct().size==grants.size)
        val page=positive(j,"pageSize",256);require(page<=r.getLong("maximumHits"))
        val receipts=positive(j,"maximumReceiptBytes",16*MIB);require(receipts>=4096)
        val metadata=positive(j,"maximumMetadataBytes",2L*1024*MIB);require(metadata>=16*MIB)
        return Grant(trust,namespace,revision,P.copy(r),grants,pub,page.toInt(),receipts,metadata,P.digest(j))
    }
    fun readSelected(c:Context,uri:Uri,maximum:Int=2*1024*1024):String{
        require(uri.scheme=="content")
        return (c.contentResolver.openInputStream(uri)?:throw IOException("Selected grant unavailable")).use{input->
            val result=java.io.ByteArrayOutputStream()
            val block=ByteArray(8192)
            while(true){
                val n=input.read(block)
                if(n<0)break
                if(n==0)continue
                require(n<=maximum-result.size()){"Selected authorization is too large"}
                result.write(block,0,n)
            }
            result.toByteArray().toString(Charsets.UTF_8)
        }
    }
    private fun root(c:Context,g:Grant)=File(c.noBackupFilesDir,"asterion-native-research/"+g.identity).canonicalFile.also{
        check(it.isDirectory||it.mkdirs()||it.isDirectory)
    }
    private fun metadata(c:Context,g:Grant):NexusCorpusStore{
        val dir=root(c,g)
        val file=File(dir,"metadata.sqlite")
        val existing=listOf(file,File(dir,"metadata.sqlite-wal"),File(dir,"metadata.sqlite-shm"),File(dir,"metadata.sqlite-journal")).sumOf{it.length()}
        require(g.metadataBytes>=existing&&g.metadataBytes-existing<=dir.usableSpace/2){"Insufficient private space for selected metadata ceiling"}
        return NexusCorpusStore(c,file,g.metadataBytes)
    }
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-native-research-frontiers-v1",Context.MODE_PRIVATE)
    private fun frontierKey(g:Grant,source:NexusResearchSourceAuthority.Grant)=g.identity+":"+source.id
    private fun exactPin(g:NexusResearchSourceAuthority.Grant,snapshot:JSONObject):JSONObject{
        require(P.uuid.matches(snapshot.getString("id"))&&P.sha.matches(snapshot.getString("revision"))&&
            snapshot.getString("queryDigest")==P.digest(g.query)&&
            P.same(snapshot.getJSONObject("researchAuthorization"),g.pin())&&
            P.canonical(snapshot.getJSONArray("purposes"))==P.canonical(g.purposes)){
            "Research snapshot differs from the exact selected authority"
        }
        return JSONObject().put("id",snapshot.getString("id")).put("revision",snapshot.getString("revision"))
            .put("taxonomyRevision",snapshot.getString("taxonomyRevision")).put("queryDigest",snapshot.getString("queryDigest"))
            .put("authorizationId",g.id).put("constructionAuthorized",g.constructionReceipt!=null)
    }
    /** Reopening an existing research grant cannot silently enumerate a new
     * source population, even if a previous snapshot has expired or been lost. */
    private fun snapshots(c:Context,g:Grant,client:NexusCorpusClient,store:NexusCorpusStore,
                          signal:CancellationSignal,allowNew:Boolean):JSONArray{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val prepared=JSONArray()
        client.capabilities()
        for(source in g.sources){
            signal.throwIfCanceled()
            NexusResearchSourceAuthority.requireLive(c,owner,source.id,source.query,source.purposes)
            val key=frontierKey(g,source)
            val prior=prefs(c).getString(key,null)?.let{JSONObject(it)}
            val snapshot=if(prior!=null)client.renew(store.snapshot(prior.getString("id")))
                else {
                    require(allowNew){"Prepare the exact source snapshots before opening E09"}
                    client.beginEmbeddedResearch(source.query,source.purposes,source.id)
                }
            val pin=exactPin(source,snapshot)
            require(prior==null||P.same(prior,pin)){"Historical research frontier changed; new population not admitted"}
            client.checkResearchSnapshot(snapshot)
            store.retain(snapshot)
            check(prefs(c).edit().putString(key,pin.toString()).commit()){"Could not retain exact research frontier"}
            prepared.put(pin)
        }
        return prepared
    }
    fun prepare(c:Context,g:Grant,signal:CancellationSignal):JSONArray{
        NexusNativeHost.initialize(c)
        // Keep the same exclusive metadata lock during grant changes and
        // staging cleanup, even when no Library source has been authorized.
        if(g.sources.isEmpty())return metadata(c,g).use{
            signal.throwIfCanceled()
            NexusResearchWebAuthority.authorize(c,g)
            JSONArray()
        }
        return NexusCorpusClient.embedded(c).use{client->metadata(c,g).use{store->
            signal.throwIfCanceled();NexusResearchWebAuthority.authorize(c,g)
            for(source in g.sources){signal.throwIfCanceled();NexusResearchSourceAuthority.authorize(c,source)}
            snapshots(c,g,client,store,signal,true)
        }}
    }
    fun revoke(c:Context,g:Grant,signal:CancellationSignal){
        // The metadata ownership lock also excludes a foreground native
        // opening. No still-live web transport may outlast this revocation.
        metadata(c,g).use{
            signal.throwIfCanceled();NexusResearchWebAuthority.revoke(c,g)
            for(source in g.sources){NexusResearchSourceAuthority.revoke(c,source.id)}
        }
    }
    fun importWorking(c:Context,uri:Uri,g:Grant,signal:CancellationSignal)=
        NexusNativeMigration.importWorkingPackage(c,uri,"E09",g.namespace,g.revision,g.trust,signal)
    private fun bytes(hex:String):ByteArray=ByteArray(hex.length/2){i->hex.substring(i*2,i*2+2).toInt(16).toByte()}
    internal fun hostSigner(c:Context,uri:Uri,publicKey:String,signal:CancellationSignal):PrivateKey=
        NexusNativeMigration.pinned(c,uri,signal,32){file->
            require(file.length()==32L){"Select the exact owner 32-byte research host signing seed"}
            val seed=file.readBytes()
            val encoded=bytes("302e020100300506032b657004220420")+seed
            try{
                val factory=KeyFactory.getInstance("Ed25519")
                val key=factory.generatePrivate(PKCS8EncodedKeySpec(encoded))
                val pub=factory.generatePublic(X509EncodedKeySpec(bytes("302a300506032b6570032100")+bytes(publicKey)))
                val challenge=P.utf8("asterion-nexus-research-host-opening/1")
                val signature=Signature.getInstance("Ed25519").run{initSign(key);update(challenge);sign()}
                require(Signature.getInstance("Ed25519").run{initVerify(pub);update(challenge);verify(signature)}){
                    "Selected research host signing key does not match approved public key"
                }
                key
            }finally{seed.fill(0);encoded.fill(0)}
        }
    internal fun packageSigner(c:Context,uri:Uri,signal:CancellationSignal):ParcelFileDescriptor{
        require(uri.scheme=="content")
        val fd=c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Selected package signing key unavailable")
        try{
            val stat=Os.fstat(fd.fileDescriptor)
            require(OsConstants.S_ISREG(stat.st_mode)&&stat.st_size==32L){"Select the exact owner 32-byte package signing seed"}
            return fd
        }catch(e:Throwable){fd.close();throw e}
    }
    class Session(val runtime:NativePackage,private val resources:List<Closeable>):Closeable{
        override fun close(){
            var error:Throwable?=null
            for(resource in listOf<Closeable>(runtime)+resources)try{resource.close()}catch(e:Throwable){
                if(error==null)error=e else error.addSuppressed(e)
            }
            error?.let{throw it}
        }
    }
    /** A background write requires an existing owner-configured private
     * K07 working file and stable private signing reference. Never resolve
     * arbitrary external paths or copy signing seeds into a job record. */
    fun requireCanonicalAdmissionOpening(c:Context,g:Grant):JSONObject?{
        require(g.research.optBoolean("ownerSubmissionGrant")&&g.research.optBoolean("canonicalAdmissionGrant")){
            "Separate exact K07 canonical admission grant required"
        }
        val taxonomy=g.research.getJSONObject("taxonomy")
        val baseline=taxonomy.getString("revision")
        val root=File(c.filesDir,"asterion-documents").canonicalFile
        val target=File(taxonomy.getString("path"))
        require(digest.matches(baseline)&&target.isAbsolute&&target.canonicalFile==target&&target.parentFile==root&&target.isFile){
            "Exact private K07 working revision required"
        }
        val key=File(taxonomy.getString("signingKeyFile"))
        val privateRoots=listOf(c.filesDir.canonicalFile,c.noBackupFilesDir.canonicalFile)
        require(key.isAbsolute&&key.canonicalFile==key&&privateRoots.any{key.path.startsWith(it.path+File.separator)}&&
            key.isFile&&key.length()==32L){"Existing stable private K07 owner signing reference required"}
        // Only native K07 opening verifies the signing key and actual
        // current revision; the host does not assert successful admission.
        return NexusK07Transfer.researchScope(c,g,target)
    }
    fun open(c:Context,file:File,g:Grant,packageKey:Uri,hostKey:Uri,dependencies:List<Uri>,
             calibrationRights:JSONArray?,signal:CancellationSignal,
             collection:NexusNativeCharacterCollection.Opening?=null):Session{
        val target=file.canonicalFile
        require(target.name==NexusNativeMigration.exactWorkingName("E09",g.revision)&&target.isFile&&target.parentFile==File(c.filesDir,"asterion-documents").canonicalFile)
        NexusNativeWorkingSource.source(c,target,g.namespace,g.revision)
        require(dependencies.size<=256&&dependencies.distinct().size==dependencies.size)
        NexusNativeHost.initialize(c)
        val host=hostSigner(c,hostKey,g.hostPublicKey,signal)
        val resources=ArrayList<Closeable>()
        var runtime:NativePackage?=null
        try{
            val signer=if(collection==null)packageSigner(c,packageKey,signal).also{resources.add(it)} else null
            val deps=if(collection==null)NexusNativeTaskOptions.DependencyPins.open(c,dependencies,signal).also{resources.add(it)} else null
            val client=if(g.sources.isEmpty())null else NexusCorpusClient.embedded(c).also{resources.add(it)}
            val store=metadata(c,g);resources.add(store)
            NexusResearchWebAuthority.requireLive(c,g)
            val dir=root(c,g)
            val journal=File(dir,"journal").canonicalFile
            check(journal.parentFile==dir&&(journal.isDirectory||journal.mkdirs()||journal.isDirectory))
            val config=P.copy(g.research).put("journal",journal.path)
            config.optJSONObject("webOriginalCapture")?.let{web->
                // Native WebResearch verifies each actual HTTPS byte stream;
                // the host supplies only its private temporary staging path.
                web.put("cacheDirectory",NexusResearchWebAuthority.privateCache(dir).path)
            }
            if(client!=null){
                val selected=snapshots(c,g,client,store,signal,false)
                val owner=NexusPartnerBridge.embeddedOwner(c)
                config.getJSONObject("nexusOriginalCapture").put("providerPackage",owner.pkg)
                    .put("providerSigner",owner.signer).put("snapshots",selected)
            }
            val task=NexusNativeTaskOptions.durable(c,g.revision,g.trust)
                .put("taskGrant",false).put("executionAuthorized",false).put("research",config)
            if(config.optBoolean("canonicalAdmissionGrant"))
                requireCanonicalAdmissionOpening(c,g)?.let{task.put("canonicalWriteScope",it)}
            val options=P.copy(g.trust.trust).put("compute",true).put("edit",true).put("revision",g.revision)
                .put("taskRuntime",task)
            if(collection!=null){
                // This policy is supplied by the separately retained owner
                // opening, not an incoming native package or research result.
                collection.apply(task,options)
            }else{
                options.put("signingKeyFile","/proc/self/fd/"+checkNotNull(signer).fd)
                if(dependencies.isNotEmpty())options.put("dependencies",checkNotNull(deps).bindings)
            }
            NexusNativeHost.configureTrustedCompute(c,options,g.trust)
            signal.throwIfCanceled()
            val actual=if(client==null)
                NexusResearch.openWeb(target,options,g.hostPublicKey,host,g.pageSize,g.receiptBytes)
            else NexusResearch.open(target,options,client,store,g.hostPublicKey,host,g.pageSize,g.receiptBytes)
            runtime=actual
            signal.setOnCancelListener(actual::cancel)
            try{
                val cap=JSONObject(actual.request("{\"method\":\"capabilities\"}"))
                require(cap.getString("profile")=="E09"&&cap.getString("namespace")==g.namespace&&
                    cap.getString("revision")==g.revision&&cap.getBoolean("edit")&&cap.getBoolean("compute")&&
                    cap.getString("authority")=="Authorized"){"Actual authorized signed E09 revision required"}
                if(calibrationRights!=null){
                    require(config.optJSONObject("portraitCalibrationCapture")?.optBoolean("enabled")==true)
                    actual.bindResearchCalibration(CalibrationSinks(c.applicationContext,dir,journal,calibrationRights))
                }
                signal.throwIfCanceled()
                return Session(actual,resources.asReversed().toList())
            }finally{signal.setOnCancelListener(null)}
        }catch(e:Throwable){
            try{runtime?.close()}catch(close:Throwable){e.addSuppressed(close)}
            for(resource in resources.asReversed())try{resource.close()}catch(close:Throwable){e.addSuppressed(close)}
            throw e
        }
    }
    /** Exact already-signed calibration rights only. The runtime verifies
     * the proof; the host never manufactures a positive review or label.
     * Prediction receipts and score-free material have separate sinks. */
    private class CalibrationSinks(private val context:Context,private val root:File,private val journal:File,rights:JSONArray):NexusResearch.CalibrationGrant{
        private val envelopes=JSONArray(rights.toString()).also{require(it.length() in 1..4096)}
        override fun authorize(requirements:JSONObject):JSONObject?{
            require(requirements.getBoolean("requiresSeparateSourceRights")&&!requirements.getBoolean("predictionScoresSupplied")&&
                !requirements.getBoolean("labelSupplied")&&!requirements.getBoolean("canonicalWrite"))
            val required=requirements.getJSONObject("required")
            val now=System.currentTimeMillis()/1000
            return (0 until envelopes.length()).map{envelopes.getJSONObject(it)}.firstOrNull{entry->
                val body=entry.getJSONObject("body")
                entry.has("proof")&&body.optLong("notBefore",Long.MAX_VALUE)<=now&&body.optLong("expires",0)>now&&
                    body.optString("rightsReceipt").isNotBlank()&&required.keys().asSequence().all{
                        body.has(it)&&P.canonical(body.get(it))==P.canonical(required.get(it))
                    }
            }?.let{P.copy(it)}
        }
        private fun retain(folder:String,value:JSONObject){
            val dir=File(root,folder).canonicalFile
            check(dir.parentFile==root&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
            val target=File(dir,P.digest(value)+".json")
            val bytes=P.utf8(P.canonical(value))
            require(bytes.size<=16*MIB&&dir.usableSpace>=bytes.size*2L)
            if(target.exists()){
                require(target.readText()==P.canonical(value));return
            }
            val temporary=File.createTempFile("receipt-",".part",dir)
            try{
                FileOutputStream(temporary).use{it.write(bytes);it.fd.sync()}
                java.nio.file.Files.move(temporary.toPath(),target.toPath())
            }finally{temporary.delete()}
        }
        override fun retainPrediction(prediction:JSONObject){
            require(!prediction.has("blindReviewMaterial")&&!prediction.getBoolean("labelSupplied")&&
                !prediction.getBoolean("calibrationAccepted")&&!prediction.getBoolean("canonicalWrite"))
            val path=File(prediction.getString("path")).canonicalFile
            require(path.isFile&&path.path.startsWith(journal.path+File.separator)){"Prediction package escaped its native journal"}
            retain("predictions",prediction)
        }
        override fun retainBlindReview(blindReview:JSONObject){
            require(blindReview.keys().asSequence().toSet()==setOf("sourcePair","reviewMasks","predictionScoresSupplied")&&
                !blindReview.getBoolean("predictionScoresSupplied"))
            retain("independent-review-material",blindReview)
            // Notification failure never discards native evidence or aborts the signed journal.
            runCatching{NexusReferenceInbox.changed(context)}.onFailure{
                android.util.Log.w("NexusReferenceInbox","Reference retained; notification deferred",it)
            }
        }
    }
}
