package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.NexusCharacterNeeds
import com.ailm.android.runtime.StandaloneRuntime
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject

/** A bounded native work slice over durable, identity-keyed Library needs.
 * File existence and independent downstream quality remain separate facts. */
internal object NexusKnowledgeAutonomy {
    private val p=NexusCorpusProtocol
    internal fun rosterRegistered(c:Context,entries:Collection<Pair<String,String>>){
        if(entries.isEmpty())return
        val valid=entries.filter{(series,character)->series.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))&&
            character.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))}
        if(valid.isEmpty())return
        StandaloneRuntime.initialize(c)
        LocalDatabase(c).use{db->NexusCharacterNeeds(db).apply{install();roster(valid)}}
    }
    internal fun signerAvailable(c:Context,namespace:String){
        LocalDatabase(c).use{db->NexusCharacterNeeds(db).apply{install();wakeNamespace(namespace)}}
    }
    fun requestCharacter(c:Context,series:String,character:String,imageIds:List<Int>,signal:CancellationSignal):JSONObject{
        require(series.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))&&character.matches(Regex("CH[0-9]+(?:-[0-9]+)?")))
        val signed=if(imageIds.isEmpty())NexusK07Transfer.characterLookup(c,character,series,signal,exactIds=true).singleOrNull()
            ?:error("Exact current signed Character and Series association unavailable") else null
        StandaloneRuntime.initialize(c)
        return LocalDatabase(c).use{db->
            val query=NexusCharacterNeeds(db);query.install()
            for(id in imageIds.distinct()){
                signal.throwIfCanceled()
                val source=checkNotNull(query.current(id,signal)){"Unverified Character source"}
                require(source.series==series&&source.character==character&&original(c,source)!=null)
            }
            if(signed!=null){
                NexusKnowledgeQuestions.characterLink(signed.getJSONObject("character"))?.let{
                    NexusKnowledgeFiles.resolveAssociatedCharacter(c,it,signal)
                }?.let{retained->
                    val head=NexusKnowledgeFiles.current(c,retained.getString("namespace"))
                    if(head!=null)query.bindExisting(series,character,head.getString("namespace"))
                }
            }
            query.request(series,character)
            status(c,query,series,character)
        }
    }
    fun characterStatus(c:Context,series:String,character:String):JSONObject=LocalDatabase(c).use{db->
        val query=NexusCharacterNeeds(db);query.install();status(c,query,series,character)
    }
    private fun status(c:Context,query:NexusCharacterNeeds,series:String,character:String):JSONObject=
        query.status(series,character).apply{
            optString("namespace").takeIf(p.uuid::matches)?.let{namespace->
                NexusKnowledgeFiles.current(c,namespace)?.let{row->
                    val conflict=contradicted(c,row,CancellationSignal())
                    put("revision",row.getString("revision")).put("sha256",row.getString("sha256"))
                    put("contradicted",conflict).put("usable",!conflict)
                    if(conflict)put("state","awaiting-correction")
                    put("independentDownstreamWitnesses",if(conflict)0 else query.witnessCount(namespace,row.getString("revision")))
                    put("independentAdmission",row.optBoolean("independentCreatorAdmitted")||row.optBoolean("collectionIndependentlyAdmitted"))
                }
            }
        }
    private fun original(c:Context,s:NexusCharacterNeeds.Source):Uri?{
        if(s.account==null)return Uri.parse(s.uri).takeUnless{it.authority==FgTeraboxDocumentsProvider.AUTHORITY}
        if(!NduSettings.hasAccount(c,s.account))return null
        return FgTeraboxDocumentsProvider.uriForAccountVersion(s.account,checkNotNull(s.path),s.size,
            checkNotNull(s.fileId),s.modified,checkNotNull(s.md5))
    }
    private fun existing(c:Context,s:NexusCharacterNeeds.Source,signal:CancellationSignal):JSONObject?=
        existing(c,s.name,s.character,s.seriesName,signal)
    internal fun existing(c:Context,name:String,character:String,seriesName:String,signal:CancellationSignal):JSONObject?{
        val filter=NexusResultIndex.Filter(profile="K01",knowledgeOnly=true,query=name)
        var cursor:NexusResultIndex.Cursor?=null
        do{
            signal.throwIfCanceled()
            val page=NexusResultIndex.page(c,filter,cursor,32)
            for(item in page.items){
                val row=NexusKnowledgeFiles.current(c,item.ref.id)?:continue
                if(row.optString("directReferenceIdentity")==character&&row.optString("directReferenceSeries")==seriesName&&!contradicted(c,row,signal))return row
            }
            cursor=page.next
            if(cursor==null)require(!page.incomplete){"Incomplete retained Knowledge inventory"}
        }while(cursor!=null)
        return null
    }
    internal fun checkEvidence(c:Context,proof:JSONArray,signal:CancellationSignal){
        LocalDatabase(c).use{db->
            val source=NexusCharacterNeeds(db)
            for(i in 0 until proof.length()){
                signal.throwIfCanceled()
                val row=proof.getJSONObject(i);val live=source.current(row.getInt("image"),signal)
                require(live!=null&&live.sha==row.getString("sha")&&live.character==row.getString("character")&&
                    live.series==row.getString("series")&&original(c,live)!=null){"Autonomous study source identity or original changed"}
                if(row.has("characterStudyRole")){
                    require(live.confirmed&&row.optBoolean("ownerConfirmed")&&live.proof==row.getString("receiptProof")){
                        "The independently confirmed Character observation changed; inferred membership cannot teach a new appearance"}
                    if(row.getString("characterStudyRole")==NexusCharacterVariationStudy.POSITIVE){
                        val pinned=row.getJSONObject("downstreamK01")
                        require(source.observeDownstream(live,pinned.getString("namespace"),pinned.getString("revision"),pinned.getString("sha256"))){"Actual withheld E08 recognition evidence changed"}
                    }
                }
            }
        }
    }
    /** Only initial exact signed source custody may revoke an automatic association.
     * Studied evidence can suspend use without claiming the initial source was wrong. */
    internal fun correction(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject?{
        if(!(row.optBoolean("autonomousLibrarySource")||row.optBoolean("autonomousPublicRosterSource"))||row.optBoolean("independentCreatorAdmitted")||
            row.optBoolean("collectionIndependentlyAdmitted"))return null
        val current=NexusKnowledgeFiles.current(c,row.getString("namespace"))?:return null
        if(current.optString("sha256")!=row.optString("sha256")||current.optBoolean("independentCreatorAdmitted")||
            current.optBoolean("collectionIndependentlyAdmitted"))return null
        val roots=row.optJSONArray("sourceOriginals")?:return null
        return LocalDatabase(c).use{db->
            val query=NexusCharacterNeeds(db)
            (0 until roots.length()).firstNotNullOfOrNull{query.correctionWitness(roots.getString(it),row.getString("directReferenceIdentity"),signal)}
        }
    }
    internal fun contradicted(c:Context,row:JSONObject,signal:CancellationSignal):Boolean{
        if(row.optBoolean("provisionalUnresolvedCharacter"))return NexusUnknownCharacterKnowledge.contradicted(c,row,signal)
        if(!(row.optBoolean("autonomousLibrarySource")||row.optBoolean("autonomousPublicRosterSource"))||row.optBoolean("independentCreatorAdmitted")||
            row.optBoolean("collectionIndependentlyAdmitted"))return false
        val roots=row.optJSONArray("sourceOriginals")?:return false
        return LocalDatabase(c).use{db->
            val query=NexusCharacterNeeds(db)
            val studied=runCatching{query.evidenceForNamespace(row.getString("namespace"))}.getOrDefault(emptyList())
                .flatMap{raw->val array=if(raw.isBlank())JSONArray()else JSONArray(raw)
                    (0 until array.length()).map(array::getJSONObject).filter{it.optString("studyOutcome")=="evolved"&&it.optString("characterStudyRole")!="heldout-negative"}.map{it.getString("sha")}}
            ((0 until roots.length()).map(roots::getString)+studied).distinct().any{
                query.contradiction(it,row.getString("directReferenceIdentity"),signal)
            }
        }
    }
    /** An already authorized living roster can supply exact public
     * reference evidence for a named, active missing Character project.
     * Its provider identity must be signed and current: no name search is
     * initiated for private or unresolved observations. Library alternatives
     * take precedence even when access to their original is uncertain. */
    private fun publicRoster(c:Context,match:JSONObject,signal:CancellationSignal):NexusDirectReferenceCreator.PublicRosterPlan?{
        val binding=NexusPublicCharacterEvidence.binding(match)?:return null
        if(!NexusK07RosterWatch.automatic(c))return null
        val opening=NexusK07LivingIndex.opening(c,signal)
        if(opening.grant.namespace!=binding.taxonomyNamespace)return null
        val watch=NexusPublicCharacterEvidence.matchingWatch(binding,opening.identity,NexusK07RosterWatch.rows(c))?:return null
        val row=NexusK07RosterWatch.read(c,watch)?:return null
        return NexusDirectReferenceCreator.PublicRosterPlan(binding,watch,opening.identity,row.optString("locale").ifBlank{"en"})
    }
    private fun buildPublic(c:Context,needs:NexusCharacterNeeds,need:NexusCharacterNeeds.Need,
                            match:JSONObject,history:String,signal:CancellationSignal,owned:Pair<Uri,NexusCharacterNeeds.Source>?=null):Boolean{
        val plan=publicRoster(c,match,signal)?:return false
        // Explicit current task and no source that could already meet it.
        // Partial/uncertain local access must not authorize duplicate retrieval.
        if(!needs.stillCurrent(need)||owned==null&&needs.sources(need,0,1,signal).isNotEmpty())return false
        fun current(){
            signal.throwIfCanceled()
            require(needs.stillCurrent(need)){"Character need or existing original changed"}
            if(owned==null)require(needs.sources(need,0,1,signal).isEmpty()){"An existing original became available"}
            else {
                val (uri,source)=owned
                val live=needs.current(source.image,signal)
                require(live!=null&&live.sha==source.sha&&live.proof==source.proof&&live.series==need.series&&
                    live.character==need.character&&original(c,live)==uri){"Exact existing source changed"}
            }
            val exact=NexusK07Transfer.characterLookup(c,need.character,need.series,signal,exactIds=true).singleOrNull()
                ?:error("Exact public roster association changed")
            require(publicRoster(c,exact,signal)==plan){"Roster source or permission changed"}
        }
        try{
            current()
            val b=plan.binding
            val prior=if(history.isBlank())JSONArray()else JSONArray(history)
            val previous=(0 until prior.length()).map(prior::getJSONObject).lastOrNull{it.has("incompletePublicSourceSet")}
                ?.optString("incompletePublicSourceSet")?.takeIf(p.sha::matches)
            val member=NexusDirectCharacterLookup.Member(b.name,b.seriesName,b.character,null,indexed=match)
            val localProof=owned?.second?.let{source->JSONObject().put("sha256",source.sha).put("proof",source.proof).put("imageId",source.image)
                .put("series",source.series).put("character",source.character).put("ownerConfirmed",source.confirmed)}
            val row=NexusDirectReferenceCreator.run(c,"K01",b.name,"Current missing Character: construct from independently attributed roster visual evidence.",
                b.seriesName,b.character,listOfNotNull(owned?.first),member,null,"autonomous-roster:"+b.series+":"+b.character,signal,
                libraryRoots=owned?.let{mapOf(it.first to it.second.sha)},publicRoster=plan,publicRosterLocalProof=localProof,
                previousPublicSourceSet=previous,recheck=::current)
            require(row.optString("profile")=="K01"&&row.optString("directReferenceIdentity")==need.character&&
                row.optBoolean("autonomousPublicRosterSource")&&!row.optBoolean("independentCreatorAdmitted"))
            needs.finish(need,"retained-public-native",row.getString("namespace"),history,
                "Native working Character retained from exact attributed public originals; independent acceptance remains separate",0L)
            return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(failure:NexusDirectReferenceCreator.InsufficientPublicCharacterEvidence){
            // A new roster update can wake this task, but never repeatedly
            // download the same inadequate image set for every idle turn.
            val prior=if(history.isBlank())JSONArray()else JSONArray(history)
            val updated=JSONArray((0 until prior.length()).map(prior::getJSONObject).filterNot{it.has("incompletePublicSourceSet")})
            failure.sourceSet?.let{updated.put(JSONObject().put("incompletePublicSourceSet",it))}
            needs.finish(need,"waiting-public-source",null,updated.toString(),
                "No two distinct attributed originals for current signed roster identity",7L*24*60*60*1000)
            return true
        }
    }
    /** Current exact recognition receipts from every admitted ordinary
     * original can supply downstream usage evidence, without re-reading
     * images or relying on the first page of an unrelated teaching selection.
     * The original used to construct/evolve that Character is never counted
     * as independent downstream evidence by this route. */
    private fun advanceWitnesses(c:Context,needs:NexusCharacterNeeds,signal:CancellationSignal):Boolean{
        val bootstrapped=needs.bootstrapWitnesses(128)
        val rows=needs.nextWitnesses(24)
        val selected=mutableMapOf<String,JSONObject?>()
        val usedRoots=mutableMapOf<String,Set<String>?>()
        for(work in rows){
            signal.throwIfCanceled()
            try{
            val source=needs.current(work.image,signal)
            val pin=source?.let(needs::witnessPin)
            if(source!=null&&pin!=null&&p.uuid.matches(pin.namespace)){
                val row=if(selected.containsKey(pin.namespace))selected[pin.namespace] else
                    NexusKnowledgeFiles.current(c,pin.namespace).also{selected[pin.namespace]=it}
                if(row==null){needs.deferWitness(work,60L*60*1000);continue}
                if(row.optString("profile")=="K01"&&row.optString("revision")==pin.revision&&
                    row.optString("sha256")==pin.sha&&row.optString("directReferenceIdentity",source.character)==source.character){
                    val roots=if(usedRoots.containsKey(pin.namespace))usedRoots[pin.namespace]else run{
                        val explicit=row.optJSONArray("sourceOriginals")
                        val result=if(explicit==null)null else (0 until explicit.length()).map(explicit::getString).toMutableSet().apply{
                            for(history in needs.evidenceForNamespace(pin.namespace)){
                                if(history.isBlank())continue
                                val records=JSONArray(history)
                                for(i in 0 until records.length())records.getJSONObject(i).optString("sha").takeIf(p.sha::matches)?.let{add(it)}
                            }
                        }
                        usedRoots[pin.namespace]=result;result
                    }
                    if(roots.isNullOrEmpty()){needs.deferWitness(work,24L*60*60*1000);continue}
                    if(source.sha !in roots)needs.observeDownstream(source,pin.namespace,pin.revision,pin.sha)
                }
            }
            // Compare-and-delete exact queue sequence; a newer source proof
            // generated during consultation survives and is examined later.
            needs.finishWitness(work)
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(pressure:NexusPhoneBudget.NotReady){throw pressure}
            catch(_:Exception){signal.throwIfCanceled();needs.deferWitness(work,60L*60*1000)}
        }
        return bootstrapped||rows.isNotEmpty()
    }
    /** Rotate through the full set of independently due knowledge routes;
     * one empty or temporarily unavailable route cannot terminate the
     * surrounding autonomous activation. */
    internal fun domainOrder(first:Int):List<Int> = (0 until 6).map{(Math.floorMod(first,6)+it)%6}
    fun runSlice(c:Context,stop:()->Boolean):Boolean{
        val power=AppPower.ticket(c)
        if(stop()||!AppPower.current(c,power))return false
        val signal=CancellationSignal()
        val watcher=Thread{
            try{while(!Thread.currentThread().isInterrupted&&!signal.isCanceled){
                if(stop()||!AppPower.current(c,power)){signal.cancel();return@Thread}
                Thread.sleep(150)
            }}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}
        try{
            StandaloneRuntime.initialize(c)
            val observations=try{NexusKnowledgeObservationQueue.advance(c,signal)}
                catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){false}
            val turns=c.getSharedPreferences("nexus-knowledge-autonomy-turn",Context.MODE_PRIVATE)
            for(domainTurn in domainOrder(turns.getInt("domain",0))){
                signal.throwIfCanceled()
                check(turns.edit().putInt("domain",(domainTurn+1)%6).commit())
                try{
                if(domainTurn==1){
                    val styleTurn=turns.getInt("styleLibraryTurn",0)%4
                    check(turns.edit().putInt("styleLibraryTurn",(styleTurn+1)%4).commit())
                    val work=listOf<()->Boolean>({NexusLibraryStyleDiscovery.runSlice(c,signal)},
                        {NexusProjectStyleDetail.runSlice(c,signal)},{NexusObservedKnowledgeDiscovery.runSlice(c,signal)},
                        {NexusLibraryStyleDiscovery.runThemeSlice(c,signal)})
                    // A missing producer, signer or inaccessible original is
                    // local to one study route, never the entire Knowledge lane.
                    if((0..3).any{index->
                        try{work[(styleTurn+index)%4]()}catch(cancel:OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();false}
                    })return true
                }
                if(domainTurn==2){
                    val motionTurn=turns.getBoolean("ordinaryMotionTurn",false)
                    check(turns.edit().putBoolean("ordinaryMotionTurn",!motionTurn).commit())
                    fun motion()=try{NexusOrdinaryMotionDiscovery.runSlice(c,signal)}
                        catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
                    fun artists():Boolean{
                        val found=try{NexusObservedArtistDiscovery.discover(c,signal)}
                            catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
                        val studied=try{NexusObservedArtistDiscovery.runSlice(c,signal)}
                            catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
                        return studied||found
                    }
                    if(motionTurn&&motion())return true
                    if(artists())return true
                    if(!motionTurn&&motion())return true
                }
                if(domainTurn==3&&NexusOriginalCharacterDesign.runSlice(c,signal))return true
                if(domainTurn==4){
                    val turn=turns.getInt("namedTaxonomyTurn",0)%6
                    check(turns.edit().putInt("namedTaxonomyTurn",(turn+1)%6).commit())
                    fun safe(work:()->Boolean)=try{work()}catch(cancel:OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();false}
                    val work=listOf<()->Boolean>({NexusObservedTaxonomyDiscovery.runSlice(c,signal)},
                        {NexusE08RawApertures.investigateUnlabeled(c,signal)},{NexusGroundedOpenConcepts.runSlice(c,signal)},
                        {NexusPublicRegionHypothesis.runSlice(c,signal)},{NexusOrdinaryE08Motifs.runSlice(c,signal)},
                        {NexusRawOrdinaryE08Motifs.runSlice(c,signal)})
                    if(work.indices.any{safe(work[(turn+it)%work.size])})return true
                }
                if(domainTurn==5){
                    val workingTurn=turns.getBoolean("unknownWorkingTurn",false)
                    check(turns.edit().putBoolean("unknownWorkingTurn",!workingTurn).commit())
                    val first:()->Boolean=if(workingTurn){ {NexusUnknownCharacterKnowledge.runSlice(c,signal)} }else{ {NexusUnknownSubjectDiscovery.runSlice(c,signal)} }
                    val second:()->Boolean=if(workingTurn){ {NexusUnknownSubjectDiscovery.runSlice(c,signal)} }else{ {NexusUnknownCharacterKnowledge.runSlice(c,signal)} }
                    if(listOf(first,second).any{work->try{work()}catch(cancel:OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();false}})return true
                }
                if(domainTurn==0&&LocalDatabase(c).use{db->
                    val needs=NexusCharacterNeeds(db);needs.install()
                    val scanned=needs.discover(128) or needs.recoverRosterOnly(128) or advanceWitnesses(c,needs,signal) or observations
                    val need=needs.next()?:return@use scanned
                    val history=needs.evidence(need)
                    val prior=if(history.isBlank())JSONArray()else JSONArray(history)
                    val unobserved=(0 until prior.length()).map(prior::getJSONObject)
                        .filter{it.has("study")&&!it.has("studyOutcome")}.groupBy{it.getString("study")}
                    for((id,entries) in unobserved){
                        val journal=NexusKnowledgeStudyQueue.read(c,id)
                        val state=journal?.optString("state")
                        if(state !in setOf("complete","comparison-retained","failed")){
                            needs.finish(need,"awaiting-study",need.namespace,prior.toString(),"Exact independent study remains pending",15L*60*1000)
                            return@use scanned
                        }
                        val outcome=if(state=="complete"&&journal?.optString("detail")?.startsWith("No supported new measurement")!=true)
                            "evolved" else state.orEmpty()
                        entries.forEach{it.put("studyOutcome",outcome)}
                        // Study completion, no-change and failed comparisons are
                        // independent facts. A failed trial is never a revision.
                        needs.finish(need,"study-$outcome",need.namespace,prior.toString(),"Actual independent study result: $outcome",0L)
                        return@use true
                    }
                    // Corrections of the exact source revoke use of the unaccepted
                    // autonomous recognition hypothesis, not private file custody.
                    val saved=need.namespace?.let{NexusKnowledgeFiles.current(c,it)}
                    if(need.namespace!=null&&saved==null){
                        needs.finish(need,"withdrawn",need.namespace,history,"Previously selected Knowledge removed",null)
                        return@use true
                    }
                    if(saved!=null&&contradicted(c,saved,signal)){
                        val witness=correction(c,saved,signal)
                        val demoted=try{witness!=null&&NexusK07LivingIndex.conflictCharacter(c,saved,witness,signal)}
                            catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){false}
                        if(demoted){
                            needs.finish(need,"rebuild-required",null,history,"Retained signed conflict; new independent originals required",0L)
                        }else needs.finish(need,"awaiting-correction",need.namespace,history,"Owner corrected an exact source identity; signed association unresolved",15L*60*1000)
                        return@use true
                    }
                    var selected=linkedMapOf<Uri,NexusCharacterNeeds.Source>()
                    var selectionPin:NexusPrivateReviewSource.Binding?=null
                    var after=0
                    try{
                        val exactCurrent=if(saved==null)NexusK07Transfer.characterLookup(c,need.character,need.series,signal,exactIds=true).singleOrNull()else null
                        val priorLink=exactCurrent?.getJSONObject("character")?.let(NexusKnowledgeQuestions::characterLink)
                            ?.let{NexusKnowledgeFiles.resolveAssociatedCharacter(c,it,signal)}
                            ?.let{NexusKnowledgeFiles.current(c,it.getString("namespace"))}
                            ?.takeUnless{contradicted(c,it,signal)}
                        if(saved==null&&priorLink==null){
                            val selection=try{NexusAutonomousCharacterSelection.scan(c,needs,need,prior,signal){original(c,it)}}
                                catch(cancel:OperationCanceledException){throw cancel}
                                catch(_:NexusApprovedCreateEdition.Unavailable){null}
                            if(selection!=null){
                                if(!selection.complete)return@use true
                                selected=selection.sources;selectionPin=selection.pin
                            }
                        }
                        if(selectionPin==null){
                        var bestDistance=-1
                        do{
                            val batch=needs.sources(need,after,32,signal).sortedByDescending{it.confirmed}
                            // Use the existing Core visual-duplicate criterion
                            // and prefer a contrasting observation from the same
                            // bounded page, without decoding it again.
                            for(s in batch){
                                val uri=original(c,s)?:continue
                                if(!p.sha.matches(s.sha))continue
                                if((0 until prior.length()).any{
                                    val used=prior.getJSONObject(it)
                                    used.optString("sha")==s.sha||needs.sameView(s,used.optString("fingerprint"),used.optInt("width"),used.optInt("height"))
                                })continue
                                val first=selected.values.firstOrNull()
                                if(first==null){selected[uri]=s;continue}
                                if(s.sha==first.sha||needs.sameView(s,first.fingerprint,first.width,first.height))continue
                                val distance=needs.visualDistance(first,s)
                                if(distance==Int.MAX_VALUE)continue
                                if(distance>bestDistance){
                                    if(selected.size>1)selected.remove(selected.keys.last())
                                    selected[uri]=s;bestDistance=distance
                                }
                            }
                            after=batch.maxOfOrNull{it.image}?:after
                        }while(batch.isNotEmpty()&&selected.size<2)
                        }
                        if(selected.isEmpty()){
                            // A roster-only need can already have an independently
                            // maintained K01 link. Resolve it without requiring a
                            // Library image merely to discover an existing file.
                            val exact=if(saved==null)NexusK07Transfer.characterLookup(c,need.character,need.series,signal,exactIds=true).singleOrNull()else null
                            val retained=saved?:exact?.getJSONObject("character")?.let(NexusKnowledgeQuestions::characterLink)
                                ?.let{NexusKnowledgeFiles.resolveAssociatedCharacter(c,it,signal)}
                                ?.let{NexusKnowledgeFiles.current(c,it.getString("namespace"))}
                                ?.takeUnless{contradicted(c,it,signal)}
                                ?:exact?.let(NexusPublicCharacterEvidence::binding)?.let{b->existing(c,b.name,b.character,b.seriesName,signal)}
                            if(retained!=null){
                                needs.finish(need,"existing",retained.getString("namespace"),history,
                                    "Current signed Character retained; additional exact view evidence unavailable",null)
                            }else if(exact!=null&&buildPublic(c,needs,need,exact,history,signal)){
                                return@use true
                            }else if(exact?.let(NexusPublicCharacterEvidence::binding)!=null&&needs.sources(need,0,1,signal).isEmpty()){
                                needs.finish(need,"awaiting-public-authorization",null,history,
                                    "Exact public roster exists but no active matching watch grants reference discovery",24L*60*60*1000)
                            }else needs.finish(need,"awaiting-evidence",need.namespace,history,"No new exact usable original or existing signed association",null)
                            return@use true
                        }
                        val first=selected.values.first()
                        val match=NexusK07Transfer.characterLookup(c,first.name,first.seriesName,signal).singleOrNull{
                            it.optJSONObject("character")?.optString("canonicalId")==need.character&&
                                it.optJSONObject("series")?.optString("canonicalId")==need.series
                        }
                        if(match==null){
                            needs.finish(need,"waiting-taxonomy",need.namespace,history,"Exact signed identity not resolved",30L*60*1000)
                            return@use scanned
                        }
                        val associated=NexusKnowledgeQuestions.characterLink(match.getJSONObject("character"))?.let{
                            NexusKnowledgeFiles.resolveAssociatedCharacter(c,it,signal)
                        }
                        val retained=associated?.let{NexusKnowledgeFiles.current(c,it.getString("namespace"))}
                            ?:need.namespace?.let{NexusKnowledgeFiles.current(c,it)}?:existing(c,first,signal)
                        if(retained!=null){
                            val ns=retained.getString("namespace")
                            // Do not infer new native facts from a selected
                            // Character: the existing file-owned study performs
                            // independently measured updates, never E09 replacement.
                            val independent=if(NexusKnowledgeFiles.canEvolveLocally(c,retained)&&NexusCharacterVariationStudy.eligible(retained))NexusCharacterVariationStudy.select(
                                needs,need,retained,prior,signal){source->original(c,source)} else null
                            if(independent!=null){
                                val proof=independent.proof
                                val id=NexusKnowledgeStudyQueue.enqueue(c,retained,"Independently confirmed Character appearance variation study",
                                    independent.originals,emptyList(),emptyList(),0,"",null,signal,proof)
                                for(i in 0 until proof.length())prior.put(proof.getJSONObject(i).put("study",id))
                                needs.finish(need,"study-submitted",ns,prior.toString(),"File-owned study queued: $id",15L*60*1000)
                            }else needs.finish(need,"existing",ns,history,"Existing signed Character; independent teaching and distinct held-out recognition controls not yet available",null)
                            return@use true
                        }
                        if(selected.size<2){
                            val exact=NexusK07Transfer.characterLookup(c,need.character,need.series,signal,exactIds=true).singleOrNull()
                            if(exact!=null&&buildPublic(c,needs,need,exact,history,signal,selected.entries.single().toPair()))return@use true
                            needs.finish(need,"waiting-independent-original",null,history,"Insufficient distinct exact originals",null)
                            return@use true
                        }
                        fun current(){
                            signal.throwIfCanceled()
                            require(selected.all{(uri,old)->
                                val live=needs.current(old.image,signal)
                                live!=null&&live.sha==old.sha&&live.character==need.character&&live.series==need.series&&
                                    live.proof==old.proof&&live.confirmed==old.confirmed&&original(c,live)==uri
                            }){"Source identity, original or authorization changed"}
                        }
                        current()
                        val member=NexusDirectCharacterLookup.Member(first.name,first.seriesName,first.character,null,indexed=match)
                        val row=NexusDirectReferenceCreator.run(c,"K01",first.name,"Corroborated current Library identity observations.",
                            first.seriesName,first.character,selected.keys.toList(),member,selectionPin,"",signal,selected.mapValues{it.value.sha},
                            autonomousCharacterRoster=selectionPin!=null,recheck=::current)
                        require(row.optString("profile")=="K01"&&row.optString("directReferenceIdentity")==need.character)
                        for(s in selected.values)prior.put(JSONObject().put("image",s.image).put("sha",s.sha).put("proof",s.proof)
                            .put("ownerConfirmed",s.confirmed).put("independentlyAccepted",false)
                            .put("fingerprint",s.fingerprint).put("width",s.width).put("height",s.height))
                        needs.finish(need,"retained-native",row.getString("namespace"),prior.toString(),
                            "Signed native closure; independent downstream acceptance remains separate",0L)
                        true
                    }catch(cancel:OperationCanceledException){throw cancel}
                    catch(e:Exception){
                        signal.throwIfCanceled()
                        needs.finish(need,"retry",need.namespace,history,e.javaClass.simpleName,30L*60*1000)
                        scanned
                    }
                })return true
                }catch(cancel:OperationCanceledException){throw cancel}
                catch(pressure:NexusPhoneBudget.NotReady){throw pressure}
                catch(e:Exception){
                    signal.throwIfCanceled()
                    // Keep the failure local; do not claim a new study result.
                    turns.edit().putLong("failureTime:$domainTurn",System.currentTimeMillis())
                        .putString("failureType:$domainTurn",e.javaClass.simpleName).apply()
                }
            }
            return observations
        }finally{watcher.interrupt();signal.cancel()}
    }
}
