package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Public controls for the same tempo grid and form choices used by Arrange.
 * They are not inferred from the reference WAV. No producer sees this roster. */
internal object NexusSoundReview {
    val conditions = setOf("window","development","reprise")
    const val CHECK="protect-reviewed-form-search-and-bar-memory"
    const val SEARCH="asterion.sound-matched-frontier/1"
    private val controls=listOf("search","bars","search-bars")
    val additional=controls.flatMap{listOf("$it-development","$it-reprise")}.toSet()
    val extended=conditions+additional
    val variants=extended.map{mode->mode.replace('-',' ').replaceFirstChar{it.uppercaseChar()}}
    /** A UI choice only. An earlier priority contract never grants a second
     * arrangement policy, even when a caller supplies the new switch. */
    fun fullArrangement(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E05"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject("produce/sound")?:return false
        fun same(key:String,set:Set<String>):Boolean{
            val rows=cap.optJSONArray(key)?:return false
            return rows.length()==set.size&&List(rows.length()){rows.getString(it)}.toSet()==set
        }
        return same("conditions",extended)&&same("metrics",setOf("delivered-arrangement-path"))&&
            same("exactChecks",setOf("protect-stereo-window-continuation-and-return",CHECK,NexusProductionMatrix.CHECK))
    }
    fun clock(mode:String,raw:String):String{
        val value=mode.lowercase().replace(' ','-')
        require(value in extended)
        return if(value in conditions)raw else value.substringBeforeLast('-')+":"+raw
    }
    fun clock(search:Boolean,bars:Boolean,raw:String)=when{
        search&&bars->"search-bars:$raw"
        search->"search:$raw"
        bars->"bars:$raw"
        else->raw
    }
    const val guide = "Family ⇥ original request ⇥ expected instruction ⇥ score ⇥ clock ⇥ WAV name. Use stereo PCM16 at 16 kHz. Include direct scores with clock 'window', developments like A / B|C / D, and reprises like A / B|C / A. Replace the letters with distinct phrases. For arrangements give BPM x beats x bars, e.g. 120x4x1. For the expanded comparison, include development and reprise for each additional clock prefix: search:, bars:, search-bars:. Bar memory requires at least two bars per section."
    data class Plan(val condition:String,val frames:Long?,val sections:List<List<String>>,val bars:Int=1){
        val search get()=condition.startsWith("search-")
        val memory get()=condition.contains("bars-")
    }

    fun plan(score:String,clock:String):Plan{
        require(score.isNotBlank())
        if(clock=="window")return Plan("window",null,emptyList())
        val prefix=if(':' in clock)clock.substringBefore(':').also{
            require(it in controls){"Use search:, bars: or search-bars: before the tempo."}
        }else ""
        val timing=clock.substringAfter(':').split('x',limit=4).map{it.toIntOrNull()}
        require(timing.size==3){"Use window or a clock such as 120x4x1"}
        val bpm=requireNotNull(timing[0])
        val beats=requireNotNull(timing[1])
        val bars=requireNotNull(timing[2])
        require(bpm in 30..300&&beats in 1..16&&bars in 1..128){"Unsupported arrangement clock"}
        require(!prefix.endsWith("bars")||bars>=2){"Bar memory needs two or more bars per section."}
        val sections=score.split('/',limit=129).map{line->line.split('|',limit=5).map{it.trim()}}
        require(sections.size in 3..128&&sections.all{it.size in 1..4&&it.none(String::isBlank)}&&
            sections.first().size==1&&sections.last().size==1&&sections.any{it.size>1}){
            "Give fixed opening and closing sections and at least one development with alternatives"
        }
        val reprise=sections.first()==sections.last()
        val distinct=sections.dropLast(if(reprise)1 else 0).flatten()
        require(distinct.distinct().size==distinct.size){"Only the closing phrase may repeat the opening"}
        val frames=(sections.size.toLong()*bars*beats*60*16000+bpm/2)/bpm
        require(frames<=(0xffff_ffffL-36)/6){"The complete arrangement exceeds a stereo WAV"}
        val kind=if(reprise)"reprise" else "development"
        return Plan(if(prefix.isEmpty())kind else "$prefix-$kind",frames,sections,bars)
    }

    /** Count work using each signed layout, not a hardcoded model size.
     * Reserve the same worst-case arm for all crossed combinations. No
     * multiplication of the memory grant, wire size or evidence count. */
    fun allowance(c:Context,pin:NexusPrivateReviewSource.Binding,rows:JSONArray,signal:CancellationSignal):Long{
        require(pin.profile=="E05")
        val layout=NexusVisualKnowledge.read(c,pin,signal){native->
            val request=JSONObject().put("method","nativeSoundSequence").put("mode","inspect").put("expected",pin.revision)
            JSONObject(native.request(request.toString()))
        }
        require(layout.getString("revision")==pin.revision&&layout.getInt("channels")==2&&layout.getInt("sampleRate")==16000)
        val window=layout.getInt("frames")
        val prefix=layout.getInt("prefix")
        val score=layout.getInt("scoreCapacity")
        val form=layout.getInt("formCapacity")
        require(window>=6&&prefix in 2..window/2&&window-prefix>=4&&score>2&&form>1)
        val stride=window-prefix-minOf(48,prefix/4,(window-prefix-2)/2)
        var units=1L
        for(i in 0 until rows.length()){
            signal.throwIfCanceled()
            val row=rows.getJSONObject(i)
            val input=row.getJSONObject("case")
            val plan=plan(input.getString("argument"),row.getString("schedule"))
            require(plan.condition==row.getString("target"))
            val frames=plan.frames
            if(frames==null){
                require(row.getLong("pcmBytes")==4L*window){"Direct reference WAV must contain exactly $window stereo frames for both signed editions"}
                continue
            }
            require(frames>window&&4L*frames==row.getLong("pcmBytes")){"Reference WAV must match the complete arrangement clock"}
            require(plan.sections.flatten().all{NexusCorpusProtocol.utf8(it).size<=score-2&&NexusCorpusProtocol.utf8(it).size<form}){
                "A phrase exceeds one of the signed production contexts"
            }
            val comparisons=if(plan.search)plan.sections.sumOf{4L*it.size}
                else plan.sections.filter{it.size>1}.sumOf{it.size.toLong()}
            val step=if(plan.memory)window-prefix-minOf(prefix/4,(window-prefix-2)/2) else stride
            require(!plan.memory||step>=640){"Bar memory needs 40 ms of new audio per continuation on both editions."}
            val intervals=if(plan.memory)plan.sections.size*plan.bars else plan.sections.size
            val passes=if(plan.memory)2L else 1L
            units=maxOf(units,1L+comparisons+passes*(intervals+(frames+step-1)/step))
        }
        return units
    }
}
