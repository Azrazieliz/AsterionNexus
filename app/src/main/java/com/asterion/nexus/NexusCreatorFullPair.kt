package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import kotlinx.serialization.json.*
import org.json.JSONObject

/** Full constructor curriculum, separate from the byte-continuation study.
 * A source pair captures the exact native decoder input and pre-lowering
 * typed answer. Independently authored exercises are only numerical teachers,
 * not prebuilt user Knowledge or evidence that general production works. */
internal object NexusCreatorFullPair {
    private val p=NexusCorpusProtocol
    private const val ASSET="asterion/creator-construction-pairs-v1.json"
    private const val SCHEMA="asterion.creator-construction-pair/1"

    internal fun wrap(raw:String,source:String,work:String,receipt:String):JSONObject {
        require(listOf(source,work,receipt).all(p.sha::matches))
        val pair=Json.parseToJsonElement(raw).jsonObject
        val schema=pair.getValue("schema").jsonPrimitive.content
        require(schema in setOf(SCHEMA,NexusCreatorScopedFeedback.PAIR)&&pair["context"] is JsonObject)
        if(schema==NexusCreatorScopedFeedback.PAIR){
            val scope=pair.getValue("scope").jsonObject
            val partial=NexusCreatorScopedFeedback.sourceScope(scope["schema"]?.jsonPrimitive?.contentOrNull)
            val proof=scope.getValue(if(partial)"sourceBinding" else "independentTest").jsonObject
            require(proof["fileSha256"]?.jsonPrimitive?.content==source&&proof["workSha256"]?.jsonPrimitive?.content==work&&
                proof["observationSha256"]?.jsonPrimitive?.content==receipt&&(if(partial)
                    proof["nativeClosureVerified"]?.jsonPrimitive?.booleanOrNull==true&&proof["operationalAcceptanceGranted"]?.jsonPrimitive?.booleanOrNull==false
                else proof["operationalTestPassed"]?.jsonPrimitive?.booleanOrNull==true))
        }
        val tree=pair.getValue("tree").jsonObject
        require(tree.getValue("derivative").jsonPrimitive.content.matches(Regex("K0[1-7]"))&&
            tree.getValue("root").jsonPrimitive.int==0&&tree.getValue("nodes").jsonArray.size>=12)
        return JSONObject().put("pair",raw).put("sourceSha256",source).put("workSha256",work)
            .put("receiptSha256",receipt)
    }

    internal class IndependentExerciseUnavailable:IllegalStateException("No independent sealed exercise remains for this role and source exclusion")

    internal fun exercise(bank:JsonObject,id:String,heldOut:Boolean,learned:Set<String> = emptySet(),profile:String?=null,
                          excludedSealedSources:Set<String> = emptySet(),excludedSealedWorks:Set<String> = emptySet()):JSONObject{
        require(bank.getValue("schema").jsonPrimitive.content=="nexus.creator-construction-pair-exercises/1")
        val train=bank.getValue("construction").jsonArray
        val evaluation=bank.getValue("sealed").jsonArray
        require(train.isNotEmpty()&&evaluation.isNotEmpty())
        fun source(row:JsonElement)=p.digest(row.jsonObject.getValue("pair").toString())
        fun work(row:JsonElement)=p.digest(row.jsonObject.getValue("work").jsonPrimitive.content)
        require(train.map(::source).toSet().intersect(evaluation.map(::source).toSet()).isEmpty()&&
            train.map(::work).toSet().intersect(evaluation.map(::work).toSet()).isEmpty())
        fun matches(row:JsonElement)=profile==null||row.jsonObject.getValue("pair").jsonObject.getValue("tree").jsonObject
            .getValue("derivative").jsonPrimitive.content==profile
        val available=(if(heldOut)evaluation else train).filter{row->
            matches(row)&&(!heldOut||source(row) !in excludedSealedSources&&work(row) !in excludedSealedWorks)
        }
        if(available.isEmpty()&&heldOut)throw IndependentExerciseUnavailable()
        require(available.isNotEmpty())
        // Preserve the independently selected sealed arm exactly; structural
        // exposure is acquired exclusively from construction lessons.
        val row=if(heldOut){
            available[p.digest(id).take(7).toInt(16)%available.size].jsonObject
        }else{
            fun lesson(element:JsonElement):NexusCreatorLessonDiversity.Lesson<JsonObject>{
                val row=element.jsonObject
                val tree=row.getValue("pair").jsonObject.getValue("tree").jsonObject
                return NexusCreatorLessonDiversity.Lesson(row,source(element),NexusCreatorLessonDiversity.mechanics(tree))
            }
            val lessons=available.map(::lesson)
            // Recognize previously exposed operative laws across compatible
            // specialist domains, without sharing their authored content.
            val background=train.filter{!matches(it)&&source(it) in learned}.map(::lesson)
            NexusCreatorLessonDiversity.choose(lessons,learned,background){pin->p.digest("$id:$pin")}
        }
        val raw=row.getValue("pair").toString();val source=source(row);val work=work(row)
        val receipt=p.digest("independent-native-construction-exercise/1:$source:$work")
        return wrap(raw,source,work,receipt)
    }

