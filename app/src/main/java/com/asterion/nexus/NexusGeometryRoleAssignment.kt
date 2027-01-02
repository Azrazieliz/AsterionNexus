package com.asterion.nexus

import org.json.JSONObject

/** Assign entire connected original work groups, not individual samples. Each
 * actual curriculum needs construction, development and sealed observations.
 * Prior assignments stay fixed; newly observed groups are shared by every role. */
internal object NexusGeometryRoleAssignment {
    private val partitions=listOf("construction","development","sealed")
    const val ALL=255
    data class Group(val id:String,val mask:Int,val retained:String?)
    data class Shortfall(val role:Int,val independentGroups:Int,val missingPartitions:List<String>,val unassignedGroups:Int)
    /** Existing exact learned/evaluation history wins. If two previously
     * separate public authors turn out to belong to one connected source
     * family, keep that family whole and do not claim either reservation. */
    internal fun withReservations(groups:List<Group>,requested:Map<String,Set<String>>):List<Group>{
        require(requested.keys.all{key->groups.any{it.id==key}}&&requested.values.all{it.isNotEmpty()&&partitions.containsAll(it)})
        return groups.map{group->group.copy(retained=group.retained?:requested[group.id]?.singleOrNull())}
    }
    /** Diagnose the already measured masks; no media is reopened. A role
     * with enough works can still be impossible when previous assignments
     * have reserved them all for the same independent partition. */
    fun shortfalls(groups:List<Group>):List<Shortfall> = (0..7).mapNotNull{role->
        val actual=groups.filter{it.mask and (1 shl role)!=0}
        val missing=partitions.filter{part->actual.none{it.retained==part}}
        val free=actual.count{it.retained==null}
        if(actual.size<3||free<missing.size)Shortfall(role,actual.size,missing,free)else null
    }
    fun solve(groups:List<Group>,check:()->Unit):Map<String,String>?=solveSubset(groups,ALL,check)
    fun focusedCourseRoles(focus:JSONObject?):Set<String>?=focus?.let{
        val roles=when(it.getJSONObject("localDefect").getString("family")){
            "geometry-reconstruction"->setOf("geometry","reference-reconstruction")
            "surface-construction"->setOf("native-conditioning","native-surface","solid-depth-construction")
            else->error("Unsupported measured Geometry correction family")
        }
        // The actual independent production comparator observes the
        // reference-correspondence population, never a training row.
        roles+"reference-correspondence"
    }
    fun solveSubset(groups:List<Group>,requiredMask:Int,check:()->Unit):Map<String,String>?{
        require(requiredMask in 1..ALL&&groups.map{it.id}.distinct().size==groups.size&&groups.all{it.mask in 0..ALL&&it.retained?.let(partitions::contains)!=false})
        val coverage=IntArray(3);val result=linkedMapOf<String,String>()
        val available=groups.filter{it.retained==null}.groupBy{it.mask}.toSortedMap().mapValues{(_,rows)->rows.sortedBy{it.id}}
        val cursor=IntArray(256)
        for(g in groups){g.retained?.let{result[g.id]=it;val index=partitions.indexOf(it);coverage[index]=coverage[index] or g.mask}}
        val dead=HashSet<String>()
        fun search():Boolean{
            check();if(coverage.all{it and requiredMask==requiredMask})return true
            val key=coverage.joinToString(",")+":"+cursor.withIndex().filter{it.value!=0}.joinToString(","){"${it.index}=${it.value}"}
            if(key in dead)return false
            var selected=-1;var candidates=emptyList<Int>();var minimum=Int.MAX_VALUE
            for(part in partitions.indices)for(bit in 0..7){
                val flag=1 shl bit;if(requiredMask and flag==0||coverage[part] and flag!=0)continue
                val possible=available.keys.filter{it and flag!=0&&cursor[it]<available.getValue(it).size}
                if(possible.isEmpty()){dead.add(key);return false}
                if(possible.size<minimum){minimum=possible.size;selected=part;candidates=possible}
            }
            require(selected>=0);val old=coverage[selected]
            for(mask in candidates.sortedWith(compareByDescending<Int>{Integer.bitCount(it and old.inv() and requiredMask)}.thenByDescending{available.getValue(it).size-cursor[it]}.thenBy{it})){
                val group=available.getValue(mask)[cursor[mask]++];result[group.id]=partitions[selected];coverage[selected]=old or mask
                if(search())return true
                coverage[selected]=old;cursor[mask]--;result.remove(group.id)
            }
            dead.add(key);return false
        }
        if(!search())return null
        for(g in groups){if(g.id !in result){check();result[g.id]=when(g.id.firstOrNull()){'0','1'->"development";'2','3'->"sealed";else->"construction"}}}
        return result
    }
}
