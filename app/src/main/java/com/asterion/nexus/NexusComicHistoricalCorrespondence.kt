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
        fun match(old:Region):Region?{
            val exact=current.filter{it.key==old.key&&it.source==old.source&&it.bounds==old.bounds}
            if(exact.size==1)return exact.single()
            return current.filter{sameWording(it.source,old.source)&&overlaps(old.bounds,it.bounds)}.singleOrNull()
        }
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
        val choices=orders.map{(event,old)->
            if(event<=0L||old.size!=current.size||old.size<2||old.distinctBy{it.dialogue}.size!=old.size)return null
            val keys=old.map{match(it)?.dialogue?:return null}
            if(keys.distinct().size!=keys.size||keys.toSet()!=current.map{it.dialogue}.toSet())return null
            NexusComicDialogue.Choice(event,keys)
        }
        if(choices.map{it.keys}.distinct().size>1)return null
        return Binding(mapped,choices.maxByOrNull{it.event},edits.size,orders.size)
    }
}
