package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/**
 * An owner-requested, read-only sizing pass, never an admission. A signed
 * tensor's logical weight bytes are distinct from native moment storage and
 * the RAM needed for one working window. The assembler, not this estimate,
 * owns the final identity, graph, resource checks and independent readback.
 */
internal object NexusEditionEstimate {
    private const val MIB=1L shl 20
    data class Tensors(val weights:Long,val pages:Long,val largest:Long,val metadata:Long) {
        operator fun plus(other:Tensors)=Tensors(Math.addExact(weights,other.weights),
            Math.addExact(pages,other.pages),maxOf(largest,other.largest),Math.addExact(metadata,other.metadata))
    }
    data class Basis(val profile:String,val checkpoint:String,val parent:String?,val resolver:String?) {
        fun checkSource(role:String,digest:String,writing:String?){
            require(role==profile&&digest==checkpoint&&writing==resolver){"The learned state or Writing dependency changed. Estimate again."}
        }
        fun checkParent(active:String?){
            require(parent==active){"The retained edition changed. Estimate again."}
        }
    }
    data class Suggestion(val basis:Basis,val limits:NexusPhoneBudget.Edition,val measured:Tensors,
                          val parentBytes:Long,val available:Long)

    fun measure(progress:JSONObject,requestBytes:Int,progressBytes:Int,check:()->Unit):Tensors {
        require(requestBytes>0&&progressBytes>0)
        val rows=progress.getJSONObject("checkpoint").getJSONObject("parameters")
        val digests=progress.getJSONObject("tensorSha256")
        require(rows.length()>0&&rows.length()==digests.length())
        var bytes=0L;var pages=0L;var largest=0L
        for(name in rows.keys()){
            check()
            val tensor=rows.getJSONObject(name).getJSONObject("tensor")
            require(tensor.getString("dtype")=="f32le"&&
                NexusGenesisInput.hash(tensor.getString("sha256"))==digests.getString(name))
            val shape=tensor.getJSONArray("shape")
            var expected=4L
            for(i in 0 until shape.length()){
                val dimension=shape.getLong(i)
                require(dimension>0)
                expected=Math.multiplyExact(expected,dimension)
            }
            val total=NexusNativeTaskOptions.positiveInteger(tensor,"bytes")
            require(total==expected)
            val spans=tensor.getJSONArray("nativeSpans")
            require(spans.length()>0)
            var actual=0L
            for(i in 0 until spans.length()){
                check()
                val span=spans.getJSONObject(i)
                val n=NexusNativeTaskOptions.positiveInteger(span,"bytes")
                NexusGenesisInput.hash(span.getString("sha256"))
                NexusGenesisInput.hash(span.getString("nativeDigest"))
                actual=Math.addExact(actual,n)
                require(actual<=total)
                largest=maxOf(largest,n)
            }
            require(actual==total){"Signed tensor spans do not cover the declared extent"}
            pages=Math.addExact(pages,spans.length().toLong())
            bytes=Math.addExact(bytes,total)
        }
        return Tensors(bytes,pages,largest,requestBytes.toLong()+progressBytes)
    }