    val profiles=(1..6).map{"K0$it"}
    const val BUNDLE="asterion.creator-full-construction-bundle/3"
    internal fun rows(bundle:JSONObject):List<JSONObject> = bundle.optJSONArray("pairs")?.let{a->
        (0 until a.length()).map(a::getJSONObject)
    }?:listOf(bundle)
    internal fun learnedSources(bundle:JSONObject)=rows(bundle).map{it.getString("sourceSha256")}.toSet()
    private fun profile(row:JSONObject)=Json.parseToJsonElement(row.getString("pair")).jsonObject
        .getValue("tree").jsonObject.getValue("derivative").jsonPrimitive.content
    internal fun bundle(rows:List<JSONObject>):JSONObject{
        require(rows.size==profiles.size&&rows.map(::profile).toSet()==profiles.toSet())
        val sources=rows.map{it.getString("sourceSha256")}
        val works=rows.map{it.getString("workSha256")}
        require(sources.distinct()==sources&&works.distinct()==works)
        val receipts=rows.map{it.getString("receiptSha256")}
        return JSONObject().put("pairs",org.json.JSONArray(rows)).put("sourceSha256",p.digest(sources.joinToString(":")))
            .put("workSha256",p.digest(works.joinToString(":"))).put("receiptSha256",p.digest(receipts.joinToString(":")))
    }
    internal fun curriculum(bank:JsonObject,id:String,heldOut:Boolean,learned:Set<String> = emptySet(),
                            retained:List<JSONObject> = emptyList()):JSONObject{
        val offset=p.digest(id).take(7).toInt(16)%profiles.size
        val ordered=profiles.drop(offset)+profiles.take(offset)
        val selection=ordered.map{kind->
            if(heldOut)exercise(bank,id,true,profile=kind)
            else{
                val actual=retained.firstOrNull{profile(it)==kind}
                val authored=exercise(bank,id,false,learned,kind)
                // Prefer a new verified native output; use fresh independent
                // authored work rather than immediately re-teaching an
                // already acquired retained root. Replay remains possible
                // once the genuinely distinct sources have been consumed.
                when{
                    actual!=null&&actual.getString("sourceSha256") !in learned->actual
                    authored.getString("sourceSha256") !in learned->authored
                    else->actual?:authored
                }
            }
        }
        return bundle(selection)
    }
    fun selectSingleHeldout(c:Context,id:String,training:JSONObject,s:CancellationSignal):JSONObject{
        s.throwIfCanceled()
        if(training.has("methodologyStudyReceipt"))return NexusCreatorMethodologyLessons.heldout(c,s,training,selectionKey=id)?:throw IndependentExerciseUnavailable()
        if(profile(training)=="K07")return NexusCreatorTaxonomyLessons.heldout(c,s,training,selectionKey=id)?:throw IndependentExerciseUnavailable()
        val bank=Json.parseToJsonElement(c.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use{it.readText()}).jsonObject
        return exercise(bank,id,true,profile=profile(training),
            excludedSealedSources=setOf(training.getString("sourceSha256")),
            excludedSealedWorks=setOf(training.getString("workSha256")))
    }
    /** An adaptive experiment must use a different sealed construction work
     * from the one that suggested the intervention. IDs only cross this
     * boundary; target literals never become optimizer supervision. */
    fun correctiveHeldout(c:Context,id:String,training:JSONObject,diagnostic:JSONObject,s:CancellationSignal):JSONObject{
        s.throwIfCanceled()
        val bank=Json.parseToJsonElement(c.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use{it.readText()}).jsonObject
        fun keys(key:String)=diagnostic.getJSONArray(key).let{a->(0 until a.length()).map(a::getString).toSet()}
        val source=keys("sealedSources");val work=keys("sealedWorks")
        if(training.has("methodologyStudyReceipt"))
            return NexusCreatorMethodologyLessons.heldout(c,s,training,source,work,id)?:throw IndependentExerciseUnavailable()
        if(!training.has("pairs")&&profile(training)=="K07")
            return NexusCreatorTaxonomyLessons.heldout(c,s,training,source,work,id)?:throw IndependentExerciseUnavailable()
        val next=rows(training).map{row->exercise(bank,id,true,profile=profile(row),
            excludedSealedSources=source,excludedSealedWorks=work)}
        return if(training.has("pairs"))bundle(next) else next.single()
    }
    /** A diagnosed final-curriculum weakness can be addressed by a new
     * isolated numerical course using independent authored construction
     * exercises. It is not a request to repeat the exhausted overall bank,
     * nor to promote old generated outputs into supervision. The diagnostic
     * sealed work is independently excluded by correctiveHeldout(). */
    fun correctiveReplay(c:Context,id:String,s:CancellationSignal,learned:Set<String>,fits:(JSONObject)->Boolean):JSONObject{
        s.throwIfCanceled()
        val bank=Json.parseToJsonElement(c.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use{it.readText()}).jsonObject
        val course=curriculum(bank,id,false,learned)
        // If a six-domain bundle cannot fit, retain a genuine authored
        // pair under the same isolated role and independent holdout.
        return fitCourse(course,false,null,learned,fits)
    }

