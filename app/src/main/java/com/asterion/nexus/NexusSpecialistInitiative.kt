package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/**
 * Specialist-led exploratory production. A direction is a task for an acquired
 * domain generator, not invented prose asserted to be a completed concept.
 * The actual reusable Knowledge conditions are passed to that generator.
 * Neither a selected source nor a generated result is preference evidence.
 */
internal object NexusSpecialistInitiative {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.specialist-initiative/1"
    private val supported=setOf("E01","E02","E03","E04","E05")
    fun supports(profile:String)=profile in supported

    internal fun compatible(row:JSONObject,profile:String,project:String?):Boolean{
        if(!supports(profile)||profile=="E05"||(row.optString("profile")!="K01"&&row.optBoolean("incomplete"))||
            row.optBoolean("workingK07")||row.optBoolean("subordinateStyleStudy"))return false
        // Never import a second project's fictional continuity just because
        // one of its acquired representations happens to be available.
        if(row.optString("project").let{it.isNotBlank()&&it!=project})return false
        val kind=row.optString("profile")
        return when(kind){
            "K01"->profile in setOf("E01","E02")&&project!=null&&row.optString("project")==project&&
                row.optBoolean("authoredOriginalDesign")&&row.optJSONObject("originalProjectIdentity")?.let{proof->
                    proof.optString("project")==project&&!proof.optBoolean("ownerAccepted",true)&&
                        !proof.optBoolean("independentIdentityAccepted",true)&&p.sha.matches(proof.optString("identityKey"))
                }==true&&NexusVisualKnowledge.accepts(row,profile)
            "K03","K04"->NexusVisualKnowledge.accepts(row,profile)||NexusArtworkKnowledge.typedConstruction(row)
            "K06"->profile=="E04"&&row.optBoolean("visual")&&NexusMotionPhaseCooperation.hasTrajectory(row)&&
                !NexusResponsiveMotion.accepts(row)&&!NexusSignedRigMotion.accepts(row)
            else->false
        }
    }

    private fun source(row:JSONObject)=JSONObject().also { r->
        for(k in listOf("profile","namespace","revision","sha256","manifestChunk"))r.put(k,row.get(k))
    }

    internal fun historyKey(profile:String,producer:String,rows:List<JSONObject>,direction:String?):String=
        p.digest(JSONObject().put("profile",profile).put("producer",producer)
            .put("sources",JSONArray(rows.map(::source).sortedBy{it.getString("namespace")}))
            .put("inferredDirection",direction?:JSONObject.NULL))

    internal data class Previous(val key:String,val failed:Boolean,val sourceNamespaces:Set<String>,val controls:Set<String> = emptySet())

    // An indexed history can be queried for each actual candidate without
    // materializing the owner's cumulative original projects in memory.
    internal interface HistoryLookup{
        fun direction(key:String):Pair<Long,Long> // exact uses and unfinished uses
        fun source(namespace:String):Long
        fun control(term:String):Long
    }
    private fun listHistory(history:List<Previous>):HistoryLookup{
        val use=history.flatMap{it.sourceNamespaces}.groupingBy{it}.eachCount()
        val controls=history.flatMap{it.controls}.groupingBy{it}.eachCount()
        val repeated=history.groupingBy{it.key}.eachCount()
        val failed=history.filter{it.failed}.groupingBy{it.key}.eachCount()
        return object:HistoryLookup{
            override fun direction(key:String)=(repeated[key]?:0).toLong() to (failed[key]?:0).toLong()
            override fun source(namespace:String)=(use[namespace]?:0).toLong()
            override fun control(term:String)=(controls[term]?:0).toLong()
        }
    }
    private data class Rank(val repeated:Long,val failed:Long,val use:Long,val size:Int,val tie:String)
    private val rankOrder=compareBy<Rank>{it.repeated}.thenBy{it.failed}.thenBy{it.use}.thenByDescending{it.size}.thenBy{it.tie}
    private fun selectStreaming(profile:String,producer:String,visit:((JSONObject)->Unit)->Unit,history:HistoryLookup,
                                direction:String?,seed:String):List<JSONObject>{
        var winner=emptyList<JSONObject>();var best:Rank?=null
        fun offer(rows:List<JSONObject>){
            val key=historyKey(profile,producer,rows,direction);val counts=history.direction(key)
            val usage=rows.fold(0L){n,row->Math.addExact(n,history.source(row.getString("namespace")))}
            val rank=Rank(counts.first,counts.second,usage,rows.size,p.digest(seed+"/"+key))
            if(best==null||rankOrder.compare(rank,checkNotNull(best))<0){best=rank;winner=rows}
        }
        offer(emptyList());var style:JSONObject?=null;var styleUse=Long.MAX_VALUE;var styleTie=""
        visit{row->
            offer(listOf(row))
            if(row.getString("profile")=="K04"){
                val ns=row.getString("namespace");val count=history.source(ns);val tie=p.digest(seed+"/"+ns)
                if(style==null||count<styleUse||count==styleUse&&tie<styleTie){style=row;styleUse=count;styleTie=tie}
            }
        }
        // Retain the independent least-observed Style and visit Themes a
        // second time. This is not a permanently capped or Cartesian list;
        // every current eligible standalone or Theme+selectedStyle competes.
        if(profile in setOf("E01","E02"))style?.let{treatment->visit{row->
            if(row.getString("profile")=="K03")offer(listOf(row,treatment))
        }}
        return winner
    }
    internal fun select(profile:String,producer:String,rows:List<JSONObject>,history:List<Previous>,
                        direction:String?,seed:String):List<JSONObject> =
        selectStreaming(profile,producer,{visit->rows.forEach(visit)},listHistory(history),direction,seed)

