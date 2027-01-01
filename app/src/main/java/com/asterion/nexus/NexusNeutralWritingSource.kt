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
    private val p=NexusCorpusProtocol
    private val labels=setOf("entailed","contradicted","unknown")
    data class Held(val family:String,val literal:String,val argument:String,val statement:String,val label:String){
        fun input()=JSONObject().put("brief",literal).put("argument",argument).put("statement",statement)
    }
    data class Course(val texts:List<String>,val constructionFamilies:List<String>,val held:List<Held>)
    fun read(raw:ByteArray):Course {
        require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==SHA)
        val text=String(raw,Charsets.UTF_8);require(p.utf8(text).contentEquals(raw))
        val root=JSONObject(text)
        require(root.getString("schema")=="nexus.neutral-writing-original-course/1")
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
        val aligned=train.map{row->
            val a=row.getJSONArray("aligned");val fields=List(a.length(),a::getString)
            require(fields.size==11&&fields[1]==field(row,"literal")&&fields[5]==row.getString("literal")&&fields[7] in labels)
            fields
        }
        require(aligned.map{it[7]}.toSet()==labels)
        val unseen=held.map{row->Held(field(row,"family"),field(row,"literal"),field(row,"argument"),field(row,"statement"),
            field(row,"label").also{require(it in labels)})}
        require(unseen.map{it.label}.toSet()==labels)
        val training=NexusWritingIntake.authored(aligned)
        require(unseen.none{ref->training.any{doc->doc.contains(ref.literal)||doc.contains(ref.statement)}})
        return Course(training,train.map{it.getString("family")},unseen)
    }
    /** The label and held family never enter the native prediction input.
     * Report actual per-family observations; do not turn this small scope
     * into a certificate of general writing ability. */
    fun evaluate(course:Course,revision:String,checkpoint:()->Unit,predict:(JSONObject)->JSONObject):JSONObject {
        val observations=JSONArray();var correct=0;var ambiguous=0
        for(case in course.held){
            checkpoint()
            val out=predict(case.input())
            require(out.getString("revision")==revision&&p.sha.matches(out.getString("outputDigest")))
            val actual=out.getString("label")
            require(actual in labels||actual=="ambiguous")
            val logits=out.getJSONArray("logits")
            require(logits.length()==3&&(0..2).all{logits.getDouble(it).isFinite()})
            if(actual==case.label)correct++
            if(actual=="ambiguous")ambiguous++
            observations.put(JSONObject().put("family",case.family).put("sourceSha256",p.digest(case.literal))
                .put("expected",case.label).put("actual",actual).put("outputDigest",out.getString("outputDigest")))
        }
        return JSONObject().put("schema","nexus.initial-writing-held-originals/1").put("revision",revision)
            .put("sourceCourse",SHA).put("constructionFamilies",JSONArray(course.constructionFamilies))
            .put("observations",observations).put("correct",correct).put("ambiguous",ambiguous).put("total",course.held.size)
            .put("scope","independent public-domain literal entailment").put("professionalQualityVerified",false)
    }
}