    internal fun authoredSources(bank:JsonObject):Set<String> =
        bank.getValue("construction").jsonArray.map{p.digest(it.jsonObject.getValue("pair").toString())}.toSet()

    internal fun remainingAuthored(bank:JsonObject,used:Set<String>):Boolean=authoredSources(bank).any{it !in used}

    /** A newly verified automatic study is not a request to rescan and
     * retrain the entire Knowledge population. Reopen its exact selected
     * revision, and let only a genuinely admissible pair enter this course. */
    fun selectExact(c:Context,namespace:String,revision:String,sha:String,s:CancellationSignal,
                    learned:Set<String>,excluded:(String)->Boolean,fits:(JSONObject)->Boolean):JSONObject?{
        if(sha in learned||excluded(sha))return null
        s.throwIfCanceled()
        val current=NexusKnowledgeFiles.current(c,namespace)?:return null
        val pin=NexusKnowledgeFiles.binding(current)
        if(pin.sha!=sha||pin.namespace!=namespace||pin.revision!=revision)return null
        val tested=NexusCreatorLabFeedback.exactTeachingRow(c,pin,s)?:return null
        val work=p.digest(namespace);val receipt=tested.getString("observationSha256")
        val eligible=if(tested.optBoolean("operationalTestPassed"))listOf("scopedTrainingPair","trainingPair","sourceScopedTrainingPair")
            else listOf("sourceScopedTrainingPair")
        val pairs=eligible.mapNotNull{key->
            val raw=tested.optString(key).takeIf{it.isNotBlank()}?:return@mapNotNull null
            require(p.digest(raw)==tested.getString(key+"Sha256"))
            wrap(raw,sha,work,receipt).also{require(profile(it)==pin.profile)}
        }
        return pairs.firstOrNull(fits)?:throw NexusResidentBudget.MemoryPressure()
    }

