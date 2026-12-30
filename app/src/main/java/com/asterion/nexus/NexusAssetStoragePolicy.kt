package com.asterion.nexus

internal object NexusAssetStoragePolicy {
    fun comprehensive(marginalBytes:Long,typicalRetainedWorkBytes:Long?,explicitlyRetainedBytes:Long,availableWorkspaceBytes:Long):Boolean{
        require(marginalBytes>=0&&explicitlyRetainedBytes>=0&&availableWorkspaceBytes>=0)
        if(marginalBytes==0L)return true
        // Actual owner-selected retained assets provide a growing scale
        // reference, not a population-wide percentage or fixed work quota.
        // Before evidence exists, real temporary workspace allows modest
        // inventories to bootstrap. It is not asserted as a cloud quota.
        val measured=maxOf(typicalRetainedWorkBytes?:0L,explicitlyRetainedBytes)
        val conservative=if(measured>0)measured else availableWorkspaceBytes
        return marginalBytes<=conservative
    }
}
