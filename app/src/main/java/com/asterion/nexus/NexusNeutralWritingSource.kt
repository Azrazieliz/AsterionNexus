package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Immutable, public-domain source course with independently authored
 * educational labels. The optimizer receives only construction texts.
 * Held originals stay outside the signed acquisition request. */
internal object NexusNeutralWritingSource {
    const val ASSET="asterion/writing-neutral-originals-v1.json"
    const val SHA="cc963bf6ee9749e1b3bb0590f3c90e67055ad2b17c2fb702d7d268eaa985a3a3"
    const val BOUNDARY="Neutral public-domain original-language study. Scope: literal writing, planning, revision and conditional textual entailment. Independent held references are not learning sources. No personal approval, canonical literary judgment or unrestricted competence asserted. Source edition "+SHA+"."
    const val CONTRAST_ASSET="asterion/writing-neutral-contrast-v2.json"
    const val CONTRAST_SHA="911e76467815eb51e165f4fbc2515619078667946ddea85475d5e290e4f04e8c"
    const val CONTRAST_BOUNDARY="Neutral public-domain source-balanced contrast study. Identical premise and role argument carry separately witnessed entailed, contradicted and unknown claims. Independent author/work held references are not learning sources. No personal approval or unrestricted competence asserted. Source edition "+CONTRAST_SHA+"."
    fun asset(digest:String)=when(digest){SHA->ASSET;CONTRAST_SHA->CONTRAST_ASSET;else->error("Unknown neutral Writer source")}
    fun boundary(value:String)=value==BOUNDARY||value==CONTRAST_BOUNDARY
    private val p=NexusCorpusProtocol
    private val labels=setOf("entailed","contradicted","unknown")
    data class Held(val family:String,val literal:String,val argument:String,val statement:String,val label:String){
        fun input()=JSONObject().put("brief",literal).put("argument",argument).put("statement",statement)
    }
    data class Course(val texts:List<String>,val constructionFamilies:List<String>,val held:List<Held>,
                      val digest:String=SHA,val boundaries:String=BOUNDARY,val records:Int=constructionFamilies.size)
    fun read(raw:ByteArray):Course {
        val digest=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw));require(digest==SHA||digest==CONTRAST_SHA)
        val text=String(raw,Charsets.UTF_8);require(p.utf8(text).contentEquals(raw))
        val root=JSONObject(text)
        val contrast=digest==CONTRAST_SHA
        require(root.getString("schema")==if(contrast)"nexus.neutral-writing-contrast-course/2" else "nexus.neutral-writing-original-course/1")
        fun rows(key:String)=root.getJSONArray(key).let{a->List(a.length(),a::getJSONObject)}
        val train=rows("construction");val held=rows("heldOut");require(train.isNotEmpty()&&held.isNotEmpty())
        fun field(row:JSONObject,key:String)=row.getString(key).also{require(it.isNotBlank())}
        val originals=train+held
        val families=originals.map{field(it,"family")}
        require(families.toSet().size==families.size)
        val authors=train.map{field(it,"author")}.toSet()
        require(held.none{field(it,"author") in authors})
        require(originals.map{field(it,"literal")}.distinct().size==originals.size)
        require(originals.all{it.getInt("publicationYear")<1927&&field(it,"work").isNotBlank()&&
            field(it,"sourceReference").startsWith("https://www.gutenberg.org/")})
        fun aligned(row:JSONObject):List<String>{
            val a=row.getJSONArray("aligned");val fields=List(a.length(),a::getString)
            require(fields.size==11&&fields[1]==field(row,"literal")&&fields[5]==row.getString("literal")&&fields[7] in labels)
            return fields
        }
        val fields:List<List<String>>
        val unseen:List<Held>
        if(contrast){
            val order=listOf("entailed","contradicted","unknown")
            fun claims(row:JSONObject):Map<String,String>{
                val a=row.getJSONArray("contrasts");require(a.length()==order.size)
                val entries=List(a.length()){i->a.getJSONObject(i).let{field(it,"label") to field(it,"statement")}}
                require(entries.map{it.first}.toSet()==labels&&entries.map{it.second}.distinct().size==order.size)
                return entries.toMap()
            }
            // Every round includes balanced distinct claims under a retained
            // identical premise and role argument. Rotating class order by
            // original family prevents both source and ordinal becoming a
            // deterministic label shortcut.
            val byFamily=train.map{row->aligned(row) to claims(row)}
            fields=order.indices.flatMap{round->byFamily.mapIndexed{index,pair->
                val label=order[(round+index)%order.size]
                pair.first.toMutableList().apply{this[6]=checkNotNull(pair.second[label]);this[7]=label}
            }}
            require(fields.groupBy{it[5]}.values.all{group->group.size==order.size&&group.map{it[7]}.toSet()==labels&&
                group.map{it[6]}.distinct().size==order.size&&group.map{it[4]}.distinct().size==1})
            unseen=held.flatMap{row->claims(row).map{(label,statement)->Held(field(row,"family")+"/"+label,field(row,"literal"),field(row,"argument"),statement,label)}}
        }else{
            fields=train.map(::aligned)
            unseen=held.map{row->Held(field(row,"family"),field(row,"literal"),field(row,"argument"),field(row,"statement"),field(row,"label").also{require(it in labels)})}
        }
        require(fields.map{it[7]}.toSet()==labels&&unseen.map{it.label}.toSet()==labels)
        val training=NexusWritingIntake.authored(fields)
        require(unseen.none{ref->training.any{doc->doc.contains(ref.literal)||doc.contains(ref.statement)}})
        return Course(training,train.map{it.getString("family")},unseen,digest,if(contrast)CONTRAST_BOUNDARY else BOUNDARY,fields.size)
    }
    /** The label and held family never enter the native prediction input.
     * Report actual per-family observations; do not turn this small scope
     * into a certificate of general writing ability. */
    fun evaluate(course:Course,revision:String,checkpoint:()->Unit,predict:(JSONObject)->JSONObject):JSONObject {
        val observations=JSONArray();var correct=0;var ambiguous=0
        val labelOrder=listOf("entailed","contradicted","unknown")
        val confusion=labelOrder.associateWith{(labelOrder+"ambiguous").associateWith{0}.toMutableMap()}
        for(case in course.held){
            checkpoint()
            val out=predict(case.input())
            require(out.getString("revision")==revision&&p.sha.matches(out.getString("outputDigest")))
            val actual=out.getString("label")
            require(actual in labels||actual=="ambiguous")
            val logits=out.getJSONArray("logits")
            require(logits.length()==3&&(0..2).all{logits.getDouble(it).isFinite()})
            val scores=List(3){logits.getDouble(it)};val high=scores.max();val winners=scores.indices.filter{scores[it]==high}
            require(actual==if(winners.size==1)labelOrder[winners.single()]else "ambiguous")
            val counts=checkNotNull(confusion[case.label]);counts[actual]=checkNotNull(counts[actual])+1
            if(actual==case.label)correct++
            if(actual=="ambiguous")ambiguous++
            observations.put(JSONObject().put("family",case.family).put("sourceSha256",p.digest(case.literal))
                .put("expected",case.label).put("actual",actual).put("logits",JSONArray(scores))
                .put("outputDigest",out.getString("outputDigest")).apply{
                    out.optString("predictionDigest").takeIf(p.sha::matches)?.let{put("predictionDigest",it)}
                })
        }
        val byClass=JSONObject()
        for(expected in labelOrder){
            val counts=checkNotNull(confusion[expected]);val truePositive=checkNotNull(counts[expected])
            val relevant=counts.values.sum();val predicted=confusion.values.sumOf{checkNotNull(it[expected])}
            byClass.put(expected,JSONObject().put("expected",relevant).put("predicted",predicted).put("correct",truePositive)
                .put("precision",if(predicted==0)JSONObject.NULL else truePositive.toDouble()/predicted)
                .put("recall",if(relevant==0)JSONObject.NULL else truePositive.toDouble()/relevant))
        }
        return JSONObject().put("schema","nexus.initial-writing-held-originals/1").put("revision",revision)
            .put("sourceCourse",course.digest).put("constructionFamilies",JSONArray(course.constructionFamilies))
            .put("observations",observations).put("correct",correct).put("ambiguous",ambiguous).put("total",course.held.size)
            .put("confusion",JSONObject(confusion)).put("byClass",byClass)
            .put("observedPredictedClasses",labelOrder.count{byClass.getJSONObject(it).getInt("predicted")>0})
            .put("scope","independent public-domain literal entailment").put("professionalQualityVerified",false)
    }
}
