package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Internal acquired plan, not an exposed score notation requirement. The
 * original text, exact independently planned score/alignment and native
 * renderer controls remain bound to a specific Voice revision and work. */
internal object NexusOriginalSingingPlan{
    const val POLICY="asterion.voice-acquired-original-singing-plan/1"
    private const val SCHEMA="nexus.original-singing-plan/1"
    private const val FORM_POLICY="asterion.voice-original-form-continuity/1"
    private const val CUMULATIVE_FORM_POLICY="asterion.voice-original-form-continuity/2"
    private const val RELATIONAL_FORM_POLICY="asterion.voice-original-form-continuity/3"
    private val p=NexusCorpusProtocol
    private fun covers(script:String,phrases:List<String>):Boolean{
        var at=0
        for(phrase in phrases){
            while(at<script.length&&script[at].isWhitespace())at++
            if(phrase.isEmpty()||!script.regionMatches(at,phrase,0,phrase.length))return false
            at+=phrase.length
        }
        while(at<script.length&&script[at].isWhitespace())at++
        return at==script.length
    }
    data class Plan(val rows:List<JSONObject>,val evidence:List<JSONObject>,val digest:String,
                    val literalPhrases:List<String>,val pauses:List<Long?>,val phraseBoundary:List<Boolean>){
        fun pause(index:Int,gap:Long):Long=Math.addExact(pauses[index]?:0L,if(index>0&&phraseBoundary[index])gap else 0L)
    }
    fun read(raw:String,script:String,producer:String,revision:String):Plan{
        require(NexusJournalWire.admitLocal(p.utf8(raw).size.toLong())){"Insufficient memory for the retained exact singing plan."}
        val row=JSONObject(raw)
        require(row.getString("schema")==SCHEMA&&row.getString("policy")==POLICY&&row.getString("producer")==producer&&row.getString("revision")==revision&&row.getString("scriptDigest")==p.digest(script))
        val entries=row.getJSONArray("phrases");require(entries.length()>0)
        val evidence=List(entries.length()){i->p.copy(entries.getJSONObject(i))}
        require(covers(script,evidence.map{it.getString("text")})){"The retained singing plan changed the original words."}
        if(row.has("originalFormPolicy")){
            val formPolicy=row.getString("originalFormPolicy")
            require(formPolicy in setOf(FORM_POLICY,CUMULATIVE_FORM_POLICY,RELATIONAL_FORM_POLICY))
            var prior:Any=JSONObject.NULL
            for((i,entry)in evidence.withIndex()){
                val form=entry.getJSONObject("originalForm")
                require(form.getString("policy")==formPolicy&&form.getInt("ordinal")==i&&
                    p.canonical(form.get("previous"))==p.canonical(prior)&&!form.getBoolean("claimsIndependentMusicalQuality")&&
                    form.getInt("nativeScoreCandidate")>=0&&form.getInt("alignmentCandidatesTried")>0&&
                    form.getDouble("meanTokenNll").let{it.isFinite()&&it>=0.0}&&form.getDouble("continuityPrior").let{it.isFinite()&&it>=0.0})
                val next=form.getJSONObject("next");val body=next.getJSONObject("body")
                require(p.sha.matches(next.getString("digest"))&&body.getString("policy")==formPolicy&&body.getString("revision")==revision&&
                    body.getInt("through")==i+1&&body.getJSONArray("summary").length()==4)
                if(formPolicy==CUMULATIVE_FORM_POLICY||formPolicy==RELATIONAL_FORM_POLICY){
                    val memory=body.getJSONObject("musical")
                    require(memory.getLong("phrases")==i+1L&&memory.getLong("notes")>=i+1L)
                    val maximum=Math.multiplyExact(i+1L,1024L)
                    for((key,size)in listOf("pitch" to 12,"interval" to 5,"duration" to 5)){
                        val bins=memory.getJSONArray(key);require(bins.length()==size)
                        var mass=0L
                        for(j in 0 until size){val n=bins.getLong(j);require(n>=0L);mass=Math.addExact(mass,n)}
                        require(mass<=maximum&&mass%1024L==0L&&(key!="pitch"||mass==maximum))
                    }
                }
                if(formPolicy==RELATIONAL_FORM_POLICY)validateRelational(body.getJSONObject("relational"),i+1L)
                prior=next
            }
        }else require(evidence.none{it.has("originalForm")})
        val result=ArrayList<JSONObject>();val renderedEvidence=ArrayList<JSONObject>();val pauses=ArrayList<Long?>();val phraseBoundary=ArrayList<Boolean>()
        for(entry in evidence){
            val rate=entry.getInt("sampleRate");val notes=entry.getJSONArray("notes");val phones=entry.getJSONArray("phones")
            require(entry.getString("policy")==POLICY&&entry.getString("revision")==revision&&!entry.getBoolean("independentOriginalityAccepted")&&!entry.getBoolean("independentMusicalQualityAccepted")&&
                rate>0&&notes.length()>0&&notes.length()==phones.length()&&entry.getString("language").isNotBlank()&&entry.getJSONObject("originalScore").getString("kind")=="singing"&&entry.getJSONObject("alignment").getJSONArray("segments").length()==notes.length())
            val rests=entry.optJSONArray("restsBefore");require(rests==null||rests.length()==notes.length())
            var frames=0L
            for(i in 0 until notes.length()){
                require(phones.getInt(i)>0);val n=notes.getJSONObject(i);val hz=n.getDouble("frequency_hz")
                require(hz.isFinite()&&hz>=1.0&&hz<rate/2.0&&n.getLong("samples")>0)
                val rest=rests?.getLong(i)?:0L;require(rest>=0)
                frames=Math.addExact(Math.addExact(frames,rest),n.getLong("samples"))
            }
            require(frames==entry.getLong("frames"))
            fun emit(a:Int,z:Int,rest:Long?,split:Boolean){
                val localPhones=JSONArray();val localNotes=JSONArray()
                for(i in a until z){localPhones.put(phones.getInt(i));localNotes.put(notes.getJSONObject(i))}
                val controls=JSONObject().put("text",entry.getString("text")).put("language",entry.getString("language")).put("phones",localPhones).put("notes",localNotes)
                if(entry.optString("scoreConditioningPolicy")=="asterion.voice-source-score-conditioned-performance/1"){
                    controls.put("originalSingingSource",JSONObject().put("plan",entry).put("segmentStart",a).put("segmentEnd",z))
                }
                result+=controls
                // Preserve old contiguous journals byte for byte. Rest runs
                // retain the whole source plan with exact slice and sample offset.
                renderedEvidence+=if(split)JSONObject().put("sourcePlan",entry).put("segmentStart",a).put("segmentEnd",z).put("restBefore",rest?:0L)else entry
                pauses+=rest;phraseBoundary+=a==0
            }
            if(rests==null){emit(0,notes.length(),null,false)}else{
                require((0 until rests.length()).any{rests.getLong(it)>0})
                var a=0
                for(i in 1 until notes.length())if(rests.getLong(i)>0){
                    val leading=rests.getLong(a);emit(a,i,leading,true);a=i
                }
                val leading=rests.getLong(a);emit(a,notes.length(),leading,true)
            }
        }
        return Plan(result,renderedEvidence,p.digest(row),evidence.map{it.getString("text")},pauses,phraseBoundary)
    }
    /** Exact bounded state counters in the versioned native own-score memory.
     * This is retained production context, never a personal appreciation
     * rating or raw score. Its native digest is independently reopened. */
    internal fun validateRelational(memory:JSONObject,through:Long){
        require(memory.length()==7&&memory.has("last")&&memory.getLong("through")==through)
        val phrases=memory.getLong("observedPhrases");val events=memory.getLong("events")
        require(phrases in 0..through&&events>=phrases)
        val states=memory.getJSONArray("states");require(states.length()==25)
        val counts=LongArray(25){states.getLong(it).also{n->require(n>=0)}}
        require(counts.fold(0L){a,n->Math.addExact(a,n)}==events)
        val incoming=LongArray(25);val outgoing=LongArray(25)
        fun edges(key:String):Long{
            val rows=memory.getJSONArray(key);require(rows.length()<=625)
            var prior=-1;var total=0L
            for(i in 0 until rows.length()){
                val row=rows.getJSONArray(i);require(row.length()==2)
                val index=row.getInt(0);val count=row.getLong(1)
                require(index in 0..624&&index>prior&&count>0L);prior=index
                total=Math.addExact(total,count)
                outgoing[index/25]=Math.addExact(outgoing[index/25],count)
                incoming[index%25]=Math.addExact(incoming[index%25],count)
            }
            return total
        }
        require(edges("local")==events-phrases&&edges("boundary")<=maxOf(0L,phrases-1))
        require(counts.indices.all{incoming[it]<=counts[it]&&outgoing[it]<=counts[it]})
        if(!memory.isNull("last")){
            val last=memory.getInt("last");require(last in counts.indices&&counts[last]>0L&&through>0L)
        }
    }
    fun harmony(source:Plan,policy:String,check:()->Unit):Plan{
        require(policy in setOf(NexusOriginalHarmony.POLICY,NexusOriginalHarmony.LEGACY_POLICY))
        if(policy==NexusOriginalHarmony.LEGACY_POLICY)return legacyHarmony(source,check)
        require(source.rows.size==source.evidence.size&&source.rows.size==source.phraseBoundary.size)
        val segmentCount=source.rows.fold(0L){sum,row->Math.addExact(sum,row.getJSONArray("notes").length().toLong())}
        require(NexusJournalWire.admitLocal(Math.multiplyExact(segmentCount,384L),3))
        data class NoteKey(val phrase:Int,val id:String)
        data class Binding(val phrase:Int,val plan:JSONObject,val first:Int,val end:Int,val indices:List<Int>)
        val events=ArrayList<NexusOriginalHarmony.Note>()
        val ids=LinkedHashMap<NoteKey,Int>()
        val bindings=ArrayList<Binding>()
        var phrase=-1
        for(i in source.rows.indices){
            check()
            if(source.phraseBoundary[i])phrase++
            require(phrase>=0)
            val evidence=source.evidence[i]
            val entry=evidence.optJSONObject("sourcePlan")?:evidence
            val alignment=entry.getJSONObject("alignment").getJSONArray("segments")
            val first=evidence.optInt("segmentStart",0);val end=evidence.optInt("segmentEnd",alignment.length())
            val notes=source.rows[i].getJSONArray("notes")
            require(end-first==notes.length()&&first>=0&&end<=alignment.length())
            val indices=(0 until notes.length()).map{j->
                val key=NoteKey(phrase,alignment.getJSONObject(first+j).getString("note_id"))
                val note=notes.getJSONObject(j);val hz=note.getDouble("frequency_hz");val frames=note.getLong("samples")
                val index=ids.getOrPut(key){events.add(NexusOriginalHarmony.Note(hz,0));events.lastIndex}
                require(index==events.lastIndex&&events[index].hz==hz){"The original note must retain its contiguous phone alignment."}
                events[index]=events[index].copy(samples=Math.addExact(events[index].samples,frames))
                index
            }
            bindings+=Binding(phrase,entry,first,end,indices)
        }
        val pitches=NexusOriginalHarmony.lower(events,check)
        // One independently voiced pitch per original note, not per phone.
        // Preserve acquired expressive effort/dynamics as intentional score
        // controls; a different lower voice does not inherit a claimed
        // register technique. Its new score reaches the trained context.
        val derived=HashMap<Int,JSONObject>()
        val rows=source.rows.mapIndexed{i,row->
            val binding=bindings[i]
            val old=row.getJSONArray("notes")
            val notes=JSONArray((0 until old.length()).map{j->JSONObject()
                .put("samples",old.getJSONObject(j).getLong("samples"))
                .put("frequency_hz",pitches[binding.indices[j]])})
            val authored=derived.getOrPut(binding.phrase){
                p.copy(binding.plan).apply{
                    val score=getJSONObject("originalScore").getJSONArray("notes")
                    for(j in 0 until score.length()){
                        val note=score.getJSONObject(j)
                        val index=checkNotNull(ids[NoteKey(binding.phrase,note.getString("id"))])
                        note.put("frequency_hz",pitches[index]).put("register","generic")
                    }
                    val full=getJSONArray("notes");val alignment=getJSONObject("alignment").getJSONArray("segments")
                    require(full.length()==alignment.length())
                    for(j in 0 until full.length()){
                        val index=checkNotNull(ids[NoteKey(binding.phrase,alignment.getJSONObject(j).getString("note_id"))])
                        full.getJSONObject(j).put("frequency_hz",pitches[index])
                    }
                    put("harmonyPolicy",policy).put("sourceOriginalPlanDigest",source.digest)
                }
            }
            p.copy(row).apply{
                put("notes",notes)
                if(has("originalSingingSource")){
                    put("originalSingingSource",JSONObject().put("plan",authored)
                        .put("segmentStart",binding.first).put("segmentEnd",binding.end))
                }
            }
        }
        val evidence=rows.mapIndexed{i,row->JSONObject().put("policy",policy)
            .put("sourceOriginalPlanDigest",source.digest).put("sourcePlan",source.evidence[i])
            .put("notes",row.getJSONArray("notes")).put("claimsIndependentMusicalQuality",false)
            .put("derivedScore",derived.getValue(bindings[i].phrase).getJSONObject("originalScore"))}
        val digest=p.digest(JSONObject().put("policy",policy).put("sourceOriginalPlanDigest",source.digest).put("rows",JSONArray(rows)))
        return source.copy(rows=rows,evidence=evidence,digest=digest)
    }
    private fun legacyHarmony(source:Plan,check:()->Unit):Plan{
        val noteCount=source.rows.fold(0L){sum,row->Math.addExact(sum,row.getJSONArray("notes").length().toLong())}
        require(NexusJournalWire.admitLocal(Math.multiplyExact(noteCount,256L),2))
        val notes=source.rows.flatMap{row->
            val items=row.getJSONArray("notes")
            (0 until items.length()).map{i->items.getJSONObject(i).let{
                NexusOriginalHarmony.Note(it.getDouble("frequency_hz"),it.getLong("samples"))
            }}
        }
        require(notes.size.toLong()==noteCount)
        val pitches=NexusOriginalHarmony.lower(notes,check)
        var cursor=0
        val rows=source.rows.map{row->
            val old=row.getJSONArray("notes")
            // The native singing graph receives a new, distinct pitch
            // control. Do not falsely present the source score's learned
            // original-performance assertions as an acquired harmony.
            p.copy(row).apply{
                remove("originalSingingSource")
                put("notes",JSONArray((0 until old.length()).map{i->
                    JSONObject().put("samples",old.getJSONObject(i).getLong("samples"))
                        .put("frequency_hz",pitches[cursor++])
                }))
            }
        }
        require(cursor==pitches.size)
        val evidence=rows.mapIndexed{i,row->JSONObject().put("policy",NexusOriginalHarmony.LEGACY_POLICY)
            .put("sourceOriginalPlanDigest",source.digest).put("sourcePlan",source.evidence[i])
            .put("notes",row.getJSONArray("notes")).put("claimsIndependentMusicalQuality",false)}
        val digest=p.digest(JSONObject().put("policy",NexusOriginalHarmony.LEGACY_POLICY).put("sourceOriginalPlanDigest",source.digest)
            .put("rows",JSONArray(rows)))
        return source.copy(rows=rows,evidence=evidence,digest=digest)
    }
    fun compose(c:Context,pin:NexusPrivateReviewSource.Binding,script:String,signal:CancellationSignal,progress:(String)->Unit):String =
        composeInternal(c,pin,script,signal,null,progress)
    fun composeDuet(c:Context,pin:NexusPrivateReviewSource.Binding,duet:JSONObject,signal:CancellationSignal,progress:(String)->Unit):String {
        NexusOriginalDuet.validate(duet)
        return composeInternal(c,pin,duet.getString("lyrics"),signal,duet,progress)
    }
    /** The same words can have an independent, learned simultaneous score.
     * The old unconditioned interval search is not used as a composer. */
    fun composeCompanion(c:Context,pin:NexusPrivateReviewSource.Binding,script:String,first:String,signal:CancellationSignal,progress:(String)->Unit):String? {
        read(first,script,pin.sha,pin.revision)
        return NexusVisualKnowledge.read(c,pin,signal) paired@{native->
            val info=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","inspect").toString()))
            val acquired=info.optJSONObject("originalEnsembleContext")
            val form=info.optString("originalFormPolicy")
            if(acquired?.optString("policy")!=NexusOriginalParallelSong.ACQUIRED_POLICY||form !in setOf(FORM_POLICY,CUMULATIVE_FORM_POLICY,RELATIONAL_FORM_POLICY))return@paired null
            val annotation=checkNotNull(acquired).getString("enrolledAnnotation")
            require(p.sha.matches(annotation)&&!acquired.getBoolean("independentMusicalQualityAccepted"))
            val original=JSONObject(first).getJSONArray("phrases")
            val accepted=ArrayList<JSONObject>()
            for(i in 0 until original.length()){
                signal.throwIfCanceled();progress("Composing independent simultaneous voice · phrase ${i+1}")
                val peer=original.getJSONObject(i);val literal=peer.getString("text")
                val request=JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","plan-singing").put("text",literal)
                    .put("instruction","Compose an independent simultaneous vocal part on the same lyric and clock")
                    .put("originalForm",JSONObject().put("policy",form).put("ordinal",i).put("previous",accepted.lastOrNull()?.getJSONObject("originalForm")?.getJSONObject("next")?:JSONObject.NULL))
                    .put("originalPairedScore",p.copy(peer).put("policy",NexusOriginalParallelSong.ACQUIRED_POLICY))
                val next=try{JSONObject(native.request(request.toString())).put("text",literal)}catch(e:Exception){
                    signal.throwIfCanceled()
                    if(e.message.orEmpty().contains("E_INCONCLUSIVE: acquired original singing"))return@paired null
                    throw e
                }
                require(next.getString("revision")==pin.revision&&next.getString("policy")==POLICY&&
                    next.getString("scoreConditioningPolicy")=="asterion.voice-source-score-conditioned-performance/1"&&next.getInt("sampleRate")==peer.getInt("sampleRate")&&next.getLong("frames")==peer.getLong("frames"))
                val proof=next.getJSONObject("originalPairedScore")
                require(proof.getString("policy")==NexusOriginalParallelSong.ACQUIRED_POLICY&&next.getJSONObject("originalEnsembleContext").getString("enrolledAnnotation")==annotation)
                NexusOriginalParallelSong.validatePair(peer,next,proof)
                accepted+=next
            }
            val result=p.canonical(JSONObject().put("schema",SCHEMA).put("policy",POLICY).put("producer",pin.sha).put("revision",pin.revision)
                .put("scriptDigest",p.digest(script)).put("phrases",JSONArray(accepted)).put("originalFormPolicy",form))
            read(result,script,pin.sha,pin.revision);result
        }
    }
    private fun composeInternal(c:Context,pin:NexusPrivateReviewSource.Binding,script:String,signal:CancellationSignal,duet:JSONObject?,progress:(String)->Unit):String = NexusVisualKnowledge.read(c,pin,signal){native->
        val inspect=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","inspect").toString()))
        val inventory=NexusVoiceInventory.read(inspect,pin.revision);require(inventory.automaticSinging){"The current Voice edition has no acquired original singing planner."}
        val accepted=ArrayList<JSONObject>();val bindings=JSONArray();var attempted=0
        val formPolicy=inspect.optString("originalFormPolicy").takeIf{it in setOf(FORM_POLICY,CUMULATIVE_FORM_POLICY,RELATIONAL_FORM_POLICY)}
        if(duet!=null)require(formPolicy!=null){"No acquired joint original vocal form continuity"}
        NexusVoicePhrasePlan.measuredDraftByLine(script,signal::throwIfCanceled){line,text->
            progress("Planning original sung phrases · ${++attempted} measured segments")
            try{
                val request=JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","plan-singing").put("text",text)
                    .put("instruction",if(duet==null)"Construct a new original vocal performance"else NexusOriginalDuet.instruction(duet,line))
                if(formPolicy!=null)request.put("originalForm",JSONObject().put("policy",formPolicy).put("ordinal",accepted.size)
                    .put("previous",accepted.lastOrNull()?.getJSONObject("originalForm")?.getJSONObject("next")?:JSONObject.NULL))
                val plan=JSONObject(native.request(request.toString())).put("text",text)
                require(plan.getString("revision")==pin.revision&&plan.getString("policy")==POLICY&&plan.getInt("sampleRate")==inventory.rate&&plan.getInt("frames") in 1..inventory.samples&&
                    plan.getJSONArray("phones").length() in 1..inventory.capacity)
                if(duet!=null)bindings.put(NexusOriginalDuet.binding(duet,line,request,plan))
                accepted+=plan;true
            }catch(e:Exception){
                signal.throwIfCanceled()
                if(listOf("E_INCONCLUSIVE: acquired original singing","E_INCONCLUSIVE: complete original singing","E_CAPACITY: original singing","E_CAPACITY: acquired Voice","E_BUDGET: complete context exceeds owned admitted capacity","E_BUDGET: complete captured context exceeds admitted capacity").any{e.message.orEmpty().contains(it)})false else throw e
            }
        }
        val plan=JSONObject().put("schema",SCHEMA).put("policy",POLICY).put("producer",pin.sha).put("revision",pin.revision).put("scriptDigest",p.digest(script)).put("phrases",JSONArray(accepted))
        if(formPolicy!=null)plan.put("originalFormPolicy",formPolicy)
        if(duet!=null)plan.put("duetPolicy",NexusOriginalDuet.SCORE).put("duetSource",p.digest(duet)).put("duetRoleBindings",bindings)
        val wire=p.canonical(plan);require(NexusJournalWire.admitLocal(p.utf8(wire).size.toLong())){"Insufficient memory for the exact planned vocal work."}
        read(wire,script,pin.sha,pin.revision);if(duet!=null)NexusOriginalDuet.score(duet,wire,pin);wire
    }
}
