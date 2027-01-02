package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Core executes the actual authored E08 continuation, not the initial
 * observation-only route or the legacy WD/Fusion classifier. Only knowledge
 * already installed with trusted, signed cooperation may take part. */
internal class NexusCoreRecognitionNative(private val c:Context) {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    private val knowledge=NexusKnowledgeFiles

    fun selection():CoreOwnerArtworkAnalysis.Selection =
        try {
            val pin=store.coreRecognitionPin(c)
            val ordinary=if(pin==null||NexusCoreRecognitionReadiness.signedProductionKnownAbsent(c,pin))
                NexusRawOrdinaryE08Motifs.semanticSelection(c) else null
            if(ordinary!=null)CoreOwnerArtworkAnalysis.Selection.Selected(ordinary)
            else if(pin==null) CoreOwnerArtworkAnalysis.Selection.Unselected
            else CoreOwnerArtworkAnalysis.Selection.Selected(ref(pin))
        } catch (_:Exception) { CoreOwnerArtworkAnalysis.Selection.Held }

    private fun ref(pin:NexusPrivateReviewSource.Binding)=
        CoreOwnerArtworkAnalysis.Ref(p.digest("core-native-e08:"+pin.sha+":"+pin.revision),1L)

    private data class Card(val objectId:String,val maximum:Long,val reviewedConceptInput:Boolean=false)
    private fun knowledgePin(pin:NexusPrivateReviewSource.Binding)=
        CoreOwnerArtworkAnalysis.KnowledgePin(pin.namespace,pin.revision,pin.sha)

    fun routeCurrent(ref:CoreOwnerArtworkAnalysis.Ref,route:CoreOwnerArtworkAnalysis.NativeRoute):Boolean =
        runCatching{
            if(selection()!=CoreOwnerArtworkAnalysis.Selection.Selected(ref))return@runCatching false
            val catalog=NexusK07Transfer.catalogs(c).map(NexusFirstFiles::binding).filter{it.namespace==route.taxonomy.namespace}
            val current=if(catalog.isEmpty())knowledge.currentExact(c,route.taxonomy)
                else catalog.size==1&&knowledgePin(catalog.single())==route.taxonomy
            current&&route.subjects.all{knowledge.currentExact(c,it.knowledge)}
        }.getOrDefault(false)

