package com.asterion.nexus

/** Historical wording and order are source decisions, not a glossary. A
 * reprocessed page may expose different OCR line IDs or mask coordinates.
 * Require exact wording and independently overlapping source ink geometry,
 * and an unambiguous one-to-one binding before accepting any old decision.
 * No nearest-neighbour winner, ordinal fallback or correction of new words. */
internal object NexusComicHistoricalCorrespondence {
    data class Region(val key:String,val dialogue:String,val source:String,val bounds:NexusComicReviewPolicy.Bounds)
    data class Edit(val historical:Region,val english:String)
    data class Binding(val wording:Map<String,String>,val order:NexusComicDialogue.Choice?,val historicalWordings:Int,val historicalOrders:Int)

    /** Canonical Unicode equivalence and different physical line wrapping
     * may represent the same original words. Do not remove internal space,
     * punctuation or any character, which can change Korean/CJK meaning. */
    private fun sameWording(a:String,b:String):Boolean{
        fun signature(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFC)
            .trim().replace(Regex("[\\p{Z}\\s]+")," ")
        return signature(a)==signature(b)
    }
    private fun area(b:NexusComicReviewPolicy.Bounds)=(b.right-b.left).toLong()*(b.bottom-b.top).toLong()
    private fun overlaps(a:NexusComicReviewPolicy.Bounds,b:NexusComicReviewPolicy.Bounds):Boolean{
        val aa=area(a);val bb=area(b)
        if(aa<=0||bb<=0)return false
        val intersection=(minOf(a.right,b.right)-maxOf(a.left,b.left)).coerceAtLeast(0).toLong()*
            (minOf(a.bottom,b.bottom)-maxOf(a.top,b.top)).coerceAtLeast(0).toLong()
        // Both independently recorded source extents must mostly cover
        // the same ink. A narrow subset of a different dialogue group is
        // not an admissible replacement, even if its wording is identical.
        return intersection.toDouble()/aa>=0.80&&intersection.toDouble()/bb>=0.80
    }
    fun bind(current:List<Region>,edits:List<Edit>,orders:List<Pair<Long,List<Region>>>):Binding?{
        if(current.distinctBy{it.key}.size!=current.size||current.distinctBy{it.dialogue}.size!=current.size)return null
        fun matches(old:Region):List<Region>{
            val exact=current.filter{it.key==old.key&&it.source==old.source&&it.bounds==old.bounds}
            if(exact.size==1)return exact
            return current.filter{sameWording(it.source,old.source)&&overlaps(old.bounds,it.bounds)}
        }
        // A complete historical source roster supplies a stronger invariant
        // than individual nearest neighbours. Require one UNIQUE perfect
        // matching of compatible source text + overlapping original ink.
        // Never use the historical reading order itself as geometric proof.
        fun complete(old:List<Region>):Map<Region,Region>?{
            val lookup=current.mapIndexed{i,r->r.key to i}.toMap()
            val edges=old.map{source->matches(source).map{lookup.getValue(it.key)}}
            val targetOwner=IntArray(current.size){-1}
            val sourceTarget=IntArray(old.size){-1}
            for(source in old.indices){
                // Iterative augmenting paths avoid stack growth on dense pages.
                val parent=IntArray(current.size){-1}
                val visited=BooleanArray(old.size);visited[source]=true
                val queue=java.util.ArrayDeque<Int>();queue.add(source)
                var end=-1
                while(queue.isNotEmpty()&&end<0){
                    val candidate=queue.removeFirst()
                    for(target in edges[candidate]){
                        if(parent[target]>=0)continue
                        parent[target]=candidate
                        val incumbent=targetOwner[target]
                        if(incumbent<0){end=target;break}
                        if(!visited[incumbent]){visited[incumbent]=true;queue.add(incumbent)}
                    }
                }
                if(end<0)return null
                while(end>=0){
                    val candidate=parent[end]
                    val previous=sourceTarget[candidate]
                    sourceTarget[candidate]=end;targetOwner[end]=candidate
                    end=previous
                }
            }
            // Any alternating cycle permits a different perfect matching.
            // Reject the whole roster rather than selecting one arbitrarily.
            val links=old.indices.map{i->edges[i].filter{it!=sourceTarget[i]}.map{targetOwner[it]}}
            val indegree=IntArray(old.size)
            links.forEach{row->row.forEach{indegree[it]++}}
            val ready=java.util.ArrayDeque<Int>()
            old.indices.filter{indegree[it]==0}.forEach(ready::add)
            var visited=0
            while(ready.isNotEmpty()){
                val candidate=ready.removeFirst();visited++
                links[candidate].forEach{if(--indegree[it]==0)ready.add(it)}
            }
            if(visited!=old.size)return null
            return old.indices.associate{old[it] to current[sourceTarget[it]]}
        }
        val rosterBindings=linkedMapOf<Region,Region>()
        val choices=orders.map{(event,old)->
            if(event<=0L||old.size!=current.size||old.size<2||old.distinctBy{it.dialogue}.size!=old.size)return null
            val mapping=complete(old)?:return null
            for((source,target) in mapping){
                val previous=rosterBindings.put(source,target)
                if(previous!=null&&previous!=target)return null
            }
            NexusComicDialogue.Choice(event,old.map{mapping.getValue(it).dialogue})
        }
        if(choices.map{it.keys}.distinct().size>1)return null
        fun match(old:Region):Region?=rosterBindings[old]?:matches(old).singleOrNull()
        val mapped=linkedMapOf<String,String>()
        if(edits.distinctBy{it.historical.key}.size!=edits.size)return null
        for(edit in edits){
            val target=match(edit.historical)?:return null
            if(!NexusComicReviewPolicy.validWording(edit.english))return null
            // Several exact revisions can independently carry the same
            // correction. Coalesce only identical wording after every
            // historical region independently matches the current one.
            val prior=mapped.put(target.key,edit.english)
            if(prior!=null&&prior!=edit.english)return null
        }
        return Binding(mapped,choices.maxByOrNull{it.event},edits.size,orders.size)
    }
}
