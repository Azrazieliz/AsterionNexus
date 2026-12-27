package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.sqrt

/** Engineering capacity objectives are not allocations or quality thresholds.
 * Each proposed specialist has an exact real parameter expression, a
 * separate first-training resource estimate and an independently admitted
 * native graph. Unbuilt branches are never counted as acquired intelligence. */
internal object NexusCapacityGrowthPlanner {
    data class Grant(val additionalStorageBytes:Long,val activeWorkspaceBytes:Long,val sliceWork:Long){
        init{require(additionalStorageBytes>0&&activeWorkspaceBytes>0&&sliceWork>0)}
    }
    data class Branch(
        val current:Long,val target:Long,val width:Int,val depth:Int,val newParameters:Long,
        val branchStorageWithMoments:Long,val reserveForRetainedAndCandidate:Long,
        val activationWorkspaceEstimate:Long,val operationEstimate:Long,val branchesToTarget:Long,
        val attentionHeads:Int=0,val attentionRank:Int=0,val hiddenRank:Int=0
    ){
        fun receipt()=JSONObject().put("schema","nexus.progressive-specialist-capacity/1")
            .put("currentDeclaredParameters",current).put("engineeringTarget",target)
            .put("nextActualNewParameters",newParameters).put("newWidth",width).put("newDepth",depth)
            .put("attentionHeads",attentionHeads).put("attentionRank",attentionRank).put("hiddenRank",hiddenRank)
            .put("newMasterAndMomentBytes",branchStorageWithMoments).put("trialStorageEstimate",reserveForRetainedAndCandidate)
            .put("activeActivationWorkspaceEstimate",activationWorkspaceEstimate).put("trainingOperationEstimate",operationEstimate)
            .put("similarlySizedIndependentBranchesToTargetEstimate",branchesToTarget)
            .put("targetIsNotAllocationOrCeiling",true).put("qualityVerified",false)
    }
    fun count(architecture:JSONObject):Long{
        val bank=architecture.getJSONObject("parameters")
        return bank.keys().asSequence().fold(0L){total,name->
            val row=bank.getJSONObject(name);val dims=row.getJSONArray("shape")
            val elements=(0 until dims.length()).fold(1L){n,i->Math.multiplyExact(n,dims.getLong(i).also{require(it>0)})}
            Math.addExact(total,elements)
        }
    }
    fun nextTarget(current:Long):Long{
        require(current>0)
        return longArrayOf(600_000_000L,1_500_000_000L,3_000_000_000L,5_000_000_000L,
            8_000_000_000L,12_000_000_000L,20_000_000_000L,35_000_000_000L,50_000_000_000L)
            .firstOrNull{it>current}?:Math.multiplyExact(current,2L)
    }
    /** Exact parameter equation for the native deepResidual graph, including
     * the base and each hidden normalization. No nominal dormant counters. */
    fun deepParameters(channels:Long,width:Long,depth:Long):Long{
        require(channels>0&&width>0&&depth>0)
        return Math.addExact(Math.addExact(channels,Math.multiplyExact(Math.multiplyExact(2L,channels),width)),
            Math.multiplyExact(depth-1,Math.addExact(Math.multiplyExact(width,width),width)))
    }
    /** Factorized attention uses independently learned Q/K/V and output
     * projections. Rank is a resource-sensitive default, not a capacity limit;
     * native plans can specify any positive legal rank. */
    fun attentionRank(width:Long,heads:Int):Long{
        require(width>0&&heads>0&&width%heads==0L)
        return maxOf(heads.toLong(),(width/4/heads)*heads)
    }
    private fun autoHeads(width:Int):Int{
        var a=width;var b=maxOf(1,width/128)
        while(b>0){val r=a%b;a=b;b=r}
        return a
    }
    fun compactHiddenRank(width:Long):Long{require(width>0);return maxOf(1L,width/8L)}
    fun nextContextual(current:Long,target:Long,channels:Long,positions:Long,baseDepth:Long,grant:Grant):Branch?{
        val basic=next(current,target,channels,positions,baseDepth,grant)?:return null
        val parameterBudget=minOf(grant.additionalStorageBytes/40,grant.sliceWork/Math.multiplyExact(positions,8L))
        val desired=(2.0*channels*sqrt(target.toDouble()/current).coerceAtLeast(2.0)).toLong().coerceAtLeast(channels)
        val widthBound=minOf((parameterBudget-channels)/Math.multiplyExact(2L,channels),grant.activeWorkspaceBytes/Math.multiplyExact(positions,32L),desired,Int.MAX_VALUE.toLong())
        val proposedWidth=maxOf(basic.width,widthBound.toInt())
        val desiredDepth=(baseDepth.toDouble()*sqrt(target.toDouble()/current).coerceAtLeast(2.0)).toLong().coerceIn(2L,Int.MAX_VALUE.toLong())
        fun candidate(compact:Boolean):Branch?{
            var width=proposedWidth
            while(width>0){
                val w=width.toLong();val heads=autoHeads(width)
                val rank=if(compact)maxOf(heads.toLong(),w/8/heads*heads)else attentionRank(w,heads)
                val hidden=if(compact)compactHiddenRank(w)else 0L
                val actual=runCatching{
                    val base=deepParameters(channels,w,1)
                    val ff=if(hidden>0)Math.multiplyExact(Math.multiplyExact(2L,w),hidden)else Math.multiplyExact(w,w)
                    val layer=Math.addExact(Math.addExact(ff,w),Math.multiplyExact(Math.multiplyExact(4L,w),rank))
                    val workPer=Math.multiplyExact(positions,8L)
                    val attentionWork=Math.multiplyExact(Math.multiplyExact(Math.multiplyExact(positions,positions),rank),8L)
                    val layerWork=Math.addExact(Math.multiplyExact(layer,workPer),attentionWork)
                    val params=grant.additionalStorageBytes/40
                    val depth=minOf(desiredDepth,1+(params-base)/layer,
                        1+(grant.sliceWork-Math.multiplyExact(base,workPer))/layerWork)
                    val activation=Math.multiplyExact(Math.multiplyExact(positions,Math.addExact(Math.addExact(w,rank),hidden)),32L)
                    if(base>params||depth<2||activation>grant.activeWorkspaceBytes)null else{
                        val added=Math.addExact(base,Math.multiplyExact(depth-1,layer))
                        val work=Math.addExact(Math.multiplyExact(base,workPer),Math.multiplyExact(depth-1,layerWork))
                        val left=target-current
                        Branch(current,target,width,depth.toInt(),added,Math.multiplyExact(added,20L),
                            Math.multiplyExact(added,40L),activation,work,left/added+if(left%added==0L)0 else 1,
                            heads,rank.toInt(),hidden.toInt())
                    }
                }.getOrNull()
                if(actual!=null)return actual
                width/=2
            }
            return null
        }
        val dense=candidate(false)
        if(dense!=null&&dense.width==proposedWidth&&dense.depth.toLong()==desiredDepth)return dense
        val compact=candidate(true)
        return if(dense==null)compact?:basic else if(compact!=null&&compact.width>=dense.width&&compact.depth>=dense.depth&&
            (compact.width>dense.width||compact.depth>dense.depth))compact else dense
    }
    /** Ordinary independently measured corrective work first tries a compact
     * neutral branch at the actual semantic feature width. This is an
     * experiment, not a model ceiling or a parameter-count milestone. A
     * later independent result may select another branch or explicit growth. */
    fun experiment(current:Long,channels:Long,positions:Long,contextual:Boolean,grant:Grant):Branch?{
        require(current>0&&channels>0&&positions>0)
        var width=minOf(channels,Int.MAX_VALUE.toLong()).toInt()
        while(width>0){
            val w=width.toLong();val heads=if(contextual)autoHeads(width)else 0
            val rank=if(contextual)maxOf(heads.toLong(),w/8/heads*heads)else 0L
            val hidden=if(contextual)compactHiddenRank(w)else 0L
            val actual=runCatching{
                val base=deepParameters(channels,w,1)
                val ff=if(hidden>0)Math.multiplyExact(Math.multiplyExact(2L,w),hidden)else Math.multiplyExact(w,w)
                val layer=Math.addExact(Math.addExact(ff,w),Math.multiplyExact(Math.multiplyExact(4L,w),rank))
                val added=Math.addExact(base,layer)
                val storage=Math.multiplyExact(added,40L)
                val activation=Math.multiplyExact(Math.multiplyExact(positions,Math.addExact(Math.addExact(w,rank),hidden)),32L)
                val work=Math.addExact(Math.multiplyExact(added,Math.multiplyExact(positions,8L)),
                    Math.multiplyExact(Math.multiplyExact(Math.multiplyExact(positions,positions),rank),8L))
                if(storage>grant.additionalStorageBytes||activation>grant.activeWorkspaceBytes||work>grant.sliceWork)null
                else Branch(current,Math.addExact(current,added),width,2,added,Math.multiplyExact(added,20L),storage,
                    activation,work,1,heads,rank.toInt(),hidden.toInt())
            }.getOrNull()
            if(actual!=null)return actual
            width/=2
        }
        return null
    }
    // Native admission will measure actual kernels; the estimates merely
    // choose a feasible initial proposal, not substitute for performance.
    fun next(current:Long,target:Long,channels:Long,positions:Long,baseDepth:Long,grant:Grant):Branch?{
        require(current>0&&target>current&&channels>0&&positions>0&&baseDepth>0)
        val workPerParameter=Math.multiplyExact(positions,8L)
        val activationPerWidth=Math.multiplyExact(positions,32L)
        // Retain the old usable state and room for the new independent
        // checkpoint, including f32 master + f64 first and second moments.
        // Milestone distance is not a resource ceiling. A model one
        // parameter short of a target must not become unable to expand.
        // Width/depth preferences still follow the engineering target.
        val parameterBudget=minOf(grant.additionalStorageBytes/40,grant.sliceWork/workPerParameter)
        if(parameterBudget<=channels)return null
        val widthBudget=minOf((parameterBudget-channels)/Math.multiplyExact(2L,channels),grant.activeWorkspaceBytes/activationPerWidth,Int.MAX_VALUE.toLong())
        if(widthBudget<=0)return null
        val expansion=sqrt(target.toDouble()/current).coerceAtLeast(2.0)
        val desiredWidth=(2.0*channels.toDouble()*expansion).toLong().coerceAtLeast(channels)
        // If possible use at least two genuinely hidden transformations,
        // preferring depth over an enormous one-step activation.
        val balanced=sqrt((parameterBudget/2).toDouble()).toLong().coerceAtLeast(1)
        val width=minOf(widthBudget,desiredWidth,balanced).coerceAtLeast(1)
        val base=deepParameters(channels,width,1)
        if(base>parameterBudget)return null
        val layer=Math.addExact(Math.multiplyExact(width,width),width)
        val depthBudget=1+(parameterBudget-base)/layer
        val desiredDepth=(baseDepth.toDouble()*expansion).toLong().coerceAtLeast(2)
        val depth=minOf(depthBudget,desiredDepth,Int.MAX_VALUE.toLong())
        val added=deepParameters(channels,width,depth)
        val left=target-current
        return Branch(current,target,width.toInt(),depth.toInt(),added,
            Math.multiplyExact(added,20L),Math.multiplyExact(added,40L),
            Math.multiplyExact(width,activationPerWidth),Math.multiplyExact(added,workPerParameter),
            left/added+if(left%added==0L)0 else 1)
    }
}
