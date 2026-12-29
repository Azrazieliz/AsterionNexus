package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Conditional character-information continuity across the actual complete
 * acquired observations of a working manuscript lineage. The native parser
 * provides typed atoms, never guessed character names or extracted keywords.
 * A different narrator, story scope, parser, unresolved passage or ambiguous
 * local state cannot establish an unexplained transition. Missing acquired
 * transitions do not establish canonical impossibility. */
internal object NexusOriginalAccessContinuity {
    private val p=NexusCorpusProtocol
    data class Key(val parser:String,val scope:String,val arguments:String)
    data class State(val source:NexusOriginalWritingCoherence.Source,val key:Key,val atom:JSONObject,
                     val negative:Boolean,val span:JSONArray,val spanSha:String){
        fun wire()=JSONObject().put("manuscript",source.manuscript).put("section",source.section)
            .put("literalSha256",source.literal).put("parserProgramDigest",source.parser)
            .put("atom",atom).put("span",span).put("spanSha256",spanSha)
    }
    data class Reading(val source:NexusOriginalWritingCoherence.Source,val states:Map<Key,State>,
                       val ambiguous:Set<Key>,val transitions:Map<Key,Set<Boolean>>)
    data class Conflict(val earlier:State,val current:State){
        val key get()=Triple(current.source.section,current.key,current.negative)
        fun wire()=JSONObject().put("earlierAssertedAccess",earlier.wire()).put("currentAssertedAccess",current.wire())
            .put("matchingTransition",if(current.negative)"asserted-forgets"else "asserted-learns-or-discovers")
            .put("mustPreserveCurrentState",true).put("canonicalContradictionEstablished",false)
    }
    private fun typedKey(atom:JSONObject,parser:String):Key?{
        val scope=atom.optString("scope").takeIf{it.isNotBlank()}?:return null
        val args=atom.optJSONArray("arguments")?.takeIf{it.length()==2}?:return null
        val actor=args.optJSONObject(0)?:return null;val matter=args.optJSONObject(1)?:return null
        if(actor.optString("type") !in setOf("character","person","agent","speaker","recipient")||actor.optString("entity").isBlank())return null
        val literal=matter.opt("literal")
        if(matter.optString("type").isBlank()||!(matter.optString("entity").isNotBlank()||p.sha.matches(matter.optString("claim"))||
                literal is String||literal is Number||literal is Boolean))return null
        return Key(parser,scope,p.canonical(args))
    }
    /** A single section's local state is not known when both polarities are
     * asserted. A quotation, hearsay, hypothesis or communication event
     * is not a narrator's assertion of the recipient's knowledge. */
    fun reading(source:NexusOriginalWritingCoherence.Source,observation:JSONObject):Reading?{
        if(observation.optBoolean("windowLocalObservation")||observation.optBoolean("crossWindowSemanticContinuityUnverified"))return null
        val states=linkedMapOf<Key,State>();val ambiguous=linkedSetOf<Key>();val transitions=linkedMapOf<Key,MutableSet<Boolean>>()
        val rows=observation.getJSONArray("claims")
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            if(row.getString("commitment")!="asserted"||!row.isNull("speaker"))continue
            val atom=row.getJSONObject("atom");val negative=atom.opt("negative") as? Boolean?:continue
            val predicate=atom.optString("predicate")
            if(predicate !in setOf("knows","learns","discovers","forgets"))continue
            val key=typedKey(atom,source.parser)?:continue
            if(predicate=="knows"){
                val previous=states[key]
                if(previous!=null){if(previous.negative!=negative)ambiguous.add(key);continue}
                require(p.sha.matches(row.getString("spanSha256")))
                states[key]=State(source,key,atom,negative,row.getJSONArray("span"),row.getString("spanSha256"))
            }else if(!negative){
                transitions.getOrPut(key){linkedSetOf()}.add(predicate=="forgets")
            }
        }
        ambiguous.forEach(states::remove)
        return Reading(source,states,ambiguous,transitions.mapValues{it.value.toSet()})
    }
    class Ledger(private val check:()->Unit){
        private val latest=hashMapOf<Key,State>()
        // If a real transition intervenes without an explicit final state,
        // carry its observed direction only as an explanation, not a fact.
        private val intervening=hashMapOf<Key,MutableSet<Boolean>>()
        private var parser:String?=null
        fun gap(){latest.clear();intervening.clear();parser=null}
        fun accept(row:Reading?,current:Boolean):List<Conflict>{
            check()
            if(row==null){gap();return emptyList()}
            if(parser!=row.source.parser){gap();parser=row.source.parser}
            val conflicts=mutableListOf<Conflict>()
            for(key in row.ambiguous){check();latest.remove(key);intervening.remove(key)}
            for((key,changes)in row.transitions){
                check()
                if(key in row.ambiguous)continue
                if(key !in row.states&&key in latest)intervening.getOrPut(key){linkedSetOf()}.addAll(changes)
            }
            for((key,state)in row.states){
                check()
                val previous=latest[key]
                val observedTransitions=intervening[key].orEmpty()+row.transitions[key].orEmpty()
                if(current&&previous!=null&&previous.negative!=state.negative&&state.negative !in observedTransitions){
                    conflicts.add(Conflict(previous,state))
                }
                latest[key]=state;intervening.remove(key)
            }
            return conflicts
        }
    }
    /** Explicit repair must preserve the narrative's actual current state
     * and supply the matching acquired transition in the revised section. */
    fun explained(conflict:Conflict,reading:Reading?):Boolean{
        val current=conflict.current
        val observed=reading?.states?.get(current.key)?:return false
        return p.same(observed.atom,current.atom)&&current.negative in reading.transitions[current.key].orEmpty()
    }
    fun correction(conflict:Conflict)="Recheck the character's explicitly observed earlier and current information access. Preserve the current narrative state, " +
        "other claims, scope, character perspectives, voice and Methodology. If this is the intended plot advance, establish the exact character's acquisition or forgetting " +
        "of the same information in this passage. Do not remove the observed state, invent a disclosure, assign the information to another character or assert a canonical contradiction. Exact observed evidence: "+p.canonical(conflict.wire())
}
