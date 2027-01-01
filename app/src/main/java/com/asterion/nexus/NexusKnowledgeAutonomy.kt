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
    internal fun rosterRegistered(c:Context,entries:Collection<Pair<String,String>>,changed:Boolean=false){
        if(entries.isEmpty())return
        val valid=entries.filter{(series,character)->series.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))&&
            character.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))}
        if(valid.isEmpty())return
        StandaloneRuntime.initialize(c)
        LocalDatabase(c).use{db->NexusCharacterNeeds(db).apply{install();roster(valid,changed)}}
    }
    internal fun signerAvailable(c:Context,namespace:String){
        LocalDatabase(c).use{db->NexusCharacterNeeds(db).apply{install();wakeNamespace(namespace)}}
    }
    fun requestCharacter(c:Context,series:String,character:String,imageIds:List<Int>,signal:CancellationSignal):JSONObject{
        require(series.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))&&character.matches(Regex("CH[0-9]+(?:-[0-9]+)?")))
        // A Library image may be an independent later teaching observation;
        // it cannot replace the authoritative current canonical association.
        val signed=NexusK07Transfer.characterLookup(c,character,series,signal,exactIds=true).singleOrNull()
            ?:error("Exact current signed Character and Series association unavailable")
        StandaloneRuntime.initialize(c)
        return LocalDatabase(c).use{db->
            val query=NexusCharacterNeeds(db);query.install()
            for(id in imageIds.distinct()){
                signal.throwIfCanceled()
                val source=checkNotNull(query.current(id,signal)){"Unverified Character source"}
                require(source.series==series&&source.character==character&&original(c,source)!=null)
            }
            NexusKnowledgeQuestions.characterLink(signed.getJSONObject("character"))?.let{
                NexusKnowledgeFiles.resolveAssociatedCharacter(c,it,signal)
            }?.let{retained->
                val head=NexusKnowledgeFiles.current(c,retained.getString("namespace"))
                if(head!=null&&!contradicted(c,head,signal))query.bindExisting(series,character,head.getString("namespace"))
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
                    val signal=CancellationSignal()
                    val conflict=contradicted(c,row,signal)
                    val pin=NexusKnowledgeFiles.binding(row)
                    val operational=try{
                        NexusKnowledgeFiles.file(c,pin)
                        NexusKnowledgeFiles.operationalMetadata(c,pin,signal)
                    }catch(cancel:OperationCanceledException){throw cancel}
                    catch(_:Exception){null}
                    val operations=operational?.takeIf(NexusKnowledgeCapabilities::current)?.optJSONObject("signedCapabilities")
                        ?.optJSONArray("exports")?.let{a->(0 until a.length()).map(a::getString).toSet()}.orEmpty()
                    val recognition=operational!=null&&NexusVisualKnowledge.accepts(operational,"E08")&&
                        operations.containsAll(setOf("character.compare","character.observations"))
                    val association=try{
                        NexusK07Transfer.characterLookup(c,character,series,signal,exactIds=true).singleOrNull()
                            ?.getJSONObject("character")?.let(NexusKnowledgeQuestions::characterLink)
                    }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){null}
                    val associated=association!=null&&association.namespace==pin.namespace&&association.revision==pin.revision&&
                        association.manifest==row.optString("manifestChunk")
                    val usable=!conflict&&associated&&recognition
                    put("revision",pin.revision).put("sha256",pin.sha)
                    put("contradicted",conflict).put("usable",usable)
                    put("currentCanonicalAssociation",associated).put("workingRecognitionAvailable",recognition)
                    put("workingArtworkAvailable",operational!=null&&NexusVisualKnowledge.accepts(operational,"E01")&&"character.appearance" in operations)
                    put("workingVoiceAvailable",operational!=null&&NexusVisualKnowledge.accepts(operational,"E06"))
                    put("readiness",when{conflict->"contradictory-source";!associated->"awaiting-current-association"
                        !recognition->"awaiting-working-recognition";else->"working-recognition"})
                    if(conflict)put("state","awaiting-correction")
                    put("independentDownstreamWitnesses",if(usable)query.witnessCount(namespace,pin.revision) else 0)
                    put("independentAdmission",row.optBoolean("independentCreatorAdmitted")||row.optBoolean("collectionIndependentlyAdmitted"))
                }
            }
        }
    private fun original(c:Context,s:NexusCharacterNeeds.Source):Uri?{
        val account=s.account?:return Uri.parse(s.uri).takeUnless{it.authority==FgTeraboxDocumentsProvider.AUTHORITY}
        if(!NduSettings.hasAccount(c,account))return null
        return FgTeraboxDocumentsProvider.uriForAccountVersion(account,checkNotNull(s.path),s.size,
            checkNotNull(s.fileId),s.modified,checkNotNull(s.md5))
    }
    /** Exact canonical ID search, never a display-name match. Reopen current
     * signed custody for each namespace; a conflicting or incomplete
     * inventory cannot authorize a duplicate Character construction. */
    internal fun existing(c:Context,character:String,series:String,seriesName:String,taxonomy:String,signal:CancellationSignal):JSONObject?{
        val filter=NexusResultIndex.Filter(profile="K01",knowledgeOnly=true,query=character)
        var cursor:NexusResultIndex.Cursor?=null
        val verified=linkedMapOf<String,JSONObject>()
        do{
            signal.throwIfCanceled()
            val page=NexusResultIndex.page(c,filter,cursor,32)
            require(!page.incomplete){"Incomplete retained Character inventory"}
            for(item in page.items){
                val row=NexusKnowledgeFiles.current(c,item.ref.id)?:continue
                if(row.optString("profile")!="K01"||row.optBoolean("provisionalUnresolvedCharacter")||row.optBoolean("authoredOriginalDesign"))continue
                val scope=row.optJSONObject("canonicalAssociation")?.optString("taxonomyNamespace").orEmpty()
                if(scope.isNotBlank()&&scope!=taxonomy)continue
                val roster=row.optJSONObject("publicRosterProof")
                val exactPublic=row.optBoolean("autonomousPublicRosterSource")&&roster!=null&&roster.optString("taxonomyNamespace")==taxonomy&&
                    roster.optString("series")==series&&roster.optString("character")==character&&row.optString("directReferenceIdentity")==character
                val exact=exactPublic||(row.optString("canonicalIdentity")==character&&row.optString("seriesCode")==series)||
                    (seriesName.isNotBlank()&&row.optString("directReferenceIdentity")==character&&row.optString("directReferenceSeries")==seriesName&&
                        row.optString("seriesCode").let{it.isBlank()||it==series})
                if(exact&&!contradicted(c,row,signal)){
                    NexusKnowledgeFiles.file(c,NexusKnowledgeFiles.binding(row))
                    verified[row.getString("namespace")]=row
                }
                require(verified.size<=1){"Multiple retained signed Character definitions require reconciliation, not duplicate construction"}
            }
            cursor=page.next
        }while(cursor!=null)
        return verified.values.singleOrNull()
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
     * initiated for private or unresolved observations. Independent public
     * references alone establish the initial K01 construction authority. */
    private fun publicRoster(c:Context,match:JSONObject,signal:CancellationSignal):NexusDirectReferenceCreator.PublicRosterPlan?{
        val binding=NexusPublicCharacterEvidence.binding(match)?:return null
        if(!NexusK07RosterWatch.automatic(c))return null
        val opening=NexusK07LivingIndex.opening(c,signal)
        if(opening.grant.namespace!=binding.taxonomyNamespace)return null
        var watch=NexusPublicCharacterEvidence.matchingWatch(binding,opening.identity,NexusK07RosterWatch.rows(c))
        if(watch==null){
            // Exact signed public K07 registration may have committed just
            // before process death. Recover the already authorized writer's
            // durable public watch from its verified external work ID.
            // registered() preserves deliberately disabled existing watches.
            runCatching{NexusK07RosterWatch.registered(c,opening.grant.namespace,opening.grant.baseline,
                binding.series,binding.seriesName,binding.work)}
            watch=NexusPublicCharacterEvidence.matchingWatch(binding,opening.identity,NexusK07RosterWatch.rows(c))
        }
        watch?:return null
        val row=NexusK07RosterWatch.read(c,watch)?:return null
        return NexusDirectReferenceCreator.PublicRosterPlan(binding,watch,opening.identity,row.optString("locale").ifBlank{"en"})
    }
    /** The owner-authorized signed K07 catalogue can contain authentic
     * named works/characters long before provider IDs were indexed. Study
     * only its declared public names and aliases, never Gallery-derived
     * guesses, private locally authored series or the Original bucket.
     * The same active writer and canonical entry CAS are required at commit. */
    private fun researchPublicBinding(c:Context,need:NexusCharacterNeeds.Need,match:JSONObject,
                                      needs:NexusCharacterNeeds,signal:CancellationSignal):Boolean{
        if(!NexusK07RosterWatch.automatic(c)||!needs.stillCurrent(need))return false
        val series=match.getJSONObject("series");val character=match.getJSONObject("character")
        if(series.optString("lifecycle")!="active"||character.optString("lifecycle")!="active"||
            character.optJSONObject("character")!=null||character.optString("associationStatus")=="conflicted"||
            character.optString("status")=="owner-source-correction-unresolved")return false
        val signedWork=NexusK07Wikidata.signedWork(series)
        val evidence=series.optJSONObject("provenance")?.optJSONArray("evidence")?:series.optJSONArray("evidence")?:JSONArray()
        val seriesTitle=series.optString("canonicalName").ifBlank{series.optString("name")}
        val norm=NexusK07Wikidata.normalized(seriesTitle)
        if(norm=="original"||norm.startsWith("original project ")||
            (signedWork==null&&(0 until evidence.length()).any{evidence.optString(it).startsWith("signed-k01-series:")}))return false
        fun terms(row:JSONObject):Set<String>{
            val values=linkedSetOf(row.optString("canonicalName").ifBlank{row.optString("name")})
            val aliases=row.optJSONArray("aliases")?:JSONArray()
            for(i in 0 until aliases.length()){
                val alias=aliases.opt(i)
                if(alias is String)values.add(alias)else if(alias is JSONObject)values.add(alias.optString("text"))
            }
            return values.filter{it.isNotBlank()}.toSet()
        }
        val seriesTerms=terms(series);val characterTerms=terms(character)
        if(seriesTerms.isEmpty()||characterTerms.isEmpty())return false
        val wantedSeries=seriesTerms.map(NexusK07Wikidata::normalized).toSet()
        val wantedCharacter=characterTerms.map(NexusK07Wikidata::normalized).toSet()
        val opening=NexusK07LivingIndex.opening(c,signal)
        if(opening.grant.namespace!=match.getString("taxonomyNamespace"))return false
        // Explicitly paused matching public watches remain paused. An
        // existing exact writer authority is not permission to override it.
        if(NexusK07RosterWatch.rows(c).any{it.optString("writer")==opening.identity&&
            it.optString("canonicalSeries")==need.series&&!it.optBoolean("enabled")})return false
        val locale=listOf(character.optString("locale"),series.optString("locale"))
            .map{it.substringBefore('-').lowercase(java.util.Locale.ROOT)}.firstOrNull{it in setOf("ja","ko","zh","en")}?: "en"
        val works=try{listOf(NexusK07Wikidata.work(c,seriesTerms,locale,signedWork,signal))}
            catch(ambiguous:NexusK07Wikidata.Ambiguous){
                // A title alone cannot choose between a franchise, remake,
                // or namesake. Independently test exact typed membership in
                // every complete public candidate work, not the top hit.
                ambiguous.choices.map{(id,_)->signal.throwIfCanceled();NexusK07Wikidata.work(c,emptySet(),locale,id,signal)}
            }catch(missing:IllegalArgumentException){
                if(missing.message.orEmpty().startsWith("No exact Wikidata series item found"))return false
                throw missing
            }
        val hits=NexusK07Wikidata.characterIds(c,characterTerms,locale,signal)
        if(hits.isEmpty())return false
        val candidates=NexusK07Wikidata.ResearchSelection(seriesTerms,characterTerms,signedWork)
        for(work in works){
            signal.throwIfCanceled()
            if(signedWork==null&&(listOf(work.name)+work.aliases).none{NexusK07Wikidata.normalized(it) in wantedSeries})continue
            for(member in NexusK07Wikidata.findCharacter(c,work,hits,locale,signal)){
                candidates.offer(work,member)
            }
        }
        val pair=candidates.unique()?:return false
        val pinned=NexusK07Wikidata.pinnedCharacter(c,pair.first,pair.second,locale,signal)?:return false
        if(!NexusK07Wikidata.fictionalCharacter(pinned)||
            (listOf(pinned.member.name)+pinned.member.aliases).none{NexusK07Wikidata.normalized(it) in wantedCharacter}||
            (signedWork==null&&(listOf(pinned.work.name)+pinned.work.aliases).none{NexusK07Wikidata.normalized(it) in wantedSeries}))return false
        fun current():JSONObject{
            signal.throwIfCanceled()
            require(needs.stillCurrent(need)&&NexusK07RosterWatch.automatic(c)){"Current canonical research authority changed"}
            val actual=NexusK07Transfer.characterLookup(c,need.character,need.series,signal,exactIds=true).singleOrNull()
                ?:error("Exact current canonical research entry unavailable")
            require(actual.getString("taxonomyNamespace")==match.getString("taxonomyNamespace")&&
                actual.getJSONObject("character").getString("entryDigest")==character.getString("entryDigest")){"Character identity changed during public research"}
            return actual
        }
        val before=current()
        require(before.getJSONObject("series").getString("entryDigest")==series.getString("entryDigest")){"Series identity changed during public research"}
        if(signedWork==null){
            val result=NexusK07LivingIndex.request(c,opening,JSONObject().put("operation","refresh-series-source")
                .put("series",need.series).put("expectedEntryDigest",series.getString("entryDigest"))
                .put("expectedCharacter",need.character).put("expectedCharacterDigest",character.getString("entryDigest"))
                .put("source",pinned.work.evidence).put("aliases",JSONArray(pinned.work.aliases)),signal)
            val receipt=result.optJSONObject("canonicalMaintenance")?:result
            if(receipt.optString("state") !in setOf("existing","updated","update")&&!result.optBoolean("published"))return false
        }
        val updated=current()
        val signed=NexusK07Wikidata.signedWork(updated.getJSONObject("series"))
        if(signed!=pair.first)return false
        val result=NexusK07LivingIndex.request(c,opening,JSONObject().put("operation","register-character")
            .put("series",need.series).put("name",pinned.member.name).put("aliases",JSONArray(pinned.member.aliases))
            .put("expectedCanonicalId",need.character).put("expectedEntryDigest",character.getString("entryDigest"))
            .put("expectedSeriesDigest",updated.getJSONObject("series").getString("entryDigest"))
            .put("source",pinned.member.source),signal)
        val receipt=result.optJSONObject("canonicalMaintenance")?:result
        if(receipt.optString("canonicalId")!=need.character||receipt.optString("state") !in setOf("added","existing","updated","update"))return false
        val after=NexusK07Transfer.characterLookup(c,need.character,need.series,signal,exactIds=true).singleOrNull()?:return false
        val binding=NexusPublicCharacterEvidence.binding(after)?:return false
        if(binding.work!=pair.first||binding.external!=pair.second||binding.character!=need.character||
            binding.taxonomyNamespace!=opening.grant.namespace)return false
        // The signed provider binding, not this research or a name, is the
        // authority subsequently used to obtain independent originals.
        runCatching{NexusK07RosterWatch.registered(c,opening.grant.namespace,opening.grant.baseline,
            binding.series,binding.seriesName,binding.work)}
        return true
    }
    private fun buildPublic(c:Context,needs:NexusCharacterNeeds,need:NexusCharacterNeeds.Need,
                            match:JSONObject,history:String,signal:CancellationSignal):Boolean{
        val plan=publicRoster(c,match,signal)?:return false
        // A signed canonical K07 roster drives K01 construction. Gallery
        // samples never become initial Character reference authorities.
        if(!needs.stillCurrent(need))return false
        fun current(){
            signal.throwIfCanceled()
            require(needs.stillCurrent(need)){"Character need changed"}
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
            val row=NexusDirectReferenceCreator.run(c,"K01",b.name,"Current missing Character: construct from independently attributed roster visual evidence.",
                b.seriesName,b.character,emptyList(),member,null,"autonomous-roster:"+b.series+":"+b.character,signal,
                publicRoster=plan,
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
                    // The retired ordinary-motion discovery was a Gallery
                    // K06 creation campaign that redundantly decoded whole
                    // videos. E08 ordinary video observation and existing
                    // signed Knowledge studies remain independent.
                    val found=try{NexusObservedArtistDiscovery.discover(c,signal)}
                        catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
                    val studied=try{NexusObservedArtistDiscovery.runSlice(c,signal)}
                        catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
                    if(found||studied)return true
                }
                if(domainTurn==3&&NexusOriginalCharacterDesign.runSlice(c,signal))return true
                if(domainTurn==4){
                    val turn=turns.getInt("namedTaxonomyTurn",0)%7
                    check(turns.edit().putInt("namedTaxonomyTurn",(turn+1)%7).commit())
                    fun safe(work:()->Boolean)=try{work()}catch(cancel:OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();false}
                    val work=listOf<()->Boolean>({NexusObservedTaxonomyDiscovery.runSlice(c,signal)},
                        {NexusE08RawApertures.investigateUnlabeled(c,signal)},{NexusGroundedOpenConcepts.runSlice(c,signal)},
                        {NexusPublicRegionHypothesis.runSlice(c,signal)},{NexusOrdinaryE08Motifs.runSlice(c,signal)},
                        {NexusRawOrdinaryE08Motifs.runSlice(c,signal)},{NexusGroundedOpenConcepts.runResearchSlice(c,signal)})
                    if(work.indices.any{safe(work[(turn+it)%work.size])})return true
                }
                if(domainTurn==5){
                    // Unknown cohorts remain recognition evidence only.
                    if(NexusUnknownSubjectDiscovery.runSlice(c,signal))return true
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
                    try{
                        val exact=NexusK07Transfer.characterLookup(c,need.character,need.series,signal,exactIds=true).singleOrNull()
                        if(exact==null){
                            needs.finish(need,"waiting-taxonomy",need.namespace,history,"Exact current signed Character and Series unavailable",30L*60*1000)
                            return@use scanned
                        }
                        val character=exact.getJSONObject("character")
                        val series=exact.getJSONObject("series")
                        val association=NexusKnowledgeQuestions.characterLink(character)
                        val linked=association?.let{NexusKnowledgeFiles.resolveAssociatedCharacter(c,it,signal)}
                            ?.let{exactFile->
                                NexusKnowledgeFiles.current(c,exactFile.getString("namespace"))?.takeIf{current->
                                    current.getString("revision")==exactFile.getString("revision")&&
                                        current.getString("sha256")==exactFile.getString("sha256")
                                }
                            }?.takeUnless{contradicted(c,it,signal)}
                        if(association!=null&&linked==null){
                            needs.finish(need,"waiting-current-association",need.namespace,history,
                                "Current signed K07 association is not yet locally usable; do not construct a duplicate",30L*60*1000)
                            runCatching{NexusK07IntakeQueue.wake(c)}
                            return@use scanned
                        }
                        if(saved!=null&&linked!=null&&saved.getString("namespace")!=linked.getString("namespace")){
                            needs.finish(need,"awaiting-correction",need.namespace,history,
                                "Current signed K07 association conflicts with previous Character definition",24L*60*60*1000)
                            return@use scanned
                        }
                        val retained=linked?:saved?:existing(c,need.character,need.series,
                            series.optString("canonicalName").ifBlank{series.optString("name")},exact.getString("taxonomyNamespace"),signal)
                        if(retained==null){
                            if(NexusPublicCharacterEvidence.binding(exact)==null&&researchPublicBinding(c,need,exact,needs,signal)){
                                needs.finish(need,"waiting-roster-reference",null,history,
                                    "Exact canonical public series and Character membership independently resolved; reference acquisition pending",0L)
                                return@use true
                            }
                            if(buildPublic(c,needs,need,exact,history,signal))return@use true
                            needs.finish(need,"waiting-roster-reference",null,history,
                                "Missing K01 requires current canonical K07 and independent external reference information",24L*60*60*1000)
                            return@use true
                        }
                        val ns=retained.getString("namespace")
                        // A file can be restored while its signed association
                        // is still in the existing K07 intake queue. Keep it
                        // and wait for that exact association; do not infer one
                        // from the Gallery or require a Gallery original.
                        if(linked==null){
                            needs.finish(need,"waiting-current-association",ns,history,
                                "Existing exact Character retained; awaiting current signed K07 association",30L*60*1000)
                            runCatching{NexusK07IntakeQueue.wake(c)}
                            return@use true
                        }
                        val independent=if(NexusKnowledgeFiles.canEvolveLocally(c,retained)&&NexusCharacterVariationStudy.eligible(retained))
                            NexusCharacterVariationStudy.advance(needs,need,retained,prior,signal){source->original(c,source)} else
                            NexusCharacterVariationStudy.Progress.Complete(null)
                        when(independent){
                            is NexusCharacterVariationStudy.Progress.More->{
                                needs.finish(need,"study-searching",ns,history,"Continuing incremental exact appearance-study evidence search",1L)
                            }
                            is NexusCharacterVariationStudy.Progress.Complete->{
                                val selection=independent.selection
                                if(selection!=null){
                                    val proof=selection.proof
                                    val id=NexusKnowledgeStudyQueue.enqueue(c,retained,"Independently confirmed Character appearance variation study",
                                        selection.originals,emptyList(),emptyList(),0,"",null,signal,proof)
                                    for(i in 0 until proof.length())prior.put(proof.getJSONObject(i).put("study",id))
                                    needs.clearVariationProgress(need)
                                    needs.finish(need,"study-submitted",ns,prior.toString(),"File-owned study queued: $id",15L*60*1000)
                                }else if(independent.waitingAlternatives){
                                    needs.finish(need,"waiting-alternative-evidence",ns,history,
                                        "Independent positive witnesses retained; waiting for distinct confirmed same-series controls",null)
                                }else{
                                    needs.clearVariationProgress(need)
                                    needs.finish(need,"existing",ns,history,
                                        "Existing signed Character; independent teaching and distinct held-out recognition controls not yet available",null)
                                }
                            }
                        }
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
