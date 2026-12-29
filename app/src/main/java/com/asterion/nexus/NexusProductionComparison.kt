package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Targets stay on the evaluation side of the learning boundary. The
 * signed selection only records the digest of the prospective suite. */
internal object NexusProductionComparison {
    private val store=NexusIntegratedExecutables
    private val p=NexusCorpusProtocol
    private fun JSONArray.rows()=(0 until length()).map{getJSONObject(it)}
    private fun JSONArray.strings()=(0 until length()).map{getString(it)}
    private fun normalized(s:String)=s.trim().lowercase().replace(Regex("\\s+")," ")
    // Keep the packed path only for historical, already frozen suites.
    // New observations carry just a descriptor. Native code authenticates
    // and streams the original separately, never a shortened PCM window.
    internal fun wave(source:File,rate:Int,signal:CancellationSignal,descriptor:Boolean=false):JSONObject=
        java.io.RandomAccessFile(source,"r").use { audio ->
            fun tag()=String(ByteArray(4).also{audio.readFully(it)},Charsets.US_ASCII)
            fun u32()=Integer.reverseBytes(audio.readInt()).toLong() and 0xffffffffL
            fun u16()=java.lang.Short.reverseBytes(audio.readShort()).toInt() and 65535
            val length=audio.length()
            require(length>=44&&tag()=="RIFF"&&u32()==length-8&&tag()=="WAVE")
            var data=-1L
            var bytes=0L
            var format=false
            while(audio.filePointer<length){
                signal.throwIfCanceled()
                require(length-audio.filePointer>=8)
                val key=tag();val size=u32();val start=audio.filePointer
                val end=start+size+(size and 1L)
                require(end<=length)
                when(key){
                    "fmt "->{
                        require(!format&&size>=16&&u16()==1&&u16()==2&&u32()==rate.toLong()&&
                            u32()==4L*rate&&u16()==4&&u16()==16){"Use stereo 16-bit PCM WAV at $rate Hz"}
                        format=true
                    }
                    "data"->{require(data<0&&size%4L==0L);data=start;bytes=size}
                }
                audio.seek(end)
            }
            require(format&&data>=0&&bytes>=512){"Use at least 128 samples per channel"}
            if(descriptor)return@use JSONObject().put("schema",NexusDevelopmentAudio.SCHEMA)
                .put("bytes",length).put("frames",bytes/4).put("sampleRate",rate).put("source",source.nameWithoutExtension)
            val limit=NexusJournalWire.request
            require(bytes*2<=limit.toLong()){"The complete PCM reference exceeds the $limit byte comparison window"}
            NexusJournalWire.admit((bytes*2).toInt(),limit,8)
            audio.seek(data)
            val alphabet="0123456789abcdef"
            val buffer=ByteArray(65536)
            val payload=buildString((bytes*2).toInt()){
                var remaining=bytes
                while(remaining>0){
                    signal.throwIfCanceled()
                    val n=minOf(remaining,buffer.size.toLong()).toInt()
                    audio.readFully(buffer,0,n)
                    for(i in 0 until n){
                        val x=buffer[i].toInt() and 255
                        append(alphabet[x ushr 4]);append(alphabet[x and 15])
                    }
                    remaining-=n
                }
            }
            JSONObject().put("shape",JSONArray(listOf(1L,2L,bytes/4))).put("pcm16le",payload).put("sampleRate",rate)
        }
    private fun image(c:Context,file:File,signal:CancellationSignal):JSONObject{
        val view=NexusVisualKnowledge.projection(c,Uri.fromFile(file),signal)
        require(view.getString("sha256")==file.nameWithoutExtension)
        return localizationTensor(view)
    }
    internal fun localizationTensor(view:JSONObject):JSONObject{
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
    internal fun knowledgeAssertions(lines:List<String>):JSONArray{
        val facts=JSONArray()
        for(line in lines){
            require('=' in line)
            val path=line.substringBefore('=').trim().split('/')
            require(path.isNotEmpty()&&path.none{it.isBlank()})
            val literal=line.substringAfter('=').trim()
            val fact=JSONObject().put("path",JSONArray(path))
            val op=literal.substringBefore(' ')
            if(op in setOf("@sum","@product","@ratio")){
                val operands=literal.split(' ').drop(1).map{it.split('/')}
                require(operands.size==2&&operands.all{keys->keys.isNotEmpty()&&keys.none{it.isBlank()}&&keys!=path})
                fact.put("operator",op.drop(1)).put("related",JSONArray(operands[0])).put("operand",JSONArray(operands[1]))
            }else if(op in setOf("@same","@different","@less")&&' ' in literal){
                val other=literal.substringAfter(' ').trim().split('/')
                require(other.isNotEmpty()&&other.none{it.isBlank()}&&other!=path)
                fact.put("operator",op.drop(1)).put("related",JSONArray(other))
            }else fact.put("literal",literal)
            facts.put(fact)
        }
        require(facts.length()>0)
        return facts
    }
    /** Identical input validation for a single Creator case and a
     * conditionally approved workload. Neither operation grants training. */
    internal fun creatorCase(purpose:String,brief:String,arg:String,truth:String):JSONObject {
        require(purpose in setOf("preserve","novel","difficult")&&brief.isNotBlank()&&
            arg.trim().matches(Regex("K0[1-7]"))&&truth.isNotBlank())
        require(listOf(brief,arg,truth).sumOf{p.utf8(it).size.toLong()}<=NexusJournalWire.request/4L)
        return JSONObject().put("purpose",purpose).put("brief",brief.trim()).put("argument",arg.trim())
            .put("truth",knowledgeAssertions(truth.trim().lines()))
    }

    private fun append(spec:JSONObject,row:JSONObject) {
        val cases=spec.getJSONArray("cases")
        require(!spec.optBoolean("automatic"))
        val seen=spec.optJSONArray("used")?.strings()?.toSet().orEmpty()
        val key=normalized(row.getString("brief"))
        require(p.digest(key) !in seen&&row.optString("source") !in seen){"Choose a fresh instruction and reference"}
        require(cases.rows().none{normalized(it.getString("brief"))==key||
            row.has("source")&&it.optString("source")==row.optString("source")}){"Choose distinct instructions and references"}
        cases.put(row)
    }

    internal fun creatorWorkload(spec:JSONObject,additional:JSONArray) {
        require(!spec.optBoolean("automatic")&&spec.has(NexusCreatorReview.FIELD)&&
            spec.getInt("protectedCases")==spec.getJSONArray("cases").length()&&
            spec.getJSONArray("cases").rows().all{it.getString("purpose")=="preserve"})
        for(i in 0 until additional.length()){
            val row=additional.getJSONObject(i)
            require(row.getString("purpose") in setOf("novel","difficult"))
            append(spec,p.copy(row))
        }
        applyConfiguration("E09",spec,true,true)
        NexusComparisonRecord.admit(spec,"E09")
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
        val maximum=NexusJournalWire.request/4
        require(listOf(brief,arg,truth,statement).sumOf{p.utf8(it).size.toLong()}<=maximum){"The complete case exceeds the comparison record allowance"}
        text(brief,maximum)
        when(profile){
            "E03"->{
                val dims=numbers(3);require(dims.all{it>=0}&&dims.any{it>0})
                row.put("argument",text(arg,maximum)).put("truth",JSONArray(dims))
            }
            "E04"->row.put("argument",arg.trim().toInt().also{require(it in 1..65535)}).put("truth",JSONArray(numbers(2)))
            "E05"->row.put("argument",text(arg,maximum))
            "E06"->{
                val phones=if(arg.isBlank())emptyList()else arg.trim().split(Regex("\\s+")).map{it.toInt()}
                require(phones.all{it>=0})
                val notes=JSONArray()
                if(truth.isNotBlank())for(pair in truth.trim().split(Regex("\\s+"))){
                    val values=pair.split("/")
                    require(values.size==2)
                    notes.put(JSONObject().put("frequency_hz",values[0].toDouble().also{require(it in 1.0..4000.0)})
                        .put("samples",values[1].toInt().also{require(it>0)}))
                }
                require(notes.length()==0||notes.length()==phones.size)
                row.put("argument",JSONArray(phones)).put("notes",notes)
            }
            "E07"->row.put("argument",text(arg,maximum)).put("statement",text(statement,maximum))
                .put("truth",listOf("entailed","contradicted","unknown").indexOf(normalized(truth)).also{require(it>=0)})
            "E08"->{
                val box=numbers(4)
                require(box.all{it in 0.0..1.0}&&box[0]<box[2]&&box[1]<box[3])
                row.put("truth",JSONArray(box))
            }
            "E09"->{
                val creator=creatorCase(purpose,brief,arg,truth)
                row.put("argument",creator.getString("argument")).put("truth",creator.getJSONArray("truth"))
            }
            else->error("Unsupported comparison")
        }
        if(profile in setOf("E05","E06","E08")){
            val limit=if(profile=="E08")Long.MAX_VALUE else NexusDevelopmentAudio.maximum(baseline.admission.resources)
            val source=NexusRasterSurvey.capture(c,checkNotNull(uri),signal,limit)
            row.put("source",source.nameWithoutExtension)
            if(profile=="E08")image(c,source,signal)else{
                val rate=NexusDevelopmentAudio.clock(c,baseline.binding,signal)
                row.put(NexusDevelopmentAudio.FIELD,wave(source,rate,signal,descriptor=true))
                NexusDevelopmentAudio.validate(profile,row)
            }
        }
        row.put("caseId",NexusPairedDecision.caseId(row))
        signal.throwIfCanceled()
        return store.updateProbeReview(c,profile,baseline.binding.sha){spec->
            append(spec,row)
            NexusComparisonRecord.admit(spec,profile)
        }
    }
    fun preserve(spec:JSONObject){
        val a=spec.getJSONArray("cases")
        val seen=spec.optJSONArray("used")?.strings()?.toMutableSet()?:mutableSetOf<String>()
        for(row in a.rows()){
            seen.add(p.digest(normalized(row.getString("brief"))))
            if(row.has("source"))seen.add(row.getString("source"))
            row.put("purpose","preserve").put("caseId",NexusPairedDecision.caseId(row))
        }
        // The previous signed suite is a regression obligation, not a
        // sliding sample. Preserve every condition and its exact ordering.
        spec.put("protectedCases",a.length()).put("automatic",false).put("used",JSONArray(seen.toList()))
    }
    fun configure(c:Context,profile:String,old:JSONObject,freeze:Boolean,activate:Boolean=false)=store.updateProbeReview(c,profile,old.getString("baseline")){spec->
        require(p.same(old,spec))
        applyConfiguration(profile,spec,freeze,activate)
    }
    private fun applyConfiguration(profile:String,spec:JSONObject,freeze:Boolean,activate:Boolean){
        val a=spec.getJSONArray("cases")
        if(freeze)require(a.rows().map{it.getString("purpose")}.toSet()==setOf("preserve","novel","difficult")){
            "Include a preservation case, an unfamiliar case and a difficult or ambiguous case"
        }else if(!spec.optBoolean("automatic")&&a.length()>spec.optInt("protectedCases"))a.remove(a.length()-1)
        if(freeze){
            for(row in a.rows())row.put("caseId",NexusPairedDecision.caseId(row))
            if(activate){
                require(listOf("novel","preserve","difficult").all{label->a.rows().count{it.getString("purpose")==label}>=2}){
                    "Activation needs at least two distinct works in each group"
                }
                if(profile=="E07")require(a.rows().map{it.getInt("truth")}.toSet()==setOf(0,1,2)){"Include all three entailment labels"}
                if(profile=="E06")require(a.rows().map{it.getJSONArray("notes").length()>0}.toSet().size==2){"Include speech and singing"}
                if(profile=="E09")require(a.rows().any{it.getJSONArray("truth").rows().any{f->f.has("related")}}){"Include a relational assertion"}
            }
            if(NexusPairedDecision.structural(profile))spec.put("observationPolicy",NexusPairedDecision.structure)
            spec.put("policy",NexusPairedDecision.policy).put("activate",activate)
        }
        spec.put("automatic",freeze)
    }
    private fun focus(profile:String,field:String):String=when(profile){
        "E03"->"geometry"
        "E04"->if(field=="motionResidual")"temporal-codec" else "temporal-flow"
        "E05"->if(field=="scaleBands"||field=="dcOffset")"audio-codec" else "audio-flow"
        "E06"->when(field){"durationSamples","relativeTimingDrift"->"performance";"scaleBands","dcOffset","vocalBandPath"->"waveform-codec";else->"waveform-flow"}
        "E07"->"semantic-entailment"
        "E08"->"perception"
        "E09"->"native-construction"
        else->error("Unsupported comparison")
    }
    private fun probe(c:Context,revision:NexusPrivateReviewSource.Binding,native:org.asterion.runtime.NativePackage,
                      case:JSONObject,seed:String,signal:CancellationSignal,spec:JSONObject,knowledge:JSONArray,refresh:Boolean=false):JSONObject{
        val request=JSONObject().put("method","nativeProductionProbe").put("expected",revision.revision)
            .put("seed",JSONArray(seed.chunked(2).map{it.toInt(16)}))
            .put("case",p.copy(case).apply{remove("truth");remove("source");remove("purpose");remove("caseId");remove(NexusDevelopmentAudio.FIELD)}).put("target",case.opt("truth"))
        if(refresh)request.put("voiceControllerRefresh",NexusVoiceControllerRefresh.POLICY)
        if(knowledge.length()>0)request.put("visualKnowledge",knowledge)
            .put("producerNamespace",revision.namespace).put("producerSha256",revision.sha)
        if(spec.has("observationPolicy"))request.put("observationPolicy",spec.getString("observationPolicy"))
        if(case.has(NexusDevelopmentAudio.FIELD)){
            NexusPhoneBudget.ready(c,signal)
            NexusDevelopmentAudio.validate(revision.profile,case)
            request.remove("target")
            request.put("developmentWave",case.getString("caseId"))
        }else if(case.has("source")){
            val f=NexusRasterSurvey.original(c,case.getString("source"),signal)
            if(revision.profile=="E08")request.put("image",image(c,f,signal))
            else request.put("target",wave(f,if(revision.profile=="E05")16000 else 8000,signal))
        }
        val output=JSONObject(native.request(request.toString()))
        if(knowledge.length()>0)require(output.getString("jointProducerSha256")==revision.sha)
        if(case.has(NexusDevelopmentAudio.FIELD))NexusDevelopmentAudio.verify(revision.profile,case,output)
        require(output.getString("revision")==revision.revision&&!output.getBoolean("canonicalWrite")&&!output.getBoolean("qualityAccepted"))
        return output
    }
    fun monitor(c:Context,pin:NexusPrivateReviewSource.Binding,suite:JSONObject,report:JSONObject,signal:CancellationSignal,
                progress:NexusCampaignMeasures?=null):JSONObject{
        val cases=suite.getJSONArray("cases").rows().associateBy{it.getString("caseId")}
        val replay=NexusComparisonRecord.measurements(report)
        progress?.start(suite,replay.getJSONArray("measurements").length())
        var changed=0
        val selected=NexusJointActivation.development(c,pin.profile,suite,"after")
        val knowledge=NexusVisualKnowledge.production(c,pin.profile,selected,signal)
        NexusVisualKnowledge.comparison(c,pin,signal,suite){native->
            for(row in replay.getJSONArray("measurements").rows()){
                signal.throwIfCanceled()
                val case=cases.getValue(row.getString("case"))
                val seed=row.getString("seed")
                val observed=progress?.observe("after","probe",pin,case,seed){
                    probe(c,pin,native,case,seed,signal,suite,knowledge,report.has(NexusVoiceControllerRefresh.FIELD))
                }?:probe(c,pin,native,case,seed,signal,suite,knowledge,report.has(NexusVoiceControllerRefresh.FIELD))
                val expected=row.getJSONObject("after")
                if(observed.getString("outputDigest")!=expected.getString("outputDigest"))changed++
                row.put("before",expected).put("after",observed)
            }
        }
        progress?.complete()
        replay.put("beforeRevision",pin.revision)
        val result=NexusPairedDecision.adjudicate(pin.profile,suite,replay)
        val losses=result.getJSONArray("regressions")
        val limit=when(pin.profile){
            "E07"->"Development suite: entailment only. "
            "E08"->"Development suite: foreground localization only. "
            "E09"->"Development suite: proposal assertions only. "
            else->""
        }
        return JSONObject().put("revision",pin.revision).put("time",System.currentTimeMillis())
            .put("regressions",losses).put("changed",changed).put("summary",limit+
                if(losses.length()==0)"No measured regression on replay. $changed output digests changed."
                else "Replay found ${losses.length()} regressions. Review retained revision "+report.getString("baseline").take(12)+" for restoration.")
    }
    fun evaluate(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                 expectedCertificate:String?=null,progress:NexusCampaignMeasures?=null):JSONObject{
        val candidate=store.evidence(c,pin)
        val baseline=candidate.getString("baselineSha256")
        val report=JSONObject().put("schema","nexus.production-comparison/2").put("baseline",baseline)
            .put("candidate",pin.sha).put("qualityAccepted",false)
        val measured=JSONArray();report.put("measurements",measured)
        fun verdict(state:String,why:String):JSONObject{
            signal.throwIfCanceled()
            report.put("state",state).put("reason",why)
            if(state=="beneficial")NexusPairedDecision.seal(report)
            store.decide(c,pin,report,signal)
            return report
        }
        val spec=store.probeReview(c,pin.profile)
        val journal=candidate.getJSONObject("journal")
        if(spec==null||!spec.optBoolean("automatic")||spec.getString("baseline")!=baseline||
            NexusControllerRefresh.comparison(journal)!=p.digest(spec))return verdict("incomplete","No matching prospective comparison was frozen before learning.")
        val current=checkNotNull(store.current(c,pin.profile,signal)).binding
        if(current.sha!=baseline||current.namespace!=pin.namespace)
            return verdict("incomplete","The active revision or signing namespace differs from the trial baseline.")
        NexusCompetenceQualification.attach(c,pin,report,signal)
        if(expectedCertificate!=null)require(report.getJSONObject("qualification").getJSONObject("verification")
            .getString("certificateDigest")==expectedCertificate){"The campaign qualification changed before measurement"}
        val prior=store.learningEvidence(store.evidence(c,current))
        val transition=NexusVoiceTopologyTransition.matchesJournal(journal,current,prior)
        val refreshField=NexusControllerRefresh.marker(journal)
        val refresh=prior!=null&&NexusControllerRefresh.matches(journal,current.sha,current.revision,prior,spec)
        if(refreshField!=null&&!refresh)return verdict("incomplete","The exact controller refresh source changed.")
        if(prior==null||!transition&&!refresh&&prior.getString("checkpointSha256")!=journal.optString("parentCheckpoint"))
            return verdict("incomplete","The exact learning parent or authorized Voice topology comparison baseline could not be established.")
        report.put("specification",p.digest(spec)).put("parentCheckpoint",prior.getString("checkpointSha256"))
        if(transition)report.put("voiceTopologyTransition",journal.getJSONObject("voiceTopologyTransition"))
        if(refresh)report.put(checkNotNull(refreshField),journal.getJSONObject(checkNotNull(refreshField)))
        if(!refresh)report.put("capacityMigration",journal.optJSONObject("capacityMigration"))
        if(spec.optString("policy")!=NexusPairedDecision.policy)
            return verdict("incomplete","Reserve a fresh suite with the current measurement policy.")
        val cases=spec.getJSONArray("cases").rows()
        if(!journal.optBoolean("lineageComplete")||!prior.has("acquiredRoots")||
            prior.optString("resolverCheckpoint")!=journal.optString("resolverCheckpoint")&&!NexusCompetenceQualification.covers(report))
            return verdict("incomplete","Incomplete cumulative lineage or a changed request interpreter.")
        report.put("beforeRevision",current.revision).put("afterRevision",pin.revision)
            .put("checkpoint",journal.getString("checkpointSha256")).put("profile",pin.profile)
            .put("policy",NexusPairedDecision.policy)
        val acquired=journal.getJSONArray("acquiredRoots").strings().toSet()
        val excluded=if(transition)acquired+prior.getJSONArray("acquiredRoots").strings() else acquired
        if(acquired.isEmpty()||!excluded.containsAll(prior.getJSONArray("acquiredRoots").strings())||
            cases.map{normalized(it.getString("brief"))}.distinct().size!=cases.size)
            return verdict("incomplete","Missing learning roots or duplicate instructions.")
        if(cases.any{row->row.optString("source") in excluded||listOf("brief","argument","statement").any{key->
                val text=row.opt(key) as? String
                text!=null&&(key!="argument"||pin.profile !in setOf("E09","E04"))&&
                    listOf(text,normalized(text)).any{p.digest(it) in excluded}
            }})
            return verdict("incomplete","A comparison source overlaps a known learning root.")
        report.put("frozenCases",p.copy(spec)).put("independence","Frozen inputs and known source digests checked. Related works, paraphrases and historical overlap are unverified.")
        try{
            if(refresh){
                val terminal=checkNotNull(NexusCreatorTraining.fullTerminal(c,journal.getString("job"),pin.profile,signal))
                require(terminal.requestSha==journal.getString("requestSha256")&&terminal.checkpointSha==journal.getString("checkpointSha256")&&
                    terminal.approval==journal.getString("approvalBinding"))
                if(pin.profile=="E07")require(NexusWriterControllerRefresh.controller(c,pin,signal)==NexusWriterControllerRefresh.CONTROLLER&&
                    NexusWriterControllerRefresh.controller(c,current,signal)!=NexusWriterControllerRefresh.CONTROLLER)
            }else if(journal.has("voiceAcousticSuccessor"))NexusCreatorTraining.verifyVoiceSuccessorTrial(c,pin,journal,spec,signal)
            else NexusCreatorTraining.verifyTrial(c,journal,pin.profile,signal)
            if(pin.profile=="E06"&&!refresh)journal.optJSONObject(NexusVoiceSupervisedCorrection.FIELD)?.let{marker->
                report.put(NexusVoiceSupervisedCorrection.FIELD,p.copy(marker))
                NexusVoiceCorrectiveComparison.admit(pin.profile,report)
            }
            for(case in cases)for(stream in 0 until NexusPairedDecision.streams(pin.profile)){
                val id=case.getString("caseId")
                measured.put(JSONObject().put("case",id).put("purpose",case.getString("purpose"))
                    .put("seed",NexusPairedDecision.seed(id,stream)))
            }
            progress?.start(spec,Math.multiplyExact(2,measured.length()))
            val indexed=cases.associateBy{it.getString("caseId")}
            require(indexed.size==cases.size)
            for((name,revision) in listOf("before" to current,"after" to pin)){
                val selected=NexusJointActivation.development(c,pin.profile,spec,name)
                val knowledge=NexusVisualKnowledge.production(c,pin.profile,selected,signal)
                NexusVisualKnowledge.comparison(c,revision,signal,spec){native->
                    for(m in measured.rows()){
                        signal.throwIfCanceled()
                        val seed=m.getString("seed")
                        val case=indexed.getValue(m.getString("case"))
                        val output=progress?.observe(name,"probe",revision,case,seed){
                            probe(c,revision,native,case,seed,signal,spec,knowledge,refresh&&pin.profile=="E06")
                        }?:probe(c,revision,native,case,seed,signal,spec,knowledge,refresh&&pin.profile=="E06")
                        m.put(name,output)
                    }
                }
            }
            progress?.complete()
            val assessment=NexusPairedDecision.adjudicate(pin.profile,spec,report)
            report.put("assessment",assessment)
        }catch(e:OperationCanceledException){throw e}
        catch(e:NexusPhoneBudget.NotReady){throw e}
        catch(e:Exception){return verdict("failed",e.message?.take(320)?:"Paired execution failed")}
        val result=report.getJSONObject("assessment")
        val adverse=result.getJSONArray("regressions").rows()
        if(adverse.isNotEmpty()){
            val groups=adverse.groupBy{focus(pin.profile,it.getString("field"))}
            val ranked=groups.mapValues{(_,rows)->rows.map{it.getString("case")}.distinct().size}
            val role=ranked.maxByOrNull{it.value}!!
            report.put("suggestedFocus",role.key).put("affectedCases",JSONObject(ranked))
                .put("strategyEvidence","local-metric-association").put("causalClaim",false)
            val repeatable=role.value>=2&&ranked.size==1&&journal.optString("refinementFocus")!=role.key
            report.put("strategy",when{
                journal.optString("refinementFocus")==role.key->"Inspect representation and obtain independent correction evidence before repeating this intervention."
                ranked.size>1->"Multiple plausible components. Isolate their effects before selecting a refinement."
                repeatable->"Controlled single-component retry from the unchanged parent. Attribution remains a hypothesis."
                else->"Inspect observation and local construction before changing learned parameters."
            })
            if(repeatable)report.put("retryComponent",role.key)
            return verdict("regression","Measured regression on ${adverse.size} paired dimensions. "+report.getString("strategy"))
        }
        if(result.getString("decision")=="beneficial"&&journal.has("voiceAcousticSuccessor")){
            report.put("dualParentComparisonBeneficial",true)
            val recovery=try{NexusPortableLearning.qualifyVoiceCandidate(c,pin,journal,spec,signal)}
            catch(e:OperationCanceledException){throw e}
            catch(e:NexusPhoneBudget.NotReady){throw e}
            catch(e:Exception){return verdict("inconclusive","Independent full Voice gains measured; portable recovery is not qualified: "+(e.message?:"unavailable").take(260))}
            report.put("voicePortableRecovery",recovery)
            if(store.compositeVoiceDecisionReady(c,pin,journal,spec))
                return verdict("beneficial","Independent full Voice gains and exact portable optimizer recovery; ordinary activation requirements remain mandatory.")
            return verdict("inconclusive","Independent full Voice gains and an exact candidate-scoped portable optimizer restore were measured. The incumbent remains selected pending ordinary activation eligibility.")
        }
        if(result.getString("decision")=="beneficial")
            return verdict("beneficial",if(report.has(NexusWriterControllerRefresh.FIELD))
                "Entailment preserved; independently sealed complete-document comparison established a gain on the refreshed controller. Literary quality remains unverified."
            else "Repeated gains on ${result.getInt("novelWins")} unfamiliar cases under the approved workload. Overall quality remains unverified.")
        return verdict("inconclusive",when{
            result.getJSONArray("critical").length()>0->"Critical defects remain."
            !result.getBoolean("coverage")->"Need two cases of each kind and modality coverage."
            !NexusCompetenceQualification.covers(report)->"Workload comparison recorded. Independent qualification of the affected capabilities, resources and dependencies is still required for activation."
            !spec.optBoolean("activate")->"Comparison only. Activation was not authorized in this frozen suite."
            else->"Insufficient repeatable improvement beyond the uncertainty bands."
        })
    }
}