    fun selectCurriculum(c:Context,id:String,heldOut:Boolean,s:CancellationSignal,learned:Set<String> = emptySet(),
                         excluded:(String)->Boolean={false},selection:(Set<String>,Boolean)->Unit={_,_->},
                         fits:((JSONObject)->Boolean)?=null):JSONObject{
        s.throwIfCanceled()
        val bank=Json.parseToJsonElement(c.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use{it.readText()}).jsonObject
        // The independently authored bank is also a finite teaching
        // population. It must not be reduced to the first six examples
        // merely because the owner has no previously created Knowledge.
        val authored=authoredSources(bank)
        val effectiveLearned=if(heldOut)learned else learned+authored.filter(excluded)
        // Every trial still uses its actual signed size and live working
        // admission. Reuse an exact observation within this selection only;
        // the finally enrolled request is independently checked again.
        val measured=mutableMapOf<String,Boolean>()
        val admit=fits?.let{check->{candidate:JSONObject->
            val pin=listOf("sourceSha256","workSha256","receiptSha256").joinToString(":"){candidate.getString(it)}
            measured.getOrPut(pin){try{check(candidate)}catch(_:NexusResidentBudget.MemoryPressure){false}}
        }}
        // K07's living authority remains independent. The ordinary learned
        // constructor can study exact signed read-only proposal pairs as a
        // seventh, separately admitted specialty. Historic six-role bundles
        // keep their original format and their existing independent holdouts.
        val taxonomy by lazy{if(heldOut)null else NexusCreatorLabFeedback.taxonomyLesson(c,s,effectiveLearned,excluded,admit)}
        if(!heldOut&&p.digest(id).take(7).toInt(16)%7==6){
            taxonomy?.let{pair->selection(setOf(pair.getString("sourceSha256")),true);return pair}
        }
        val tested=mutableListOf<JSONObject>()
        var single:JSONObject?=null
        var scopedSingle:JSONObject?=null
        var sourceScopedSingle:JSONObject?=null
        var remaining=false
        if(!heldOut)for(kind in profiles){
            // Search the actual specialty until an eligible exact example
            // exists. An early oversized or missing pair must not hide a
            // usable fifth, eighth, or later Library entry.
            val priority=compareBy<JSONObject>{it.getString("fileSha256") in learned}
                .thenByDescending{it.optBoolean("operationalTestPassed")}
                .thenByDescending{NexusCreatorDownstreamFeedback.priority(it.optJSONObject("downstreamEvidence"))}.thenByDescending{it.optDouble("studyPriority",50.0)}
                .thenBy{it.getString("fileSha256")}
            var offered=0
            val candidates=NexusCreatorLabFeedback.testedConstructionSequence(c,s,learned,profile=kind,
                excluded={sha->sha in learned||excluded(sha)}).iterator()
            val chosen=NexusCreatorCandidateSearch.choose(
                candidates.asSequence().onEach{if(it.optBoolean("operationalTestPassed")&&it.optString("trainingPair").isNotBlank())offered++},priority,
                eligible={row->
                    // A structurally admitted self-output is not an
                    // independently qualified teacher. Consumer evidence
                    // only ranks already operation-tested exact examples;
                    // a failed or unavailable check falls back to independent
                    // authored construction, not self-reinforcement.
                    // Partial teacher is independently source-derived, never a
                    // full self-output or a positive domain operation result.
                    if(sourceScopedSingle==null){
                        row.optString("sourceScopedTrainingPair").takeIf{it.isNotBlank()}?.let{raw->
                            require(p.digest(raw)==row.getString("sourceScopedTrainingPairSha256"))
                            val scoped=wrap(raw,row.getString("fileSha256"),p.digest(row.getString("namespace")),row.getString("observationSha256"))
                            if(profile(scoped)==kind&&(admit==null||admit(scoped)))sourceScopedSingle=scoped
                        }
                    }
                    if(!row.optBoolean("operationalTestPassed"))return@choose false
                    if(scopedSingle==null){
                        row.optString("scopedTrainingPair").takeIf{it.isNotBlank()}?.let{raw->
                            require(p.digest(raw)==row.getString("scopedTrainingPairSha256"))
                            val scoped=wrap(raw,row.getString("fileSha256"),p.digest(row.getString("namespace")),row.getString("observationSha256"))
                            if(profile(scoped)==kind&&(admit==null||admit(scoped)))scopedSingle=scoped
                        }
                    }
                    val raw=row.optString("trainingPair").takeIf{it.isNotBlank()}?:return@choose false
                    require(p.digest(raw)==row.getString("trainingPairSha256"))
                    val wrapped=wrap(raw,row.getString("fileSha256"),p.digest(row.getString("namespace")),row.getString("observationSha256"))
                    if(profile(wrapped)!=kind)return@choose false
                    // Fit the complete, escaped bundle against the real signed
                    // transport. An exact work that would overflow a combined
                    // course can still be learned in its own existing native
                    // constructor lesson, with the matching independent holdout.
                    val combined=admit==null||admit(curriculum(bank,id,false,effectiveLearned,tested+wrapped))
                    if(!combined&&single==null&&admit?.invoke(wrapped)==true)single=wrapped
                    combined
                },optimal={row->
                    // The input is sorted by unlearned status, rating and
                    // hash; a fresh operation-tested pair is optimal here.
                    row.getString("fileSha256") !in learned&&row.optBoolean("operationalTestPassed")
                })
            chosen?.let{row->
                tested+=wrap(row.getString("trainingPair"),row.getString("fileSha256"),
                    p.digest(row.getString("namespace")),row.getString("observationSha256"))
                if(offered>1||candidates.hasNext())remaining=true
            }
        }
        if(sourceScopedSingle!=null)remaining=true
        (scopedSingle?:sourceScopedSingle.takeIf{tested.isEmpty()&&single==null})?.let{scoped->
            // A scoped objective is a single exact native source, never
            // packaged as an ordinary full-tree bundle. Same-profile
            // independently authored holdout remains selected separately.
            selection(setOf(scoped.getString("sourceSha256")),true);return scoped
        }
        // The authorized K02 files carry actual authored controls and
        // selection relationships independent of the analytic exercise bank.
        // Use the real source alone when no verified native construction is
        // available, so its corresponding held methodology cannot disappear
        // into a mixed six-domain analytic comparison.
        if(!heldOut&&tested.isEmpty()&&single==null){
            NexusCreatorMethodologyLessons.select(c,s,effectiveLearned,excluded,admit)?.let{pair->
                selection(setOf(pair.getString("sourceSha256")),true);return pair
            }
        }
        val bundle=curriculum(bank,id,heldOut,effectiveLearned,tested)
        val course=if(heldOut||admit==null)bundle else fitCourse(bundle,tested.isNotEmpty(),single,effectiveLearned,admit)
        val selected=learnedSources(course)
        if(!heldOut&&remainingAuthored(bank,effectiveLearned+selected))remaining=true
        // Every remaining exact pair will be reconsidered under its own
        // signed course. A single-pair lesson is not a reduction in the
        // six-specialty curriculum or a substitute for a later specialty.
        if(!heldOut&&(course!==bundle||single!=null))remaining=true
        val nativeSources=(tested+listOfNotNull(single)).map{it.getString("sourceSha256")}.toSet()
        if(!heldOut&&!remaining){
            taxonomy?.let{pair->selection(setOf(pair.getString("sourceSha256")),true);return pair}
        }
        selection(selected.intersect(nativeSources),remaining)
        return course
    }

