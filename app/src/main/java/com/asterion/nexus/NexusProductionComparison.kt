package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Targets stay on the evaluation side of the learning boundary. The
 * signed selection only records the digest of the prospective suite. */
internal object NexusProductionComparison {
    private val store=NexusIntegratedExecutables
    private val p=NexusCorpusProtocol
    private fun JSONArray.rows()=(0 until length()).map{getJSONObject(it)}
    private fun JSONArray.strings()=(0 until length()).map{getString(it)}
    private fun normalized(s:String)=s.trim().lowercase().replace(Regex("\\s+")," ")
    private fun wave(source:File,rate:Int):JSONObject{
        require(source.length() in 44..524288){"Choose a short PCM reference under 512 KiB"}
        val raw=source.readBytes()
        val bytes=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        fun tag()=String(ByteArray(4).also{bytes.get(it)},Charsets.US_ASCII)
        require(tag()=="RIFF"&&bytes.int==raw.size-8&&tag()=="WAVE")
        var data:Int?=null
        var n=0
        var format=false
        while(bytes.remaining()>=8){
            val key=tag();val size=bytes.int;val start=bytes.position()
            require(size in 0..bytes.remaining())
            if(key=="fmt "){
                require(!format&&size>=16&&bytes.short.toInt()==1&&bytes.short.toInt()==2&&bytes.int==rate&&
                    bytes.int==4*rate&&bytes.short.toInt()==4&&bytes.short.toInt()==16){"Use stereo 16-bit PCM WAV at $rate Hz"}
                format=true
            }
            if(key=="data"){require(data==null&&size%4==0);data=start;n=size/4}
            bytes.position(start+size+size%2)
        }
        require(format&&n in 128..32768&&bytes.remaining()==0){"Use 128–32768 samples per channel"}
        val start=checkNotNull(data)
        val v=JSONArray()
        for(c in 0..1)for(i in 0 until n)v.put(bytes.getShort(start+4*i+c*2).toDouble()/32768.0)
        return JSONObject().put("shape",JSONArray(listOf(1,2,n))).put("values",v)
    }
    private fun image(c:Context,file:File,signal:CancellationSignal):JSONObject{
        val view=NexusVisualKnowledge.projection(c,Uri.fromFile(file),signal)
        require(view.getString("sha256")==file.nameWithoutExtension)
        val rgba=view.getString("rgba")
        val v=JSONArray()
        for(channel in 0..2)for(y in 0..15)for(x in 0..15){
            var n=0
            for(i in 0..1)for(j in 0..1){
                val offset=8*((2*y+i)*32+2*x+j)
                require(rgba.substring(offset+6,offset+8)=="ff"){"Use opaque localization examples"}
                n+=rgba.substring(offset+channel*2,offset+channel*2+2).toInt(16)
            }
            v.put(n/510.0-1.0)
        }
        return JSONObject().put("shape",JSONArray(listOf(1,3,16,16))).put("values",v).put("dtype","f32le")
    }
    fun reserve(c:Context,profile:String,purpose:String,brief:String,arg:String,truth:String,statement:String,
                uri:Uri?,signal:CancellationSignal):JSONObject{
        val baseline=checkNotNull(store.current(c,profile,signal)){"Learn a baseline first"}
        require(purpose in listOf("preserve","novel","difficult")&&brief.isNotBlank())
        val row=JSONObject().put("purpose",purpose).put("brief",brief.trim())
        fun text(v:String,max:Int)=v.trim().also{require(it.isNotBlank()&&p.utf8(it).size<=max){"Required text exceeds $max bytes or is empty"}}
        fun numbers(n:Int):List<Double>{
            val values=truth.trim().split(Regex("\\s+")).map{it.toDouble()}
            require(values.size==n&&values.all{it.isFinite()&&kotlin.math.abs(it)<=1000000})
            return values
        }
        text(brief,when(profile){"E07"->254;"E06"->456;"E08"->32;"E03","E04"->46;"E09"->90;else->94})
        when(profile){
            "E03"->{
                val dims=numbers(3);require(dims.all{it>=0}&&dims.any{it>0})
                row.put("argument",text(arg,126)).put("truth",JSONArray(dims))
            }
            "E04"->row.put("argument",arg.trim().toInt().also{require(it in 1..65535)}).put("truth",JSONArray(numbers(2)))
            "E05"->row.put("argument",text(arg,254))
            "E06"->{
                val phones=if(arg.isBlank())emptyList()else arg.trim().split(Regex("\\s+")).map{it.toInt()}
                require(phones.size<=4&&phones.all{it>=0})
                val notes=JSONArray()
                if(truth.isNotBlank())for(pair in truth.trim().split(Regex("\\s+"))){
                    val values=pair.split("/")
                    require(values.size==2)
                    notes.put(JSONObject().put("frequency_hz",values[0].toDouble().also{require(it in 1.0..4000.0)})
                        .put("samples",values[1].toInt().also{require(it in 1..1536)}))
                }
                require(notes.length()==0||notes.length()==phones.size)
                row.put("argument",JSONArray(phones)).put("notes",notes)
            }
            "E07"->row.put("argument",text(arg,254)).put("statement",text(statement,254))
                .put("truth",listOf("entailed","contradicted","unknown").indexOf(normalized(truth)).also{require(it>=0)})
            "E08"->{
                val box=numbers(4)
                require(box.all{it in 0.0..1.0}&&box[0]<box[2]&&box[1]<box[3])
                row.put("truth",JSONArray(box))
            }
            "E09"->{
                require(arg.trim().matches(Regex("K0[1-7]")))
                val facts=JSONArray()
                for(line in text(truth,2048).lines()){
                    require('=' in line)
                    val path=line.substringBefore('=').trim().split('/')
                    require(path.size in 1..32&&path.none{it.isBlank()})
                    facts.put(JSONObject().put("path",JSONArray(path)).put("literal",line.substringAfter('=').trim()))
                }
                require(facts.length() in 1..32)
                row.put("argument",arg.trim()).put("truth",facts)
            }
            else->error("Unsupported comparison")
        }
        if(profile in setOf("E05","E06","E08")){
            val source=NexusRasterSurvey.capture(c,checkNotNull(uri),signal)
            if(profile=="E08")image(c,source,signal)else wave(source,if(profile=="E05")16000 else 8000)
            row.put("source",source.nameWithoutExtension)
        }
        row.put("caseId",p.digest(row))
        signal.throwIfCanceled()
        return store.updateProbeReview(c,profile,baseline.binding.sha){spec->
            val cases=spec.getJSONArray("cases")
            require(!spec.optBoolean("automatic")&&cases.length()<24)
            require(cases.rows().none{normalized(it.getString("brief"))==normalized(brief)||
                row.has("source")&&it.optString("source")==row.optString("source")}){"Choose distinct instructions and references"}
            cases.put(row)
        }
    }
    fun configure(c:Context,profile:String,old:JSONObject,freeze:Boolean)=store.updateProbeReview(c,profile,old.getString("baseline")){spec->
        require(p.same(old,spec))
        val a=spec.getJSONArray("cases")
        if(freeze)require(a.rows().map{it.getString("purpose")}.toSet()==setOf("preserve","novel","difficult")){
            "Include a preservation case, an unfamiliar case and a difficult or ambiguous case"
        }else if(!spec.optBoolean("automatic")&&a.length()>0)a.remove(a.length()-1)
        spec.put("automatic",freeze)
    }
    private fun focus(profile:String,field:String):String=when(profile){
        "E03"->"geometry"
        "E04"->if(field=="motionResidual")"temporal-codec" else "temporal-flow"
        "E05"->if(field=="scaleBands"||field=="dcOffset")"audio-codec" else "audio-flow"
        "E06"->when(field){"durationSamples"->"performance";"scaleBands","dcOffset"->"waveform-codec";else->"waveform-flow"}
        "E07"->"semantic-entailment"
        "E08"->"perception"
        "E09"->"native-construction"
        else->error("Unsupported comparison")
    }
    fun evaluate(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject{
        val candidate=store.evidence(c,pin)
        val baseline=candidate.getString("baselineSha256")
        val report=JSONObject().put("schema","nexus.production-comparison/1").put("baseline",baseline)
            .put("candidate",pin.sha).put("qualityAccepted",false)
        val measured=JSONArray();report.put("measurements",measured)
        fun verdict(state:String,why:String):JSONObject{
            signal.throwIfCanceled()
            report.put("state",state).put("reason",why)
            store.decide(c,pin,report,signal)
            return report
        }
        val spec=store.probeReview(c,pin.profile)
        val journal=candidate.getJSONObject("journal")
        if(spec==null||!spec.optBoolean("automatic")||spec.getString("baseline")!=baseline||
            journal.optString("comparison")!=p.digest(spec))return verdict("incomplete","No matching prospective comparison was frozen before learning.")
        val current=checkNotNull(store.current(c,pin.profile,signal)).binding
        if(current.sha!=baseline||current.namespace!=pin.namespace)
            return verdict("incomplete","The active revision or signing namespace differs from the trial baseline.")
        val prior=store.evidence(c,current).optJSONObject("journal")
        if(prior==null||prior.getString("checkpointSha256")!=journal.optString("parentCheckpoint"))
            return verdict("incomplete","The exact learning parent could not be established.")
        report.put("specification",p.digest(spec)).put("parentCheckpoint",journal.getString("parentCheckpoint"))
        report.put("capacityMigration",journal.optJSONObject("capacityMigration"))
        val cases=spec.getJSONArray("cases").rows()
        val excluded=journal.getJSONArray("acquiredRoots").strings().toSet()
        if(cases.any{it.optString("source") in excluded||p.digest(it.getString("brief")) in excluded})
            return verdict("incomplete","A comparison source overlaps a known learning root.")
        report.put("independence","Frozen inputs and known source digests checked. Related works, paraphrases and historical overlap are unverified.")
        val regressions=JSONArray();val gains=JSONArray()
        report.put("regressions",regressions).put("gains",gains)
        try{
            for(case in cases)for(stream in 0 until if(pin.profile in setOf("E07","E08"))1 else 2){
                val id=case.getString("caseId")
                measured.put(JSONObject().put("case",id).put("purpose",case.getString("purpose"))
                    .put("seed",p.digest("nexus.production-probe/1/$id/$stream")))
            }
            for((name,revision) in listOf("before" to current,"after" to pin)){
                NexusVisualKnowledge.read(c,revision,signal){native->
                    for(m in measured.rows()){
                        signal.throwIfCanceled()
                        val seed=m.getString("seed")
                        val case=cases.single{it.getString("caseId")==m.getString("case")}
                        val request=JSONObject().put("method","nativeProductionProbe").put("expected",revision.revision)
                            .put("seed",JSONArray(seed.chunked(2).map{it.toInt(16)}))
                            .put("case",p.copy(case).apply{remove("truth");remove("source")}).put("target",case.opt("truth"))
                        if(case.has("source")){
                            val f=NexusRasterSurvey.original(c,case.getString("source"),signal)
                            if(pin.profile=="E08")request.put("image",image(c,f,signal))
                            else request.put("target",wave(f,if(pin.profile=="E05")16000 else 8000))
                        }
                        val output=JSONObject(native.request(request.toString()))
                        require(output.getString("revision")==revision.revision&&!output.getBoolean("canonicalWrite")&&!output.getBoolean("qualityAccepted"))
                        m.put(name,output)
                    }
                }
            }
            for(m in measured.rows()){
                val a=m.getJSONObject("before").getJSONObject("errors");val z=m.getJSONObject("after").getJSONObject("errors")
                require(a.length()>0&&a.keys().asSequence().toSet()==z.keys().asSequence().toSet())
                for(k in a.keys()){
                    val before=a.getDouble(k);val after=z.getDouble(k)
                    require(before.isFinite()&&after.isFinite())
                    if(before==after)continue
                    val delta=JSONObject().put("case",m.getString("case")).put("field",k)
                        .put("before",before).put("after",after).put("seed",m.getString("seed"))
                    if(after>before)regressions.put(delta)else gains.put(delta)
                }
            }
        }catch(e:OperationCanceledException){throw e}
        catch(e:Exception){return verdict("failed",e.message?.take(320)?:"Paired execution failed")}
        if(regressions.length()>0){
            val first=regressions.getJSONObject(0)
            val field=first.getString("field")
            val roles=regressions.rows().groupBy{focus(pin.profile,it.getString("field"))}
            val suggestion=roles.maxByOrNull{entry->entry.value.map{it.getString("case")}.distinct().size}!!.key
            report.put("suggestedFocus",suggestion)
            return verdict("regression","${regressions.length()} measured increases. $field rose on ${first.getString("case").take(12)}. Inspect the paired evidence before refining $suggestion.")
        }
        return verdict("inconclusive","${gains.length()} measured decreases and no measured increases. These dimensions alone cannot establish production quality.")
    }
}