    /** Consume the existing conclusion authority without independently
     * rating anything or requiring another specialist to explain it. */
    internal fun preferenceDirection(profile:String,snapshot:JSONObject):String?{
        val safe=when(profile){
            "E01","E02"->setOf("composition","material","theme","setting","mood","tone")
            "E03"->setOf("material","theme","setting")
            "E04"->setOf("composition","material","theme","setting","mood","tone","pacing")
            "E05"->setOf("genre","tone","mood","arrangement","instrument","pacing")
            else->emptySet()
        }
        val rows=snapshot.optJSONArray("features")?:return null
        return (0 until rows.length()).map(rows::getJSONObject).filter{row->
            row.optString("key").lowercase(java.util.Locale.ROOT) in safe&&row.optString("role").lowercase(java.util.Locale.ROOT)!="subject"&&
                row.optString("kind")!="matched-context-contrast"&&(row.optJSONArray("relationships")?.length()?:0)==0&&
                row.optInt("support")>row.optInt("contradiction")&&row.optDouble("strength",0.0)>0&&row.optDouble("confidence",0.0)>0&&
                row.optString("value").isNotBlank()
        }.maxWithOrNull(compareBy<JSONObject>{it.optDouble("confidence",0.0)}.thenBy{it.optInt("support")-it.optInt("contradiction")})
            ?.let{it.getString("key")+": "+it.getString("value")}
    }

    private const val COMPOSITION="ordinary-whole-composition-controls/1"
    private val axes=setOf("composition exposure","composition contrast","composition color","composition palette",
        "composition contrast focus","composition vertical focus","composition edge direction")

