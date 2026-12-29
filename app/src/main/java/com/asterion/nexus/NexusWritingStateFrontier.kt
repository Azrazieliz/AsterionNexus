package com.asterion.nexus

import org.json.JSONObject

/**
 * Incremental manuscript-local index of the acquired parser's exact access
 * relations. Every selected passage is reopened from the actual retained
 * section before native generation. Neither character names nor inferred
 * psychology are used as facts. Sparse or unresolved history is unknown.
 */
internal class NexusWritingStateFrontier(private val policy:String=POLICY,private val available:()->Long) {
    companion object {
        const val POLICY="source-character-state/1"
        const val RELATIONAL_POLICY="source-character-relations/2"
        const val SCOPED_EVENT_POLICY="source-character-event-relations/3"
        private val predicates=setOf("knows","learns","discovers","forgets")
        private val actors=setOf("character","person","agent","speaker","recipient")
        private val p=NexusCorpusProtocol
        internal data class Track(val key:String,val actor:String,val transition:Boolean,val knowledgeEffect:Boolean,val variant:String?=null)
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
        /** Open relation history follows actual acquired typed actor
         * arguments, rather than a fixed vocabulary of names or actions.
         * Different predicates/polarities sharing exact arguments remain
         * distinct observations; no inferred transition/exclusive state. */
        internal fun relationalTracks(parser:String,claim:JSONObject,scopedEvent:Boolean=false):List<Track>{
            if(claim.optString("commitment")!="asserted"||!claim.isNull("speaker"))return emptyList()
            val atom=claim.optJSONObject("atom")?:return emptyList()
            val predicate=atom.optString("predicate").takeIf(String::isNotBlank)?:return emptyList()
            if(atom.opt("negative") !is Boolean)return emptyList()
            val scope=atom.optString("scope").takeIf(String::isNotBlank)?:return emptyList()
            val args=atom.optJSONArray("arguments")?.takeIf{it.length()>0}?:return emptyList()
            val actual=(0 until args.length()).map{args.optJSONObject(it)?:return emptyList()}
            if(actual.any{term->term.optString("type").isBlank()||
                !(term.optString("entity").isNotBlank()||p.sha.matches(term.optString("claim"))||
                    term.has("literal")&&!term.isNull("literal")&&term.get("literal") !is JSONObject&&term.get("literal") !is org.json.JSONArray)})return emptyList()
            val relation=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("typedArguments",args))
            val variant=p.digest(JSONObject().put("predicate",predicate).put("negative",atom.getBoolean("negative")))
            val out=actual.filter{it.optString("type") in actors&&it.optString("entity").isNotBlank()}.map{actor->
                val actorKey=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("actor",actor))
                Track(p.digest(relation+":"+actorKey),actorKey,false,false,variant)
            }.toMutableList()
            if(scopedEvent){
                fun time(term:JSONObject)=term.optString("type") in setOf("time","instant")
                // Explicit time anchors and typed event identities remain
                // actual acquired roles. Never group every occurrence of a
                // similar action or infer uniqueness from an event name.
                val temporal=actual.any(::time)
                val unique=predicate=="occurs-once"&&actual.size==1&&actual[0].optString("type")=="event"
                if(temporal||unique)for(term in actual.filter{time(it)||it.optString("type")=="event"&&it.optString("entity").isNotBlank()}){
                    val role=p.digest(JSONObject().put("parser",parser).put("scope",scope).put("actualRole",term))
                    val key=p.digest("scoped-event-role:"+role)
                    out+=Track(key,role,false,false,p.digest(relation+":"+variant))
                }
            }
            return out.distinctBy{it.key}
        }

    }
    private data class History(val actor:String,var previous:Int?=null,var latest:Int,
        var lastTransition:Int?=null,var lastKnown:Int?=null,var lastUnknown:Int?=null,
        val variants:MutableMap<String,Pair<Int,Int>> = linkedMapOf())
    private val byTrack=linkedMapOf<String,History>()
    private var through=0
    private var lastSha=""
    private var activeActors=emptySet<String>()
    private var exhausted=false
    private val sourcePins=linkedMapOf<Int,String>()
    private var retainedBytes=0L
    private fun openPolicy()=policy==RELATIONAL_POLICY||policy==SCOPED_EVENT_POLICY
    private fun tracks(parser:String,claim:JSONObject)=if(openPolicy())relationalTracks(parser,claim,policy==SCOPED_EVENT_POLICY)
        else listOfNotNull(track(parser,claim))
    private fun sourcePin(row:JSONObject)=row.getString("literalSha256")+":"+
        row.optJSONObject("narrativeObservation")?.let{p.digest(it)}.orEmpty()
    private fun reset(){byTrack.clear();sourcePins.clear();through=0;lastSha="";activeActors=emptySet();exhausted=false;retainedBytes=0L}
    /** Call only with ordinary sequential production. A new shorter branch
     * or revised immediate source invalidates the incremental index. For a
     * continued manuscript, each retained observation enters exactly once. */
    fun select(index:Int,resolved:(Int)->JSONObject,included:Set<Int>,budget:Long,pins:Map<Int,String>?=null):List<Int>{
        if(index<=1||budget<=0)return emptyList()
        if(through>index||through>0&&resolved(through).getString("literalSha256")!=lastSha||
            openPolicy()&&sourcePins.any{(number,pin)->(pins?.get(number)?:sourcePin(resolved(number)))!=pin})reset()
        if(exhausted&&(available()/32)>maxOf(retainedBytes,byTrack.size*640L))reset()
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
                    for(actual in tracks(parser,claims.getJSONObject(i))){
                        recent+=actual.actor
                        val old=byTrack[actual.key]?:run{
                            if(retainedBytes+640L>available()/32){exhausted=true;return emptyList()}
                            retainedBytes+=640L
                            History(actual.actor,latest=section).also{byTrack[actual.key]=it}
                        }
                        if(old.latest!=section){old.previous=old.latest;old.latest=section}
                        val variant=actual.variant
                        if(variant!=null){
                            val prior=old.variants[variant]
                            if(prior==null){if(retainedBytes+192L>available()/32){exhausted=true;return emptyList()};retainedBytes+=192L}
                            old.variants[variant]=(prior?.first?:section) to section
                        }else{
                            if(actual.transition)old.lastTransition=section
                            if(actual.knowledgeEffect)old.lastKnown=section else old.lastUnknown=section
                        }
                    }
                }
            }
            activeActors=recent
            through=section;lastSha=row.getString("literalSha256")
            if(openPolicy()){
                if(retainedBytes+192L>available()/32){exhausted=true;return emptyList()}
                retainedBytes+=192L;sourcePins[section]=pins?.get(section)?:sourcePin(row)
            }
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
        val recalledActors=if(openPolicy())included.flatMap{number->
            val row=resolved(number);val observed=row.optJSONObject("narrativeObservation")?:return@flatMap emptyList()
            val claims=observed.getJSONArray("claims");val parser=observed.getString("parserProgramDigest")
            (0 until claims.length()).flatMap{tracks(parser,claims.getJSONObject(it)).map{t->t.actor}}
        }.toSet()else emptySet()
        val ordered=byTrack.values.sortedWith(compareByDescending<History>{it.actor in activeActors}
            .thenByDescending{it.actor in recalledActors}.thenByDescending{it.latest}.thenBy{it.actor})
        for(track in ordered){
            val variantSources=if(openPolicy())track.variants.values.flatMap{listOf(it.first,it.second)}else emptyList()
            val group=(listOfNotNull(track.previous,track.latest,track.lastTransition,track.lastKnown,track.lastUnknown)+variantSources)
                .distinct().filter{it !in included&&it !in selected}
            val amount=group.fold(0L){total,section->Math.addExact(total,cost(section))}
            if(amount<=remaining){selected+=group;remaining-=amount}
        }
        return selected.sorted()
    }
}