    private fun roundUp(n:Long):Long=Math.multiplyExact(Math.addExact(n,MIB-1)/MIB,MIB)
    internal fun suggest(t:Tensors,parent:Long,plan:Long,resident:Long,spendable:Long):NexusPhoneBudget.Edition {
        require(t.weights>0&&t.pages>0&&t.largest in 1..t.weights&&t.metadata>0&&parent>=0&&plan>0)
        // Preserve room for the tensor descriptors and signed plan, and
        // separate source and candidate indexes. This is a proposal: exact
        // source and writer occupancy are checked live and never truncated.
        val records=Math.addExact(plan,Math.multiplyExact(2L,t.metadata))
        val source=roundUp(maxOf(NexusCreatorSpans.MIN_BYTES,Math.addExact(t.weights,records)))
        val candidate=roundUp(Math.addExact(Math.addExact(parent,source),records))
        require(candidate<spendable){"The candidate alone needs about ${candidate/MIB} MiB beyond the phone reserve. Free space and estimate again."}
        // Budget the live parser and page working sets, not the model or
        // parent's logical size. Leave a quarter of unclaimed native space
        // outside this proposal for concurrent activity and revalidation.
        if(resident<NexusCreatorSpans.MIN_BYTES)throw NexusResidentBudget.MemoryPressure()
        val nativeRoom=(resident-resident/4)/MIB*MIB
        if(nativeRoom<NexusCreatorSpans.MIN_BYTES)throw NexusResidentBudget.MemoryPressure()
        val working=Math.addExact(Math.multiplyExact(4L,plan),
            Math.addExact(Math.multiplyExact(8L,t.metadata),Math.multiplyExact(16L,t.largest)))
        val defaults=NexusPhoneBudget.Edition(source,candidate)
        val memory=minOf(nativeRoom,roundUp(maxOf(defaults.memory,working)))
        return defaults.copy(memory=memory,work=defaults.workCeiling)
    }

    /** An automatic, newly issued local edition has two distinct demands:
     * preparation of the signed package and subsequent creative operation.
     * Keep the measured source/parent requirement and derive headroom from
     * the live volume rather than giving every new producer the historic
     * 1-billion-work / 256-MiB-output opening. Existing explicit grants
     * and installed editions never pass through this function. */
    internal fun automaticCreationLimits(measured:NexusPhoneBudget.Edition,spendable:Long):NexusPhoneBudget.Edition{
        val available=NexusPhoneBudget.automaticStudyMaximumFrom(spendable)
        require(measured.peak<=available){"Not enough available storage for the measured edition and recovery reserve"}
        val margin=available-measured.peak
        val candidate=Math.addExact(measured.candidate,margin/4)
        val remaining=available-Math.addExact(measured.source,candidate)
        val ordinary=NexusPhoneBudget.Edition(measured.source,candidate,memory=measured.memory,
            output=maxOf(NexusCreatorSpans.MIN_BYTES,remaining/2),
            scratch=maxOf(NexusCreatorSpans.MIN_BYTES,remaining/4))
        return ordinary.copy(work=ordinary.workCeiling)
    }

    /** Called under the same per-role learning lease as preparation. The
     * sorted job leases prevent an E07 handoff racing this measurement. */
    fun inspect(c:Context,profile:String,checkpoint:String,signal:CancellationSignal):Suggestion {
        val integrated=NexusIntegratedExecutables
        val target=checkNotNull(integrated.acquisition(c,profile))
        require(target.getBoolean("complete")&&target.getString("checkpointSha256")==checkpoint)
        val writing=NexusIntegratedLearning.writingFor(c,profile)
        if(NexusIntegratedLearning.requiresRetainedWriting(c,profile))checkNotNull(writing){"Finish learning in Writing before estimating this pair."}
        val jobs=listOfNotNull(target.getString("job"),writing?.getString("job")).distinct().sorted()
        fun leased(i:Int):Suggestion{
            signal.throwIfCanceled()
            if(i<jobs.size)return NexusCreatorDrafts(c,jobs[i]).exclusive{leased(i+1)}
            return NexusPhoneBudget.exclusive(c,signal){
                var tensors=NexusCreatorTraining.editionFootprint(c,profile,target,signal)
                if(writing!=null)tensors+=NexusCreatorTraining.editionFootprint(c,"E07",writing,signal)
                val head=integrated.preparationHead(c,profile)
                val parent=head?.takeIf{it.namespace==integrated.identity(c,profile)}?.bytes?:0L
                val basis=Basis(profile,checkpoint,head?.sha,writing?.getString("checkpointSha256"))
                val available=NexusPhoneBudget.spendable(c.noBackupFilesDir)
                val limits=suggest(tensors,parent,NexusJournalWire.plan.toLong(),NexusResidentBudget.unclaimed(c),available)
                NexusPhoneBudget.ready(c,signal)
                Suggestion(basis,limits,tensors,parent,available)
            }
        }
        return leased(0)
    }
}
