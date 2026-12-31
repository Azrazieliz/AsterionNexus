package com.asterion.nexus

internal object NexusAssetStoragePolicy {
    fun comprehensive(marginalBytes:Long,typicalRetainedWorkBytes:Long?,explicitlyRetainedBytes:Long,availableWorkspaceBytes:Long):Boolean{
        require(marginalBytes>=0&&explicitlyRetainedBytes>=0&&availableWorkspaceBytes>=0)
        if(marginalBytes==0L)return true
        // Actual owner-selected retained assets provide a growing scale
        // reference, not a population-wide percentage or fixed work quota.
        // Workspace is a staging condition, never a cloud acquisition
        // grant. Use actual acquired-work scale (or explicit retained
        // selection history when a median is unavailable).
        val measured=typicalRetainedWorkBytes?.takeIf{it>0L}?:explicitlyRetainedBytes
        return measured>0L&&marginalBytes<=measured
    }
}
