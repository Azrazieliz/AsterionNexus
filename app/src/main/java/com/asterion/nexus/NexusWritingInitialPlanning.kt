package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** First-use enrollment only. Resource selection is derived from the exact
 * admitted source graph and acquisition schedule, not a prescribed parameter
 * target or mandatory tiny Writer. Final native admission and per-slice
 * measured work remain authoritative; an estimate is not acquired ability. */
internal object NexusWritingInitialPlanning {
    data class SourceEstimate(val graph:NexusWritingGraphProfiles,val storage:Long,val working:Long,
                              val minimumDenseSliceWork:Long)
    private fun shape(row:JSONObject):List<Long>{
        val a=row.getJSONArray("shape");return List(a.length()){a.getLong(it).also{n->require(n>0)}}
    }
    private fun extent(dims:List<Long>)=dims.fold(1L){a,b->Math.multiplyExact(a,b)}
    private fun denseStage(graph:JSONObject):Long{
        val values=linkedMapOf<String,List<Long>>()
        for(kind in listOf("inputs","parameters")){
            val rows=graph.getJSONObject(kind);for(key in rows.keys())values[key]=shape(rows.getJSONObject(key))
        }
        val nodes=graph.getJSONArray("nodes");var work=0L
        for(i in 0 until nodes.length()){
            val node=nodes.getJSONObject(i);val out=shape(node);val op=node.getString("op")
            val args=node.getJSONArray("inputs")
            if(op=="linear"||op=="batch_matmul"){
                val a=checkNotNull(values[args.getString(0)]);val b=checkNotNull(values[args.getString(1)])
                val inner=if(op=="linear")b.last() else a.last()
                // The actual native paged gradient path charges two units
                // per multiply/accumulate in forward and six in adjoint.
                // Excludes optimizer scans, attention, pointwise and I/O:
                // this is a dense arithmetic floor, not a whole-slice quote.
                work=Math.addExact(work,Math.multiplyExact(8L,Math.multiplyExact(extent(out),inner)))
            }
            values[node.getString("id")]=out
        }
        return work
    }
    fun estimate(graph:NexusWritingGraphProfiles,actualExtent:Int,slice:Int,raw:ByteArray):SourceEstimate{
        require(slice>0&&raw.size==graph.fullBytes&&NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(raw))==graph.fullSha)
        val template=JSONObject(String(raw,Charsets.UTF_8));val architecture=template.getJSONObject("architecture")
        NexusWritingCourseShape.adapt(architecture,actualExtent)
        val programs=architecture.getJSONObject("programs");val stages=template.getJSONArray("stages")
        val costs=List(stages.length()){i->val stage=stages.getJSONObject(i)
            denseStage(programs.getJSONObject(stage.getString("entry"))) to stage.getInt("weight").also{require(it>0)}}
        val schedule=costs.flatMap{(cost,count)->List(count){cost}}
        require(schedule.isNotEmpty())
        // Native selects each stage cyclically by exact signed step ordinal.
        // Account for any complete slice start, preserving old frozen jobs.
        var maximum=0L
        for(start in schedule.indices){
            var amount=0L
            repeat(slice){i->amount=Math.addExact(amount,schedule[(start+i)%schedule.size])}
            maximum=maxOf(maximum,amount)
        }
        return SourceEstimate(graph,graph.storageEstimate,graph.pagedWorkingEstimate,maximum)
    }
    fun choose(storage:Long,working:Long,sliceWork:Long,actualExtent:Int,slice:Int,
               asset:(NexusWritingGraphProfiles)->ByteArray):SourceEstimate?{
        require(storage>=0&&working>=0&&sliceWork>=0)
        for(graph in NexusWritingGraphProfiles.entries.asReversed()){
            // Topology admission itself allocates verified graph lineage and
            // page metadata, independently of numerical parameter storage.
            if(graph.storageEstimate>storage||graph.pagedWorkingEstimate>working)continue
            val estimate=estimate(graph,actualExtent,slice,asset(graph))
            if(estimate.minimumDenseSliceWork<=sliceWork)return estimate
        }
        return null
    }
}
