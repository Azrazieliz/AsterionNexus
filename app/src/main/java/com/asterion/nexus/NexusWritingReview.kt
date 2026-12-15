package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** Public directions are separate from independent chronology witnesses and
 * the original three-label control. No target clause enters generation. */
internal object NexusWritingReview {
    const val guide="Family ⇥ request ⇥ expected brief ⇥ continuation directions separated by / ⇥ ordered events separated by / ⇥ keep or section:revision instruction ⇥ inserted event or - ⇥ protected clause or - ⇥ premise ⇥ plan ⇥ statement ⇥ relation label."
    const val report="ordered-report"
    const val revision="selected-revision"
    private fun normalized(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFC)
    private fun key(s:String)=normalized(s).lowercase().replace(Regex("\\s+")," ")
    fun row(fields:List<String>,maximum:Long):JSONObject {
        val f=fields.map(::normalized)
        require((f.size==12||f.size==15)&&f.none(String::isBlank)&&NexusCorpusProtocol.utf8(f[0]).size<=254){guide}
        val directions=f[3].split('/').map(String::trim)
        val events=f[4].split('/').map(String::trim)
        require(directions.size>=2&&directions.none(String::isBlank)&&events.size==directions.size+1&&
            events.none{it.isBlank()||'<' in it||'>' in it}&&events.map(::key).distinct().size==events.size){
            "Use one distinct event per section, including the opening and closing."
        }
        val plan=JSONObject().put("directions",JSONArray(directions))
        val truth=JSONObject().put("events",JSONArray(events))
        if(f[5]==NexusWritingContinuity.ACTION)NexusWritingContinuity.bind(f,plan,truth,directions)
        else if(f[5]=="keep")require(f[6]=="-"&&f[7]=="-"){guide}
        else{
            val number=f[5].substringBefore(':').trim().toIntOrNull()?:error(guide)
            val instruction=f[5].substringAfter(':',"").trim()
            require(number in 1..directions.size&&instruction.isNotEmpty()&&f[6]!="-"&&key(f[6]) !in events.map(::key)&&
                '<' !in f[6]&&'>' !in f[6]&&f[7].codePointCount(0,f[7].length)>=8){
                "Revise a non-closing section with a new event and an exact protected clause of at least eight characters."
            }
            plan.put("edit",JSONObject().put("index",number-1).put("instruction",instruction))
            truth.put("added",f[6]).put("keep",f[7])
        }
        if(f.size==15)NexusWritingConsequences.bind(f,plan,truth,directions)
        val label=listOf("entailed","contradicted","unknown").indexOf(key(f[11]))
        require(label>=0&&maximum>=1024){"Use all three relation labels and a usable text allowance"}
        return JSONObject().put("family",f[0]).put("target",label).put("textBytes",maximum)
            .put("case",JSONObject().put("utterance",f[1]).put("brief",f[2]))
            .put("writing",plan).put("writingTruth",truth)
            .put("relation",JSONObject().put("brief",f[8]).put("argument",f[9]).put("statement",f[10]))
    }
    fun originals(sheet:String,maximum:Long):JSONArray{
        val rows=JSONArray()
        val groups=listOf(report,revision).associateWith{mutableSetOf<String>()}.toMutableMap()
        val labels=mutableSetOf<Int>()
        for(line in sheet.lineSequence().filter(String::isNotBlank)){
            val sample=row(line.split('\t'),maximum)
            val plan=sample.getJSONObject("writing")
            val condition=when{
                plan.has("earlierSection")->NexusWritingContinuity.CONDITION
                plan.has("carryDigests")->NexusWritingConsequences.CONDITION
                plan.has("edit")->revision
                else->report
            }
            groups.getOrPut(condition){mutableSetOf()}.add(key(sample.getString("family")))
            labels.add(sample.getInt("target"))
            rows.put(sample)
        }
        require(NexusWritingContinuity.CONDITION !in groups||NexusWritingConsequences.CONDITION in groups){
            "Review earlier passages alongside carried revisions, selected revisions and ordered reports."
        }
        require(groups.values.all{it.size>=12}&&labels.size==3){"Include 12 families each for reports and selected revisions, another 12 per carried revision or recall condition, and all three relation labels."}
        return rows
    }
    fun passes(rows:JSONArray):Long=(0 until rows.length()).maxOf{
        val plan=rows.getJSONObject(it).getJSONObject("writing")
        plan.getJSONArray("directions").length().toLong()+(plan.optJSONArray("carryDigests")?.length()?:0)+
            if(plan.has("edit")||plan.has("earlierSection"))6L else 5L
    }
}
