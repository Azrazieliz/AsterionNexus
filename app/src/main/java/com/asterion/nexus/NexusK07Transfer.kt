package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile

/** The sole authority transition is the native signed head switch. This
 * recovery journal reserves the legacy writer before any SQLite DDL; it
 * cannot activate a package, choose a canonical ID or issue a review.
 * Every interruption leaves zero or one writer, never two. */
internal object NexusK07Transfer {
    private const val SCHEMA="nexus-k07-writer-reservation/1"
    private const val LIMIT=8L*1024*1024
    private val p=NexusCorpusProtocol
    private val native=NexusNativeMigration
    private val guard=NexusK07WriterBoundary
    private val review=NexusK07Review
    private fun journal(c:Context)=AtomicFile(File(c.noBackupFilesDir,"nexus-k07-writers.json"))

    @Synchronized private fun <T> exclusive(c:Context,block:()->T):T{
        val lock=File(c.noBackupFilesDir.canonicalFile,"nexus-k07-writers.lock")
        require(lock.canonicalFile==lock)
        return RandomAccessFile(lock,"rw").use{handle->
            checkNotNull(handle.channel.tryLock()){"Another K07 transfer operation is in progress"}.use{block()}
        }
    }
    private fun read(c:Context):JSONObject?{
        val store=journal(c)
        try{
            store.openRead().use{
                require(it.channel.size() in 1..LIMIT)
                val envelope=JSONObject(it.readBytes().toString(Charsets.UTF_8))
                val state=envelope.getJSONObject("reservation")
                require(envelope.getString("digest")==p.digest(state)&&state.getString("schema")==SCHEMA)
                return state.takeUnless{row->row.getString("phase")=="released"}
            }
        }catch(e:FileNotFoundException){
            if(store.baseFile.exists()||File(store.baseFile.path+".bak").exists())throw e
            return null
        }
    }
    private fun write(c:Context,state:JSONObject){
        val store=journal(c)
        val data=p.utf8(JSONObject().put("reservation",state).put("digest",p.digest(state)).toString())
        require(data.size.toLong() in 1..LIMIT)
        val output=store.startWrite()
        try{output.write(data);output.fd.sync();store.finishWrite(output)}
        catch(e:Throwable){store.failWrite(output);throw e}
        val actual=read(c)
        check(if(state.getString("phase")=="released")actual==null else actual!=null&&p.same(actual,state)){
            "Could not verify the K07 reservation; reopen signed status before continuing"
        }
    }
    private fun owner(c:Context,file:File,g:NexusNativeMigration.Grant)=JSONObject()
        .put("workingPin",requireNotNull(NexusNativeWorkingSource.pin(c,file,g.namespace,g.baseline)))
        .put("namespace",g.namespace).put("baseline",g.baseline).put("source",p.digest(g.source))
        .put("scope",p.digest(guard.scope())).put("reviewer",requireNotNull(g.reviewAuthority))
    private fun reservation(c:Context,file:File,g:NexusNativeMigration.Grant):JSONObject{
        val saved=requireNotNull(read(c)){"No unfinished or active writer reservation"}
        require(p.same(saved.getJSONObject("owner"),owner(c,file,g))){
            "Use the same original-bound package, reviewer and source grant"
        }
        return saved
    }
    private fun prepare(c:Context,file:File,g:NexusNativeMigration.Grant,proof:JSONObject):JSONObject{
        val wanted=JSONObject().put("schema",SCHEMA).put("phase","preparing").put("owner",owner(c,file,g))
            .put("ready",proof.getString("revision")).put("freeze",proof.getString("requiredFreezeReceipt"))
            .put("review",proof.getString("reviewDigest"))
        val old=read(c)
        require(old==null||p.same(old,wanted)){"Recover the existing K07 reservation before another transfer"}
        if(old==null)write(c,wanted)
        return wanted
    }
    internal fun <T> beforeTransfer(c:Context,action:()->T)=exclusive(c){
        require(read(c)==null){"Recover the existing K07 writer reservation first"}
        action()
    }
    internal fun canRelease(saved:JSONObject,live:JSONObject,source:JSONObject):Boolean=
        saved.optString("phase")=="preparing"&&p.sha.matches(saved.optString("ready"))&&
            live.optString("revision")==saved.getString("ready")&&live.isNull("nativeMigration")&&
            live.optJSONObject("pending")?.optString("phase")=="ready"&&NexusMigrationFrontier.sourceMatches(live,source)
    fun release(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,s:CancellationSignal,expected:String)=exclusive(c){
        val saved=reservation(c,file,g)
        val live=native.status(c,file,g,key,s)
        require(expected==live.getString("revision")&&canRelease(saved,live,g.source)){
            "A published, altered or unproven head cannot release legacy writers"
        }
        // Interrupted release can retry: each DB either has all *these*
        // statements or none. Never remove unrelated or partial protection.
        guard.releaseUnpublished(c,saved.getString("freeze"),s::throwIfCanceled)
        write(c,saved.put("phase","released"))
        JSONObject().put("status","Unpublished protection released. The original signed stage remains ready.")
    }
    internal fun matched(saved:JSONObject,live:JSONObject,g:NexusNativeMigration.Grant):String{
        val state=live.getJSONObject("nativeMigration")
        val mode=state.getString("mode")
        require(mode in setOf("local-k07","recovery-read-only","rollback-read-only"))
        val activation=if(mode=="rollback-read-only")state.getJSONObject("activation") else state
        val expectedMode=if(mode=="recovery-read-only")mode else "local-k07"
        val evidence=activation.getJSONObject("installedReview")
        require(live.getString("namespace")==g.namespace&&p.sha.matches(live.getString("revision"))&&live.isNull("pending")&&
            state.get("legacyWritesEnabled")==false&&activation.getString("mode")==expectedMode&&
            activation.get("legacyWritesEnabled")==false&&p.same(activation.getJSONObject("source"),g.source)&&
            activation.getString("preMigrationRevision")==g.baseline&&activation.getString("activationParent")==saved.getString("ready")&&
            activation.getString("freezeReceipt")==saved.getString("freeze")&&
            evidence.getString("schema")=="asterion.k07-verified-transfer/1"&&evidence.getString("issuer")==g.reviewAuthority&&
            evidence.getString("reviewDigest")==saved.getString("review")&&evidence.getString("readyRevision")==saved.getString("ready")&&
            evidence.getString("freezeReceipt")==saved.getString("freeze")){
            "The actual signed authority does not match the retained independent review and protected source"
        }
        if(mode=="recovery-read-only"){
            val hold=state.getJSONObject("recovery")
            require(p.sha.matches(hold.getString("frozenFromRevision"))&&p.sha.matches(hold.getString("receipt")))
        }
        if(mode=="rollback-read-only")require(state.get("localWritesEnabled")==false&&
            state.getString("activatedRevision")==saved.getString("activatedRevision")&&
            state.getString("restoredFromRevision")==saved.getString("ready"))
        return mode
    }
    /** The catalog is only an immutable read locator. No key, writable
     * session, source data or migration permission enters the E08 reader. */
    private fun catalog(g:NexusNativeMigration.Grant):JSONObject{
        val opening=p.copy(g.trust.trust).put("resources",g.trust.resources).put("maximumStoreBytes",g.trust.maximumStoreBytes)
        return JSONObject().put("workingK07",true).put("profile","K07").put("namespace",g.namespace)
            .put("title","Signed identification taxonomy").put("key",p.digest(g.namespace)).put("opening",opening)
    }
    private fun reopen(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,s:CancellationSignal,
                       saved:JSONObject,expected:String?):JSONObject{
        guard.verify(c,saved.getString("freeze"),s::throwIfCanceled)
        val current=native.status(c,file,g,key,s)
        val mode=matched(saved,current,g)
        val head=current.getString("revision")
        require(expected==null||expected==head){"Reopen the newly signed authority before continuing"}
        if(mode=="local-k07"){
            if(!saved.has("activatedRevision"))saved.put("activatedRevision",head)
            val recovery=current.getJSONObject("nativeMigration").optJSONObject("lastRecovery")
            if(recovery==null)saved.remove("reconciliation") else saved.put("reconciliation",recovery.getString("reconciliationReceipt"))
            val locator=NexusK07Catalog.latest(c,file,saved,catalog(g),s)
            require(locator.getString("revision")==head)
            val after=native.status(c,file,g,key,s)
            require(after.getString("revision")==head&&matched(saved,after,g)==mode)
            NexusK07Catalog.remember(c,saved,locator)
            saved.put("catalog",locator)
        }else saved.remove("catalog")
        write(c,saved.put("phase",mode).put("head",head))
        NexusPhoneBudget.changed("K07")
        return JSONObject().put("revision",head).put("status",when(mode){
            "local-k07"->"The signed K07 authority and both read-only source protections were reopened."
            "recovery-read-only"->"Signed K07 edits are paused. The latest decisions and legacy protections are retained."
            else->"The prior signed view is restored read-only. Neither legacy nor native edits are enabled."
        })
    }
    private fun retainedFile(c:Context,state:JSONObject,signal:CancellationSignal):File{
        val owner=state.getJSONObject("owner")
        require(state.getString("phase")=="local-k07"&&owner.getString("scope")==p.digest(guard.scope()))
        val baseline=owner.getString("baseline")
        val file=File(File(c.filesDir,"asterion-documents").canonicalFile,native.exactWorkingName("K07",baseline))
        require(NexusNativeWorkingSource.pin(c,file,owner.getString("namespace"),baseline)==owner.getString("workingPin"))
        guard.verify(c,state.getString("freeze"),signal::throwIfCanceled)
        return file
    }
    /** Discovery refreshes only the current selectable head. An approved
     * combination continues to resolve the exact signed bytes it qualified. */
    fun catalogs(c:Context,signal:CancellationSignal=CancellationSignal()):List<JSONObject>{
        var advanced=false
        val result=exclusive(c){
        val saved=read(c)
        val reserved=saved?.getJSONObject("owner")?.getString("namespace")
        val first=NexusFirstFiles.entries(c).filter{it.optString("profile")=="K07"&&it.getString("namespace")!=reserved}
        if(saved==null||saved.optString("phase")!="local-k07")return@exclusive first
        val file=retainedFile(c,saved,signal)
        val prior=saved.getJSONObject("catalog")
        if(file.length()!=prior.getLong("bytes")){
            val current=NexusK07Catalog.latest(c,file,saved,prior,signal)
            NexusK07Catalog.remember(c,saved,prior)
            NexusK07Catalog.remember(c,saved,current)
            write(c,saved.put("catalog",current).put("head",current.getString("revision")))
            NexusPhoneBudget.changed("K07")
            advanced=true
        }
        first+p.copy(saved.getJSONObject("catalog"))
    }
        if(advanced)notifyRecognition(c)
        return result
    }
    internal fun resolve(c:Context,namespace:String,sha:String):JSONObject=exclusive(c){
        val saved=read(c)
        if(saved?.optString("phase")=="local-k07"&&saved.getJSONObject("owner").getString("namespace")==namespace)
            NexusK07Catalog.selected(c,saved,sha)?.let{return@exclusive it}
        // An exact historical first edition can still be used as a
        // read-only comparison. It cannot become the active writer.
        NexusFirstFiles.receipt(c,p.digest(namespace)).also{
            require(it.getString("profile")=="K07"&&it.getString("namespace")==namespace&&it.getString("sha256")==sha){
                "That exact signed K07 reference is not available"
            }
        }
    }
    internal fun byRevision(c:Context,namespace:String,revision:String):JSONObject?=exclusive(c){
        val saved=read(c)
        if(saved?.optString("phase")=="local-k07"&&saved.getJSONObject("owner").getString("namespace")==namespace)
            NexusK07Catalog.selectedRevision(c,saved,revision)?.let{return@exclusive it}
        NexusFirstFiles.entries(c).singleOrNull{it.optString("profile")=="K07"&&it.optString("namespace")==namespace&&it.optString("revision")==revision}
    }
    internal fun working(c:Context,row:JSONObject,signal:CancellationSignal):File=exclusive(c){
        val state=requireNotNull(read(c))
        val file=retainedFile(c,state,signal)
        val exact=requireNotNull(NexusK07Catalog.selected(c,state,row.getString("sha256")))
        require(p.same(row,exact)&&file.length()>=row.getLong("bytes"))
        NexusK07Catalog.remember(c,state,row)
        file
    }
    /** No permission is implied by the migration journal. The caller checks
     * the separate research, submission, admission and private key choices. */
    internal fun researchScope(c:Context,g:NexusNativeResearch.Grant,target:File):JSONObject?=exclusive(c){
        val taxonomy=g.research.getJSONObject("taxonomy")
        val saved=read(c)
        if(saved==null||saved.getJSONObject("owner").getString("namespace")!=taxonomy.getString("namespace")){
            require(target.name==native.exactWorkingName("K07",taxonomy.getString("revision"))){
                "Exact private K07 working revision required"
            }
            return@exclusive null
        }
        val file=retainedFile(c,saved,CancellationSignal())
        require(file==target){"Only the original-bound K07 working package may receive this canonical change"}
        NexusK07Catalog.research(c,saved,g,file)
    }
    /** Reopen the current native writer under the existing transfer lock.
     * K01 itself is never opened for writing, nor does it donate a signer. */
    fun independentIntake(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,source:JSONObject,series:String?,preview:String?,s:CancellationSignal):JSONObject{
        val published=exclusive(c){
        val saved=reservation(c,file,g)
        require(saved.getString("phase")=="local-k07"&&retainedFile(c,saved,s)==file)
        val result=native.independentIntake(c,file,g,key,source,series,preview,s)
        if(result.optBoolean("published")){
            val prior=saved.getJSONObject("catalog");val current=NexusK07Catalog.latest(c,file,saved,prior,s)
            require(current.getString("revision")==result.getString("revision"))
            NexusK07Catalog.remember(c,saved,prior);NexusK07Catalog.remember(c,saved,current)
            write(c,saved.put("catalog",current).put("head",current.getString("revision")))
            NexusPhoneBudget.changed("K07")
        }
        result
        }
        if(published.optBoolean("published")){
            notifyRecognition(c)
        }
        return published
    }
    private fun notifyRecognition(c:Context){
        runCatching{NexusCoreRecognitionReadiness.request(c,changed=true)}
        runCatching{com.ailm.android.runtime.StandaloneRuntime.ownerArtworkRecognitionKnowledgeChanged()}
    }
    private fun enrollSeries(c:Context,g:NexusNativeMigration.Grant,result:JSONObject,name:String?,source:String?){
        val receipt=result.optJSONObject("canonicalMaintenance")?:result
        val id=receipt.optString("canonicalId")
        if(id.matches(Regex("SE[0-9]+(?:-[0-9]+)?")))
            runCatching{NexusK07RosterWatch.registered(c,g.namespace,g.baseline,id,name,source)}
    }
    /** A new source-declared local series is signed first, then Character
     * intake is resolved again against that actual current head. The two
     * existing native CAS operations remain individually recoverable; a
     * cancelled partial success is never mistaken for a completed CH. */
    fun completeIndependentIntake(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,source:JSONObject,
                                  series:String?,s:CancellationSignal,approvedPreview:JSONObject?=null,
                                  current:()->Unit={}):JSONObject=NexusK07IntakePlan.complete(approvedPreview,
        preview={independentIntake(c,file,g,key,source,series,null,s)},
        commit={preview->independentIntake(c,file,g,key,source,series,preview,s)},
        current={s.throwIfCanceled();current()})
    /** Direct tag and roster maintenance reuses the active K07 writer, never
     * an E09 research setup. Every published native revision refreshes the
     * E08 catalog locator while earlier exact references remain readable. */
    fun living(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,request:JSONObject,s:CancellationSignal):JSONObject{
        val published=exclusive(c){
        val saved=reservation(c,file,g)
        require(saved.getString("phase")=="local-k07"&&retainedFile(c,saved,s)==file)
        NexusK07RosterWatch.stagePublicRegistration(c,g.namespace,g.baseline,request)
        val result=native.living(c,file,g,key,request,s)
        if(result.optBoolean("published")){
            val prior=saved.getJSONObject("catalog");val current=NexusK07Catalog.latest(c,file,saved,prior,s)
            require(current.getString("revision")==result.getString("revision"))
            NexusK07Catalog.remember(c,saved,prior);NexusK07Catalog.remember(c,saved,current)
            write(c,saved.put("catalog",current).put("head",current.getString("revision")))
            NexusPhoneBudget.changed("K07")
            if(request.optString("operation") in setOf("add-series","register-character","add-tag"))
                runCatching{NexusK07IntakeQueue.wake(c)}
            // Offer only the actually committed term, never the request or
            // an inferred label. The independent read-only worker reopens the
            // exact signed prefix outside this canonical writer lock.
            if(request.optString("operation") in setOf("add-tag","refine-tag-relationships")){
                val term=result.optJSONObject("canonicalMaintenance")?.optString("canonicalId")
                val family=request.optString("family")
                if(!term.isNullOrBlank()&&family.isNotBlank())
                    runCatching{NexusCreatorLabFeedback.enqueueTaxonomy(c,NexusFirstFiles.binding(current),family,term)}
            }
        }
        result
        }
        if(published.optBoolean("published")){
            notifyRecognition(c)
            if(request.optString("operation")=="register-character"){
                val receipt=published.optJSONObject("canonicalMaintenance")?:published
                if(receipt.optString("state") in setOf("added","existing","update"))
                    runCatching{NexusKnowledgeAutonomy.rosterRegistered(c,listOf(request.getString("series") to receipt.getString("canonicalId")),changed=true)}
            }
            if(request.optString("operation")=="add-series")enrollSeries(c,g,published,request.optString("name"),
                request.optJSONObject("source")?.optString("work"))
        }
        return published
    }
    /** A discovered roster may contain many entries. Keep the existing
     * per-entry native CAS, but refresh and hash the signed byte prefix only
     * once after the batch (including partial success). A stopped worker
     * can resume from the durable catalog without rewriting earlier entries. */
    fun livingBatch(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,requests:List<JSONObject>,s:CancellationSignal,
                    onResult:(JSONObject,JSONObject)->Unit){
        var advanced=false
        val rosterNeeds=linkedSetOf<Pair<String,String>>()
        val changedNeeds=linkedSetOf<Pair<String,String>>()
        try{exclusive(c){
        val saved=reservation(c,file,g)
        require(saved.getString("phase")=="local-k07"&&retainedFile(c,saved,s)==file)
        try{
            for(request in requests){
                s.throwIfCanceled()
                require(request.getString("operation")=="register-character")
                val result=native.living(c,file,g,key,request,s)
                if(result.optBoolean("published"))advanced=true
                val receipt=result.optJSONObject("canonicalMaintenance")?:result
                if(receipt.optString("state") in setOf("added","existing","update")&&receipt.optString("canonicalId").isNotBlank()){
                    val identity=request.getString("series") to receipt.getString("canonicalId")
                    rosterNeeds.add(identity)
                    if(result.optBoolean("published")&&receipt.optString("state") in setOf("added","update"))changedNeeds.add(identity)
                }
                onResult(request,result)
            }
        }finally{
            // If interrupted, the signed head is authoritative and catalogs()
            // will repair the locator on the next read. Never roll it back.
            if(!s.isCanceled){
                val prior=saved.getJSONObject("catalog")
                if(file.length()!=prior.getLong("bytes")){
                    val current=NexusK07Catalog.latest(c,file,saved,prior,s)
                    NexusK07Catalog.remember(c,saved,prior);NexusK07Catalog.remember(c,saved,current)
                    write(c,saved.put("catalog",current).put("head",current.getString("revision")))
                    NexusPhoneBudget.changed("K07")
                }
            }
        }
    }
        }finally{
            if(advanced)notifyRecognition(c)
            runCatching{NexusKnowledgeAutonomy.rosterRegistered(c,rosterNeeds-changedNeeds)}
            runCatching{NexusKnowledgeAutonomy.rosterRegistered(c,changedNeeds,changed=true)}
        }
    }
    /** Consume the current signed reverse association rather than rewriting the
     * immutable K01 receipt or treating a local queue flag as canonical fact. */
    fun associated(c:Context,source:JSONObject,s:CancellationSignal):Boolean=associatedSources(c,listOf(source),s).contains(source.getString("sha256"))