    /** Use only actually exposed, consumed learned vocabulary from the
     * exact signed producer. An unseen combination is a creative hypothesis,
     * not demonstrated control accuracy. No content or semantic tags guessed. */
    private fun composition(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,head:String?=null):JSONObject?=
        NexusVisualKnowledge.readArtwork(c,pin,signal,null){native->
            val q=JSONObject().put("method","nativeCanvas").put("mode","inspect").put("expected",pin.revision)
                .put("artworkStudio",true).put("maximumWireBytes",4L*1024*1024).put("artworkTarget",JSONArray(listOf(1536,2048)))
            head?.let{q.put("artworkHead",it)}
            val result=JSONObject(native.request(q.toString()))
            require(result.getString("revision")==pin.revision&&(!q.has("artworkHead")||result.getString("artworkHead")==head))
            val observed=result.optJSONObject("artworkCompositionControls")?:return@readArtwork null
            require(observed.getString("schema")==COMPOSITION&&observed.getInt("independentConsumedSourcesPerControl")>=2&&
                !observed.getBoolean("actualControlAccuracyVerified")&&!observed.getBoolean("qualityAccepted"))
            JSONObject().put("head",result.getString("artworkHead")).put("observation",observed)
        }
    fun supportedComposition(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Set<String>{
        if(pin.profile !in setOf("E01","E02"))return emptySet()
        val a=composition(c,pin,signal)?.getJSONObject("observation")?.getJSONArray("trainedVocabulary")?:return emptySet()
        return (0 until a.length()).map(a::getString).toSet()
    }
    internal fun chooseControls(vocabulary:List<String>,history:List<Previous>,seed:String):List<String> =
        chooseControls(vocabulary,listHistory(history),seed)
    private fun chooseControls(vocabulary:List<String>,history:HistoryLookup,seed:String):List<String>{
        return vocabulary.distinct().filter{it.substringBeforeLast(' ') in axes}
            .groupBy{it.substringBeforeLast(' ')}.toSortedMap().values.map{values->
                values.minWithOrNull(compareBy<String>{history.control(it)}.thenBy{p.digest(seed+"/"+it)})!!
            }
    }

    /** Whole-work, noninvertible observations from an actual completed
     * independent native work. No melody, recording, ordered section
     * sequence, literal goals, phonemes or sound samples are reused. */
    internal fun acousticCharacter(native:JSONObject,sha:String):JSONObject?{
        val value=native.optJSONObject("actualAcousticSectionOutcomes")?:return null
        require(value.getString("policy")==NexusSoundSectionFeedback.POLICY&&!value.getBoolean("claimsMusicalQuality")&&
            !value.getBoolean("rawAudioReused")&&native.getString("waveSha256")==sha)
        val frames=native.getLong("frames");val rate=native.getLong("sampleRate")
        require(frames>0&&rate>0&&value.getLong("actualSampleFrames")==frames)
        val sections=value.getJSONArray("sections")
        require(sections.length()>0)
        var at=0L;var energy=0.0;var low=Double.POSITIVE_INFINITY;var high=0.0;var motion=0.0
        val bands=LongArray(4)
        for(i in 0 until sections.length()){
            val row=sections.getJSONObject(i);val start=row.getLong("start");val end=row.getLong("end")
            require(row.getInt("section")==i&&start==at&&end>start&&end<=frames&&p.sha.matches(row.getString("pcmSha256")))
            val rms=row.getDouble("rms");val dynamics=row.getDouble("relativeDynamics")
            require(rms.isFinite()&&rms in 0.0..1.0&&dynamics.isFinite()&&dynamics in -1.0..1.0)
            energy+=(end-start)*rms*rms;motion+=(end-start)*kotlin.math.abs(dynamics)
            low=minOf(low,rms);high=maxOf(high,rms)
            row.optJSONArray("observedTimbreBandFrames")?.let{a->
                require(a.length()==4);val counts=LongArray(4){j->a.getLong(j).also{require(it>=0)}}
                require(counts.fold(0L){total,x->Math.addExact(total,x)}<=end-start)
                for(j in bands.indices)bands[j]=Math.addExact(bands[j],counts[j])
            }
            at=end
        }
        require(at==frames)
        return JSONObject().put("schema","nexus.original-acoustic-character/1").put("source",sha)
            .put("durationUs",Math.multiplyExact(frames,1_000_000L)/rate)
            .put("meanRms",kotlin.math.sqrt(energy/frames)).put("relativeContrast",if(high>0.0)(high-low)/high else 0.0)
            .put("meanDynamicChange",motion/frames).put("bandCoverage",JSONArray(bands.map{it.toDouble()/frames}))
            .put("independentlyRecognizedArtist",false).put("orderedAudioRetained",false)
    }
    private fun guidanceFromOriginal(source:JSONObject):String{
        require(source.getString("schema")=="nexus.original-acoustic-character/1"&&p.sha.matches(source.getString("source"))&&
            !source.getBoolean("independentlyRecognizedArtist")&&!source.getBoolean("orderedAudioRetained"))
        val rms=source.getDouble("meanRms");val contrast=source.getDouble("relativeContrast");val dynamics=source.getDouble("meanDynamicChange")
        require(listOf(rms,contrast,dynamics).all{it.isFinite()&&it in 0.0..1.0})
        val band=source.getJSONArray("bandCoverage")
        require(band.length()==4&&(0 until 4).all{band.getDouble(it).let{v->v.isFinite()&&v in 0.0..1.0}})
        return "Develop the existing private original acoustic project in a genuinely different composition. Earlier whole-work relative level, contrast and dynamic movement: %.2f / %.2f / %.2f; observed broad band distribution %.2f / %.2f / %.2f / %.2f. Preserve compatible expressive character but invent new development; no earlier score or recording is a source.".format(
            java.util.Locale.ROOT,rms,contrast,dynamics,band.getDouble(0),band.getDouble(1),band.getDouble(2),band.getDouble(3))
    }

    private fun goal(profile:String,direction:String?,hasSources:Boolean,controls:List<String> = emptyList(),continuity:JSONObject?=null,
                     character:Boolean=false):String=buildString{
        // A goal requests a new domain output, and is never substituted for
        // that output or counted as a native-authored premise.
        append(when(profile){
            "E01"->if(character)"Compose a new original illustration of the exact retained fictional Character in a different setting, composition and action." else
                "Compose a new original illustration with an independently invented subject and coherent visual relations."
            "E02"->if(character)"Compose a new original realistic interpretation of the exact retained fictional Character with new composition and physically coherent appearance." else
                "Compose a new original realistic scene with physically coherent appearance and composition."
            "E03"->"Construct a new original editable three-dimensional design with coherent geometry, materials and functions."
            "E04"->"Develop a new original animated scene with coherent motion, progression and spatial continuity."
            "E05"->"Develop a new original acoustic work with evolving form and expressive contrast."
            else->error("Unsupported specialist-led initiative")
        })
        if(hasSources)append(if(character)" Preserve the selected Character's actual acquired appearance while inventing new content; do not reconstruct the source illustration." else
            " Use only the selected reusable construction, treatment or motion knowledge as applicable; invent new content rather than reconstruct a source work.")
        if(!direction.isNullOrBlank())append("\nPossible evidence-supported direction, not an owner command: ").append(direction)
        continuity?.let{source->
            when(profile){
                "E05"->append("\n").append(guidanceFromOriginal(source.getJSONObject("character")))
                "E01","E02"->append("\nDevelop a distinct new visual work in this existing project. Retain the actually observed reusable composition treatment below, with fresh subjects and arrangement. Do not copy the earlier picture or infer a shared Character identity.")
                else->error("Unsupported original specialist continuity")
            }
        }
        // Each exact term was consumed in actual source learning. Choosing
        // new combinations varies the native composition without specifying
        // a known subject, source image or artist.
        for(control in controls)append("; ").append(control)
    }

    fun plan(c:Context,profile:String,producer:NexusPrivateReviewSource.Binding,project:String?,seed:String,
             direction:String?,history:HistoryLookup,signal:CancellationSignal,continuity:JSONObject?=null,character:JSONObject?=null):JSONObject?{
        if(!supports(profile)||producer.profile!=profile)return null
        signal.throwIfCanceled()
        // The metadata frontier does not open all K01/K05/native packages.
        // Selected exact closures are opened by the existing production entry.
        val visualContinuity=continuity!=null&&profile in setOf("E01","E02")
        if(character!=null)require(continuity==null&&compatible(character,profile,project)&&character.getString("profile")=="K01")
        // A visual continuity direction is independently observed in the
        // earlier exact result, not a simultaneous guessed Theme or Style.
        val selected=if(character!=null)listOf(character)else if(visualContinuity||profile=="E05")emptyList()else
            selectStreaming(profile,producer.sha,{visit->NexusKnowledgeFiles.visitReusableInitiativeHeads(c,signal){row->
                if(compatible(row,profile,project))visit(row)
            }},history,direction,seed)
        val measured=if(profile in setOf("E01","E02")&&selected.isEmpty()&&(direction.isNullOrBlank()||visualContinuity))composition(c,producer,signal)else null
        val vocabulary=measured?.getJSONObject("observation")?.getJSONArray("trainedVocabulary")
        val exposed=vocabulary?.let{a->List(a.length(),a::getString)}.orEmpty()
        val controls=if(visualContinuity){
            val source=checkNotNull(continuity)
            require(source.getString("schema")=="nexus.original-visual-continuity/1")
            val prior=source.getJSONArray("matchedControls").let{a->List(a.length(),a::getString).toSet()}
            chooseControls(exposed.filter{it in prior},history,seed).takeIf{it.isNotEmpty()}?:return null
        }else chooseControls(exposed,history,seed)
        if(continuity!=null)require((profile=="E05"||visualContinuity)&&continuity.getString("project")==project)
        val text=goal(profile,direction,selected.isNotEmpty(),controls,continuity,character!=null)
        val wire=JSONObject().put("schema",SCHEMA).put("profile",profile).put("producer",producer.sha)
            .put("producerRevision",producer.revision).put("seed",seed).put("goal",text)
            .put("inferredDirection",direction?:JSONObject.NULL).put("requestedProject",project.orEmpty())
            .put("directionKey",historyKey(profile,producer.sha,selected,direction))
            .put("sources",JSONArray(selected.map{row->
                val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
                source(row).put("uri",NexusPrivateReviewSource.uri(c,pin).toString())
            })).put("ownerAuthored",false).put("nativeConceptAuthored",false)
        continuity?.let{wire.put("continuity",p.copy(it))}
        if(controls.isNotEmpty())wire.put("composition",JSONObject().put("schema",COMPOSITION).put("head",checkNotNull(measured).getString("head"))
            .put("observationDigest",p.digest(measured.getJSONObject("observation"))).put("terms",JSONArray(controls))
            .put("jointControlProven",false))
        if(profile=="E05"){
            val info=NexusSoundEstimate.inspect(c,producer,null,signal);val layout=info.layout
            if(!layout.acousticGoal)return null
            // An elapsed work has no fabricated tempo, lyrics, instrument
            // identity, or copied score. Its actual content comes from E05's
            // acquired native acoustic goal and continuation.
            val duration=continuity?.getJSONObject("character")?.getLong("durationUs")?:32_000_000L
            require(duration>0)
            val section="Original acoustic development"
            layout.checkText(text,listOf(listOf(section)))
            val space=NexusSoundEstimate.durationSpace(layout,1,duration,info.oneCopy)
            if(space.peak>info.spendable)return null
            wire.put("sound",JSONObject().put("durationUs",duration).put("section",section)
                .put("harmonicGoal",layout.harmonicGoal).put("wholeForm",layout.harmonicGoal&&layout.wholeForm)
                .put("timbreGoal",layout.harmonicGoal&&layout.wholeForm&&layout.timbreGoal))
        }
        return wire
    }

    /** Reopen exact selected conditions before an ordinary job is admitted.
     * A source update never silently redirects an in-progress project. */
    fun selected(c:Context,proposal:JSONObject,producer:NexusPrivateReviewSource.Binding,signal:CancellationSignal):List<JSONObject>{
        require(proposal.getString("schema")==SCHEMA&&proposal.getString("profile")==producer.profile&&
            proposal.getString("producer")==producer.sha&&proposal.getString("producerRevision")==producer.revision&&
            !proposal.getBoolean("ownerAuthored")&&!proposal.getBoolean("nativeConceptAuthored"))
        val project=proposal.optString("requestedProject").takeIf{it.isNotBlank()}
        val entries=proposal.getJSONArray("sources")
        val rows=List(entries.length()){i->
            signal.throwIfCanceled()
            val entry=entries.getJSONObject(i)
            val pin=NexusPrivateReviewSource.parse(c,Uri.parse(entry.getString("uri")))
            val row=NexusKnowledgeFiles.metadata(c,pin)
            require(NexusKnowledgeFiles.requireStudySelection(c,row)==pin&&compatible(row,producer.profile,project)&&
                p.same(source(row),p.copy(entry).apply{remove("uri")}))
            row
        }
        require(rows.map{it.getString("namespace")}.distinct().size==rows.size)
        val direction=proposal.optString("inferredDirection").takeUnless{proposal.isNull("inferredDirection")}
        val controls=proposal.optJSONObject("composition")?.let{frozen->
            require(producer.profile in setOf("E01","E02")&&rows.isEmpty()&&(direction.isNullOrBlank()||proposal.has("continuity"))&&
                frozen.getString("schema")==COMPOSITION&&!frozen.getBoolean("jointControlProven"))
            val current=checkNotNull(composition(c,producer,signal,frozen.getString("head"))).getJSONObject("observation")
            require(frozen.getString("observationDigest")==p.digest(current))
            val available=current.getJSONArray("trainedVocabulary").let{a->List(a.length(),a::getString).toSet()}
            frozen.getJSONArray("terms").let{a->List(a.length(),a::getString)}.also{chosen->
                require(chosen.isNotEmpty()&&chosen.all{it in available&&it.substringBeforeLast(' ') in axes}&&
                    chosen.map{it.substringBeforeLast(' ')}.distinct().size==chosen.size)
            }
        }.orEmpty()
        val continuity=proposal.optJSONObject("continuity")
        if(continuity!=null){
            require(continuity.getString("project")==project)
            if(producer.profile in setOf("E01","E02")){
                require(continuity.getString("schema")=="nexus.original-visual-continuity/1"&&controls.isNotEmpty())
                val matched=continuity.getJSONArray("matchedControls").let{a->List(a.length(),a::getString).toSet()}
                require(controls.all{it in matched})
            }else require(producer.profile=="E05"&&continuity.getString("schema")=="nexus.original-acoustic-continuity/1")
        }
        val character=rows.any{it.getString("profile")=="K01"}
        if(character)require(rows.size==1&&project!=null&&continuity==null&&controls.isEmpty())
        require(proposal.getString("directionKey")==historyKey(producer.profile,producer.sha,rows,direction)&&
            proposal.getString("goal")==goal(producer.profile,direction,rows.isNotEmpty(),controls,continuity,character))
        return rows
    }
}
