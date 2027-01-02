package com.asterion.nexus

import android.content.Context
import org.json.JSONObject

/** Ordinary verified Library sound can teach the same acoustic/codec
 * representation as the production-capable studio Voice family. This
 * exact existing graph is still a component, not a transcript, identity
 * or complete vocal-performance edition. Its separate incremental parent
 * never overwrites an incompatible compact component. */
internal object NexusVoiceLibraryFoundation {
    const val STUDIO="studio-spectral-acoustic/1"
    const val STUDIO_FRAMES=8194L // two complete 4096-frame windows and two history samples
    const val COMPACT_FRAMES=32L // exact existing compact capture envelope
    private const val ASSET="asterion/voice-studio-spectral-lab.json"
    private const val SHA="698d63239a176a6ed7a1afb7c2133659ac3d3664471d16161e83dd9c4616c36f"
    fun template(c:Context):JSONObject{
        val raw=c.assets.open(ASSET).use{it.readBytes()}
        require(raw.size==474967&&NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==SHA)
        return JSONObject(raw.toString(Charsets.UTF_8))
    }
    /** Private native acquisition charges both live immutable storage and
     * cumulative outputs against the same signed storage grant. A two-bank
     * Adam reserve alone is insufficient for a four-step studio slice.
     * Count actual graph extents rather than assumed parameter targets.
     *
     * This is a conservative planning envelope: no cross-step span reuse,
     * complete f32 forward records, f64 reverse records, one additional
     * full dirty-adjoint spill pass, and the maximum retained sample wire
     * roster. Repeated dirty-page eviction may still cost more; the native
     * write meter, live storage and work checks remain authoritative. */
    data class StoragePlan(val masterValues:Long,val trainableValues:Long,val forwardValues:Long,
                           val reverseValues:Long,val objectiveValues:Long,val aliasMergeValues:Long,
                           val parameterBankBytes:Long,val optimizerSliceBytes:Long,
                           val immutableSliceBytes:Long,val spillPassBytes:Long,
                           val sampleWireBytes:Long,val minimumGrant:Long)

    fun storagePlan(template:JSONObject):StoragePlan=
        storagePlan(template,NexusCreatorCurriculum.CHECKPOINT.toLong(),NexusCreatorCurriculum.STEPS.toLong())

    private fun storagePlan(template:JSONObject,slice:Long,sampleCount:Long):StoragePlan{
        require(slice>0L&&sampleCount>0L)
        val architecture=template.getJSONObject("architecture")
        val declarations=architecture.getJSONObject("parameters")
        val program=architecture.getJSONObject("programs").getJSONObject("voice.waveform-continuation")
        val stages=template.getJSONArray("stages")
        require(stages.length()==1&&stages.getJSONObject(0).getString("entry")=="voice.waveform-continuation")
        val stage=stages.getJSONObject(0)
        fun extent(value:JSONObject):Long{
            val shape=value.getJSONArray("shape");var n=1L
            for(i in 0 until shape.length())n=Math.multiplyExact(n,shape.getLong(i).also{require(it>0L)})
            return n
        }
        fun scale(n:Long,width:Long)=Math.multiplyExact(n,width)
        fun add(values:Iterable<Long>)=values.fold(0L,Math::addExact)
        var masters=0L;var trainable=0L
        for(key in declarations.keys()){
            val descriptor=declarations.getJSONObject(key);require(descriptor.getString("dtype")=="f32le")
            val n=extent(descriptor);masters=Math.addExact(masters,n)
            if(descriptor.getBoolean("trainable"))trainable=Math.addExact(trainable,n)
        }
        val inputs=program.getJSONObject("inputs");val parameters=program.getJSONObject("parameters")
        val edges=linkedMapOf<String,Long>();val aliases=linkedMapOf<String,Int>()
        val declarationNames=declarations.keys().asSequence().associateBy{it.removePrefix("parameter/")}
        for(key in parameters.keys()){
            val descriptor=parameters.getJSONObject(key);val owned=descriptor.getString("owned_name")
            val declaration=declarations.getJSONObject(checkNotNull(declarationNames[owned]))
            require(extent(descriptor)==extent(declaration))
            require(edges.put(key,extent(descriptor))==null)
            aliases[owned]=Math.addExact(aliases[owned]?:0,1)
        }
        var forward=0L;var reverse=0L
        for(key in inputs.keys()){
            val n=extent(inputs.getJSONObject(key));require(edges.put(key,n)==null)
            forward=Math.addExact(forward,n)
        }
        val nodes=program.getJSONArray("nodes")
        for(i in 0 until nodes.length()){
            val node=nodes.getJSONObject(i);val op=node.getString("op");val arguments=node.getJSONArray("inputs")
            val n=extent(node);forward=Math.addExact(forward,n)
            require(edges.put(node.getString("id"),n)==null)
            // Same discrete-input exclusions and per-node distinct operand
            // grouping as owned_training_streamed.rs reverse traversal.
            if(op !in setOf("constant","position_grid","not_equal","threshold_mask")){
                val distinct=linkedSetOf<String>()
                for(j in 0 until arguments.length())if(!(op=="embedding"&&j==0)&&!(op=="attention"&&j==3))
                    distinct.add(arguments.getString(j))
                reverse=Math.addExact(reverse,add(distinct.map{checkNotNull(edges[it])}))
            }
        }
        val outputs=program.getJSONObject("outputs");val objectives=stage.getJSONArray("objectives")
        val observed=add((0 until objectives.length()).map{
            checkNotNull(edges[outputs.getString(objectives.getJSONObject(it).getString("output"))])
        })
        val merges=add(aliases.map{(name,uses)->
            scale(extent(declarations.getJSONObject(checkNotNull(declarationNames[name]))),(uses-1).toLong())
        })
        // f32 master + f64 first and second moment; frozen parameters only
        // need their master. Conservatively allow every declared trainable
        // slot to update once in every actual checkpoint step.
        val bank=add(listOf(scale(masters,4),scale(trainable,16)))
        val optimizer=scale(scale(trainable,20),slice)
        val observations=add(listOf(scale(forward,4),scale(reverse,8),scale(observed,12),scale(merges,8)))
        val immutable=add(listOf(bank,optimizer,scale(observations,slice)))
        // Paged adjoints also use the output I/O meter. Count one full
        // f64 spill of each potential reverse record, without assuming
        // perfect cache reuse or silently changing the signed grant.
        val spill=scale(scale(reverse,8),slice)
        val sampleWire=scale(sampleCount,NexusJournalWire.SAMPLE.toLong())
        val minimum=maxOf(scale(bank,2),add(listOf(immutable,spill,sampleWire)))
        return StoragePlan(masters,trainable,forward,reverse,observed,merges,bank,optimizer,immutable,spill,sampleWire,minimum)
    }

    fun minimumStorage(template:JSONObject):Long=storagePlan(template).minimumGrant

    fun minimumStorageForRequest(request:JSONObject):Long{
        require(NexusSymbolicRequest.studioVoiceComponent(request))
        val proposal=request.getJSONObject("proposal");val acquisition=proposal.getJSONObject("acquisition")
        val template=JSONObject().put("architecture",proposal.getJSONObject("architecture")).put("stages",acquisition.getJSONArray("stages"))
        return storagePlan(template,acquisition.getLong("checkpoint_every"),request.getJSONArray("samples").length().toLong()).minimumGrant
    }
}
