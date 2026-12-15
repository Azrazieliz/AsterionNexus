package com.asterion.nexus

import android.os.CancellationSignal
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Check the whole reviewer sheet without rendering its full split/group
 * tree. Individual producer field limits remain operation-specific. The
 * estimate covers labels and indexes, never the size of the selected media.
 * Native structural admission and model grants remain independent. */
internal object NexusReviewIntake{
    private const val CONTROL=64L shl 20
    private const val PRESSURE="This case set needs more free phone memory. Close other work or use a smaller independent set."
    private fun headroom():Long{
        val vm=Runtime.getRuntime()
        return (vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())).coerceAtLeast(0L)
    }
    internal fun window(free:Long=headroom())=minOf(CONTROL,free.coerceAtLeast(0L)/24).toInt()

    /** Count exactly, rejecting invalid UTF-16 instead of silently signing
     * a replacement character. Neither encode a second sheet nor count
     * surrogate pairs as two independent symbols. */
    fun bytes(row:String,signal:CancellationSignal?=null):Long{
        var i=0
        var total=0L
        while(i<row.length){
            if(i%4096==0)signal?.throwIfCanceled()
            val ch=row[i++]
            total+=when{
                ch.code<128->1L
                ch.code<2048->2L
                ch.isHighSurrogate()->{
                    require(i<row.length&&row[i++].isLowSurrogate()){"Incomplete Unicode in a review label."}
                    4L
                }
                else->{require(!ch.isLowSurrogate()){"Incomplete Unicode in a review label."};3L}
            }
        }
        return total
    }

    internal fun check(bytes:Long,fields:Long,rows:Long,free:Long=headroom()){
        require(bytes>=0&&fields>=0&&rows>=0&&bytes<=CONTROL)
        val need=Math.addExact(Math.multiplyExact(24L,bytes),
            Math.addExact(Math.multiplyExact(128L,fields),Math.multiplyExact(2048L,rows)))
        require(need<=free){PRESSURE}
    }

    fun admit(text:String,signal:CancellationSignal?=null,memory:Long?=null,arms:Int=2,creatorStudies:Boolean=false){
        val free=headroom()
        val limit=window(free)
        require(text.length<=limit){PRESSURE}
        val size=bytes(text,signal)
        val fields=text.count{it=='\t'}.toLong()
        val rows=text.lineSequence().count{it.isNotBlank()}.toLong()
        check(size,fields,rows,free)
        if(memory!=null){
            require(arms==2||arms==4)
            // Count all labels and fields above. Seven Creator companions
            // travel inside the same observation, not seven more matrices.
            val observations=if(!creatorStudies)rows else text.lineSequence().count{
                signal?.throwIfCanceled()
                it.isNotBlank()&&it.split('\t',limit=5).getOrNull(3)?.trim() !in NexusCreatorReview.kinds
            }.toLong()
            require(observations<=memory/(2L*65536L*arms)){
                "These cases need more evaluator memory for the complete set of matched observations."
            }
        }
    }

    fun read(input:InputStream,signal:CancellationSignal):String{
        val maximum=window()
        val out=ByteArrayOutputStream()
        val block=ByteArray(65536)
        while(true){
            signal.throwIfCanceled()
            val n=input.read(block)
            if(n<0)break
            require(n>0){"Could not continue reading this case list."}
            require(n<=maximum-out.size()){PRESSURE}
            out.write(block,0,n)
        }
        NexusJournalWire.admit(out.size(),maximum,12)
        return NexusGenesisInput.exact(out.toByteArray(),maximum).removePrefix("\uFEFF").also{admit(it,signal)}
    }

    /** All joins and comparisons are off the UI thread. Freeze still
     * receives exactly the same normalized per-case text and ordering. */
    fun materialize(cases:List<NexusReviewDraft.Case>,signal:CancellationSignal):String{
        val length=cases.sumOf{it.row.length.toLong()}+(cases.size-1).coerceAtLeast(0)
        require(length<=window()){PRESSURE}
        return buildString(length.toInt()){
            cases.forEachIndexed{i,case->
                signal.throwIfCanceled()
                if(i!=0)append('\n')
                append(case.row)
            }
        }
    }

    fun matches(cases:List<NexusReviewDraft.Case>,text:String?,signal:CancellationSignal):Boolean{
        if(text==null)return false
        var offset=0
        for((i,case) in cases.withIndex()){
            signal.throwIfCanceled()
            if(i!=0&&text.getOrNull(offset++)!='\n')return false
            if(!text.regionMatches(offset,case.row,0,case.row.length))return false
            offset+=case.row.length
        }
        return offset==text.length
    }
    /** Informational only. Do not use these projections for admission,
     * actual statistical allocation or acceptance. */
    suspend fun coverage(lines:Sequence<String>,profile:String,whole:Boolean):String?{
        val groups=linkedMapOf<String,MutableSet<String>>()
        val targets=mutableSetOf<Pair<String,String>>()
        val linked=mutableMapOf<Pair<String,String>,MutableSet<String>>()
        val whitespace=Regex("\\s+")
        val scope=currentCoroutineContext()
        for(line in lines){
            scope.ensureActive()
            if(line.isBlank())continue
            val parts=line.split('\t',limit=13)
            if(profile=="E09"&&whole){
                val kind=parts.getOrNull(3)?.trim().orEmpty()
                if(kind in NexusCreatorReview.kinds){
                    val target=parts.first().trim() to parts.getOrNull(4)?.trim().orEmpty()
                    if(!linked.getOrPut(target){mutableSetOf()}.add(kind))return "Duplicate "+kind+" check for "+target.second
                    continue
                }
                if(kind in NexusCreatorReview.conditions)targets.add(parts.first().trim() to parts.getOrNull(7)?.trim().orEmpty())
            }
            val condition=when(profile){
                "E01","E02"->if(whole)when(parts.size){5->NexusVisualReview.create;8->NexusVisualReview.edit;else->"check row"}else "independent-family"
                "E07"->when{
                    !whole->"independent-family"
                    parts.size>12->NexusWritingConsequences.CONDITION
                    parts.getOrNull(5)?.trim()==NexusWritingContinuity.ACTION->NexusWritingContinuity.CONDITION
                    parts.getOrNull(5)?.trim()=="keep"->NexusWritingReview.report
                    else->NexusWritingReview.revision
                }
                "E04"->if(whole)runCatching{NexusAnimationReview.condition(NexusAnimationReview.shots(parts[2].trim(),parts[4].trim()).size,parts[4].trim().startsWith(NexusAnimationReview.PAIR_PREFIX))}
                    .getOrDefault("invalid shot controls") else if(parts.getOrNull(3)?.trim()?.startsWith("path ")==true)"tracked-sequence" else "total-travel"
                "E08"->if(whole)parts.getOrNull(3)?.trim()?.takeIf{it in NexusIdentificationReview.all}?:"check row" else when{
                    parts.getOrNull(2)?.trim()=="absent"->"absent-object"
                    parts.getOrNull(2)?.trim()?.startsWith("mask ")==true->"foreground-mask"
                    else->"rectangle"
                }
                "E05"->if(whole)runCatching{NexusSoundReview.plan(parts[3].trim(),parts[4].trim()).condition}
                    .getOrDefault("invalid sound schedule") else "families"
                "E06"->runCatching{
                    val pause=if(whole&&parts.size==13)parts[10].trim().split(whitespace)[2].toInt() else null
                    NexusVoiceReview.condition(whole&&parts.getOrNull(3).isNullOrBlank(),!parts.getOrNull(if(whole)4 else 3).isNullOrBlank(),pause)
                }.getOrDefault("check phrase controls")
                "E09"->parts.getOrNull(if(whole)3 else 2)?.trim()?.takeIf{if(whole)it in NexusCreatorReview.conditions else it.matches(Regex("K0[1-7]"))}?:"check row"
                else->"families"
            }
            val family=parts.first().trim()
            if(family.isBlank()||family.length>254)return "Check the family names in the private case list."
            groups.getOrPut(condition){mutableSetOf()}.add(family.lowercase().replace(whitespace," "))
        }
        val companions=if(linked.isEmpty())"" else{
            if(linked.keys.any{it !in targets})return "Match each proposal to its composition family and exact target filename."
            val completed=targets.count{linked[it]?.size==NexusCreatorReview.kinds.size}
            " · "+completed+"/"+targets.size+" studies have all seven proposal checks. These add no independent families."
        }
        if(groups.isEmpty())return null
        val counts=groups.mapValues{it.value.size}.toMutableMap()
        if(profile in setOf("E01","E02")&&whole)NexusVisualReview.conditions.forEach{counts.putIfAbsent(it,0)}
        if(profile=="E09"&&whole)NexusCreatorReview.conditions.forEach{counts.putIfAbsent(it,0)}
        if(profile=="E08"&&whole){
            val expanded=NexusIdentificationReview.empty in counts||NexusIdentificationReview.mixed in counts
            val required=if(counts.keys.any{it in NexusIdentificationReview.spatial}){
                if(counts.keys.any{it !in NexusIdentificationReview.spatial})return "Keep roster-free spatial cases separate from Character comparisons."
                NexusIdentificationReview.spatial
            }else if(expanded)NexusIdentificationReview.extended else NexusIdentificationReview.conditions
            required.forEach{counts.putIfAbsent(it,0)}
        }
        if(profile=="E07"&&whole){
            listOf(NexusWritingReview.report,NexusWritingReview.revision).forEach{counts.putIfAbsent(it,0)}
            if(NexusWritingContinuity.CONDITION in counts)counts.putIfAbsent(NexusWritingConsequences.CONDITION,0)
        }
        if(profile=="E04"&&whole)NexusAnimationReview.conditions.forEach{counts.putIfAbsent(it,0)}
        if(profile=="E05"&&whole){
            val all=counts.keys.any{it in NexusSoundReview.additional}
            (if(all)NexusSoundReview.extended else NexusSoundReview.conditions).forEach{counts.putIfAbsent(it,0)}
        }
        if(profile=="E06"){
            counts.putIfAbsent("speech",0)
            counts.putIfAbsent("singing",0)
            if(whole)counts.putIfAbsent("automatic-speech",0)
            if(whole&&counts.keys.any{it in NexusVoiceReview.additional})NexusVoiceReview.additional.forEach{counts.putIfAbsent(it,0)}
        }
        val least=counts.values.minOrNull()?:0
        return (if(least==0)"Missing "+counts.filterValues{it==0}.keys.joinToString()+" cases" else{
            val lower=0.01+kotlin.math.sqrt(2.0*kotlin.math.ln(80.0*counts.size)/least)
            counts.entries.joinToString{it.key+": "+it.value}+" · first-trial gain needed in the smallest group: at least "+
                String.format(java.util.Locale.ROOT,"%.3f",lower)+". Later trials require more."
        })+companions
    }
}
