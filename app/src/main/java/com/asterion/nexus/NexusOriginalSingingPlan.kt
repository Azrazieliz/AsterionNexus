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
    fun harmony(source:Plan,check:()->Unit):Plan{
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
        val evidence=rows.mapIndexed{i,row->JSONObject().put("policy",NexusOriginalHarmony.POLICY)
            .put("sourceOriginalPlanDigest",source.digest).put("sourcePlan",source.evidence[i])
            .put("notes",row.getJSONArray("notes")).put("claimsIndependentMusicalQuality",false)}
        val digest=p.digest(JSONObject().put("policy",NexusOriginalHarmony.POLICY).put("sourceOriginalPlanDigest",source.digest)
            .put("rows",JSONArray(rows)))
        return source.copy(rows=rows,evidence=evidence,digest=digest)
    }
    fun compose(c:Context,pin:NexusPrivateReviewSource.Binding,script:String,signal:CancellationSignal,progress:(String)->Unit):String = NexusVisualKnowledge.read(c,pin,signal){native->
        val inspect=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","inspect").toString()))
        val inventory=NexusVoiceInventory.read(inspect,pin.revision);require(inventory.automaticSinging){"The current Voice edition has no acquired original singing planner."}
        val accepted=ArrayList<JSONObject>();var attempted=0
        NexusVoicePhrasePlan.measuredDraft(script,signal::throwIfCanceled){text->
            progress("Planning original sung phrases · ${++attempted} measured segments")
            try{
                val request=JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","plan-singing").put("text",text)
                    .put("instruction","Construct a new original vocal performance")
                val plan=JSONObject(native.request(request.toString())).put("text",text)
                require(plan.getString("revision")==pin.revision&&plan.getString("policy")==POLICY&&plan.getInt("sampleRate")==inventory.rate&&plan.getInt("frames") in 1..inventory.samples&&
                    plan.getJSONArray("phones").length() in 1..inventory.capacity)
                accepted+=plan;true
            }catch(e:Exception){
                signal.throwIfCanceled()
                if(listOf("E_INCONCLUSIVE: acquired original singing","E_INCONCLUSIVE: complete original singing","E_CAPACITY: original singing","E_CAPACITY: acquired Voice","E_BUDGET: complete context exceeds owned admitted capacity","E_BUDGET: complete captured context exceeds admitted capacity").any{e.message.orEmpty().contains(it)})false else throw e
            }
        }
        val plan=JSONObject().put("schema",SCHEMA).put("policy",POLICY).put("producer",pin.sha).put("revision",pin.revision).put("scriptDigest",p.digest(script)).put("phrases",JSONArray(accepted))
        val wire=p.canonical(plan);require(NexusJournalWire.admitLocal(p.utf8(wire).size.toLong())){"Insufficient memory for the exact planned vocal work."}
        read(wire,script,pin.sha,pin.revision);wire
    }
}
