package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import org.json.JSONArray
import java.util.Locale

internal object NexusKnowledgeQuestions {
    data class CharacterLink(val namespace:String,val revision:String,val manifest:String)
    data class CatalogCharacter(val id:String,val name:String,val series:String?,val link:CharacterLink?)
    data class Answer(val heading:String,val facts:List<NexusKnowledgeQuestionSearch.Fact>,
                      val complete:Boolean,val note:String="",val matched:Long=facts.size.toLong(),
                      val characters:List<CatalogCharacter> = emptyList(),val next:NexusKnowledgeQuestionSearch.Cursor?=null,val shownBefore:Long=0L)
    private val p=NexusCorpusProtocol
    private val profiles=(1..7).map{"K0$it"}.toSet()
    private fun query(pin:NexusPrivateReviewSource.Binding,operation:String)=JSONObject().put("method","nativeQuery")
        .put("operation",operation).put("namespace",pin.namespace).put("revision",pin.revision)
    private fun checked(pin:NexusPrivateReviewSource.Binding,result:JSONObject){
        require(result.getString("revision")==pin.revision&&result.getString("namespace")==pin.namespace)
    }
    private fun <T> open(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal,readOnly:Boolean=false,use:(NativePackage)->T):T{
        val receipt=if(pin.kind=="knowledge")NexusKnowledgeFiles.metadata(c,pin)
            else if(pin.profile=="K07")NexusK07Transfer.resolve(c,pin.namespace,pin.sha)
            else NexusFirstFiles.receipt(c,pin.key)
        val actual=if(pin.kind=="knowledge")NexusKnowledgeFiles.binding(receipt) else NexusFirstFiles.binding(receipt)
        require(actual==pin)
        val target=if(receipt.optBoolean("workingK07"))NexusK07Transfer.working(c,receipt,s)
            else NexusPrivateReviewSource.file(c,pin)
        val admission=NexusNativeTaskOptions.parse(receipt.getJSONObject("opening").toString())
        val options=p.copy(admission.trust).put("compute",!readOnly&&pin.profile!="K07").put("edit",false).put("revision",pin.revision)
        if(receipt.optBoolean("workingK07"))options.put("canonicalRead",JSONObject().put("mode","prefix")
            .put("sha256",pin.sha).put("bytes",pin.bytes))
        else options.put("preservedBaselineSha256",pin.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        NexusNativeHost.initialize(c);NexusResidentBudget.requireOpening(c,options)
        val library=NexusNativeHost.workspaceLibrary(c)
        val native=try{NativePackage.openEmbedded(target,options.toString(),library)}
        catch(e:Exception){
            s.throwIfCanceled()
            if(!options.getBoolean("compute"))throw e
            // A study without a computation grant is still a readable file.
            // Keep the exact edition and use its ordinary read query only.
            NativePackage.openEmbedded(target,options.put("compute",false).toString(),library)
        }
        return native.use{reader->
            s.setOnCancelListener(reader::cancel)
            try{s.throwIfCanceled();use(reader)}finally{s.setOnCancelListener(null)}
        }
    }
    /** Gallery's read-only catalog projection. The exact K07 pin is
     * verified by the same reader as ordinary Knowledge consultation;
     * this grants no construction, edit or inference authority. */
    internal fun <T> galleryTaxonomy(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal,use:(NativePackage)->T):T {
        require(pin.profile=="K07"&&pin.kind in setOf("first","knowledge"))
        return open(c,pin,s){native->
            val cap=JSONObject(native.request("""{"method":"capabilities"}"""))
            require(cap.getString("authority")=="Authorized"&&cap.getString("profile")=="K07"&&
                cap.getString("namespace")==pin.namespace&&cap.getString("revision")==pin.revision&&
                !cap.getBoolean("compute")&&!cap.getBoolean("edit"))
            use(native)
        }
    }

    /** Exact signed read-only catalog lease for Creator teaching. The
     * callback cannot open an editor or inherit the living writer key. */
    internal fun <T> creatorTaxonomyStudy(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal,use:(NativePackage)->T):T{
        require(pin.profile=="K07"&&pin.kind=="first")
        return open(c,pin,s){native->
            val cap=JSONObject(native.request("""{"method":"capabilities"}"""))
            require(cap.getString("authority")=="Authorized"&&cap.getString("profile")=="K07"&&
                cap.getString("namespace")==pin.namespace&&cap.getString("revision")==pin.revision&&!cap.getBoolean("compute")&&!cap.getBoolean("edit"))
            use(native)
        }
    }

    /** Reopen exact installed methodology source without execution or edit
     * authority. The File Creator may inspect typed authored source, never
     * silently execute or modify the owner's methodology as training. */
    internal fun <T> creatorMethodologyStudy(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal,use:(NativePackage)->T):T{
        require(pin.profile=="K02"&&pin.kind=="knowledge")
        return open(c,pin,s,readOnly=true){native->
            val cap=JSONObject(native.request("""{"method":"capabilities"}"""))
            require(cap.getString("authority")=="Authorized"&&cap.getString("profile")=="K02"&&
                cap.getString("namespace")==pin.namespace&&cap.getString("revision")==pin.revision&&
                !cap.getBoolean("compute")&&!cap.getBoolean("edit"))
            use(native)
        }
    }

    /** Select only the source itself and its signed root card, not the
     * surrounding generated rules, and verify exact original UTF-8 bytes. */
    internal fun writtenMethodology(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal):String?{
        require(pin.kind=="knowledge"&&pin.profile=="K02")
        return open(c,pin,s){native->
            val row=NexusKnowledgeFiles.metadata(c,pin)
            val manifest=JSONObject(native.request(query(pin,"manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            checked(pin,manifest);require(manifest.getBoolean("complete")&&manifest.getString("manifestChunk")==row.getString("manifestChunk"))
            val root=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            fun value(id:String,path:String):Any?{
                s.throwIfCanceled()
                val response=JSONObject(native.request(query(pin,"get").put("kind","objects").put("id",id)
                    .put("pointer",path).put("limit",1).toString()))
                checked(pin,response);require(response.getBoolean("complete"))
                val records=response.getJSONArray("records");require(records.length()==1)
                val entry=records.getJSONObject(0);require(entry.getString("id")==id)
                return if(entry.optBoolean("present"))entry.opt("value")?.takeUnless{it==JSONObject.NULL}else null
            }
            val source=value(root,"/payload/data/methodology/writtenPolicy/source") as? String?:return@open null
            val rules=value(root,"/payload/content/methodology.rules") as? JSONArray
                ?:error("The written source has no signed Methodology rules roster.")
            val hashes=mutableListOf<String>()
            for(i in rules.length()-1 downTo 0){
                val id=rules.getString(i)
                if(value(id,"/type")=="methodology:written-source"){
                    val hash=value(id,"/payload/sourceSha256") as? String?:error("The original writing has no source fingerprint.")
                    require(p.sha.matches(hash));hashes+=hash
                }
            }
            // Older direct Creator editions carry the same authorized
            // original digest in their signed Methodology data instead.
            val authoredHash=value(root,"/payload/data/methodology/source") as? String
            verifyWrittenSource(source,hashes,authoredHash)
        }
    }
    internal fun verifyWrittenSource(source:String,cardHashes:List<String>,legacyHash:String?):String{
        val hashes=if(cardHashes.isEmpty()&&legacyHash!=null&&p.sha.matches(legacyHash))listOf(legacyHash)else cardHashes
        require(hashes.size==1&&p.sha.matches(hashes.single())&&p.digest(source)==hashes.single()){
            "The retained writing does not match its signed original source."
        }
        return source
    }
    fun ask(c:Context,pin:NexusPrivateReviewSource.Binding,text:String,s:CancellationSignal,after:NexusKnowledgeQuestionSearch.Cursor?=null):Answer{
        require(pin.profile in profiles&&pin.kind in setOf("knowledge","first"))
        require(text.isNotBlank())
        val answer=open(c,pin,s){native->
            if(pin.profile=="K07")catalog(c,native,pin,text,s,after)
            else study(c,native,pin,text,s,after)
        }
        // Unaccepted named source hypotheses belong only to the current
        // live Identification investigation, not a historical signed file.
        // Query exact name/URI after closing the canonical read session.
        if(pin.profile!="K07"||after!=null)return answer
        val extra=try{
            val active=preferredCatalog(NexusK07Transfer.catalogs(c,s))?.let(NexusFirstFiles::binding)
            if(active==pin){
                val regional=try{NexusPublicRegionHypothesis.exactQuestions(c,text,s)}
                    catch(cancel:android.os.OperationCanceledException){throw cancel}catch(_:Exception){s.throwIfCanceled();emptyList()}
                val ordinary=try{NexusOrdinaryE08Motifs.exactQuestions(c,text,s)}
                    catch(cancel:android.os.OperationCanceledException){throw cancel}catch(_:Exception){s.throwIfCanceled();emptyList()}
                regional+ordinary
            }else emptyList()
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){s.throwIfCanceled();emptyList()}
        if(extra.isEmpty())return answer
        return answer.copy(heading=if(answer.facts.isEmpty())"Unaccepted source hypotheses (not catalog facts)"else answer.heading,
            facts=answer.facts+extra,matched=answer.matched+extra.size,
            note=listOf(answer.note,"Separate unsigned source hypotheses and ordinary source-topic associations establish no canonical K07 identity or qualified recognition.")
                .filter(String::isNotBlank).joinToString(" "))
    }
    private fun study(c:Context,native:NativePackage,pin:NexusPrivateReviewSource.Binding,text:String,s:CancellationSignal,after:NexusKnowledgeQuestionSearch.Cursor?):Answer{
        fun call(q:JSONObject):JSONObject{s.throwIfCanceled();return JSONObject(native.request(q.toString())).also{s.throwIfCanceled()}}
        require(after==null||after.scope in setOf("typed","scan"))
        val capability=call(JSONObject().put("method","capabilities"))
        checked(pin,capability)
        require(capability.getString("profile")==pin.profile&&!capability.getBoolean("edit"))
        // The acquired file-owned resolver is useful when it can answer a
        // typed query. No mutation, production or web action can run here.
        val conversational=if(after?.scope=="scan")null else runCatching{
            call(JSONObject().put("method","conversationResolve").put("namespace",pin.namespace).put("revision",pin.revision)
                .put("utterance",text).put("questionOnly",true).put("selection",JSONObject.NULL)
                .put("context",JSONObject().put("locale",Locale.getDefault().toLanguageTag())))
        }.getOrNull()
        s.throwIfCanceled()
        if(conversational?.optString("state")=="answered"&&conversational.optString("revision")==pin.revision){
            val search=NexusKnowledgeQuestionSearch.Collector(text,check=s::throwIfCanceled,after=after,scope="typed")
            val result=conversational.getJSONObject("answer").getJSONObject("result")
            val records=if(result.optString("namespace")==pin.namespace&&result.optString("revision")==pin.revision)
                result.optJSONArray("records")?:JSONArray() else JSONArray()
            for(i in 0 until records.length()){
                val row=records.getJSONObject(i)
                val id=row.optString("id",row.optString("object"))
                val value=row.opt("value")
                val path=row.optString("pointer")
                if(id.isNotBlank()&&value!=null&&value!=JSONObject.NULL &&
                    (value is String||value is Number||value is Boolean)){
                    val label=path.substringAfterLast('/').ifBlank{"Stored value"}
                    search.exactFact(label,value.toString(),id,path)
                }else if(id.isNotBlank()&&value!=null&&value!=JSONObject.NULL&&row.has("pointer")){
                    search.field(id,path,path.substringAfterLast('/').ifBlank{"Stored value"},value)
                }else search.record(row)
            }
            if(result.optBoolean("complete")&&search.matched>0){
                return Answer("Answer from the file",search.facts(),true,matched=search.matched,next=search.next(),shownBefore=after?.shown?:0L)
            }
            // An incomplete typed query cannot hide the remainder of the
            // signed file. The ordinary evidence traversal below has its
            // own stable ranking and page continuation.

        }
        require(after?.scope!="typed"){"The original typed answer could not be reopened; retry this exact page."}
        // Older signed studies may have no acquired resolver yet. The
        // exact read-only scan is now durably indexed by selected signed
        // revision and query. Process every leaf once per query; a later
        // page or interrupted process resumes its exact cursor rather than
        // re-reading all of the earlier native semantic records.
        val kinds=listOf("assertions","relations","objects")
        return NexusKnowledgeQuestionIndex(c,pin,text,s).use{cache->
            var size=16
            while(true){
                s.throwIfCanceled()
                val state=cache.state()
                if(state.complete)break
                val kind=kinds.getOrNull(state.kind)?:error("Invalid retained Knowledge scan frontier")
                val request=query(pin,"scan").put("kind",kind).put("limit",size)
                state.cursor?.let{request.put("cursor",JSONObject(it))}
                val page=try{call(request)}catch(e:Exception){
                    s.throwIfCanceled()
                    if(size>1){size=maxOf(1,size/2);continue}
                    // Exact preceding pages remain available and the old
                    // current cursor will retry, not silently skip a record.
                    break
                }
                checked(pin,page)
                val rows=page.getJSONArray("records")
                val next=page.optJSONObject("next")?.toString()
                if(next!=null&&next==state.cursor||next==null&&!page.optBoolean("complete"))break
                val nextKind=if(next==null)state.kind+1 else state.kind
                val complete=nextKind==kinds.size
                try{
                    cache.append(state,nextKind,next,complete){write->
                        val index=NexusKnowledgeQuestionSearch.Collector(text,check=s::throwIfCanceled,writeMatch=write)
                        for(i in 0 until rows.length()){
                            s.throwIfCanceled()
                            val row=rows.getJSONObject(i)
                            index.record(row,kind)
                            if(kind=="relations"&&row.optJSONObject("ports")!=null){
                                val role=row.optString("role",row.optString("type"))
                                if(NexusKnowledgeQuestionSearch.match(NexusKnowledgeQuestionSearch.terms(text),role,role)>0){
                                    val ports=row.getJSONObject("ports")
                                    for(port in ports.keys()){
                                        val id=ports.optString(port);if(id.isBlank())continue
                                        val endpoint=runCatching{
                                            val record=call(query(pin,"get").put("kind","objects").put("id",id))
                                            checked(pin,record);record.getJSONArray("records").optJSONObject(0)
                                        }.getOrNull()
                                        s.throwIfCanceled()
                                        val payload=endpoint?.optJSONObject("payload")?:endpoint
                                        val label=listOf("name","title","label","canonicalName","canonicalForm").firstNotNullOfOrNull{
                                            (payload?.opt(it) as? String)?.takeIf(String::isNotBlank)
                                        }
                                        index.fact("$role · $port",if(label==null)id else "$label ($id)",row.getString("id"),
                                            "/ports/"+port.replace("~","~0").replace("/","~1"))
                                    }
                                }
                            }
                        }
                    }
                }catch(e:Exception){
                    s.throwIfCanceled()
                    // A failed transaction, resource grant or native read
                    // has not advanced the signed scan frontier.
                    break
                }
            }
            val result=try{cache.page(after)}catch(_:NexusKnowledgeQuestionIndex.InvalidDerivedEvidence){
                cache.invalidateDerived()
                return@use Answer("Retained search proof changed",emptyList(),false,
                    "Only the private derived search index was reset. Retry to read the same signed Knowledge; no original was changed.")
            }
            val note=when{
                result.resourceLimited->"The complete matching fields remain indexed. This page is limited by current available workspace; continue or retry when memory is available."
                !result.complete->"Verified matching fields are retained; the unfinished signed read resumes from its exact previous cursor when this question is retried."
                result.facts.isEmpty()->"Try a more specific term or the name of a field in this Knowledge file."
                else->"These are retrieved passages, not generated conclusions."
            }
            Answer(if(result.facts.isEmpty()&&result.complete)"No matching stored fact"else if(result.facts.isEmpty())"Search incomplete"else "Relevant stored facts",
                result.facts,result.complete,note,result.matched,next=result.next,shownBefore=after?.shown?:0L)
        }
    }
    internal fun preferredCatalog(rows:List<JSONObject>):JSONObject?{
        val active=rows.filter{it.optBoolean("workingK07")}
        return if(active.isNotEmpty())active.singleOrNull() else rows.singleOrNull()
    }
    /** Only the actual signed association can open an existing K01. No
     * similarly named file or newer revision may be substituted. */
    internal fun characterLink(row:JSONObject):CharacterLink?{
        if(row.optString("canonicalNamespace")!="CH"||row.optString("associationStatus")!="associated"||row.optString("lifecycle")=="retired")return null
        val source=row.optJSONObject("character")?:return null
        val namespace=source.optString("namespace");val revision=source.optString("revision");val manifest=source.optString("manifestChunk")
        return if(p.uuid.matches(namespace)&&p.sha.matches(revision)&&p.sha.matches(manifest))
            CharacterLink(namespace,revision,manifest) else null
    }
    internal fun seriesIds(row:JSONObject):List<String>{
        val relationships=row.optJSONArray("relationships")?:JSONArray()
        return (listOf(row.optString("scope"),row.optString("series_code"),row.optString("series"))+
            (0 until relationships.length()).mapNotNull{relationships.optJSONObject(it)?.optJSONObject("target")
                ?.takeIf{it.optString("canonicalNamespace")=="SE"}?.optString("canonicalId")})
            .filter{it.matches(Regex("SE[0-9]+"))}.distinct()
    }
    private fun catalog(c:Context,native:NativePackage,pin:NexusPrivateReviewSource.Binding,text:String,s:CancellationSignal,after:NexusKnowledgeQuestionSearch.Cursor?):Answer{
        fun call(mode:String,configure:(JSONObject)->Unit={}):JSONObject{
            s.throwIfCanceled()
            val q=query(pin,"canonicalCatalog").put("mode",mode);configure(q)
            return JSONObject(native.request(q.toString())).also{result->
                s.throwIfCanceled();checked(pin,result)
                require(!result.getBoolean("ownerWrite")&&result.getString("canonicalAuthority")=="pinned-signed-K07")
            }
        }
        val families=call("namespaces").getJSONArray("entries")
        val definitions=(0 until families.length()).map(families::getJSONObject).filter{it.optString("state")=="active"}
        val wanted=NexusKnowledgeQuestionSearch.terms(text)
        val matchedFamilies=definitions.filter{row->
            val names=row.optJSONObject("definition")?.optJSONArray("names")?:JSONArray()
            val labels=(0 until names.length()).map{names.optString(it)}+row.optString("canonicalNamespace")
            labels.any{label->val t=NexusKnowledgeQuestionSearch.tokens(label)
                t.isNotEmpty()&&t.all{word->wanted.any{it==word||it==word+"s"||word==it+"s"}}}
        }
        val countQuestion=NexusKnowledgeQuestionSearch.countQuestion(text)
        val wholeFamilies=if(countQuestion)definitions.filter{row->
            val names=row.optJSONObject("definition")?.optJSONArray("names")?:JSONArray()
            val labels=(0 until names.length()).map{names.optString(it)}+row.optString("canonicalNamespace")
            NexusKnowledgeQuestionSearch.unqualifiedCount(text,labels)
        }else emptyList()
        if(wholeFamilies.size==1){
            val facts=wholeFamilies.map{row->
                val names=row.optJSONObject("definition")?.optJSONArray("names")
                val label=names?.optString(0)?.takeIf{it.isNotBlank()}?:row.getString("canonicalNamespace")
                NexusKnowledgeQuestionSearch.Fact(label,row.getLong("count").toString(),row.getString("canonicalNamespace"),"/count")
            }
            return Answer("Stored catalog counts",facts,true,"This is the retained family record count in the selected catalog, not a filtered or worldwide count.")
        }
        val names=NexusKnowledgeQuestionSearch.catalogNames(text)
        val codes=matchedFamilies.map{it.getString("canonicalNamespace")}
        val countQualifier=NexusKnowledgeQuestionSearch.catalogCountQualifier(text)
        val countNote=if(countQuestion)"A complete count for that requested scope could not be established from the index. Related entries are not a count." else ""
        // Field names can identify an attribute family without implying that
        // the subject itself is a tag rather than a Character.
        val subjectQuery=NexusKnowledgeQuestionSearch.catalogSubject(text)!=null
        val lookupCodes=if(subjectQuery)(codes+"CH").distinct() else codes
        require(after==null||after.scope=="catalog")
        val catalogFamilies=if(lookupCodes.isEmpty())definitions.map{it.getString("canonicalNamespace")}.filter{it!="SE"}
            else lookupCodes.filter{it!="SE"}
        val ordinary=catalogFamilies.distinct().sorted().flatMap{code->names.map{code to it}}
        val series=if(codes.isEmpty()||"SE" in codes||countQualifier!=null)names.map{"SE" to it}else emptyList()
        val requests=ordinary+series
        val fastEnd=1+ordinary.size
        return NexusKnowledgeQuestionIndex(c,pin,text,s,"catalog").use{cache->
            // Usually the existing signed batch point lookup resolves the
            // whole question in one request. Large ambiguous names fall
            // through to bounded exact alias posting ranges instead of
            // retaining an unbounded set or returning a partial answer.
            fun entry(row:JSONObject,index:NexusKnowledgeQuestionSearch.Collector){
                val code=row.optString("canonicalNamespace")
                val id=row.optString("canonicalId",row.optString("code"))
                require(code.isNotBlank()&&id.isNotBlank())
                val label=row.optString("canonicalName",row.optString("canonical_name",id))
                val source=row.optString("object",id)
                if(!cache.markCatalog(code,id,source))return
                index.exactFact(label,id,source,"/payload/canonicalId")
                val attributes=row.optJSONObject("attributes")
                if(attributes!=null)for(family in attributes.keys()){
                    s.throwIfCanceled()
                    val attribute=attributes.optJSONObject(family)?:continue
                    val definition=definitions.firstOrNull{it.optString("canonicalNamespace")==family}
                    val fieldName=definition?.optJSONObject("definition")?.optJSONArray("names")?.optString(0)?.takeIf{it.isNotBlank()}?:family
                    val status=attribute.optString("status");if(status.isBlank())continue
                    val values=attribute.optJSONArray("values")?:JSONArray()
                    val observed=buildList{for(i in 0 until values.length())(values.opt(i) as? String)?.let{add(it)}}
                    val value=if(observed.isEmpty())status else observed.joinToString(", "){term->
                        // Resolve the exact typed family+ID, not another
                        // equal-sounding alias. The canonical code remains
                        // visible when its optional name cannot be retrieved.
                        val name=try{
                            val response=call("get"){q->q.put("canonicalNamespace",family).put("canonicalId",term)}
                            val rows=response.getJSONArray("entries")
                            (0 until rows.length()).map(rows::getJSONObject).singleOrNull{it.optString("canonicalId")==term}
                                ?.optString("canonicalName")?.takeIf{it.isNotBlank()}
                        }catch(e:Exception){s.throwIfCanceled();null}
                        name?.let{"$it ($term)"}?:term
                    }+" · "+status
                    index.exactFact("$label · $fieldName",value,source,"/payload/attributes/"+family.replace("~","~0").replace("/","~1"))
                }
                index.record(JSONObject().put("id",source).put("type",label).put("payload",row),"catalog",
                    specificQuestion=text+" "+label,exclude=setOf("/payload/canonicalId","/payload/canonicalName"))
                if(countQuestion||code!="CH"||row.optString("lifecycle")=="retired"||!id.matches(Regex("CH[0-9]+"))||label.isBlank())return
                val link=characterLink(row)
                if(link!=null){cache.storeCharacter(source,id,label,"",link);return}
                if(row.optString("associationStatus") !in setOf("unassociated","unknown")&&
                    !(row.optString("associationStatus")=="conflicted"&&row.optString("status")=="owner-source-correction-unresolved"&&row.isNull("character")))return
                for(seriesId in seriesIds(row))cache.storeCharacter(source,id,label,seriesId,null)
            }
            var limit=32
            while(true){
                s.throwIfCanceled()
                val state=cache.state()
                if(state.complete)break
                if(state.kind==0){
                    val fast=if(ordinary.isNotEmpty()&&names.size in 1..64)try{
                        call("questionLookup"){q->q.put("names",JSONArray(names)).put("families",JSONArray(catalogFamilies))}
                            .takeIf{it.optBoolean("complete")}
                    }catch(e:Exception){s.throwIfCanceled();null}else null
                    val next=if(fast!=null)fastEnd else 1
                    try{cache.append(state,next,null,next>requests.size){write->
                        if(fast!=null){
                            val rows=fast.getJSONArray("entries")
                            val index=NexusKnowledgeQuestionSearch.Collector(text,check=s::throwIfCanceled,scope="catalog",writeMatch=write)
                            for(i in 0 until rows.length()){s.throwIfCanceled();entry(rows.getJSONObject(i),index)}
                        }
                    }}catch(e:Exception){s.throwIfCanceled();break}
                    continue
                }
                val request=requests.getOrNull(state.kind-1)?:error("Invalid retained catalog query plan")
                val result=try{
                    call("questionLookupPage"){q->
                        q.put("canonicalNamespace",request.first).put("name",request.second).put("limit",limit)
                        state.cursor?.let{q.put("cursor",JSONObject(it))}
                    }
                }catch(e:Exception){
                    s.throwIfCanceled()
                    if(limit>1){limit=maxOf(1,limit/2);continue}
                    // Older native readers can still answer complete point
                    // lookups. An incomplete result never discharges a range.
                    if(state.cursor!=null)break
                    try{if(request.first=="SE")call("resolve"){q->q.put("canonicalNamespace","SE").put("name",request.second)}
                        else call("questionLookup"){q->q.put("names",JSONArray(listOf(request.second))).put("families",JSONArray(listOf(request.first)))}
                    }catch(e2:Exception){s.throwIfCanceled();break}
                }
                val returned=result.getJSONArray("entries")
                val next=result.optJSONObject("next")?.toString()
                if(next!=null&&next==state.cursor||next==null&&!result.optBoolean("complete"))break
                val nextKind=if(next==null)state.kind+1 else state.kind
                try{cache.append(state,nextKind,next,nextKind>requests.size){write->
                    val index=NexusKnowledgeQuestionSearch.Collector(text,check=s::throwIfCanceled,scope="catalog",writeMatch=write)
                    for(i in 0 until returned.length()){s.throwIfCanceled();entry(returned.getJSONObject(i),index)}
                }}catch(e:Exception){s.throwIfCanceled();break}
            }
            val result=try{cache.page(after)}catch(_:NexusKnowledgeQuestionIndex.InvalidDerivedEvidence){
                cache.invalidateDerived()
                return@use Answer("Retained catalog search proof changed",emptyList(),false,"Retry the same signed query; no original was changed.")
            }
            val count=cache.catalogSize()
            val characters=mutableListOf<CatalogCharacter>()
            var linksComplete=true
            if(!countQuestion)for(card in cache.characters(result.facts.map{it.source}.toSet())){
                s.throwIfCanceled()
                if(card.namespace!=null&&card.revision!=null&&card.manifest!=null){
                    characters+=CatalogCharacter(card.id,card.name,null,CharacterLink(card.namespace,card.revision,card.manifest));continue
                }
                val label=try{
                    val work=call("get"){q->q.put("canonicalNamespace","SE").put("canonicalId",card.series)}
                    val rows=work.getJSONArray("entries")
                    (0 until rows.length()).map(rows::getJSONObject).singleOrNull{it.optString("canonicalId")==card.series}
                        ?.let{it.optString("canonicalName",it.optString("name"))}?.takeIf{it.isNotBlank()}
                }catch(e:Exception){s.throwIfCanceled();linksComplete=false;null}
                if(label!=null)characters+=CatalogCharacter(card.id,card.name,label,null)
            }
            val note=when{
                countQuestion->countNote
                !result.complete->"Verified matches remain available; the exact signed alias scan continues when this question is retried."
                result.resourceLimited->"The matching catalog remains indexed; this page is limited by current workspace."
                else->"Entries and associations come from the selected signed K07 revision."
            }
            val heading=if(countQuestion)"Count unavailable · related catalog evidence"else if(count==0L&&result.complete)"No exact catalog match"else if(count>1)"Matching catalog entries"else "Catalog entry"
            Answer(heading,result.facts,result.complete&&linksComplete,note,matched=result.matched,
                characters=characters.distinct(),next=result.next,shownBefore=after?.shown?:0L)
        }

    }
}
