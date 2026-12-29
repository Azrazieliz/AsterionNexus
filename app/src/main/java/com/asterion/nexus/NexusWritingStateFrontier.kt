package com.asterion.nexus

import org.json.JSONObject

/**
 * Incremental manuscript-local index of the acquired parser's exact access
 * relations. Every selected passage is reopened from the actual retained
 * section before native generation. Neither character names nor inferred
 * psychology are used as facts. Sparse or unresolved history is unknown.
 */
internal class NexusWritingStateFrontier(private val available:()->Long) {
    companion object {
        const val POLICY="source-character-state/1"
        private val predicates=setOf("knows","learns","discovers","forgets")
        private val actors=setOf("character","person","agent","speaker","recipient")
        private val p=NexusCorpusProtocol
        internal data class Track(val key:String,val actor:String,val transition:Boolean,val knowledgeEffect:Boolean)
        internal fun track(parser:String,claim:JSONObject):Track?{
            if(claim.optString("commitment")!="asserted"||!claim.isNull("speaker"))return null
            val atom=claim.optJSONObject("atom")?:return null
            val predicate=atom.optString("predicate")
            if(predicate !in predicates||atom.opt("negative") !is Boolean||predicate!="knows"&&atom.getBoolean("negative"))return null
            val scope=atom.optString("scope").takeIf(String::isNotBlank)?:return null
            val args=atom.optJSONArray("arguments")?.takeIf{it.length()==2}?:return null
            val actor=args.optJSONObject(0)?:return null
            val matter=args.optJSONObject(1)?:return null
            if(actor.optString("type") !in actors||actor.optString("entity").isBlank()||matter.optString("type").isBlank()||
                !(matter.optString("entity").isNotBlank()||p.sha.matches(matter.optString("claim"))||
                    matter.has("literal")&&!matter.isNull("literal")&&matter.get("literal") !is JSONObject&&matter.get("literal") !is org.json.JSONArray))return null
            val actorKey=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("actor",actor))
            val effect=if(predicate=="knows")!atom.getBoolean("negative") else predicate!="forgets"
            return Track(p.digest(JSONObject().put("parser",parser).put("scope",scope).put("typedArguments",args)),actorKey,
                predicate!="knows",effect)
        }
    }
    private data class History(val actor:String,var previous:Int?=null,var latest:Int,
        var lastTransition:Int?=null,var lastKnown:Int?=null,var lastUnknown:Int?=null)
    private val byTrack=linkedMapOf<String,History>()
    private var through=0
    private var lastSha=""
    private var activeActors=emptySet<String>()
    private var exhausted=false
    /** Call only with ordinary sequential production. A new shorter branch
     * or revised immediate source invalidates the incremental index. For a
     * continued manuscript, each retained observation enters exactly once. */
    fun select(index:Int,resolved:(Int)->JSONObject,included:Set<Int>,budget:Long):List<Int>{
        if(index<=1||budget<=0)return emptyList()
        if(through>index||through>0&&resolved(through).getString("literalSha256")!=lastSha){
            byTrack.clear();through=0;lastSha="";activeActors=emptySet();exhausted=false
        }
        if(exhausted&&(available()/32)>byTrack.size*640L){byTrack.clear();through=0;lastSha="";exhausted=false}
        if(exhausted)return emptyList()
        for(section in through+1..index){
            val row=resolved(section);val observed=row.optJSONObject("narrativeObservation")
            val recent=linkedSetOf<String>()
            if(observed!=null){
                require(observed.getString("literalSha256")==row.getString("literalSha256")&&
                    !observed.getBoolean("canonicalWrite")&&!observed.getBoolean("independentAcceptance"))
                val parser=observed.getString("parserProgramDigest");require(p.sha.matches(parser))
                val claims=observed.getJSONArray("claims")
                for(i in 0 until claims.length()){
                    val actual=track(parser,claims.getJSONObject(i))?:continue
                    recent+=actual.actor
                    val old=byTrack[actual.key]?:run{
                        if((byTrack.size+1)*640L>available()/32){exhausted=true;return emptyList()}
                        History(actual.actor,latest=section).also{byTrack[actual.key]=it}
                    }
                    if(old.latest!=section){old.previous=old.latest;old.latest=section}
                    if(actual.transition)old.lastTransition=section
                    if(actual.knowledgeEffect)old.lastKnown=section else old.lastUnknown=section
                }
            }
            activeActors=recent
            through=section;lastSha=row.getString("literalSha256")
        }
        // Whole evidence groups retain the latest explicit transition and
        // opposing state variants even after many repeated assertions.
        // They are admitted together when possible. A later source is never treated
        // as a state change merely because another wasn't recalled.
        val selected=linkedSetOf<Int>();var remaining=budget
        val costs=hashMapOf<Int,Long>()
        fun cost(section:Int)=costs.getOrPut(section){
            val row=resolved(section);val observation=checkNotNull(row.optJSONObject("narrativeObservation"))
            Math.addExact(Math.addExact(row.getLong("bytes"),p.utf8(p.canonical(observation)).size.toLong()),512L)
        }
        val ordered=byTrack.values.sortedWith(compareByDescending<History>{it.actor in activeActors}.thenByDescending{it.latest}.thenBy{it.actor})
        for(track in ordered){
            val group=listOfNotNull(track.previous,track.latest,track.lastTransition,track.lastKnown,track.lastUnknown)
                .distinct().filter{it !in included&&it !in selected}
            val amount=group.fold(0L){total,section->Math.addExact(total,cost(section))}
            if(amount<=remaining){selected+=group;remaining-=amount}
        }
        return selected.sorted()
    }
}