    internal fun fitCourse(bundle:JSONObject,hasNative:Boolean,individual:JSONObject?,learned:Set<String>,
                           fits:(JSONObject)->Boolean):JSONObject{
        if(!hasNative&&individual!=null)return individual
        if(fits(bundle))return bundle
        if(individual!=null)return individual
        // Independently authored courses also use the actual resource
        // admission. Prefer unconsumed exact works if a combined lesson
        // no longer fits the phone, rather than silently shrinking evidence.
        return rows(bundle).sortedBy{it.getString("sourceSha256") in learned}.firstOrNull(fits)
            ?:throw NexusResidentBudget.MemoryPressure()
    }

    fun select(c:Context,id:String,heldOut:Boolean,s:CancellationSignal,learned:Set<String> = emptySet()):JSONObject{
        s.throwIfCanceled()
        // The sealed exercises are never candidates for training. A successful
        // locally issued file can teach the actual constructor without manual
        // exports, prompts, JSON entry, or loading the sealed examples.
        if(!heldOut)for(row in NexusCreatorLabFeedback.testedConstructionSequence(c,s,learned)){
            val key=if(row.optBoolean("operationalTestPassed")&&row.optString("trainingPair").isNotBlank())"trainingPair" else "sourceScopedTrainingPair"
            val raw=row.optString(key).takeIf{it.isNotBlank()}?:continue
            val source=row.getString("fileSha256")
            require(p.digest(raw)==row.getString(key+"Sha256"))
            // Retain the exact source. The signed course builder measures
            // its actual envelope; never reject a pair on a guessed share
            // of a historical approval size.
            return wrap(raw,source,p.digest(row.getString("namespace")),row.getString("observationSha256"))
        }
        val bank=Json.parseToJsonElement(c.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use{it.readText()}).jsonObject
        return exercise(bank,id,heldOut,learned)
    }
}