    private fun query(native:NativePackage,pin:NexusPrivateReviewSource.Binding,id:String,pointer:String):Any? {
        val response=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","get")
            .put("namespace",pin.namespace).put("revision",pin.revision).put("kind","objects")
            .put("id",id).put("pointer",pointer).toString()))
        require(response.getString("namespace")==pin.namespace&&response.getString("revision")==pin.revision&&response.getBoolean("complete"))
        val rows=response.getJSONArray("records")
        require(rows.length()==1)
        val row=rows.getJSONObject(0)
        require(row.getString("id")==id&&row.getString("pointer")==pointer&&row.getBoolean("present"))
        return row.get("value").takeUnless{it==JSONObject.NULL}
    }

    private fun card(native:NativePackage,edition:NexusIntegratedExecutables.Revision):Card {
        val pin=edition.binding
        val manifest=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
            .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",edition.manifest).toString()))
        require(manifest.getBoolean("complete")&&manifest.getString("profile")=="E08")
        val exports=manifest.getJSONObject("exports")
        val root=exports.getJSONObject("asterion.profile").getString("object")
        val ids=query(native,pin,root,"/payload/content/executable.production") as JSONArray
        val cards=(0 until ids.length()).mapNotNull{index->
            val id=ids.getString(index)
            val payload=query(native,pin,id,"/payload") as JSONObject
            val action=payload.optJSONObject("actions")?.optJSONObject("produce")?:return@mapNotNull null
            val task=action.optString("taskOperation")
            if(!task.startsWith("identify/task/")||!exports.has(task))return@mapNotNull null
            val slots=payload.getJSONArray("inputSlots")
            val source=(0 until slots.length()).map{slots.getJSONObject(it)}.single{it.getString("id")=="source"}
            require(source.getBoolean("required")&&!source.getBoolean("multiple"))
            Card(id,source.getLong("maxBytes").also{require(it>0L)})
        }
        return cards.single()
    }

    private fun taskRequest(pin:NexusPrivateReviewSource.Binding,card:Card,operation:String)=
        JSONObject().put("method","derivativeTask").put("expected",pin.revision).put("operation",operation)
            .put("object",card.objectId).put("action","produce").put("automaticRecognition",true)

    private fun hash(file:File,signal:CancellationSignal,current:()->Unit):String {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->
            val buffer=ByteArray(128*1024)
            var read=0L
            while(true){
                signal.throwIfCanceled()
                val n=input.read(buffer);if(n<0)break
                if(n>0){digest.update(buffer,0,n);read+=n;if(read%(8L*1024*1024)<n)current()}
            }
        }
        return p.hex(digest.digest())
    }

    private data class NewCharacterRoster(val scope:String,val admitted:Set<String>)
    private val newCharacterRoster=java.util.concurrent.atomic.AtomicReference<NewCharacterRoster?>(null)
    private fun recognitionRows(roots:JSONObject,signal:CancellationSignal):List<NexusPrivateReviewSource.Binding>{
        val installed=knowledge.entries(c,signal).filter{it.optString("profile") in setOf("K01","K07")&&!NexusKnowledgeAutonomy.contradicted(c,it,signal)}
        // The transferred canonical K07 and the first signed taxonomy are
        // stored separately from ordinary generated Character Knowledge.
        val indexed=NexusK07Transfer.catalogs(c,signal)
            .filter{roots.has(it.getString("namespace"))}.map(NexusFirstFiles::binding)
        val trusted=installed.map(knowledge::binding).filter{roots.has(it.namespace)}
        val rows=(trusted.filter{candidate->indexed.none{it.namespace==candidate.namespace}}+indexed).toMutableList()
        val catalog=rows.singleOrNull{it.profile=="K07"}?:error("One authorized Identification Taxonomy is required.")
        val novel=installed.filter{it.optString("profile")=="K01"&&!roots.has(it.getString("namespace"))}
        if(novel.isNotEmpty()){
            val scope=p.digest(JSONArray().put(catalog.namespace).put(catalog.revision).put(catalog.sha)
                .put(JSONArray(novel.map{listOf(it.getString("namespace"),it.getString("revision"),it.getString("sha256"),
                    it.getString("manifestChunk"),NexusCharacterReceipt.identity(it).orEmpty())}.sortedBy{it.first()})).toString())
            val cached=newCharacterRoster.get()?.takeIf{it.scope==scope}
            if(cached!=null){
                rows.addAll(novel.map(knowledge::binding).filter{it.sha in cached.admitted})
                return rows.sortedWith(compareBy({it.namespace},{it.revision}))
            }
            val admitted=linkedSetOf<String>()
            // A signed exact association in the already-authorized K07 is
            // the owner's ordinary onboarding route for new K01 namespaces.
            // Do not give arbitrary Library files access to the E08 session.
            openCatalog(catalog,signal).use{reader->
                signal.setOnCancelListener(reader::cancel)
                try{
                    for(row in novel){
                        signal.throwIfCanceled()
                        val pin=knowledge.binding(row)
                        val reply=JSONObject(reader.request(JSONObject().put("method","nativeQuery")
                            .put("operation","canonicalCatalog").put("mode","character-source").put("canonicalNamespace","CH")
                            .put("characterNamespace",pin.namespace).put("namespace",catalog.namespace)
                            .put("revision",catalog.revision).toString()))
                        require(reply.getBoolean("complete")&&reply.getString("revision")==catalog.revision&&
                            reply.getString("namespace")==catalog.namespace&&reply.getString("canonicalAuthority")=="pinned-signed-K07"&&
                            reply.get("ownerWrite")==false)
                        val entries=reply.getJSONArray("entries")
                        val entry=entries.optJSONObject(0)
                        val target=entry?.optJSONObject("character")
                        if(entries.length()==1&&entry?.optString("lifecycle")=="active"&&entry.optString("associationStatus")=="associated"&&
                            target!=null&&target.optString("namespace")==pin.namespace&&target.optString("revision")==pin.revision&&
                            target.optString("manifestChunk")==row.getString("manifestChunk")&&target.optString("object").isNotBlank()&&
                            target.optString("localIdentity").isNotBlank()&&
                            (NexusCharacterReceipt.identity(row)?.let{it==target.optString("localIdentity")}?:true)){rows.add(pin);admitted.add(pin.sha)}
                    }
                }finally{signal.setOnCancelListener(null)}
            }
            newCharacterRoster.set(NewCharacterRoster(scope,admitted.toSet()))
        }
        return rows.sortedWith(compareBy({it.namespace},{it.revision}))
    }

    /** Merge only the selected, independently signed file's existing owner
     * opening after K07 has explicitly associated that exact revision. */
    private fun attachCharacterTrust(options:JSONObject,rows:List<NexusPrivateReviewSource.Binding>){
        val roots=options.getJSONObject("trustedKeys")
        fun strings(a:JSONArray?)=(0 until (a?.length()?:0)).map{a!!.getString(it).lowercase()}
        val revoked=strings(options.optJSONArray("revokedKeys")).toMutableSet()
        val epochs=options.optJSONObject("minimumEpochs")?:JSONObject()
        for(pin in rows.filter{it.profile=="K01"&&!roots.has(it.namespace)}){
            val trust=knowledge.admission(c,pin).trust
            roots.put(pin.namespace,JSONArray(strings(trust.getJSONObject("trustedKeys").getJSONArray(pin.namespace)).distinct()))
            revoked.addAll(strings(trust.optJSONArray("revokedKeys")))
            epochs.put(pin.namespace,maxOf(epochs.optLong(pin.namespace),trust.optJSONObject("minimumEpochs")?.optLong(pin.namespace)?:0L))
        }
        options.put("revokedKeys",JSONArray(revoked.sorted())).put("minimumEpochs",epochs)
    }
    private fun rosterDigest(rows:List<NexusPrivateReviewSource.Binding>)=
        p.digest(JSONArray(rows.map{listOf(it.profile,it.namespace,it.revision,it.sha)}).toString())
    data class RecognitionRoster(val full:String,val characters:String,val characterCount:Int)
    fun recognitionRosterSnapshot(expected:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):RecognitionRoster?=try{
        signal.throwIfCanceled()
        val selected=checkNotNull(store.coreRecognitionPin(c))
        val edition=store.retained(c,selected)
        require(!edition.candidate&&ref(edition.binding)==expected)
        store.ordinaryOpening(c,edition.binding,signal)
        val rows=recognitionRows(edition.admission.trust.getJSONObject("trustedKeys"),signal)
        val characters=rows.filter{it.profile=="K01"}
        RecognitionRoster(rosterDigest(rows),rosterDigest(characters),characters.size)
            .takeIf{selection()==CoreOwnerArtworkAnalysis.Selection.Selected(expected)}
    }catch(cancel:android.os.OperationCanceledException){throw cancel}
    catch(_:Exception){signal.throwIfCanceled();null}
    private fun ordinaryCurrent(expected:CoreOwnerArtworkAnalysis.Ref)=
        NexusRawOrdinaryE08Motifs.semanticSelection(c)==expected&&selection()==CoreOwnerArtworkAnalysis.Selection.Selected(expected)
    fun recognitionRoster(expected:CoreOwnerArtworkAnalysis.Ref):String?=
        if(ordinaryCurrent(expected))NexusRawOrdinaryE08Motifs.semanticRoster(c,expected)
        else recognitionRosterSnapshot(expected,CancellationSignal())?.full

    fun reviewSubjectFrame(ref:CoreOwnerArtworkAnalysis.Ref,retained:CoreOwnerArtworkAnalysis.RetainedLearning,
                           index:Int,signal:CancellationSignal,current:()->Unit):IntArray? =
        open(ref,signal,current){native,pin,_,_,_->
            val evidence=JSONObject(retained.evidence)
            require(p.digest(evidence)==retained.proof&&evidence.optString("schema")=="nexus.core-native-recognition/1")
            val original=evidence.getJSONObject("original")
            val slot=evidence.optJSONArray("nativeSubjectSlots")?.optJSONObject(index)?:return@open null
            require(slot.getInt("subjectIndex")==index)
            val group=slot.getString("group")
            val task=evidence.getString("task");val id=evidence.getString("object")
            val result=JSONObject(native.request(JSONObject().put("method","derivativeTask").put("operation","result")
                .put("task",task).toString()))
            require(p.same(NexusNativeRecognitionReview.witness(result,task,pin.namespace,pin.revision),evidence.getJSONObject("checkpoint")))
            val outputs=result.getJSONArray("outputs")
            require((0 until outputs.length()).map(outputs::getJSONObject).count{
                it.optString("namespace")==pin.namespace&&it.optString("revision")==pin.revision&&it.opt("outputView")==false&&it.optString("object")==id
            }==1)
            require(query(native,pin,id,"/payload/canonical_write")==false&&query(native,pin,id,"/payload/interpretationState")=="grounded-interpretation"&&
                p.same(query(native,pin,id,"/payload/source") as JSONObject,original))
            val top=query(native,pin,id,"/payload/subjects/$index") as JSONObject
            require(top.getString("identity")==group)
            val reader=NexusNativeRecognitionReview(pin.namespace,pin.revision){q->
                signal.throwIfCanceled();current();JSONObject(native.request(q.toString()))
            }
            // The generic native viewer uses interpretation-local subject
            // ordinals. Check the actual mask and membership against the
            // exact Core slot rather than equating unrelated array indices.
            val output=NexusNativeRecognitionReview.Output(NexusNativeRecognitionReview.Task(task,task),
                evidence.getJSONObject("checkpoint"),id,original,null)
            var reading=0
            while(true){
                var after=0L
                var count=0
                do{
                    val page=reader.subjects(output,reading,after);count=page.readingCount
                    val matches=page.page.items.filter{it.offer.getString("subject")==group}
                    for(subject in matches){
                        val row=query(native,pin,id,"/payload/interpretations/$reading/subjects/${subject.index}") as JSONObject
                        if(p.canonical(row.getJSONArray("mask"))!=p.canonical(top.getJSONArray("mask"))||
                            p.canonical(row.getJSONArray("regions"))!=p.canonical(top.getJSONArray("regions")))continue
                        val selection=reader.subjectView(NexusNativeRecognitionReview.Decision(output,reading,subject,null,null))
                        signal.throwIfCanceled();current()
                        native.request(selection.toString())
                        val pixels=native.objectFrame(selection.toString(),640,420)
                        require(pixels.size==640*420);signal.throwIfCanceled();current()
                        return@open pixels
                    }
                    val next=page.page.next?:break
                    after=next
                }while(true)
                reading++
                if(reading>=count)break
            }
            null
        }

    /** Resolve explicit publisher labels against the very same trusted
     * active K07 as E08, with no identity admission, alias guessing or
     * inherited character attributes. Unknown/ambiguous labels remain
     * unknown. The native signed alias index supports all retained locales. */
    internal fun sourceCanonicalTopics(labels:List<String>,signal:CancellationSignal):JSONObject?{
        // A signed K07 read is independent of learned E08 availability.
        // Never require the model these source observations are intended
        // to acquire. An ambiguous/missing canonical selection abstains.
        fun currentCatalog():NexusPrivateReviewSource.Binding?{
            val indexed=NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding)
            val installed=knowledge.canonicalTaxonomyHeads(c,signal).map(knowledge::binding)
            return (installed.filter{a->indexed.none{it.namespace==a.namespace}}+indexed).singleOrNull()
        }
        val catalog=currentCatalog()?:return null
        NexusNativeHost.initialize(c)
        val mapped=JSONObject()
        var opened:NativePackage?=null
        try{
                for(label in labels.distinct()){
                    signal.throwIfCanceled()
                    // The native canonical name key admits at most 2048
                    // UTF-8 bytes; an overlong descriptive tag is not an alias.
                    if(label.isBlank()||p.utf8(label).size>2048)continue
                    val cached=NexusE08SourceAliasCache.get(catalog.sha,label)
                    val value=if(cached!=null)cached else {
                        val reader=opened?:openCatalog(catalog,signal).also{r->opened=r;signal.setOnCancelListener(r::cancel)}
                        val response=JSONObject(reader.request(JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog")
                            .put("mode","questionLookup").put("namespace",catalog.namespace).put("revision",catalog.revision)
                            .put("names",JSONArray(listOf(label))).toString()))
                        require(response.getString("canonicalAuthority")=="pinned-signed-K07"&&response.getString("namespace")==catalog.namespace&&
                            response.getString("revision")==catalog.revision&&response.getBoolean("complete")&&!response.optBoolean("canonicalWrite"))
                        val rows=response.getJSONArray("entries")
                        val unique=(0 until rows.length()).map(rows::getJSONObject).filter{it.optString("lifecycle")=="active"}
                            .distinctBy{it.optString("canonicalNamespace")+":"+it.optString("canonicalId")}.singleOrNull()
                        val canonical=unique?.let{entry->
                            val id=entry.getString("canonicalId");val family=entry.getString("canonicalNamespace")
                            val proof=if(family in setOf("CH","SE"))entry else if(family!="RT")
                                semanticTerm(reader,catalog,family,id,signal,signal::throwIfCanceled)else null
                            proof?.takeIf{it.optString("lifecycle")=="active"&&p.sha.matches(it.optString("entryDigest"))&&
                                (family in setOf("CH","SE")||it.optString("taxonomyScope") in setOf("subject","image"))}?.let{
                                JSONObject().put("id",id).put("family",family).put("entryDigest",it.getString("entryDigest"))
                                    .put("scope",if(family in setOf("CH","SE"))"identity"else it.getString("taxonomyScope")).apply{
                                        if(family=="CH"){
                                            val relation=it.optJSONArray("relationships")?:JSONArray()
                                            val series=(0 until relation.length()).map(relation::getJSONObject).filter{row->
                                                row.optString("role")=="primary-series"&&row.optJSONObject("target")?.optString("canonicalNamespace")=="SE"
                                            }.singleOrNull()?.getJSONObject("target")?.optString("canonicalId")
                                            if(!series.isNullOrBlank()){
                                                val reply=JSONObject(reader.request(JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog")
                                                    .put("mode","get").put("namespace",catalog.namespace).put("revision",catalog.revision)
                                                    .put("canonicalNamespace","SE").put("canonicalId",series).toString()))
                                                require(reply.getString("canonicalAuthority")=="pinned-signed-K07"&&reply.getString("revision")==catalog.revision&&reply.getBoolean("complete"))
                                                val entries=reply.getJSONArray("entries")
                                                entries.optJSONObject(0)?.takeIf{r->entries.length()==1&&r.optString("lifecycle")=="active"&&
                                                    r.optString("canonicalId")==series&&p.sha.matches(r.optString("entryDigest"))}?.let{r->
                                                    put("seriesId",series).put("seriesEntryDigest",r.getString("entryDigest"))
                                                }
                                            }
                                        }
                                    }
                            }
                        }?:JSONObject()
                        NexusE08SourceAliasCache.put(catalog.sha,label,canonical)
                        canonical
                    }
                    if(value.length()>0)mapped.put(label,value)
                }
        }finally{signal.setOnCancelListener(null);opened?.close()}
        signal.throwIfCanceled()
        require(currentCatalog()==catalog){"The signed K07 head changed during source alias resolution."}
        return JSONObject().put("taxonomy",JSONObject().put("namespace",catalog.namespace).put("revision",catalog.revision)
            .put("sha256",catalog.sha)).put("labels",mapped)
    }

    /** Resolve canonical semantic scope without a selected E08
     * interpretation: a whole-image statistical model is only useful for
     * a signed K07 illustration-wide term, never an identity or attribute. */
    internal data class OrdinarySemanticTerm(val name:String,val scope:String,val taxonomy:String)
    internal fun ordinarySemanticTerm(term:String,signal:CancellationSignal):OrdinarySemanticTerm?{
        val family=Regex("^[A-Z]{2}").find(term)?.value?:return null
        if(family in setOf("CH","SE","RT"))return null
        fun catalog():NexusPrivateReviewSource.Binding?{
            val indexed=NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding)
            val installed=knowledge.canonicalTaxonomyHeads(c,signal).map(knowledge::binding)
            return (installed.filter{a->indexed.none{it.namespace==a.namespace}}+indexed).singleOrNull()
        }
        val pin=catalog()?:return null
        val value=openCatalog(pin,signal).use{reader->
            semanticTerm(reader,pin,family,term,signal,signal::throwIfCanceled)?.takeIf{it.optString("lifecycle")=="active"
                &&p.sha.matches(it.optString("entryDigest"))}?.let{row->
                    val scope=row.optString("taxonomyScope");val name=row.optString("canonicalName")
                    if(scope in setOf("image","subject")&&name.isNotBlank())OrdinarySemanticTerm(name,scope,pin.sha)else null
                }
        }
        signal.throwIfCanceled()
        require(catalog()==pin)
        return value
    }
    internal fun ordinarySemanticScope(term:String,signal:CancellationSignal):String?=ordinarySemanticTerm(term,signal)?.scope

    /** Canonical name resolution stays independent of the raw numerical
     * bank, and never grants identity or a confirmed region classification. */
    internal fun ordinarySemanticNames(evidence:JSONObject,signal:CancellationSignal):JSONObject{
        val rows=evidence.optJSONArray("observations")?:return evidence
        if(rows.length()==0)return evidence
        fun catalog():NexusPrivateReviewSource.Binding?{
            val indexed=NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding)
            val installed=knowledge.canonicalTaxonomyHeads(c,signal).map(knowledge::binding)
            return (installed.filter{a->indexed.none{it.namespace==a.namespace}}+indexed).singleOrNull()
        }
        val pin=catalog()?:if(evidence.has("retrievalPage")||evidence.has("externalRetrievalPage"))error("Current signed K07 unavailable for semantic retrieval") else return evidence
        val names=hashMapOf<String,JSONObject>()
        openCatalog(pin,signal).use{reader->
            for(i in 0 until rows.length()){
                signal.throwIfCanceled()
                val term=rows.getJSONObject(i).getString("concept")
                if(term in names)continue
                val family=Regex("^[A-Z]{2}").find(term)?.value?:continue
                if(family in setOf("CH","SE","RT"))continue
                val current=semanticTerm(reader,pin,family,term,signal,signal::throwIfCanceled)?:continue
                val name=current.takeIf{it.optString("lifecycle")=="active"}?.optString("canonicalName")?.takeIf{it.isNotBlank()}?:continue
                names[term]=JSONObject().put("name",name).put("taxonomyScope",current.optString("taxonomyScope"))
                if(current.optString("taxonomyScope") in setOf("image","subject")&&p.sha.matches(current.optString("entryDigest")))
                    names.getValue(term).put("taxonomyPin",JSONObject().put("schema","nexus.signed-k07-${current.getString("taxonomyScope")}-term/1").put("namespace",pin.namespace)
                        .put("revision",pin.revision).put("sha256",pin.sha).put("entryDigest",current.getString("entryDigest"))
                        .put("term",term).put("family",family).put("name",name).put("scope",current.getString("taxonomyScope")).put("canonicalWrite",false))
            }
        }
        require(catalog()==pin)
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            names[row.getString("concept")]?.let{row.put("name",it.getString("name")).put("taxonomyScope",it.getString("taxonomyScope"));it.optJSONObject("taxonomyPin")?.let{pin->row.put("taxonomyPin",pin)}}
        }
        return evidence.put("taxonomyNameResolutionComplete",true).put("taxonomyNameHead",pin.sha)
    }

    /** A deliberate owner correction can read exact canonical K07
     * independently of a mature signed E08 continuation. This opens no
     * compute/write grant and invents no subject or identity. */
    private fun reviewedCatalog(expected:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        require(selection()==CoreOwnerArtworkAnalysis.Selection.Selected(expected))
        if(ordinaryCurrent(expected)){
            val indexed=NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding)
            val installed=knowledge.canonicalTaxonomyHeads(c,signal).map(knowledge::binding)
            return (installed.filter{a->indexed.none{it.namespace==a.namespace}}+indexed).single()
        }
        val selected=checkNotNull(store.coreRecognitionPin(c));val edition=store.retained(c,selected)
        require(!edition.candidate&&ref(edition.binding)==expected)
        store.ordinaryOpening(c,edition.binding,signal)
        return recognitionRows(edition.admission.trust.getJSONObject("trustedKeys"),signal).single{it.profile=="K07"}
    }

    fun reviewedField(expected:CoreOwnerArtworkAnalysis.Ref,term:String):CoreOwnerArtworkAnalysis.ReviewedField?=runCatching{
        val family=Regex("^[A-Z]{2}").find(term)?.value?:error("Invalid canonical field")
        require(family !in setOf("CH","SE","RT")&&term.matches(Regex("[A-Za-z][A-Za-z0-9._:-]*")))
        val signal=CancellationSignal()
        val catalog=reviewedCatalog(expected,signal)
        val row=checkNotNull(openCatalog(catalog,signal).use{reader->semanticTerm(reader,catalog,family,term,signal,signal::throwIfCanceled)})
        require(row.optString("lifecycle")=="active"&&row.optString("canonicalName").isNotBlank())
        val scope=row.getString("taxonomyScope")
        require(scope in setOf("subject","image"))
        require(reviewedCatalog(expected,signal)==catalog)
        CoreOwnerArtworkAnalysis.ReviewedField(term,row.getString("canonicalName"),scope,
            if(scope=="subject")termPin(catalog,row).toString() else JSONObject()
                .put("schema","nexus.signed-k07-image-term/1").put("namespace",catalog.namespace)
                .put("revision",catalog.revision).put("sha256",catalog.sha).put("entryDigest",row.getString("entryDigest"))
                .put("term",term).put("family",family).put("name",row.getString("canonicalName"))
                .put("scope","image").put("semanticDigest",NexusE08TaxonomyReviewScope.semanticDigest(row))
                .put("canonicalWrite",false).toString())
    }.getOrNull()

    fun reviewedRating(expected:CoreOwnerArtworkAnalysis.Ref,term:String):String?=runCatching{
        require(term.matches(Regex("RT[0-9]+")))
        val signal=CancellationSignal()
        val catalog=reviewedCatalog(expected,signal)
        val row=openCatalog(catalog,signal).use{reader->semanticTerm(reader,catalog,"RT",term,signal,signal::throwIfCanceled)}
        require(row!=null&&row.optString("lifecycle")=="active"&&row.optString("taxonomyScope")=="image")
        require(reviewedCatalog(expected,signal)==catalog)
        row.getString("canonicalName").takeIf{it.isNotBlank()}
    }.getOrNull()

    fun reviewedIdentities(expected:CoreOwnerArtworkAnalysis.Ref,values:List<String>):List<CoreOwnerArtworkAnalysis.CanonicalIdentity>?=runCatching{
        val signal=CancellationSignal()
        val catalog=reviewedCatalog(expected,signal)
        val result=openCatalog(catalog,signal).use{reader->
            fun entries(q:JSONObject):List<JSONObject>{
                val answer=JSONObject(reader.request(q.put("method","nativeQuery").put("operation","canonicalCatalog")
                    .put("namespace",catalog.namespace).put("revision",catalog.revision).toString()))
                require(answer.getString("canonicalAuthority")=="pinned-signed-K07"&&answer.getString("revision")==catalog.revision&&
                    answer.getString("namespace")==catalog.namespace&&answer.getBoolean("complete")&&!answer.optBoolean("ownerWrite")&&!answer.optBoolean("canonicalWrite"))
                val rows=answer.getJSONArray("entries")
                return (0 until rows.length()).map(rows::getJSONObject).filter{it.optString("lifecycle")=="active"}
            }
            fun entry(kind:String,id:String)=entries(JSONObject().put("mode","get").put("canonicalNamespace",kind).put("canonicalId",id))
                .singleOrNull()?.takeIf{it.optString("canonicalId")==id}
            values.map{value->
                val text=value.trim();require(text.isNotBlank())
                // Explicit canonical ID cannot be interpreted as an alias
                // of a different Character. Names/aliases must be unique.
                val character=if(text.matches(Regex("CH[0-9]+")))entry("CH",text) else
                    entries(JSONObject().put("mode","questionLookup").put("names",JSONArray(listOf(text)))
                        .put("families",JSONArray(listOf("CH")))).singleOrNull()?.takeIf{it.optString("canonicalNamespace")=="CH"}
                val row=checkNotNull(character)
                val id=row.getString("canonicalId");require(id.matches(Regex("CH[0-9]+")))
                val name=row.getString("canonicalName");require(name.isNotBlank())
                val relations=row.getJSONArray("relationships")
                val series=(0 until relations.length()).map(relations::getJSONObject)
                    .filter{it.optString("role")=="primary-series"&&it.optJSONObject("target")?.optString("canonicalNamespace")=="SE"}
                    .single().getJSONObject("target").getString("canonicalId")
                val seriesName=checkNotNull(entry("SE",series)).getString("canonicalName");require(seriesName.isNotBlank())
                CoreOwnerArtworkAnalysis.CanonicalIdentity(id,name,series,seriesName)
            }
        }
        require(reviewedCatalog(expected,signal)==catalog)
        result
    }.getOrNull()

    private fun <T> open(expected:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal,current:()->Unit,
                         block:(NativePackage,NexusPrivateReviewSource.Binding,Card,String,List<NexusPrivateReviewSource.Binding>)->T):T {
        val selected=checkNotNull(store.coreRecognitionPin(c))
        val edition=try{store.retained(c,selected)}catch(failure:Exception){
            signal.throwIfCanceled()
            // A first signed pack may not have been installed in the
            // ordinary identity slot yet. Preserve its existing recovery.
            checkNotNull(store.reopenSavedGeneralEdition(c,"E08",signal))
        }
        val pin=edition.binding
        require(!edition.candidate&&ref(pin)==expected)
        fun checkLive(){signal.throwIfCanceled();current();store.ordinaryOpening(c,pin,signal)}
        checkLive()
        val admission=edition.admission
        val source=store.file(c,pin)
        if(!NexusCoreProducerProof.matches(source,pin.bytes,pin.sha,signal,::checkLive){
            hash(source,signal,::checkLive)==pin.sha
        }){
            // A changed file is not recognition evidence. Reuse the
            // authenticated recovery path and let the next pass select
            // the actual recovered producer, never silently relabel a job.
            store.reopenSavedGeneralEdition(c,"E08",signal)
            error("The retained E08 producer changed; reopen recognition")
        }
        val options=p.copy(admission.trust).put("compute",true).put("edit",false).put("revision",pin.revision)
        // Do not add a trust root just because a file was found in the library.
        // The native runtime verifies each actual owner-signed context policy.
        val roots=admission.trust.getJSONObject("trustedKeys")
        val rows=recognitionRows(roots,signal)
        attachCharacterTrust(options,rows)
        val deps=JSONArray()
        for(row in rows){
            checkLive()
            val file=if(row.kind=="knowledge")knowledge.file(c,row)else {
                val receipt=NexusK07Transfer.resolve(c,row.namespace,row.sha)
                require(NexusFirstFiles.binding(receipt)==row)
                if(receipt.optBoolean("workingK07"))NexusK07Transfer.working(c,receipt,signal)
                else NexusPrivateReviewSource.file(c,row)
            }
            deps.put(JSONObject().put("path",file.path).put("revision",row.revision))
        }
        val rosterDigest=rosterDigest(rows)
        options.put("dependencies",deps)
        // The native K07 postings cache was previously unavailable on this
        // ordinary Core path. Grant only the app-owned disposable directory;
        // every source lease and recognition decision remains native.
        val projection=File(c.cacheDir.canonicalFile,"asterion-disposable-projections")
        if(projection.isDirectory||projection.mkdirs()){
            val quota=runCatching{
                val manager=checkNotNull(c.getSystemService(android.os.storage.StorageManager::class.java))
                manager.getCacheQuotaBytes(manager.getUuidForPath(projection))
            }.getOrElse{NexusPhoneBudget.spendable(projection)}
            val available=minOf(quota,NexusPhoneBudget.spendable(projection)).coerceAtLeast(0L)
            if(available>0&&projection.canonicalFile==projection)options.put("projectionCache",
                JSONObject().put("directory",projection.path).put("maximumBytes",available))
        }
        val project=UUID.nameUUIDFromBytes("nexus-core-native-recognition".toByteArray()).toString()
        options.put("taskRuntime",NexusNativeTaskOptions.durable(c,pin.revision,admission,project)
            .put("recoverableSubmissions",true))
        NexusNativeHost.initialize(c)
        NexusNativeHost.configureTrustedCompute(c,options,admission)
        checkLive()
        return NativePackage.openEmbedded(source,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                val cap=JSONObject(native.request("""{"method":"capabilities"}"""))
                require(cap.getString("authority")=="Authorized"&&cap.getBoolean("compute")&&cap.getBoolean("tasks")&&!cap.getBoolean("edit"))
                val declared=card(native,edition)
                val card=declared.copy(maximum=minOf(declared.maximum,admission.resources.getLong("read_bytes")))
                // Prepare uses the same native automatic binding as start.
                // Missing or ambiguous signed K07 cooperation fails here,
                // before Core stages an image.
                val prepared=JSONObject(native.request(taskRequest(pin,card,"prepare").toString()))
                val selectedTaxonomy=rows.single{it.profile=="K07"}
                require(prepared.getString("schema")=="asterion.automatic-recognition-preparation/1"&&
                    !prepared.getBoolean("canonicalPublication")&&prepared.getString("namespace")==pin.namespace&&
                    prepared.getString("revision")==pin.revision&&prepared.getJSONObject("taxonomy").getString("namespace")==selectedTaxonomy.namespace&&
                    prepared.getJSONObject("taxonomy").getString("revision")==selectedTaxonomy.revision)
                checkLive()
                block(native,pin,card.copy(reviewedConceptInput=prepared.optBoolean("reviewedConceptInput")),rosterDigest,rows).also{checkLive()}
            } finally { signal.setOnCancelListener(null) }
        }
    }

    /** The initial signed visual observer is not an acquired automatic
     * semantic continuation. Determine that fact from its actual verified
     * export table, not from its name, parameter count or selection pin. */
    fun hasAcquiredContinuation(signal:CancellationSignal):Boolean{
        val selected=store.coreRecognitionPin(c)?:return false
        val edition=try{store.retained(c,selected)}catch(failure:Exception){
            signal.throwIfCanceled()
            checkNotNull(store.reopenSavedGeneralEdition(c,"E08",signal))
        }
        val pin=edition.binding;require(!edition.candidate&&pin==selected)
        val source=store.file(c,pin)
        val live=store.ordinaryOpening(c,pin,signal)
        val options=p.copy(edition.admission.trust).put("revision",pin.revision).put("compute",false).put("edit",false)
            .put("preservedBaselineSha256",pin.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,edition.admission)
        NexusNativeHost.initialize(c)
        return NativePackage.openEmbedded(source,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                val cap=JSONObject(native.request("""{"method":"capabilities"}"""))
                require(cap.getString("authority")=="Authorized"&&cap.getString("profile")=="E08"&&
                    cap.getString("namespace")==pin.namespace&&cap.getString("revision")==pin.revision)
                val metadata=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                    .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",edition.manifest).toString()))
                require(metadata.getBoolean("complete")&&metadata.getString("profile")=="E08"&&
                    store.ordinaryOpening(c,pin,signal)==live)
                metadata.getJSONObject("exports").keys().asSequence().any{it.startsWith("identify/task/")}
            }finally{signal.setOnCancelListener(null)}
        }
    }

    fun verify(ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal,current:()->Unit):Long =
        if(ordinaryCurrent(ref)){
            signal.throwIfCanceled();current()
            NexusPhoneBudget.spendable(c.cacheDir).also{require(it>0&&ordinaryCurrent(ref))}
        }else open(ref,signal,current){_,_,card,_,_->card.maximum}

    fun trainReviewed(ref:CoreOwnerArtworkAnalysis.Ref,examples:String,signal:CancellationSignal,current:()->Unit):JSONObject =
        open(ref,signal,current){native,pin,_,_,rows->
            val snapshot=admissibleConcepts(rows,reviewSnapshot(examples),signal,current)
            NexusE08ConceptEvidence.fitSnapshot(native,pin.revision,ref.edition,snapshot,retryPendingIdentityMetric=true)
        }

    /** Obtain the actual page-complete invariant groups of an ambiguous
     * E08 result. The host cannot select an alternative or claim that the
     * whole image is understood. Existing signed recognition outputs work
     * without rerunning the original or changing their calibration. */
    private fun invariantPartitions(native:NativePackage,pin:NexusPrivateReviewSource.Binding,id:String,
                                    original:JSONObject,signal:CancellationSignal,current:()->Unit):JSONObject {
        signal.throwIfCanceled();current()
        val result=JSONObject(native.request(JSONObject().put("method","viewRecognitionEvidence")
            .put("operation","partitionConsensus").put("namespace",pin.namespace).put("expected",pin.revision).put("revision",pin.revision)
            .put("object",id).toString()))
        signal.throwIfCanceled();current()
        val selection=result.getJSONObject("selection")
        require(result.getString("schema")=="asterion.recognition-partition-consensus/1"&&
            selection.getString("object")==id&&selection.getString("namespace")==pin.namespace&&
            selection.getString("revision")==pin.revision&&p.same(result.getJSONObject("source"),original)&&
            result.getBoolean("complete")&&!result.getBoolean("canonicalWrite")&&!result.getBoolean("wholeImageAuthority")&&
            result.getLong("readings")>0&&result.getLong("alternatives")>=result.getLong("readings"))
        val groups=result.getJSONArray("groups");val decisions=result.getJSONArray("identifications")
        require(groups.length()==decisions.length())
        val seen=hashSetOf<String>();val regions=hashSetOf<Int>()
        for(i in 0 until groups.length()){
            val group=groups.getJSONObject(i);val decision=decisions.getJSONObject(i)
            val groupId=group.getString("identity")
            require(groupId.isNotBlank()&&seen.add(groupId)&&groupId==decision.getString("subject")&&
                p.same(group.getJSONObject("source"),original)&&!group.getBoolean("canonicalWrite")&&!decision.getBoolean("canonical_write"))
            val observed=group.getJSONArray("regions")
            require(observed.length()>0)
            for(j in 0 until observed.length())require(observed.getInt(j)>=0&&regions.add(observed.getInt(j)))
        }
        return result
    }

    /** The source inference and all exact original measurements already
     * exist in the completed task. Recover the very same learned features
     * without opening, downloading, decoding or rerunning the image. */
    private fun retainedFeatures(native:NativePackage,pin:NexusPrivateReviewSource.Binding,id:String,state:String,
                                 sha:String,signal:CancellationSignal,current:()->Unit,
                                 selectedGroups:JSONArray?=null,onGroups:((JSONArray)->Unit)?=null):JSONObject {
        val features=query(native,pin,id,"/payload/observations/features") as JSONObject
        val groups=selectedGroups?:if(state=="grounded-interpretation")query(native,pin,id,"/payload/subjects") as JSONArray else JSONArray()
        onGroups?.invoke(groups)
        val measurements=JSONArray()
        for(region in 0 until features.getJSONArray("shape").getInt(1)){
            val root="/payload/measurements/measurements/$region"
            val local=JSONObject()
            for(field in listOf("color","shape","texture")){
                try{query(native,pin,id,"$root/$field")?.let{local.put(field,it)}}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();current()}
            }
            measurements.put(local)
        }
        val learned=NexusE08ConceptEvidence.project(native,pin.revision,features,groups,signal,measurements)
        val allowed=try{
            NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            true
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();current();false}
        // Preserve actual local native embeddings before aggregation into
        // subject/image means. Ordinary unlabeled Library originals can
        // now contribute an independent visual vocabulary, without needing
        // a reviewed aperture or a separately signed annotation. Keep this
        // compact directional encoding with the immutable observation.
        if(allowed)try{
            learned.put("ordinaryRegions",NexusOrdinaryE08Motifs.project(native,pin.revision,features))
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();current()}
        return learned.put("learningAllowed",allowed)
    }

    /** A single ordinary study session reuses the already completed native
     * perception task for legacy receipts. No new import, original decode,
     * inference, semantic annotation or preference determination. */
    fun <T> ordinaryMotifSession(ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal,current:()->Unit,
        block:(NativePackage,String,(String,JSONObject)->JSONObject?)->T):T=
        open(ref,signal,current){native,pin,_,_,_->
            fun replay(proof:String,evidence:JSONObject):JSONObject?{
                current()
                require(p.digest(evidence)==proof&&evidence.optString("schema")=="nexus.core-native-recognition/1")
                val original=evidence.getJSONObject("original");val task=evidence.getString("task");val id=evidence.getString("object")
                val result=try{JSONObject(native.request(JSONObject().put("method","derivativeTask").put("operation","result")
                    .put("task",task).toString()))}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(failure:Exception){
                    signal.throwIfCanceled();current()
                    if(failure.message?.contains("E_UNAVAILABLE")==true)return null
                    throw failure
                }
                val witness=NexusNativeRecognitionReview.witness(result,task,pin.namespace,pin.revision)
                require(p.same(witness,evidence.getJSONObject("checkpoint")))
                val outputs=result.getJSONArray("outputs")
                require((0 until outputs.length()).map(outputs::getJSONObject).count{
                    it.optString("namespace")==pin.namespace&&it.optString("revision")==pin.revision&&it.opt("outputView")==false&&it.optString("object")==id
                }==1)
                require(query(native,pin,id,"/payload/role")=="executable.results"&&query(native,pin,id,"/payload/canonical_write")==false&&
                    query(native,pin,id,"/payload/traversalComplete")==true&&p.same(query(native,pin,id,"/payload/source") as JSONObject,original))
                val raster=query(native,pin,id,"/payload/measurements/decodedRasterWitness") as? JSONObject
                val sha=original.getString("sha256")
                require(checkNotNull(com.ailm.android.runtime.CoreE08RasterWitness.key(raster,sha))==
                    com.ailm.android.runtime.CoreE08RasterWitness.key(evidence.optJSONObject("decodedRasterWitness"),sha))
                current()
                return NexusOrdinaryE08Motifs.project(native,pin.revision,query(native,pin,id,"/payload/observations/features") as JSONObject)
            }
            block(native,pin.revision,::replay).also{current()}
        }

    /** Reopen exact retained native recognition custody without refitting or
     * executing E08 again. Owner taxonomy observations can reuse this witness. */
    fun verifyTaxonomyStudySource(ref:CoreOwnerArtworkAnalysis.Ref,proof:String,evidence:JSONObject,
                                  signal:CancellationSignal,current:()->Unit):JSONObject =
        verifyRetainedStudySource(ref,proof,evidence,null,null,signal,current)

    /** Local term construction additionally needs the owner's exact family
     * scope. Unknown-identity cohorts do not have a family or sole-subject
     * correction and must retain the original independent source witness. */
    fun verifyTaxonomyFamilyStudySource(ref:CoreOwnerArtworkAnalysis.Ref,proof:String,evidence:JSONObject,
                                        family:String,scope:String,signal:CancellationSignal,current:()->Unit):JSONObject =
        verifyRetainedStudySource(ref,proof,evidence,family,scope,signal,current)

    private fun verifyRetainedStudySource(ref:CoreOwnerArtworkAnalysis.Ref,proof:String,evidence:JSONObject,
                                        family:String?,scope:String?,signal:CancellationSignal,current:()->Unit):JSONObject =
        open(ref,signal,current){native,pin,_,_,rows->
            require(p.digest(evidence)==proof&&evidence.getString("schema")=="nexus.core-native-recognition/1")
            val original=evidence.getJSONObject("original")
            require(p.sha.matches(original.getString("sha256"))&&original.getLong("size")>0)
            val task=evidence.getString("task");val id=evidence.getString("object")
            val result=JSONObject(native.request(JSONObject().put("method","derivativeTask").put("operation","result")
                .put("task",task).toString()))
            val witness=NexusNativeRecognitionReview.witness(result,task,pin.namespace,pin.revision)
            require(p.same(witness,evidence.getJSONObject("checkpoint")))
            val outputs=result.getJSONArray("outputs")
            require((0 until outputs.length()).map(outputs::getJSONObject).count{
                it.optString("namespace")==pin.namespace&&it.optString("revision")==pin.revision&&
                    it.opt("outputView")==false&&it.optString("object")==id
            }==1)
            require(query(native,pin,id,"/payload/role")=="executable.results"&&query(native,pin,id,"/payload/canonical_write")==false&&
                query(native,pin,id,"/payload/traversalComplete")==true&&p.same(query(native,pin,id,"/payload/source") as JSONObject,original))
            val raster=query(native,pin,id,"/payload/measurements/decodedRasterWitness") as? JSONObject
            val key=checkNotNull(com.ailm.android.runtime.CoreE08RasterWitness.key(raster,original.getString("sha256")))
            require(key==com.ailm.android.runtime.CoreE08RasterWitness.key(evidence.optJSONObject("decodedRasterWitness"),original.getString("sha256")))
            val retained=JSONObject().put("source",original).put("proof",proof).put("nativeCheckpoint",witness)
                .put("producer",pin.namespace).put("producerRevision",pin.revision).put("producerSha256",pin.sha)
                .put("object",id).put("raster",key)
            if(family==null||scope==null){
                require(family==null&&scope==null)
                if(evidence.has("openSetStudy")||NexusUnknownSubjectDiscovery.candidateUnknown(evidence)){
                    require(query(native,pin,id,"/payload/interpretationState")=="grounded-interpretation")
                    val taxonomy=query(native,pin,id,"/payload/taxonomy") as JSONObject
                    val subjects=query(native,pin,id,"/payload/identifications") as JSONArray
                    require(p.same(taxonomy,evidence.getJSONObject("taxonomy"))&&p.canonical(subjects)==p.canonical(evidence.getJSONArray("subjects")))
                    val observedStudy=noKnownMatchStudy(native,pin,id,subjects,taxonomy,rows)
                    evidence.optJSONObject("openSetStudy")?.let{study->require(observedStudy?.let{p.same(it,study)}==true)}
                    observedStudy?.let{retained.put("openSetStudy",it)}
                }
                current();return@open retained
            }
            val state=query(native,pin,id,"/payload/interpretationState") as String
            val taxonomy=query(native,pin,id,"/payload/taxonomy") as JSONObject
            require(state==evidence.getString("interpretation")&&p.same(taxonomy,evidence.getJSONObject("taxonomy")))
            val subjects=query(native,pin,id,"/payload/identifications") as JSONArray
            val scene=query(native,pin,id,"/payload/scene") as? JSONObject
            if(state=="grounded-interpretation")require(p.canonical(subjects)==p.canonical(evidence.getJSONArray("subjects")))
            val context=checkNotNull(NexusObservedTaxonomyWitness.project(scope,family,original,taxonomy,state,subjects,scene)){
                "Owner correction has no exact retained native observation scope"
            }
            // The new local term may have no native family value at all.
            // Supply genuine measured color/shape/texture from the exact
            // sole-subject regions as contextual data, not a local semantic
            // segmentation or proof of the new owner's label.
            if(scope=="subject"){
                val groups=query(native,pin,id,"/payload/subjects") as JSONArray
                require(groups.length()==1&&groups.getJSONObject(0).getString("identity")==subjects.getJSONObject(0).getString("subject"))
                val regions=groups.getJSONObject(0).getJSONArray("regions")
                val measures=JSONArray();val seen=hashSetOf<Int>()
                for(i in 0 until regions.length()){
                    signal.throwIfCanceled();current()
                    val region=regions.getInt(i);require(region>=0&&seen.add(region))
                    val root="/payload/measurements/measurements/$region"
                    val source=try{query(native,pin,id,"$root/source") as? JSONObject}
                    catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled();current();null}?:continue
                    if(source.optString("sha256")!=original.getString("sha256"))continue
                    val observation=JSONObject()
                    for(field in listOf("color","shape","texture"))try{
                        query(native,pin,id,"$root/$field")?.let{observation.put(field,it)}
                    }catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled();current()}
                    if(observation.length()>0)measures.put(JSONObject().put("region",region).put("source",source)
                        .put("scope","whole-retained-region-context").put("actualMeasurements",observation)
                        .put("attributeLocal",false).put("semanticGroundTruth",false))
                }
                context.put("wholeSubjectRegionMeasures",measures)
            }
            current()
            retained.put("nativeFamilyContext",context)
        }

    fun recoverLearning(ref:CoreOwnerArtworkAnalysis.Ref,retained:CoreOwnerArtworkAnalysis.RetainedLearning,
                        signal:CancellationSignal,current:()->Unit):String? =
        open(ref,signal,current){native,pin,_,_,_->
            val evidence=JSONObject(retained.evidence)
            require(p.digest(evidence)==retained.proof&&evidence.getString("schema")=="nexus.core-native-recognition/1")
            val original=evidence.getJSONObject("original");val sha=original.getString("sha256")
            require(p.sha.matches(sha)&&original.getLong("size")>0)
            val task=evidence.getString("task");val id=evidence.getString("object")
            signal.throwIfCanceled();current()
            val result=try{JSONObject(native.request(JSONObject().put("method","derivativeTask").put("operation","result")
                .put("task",task).toString()))}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(failure:Exception){
                signal.throwIfCanceled();current()
                if(failure.message?.contains("E_UNAVAILABLE")==true)return@open null
                throw failure
            }
            val witness=NexusNativeRecognitionReview.witness(result,task,pin.namespace,pin.revision)
            require(p.same(witness,evidence.getJSONObject("checkpoint")))
            val outputs=result.getJSONArray("outputs")
            require((0 until outputs.length()).map{outputs.getJSONObject(it)}.count{
                it.optString("namespace")==pin.namespace&&it.optString("revision")==pin.revision&&
                    it.opt("outputView")==false&&it.optString("object")==id
            }==1)
            require(query(native,pin,id,"/payload/role")=="executable.results"&&query(native,pin,id,"/payload/canonical_write")==false&&
                query(native,pin,id,"/payload/traversalComplete")==true)
            val observed=query(native,pin,id,"/payload/source") as JSONObject
            require(p.same(observed,original))
            val state=query(native,pin,id,"/payload/interpretationState") as String
            require(state==evidence.getString("interpretation"))
            val learned=retainedFeatures(native,pin,id,state,sha,signal,current)
            current()
            JSONObject().put("schema","nexus.e08-retained-feature-recovery/1").put("priorProof",retained.proof)
                .put("sourceSha256",sha).put("task",task).put("object",id).put("checkpoint",witness)
                .put("features",learned).put("canonicalWrite",false).toString()
        }

    fun ordinaryRasterAdmission(ref:CoreOwnerArtworkAnalysis.Ref,file:File,signal:CancellationSignal,
                                current:()->Unit):CoreOwnerArtworkAnalysis.OrdinaryRasterAdmission? {
        if(!ordinaryCurrent(ref))return null
        signal.throwIfCanceled();current()
        val actual=try{NexusE08VisualSamples.inspect(file,signal).mime}
            catch(_:NexusE08VisualSamples.Unsupported){null}
        current();require(ordinaryCurrent(ref))
        return CoreOwnerArtworkAnalysis.OrdinaryRasterAdmission(actual)
    }

    fun analyze(ref:CoreOwnerArtworkAnalysis.Ref,original:CoreOwnerArtworkAnalysis.Original,
                signal:CancellationSignal,current:()->Unit):CoreOwnerArtworkAnalysis.Result {
        if(ordinaryCurrent(ref)){
            signal.throwIfCanceled();current()
            val exact=checkNotNull(NexusRawOrdinaryE08Motifs.semanticQuery(c,original.file,original.sha,original.bytes,signal,ref,original.analysisImageId))
            try{ordinarySemanticNames(exact,signal)}catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(failure:Exception){signal.throwIfCanceled();if(exact.has("retrievalPage"))throw failure}
            require(exact.getString("source")==original.sha&&exact.opt("canonicalWrite")==false)
            val evidence=JSONObject().put("schema","nexus.core-native-recognition/1")
                .put("ordinaryWeakSemanticOnly",true).put("interpretation",
                    if(exact.optLong("testedModels")>0)"ordinary-held-qualified-local-candidates" else "ordinary-unqualified-appearance-candidates")
                .put("original",JSONObject().put("sha256",original.sha).put("size",original.bytes).put("mime",original.mime))
                .put("recognitionRosterDigest",checkNotNull(NexusRawOrdinaryE08Motifs.semanticRoster(c,ref)))
                .put("recognitionReviewDigest",original.reviewedConceptSnapshot?.reviewDigest.orEmpty())
                .put("subjects",JSONArray()).put("ordinarySemanticCandidates",exact)
                .put("canonicalWrite",false).put("automaticFilingAuthority",false)
            // Independently annotated raw region study can both train and
            // produce tentative localized candidates without relying on a
            // previously qualified signed recognition task.
            if(exact.optBoolean("retrievalComplete"))try{
                NexusGroundedOpenConcepts.query(c,original.file,original.sha,original.bytes,ref,signal,current)
                    ?.let{evidence.put("groundedOpenConcepts",it)}
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();current()}
            signal.throwIfCanceled();current();require(ordinaryCurrent(ref))
            return CoreOwnerArtworkAnalysis.Result(ref.edition,original.sha,p.digest(evidence),emptyList(),null,true,evidence.toString(),null)
        }
        // Acquire the ordinary raw proposal before opening the signed
        // E08 task, so both native models never compete for resident memory.
        // Its actual bounds can then be checked against the signed task's
        // original-coordinate support during that same existing opening.
        val ordinarySemantic=try{
            NexusRawOrdinaryE08Motifs.semanticQuery(c,original.file,original.sha,original.bytes,signal,analysisImageId=original.analysisImageId)?.also{
                try{ordinarySemanticNames(it,signal)}catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(failure:Exception){signal.throwIfCanceled();current();if(it.has("retrievalPage"))throw failure}
            }
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(failure:Exception){signal.throwIfCanceled();current();if(original.analysisImageId!=null)throw failure;null}
        current()
        var localTaxonomy:NexusPrivateReviewSource.Binding?=null
        val base=open(ref,signal,current){native,pin,card,roster,rows->
            localTaxonomy=rows.single{it.profile=="K07"}
            fun invoke(q:JSONObject):JSONObject {signal.throwIfCanceled();current();return JSONObject(native.request(q.toString()))}
            // The new signed E08 task consumes the exact learned numerical
            // concept state before K07 shortlist traversal. Older editions
            // remain usable and retain their original request contract.
            val scopedConcepts=try{
                (original.reviewedConceptSnapshot?:original.reviewedConceptExamples?.let(::reviewSnapshot))?.let{admissibleConcepts(rows,it,signal,current)}
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();current();null}
            val conceptModel=if(card.reviewedConceptInput)try{
                scopedConcepts?.let{NexusE08ConceptEvidence.fitSnapshot(native,pin.revision,ref.edition,it)}
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();current();null}
            else null
            val key=p.digest((listOf(pin.sha,pin.revision,roster,original.sha,original.bytes.toString(),original.mime)+
                listOfNotNull(conceptModel?.let(p::digest))).joinToString("\u0000"))
            val submission=JSONObject().put("key",key).put("recipeDigest",key)
            val found=invoke(JSONObject().put("method","derivativeTask").put("operation","lookupSubmission").put("submission",submission))
            val started=if(found.getBoolean("found"))found else {
                val file=NexusCoreAnalysisNative.exactOriginalFile(c.cacheDir,original.file,original.bytes)
                val imported=invoke(JSONObject().put("method","nativeImport").put("path",file.path)
                    .put("filename","original").put("purpose","Core exact library original").put("mime",original.mime)
                    .put("expectedBytes",original.bytes).put("expectedSha256",original.sha).put("maximumBytes",card.maximum))
                require(imported.getString("state")=="observed_input"&&imported.getString("sha256")==original.sha&&imported.getLong("size")==original.bytes)
                val seed=JSONArray((0 until 32).map{key.substring(it*2,it*2+2).toInt(16)})
                invoke(taskRequest(pin,card,"start").put("submission",submission).put("submissionPrefixDigest",roster)
                    .put("inputs",JSONObject().put("seed",seed).put("nativeInputs",JSONObject().put("source",JSONArray().put(imported)))
                        .also{if(conceptModel!=null)it.put("reviewConceptModel",conceptModel)}))
            }
            require(started.getBoolean("found")&&started.getString("prefixDigest")==roster)
            val task=NexusNativeProductionContinuation.state(started)
            fun taskOp(operation:String)=invoke(JSONObject().put("method","derivativeTask").put("operation",operation).put("task",task.id))
            while(true){
                val outcome=NexusNativeProductionContinuation.run(task.id,task.spec,false,{!signal.isCanceled},::taskOp){current();!signal.isCanceled}
                if(outcome.end==NexusNativeContinuation.End.CONTINUE)continue
                require(outcome.end==NexusNativeContinuation.End.BOUNDARY&&NexusNativeProductionContinuation.state(outcome.receipt).status=="completed"){
                    "Native Identification is retained but has not completed."
                }
                break
            }
            val result=taskOp("result")
            val checkpoint=NexusNativeRecognitionReview.witness(result,task.id,pin.namespace,pin.revision)
            val outputs=result.getJSONArray("outputs")
            val id=(0 until outputs.length()).map{outputs.getJSONObject(it)}.filter{
                it.optString("namespace")==pin.namespace&&it.optString("revision")==pin.revision&&it.opt("outputView")==false
            }.map{it.getString("object")}.single{query(native,pin,it,"/payload/role")=="executable.results"}
            val observed=query(native,pin,id,"/payload/source") as JSONObject
            require(observed.getString("sha256")==original.sha&&observed.getLong("size")==original.bytes)
            require(query(native,pin,id,"/payload/canonical_write")==false&&query(native,pin,id,"/payload/traversalComplete")==true)
            val primarySubjects=query(native,pin,id,"/payload/identifications") as JSONArray
            val scene=query(native,pin,id,"/payload/scene")
            val state=query(native,pin,id,"/payload/interpretationState") as String
            val taxonomy=query(native,pin,id,"/payload/taxonomy") as JSONObject
            var consensusHold:String?=null
            val invariant=if(state=="ambiguous-interpretation")try{
                invariantPartitions(native,pin,id,observed,signal,current)
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(failure:Exception){signal.throwIfCanceled();current();consensusHold=failure.javaClass.simpleName;null}
            else null
            val invariantGroups=invariant?.getJSONArray("groups")
            val subjects=invariant?.getJSONArray("identifications")?:primarySubjects
            val evidence=JSONObject().put("schema","nexus.core-native-recognition/1").put("task",task.id)
                .put("spec",task.spec).put("checkpoint",checkpoint).put("object",id).put("original",observed)
                .put("taxonomy",taxonomy).put("interpretation",state).put("subjects",subjects)
                .put("recognitionRosterDigest",roster)
                .put("recognitionCharacterRosterDigest",rosterDigest(rows.filter{it.profile=="K01"}))
                .put("recognitionReviewDigest",original.reviewedConceptSnapshot?.reviewDigest.orEmpty())
                .put("scene",scene?:JSONObject.NULL)
            // The owned executable returns pairwise candidate compatibility,
            // not a catalogue identity posterior. Retain the actual independent
            // calibration witness for precise Review, without a new cutoff.
            val decisionCalibrations=try{query(native,pin,id,"/payload/calibrations") as? JSONObject}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();current();null}
            decisionCalibrations?.optJSONObject("identity_calibration")?.takeIf{rule->
                rule.optBoolean("independent")&&rule.optString("revision").isNotBlank()&&rule.has("evidence")&&!rule.isNull("evidence")
            }?.let{rule->evidence.put("identityCalibrationReview",JSONObject()
                .put("schema","nexus.e08-independent-pairwise-calibration-review/1")
                .put("source",original.sha).put("revision",rule.getString("revision"))
                .put("evidence",p.digest(rule)).put("independent",true)
                .put("scoreScope","binary-pairwise-candidate-compatibility").put("catalogPosteriorAvailable",false))}
            consensusHold?.let{evidence.put("partitionConsensusHold",it)}
            invariant?.let{actual->
                // Store exact group identifiers and region addresses, not another
                // copy of the large mask or a whole-image completion claim.
                val stableGroups=checkNotNull(invariantGroups)
                evidence.put("invariantPartitionGroups",JSONObject().put("schema",actual.getString("schema"))
                    .put("complete",true).put("readings",actual.getLong("readings"))
                    .put("alternatives",actual.getLong("alternatives")).put("wholeImageAuthority",false)
                    .put("groups",JSONArray((0 until stableGroups.length()).map{i->
                        val group=stableGroups.getJSONObject(i)
                        JSONObject().put("identity",group.getString("identity")).put("regions",group.getJSONArray("regions"))
                    })))
            }
            val rasterWitness=try{query(native,pin,id,"/payload/measurements/decodedRasterWitness") as? JSONObject}
                catch(cancel:android.os.OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();current();null}
            if(com.ailm.android.runtime.CoreE08RasterWitness.key(rasterWitness,original.sha)!=null)evidence.put("decodedRasterWitness",rasterWitness)
            // The very same signed native E08 graph supplies region-local
            // embeddings. Retain them only for the exact original/producer.
            run {
                try {
                    var retainedProposals=emptyMap<Int,JSONArray>()
                    val projected=retainedFeatures(native,pin,id,state,original.sha,signal,current,invariantGroups){groups->
                        if(conceptModel!=null&&state=="grounded-interpretation")retainedProposals=NexusE08RetainedProposalReuse.singletons(groups,original.sha)
                    }
                    // An invariant subset is not the population of *all*
                    // subjects. Retain its exact useful aperture features
                    // separately so eventual complete observations can still
                    // acquire the correct subject population moments.
                    val learned=if(invariantGroups!=null){
                        evidence.put("invariantPartitionFeatures",JSONObject()
                            .put("groupCount",projected.getInt("groupCount"))
                            .put("subjects",projected.getJSONArray("subjects"))
                            .put("learningAllowed",projected.getBoolean("learningAllowed"))
                            .put("wholeImageAuthority",false))
                        projected.put("groupCount",0).put("subjects",JSONArray())
                    }else projected
                    evidence.put("learnedFeatures",learned)
                    // Query acquired ordinary motifs on this exact staged
                    // view before releasing the already open E08 session.
                    // This never lowers existing recognition thresholds or
                    // writes a canonical family/identity.
                    learned.optJSONObject("ordinaryRegions")?.let{projection->
                        try{NexusOrdinaryE08Motifs.suggest(c,native,pin.revision,ref,original.sha,original.bytes,rasterWitness,projection,signal,evidence)
                            ?.let{ordinary->
                                evidence.put("ordinaryVisualMotifs",ordinary)
                                val candidateTaxonomy=rows.single{it.profile=="K07"}
                                val candidates=ordinaryIdentityCandidates(candidateTaxonomy,ordinary,signal,current)
                                if(candidates.length()>0)evidence.put("ordinaryIdentityCandidates",JSONObject()
                                    .put("schema","nexus.e08-ordinary-identity-candidates/1").put("source",original.sha)
                                    .put("taxonomy",JSONObject().put("namespace",candidateTaxonomy.namespace).put("revision",candidateTaxonomy.revision).put("sha256",candidateTaxonomy.sha))
                                    .put("candidates",candidates).put("scope","whole-original-review-retrieval")
                                    .put("candidateScanComplete",false).put("encoderHeldUnseenEstablished",false)
                                    .put("confidenceCalibrated",false).put("subjectIdentityEstablished",false)
                                    .put("canonicalWrite",false).put("automaticFilingAuthority",false))
                            }}
                        catch(cancel:android.os.OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();current()}
                    }
                    if(scopedConcepts!=null){
                        val proposals=NexusE08ConceptEvidence.proposals(native,pin.revision,ref.edition,original.sha,null,
                            learned,signal,conceptModel,retainedProposals,scopedConcepts)
                        evidence.put("learnedConceptProposals",activeConceptProposals(rows,proposals,signal,current))
                    }
                }catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(failure:Exception){signal.throwIfCanceled();current();evidence.put("conceptLearningHold",failure.javaClass.simpleName)}
            }
            val recognized=if(state=="grounded-interpretation"||invariantGroups!=null)try{
                recognizedSubjects(native,pin,id,subjects,taxonomy,rows,signal,current,invariantGroups,decisionCalibrations)
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(failure:Exception){signal.throwIfCanceled();current();evidence.put("seriesMembershipHold",failure.javaClass.simpleName);emptyList()}
            else emptyList()
            evidence.put("acceptedSeriesSubjects",JSONArray(recognized.map{(index,subject)->
                JSONObject().put("subjectIndex",index).put("identity",subject.identity).put("name",subject.name)
                    .put("series",subject.seriesName).put("seriesCode",subject.seriesCode).put("prominence",subject.prominence)
                    .put("knowledge",JSONObject().put("namespace",subject.knowledge.namespace).put("revision",subject.knowledge.revision).put("sha",subject.knowledge.sha))
            }))
            // Context only prioritizes an already compared K01 candidate;
            // it cannot alter native identity, knownness, partition or route.
            if(recognized.isNotEmpty()&&state=="grounded-interpretation")try{
                NexusSceneIdentityContext.suggest(c,ref,evidence,signal,current){candidate->
                    val link=candidate.optJSONObject("character")
                    link!=null&&rows.any{it.profile=="K01"&&it.namespace==link.optString("namespace")&&it.revision==link.optString("revision")}
                }?.let{evidence.put("sceneIdentityContext",it)}
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();current()}
            if(state=="grounded-interpretation")try{
                noKnownMatchStudy(native,pin,id,subjects,taxonomy,rows,decisionCalibrations)?.let{evidence.put("openSetStudy",it)}
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(failure:Exception){signal.throwIfCanceled();current();evidence.put("openSetStudyHold",failure.javaClass.simpleName)}
            // Exact retained Download attribution is a source-level lead
            // against live signed K07, never a visual identity or a local tag.
            val publication=try{publisherCandidate(rows.single{it.profile=="K07"},original.sha,original.bytes,signal,current)}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();current();null}
            publication?.let{evidence.put("publicationIdentityCandidate",it)}
            try{acquiredCosplayerCandidate(original.sha,original.bytes,signal,current)?.let{
                evidence.put("publicationCosplayerCandidate",it)
            }}catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();current()}
            val route=if(state=="grounded-interpretation")try{
                route(native,pin,id,subjects,scene as? JSONObject,taxonomy,rows,recognized,signal,current,decisionCalibrations)
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(failure:Exception){
                signal.throwIfCanceled();current()
                evidence.put("filingHold",failure.javaClass.simpleName)
                null
            }else null
            val filing=if((route?.originalCharacter==true||route?.scenery==true)&&publication!=null){
                evidence.put("filingHold","Exact current Download attribution names a known canonical Character; the conflicting visual scene/open-set result remains in Review")
                null
            }else route
            filing?.let{evidence.put("filingTaxonomy",JSONObject().put("namespace",it.taxonomy.namespace)
                .put("revision",it.taxonomy.revision).put("sha",it.taxonomy.sha))
                .put("originalCharacter",it.originalCharacter).put("scenery",it.scenery).put("filingSubjects",JSONArray(it.subjects.map{subject->
                JSONObject().put("identity",subject.identity).put("name",subject.name).put("series",subject.seriesName)
                    .put("seriesCode",subject.seriesCode).put("prominence",subject.prominence)
            }))}
            val observedTags=JSONArray()
            if(state=="grounded-interpretation"){
                fun accepted(index:Int?,traversal:JSONObject?){
                    val all=traversal?.optJSONArray("rows")?:return
                    for(i in 0 until all.length()){
                        val row=all.getJSONObject(i);val observation=row.getJSONObject("observation")
                        if(observation.optString("status")!="accepted"||
                            observation.optString("visibility")!="visible"||
                            observation.optString("applicability")!="applicable")continue
                        val probability=observation.optJSONObject("support")?.optDouble("probability")?:continue
                        if(!probability.isFinite()||probability !in 0.0..1.0)continue
                        val values=observation.getJSONArray("values")
                        for(j in 0 until values.length()){
                            val term=values.getString(j);val family=row.getString("family")
                            observedTags.put(JSONObject().put("term",term).put("family",family).put("confidence",probability)
                                .put("scope",if(index!=null)"character_observed" else if(family=="RT")"content_rating" else "illustration")
                                .put("subjectIndex",index?:JSONObject.NULL))
                        }
                    }
                }
                val groups=query(native,pin,id,"/payload/subjects") as JSONArray
                val slots=JSONArray()
                for(i in 0 until subjects.length()){
                    val subject=subjects.getJSONObject(i)
                    val group=groups.getJSONObject(i)
                    require(group.getString("identity")==subject.getString("subject"))
                    val mask=group.getJSONArray("mask")
                    val prominence=if(mask.length()==0)0.0 else (0 until mask.length()).count{mask.getBoolean(it)}.toDouble()/mask.length()
                    val support=group.getJSONArray("regions")
                    slots.put(JSONObject().put("subjectIndex",i).put("group",group.getString("identity")).put("prominence",prominence)
                        .put("supportRegions",JSONArray((0 until support.length()).map(support::getInt).sorted())))
                    val members=subject.getJSONArray("members")
                    for(j in 0 until members.length())accepted(i,members.getJSONObject(j).optJSONObject("characterization"))
                }
                accepted(null,scene as? JSONObject)
                // K07 traversal already validated exact term membership.
                // Keep same-subject identity slots and independently classified
                // illustration tags available to Core's actual Review/search.
                val names=try{activeConceptProposals(rows,observedTags,signal,current)}
                    catch(e:android.os.OperationCanceledException){throw e}
                    catch(_:Exception){signal.throwIfCanceled();current();JSONArray()}
                val knownNames=(0 until names.length()).map{names.getJSONObject(it)}.associate{
                    it.getString("term") to it.optString("name",it.getString("term"))
                }
                for(i in 0 until observedTags.length()){
                    val row=observedTags.getJSONObject(i);row.put("name",knownNames[row.getString("term")]?:row.getString("term"))
                }
                evidence.put("nativeSubjectSlots",slots)
                ordinarySemantic?.let{semantic->
                    try{
                        NexusE08SubjectAssociation.associate(semantic,original.sha,rows.single{it.profile=="K07"}.sha,
                            task.id,id,checkpoint,slots,groups,{region->
                                signal.throwIfCanceled();current()
                                val root="/payload/measurements/measurements/$region"
                                val source=query(native,pin,id,"$root/source") as? JSONObject?:return@associate null
                                val encoding=query(native,pin,id,"$root/support/sourcePixelIndexEncoding") as? String?:return@associate null
                                val extent=query(native,pin,id,"$root/support/sourceExtent") as? JSONArray?:return@associate null
                                val runs=query(native,pin,id,"$root/support/sourcePixelRuns") as? JSONArray?:return@associate null
                                val count=(query(native,pin,id,"$root/support/sourcePixelCount") as? Number)?.toLong()?:return@associate null
                                JSONObject().put("source",source.getString("sha256")).put("encoding",encoding).put("extent",extent)
                                    .put("runs",runs).put("count",count)
                            },c.cacheDir){signal.throwIfCanceled();current()}
                    }catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled();current()}
                }
            }
            evidence.put("acceptedTags",observedTags)
            if(state=="grounded-interpretation")try{
                val ordinary=evidence.optJSONObject("ordinaryVisualMotifs")
                if(ordinary!=null)ordinaryAttributeCandidates(rows.single{it.profile=="K07"},ordinary,evidence,signal,current)
                    ?.let{evidence.put("ordinaryAttributeCandidates",it)}
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();current()}
            val tags=(0 until observedTags.length()).map{val row=observedTags.getJSONObject(it)
                CoreOwnerArtworkAnalysis.Tag(row.getString("term"),row.getDouble("confidence"))}.distinct()
            CoreOwnerArtworkAnalysis.Result(ref.edition,original.sha,p.digest(evidence),tags,null,
                state!="grounded-interpretation",evidence.toString(),filing)
        }
        // The signed E08 session has closed. Optional additional acquired
        // contrast routes can use the same staged original without competing
        // for its native memory; failure does not block ordinary E08.
        val evidence=base.nativeRecognition?.let(::JSONObject)?:return base
        val families=NexusRawAttributeEvidence.unresolved(evidence)
        val taxonomy=localTaxonomy
        // Unlike the closed-set family path, an independently named external
        // concept has no guessed K07 family membership. It may be observed
        // even on originals where the existing signed traversal abstains.
        val named=try{NexusGroundedOpenConcepts.query(c,original.file,original.sha,original.bytes,ref,signal,current)}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();current();null}
        val provisional=if(families.isEmpty()||taxonomy==null)null else
            try{NexusE08RawApertures.provisional(c,original.file,original.sha,original.bytes,taxonomy,families,signal,current)}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();current();null}
        if(provisional==null&&named==null&&ordinarySemantic==null)return base
        current()
        ordinarySemantic?.let{evidence.put("ordinarySemanticCandidates",it)}
        provisional?.let{evidence.put("provisionalLocalAttributes",it)}
        named?.let{evidence.put("groundedOpenConcepts",it)}
        return base.copy(receiptSha=p.digest(evidence),nativeRecognition=evidence.toString())
    }

    /** A single signed indexed external identity is cheap to resolve on
     * the already-owned source. Conflicting publishers, stale K07 source
     * records and ambiguous roster entries abstain. No external lookup,
     * visual assignment, confidence increase or K01 construction occurs. */
    private fun publisherCandidate(catalog:NexusPrivateReviewSource.Binding,sha:String,bytes:Long,
                                   signal:CancellationSignal,current:()->Unit):JSONObject?{
        signal.throwIfCanceled();current()
        val claims=NexusDownloadV11Store(c).use{it.publicIdentityClaims(sha,bytes)}
        val pair=claims.map{it.pair}.distinct().singleOrNull()?:return null
        return readCatalog(catalog,signal){reader->
            fun ask(code:String,mode:String,field:String,value:String):List<JSONObject>{
                signal.throwIfCanceled();current()
                val request=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog")
                    .put("namespace",catalog.namespace).put("revision",catalog.revision)
                    .put("canonicalNamespace",code).put("mode",mode).put(field,value)
                val response=JSONObject(reader.request(request.toString()))
                require(response.getString("canonicalAuthority")=="pinned-signed-K07"&&
                    response.getString("namespace")==catalog.namespace&&response.getString("revision")==catalog.revision&&
                    response.getBoolean("complete")&&!response.getBoolean("ownerWrite"))
                val entries=response.getJSONArray("entries")
                return (0 until entries.length()).map(entries::getJSONObject).filter{it.optString("lifecycle")=="active"}
            }
            val key="wikidata-roster:"+pair.work+":"+pair.character
            val entry=ask("CH","roster-source","sourceKey",key).singleOrNull()?:return@readCatalog null
            val id=entry.optString("canonicalId")
            if(!id.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))||entry.optString("associationStatus")=="conflicted")return@readCatalog null
            val relations=entry.optJSONArray("relationships")?:JSONArray()
            val seriesCodes=(listOf(entry.optString("scope"),entry.optString("series_code"),entry.optString("series"))+
                (0 until relations.length()).mapNotNull{j->relations.getJSONObject(j).optJSONObject("target")?.takeIf{it.optString("canonicalNamespace")=="SE"}?.optString("canonicalId")})
                .filter{it.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))}.distinct()
            val series=seriesCodes.mapNotNull{code->ask("SE","get","canonicalId",code).singleOrNull()}
                .singleOrNull{NexusK07Wikidata.signedWork(it)==pair.work}?:return@readCatalog null
            val seriesId=series.getString("canonicalId")
            val name=entry.optString("canonicalName").takeIf{it.isNotBlank()}?:return@readCatalog null
            val seriesName=series.optString("canonicalName").takeIf{it.isNotBlank()}?:return@readCatalog null
            val currentClaims=NexusDownloadV11Store(c).use{it.publicIdentityClaims(sha,bytes)}
            if(currentClaims.toSet()!=claims.toSet())return@readCatalog null
            current()
            JSONObject().put("schema","nexus.e08-current-publication-candidate/1").put("source",sha)
                .put("taxonomy",JSONObject().put("namespace",catalog.namespace).put("revision",catalog.revision).put("sha",catalog.sha))
                .put("identity",id).put("name",name).put("series",seriesId).put("seriesName",seriesName)
                .put("knowledgeAssociated",entry.optString("associationStatus")=="associated"&&entry.optJSONObject("character")!=null)
                .put("publicIdentity",pair.json()).put("publications",JSONArray(claims.map{it.publication}.distinct()))
                .put("reviewOrderingOnly",true).put("sourceLevelOnly",true).put("identityAccepted",false)
                .put("confidenceCalibrated",false).put("canonicalWrite",false).put("automaticFilingAuthority",false)
        }
    }

    /** Reuse the acquisition lane's typed current publisher credit, not a
     * second concept of performer identity. It is context for E08 Review
     * and stays independent of fictional Character comparison and ratings. */
    fun acquiredCosplayerCandidate(sha:String,bytes:Long,signal:CancellationSignal,current:()->Unit=signal::throwIfCanceled):JSONObject?{
        signal.throwIfCanceled();current()
        val runtime=com.ailm.android.runtime.StandaloneRuntime
        val source=runtime.e08SemanticOriginal(sha,bytes)?.takeIf{it.bytes==bytes}?:return null
        val original=runtime.nexusRatingSource(source.imageId)?:return null
        if(original.sha256!=sha||original.bytes!=bytes||!runtime.e08SemanticOriginalCurrent(source)||
            NexusAcquiredOrganization.acquiredArtworkCategory(c,original)!="cosplay")return null
        val account=original.account?:return null
        val path=original.path?:return null
        val id=original.remoteId?:return null
        val modified=original.modified?:return null
        val checksum=original.checksum?:return null
        val revision=com.openlocal.office.core.FgCloudRevision.Selection(path,id,bytes,modified,checksum)
        val before=NexusAcquiredOrganization.evidenceRevision(c,account,revision)
        val name=NexusAcquiredOrganization.cosplayer(c,account,revision)?:return null
        current();signal.throwIfCanceled()
        if(!original.matchesRevision(runtime.nexusRatingSource(source.imageId))||
            !runtime.e08SemanticOriginalCurrent(source)||before!=NexusAcquiredOrganization.evidenceRevision(c,account,revision))return null
        return JSONObject().put("schema","nexus.e08-current-cosplay-publication-credit/1").put("source",sha)
            .put("name",name).put("publicationRevision",before).put("sourceLevelOnly",true)
            .put("identityAccepted",false).put("confidenceCalibrated",false).put("canonicalWrite",false)
            .put("automaticFilingAuthority",false).put("fictionalCharacterEstablished",false)
    }

    /** Same exact source-context retrieval for initial raw E08 before a
     * calibrated production edition is available. */
    fun rawPublicationCandidate(sha:String,bytes:Long,signal:CancellationSignal):JSONObject?{
        val indexed=NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding)
        val installed=knowledge.entries(c,signal).filter{it.optString("profile")=="K07"}.map(knowledge::binding)
        val catalog=(installed.filter{a->indexed.none{it.namespace==a.namespace}}+indexed).singleOrNull()?:return null
        NexusNativeHost.initialize(c)
        return publisherCandidate(catalog,sha,bytes,signal,signal::throwIfCanceled)
    }

    /** Retrieve candidate IDs for novel portrayals from genuinely learned
     * ordinary visual source contrasts. Names come only from the actual
     * current signed K07: an exact unambiguous publisher topic may provide
     * a weak Character alias, not a local identity or positive owner label.
     * Owner and publisher models retain separate ranking bases. Shared
     * motifs or regions do not multiply their confidence. */
    private fun ordinaryIdentityCandidates(catalog:NexusPrivateReviewSource.Binding,ordinary:JSONObject,
                                           signal:CancellationSignal,current:()->Unit):JSONArray{
        val votes=ordinary.optJSONArray("identityRetrievalVotes")?:return JSONArray()
        if(votes.length()==0)return JSONArray()
        return readCatalog(catalog,signal){reader->
            val byIdentity=linkedMapOf<String,JSONObject>();val cache=hashMapOf<Pair<String,Boolean>,JSONObject?>()
            fun entries(q:JSONObject):List<JSONObject>{
                current();signal.throwIfCanceled()
                val answer=JSONObject(reader.request(q.put("method","nativeQuery").put("operation","canonicalCatalog")
                    .put("namespace",catalog.namespace).put("revision",catalog.revision).toString()))
                require(answer.getBoolean("complete")&&answer.getString("canonicalAuthority")=="pinned-signed-K07"&&
                    answer.getString("revision")==catalog.revision&&answer.getString("namespace")==catalog.namespace&&
                    answer.get("ownerWrite")==false&&!answer.optBoolean("canonicalWrite"))
                val list=answer.getJSONArray("entries")
                return (0 until list.length()).map(list::getJSONObject).filter{it.optString("lifecycle")=="active"}
            }
            fun lookup(value:String,owner:Boolean):JSONObject?=cache.getOrPut(value to owner){
                if(owner)entries(JSONObject().put("mode","get").put("canonicalNamespace","CH").put("canonicalId",value))
                    .singleOrNull()?.takeIf{it.optString("canonicalId")==value}
                else entries(JSONObject().put("mode","questionLookup").put("names",JSONArray().put(value)).put("families",JSONArray().put("CH")))
                    .singleOrNull()?.takeIf{it.optString("canonicalNamespace")=="CH"}
            }
            fun priority(row:JSONObject)=if(row.optString("basis")=="owner-confirmed-single-identity-contrast")0 else 1
            for(i in 0 until votes.length()){
                signal.throwIfCanceled();current()
                val vote=votes.getJSONObject(i)
                if(vote.optString("basis") !in setOf("owner-confirmed-single-identity-contrast","held-publication-topic-contrast"))continue
                val owner=priority(vote)==0
                require(vote.get("canonicalWrite")==false&&vote.get("heldUsedByFit")==false&&vote.get("confidenceCalibrated")==false)
                val term=vote.optString(if(owner)"identity" else "alias").takeIf{it.isNotBlank()}?:continue
                val row=lookup(term,owner)?:continue
                val identity=row.getString("canonicalId")
                if(!identity.matches(Regex("CH[0-9]+(?:-[0-9]+)?")))continue
                val score=vote.getDouble("studyLogLikelihoodRatio")
                if(!score.isFinite()||score<=0.0)continue
                val candidate=p.copy(vote).put("identity",identity).put("name",row.getString("canonicalName"))
                    .put("sourceLevelOnly",true).put("subjectIdentityEstablished",false)
                val old=byIdentity[identity]
                if(old==null||priority(candidate)<priority(old)||(priority(candidate)==priority(old)&&score>old.getDouble("studyLogLikelihoodRatio")))
                    byIdentity[identity]=candidate
            }
            // Correlated patterns are never added together to manufacture
            // confidence; signed model decisions remain authoritative.
            JSONArray(byIdentity.values.sortedWith(compareBy<JSONObject>{priority(it)}
                .thenByDescending{it.getDouble("studyLogLikelihoodRatio")}.thenBy{it.getString("identity")}))
        }
    }

    /** First-use ordinary visual acquisition has no qualified semantic
     * edition requirement. Resolve its exact source-level weak retrieval
     * votes against the same current signed K07 reader, preserving the
     * separation from actual Character recognition and filing. */
    fun rawOrdinaryIdentityCandidates(votes:JSONArray,signal:CancellationSignal):JSONObject?{
        if(votes.length()==0)return null
        fun catalog():NexusPrivateReviewSource.Binding?{
            val indexed=NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding)
            val installed=knowledge.entries(c,signal).filter{it.optString("profile")=="K07"}.map(knowledge::binding)
            return (installed.filter{a->indexed.none{it.namespace==a.namespace}}+indexed).singleOrNull()
        }
        val selected=catalog()?:return null
        // Recheck the authority at both ends of the lookup, not per entry
        // by repeatedly reopening the whole signed catalogue.
        NexusNativeHost.initialize(c)
        val candidates=ordinaryIdentityCandidates(selected,JSONObject().put("identityRetrievalVotes",votes),signal,signal::throwIfCanceled)
        if(catalog()!=selected||candidates.length()==0)return null
        return JSONObject().put("schema","nexus.e08-ordinary-identity-candidates/1")
            .put("taxonomy",JSONObject().put("namespace",selected.namespace).put("revision",selected.revision).put("sha256",selected.sha))
            .put("candidates",candidates).put("scope","whole-original-review-retrieval")
            .put("candidateScanComplete",false).put("encoderHeldUnseenEstablished",false)
            .put("confidenceCalibrated",false).put("subjectIdentityEstablished",false)
            .put("canonicalWrite",false).put("automaticFilingAuthority",false)
    }

    /** Explicit held-reviewed attribute contrast from ordinary motif
     * observations. A historical term can survive a changed catalogue
     * only after its exact old and new signed meanings are verified equal.
     * The evidence remains source scoped; not a local semantic mask or
     * canonical family observation. */
    private fun ordinaryAttributeCandidates(catalog:NexusPrivateReviewSource.Binding,ordinary:JSONObject,evidence:JSONObject,
                                            signal:CancellationSignal,current:()->Unit):JSONObject?{
        val votes=ordinary.optJSONArray("identityRetrievalVotes")?:return null
        val eligible=(0 until votes.length()).map(votes::getJSONObject).filter{it.optString("basis")=="owner-reviewed-attribute-contrast"}
        if(eligible.isEmpty())return null
        val subjectRegions=com.ailm.android.runtime.CoreE08ReviewPriority.subjectRegionMap(evidence)
        val accepted=evidence.optJSONArray("acceptedTags")?:JSONArray()
        val candidates=linkedMapOf<Triple<String,String,Int>,JSONObject>()
        val history=hashMapOf<String,NexusPrivateReviewSource.Binding?>()
        var historicalReader:NativePackage?=null
        var historicalRevision:String?=null
        try{
            readCatalog(catalog,signal){reader->
                val currentTerms=hashMapOf<Pair<String,String>,JSONObject?>()
                val oldTerms=hashMapOf<Triple<String,String,String>,JSONObject?>()
                for(vote in eligible.sortedBy{it.optString("taxonomyRevision")}){
                    signal.throwIfCanceled();current()
                    if(vote.opt("sourceLevelOnly")!=true||vote.opt("heldUsedByFit")!=false||vote.opt("confidenceCalibrated")!=false||
                        vote.opt("semanticLabelEstablished")!=false||vote.opt("canonicalWrite")!=false||vote.opt("automaticFilingAuthority")!=false||
                        vote.optString("taxonomyNamespace")!=catalog.namespace)continue
                    val family=vote.optString("family");val term=vote.optString("term");val scope=vote.optString("scope")
                    if(family.isBlank()||family in setOf("CH","SE","RT")||!term.startsWith(family)||scope !in setOf("subject","image"))continue
                    val subjectIndex=if(scope=="subject"){
                        if(vote.opt("identityDisjointHeld")!=true)continue
                        val exact=subjectRegions[vote.optInt("matchedRegion",-1)]?:continue
                        if(vote.has("subjectIndex")&&vote.optInt("subjectIndex",-1)!=exact)continue
                        exact
                    }else -1
                    // Explicitly inapplicable or invisible family evidence
                    // cannot be converted into a review candidate by context.
                    val familyRows=if(scope=="image")listOfNotNull(evidence.optJSONObject("scene"))
                        else evidence.optJSONArray("subjects")?.optJSONObject(subjectIndex)?.optJSONArray("members")?.let{a->
                            (0 until a.length()).mapNotNull{a.getJSONObject(it).optJSONObject("characterization")}
                        }.orEmpty()
                    if(familyRows.any{traversal->
                        val observed=traversal.optJSONArray("rows")?:JSONArray()
                        (0 until observed.length()).any{i->
                            val row=observed.getJSONObject(i);val value=row.optJSONObject("observation")
                            row.optString("family")==family&&value!=null&&
                                (value.optString("visibility")=="not-visible"||value.optString("applicability")=="inapplicable"||
                                    value.optString("status") in setOf("not-visible","inapplicable"))
                        }
                    })continue
                    // An actual accepted tag is not replaced or duplicated.
                    val acceptedScope=if(scope=="image")"illustration"else "character_observed"
                    if((0 until accepted.length()).any{i->accepted.getJSONObject(i).let{it.optString("term")==term&&
                        it.optString("scope")==acceptedScope&&(scope=="image"||it.optInt("subjectIndex",-1)==subjectIndex)}})continue
                    val key=family to term
                    if(!currentTerms.containsKey(key))currentTerms[key]=semanticTerm(reader,catalog,family,term,signal,current)
                    val row=currentTerms[key]?.takeIf{it.optString("lifecycle")=="active"&&it.optString("taxonomyScope")==scope&&
                        p.sha.matches(it.optString("entryDigest"))&&it.optString("canonicalName").isNotBlank()}?:continue
                    val meaning=NexusE08TaxonomyReviewScope.semanticDigest(row)
                    val oldRevision=vote.optString("taxonomyRevision")
                    if(!p.sha.matches(oldRevision))continue
                    if(oldRevision!=catalog.revision){
                        if(!history.containsKey(oldRevision)){
                            history[oldRevision]=try{
                                NexusK07Transfer.byRevision(c,catalog.namespace,oldRevision)?.let(NexusFirstFiles::binding)
                                    ?.takeIf{it.profile=="K07"&&it.namespace==catalog.namespace&&it.revision==oldRevision}
                            }catch(cancel:android.os.OperationCanceledException){throw cancel}
                            catch(_:Exception){signal.throwIfCanceled();null}
                        }
                        val pin=history[oldRevision]?:continue
                        val oldKey=Triple(oldRevision,family,term)
                        if(!oldTerms.containsKey(oldKey)){
                            oldTerms[oldKey]=try{
                                if(historicalReader==null||historicalRevision!=oldRevision){
                                    historicalReader?.close();historicalReader=null
                                    historicalReader=openCatalog(pin,signal);historicalRevision=oldRevision
                                }
                                semanticTerm(checkNotNull(historicalReader),pin,family,term,signal,current)
                            }catch(cancel:android.os.OperationCanceledException){throw cancel}
                            catch(_:Exception){signal.throwIfCanceled();null}
                        }
                        val prior=oldTerms[oldKey]?.takeIf{it.optString("lifecycle")=="active"&&it.optString("taxonomyScope")==scope}?:continue
                        if(NexusE08TaxonomyReviewScope.semanticDigest(prior)!=meaning)continue
                    }
                    val score=vote.optDouble("studyLogLikelihoodRatio",Double.NaN)
                    if(!score.isFinite()||score<=0.0||vote.optDouble("heldDiscrimination")<=0.0)continue
                    val output=p.copy(vote).put("name",row.getString("canonicalName")).put("currentTermDigest",row.getString("entryDigest"))
                        .put("currentSemanticDigest",meaning).put("currentTaxonomyRevision",catalog.revision)
                        .put("localAttributeEstablished",false).put("candidateOnly",true)
                    if(scope=="subject")output.put("subjectIndex",subjectIndex)
                    val candidateKey=Triple(scope,term,subjectIndex)
                    val old=candidates[candidateKey]
                    if(old==null||old.getDouble("studyLogLikelihoodRatio")<score)candidates[candidateKey]=output
                }
            }
        }finally{historicalReader?.close()}
        current()
        if(candidates.isEmpty())return null
        return JSONObject().put("schema","nexus.e08-ordinary-attribute-candidates/1")
            .put("source",evidence.getJSONObject("original").getString("sha256"))
            .put("taxonomy",JSONObject().put("namespace",catalog.namespace).put("revision",catalog.revision).put("sha256",catalog.sha))
            .put("candidates",JSONArray(candidates.values.sortedWith(compareBy<JSONObject>{it.getString("scope")}.thenBy{it.getString("family")}
                .thenByDescending{it.getDouble("studyLogLikelihoodRatio")})))
            .put("sourceLevelOnly",true).put("localAttributeEstablished",false).put("semanticLabelEstablished",false)
            .put("confidenceCalibrated",false).put("canonicalWrite",false).put("automaticFilingAuthority",false)
    }

    /** Validate learned term IDs against the *current signed K07*, not
     * an obsolete Fusion label list. Unknown/retired terms remain retained
     * training history but never appear as live suggestions. */
    private fun <T> readCatalog(catalog:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                                block:(NativePackage)->T):T=openCatalog(catalog,signal).use(block)
    private fun openCatalog(catalog:NexusPrivateReviewSource.Binding,signal:CancellationSignal):NativePackage{
        val receipt=if(catalog.kind=="knowledge")knowledge.metadata(c,catalog)else NexusK07Transfer.resolve(c,catalog.namespace,catalog.sha)
        val file=if(catalog.kind=="knowledge")knowledge.file(c,catalog)
            else if(receipt.optBoolean("workingK07"))NexusK07Transfer.working(c,receipt,signal)
            else NexusPrivateReviewSource.file(c,catalog)
        val admission=NexusNativeTaskOptions.parse(receipt.getJSONObject("opening").toString())
        val options=p.copy(admission.trust).put("compute",false).put("edit",false).put("revision",catalog.revision)
        if(receipt.optBoolean("workingK07"))options.put("canonicalRead",JSONObject().put("mode","prefix")
            .put("sha256",catalog.sha).put("bytes",catalog.bytes))
        else options.put("preservedBaselineSha256",catalog.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        return NativePackage.openEmbedded(file,options.toString(),NexusNativeHost.workspaceLibrary(c))
    }

    /** Current signed K07 term authority for private raw feature teaching.
     * It neither opens an E08 producer nor transfers an old numerical basis. */
    fun rawReviewTerms(rows:List<JSONObject>,signal:CancellationSignal):Pair<NexusPrivateReviewSource.Binding,List<JSONObject>>{
        val indexed=NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding)
        val installed=knowledge.entries(c,signal).filter{it.optString("profile")=="K07"}.map(knowledge::binding)
        val catalog=(installed.filter{a->indexed.none{it.namespace==a.namespace}}+indexed).single()
        NexusNativeHost.initialize(c)
        return catalog to openCatalog(catalog,signal).use{reader->
            val verified=hashMapOf<String,JSONObject?>()
            rows.filter{row->
                signal.throwIfCanceled()
                val term=row.getString("term");val family=Regex("^[A-Za-z]+").find(term)?.value?:return@filter false
                val current=if(verified.containsKey(term))verified[term] else{
                    val value=if(family=="CH"){
                        val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode","get")
                            .put("namespace",catalog.namespace).put("revision",catalog.revision).put("canonicalNamespace",family).put("canonicalId",term)
                        val response=JSONObject(reader.request(q.toString()))
                        require(response.getString("canonicalAuthority")=="pinned-signed-K07"&&response.getString("namespace")==catalog.namespace&&
                            response.getString("revision")==catalog.revision&&response.getBoolean("complete")&&!response.getBoolean("ownerWrite"))
                        response.getJSONArray("entries").takeIf{it.length()==1}?.getJSONObject(0)
                    }else semanticTerm(reader,catalog,family,term,signal,signal::throwIfCanceled)
                    value?.takeIf{it.optString("canonicalId")==term&&it.optString("lifecycle")=="active"}.also{verified[term]=it}
                }?:return@filter false
                if(family=="CH")true else{
                    val pin=row.optJSONObject("taxonomyTermPin")?:return@filter false
                    pin.optString("namespace")==catalog.namespace&&pin.optString("term")==term&&pin.optString("family")==family&&
                        current.optString("taxonomyScope")=="subject"&&pin.optString("semanticDigest")==NexusE08TaxonomyReviewScope.semanticDigest(current)
                }
            }
        }
    }

    private fun reviewSnapshot(examples:String):CoreOwnerArtworkAnalysis.ConceptSnapshot{
        val input=org.json.JSONTokener(examples).nextValue()
        val rows=if(input is JSONObject)input.getJSONArray("examples").toString()else (input as JSONArray).toString()
        val population=if(input is JSONObject)input.optJSONObject("population")?:JSONObject()else JSONObject()
        return CoreOwnerArtworkAnalysis.ConceptSnapshot(rows,p.digest(rows),population.toString())
    }
    private fun semanticTerm(reader:NativePackage,catalog:NexusPrivateReviewSource.Binding,family:String,term:String,signal:CancellationSignal,current:()->Unit):JSONObject?{
        signal.throwIfCanceled();current()
        val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode","creator-study-term")
            .put("namespace",catalog.namespace).put("revision",catalog.revision).put("canonicalNamespace",family).put("canonicalId",term)
        val answer=JSONObject(reader.request(q.toString()))
        require(answer.getString("canonicalAuthority")=="pinned-signed-K07"&&answer.getString("namespace")==catalog.namespace&&
            answer.getString("revision")==catalog.revision&&answer.getBoolean("complete")&&answer.get("ownerWrite")==false&&answer.get("canonicalWrite")==false)
        val values=answer.getJSONArray("entries")
        return values.optJSONObject(0)?.takeIf{values.length()==1&&it.optString("canonicalId")==term&&it.optString("canonicalNamespace")==family}
    }
    private fun admissibleConcepts(rows:List<NexusPrivateReviewSource.Binding>,snapshot:CoreOwnerArtworkAnalysis.ConceptSnapshot,signal:CancellationSignal,current:()->Unit):CoreOwnerArtworkAnalysis.ConceptSnapshot{
        val catalog=rows.single{it.profile=="K07"}
        val head=NexusE08TaxonomyReviewScope.Head(catalog.namespace,catalog.revision,catalog.sha)
        // Most Library originals share immutable review rows. The projection
        // itself caches exact head+row text; only open a signed reader if a
        // genuinely new point lookup is actually needed.
        var reader:NativePackage?=null
        try{
            fun lookup(family:String,term:String):JSONObject?{
                val active=reader?:openCatalog(catalog,signal).also{reader=it}
                // Exact point lookups on one signed reader avoid repeating
                // the catalog opening for every revised teaching concept.
                return semanticTerm(active,catalog,family,term,signal,current)
            }
            fun identity(term:String):JSONObject?{
                val active=reader?:openCatalog(catalog,signal).also{reader=it}
                signal.throwIfCanceled();current()
                val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode","get")
                    .put("namespace",catalog.namespace).put("revision",catalog.revision)
                    .put("canonicalNamespace","CH").put("canonicalId",term)
                val response=JSONObject(active.request(q.toString()))
                require(response.getString("canonicalAuthority")=="pinned-signed-K07"&&response.getString("namespace")==catalog.namespace&&
                    response.getString("revision")==catalog.revision&&response.getBoolean("complete")&&!response.getBoolean("ownerWrite"))
                val entries=response.getJSONArray("entries")
                val entry=entries.optJSONObject(0)?.takeIf{entries.length()==1&&it.optString("canonicalId")==term&&
                    it.optString("lifecycle")=="active"&&it.optString("canonicalName").isNotBlank()}?:return null
                val link=entry.optJSONObject("character")
                val retainedLink=if(entry.optString("associationStatus")=="associated"&&link!=null&&rows.any{it.profile=="K01"&&
                    it.namespace==link.optString("namespace")&&it.revision==link.optString("revision")})link else null
                // Stable meaning identity, not a new numerical revision for
                // unrelated K07 edits. Current exact K01 compatibility is
                // checked above, but graph matches never become training labels.
                val meaning=JSONObject().put("canonicalId",term).put("canonicalName",entry.getString("canonicalName"))
                    .put("characterNamespace",link?.optString("namespace").orEmpty())
                    .put("characterLocalIdentity",link?.optString("localIdentity").orEmpty())
                return JSONObject().put("schema","nexus.e08-current-reviewed-character-scope/1")
                    .put("canonicalId",term).put("taxonomyNamespace",catalog.namespace)
                    .put("semanticDigest",p.digest(meaning)).put("currentK01Linked",retainedLink!=null)
                    .put("ownerReviewedOnly",true).put("canonicalWrite",false)
            }
            return NexusE08TaxonomyReviewScope.project(snapshot,head,::lookup,{pin->
                try{
                    val retained=NexusK07Transfer.resolve(c,pin.getString("namespace"),pin.getString("sha256"))
                    val historical=NexusFirstFiles.binding(retained)
                    require(historical.profile=="K07"&&historical.namespace==pin.getString("namespace")&&historical.sha==pin.getString("sha256")&&historical.revision==pin.getString("revision"))
                    readCatalog(historical,signal){r->semanticTerm(r,historical,pin.getString("family"),pin.getString("term"),signal,current)}
                }catch(cancel:android.os.OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();current();null}
            },{signal.throwIfCanceled()},identity=::identity,identityProjection=true,identityContext=rosterDigest(rows.filter{it.profile=="K01"}))
        }finally{reader?.close()}
    }

    private fun termPin(catalog:NexusPrivateReviewSource.Binding,row:JSONObject):JSONObject{
        require(row.getString("lifecycle")=="active"&&row.getString("taxonomyScope")=="subject"&&p.sha.matches(row.getString("entryDigest")))
        return JSONObject().put("semanticDigest",NexusE08TaxonomyReviewScope.semanticDigest(row)).put("schema","nexus.signed-k07-subject-term/1").put("namespace",catalog.namespace)
            .put("revision",catalog.revision).put("sha256",catalog.sha).put("entryDigest",row.getString("entryDigest"))
            .put("term",row.getString("canonicalId")).put("family",row.getString("canonicalNamespace"))
            .put("name",row.getString("canonicalName")).put("scope","subject").put("canonicalWrite",false)
    }
    /** An observed attribute confirmation or a protected correction is
     * taught against the taxonomy of the actual retained decision, not the
     * newest spelling of the term. Positive and disproved old terms may
     * independently refer to their original verified source editions. */
    fun pinReviewedAttributes(observations:List<JSONObject>,signal:CancellationSignal):List<JSONObject>{
        if(observations.none{it.has("reviewedTaxonomySource")})return observations
        val catalogRows=knowledge.entries(c,signal).filter{it.optString("profile")=="K07"}.map(knowledge::binding)+NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding)
        val resolved=hashMapOf<Pair<String,String>,NexusPrivateReviewSource.Binding>()
        val pins=hashMapOf<Triple<String,String,String>,JSONObject>()
        return observations.map{row->
            if(!row.has("reviewedTaxonomySource"))row else{
                val source=row.optJSONObject("reviewedTaxonomySource")?:error("The reviewed observation has no retained taxonomy source")
                val namespace=source.getString("namespace");val revision=source.getString("revision");require(p.sha.matches(revision))
                val catalog=resolved.getOrPut(namespace to revision){
                    val choices=catalogRows.filter{it.namespace==namespace&&it.revision==revision}.distinctBy{it.sha}
                    if(choices.size==1)choices.single()else{
                        require(choices.isEmpty());NexusFirstFiles.binding(checkNotNull(NexusK07Transfer.byRevision(c,namespace,revision)))
                    }.also{require(it.profile=="K07"&&it.namespace==namespace&&it.revision==revision)}
                }
                val term=row.getString("term");val family=Regex("^[A-Za-z]+").find(term)?.value?:error("Exact reviewed attribute family unavailable")
                val pin=pins.getOrPut(Triple(namespace,revision,term)){
                    readCatalog(catalog,signal){reader->termPin(catalog,checkNotNull(semanticTerm(reader,catalog,family,term,signal,signal::throwIfCanceled)))}
                }
                p.copy(row).put("taxonomyTermPin",pin).apply{remove("reviewedTaxonomySource")}
            }
        }
    }

    /** Explicit owner teaching resolves the same active signed K07 that
     * ordinary E08 will consume, including newly added subject tags. No
     * generator inference or original image access occurs during lookup. */
    fun reviewableSubjectTerms(ref:CoreOwnerArtworkAnalysis.Ref,name:String,signal:CancellationSignal,current:()->Unit):List<JSONObject> {
        require(name.isNotBlank())
        return open(ref,signal,current){_,_,_,_,rows->
            val catalog=rows.single{it.profile=="K07"}
            readCatalog(catalog,signal){reader->
                signal.throwIfCanceled();current()
                val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode","questionLookup")
                    .put("namespace",catalog.namespace).put("revision",catalog.revision).put("subjectTermsOnly",true)
                    .put("names",JSONArray(listOf(name.trim())))
                val answer=JSONObject(reader.request(q.toString()))
                require(answer.getString("canonicalAuthority")=="pinned-signed-K07"&&answer.getString("namespace")==catalog.namespace&&
                    answer.getString("revision")==catalog.revision&&answer.getString("scope")=="active-signed-subject-teaching-terms-only"&&
                    answer.get("canonicalWrite")==false&&answer.getBoolean("complete"))
                val entries=answer.getJSONArray("entries")
                (0 until entries.length()).map{index->
                    val row=entries.getJSONObject(index)
                    require(row.getString("lifecycle")=="active"&&p.sha.matches(row.getString("entryDigest")))
                    val term=checkNotNull(semanticTerm(reader,catalog,row.getString("canonicalNamespace"),row.getString("canonicalId"),signal,current))
                    require(term.getString("entryDigest")==row.getString("entryDigest")&&term.getString("taxonomyScope")=="subject"&&term.getString("lifecycle")=="active")
                    termPin(catalog,term)
                }.also{current()}
            }
        }
    }

    private fun activeConceptProposals(rows:List<NexusPrivateReviewSource.Binding>,proposals:JSONArray,
                                       signal:CancellationSignal,current:()->Unit):JSONArray{
        if(proposals.length()==0)return proposals
        val catalog=rows.single{it.profile=="K07"}
        return readCatalog(catalog,signal){reader->
            val result=JSONArray();val checked=hashMapOf<String,String?>();val scopes=hashMapOf<String,String>()
            fun activeName(term:String):String?{
                val family=Regex("^[A-Za-z]+").find(term)?.value?:return null
                return if(checked.containsKey(term))checked[term] else {
                    val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode","get")
                        .put("namespace",catalog.namespace).put("revision",catalog.revision)
                        .put("canonicalNamespace",family).put("canonicalId",term)
                    val value=runCatching{JSONObject(reader.request(q.toString()))}.getOrNull()
                    val entries=value?.optJSONArray("entries")
                    val active=value!=null&&value.optString("canonicalAuthority")=="pinned-signed-K07"&&value.optString("revision")==catalog.revision&&
                        entries!=null&&entries.length()==1&&entries.getJSONObject(0).optString("canonicalId")==term&&
                        entries.getJSONObject(0).optString("lifecycle")=="active"
                    if(active)entries!!.getJSONObject(0).optString("taxonomyScope").takeIf{it.isNotBlank()}?.let{scopes[term]=it}
                    (if(active)entries!!.getJSONObject(0).optString("canonicalName",term) else null).also{checked[term]=it}
                }
            }
            for(i in 0 until proposals.length()){
                signal.throwIfCanceled();current()
                val row=p.copy(proposals.getJSONObject(i));val term=row.getString("term")
                val basis=row.optString("retrievalBasis")
                if(row.has("attributeFactorialTransferEvidence")){
                    val factor=row.getJSONObject("attributeFactorialTransferEvidence")
                    val nuisance=factor.optJSONArray("nuisanceTerms")
                    val live=row.optString("scope")=="subject"&&nuisance!=null&&nuisance.length()>0&&
                        (0 until nuisance.length()).all{j->val cue=nuisance.optString(j);cue!=term&&activeName(cue)!=null&&scopes[cue]=="subject"}
                    if(!live){
                        // Even an independently supported incumbent route
                        // must not expose a retired nuisance-law witness.
                        if(basis=="qualified-factorial-attribute-transfer")continue
                        row.remove("attributeFactorialTransferEvidence")
                    }
                }

                if(basis=="held-reviewed-cue-association"||basis=="held-reviewed-attribute-association"){
                    val cue=row.optString("associationCue")
                    if(activeName(cue)==null)continue
                    if(basis=="held-reviewed-attribute-association"&&
                        Regex("^[A-Za-z]+").find(cue)?.value==Regex("^[A-Za-z]+").find(term)?.value)continue
                }
                if(basis=="held-reviewed-compound-cue-association"){
                    val cues=row.optJSONArray("associationCues")?.takeIf{it.length()==2}?:continue
                    val first=cues.optString(0);val second=cues.optString(1)
                    val a=Regex("^[A-Za-z]+").find(first)?.value?:continue
                    val z=Regex("^[A-Za-z]+").find(second)?.value?:continue
                    if(a==z||row.optString("scope")!="subject"||activeName(first)==null||activeName(second)==null||
                        scopes[first]!="subject"||scopes[second]!="subject")continue
                }
                val name=activeName(term)
                if(row.has("sceneCompositionEvidence")&&(row.optString("scope")!="image"||scopes[term]!="image"))continue

                if(name!=null){
                    if(basis=="held-reviewed-attribute-association"){
                        val scope=row.optString("scope")
                        val cue=row.optString("associationCue")
                        if(scope !in setOf("subject","image")||scopes[cue]!=scope||scopes[term]!=scope)continue
                    }
                    result.put(p.copy(row).put("name",name))
                }
            }
            result
        }
    }

    /** Membership is a separate verified per-subject observation. An
     * unrelated unresolved subject or absent RT must not hide a different
     * independently matched Character from the virtual Series catalogue. */
    private fun recognizedSubjects(native:NativePackage,pin:NexusPrivateReviewSource.Binding,id:String,subjects:JSONArray,
                     taxonomy:JSONObject,rows:List<NexusPrivateReviewSource.Binding>,signal:CancellationSignal,current:()->Unit,
                     invariantGroups:JSONArray?=null,decisionCalibrations:JSONObject?=null):List<Pair<Int,CoreOwnerArtworkAnalysis.RecognizedSubject>> {
        val catalog=rows.single{it.profile=="K07"}
        if(taxonomy.optString("namespace")!=catalog.namespace||taxonomy.optString("revision")!=catalog.revision)return emptyList()
        val calibrated=decisionCalibrations?:query(native,pin,id,"/payload/calibrations") as JSONObject
        for(key in listOf("mask_calibration","identity_calibration","knownness_calibration","partition_calibration")){
            val rule=calibrated.optJSONObject(key)?:return emptyList()
            if(!rule.optBoolean("independent")||rule.optString("revision").isBlank()||!rule.has("evidence")||rule.isNull("evidence"))return emptyList()
        }
        val recognized=ArrayList<Pair<Int,CoreOwnerArtworkAnalysis.RecognizedSubject>>()
        val receipt=if(catalog.kind=="knowledge")knowledge.metadata(c,catalog)else NexusK07Transfer.resolve(c,catalog.namespace,catalog.sha)
        val file=if(catalog.kind=="knowledge")knowledge.file(c,catalog)
            else if(receipt.optBoolean("workingK07"))NexusK07Transfer.working(c,receipt,signal)
            else NexusPrivateReviewSource.file(c,catalog)
        val admission=NexusNativeTaskOptions.parse(receipt.getJSONObject("opening").toString())
        val options=p.copy(admission.trust).put("compute",false).put("edit",false).put("revision",catalog.revision)
        if(receipt.optBoolean("workingK07"))options.put("canonicalRead",JSONObject().put("mode","prefix")
            .put("sha256",catalog.sha).put("bytes",catalog.bytes))
        else options.put("preservedBaselineSha256",catalog.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        return NativePackage.openEmbedded(file,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{reader->
            signal.setOnCancelListener(reader::cancel)
            try {
                fun entry(kind:String,identity:String):JSONObject?{
                    signal.throwIfCanceled();current()
                    val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode","get")
                        .put("namespace",catalog.namespace).put("revision",catalog.revision)
                        .put("canonicalNamespace",kind).put("canonicalId",identity)
                    val value=JSONObject(reader.request(q.toString()))
                    require(value.getString("canonicalAuthority")=="pinned-signed-K07"&&value.getString("revision")==catalog.revision&&
                        value.getString("namespace")==catalog.namespace&&value.getBoolean("complete")&&!value.getBoolean("ownerWrite"))
                    val entries=value.getJSONArray("entries")
                    return if(entries.length()==1)entries.getJSONObject(0).takeIf{it.optString("canonicalId")==identity&&it.optString("lifecycle")=="active"}else null
                }
                fun one(i:Int):CoreOwnerArtworkAnalysis.RecognizedSubject?{
                    val subject=subjects.getJSONObject(i)
                    if(subject.optString("status")!="identified-inferred"||subject.isNull("identity"))return null
                    val identity=subject.getString("identity")
                    val members=subject.getJSONArray("members")
                    if(members.length()==0)return null
                    val canonical=entry("CH",identity)?:return null
                    if(canonical.optString("associationStatus")!="associated")return null
                    val link=canonical.optJSONObject("character")?:return null
                    val linked=rows.singleOrNull{it.profile=="K01"&&it.namespace==link.optString("namespace")&&it.revision==link.optString("revision")}
                        ?:return null
                    for(j in 0 until members.length()){
                        val member=members.getJSONObject(j)
                        if(!member.optBoolean("pageScanComplete")||
                            member.optString("status")!="identified-inferred"||member.optString("identity")!=identity)return null
                        val best=member.optJSONObject("rankSummary")?.optJSONObject("best")?:return null
                        val compared=best.optJSONObject("character")?:return null
                        if(best.optString("identity")!=identity||best.optString("status")!="compared-inferred"||
                            listOf("namespace","revision","object").any{compared.optString(it)!=link.optString(it)})return null
                    }
                    val relations=canonical.optJSONArray("relationships")?:return null
                    val series=(0 until relations.length()).map{relations.getJSONObject(it)}
                        .filter{it.optString("role")=="primary-series"&&it.optJSONObject("target")?.optString("canonicalNamespace")=="SE"}
                        .singleOrNull()?.getJSONObject("target")?.optString("canonicalId")?.takeIf{it.isNotBlank()}?:return null
                    val name=canonical.optString("canonicalName").takeIf{it.isNotBlank()}?:return null
                    val seriesName=entry("SE",series)?.optString("canonicalName")?.takeIf{it.isNotBlank()}?:return null
                    val actualGroup=invariantGroups?.optJSONObject(i)
                    val group=if(invariantGroups!=null)actualGroup?.optString("identity")
                        else query(native,pin,id,"/payload/subjects/$i/identity") as? String
                    if(group.isNullOrBlank()||group!=subject.optString("subject"))return null
                    val mask=if(invariantGroups!=null)actualGroup?.optJSONArray("mask")
                        else query(native,pin,id,"/payload/subjects/$i/mask") as? JSONArray
                    if(mask==null)return null
                    if(mask.length()==0)return null
                    val prominence=(0 until mask.length()).count{mask.getBoolean(it)}.toDouble()/mask.length()
                    if(prominence<=0.0)return null
                    return CoreOwnerArtworkAnalysis.RecognizedSubject(identity,name,series,seriesName,prominence,knowledgePin(linked))
                }
                for(i in 0 until subjects.length())one(i)?.let{recognized.add(i to it)}
                recognized
            } finally { signal.setOnCancelListener(native::cancel) }
        }
    }

    /** Study-only native open-set authority, independent of content
     * classification and organization. A visible, unresolved RT must not
     * suppress an independently supported no-known-match observation.
     * Sole grounded subject only: existing K01 cohort construction uses
     * whole-original references and cannot assign mixed-scene identities. */
    private fun noKnownMatchStudy(native:NativePackage,pin:NexusPrivateReviewSource.Binding,id:String,subjects:JSONArray,
                                  taxonomy:JSONObject,rows:List<NexusPrivateReviewSource.Binding>,decisionCalibrations:JSONObject?=null):JSONObject?{
        if(subjects.length()!=1)return null
        val subject=subjects.getJSONObject(0)
        if(!subject.has("identity")||!subject.isNull("identity")||subject.optString("status")!="unknown-under-calibrated-scope")return null
        val members=subject.optJSONArray("members")?:return null
        if(members.length()==0||!(0 until members.length()).all{i->
                val member=members.getJSONObject(i);val hypothesis=member.optJSONObject("openSetHypothesis")
                member.optBoolean("pageScanComplete")&&member.optString("status")=="unknown-under-calibrated-scope"&&
                    hypothesis!=null&&hypothesis.optString("state")=="supported-no-known-match"&&
                    hypothesis.optBoolean("candidateCoverageComplete")&&hypothesis.optInt("missingCandidateComparisons",-1)==0
            })return null
        val catalog=rows.single{it.profile=="K07"}
        if(taxonomy.optString("namespace")!=catalog.namespace||taxonomy.optString("revision")!=catalog.revision)return null
        val calibrated=decisionCalibrations?:query(native,pin,id,"/payload/calibrations") as JSONObject
        for(key in listOf("mask_calibration","identity_calibration","knownness_calibration","partition_calibration")){
            val rule=calibrated.optJSONObject(key)?:return null
            if(!rule.optBoolean("independent")||rule.optString("revision").isBlank()||!rule.has("evidence")||rule.isNull("evidence"))return null
        }
        return JSONObject().put("schema","nexus.e08-calibrated-no-known-match-study/1")
            .put("taxonomy",JSONObject().put("namespace",catalog.namespace).put("revision",catalog.revision).put("sha",catalog.sha))
            .put("identityComparisonCalibration",p.digest(calibrated)).put("subject",subject.getString("subject"))
            .put("candidateCoverageComplete",true).put("identityOnlyStudy",true).put("automaticFilingAuthority",false)
            .put("identityAccepted",false).put("deletionAuthority",false).put("canonicalWrite",false)
    }

    /** Project only completed, calibrated native identities to the existing
     * verified cloud mover. K07 supplies the names/series and its exact K01
     * link must be the one that actually won the visual graph comparison. */
    private fun route(native:NativePackage,pin:NexusPrivateReviewSource.Binding,id:String,subjects:JSONArray,
                      scene:JSONObject?,taxonomy:JSONObject,rows:List<NexusPrivateReviewSource.Binding>,
                      recognized:List<Pair<Int,CoreOwnerArtworkAnalysis.RecognizedSubject>>,
                      signal:CancellationSignal,current:()->Unit,decisionCalibrations:JSONObject?=null):CoreOwnerArtworkAnalysis.NativeRoute? {
        if(scene==null)return null
        val sceneRows=scene.optJSONArray("rows")?:return null
        val catalog=rows.single{it.profile=="K07"}
        if(taxonomy.optString("namespace")!=catalog.namespace||taxonomy.optString("revision")!=catalog.revision)return null
        val calibrated=decisionCalibrations?:query(native,pin,id,"/payload/calibrations") as JSONObject
        if(subjects.length()==0){
            // A complete, independently calibrated zero-subject scene is
            // not an Original Character and does not need a K01 identity.
            // Scenery traversal has its own K07 family order; never invent
            // a content rating to satisfy the Character route.
            val groups=query(native,pin,id,"/payload/subjects") as JSONArray
            signal.throwIfCanceled();current()
            if(!NexusE08SceneryEvidence.confirmed(groups,subjects,scene,calibrated))return null
            return CoreOwnerArtworkAnalysis.NativeRoute(knowledgePin(catalog),emptyList(),scenery=true)
        }
        val observations=(0 until sceneRows.length()).map{sceneRows.getJSONObject(it)}
        // An occluded detail or an unrelated unresolved illustration tag
        // does not overturn an independently calibrated Character identity.
        // Keep the content classification independently observed below.
        val ratings=observations.filter{it.optString("family")=="RT"&&it.getJSONObject("observation").optString("status")=="accepted"}
        if(ratings.size!=1||ratings.single().getJSONObject("observation").optJSONArray("values")?.length()!=1)return null
        for(key in listOf("mask_calibration","identity_calibration","knownness_calibration","partition_calibration")){
            val rule=calibrated.optJSONObject(key)?:return null
            if(!rule.optBoolean("independent")||rule.optString("revision").isBlank()||!rule.has("evidence")||rule.isNull("evidence"))return null
        }
        // An unknown perceptual domain, missing K01, or ambiguous identity
        // is not an Original Character decision. Admit this route only when
        // the existing calibrated open-set result actually ruled out known
        // identities after the complete catalog comparison.
        if(subjects.length()==1){
            val subject=subjects.getJSONObject(0)
            val members=subject.getJSONArray("members")
            if(subject.isNull("identity")&&subject.optString("status")=="unknown-under-calibrated-scope"&&members.length()>0&&
                (0 until members.length()).all{i->
                    val member=members.getJSONObject(i);val hypothesis=member.optJSONObject("openSetHypothesis")
                    member.optBoolean("pageScanComplete")&&member.optString("status")=="unknown-under-calibrated-scope"&&
                        hypothesis!=null&&hypothesis.optString("state")=="supported-no-known-match"&&hypothesis.optBoolean("candidateCoverageComplete")&&
                        hypothesis.optInt("missingCandidateComparisons",-1)==0
                }){
                return CoreOwnerArtworkAnalysis.NativeRoute(knowledgePin(catalog),emptyList(),originalCharacter=true)
            }
        }
        return if(recognized.size==subjects.length())CoreOwnerArtworkAnalysis.NativeRoute(knowledgePin(catalog),recognized.map{it.second})else null

    }
}
