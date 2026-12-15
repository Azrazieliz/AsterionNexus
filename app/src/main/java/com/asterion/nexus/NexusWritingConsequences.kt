package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** A separately qualified controlled revision, not a free-form literary
 * judge. The user-facing directions and their fingerprints never contain
 * the reviewer's withheld before/after statements or protected phrases. */
internal object NexusWritingConsequences{
    const val CONDITION="carried-consequences"
    const val CHECK="protect-distinct-dependent-claims-and-retained-clauses"
    const val VARIANT="Carry to conclusion"
    const val FORMAT="Use a separate line: subject = value | because cause. In the first affected passage the cause is the source event. After that it is the previous passage’s subject = value. Keep one unaffected phrase in each passage."
    const val GUIDE="For a carried revision add three tab-separated columns: earlier facts, changed facts and exact protected phrases. Use / between sections, one entry per later section through the conclusion, at least two. Each fact is subject = value."
    fun direction(correction:String,original:String)=
        "Carry the reviewed change forward where it affects this section. Keep unrelated wording and facts. "+
            "Requested change: "+correction+"\nOriginal section direction: "+original
    private fun key(value:String)=Normalizer.normalize(value,Normalizer.Form.NFC).lowercase().filterNot(Char::isWhitespace)
    private fun fact(value:String):String{
        val parts=value.split(" = ",limit=2)
        require(parts.size==2&&parts.all{it.isNotBlank()&&it.none{c->c in "=<>|\n\r"}}){
            "Each independent fact must use one subject = value."
        }
        return key(parts[0])
    }
    private fun list(value:String,n:Int)=value.split('/').map(String::trim).also{items->
        require(items.size==n&&items.none{it.isBlank()}){GUIDE}
    }

    /** A public plan carries only one SHA per recomputed Studio direction.
     * Independent observations stay in writingTruth, never in producer
     * context, capture, plan receipts or the supplied user instruction. */
    fun bind(f:List<String>,plan:JSONObject,truth:JSONObject,directions:List<String>){
        require(f.size==15&&plan.has("edit")){GUIDE}
        require(f[4].none{it in "=|"}&&f[6].none{it in "=|"}){"Do not put assertions in the event names."}
        val edit=plan.getJSONObject("edit")
        val index=edit.getInt("index")
        val count=directions.size-index
        require(count>=2){"Carry through at least two later sections, including the conclusion."}
        val initial=list(f[12],count)
        val updated=list(f[13],count)
        val kept=list(f[14],count)
        val prompts=sequenceOf(f[1],f[2],edit.getString("instruction"))+directions.asSequence()
        val visible=prompts.map(::key).toList()
        val subjects=mutableSetOf<String>()
        val guards=mutableSetOf<String>()
        val values=JSONArray()
        val controls=JSONArray()
        for(i in 0 until count){
            val before=initial[i];val after=updated[i];val unchanged=kept[i]
            val subject=fact(before)
            require(subject==fact(after)&&subjects.add(subject)&&key(before)!=key(after)){
                "Change each subject’s value, and use a different subject at every step."
            }
            require(unchanged.codePointCount(0,unchanged.length)>=8&&unchanged.none{it in "<>=|"}&&guards.add(key(unchanged))){
                "Give a different unchanged phrase of at least eight characters per affected passage."
            }
            val old=key(before);val new=key(after)
            require(visible.none{it.contains(old)||it.contains(new)}){
                "Do not put the independent answers in a public request or direction."
            }
            values.put(JSONObject().put("before",before).put("after",after).put("keep",unchanged))
            controls.put(NexusCorpusProtocol.digest(direction(edit.getString("instruction"),directions[index+i])))
        }
        plan.put("carryDigests",controls)
        truth.put("consequences",values)
    }
}