    /** Reopen the one exact signed head for the selected K01 source roster.
     * When a formerly unresolved exact taxonomy term is admitted, that
     * existing Character needs a new projection even though K01 bytes are
     * unchanged. Only those sources are re-intaken; no image work occurs. */
    fun associatedSources(c:Context,sources:List<JSONObject>,s:CancellationSignal):Set<String> = exclusive(c){
        if(sources.isEmpty())return@exclusive emptySet()
        val saved=read(c)?:return@exclusive emptySet()
        if(saved.optString("phase")!="local-k07")return@exclusive emptySet()
        val file=retainedFile(c,saved,s);val prior=saved.getJSONObject("catalog")
        val fresh=if(file.length()!=prior.getLong("bytes"))NexusK07Catalog.latest(c,file,saved,prior,s) else prior
        val admission=NexusNativeTaskOptions.parse(fresh.getJSONObject("opening").toString())
        val options=p.copy(admission.trust).put("compute",false).put("edit",false).put("revision",fresh.getString("revision"))
            .put("canonicalRead",JSONObject().put("mode","prefix").put("sha256",fresh.getString("sha256")).put("bytes",fresh.getLong("bytes")))
        NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        NexusNativeHost.initialize(c)
        org.asterion.runtime.NativePackage.openEmbedded(file,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{reader->
            s.setOnCancelListener(reader::cancel)
            try{
                val revision=fresh.getString("revision");val namespace=fresh.getString("namespace")
                fun query(mode:String,family:String?=null,field:String?=null,value:String?=null):org.json.JSONArray{
                    s.throwIfCanceled()
                    val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode",mode)
                        .put("namespace",namespace).put("revision",revision)
                    if(family!=null)q.put("canonicalNamespace",family)
                    if(field!=null)q.put(field,value)
                    val reply=JSONObject(reader.request(q.toString()))
                    require(reply.getBoolean("complete")&&reply.getString("revision")==revision&&reply.getString("namespace")==namespace&&
                        reply.getString("canonicalAuthority")=="pinned-signed-K07"&&reply.get("ownerWrite")==false)
                    return reply.getJSONArray("entries")
                }
                val definitions by lazy{
                    val rows=query("creator-study-families")
                    (0 until rows.length()).map{rows.getJSONObject(it)}.filter{it.optString("state")=="active"}
                        .associate{it.getString("canonicalNamespace") to it.getJSONObject("definition")}
                }
                val activeTags=hashMapOf<String,Boolean>()
                fun registered(term:String):Boolean=activeTags.getOrPut(term){
                    val family=Regex("^[A-Za-z]+").find(term)?.value?:return@getOrPut false
                    val definition=definitions[family]?:return@getOrPut false
                    val ordinals=term.removePrefix(family).split('-')
                    if(definition.optString("kind")!="tag"||ordinals.first().length<definition.getInt("minimumDigits")||
                        ordinals.size-1>definition.getInt("maxDepth")||ordinals.any{part->part.isEmpty()||
                            part.any{it !in '0'..'9'}||part.toULongOrNull()==null})return@getOrPut false
                    // Point semantic lookup skips a full canonical population
                    // verification and revalidates the actual signed term.
                    val rows=query("creator-study-term",family,"canonicalId",term)
                    rows.length()==1&&rows.getJSONObject(0).let{row->
                        row.optString("canonicalNamespace")==family&&row.optString("canonicalId")==term&&
                            row.optString("taxonomyScope") in setOf("subject","image")
                    }
                }
                val exact=hashSetOf<String>()
                for(source in sources){
                    s.throwIfCanceled()
                    val rows=query("character-source","CH","characterNamespace",source.getString("namespace"))
                    if(!NexusK07IntakePlan.currentAssociation(source,rows,::registered))continue
                    exact.add(source.getString("sha256"))
                }
                exact
            }finally{s.setOnCancelListener(null)}
        }
    }
    /** Classify discovered names against the CURRENT signed catalog, not the
     * E09 investigation's historical evidence review revision. A namesake in
     * another series never suppresses a new local roster entry. */
    /** Exact name+series resolution against the current signed index. A
     * namesake from another work is never returned as a matching Character.
     * This is a read, not canonical admission or K01 creation. */
    fun characterLookup(c:Context,name:String,series:String,s:CancellationSignal,exactIds:Boolean=false):List<JSONObject> = exclusive(c){
        require(name.isNotBlank()&&series.isNotBlank())
        val saved=checkNotNull(read(c));require(saved.optString("phase")=="local-k07")
        val file=retainedFile(c,saved,s);val prior=saved.getJSONObject("catalog")
        val fresh=if(file.length()!=prior.getLong("bytes"))NexusK07Catalog.latest(c,file,saved,prior,s) else prior
        val namespace=fresh.getString("namespace");val revision=fresh.getString("revision")
        val admission=NexusNativeTaskOptions.parse(fresh.getJSONObject("opening").toString())
        val opts=p.copy(admission.trust).put("compute",false).put("edit",false).put("revision",revision)
            .put("canonicalRead",JSONObject().put("mode","prefix").put("sha256",fresh.getString("sha256")).put("bytes",fresh.getLong("bytes")))
        NexusNativeTaskOptions.applyOpeningGrant(opts,admission);NexusNativeHost.initialize(c)
        NexusResidentBudget.requireOpening(c,opts)
        org.asterion.runtime.NativePackage.openEmbedded(file,opts.toString(),NexusNativeHost.workspaceLibrary(c)).use{reader->
            s.setOnCancelListener(reader::cancel)
            try{
                fun query(code:String,label:String):List<JSONObject>{
                    s.throwIfCanceled()
                    val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode",if(exactIds)"get" else "resolve")
                        .put("canonicalNamespace",code).put("namespace",namespace).put("revision",revision)
                        .apply{if(exactIds)put("canonicalId",label)else put("name",label).put("scope","*").put("locale","*")}
                    val res=JSONObject(reader.request(q.toString()))
                    require(res.getBoolean("complete")&&res.getString("revision")==revision&&res.getString("namespace")==namespace)
                    val entries=res.getJSONArray("entries")
                    return (0 until entries.length()).map(entries::getJSONObject).filter{it.optString("lifecycle")!="retired"&&
                        (!exactIds||it.optString("canonicalId")==label)}
                }
                val works=query("SE",series).associateBy{it.getString("canonicalId")}
                if(works.isEmpty())return@use emptyList()
                query("CH",name).flatMap{entry->
                    val relations=entry.optJSONArray("relationships")?:org.json.JSONArray()
                    val codes=(listOf(entry.optString("scope"),entry.optString("series_code"),entry.optString("series"))+
                        (0 until relations.length()).mapNotNull{relations.getJSONObject(it).optJSONObject("target")?.takeIf{it.optString("canonicalNamespace")=="SE"}?.optString("canonicalId")})
                        .filter{it in works}.distinct()
                    codes.map{code->JSONObject().put("series",works.getValue(code)).put("character",entry)
                        .put("taxonomyNamespace",namespace).put("taxonomyRevision",revision)}
                }.distinctBy{it.getJSONObject("character").getString("canonicalId")+":"+it.getJSONObject("series").getString("canonicalId")}
            }finally{s.setOnCancelListener(null)}
        }
    }

    fun rosterDelta(c:Context,namespace:String,series:String,report:JSONObject,s:CancellationSignal):JSONObject=exclusive(c){
        val saved=checkNotNull(read(c));require(saved.optString("phase")=="local-k07"&&saved.getJSONObject("owner").getString("namespace")==namespace)
        val file=retainedFile(c,saved,s);val prior=saved.getJSONObject("catalog")
        val fresh=if(file.length()!=prior.getLong("bytes"))NexusK07Catalog.latest(c,file,saved,prior,s) else prior
        val revision=fresh.getString("revision");val admission=NexusNativeTaskOptions.parse(fresh.getJSONObject("opening").toString())
        val opts=p.copy(admission.trust).put("compute",false).put("edit",false).put("revision",revision)
            .put("canonicalRead",JSONObject().put("mode","prefix").put("sha256",fresh.getString("sha256")).put("bytes",fresh.getLong("bytes")))
        NexusNativeTaskOptions.applyOpeningGrant(opts,admission);NexusNativeHost.initialize(c)
        NexusResidentBudget.requireOpening(c,opts)
        org.asterion.runtime.NativePackage.openEmbedded(file,opts.toString(),NexusNativeHost.workspaceLibrary(c)).use{reader->
            // Avoid replacing the owning E09 session's cancellation callback:
            // check cancellation between every native point query.
            fun query(code:String,mode:String,field:String,value:String):org.json.JSONArray{
                s.throwIfCanceled()
                val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode",mode)
                    .put("canonicalNamespace",code).put("namespace",namespace).put("revision",revision).put(field,value).put("scope","*").put("locale","*")
                val res=JSONObject(reader.request(q.toString()))
                require(res.getBoolean("complete")&&res.getString("revision")==revision&&res.getString("namespace")==namespace)
                return res.getJSONArray("entries")
            }
            require(query("SE","get","canonicalId",series).let{it.length()==1&&it.getJSONObject(0).optString("lifecycle")!="retired"})
            val candidates=report.getJSONObject("proposal").getJSONArray("candidates")
            val discovered=org.json.JSONArray();var known=0;var ambiguous=0
            for(i in 0 until candidates.length()){
                val candidate=candidates.getJSONObject(i);val name=candidate.getString("name");val aliases=candidate.optJSONArray("aliases")?:org.json.JSONArray()
                val matches=linkedSetOf<String>()
                for(label in (listOf(name)+(0 until aliases.length()).map{aliases.getString(it)}).distinct()){
                    val rows=query("CH","resolve","name",label)
                    for(j in 0 until rows.length()){
                        val entry=rows.getJSONObject(j);val relations=entry.optJSONArray("relationships")?:org.json.JSONArray()
                        val member=entry.optString("scope")==series||entry.optString("series_code")==series||entry.optString("series")==series||
                            (0 until relations.length()).any{k->relations.getJSONObject(k).optJSONObject("target")?.let{it.optString("canonicalNamespace")=="SE"&&it.optString("canonicalId")==series}==true}
                        if(member&&entry.optString("lifecycle")!="retired")matches.add(entry.getString("canonicalId"))
                    }
                }
                when(matches.size){0->discovered.put(JSONObject().put("key",candidate.getString("key")).put("name",name));1->known++;else->ambiguous++}
            }
            JSONObject().put("taxonomyNamespace",namespace).put("taxonomyRevision",revision).put("series",series)
                .put("newCandidates",discovered).put("known",known).put("ambiguous",ambiguous).put("canonicalWrite",false)
        }
    }
    fun recover(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,s:CancellationSignal,head:String)=exclusive(c){
        reopen(c,file,g,key,s,reservation(c,file,g),head)
    }.also{notifyRecognition(c)}
    fun activate(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,s:CancellationSignal,
                 approval:NexusK07Review.Approval)=exclusive(c){
        val inputs=review.inputs(c,g,s,approval.statement)
        val actual=native.checkReview(c,file,g,key,s,approval.ready,inputs)
        require(p.same(actual,approval.proof)){"The independent review changed; repeat confirmation"}
        val saved=prepare(c,file,g,actual)
        val freeze=saved.getString("freeze")
        guard.retain(c,freeze,s::throwIfCanceled)
        // The native entry point rechecks the attestation, stage and
        // expected revision in addition to the live host-side reservations.
        val head=native.publishReviewed(c,file,g,key,s,approval.ready,inputs,freeze)
        reopen(c,file,g,key,s,saved,head)
    }.also{notifyRecognition(c)}
    /** Pause never grants resumption. Both resume and immediate reactivation
     * require a newly verified independent statement and a separate owner tap.
     * When the signed writer moves before local journaling, Recover reopens
     * that exact head; the obsolete transition cannot be repeated. */
    fun transition(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,s:CancellationSignal,expected:String,
                   approval:NexusK07Recovery.Approval?)=exclusive(c){
        val saved=reservation(c,file,g)
        val live=native.status(c,file,g,key,s)
        val mode=matched(saved,live,g)
        require(saved.getString("phase")==mode&&saved.getString("head")==expected&&live.getString("revision")==expected){
            "Verify protection and reopen this signed revision before changing its status."
        }
        val freeze=saved.getString("freeze")
        val receipt=if(approval==null){
            require(mode=="local-k07")
            p.digest(JSONObject().put("schema","nexus-k07-pause/1").put("namespace",g.namespace)
                .put("revision",expected).put("freezeReceipt",freeze).put("review",saved.getString("review")))
        }else{
            NexusK07Recovery.verifyProof(g,live,approval.proof)
            approval.proof.getString("recoveryReceipt")
        }
        val head=native.transition(c,file,g,key,s,expected,freeze,receipt,approval)
        reopen(c,file,g,key,s,saved,head)
    }.also{notifyRecognition(c)}
    fun rollback(c:Context,file:File,g:NexusNativeMigration.Grant,key:Uri,s:CancellationSignal,expected:String)=exclusive(c){
        val saved=reservation(c,file,g)
        val live=native.status(c,file,g,key,s)
        require(saved.getString("phase")=="local-k07"&&saved.getString("activatedRevision")==expected&&
            expected==live.getString("revision")&&matched(saved,live,g)=="local-k07"){
            "Only the unchanged immediate activation can be restored. Reopen signed status first."
        }
        val freeze=saved.getString("freeze")
        guard.verify(c,freeze,s::throwIfCanceled)
        val head=native.rollbackReviewed(c,file,g,key,s,expected,freeze)
        reopen(c,file,g,key,s,saved,head)
    }.also{notifyRecognition(c)}
}
