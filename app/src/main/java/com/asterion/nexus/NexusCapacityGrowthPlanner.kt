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
        val activationWorkspaceEstimate:Long,val operationEstimate:Long,val branchesToTarget:Long
    ){
        fun receipt()=JSONObject().put("schema","nexus.progressive-specialist-capacity/1")
            .put("currentDeclaredParameters",current).put("engineeringTarget",target)
            .put("nextActualNewParameters",newParameters).put("newWidth",width).put("newDepth",depth)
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
    // Native admission will measure actual kernels; the estimates merely
    // choose a feasible initial proposal, not substitute for performance.
    fun next(current:Long,target:Long,channels:Long,positions:Long,baseDepth:Long,grant:Grant):Branch?{
        require(current>0&&target>current&&channels>0&&positions>0&&baseDepth>0)
        val workPerParameter=Math.multiplyExact(positions,8L)
        val activationPerWidth=Math.multiplyExact(positions,32L)
        // Retain the old usable state and room for the new independent
        // checkpoint, including f32 master + f64 first and second moments.
        val parameterBudget=minOf(target-current,grant.additionalStorageBytes/40,grant.sliceWork/workPerParameter)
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
