package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Theme Creation is a K02 Methodology producing selectable, independent
 * textual K03 proposals. The user never supplies a JSON plan. The native
 * Methodology owns selection; E09 owns synthesis; the existing signed K03
 * publisher owns materialization only after the owner chooses a draft. */
internal object NexusThemeCreation {
    private val p=NexusCorpusProtocol
    // Current owner-approved Theme controls (not an artistic quality grade).
    // X is deliberately absent from the binding score map, while 0 is an
    // explicit neutral instruction; never rescale historical retained plans.
    internal const val SCORE_POLICY="theme-signed-expression/1"
    internal fun scoreValid(value:String):Boolean {
        val text=value.trim()
        return text.isEmpty()||text.equals("X",true)||text.toDoubleOrNull()?.let{it.isFinite()&&it in -100.0..100.0}==true
    }
    internal fun scoreValues(fields:Map<String,String>):JSONObject=JSONObject().apply{
        require(fields.keys.all{it in setOf("B","E","D")}&&fields.values.all(::scoreValid))
        fields.forEach{(id,value)->
            if(value.isNotBlank()&&!value.trim().equals("X",true))put(id,value.trim().toDouble())
        }
    }

    data class ScoreControl(val id:String,val label:String,val minimum:Double?,val maximum:Double?){
        fun valid(value:String):Boolean {
            val text=value.trim()
            if(text.isEmpty()||text.equals("X",true))return true
            val n=text.toDoubleOrNull()?:return false
            return n.isFinite()&&(minimum==null||n>=minimum)&&(maximum==null||n<=maximum)
        }
    }
    /** The signed Methodology chooses score dimensions and ranges. Old Theme
     * files without this declaration retain their existing legacy controls. */
    fun scoreControls(c:Context,selected:JSONObject,signal:CancellationSignal):List<ScoreControl>{
        val pin=NexusKnowledgeFiles.binding(selected)
        require(pin.profile=="K02")
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",selected.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K02")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/methodology/themeInterpretation/scoreControls").put("limit",1).toString()))
            val records=result.getJSONArray("records")
            require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id)
            val record=records.getJSONObject(0)
            if(!record.getBoolean("present")||record.isNull("value"))return@read listOf(
                ScoreControl("B","Badassness",-100.0,100.0),ScoreControl("E","Eroticism",-100.0,100.0),ScoreControl("D","Dynamism",-100.0,100.0))
            val fields=record.getJSONObject("value")
            fields.keys().asSequence().map{key->
                val field=fields.getJSONObject(key);val label=field.getString("label")
                fun bound(name:String)=if(field.has(name))field.getDouble(name).also{require(it.isFinite())} else null
                val lo=bound("minimum");val hi=bound("maximum")
                require(key.isNotBlank()&&label.isNotBlank()&&(lo==null||hi==null||lo<=hi))
                ScoreControl(key,label,lo,hi)
            }.toList()
        }
    }
    fun scoreValues(fields:Map<String,String>,controls:List<ScoreControl>):JSONObject=JSONObject().apply{
        val declared=controls.associateBy{it.id}
        require(fields.all{(id,value)->declared[id]?.valid(value)==true})
        fields.forEach{(id,value)->if(value.isNotBlank()&&!value.trim().equals("X",true))put(id,value.trim().toDouble())}
    }
    private fun directory(c:Context,project:String)=File(c.noBackupFilesDir.canonicalFile,
        "nexus-theme-creation/"+p.digest(project)).also{require(it.canonicalFile==it.absoluteFile&&(it.isDirectory||it.mkdirs()))}
    private fun stateFile(c:Context,project:String,id:String):AtomicFile{
        require(p.sha.matches(id))
        return AtomicFile(File(directory(c,project),"$id.signed"))
    }
    fun stored(c:Context,project:String):List<String>{
        val dir=directory(c,project)
        return dir.listFiles().orEmpty().filter{it.canonicalFile==it.absoluteFile&&p.sha.matches(it.nameWithoutExtension)&&it.extension=="signed"}
            .sortedByDescending{it.lastModified()}.map{it.nameWithoutExtension}
    }
    fun load(c:Context,project:String,id:String):JSONObject?{
        val state=NexusPhoneReview.load(stateFile(c,project,id),NexusJournalWire.residentLimit(8).toLong(),true)?:return null
        require(state.getString("id")==id&&state.getString("project")==project&&p.digest(state.getJSONObject("plan"))==id)
        return state
    }
    fun retain(c:Context,state:JSONObject){
        val project=state.getString("project");val id=state.getString("id")
        require(p.digest(state.getJSONObject("plan"))==id)
        NexusPhoneReview.save(stateFile(c,project,id),state,NexusJournalWire.residentLimit(8))
    }
    data class CircumstanceOption(val label:String,val value:Any)
    data class Circumstance(val id:String,val label:String,val options:List<CircumstanceOption>)
    /** Only context controls actually authored by the selected signed K02.
     * No invented universal scene list and no JSON exposed to the owner. */
    fun circumstances(c:Context,selected:JSONObject,signal:CancellationSignal):List<Circumstance>{
        val pin=NexusKnowledgeFiles.binding(selected)
        require(pin.profile=="K02")
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",selected.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K02")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/methodology/themeInterpretation/contextChoices").put("limit",1).toString()))
            val records=result.getJSONArray("records")
            require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id)
            val record=records.getJSONObject(0)
            if(!record.getBoolean("present")||record.isNull("value"))return@read emptyList<Circumstance>()
            val fields=record.getJSONObject("value")
            fields.keys().asSequence().map{key->
                require(key.isNotBlank())
                val row=fields.getJSONObject(key);val label=row.getString("label")
                require(label.isNotBlank())
                val choices=row.getJSONArray("choices")
                val options=(0 until choices.length()).map{index->
                    val choice=choices.getJSONObject(index)
                    val title=choice.getString("label");val value=choice.get("value")
                    require(title.isNotBlank()&&value!=JSONObject.NULL)
                    CircumstanceOption(title,value)
                }
                require(options.isNotEmpty())
                Circumstance(key,label,options)
            }.toList()
        }
    }
    /** The signed file, not a title or a global UI default, owns the draw
     * extent and independently constructed population. */
    fun automaticDraw(c:Context,selected:JSONObject,signal:CancellationSignal):JSONObject?{
        val pin=NexusKnowledgeFiles.binding(selected)
        require(pin.profile=="K02")
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",selected.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K02")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/methodology/themeInterpretation/automaticDraw").put("limit",1).toString()))
            val records=result.getJSONArray("records")
            require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id)
            val row=records.getJSONObject(0)
            if(!row.getBoolean("present")||row.isNull("value"))return@read null
            row.getJSONObject("value").also{policy->
                require(policy.getInt("minimumAtoms")>0&&policy.getInt("maximumAtoms")>=policy.getInt("minimumAtoms")&&policy.getInt("population")>0)
            }
        }
    }

    /** Explicit numeric count in the existing keyword direction remains a
     * constraint, not a roulette term or score. Conflicting explicit counts
     * cannot be silently resolved. Unclear prose is retained for E09. */
    internal fun explicitFemaleCount(keywords:List<String>):Int?{
        val pattern=Regex("""(?i)(?:\b(\d+)\s+(?:female(?:s)?|women)\b|\bfemale\s+count\s*[:=]\s*(\d+)\b)""")
        val numbers=keywords.flatMap{pattern.findAll(it).map{m->(m.groups[1]?.value?:m.groups[2]!!.value).toInt()}.toList()}.distinct()
        require(numbers.size<=1&&numbers.all{it>=1}){"The specified participant count is conflicting or invalid."}
        return numbers.singleOrNull()
    }

    fun plan(c:Context,selected:JSONObject,producer:NexusPrivateReviewSource.Binding?,project:String,seed:Long,
             scores:JSONObject,keywords:List<String>,signal:CancellationSignal,reference:Uri?=null):JSONObject{
        val method=NexusKnowledgeFiles.binding(selected)
        require(method.profile=="K02"&&method.kind=="knowledge"&&seed>=0)
        NexusKnowledgeFiles.requireStudySelection(c,selected)
        val policy=automaticDraw(c,selected,signal)?:error("The selected signed Methodology does not declare automatic Theme creation.")
        // Pin the exact producer before collecting evidence. A subsequent
        // edition cannot change a reference interpretation on resume.
        val exact=NexusApprovedCreateEdition.open(c,"E09",producer,signal)
        val constraints=JSONObject().put("configuration",if(reference==null)"directed" else "combined")
        explicitFemaleCount(keywords)?.let{constraints.put("explicitFemaleCount",it)}
        reference?.let{uri->
            constraints.put("reference",NexusDirectReferenceCreator.captureThemeReference(c,uri,exact,signal))
        }
        val count=policy.getInt("population")
        val native=NexusVisualKnowledge.read(c,method,signal){reader->
            val result=JSONObject(reader.request(JSONObject().put("method","themeCreationPlan").put("expected",method.revision)
                .put("seed",seed).put("scores",scores)
                .put("keywords",JSONArray(keywords)).put("constraints",constraints).put("scorePolicy",SCORE_POLICY)
                .put("interpretationSearchPolicy","operative-diverse-frontier/3").toString()))
            require(result.getString("schema")=="asterion.theme-creation-plan/1"&&
                result.getJSONObject("methodology").getString("namespace")==method.namespace&&
                result.getJSONObject("methodology").getString("revision")==method.revision&&
                result.getLong("seed")==seed&&p.same(result.getJSONObject("automaticDraw"),policy)&&
                result.getInt("atomicPopulation")==count&&result.optInt("interpretationsPerSelection",1)==1&&
                !result.getBoolean("keywordsInfluencedRoulette")&&result.getString("scorePolicy")==SCORE_POLICY&&p.same(result.getJSONObject("scores"),scores)&&
                p.same(result.getJSONObject("constraints"),constraints)&&result.getInt("population")==count)
            val rows=result.getJSONArray("candidates")
            require(rows.length()==count)
            for(i in 0 until count){
                val row=rows.getJSONObject(i)
                require(row.getInt("index")==i&&row.getBoolean("frozen")&&p.sha.matches(row.getString("selectionDigest")))
                require(row.getJSONObject("selection").getJSONObject("atoms").length() in policy.getInt("minimumAtoms")..policy.getInt("maximumAtoms"))
            }
            result
        }
        native.put("methodologySha256",method.sha).put("creator",NexusPrivateReviewSource.uri(c,exact).toString())
        val state=JSONObject().put("schema","nexus.theme-creation-studio/1").put("project",project)
            .put("id",p.digest(native)).put("plan",native).put("drafts",JSONObject()).put("requests",JSONObject()).put("failures",JSONObject()).put("published",JSONObject())
        retain(c,state)
        return state
    }
    private fun input(c:Context,state:JSONObject,index:Int):Pair<NexusPrivateReviewSource.Binding,JSONObject>{
        val plan=state.getJSONObject("plan")
        require(state.getString("id")==p.digest(plan))
        val row=NexusKnowledgeFiles.resolve(c,plan.getJSONObject("methodology").getString("namespace"),plan.getString("methodologySha256"))
        require(row.getString("revision")==plan.getJSONObject("methodology").getString("revision"))
        val creator=NexusPrivateReviewSource.parse(c,Uri.parse(plan.getString("creator")))
        require(creator.profile=="E09"&&creator.kind=="integrated")
        val selected=plan.getJSONArray("candidates").getJSONObject(index)
        require(selected.getInt("index")==index&&selected.getBoolean("frozen")&&p.sha.matches(selected.getString("selectionDigest")))
        val saved=state.optJSONObject("requests")?.optJSONObject(index.toString())
        if(saved!=null){
            require(saved.getString("planSha256")==state.getString("id")&&saved.getString("selectionDigest")==selected.getString("selectionDigest")&&
                p.same(saved.getJSONObject("selection"),selected.getJSONObject("selection"))&&
                saved.optString("scorePolicy")==plan.optString("scorePolicy")&&
                p.same(saved.getJSONObject("scores"),plan.getJSONObject("scores"))&&
                p.canonical(saved.getJSONArray("keywords"))==p.canonical(plan.getJSONArray("keywords"))&&
                p.same(saved.getJSONObject("constraints"),plan.getJSONObject("constraints"))&&
                p.same(saved.getJSONObject("interpretation"),selected.getJSONObject("interpretation")))
            return creator to p.copy(saved)
        }
        val exact=JSONObject().put("schema","asterion.theme-creation-draft/1").put("index",index)
            .put("planSha256",state.getString("id")).put("selection",selected.getJSONObject("selection"))
            .put("selectionDigest",selected.getString("selectionDigest")).put("methodologySha256",plan.getString("methodologySha256"))
            .put("scores",plan.getJSONObject("scores")).put("keywords",plan.getJSONArray("keywords"))
            .put("constraints",plan.getJSONObject("constraints"))
        plan.optString("scorePolicy").takeIf{it.isNotBlank()}?.let{exact.put("scorePolicy",it)}
        selected.optJSONObject("interpretation")?.let{exact.put("interpretation",it)}
        if(plan.optInt("interpretationsPerSelection",1)>1){
            val prior=JSONArray()
            val drafts=state.getJSONObject("drafts")
            for(j in 0 until index){
                if(plan.getJSONArray("candidates").getJSONObject(j).getString("selectionDigest")!=selected.getString("selectionDigest"))continue
                drafts.optJSONObject(j.toString())?.optJSONObject("interpretationWitness")?.let{witness->
                    val measured=witness.optJSONObject("operationalInterpretation")
                    if(plan.optString("interpretationSearchPolicy")!="operative-diverse-frontier/3"||
                        (witness.optBoolean("connected")&&measured?.optBoolean("operationalCoherent")==true&&
                            measured.optBoolean("strictOrderClosureComplete")&&p.sha.matches(measured.optString("effectiveMeaningDigest"))&&
                            measured.optJSONObject("effectiveFacts")?.length()?.let{it>0}==true)){
                        prior.put(witness)
                    }
                }
            }
            exact.put("previousRealizedInterpretations",prior)
            exact.put("interpretationTask",JSONObject().put("objective",if(selected.optJSONObject("interpretation")?.optString("operationalClosurePolicy") in setOf("strict-ordered-effects/2","strict-ordered-effects/3"))
                "distinct-coherent-inter-atom-relationships/2" else "distinct-coherent-inter-atom-relationships")
                .put("preserveFrozenAtoms",true).put("preserveOwnerScores",true).put("previousGraphsAreAlternativesNotTemplates",true)
                .apply{if(selected.optJSONObject("interpretation")?.optBoolean("learnedElaborationRequested")==true){
                    put("distinctLearnedElaboration","Retain the exact required authored relationship/effect graph and heavy-atom construction. Use acquired reasoning for an additional meaningful compatible relation or scenario. If useful, attach typed learned scene effects to actual relation roles with existing frozen atom scene bindings, such as a genuinely different placement or luminance relationship. The native solver applies these alongside the unchanged authored effects. No change to frozen atoms or scores.")
                }})
            // Freeze the actual interpretation context before native
            // construction; resuming or publishing never changes its seed
            // or incorporates a subsequently completed alternative.
            val requests=state.optJSONObject("requests")?:JSONObject().also{state.put("requests",it)}
            requests.put(index.toString(),p.copy(exact));retain(c,state)
        }else if(plan.has("automaticDraw")){
            // Earlier finished independent results are concrete comparison
            // evidence. Freeze exactly what was known when this item began;
            // subsequent resumes will not introduce a new instruction.
            val drafts=state.getJSONObject("drafts")
            val earlier=JSONArray()
            for(j in 0 until index)drafts.optJSONObject(j.toString())?.let{row->
                earlier.put(JSONObject().put("index",j).put("description",row.getString("description"))
                    .put("composition",row.getJSONObject("composition")).put("receipt",row.getString("receipt")))
            }
            exact.put("previousRealizedThemes",earlier)
            state.getJSONObject("requests").put(index.toString(),p.copy(exact));retain(c,state)
        }
        return creator to exact
    }
    fun draft(c:Context,state:JSONObject,index:Int,signal:CancellationSignal):JSONObject{
        val(creator,exact)=input(c,state,index)
        val value=NexusDirectWrittenCreator.theme(c,exact,creator,state.getString("project"),signal)
        require(value.optInt("index",-1)==index&&p.sha.matches(value.getString("receipt"))){"The native Theme draft is incomplete."}
        if(state.getJSONObject("plan").optInt("interpretationsPerSelection",1)>1){
            val witness=value.optJSONObject("interpretationWitness")
            val operational=exact.optJSONObject("interpretation")?.optString("operationalClosurePolicy") in setOf("strict-ordered-effects/2","strict-ordered-effects/3")
            fun effective(w:JSONObject)=w.optJSONObject("operationalInterpretation")?.optString("effectiveMeaningDigest")?.takeIf{p.sha.matches(it)}
            fun signature(w:JSONObject)=if(operational)effective(w)?:"" else w.optString("authoredRelationshipDigest").takeIf{p.sha.matches(it)}
                ?:w.optString("structuralDigest")
            val prior=exact.optJSONArray("previousRealizedInterpretations")?:JSONArray()
            val supported=witness!=null&&witness.optBoolean("connected")&&witness.optInt("distinctInterAtomRelations")>0&&p.sha.matches(signature(witness))&&
                (!operational||witness.optJSONObject("operationalInterpretation")?.let{it.optBoolean("operationalCoherent")&&it.optBoolean("strictOrderClosureComplete")}==true)
            val repeated=supported&&(0 until prior.length()).any{
                val earlier=prior.getJSONObject(it);val current=checkNotNull(witness)
                if(operational&&effective(earlier)!=null&&effective(current)!=null)effective(earlier)==effective(current)
                else if(earlier.optBoolean("authoredInterpretationPreserved")&&current.optBoolean("authoredInterpretationPreserved"))
                    earlier.optString("authoredRelationshipDigest")==current.optString("authoredRelationshipDigest")
                else earlier.optString("structuralDigest")==current.optString("structuralDigest")
            }
            value.put("interpretationState",if(!supported)"structural-distinction-unverified" else if(repeated)"repeated-interpretation" else "distinct-relationship-interpretation")
        }
        if(state.getJSONObject("plan").has("automaticDraw")){
            val description=value.getString("description").trim()
            require(description.isNotEmpty()){ "The native result contains no written Theme." }
            fun comparable(text:String)=text.trim().replace(Regex("""\s+""")," ").lowercase(java.util.Locale.ROOT)
            val previous=state.getJSONObject("drafts")
            require(previous.keys().asSequence().filter{it!=index.toString()}.none{key->
                comparable(previous.getJSONObject(key).getString("description"))==comparable(description)
            }){"The native result repeats an earlier Theme. The draw remains frozen."}
            value.put("distinctDescriptionVerified",true).put("creativeQualityVerified",false)
        }
        state.getJSONObject("drafts").put(index.toString(),value)
        state.getJSONObject("failures").remove(index.toString());retain(c,state)
        return state
    }
    fun publish(c:Context,state:JSONObject,index:Int,signal:CancellationSignal):JSONObject{
        val(creator,exact)=input(c,state,index)
        val receipt=state.getJSONObject("drafts").getJSONObject(index.toString()).getString("receipt")
        val result=NexusDirectWrittenCreator.theme(c,exact,creator,state.getString("project"),signal,true,receipt)
        require(result.getString("profile")=="K03"&&result.getString("creationResultSha256")==receipt)
        state.getJSONObject("published").put(index.toString(),JSONObject().put("namespace",result.getString("namespace")).put("sha256",result.getString("sha256")))
        retain(c,state);return result
    }
}
