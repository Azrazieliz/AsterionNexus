package com.asterion.nexus

/**
 * A return of the acquired acoustic gesture, not a reused recording, melody,
 * score or a claim of music-theory competence. Exact textual repetitions
 * retain their previous source. For an automatically authored direction,
 * two different sections may nevertheless share a transition role while
 * differing in overall level or timbral/stereo colour.
 */
internal object NexusSoundOriginalReturn {
    const val POLICY="asterion.sound-original-varied-acoustic-return/1"
    const val LEARNED="asterion.sound-acquired-original-return/1"
    fun selected(row:org.json.JSONObject,prior:List<String>):Int{
        val decision=row.getJSONObject("originalReturn")
        require(decision.getString("policy")==LEARNED&&!decision.getBoolean("claimsObservedFuture")&&!decision.getBoolean("rawAudioReused"))
        val proposed=decision.getString("originalGoal")
        val available=decision.getInt("eligibleAlternatives");val evaluated=decision.getInt("evaluatedAlternatives")
        require(proposed.isNotBlank()&&available>=0&&evaluated in 0..available)
        if(decision.isNull("selectedSource")){
            require(row.getString("goal")==proposed)
            return -1
        }
        val source=decision.getInt("selectedSource");val goal=row.getString("goal")
        require(source in prior.indices&&evaluated>0&&goal!=proposed)
        val shape=requireNotNull(gesture(prior[source]))
        require(prior.drop(source+1).any{gesture(it)?.let{g->g!=shape}==true})
        val levels=listOf("very quiet","quiet","moderate level","high level")
        val relations=listOf("lower level than preceding","similar level to preceding","higher level than preceding")
        val old=prior[source].split(", ");val proposalParts=proposed.split(", ");val last=prior.last().split(", ")
        require(old.size>=3&&proposalParts.size>=3&&last.size>=3)
        val level=levels.indexOf(proposalParts[1]);val preceding=levels.indexOf(last[1]);require(level>=0&&preceding>=0)
        val relation=relations[if(level<preceding)0 else if(level>preceding)2 else 1]
        // Old signed arrangements retain their exact prior grammar. New
        // native decisions preserve the present context and describe which
        // part of the earlier original acoustic gesture actually returned.
        val component=decision.optString("selectedMotifComponent","")
        if(component.isEmpty()){
            require(!decision.has("selectedMotifComponent")&&gesture(goal)==shape)
            require(goal==(listOf("Sound",proposalParts[1],old[2],relation)+old.drop(3).filter{it !in relations}).joinToString(", "))
        }else{
            require(component in setOf("paired","dynamics","accent"))
            val dynamic=if(component=="accent")proposalParts[2] else shape.dynamic
            val parts=(listOf("Sound",proposalParts[1],dynamic,relation)+proposalParts.drop(3).filter{it !in relations}).toMutableList()
            if(component!="dynamics"){
                val at=parts.indexOfFirst{it in accents}
                if(at>=0)parts[at]=shape.accent
                else{
                    val before=parts.indexOfFirst{it in setOf("rapid sample variation","smooth sample variation",
                        "narrow stereo difference","broad stereo difference")}
                    parts.add(if(before<0)parts.size else before,shape.accent)
                }
            }
            require(goal==parts.joinToString(", "))
        }
        val before=decision.getDouble("originalConditionalNll");val after=decision.getDouble("selectedConditionalNll")
        require(before.isFinite()&&after.isFinite()&&after>=0.0&&after+1e-9<before)
        // Partial motif transfer changes the actual lexical production
        // goal but cannot trigger the whole-gesture acoustic reprise path.
        return if(component.isEmpty()||component=="paired")source else -1
    }
    private val dynamics=setOf("rising dynamics","falling dynamics","steady dynamics")
    private val accents=setOf("frequent level rises","occasional level rises")
    private data class Gesture(val dynamic:String,val accent:String)
    private fun gesture(goal:String):Gesture? {
        val fields=goal.split(", ")
        if(fields.firstOrNull()!="Sound"||fields.size<3||fields[2] !in dynamics)return null
        val accent=fields.filter{it in accents}.singleOrNull()?:return null
        return Gesture(fields[2],accent)
    }
    fun sources(goals:List<String>,ends:LongArray,exact:List<Int>,macro:Long):List<Int>{
        require(goals.size==ends.size&&exact.size==goals.size&&macro>0)
        fun extent(i:Int)=ends[i]-(if(i==0)0L else ends[i-1])
        val shapes=goals.map(::gesture)
        // The finite acquired gesture vocabulary is small. Keep only the
        // earliest two distinct lexical goals for each gesture; one is
        // necessarily different from any current goal if a variant exists.
        val first=HashMap<Gesture,MutableList<Int>>()
        val latest=HashMap<Gesture,Int>()
        return exact.mapIndexed { i, original ->
            val target=shapes[i]
            var source=original
            if(original<0&&target!=null&&extent(i)>=macro){
                val contrast=latest.entries.filter{it.key!=target}.maxOfOrNull{it.value}?:-1
                source=first[target]?.firstOrNull{earlier->
                    goals[earlier]!=goals[i]&&earlier<contrast
                }?:original
            }
            if(target!=null){
                latest[target]=i
                if(extent(i)>=macro){
                    val candidates=first.getOrPut(target){mutableListOf()}
                    if(candidates.size<2&&candidates.none{goals[it]==goals[i]})candidates.add(i)
                }
            }
            source
        }
    }
}
