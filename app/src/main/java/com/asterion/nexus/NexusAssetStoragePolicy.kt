package com.asterion.nexus

internal object NexusAssetStoragePolicy {
    fun comprehensive(marginalBytes:Long,typicalRetainedWorkBytes:Long?,works:Int,availableWorkspaceBytes:Long):Boolean{
        require(marginalBytes>=0&&works>=0&&availableWorkspaceBytes>=0)
        if(marginalBytes==0L)return true
        // Actual package costs reflect an established operational scale.
        // Staging is a temporary resource signal, not invented cloud quota.
        return if(typicalRetainedWorkBytes!=null&&typicalRetainedWorkBytes>0)
            marginalBytes<=typicalRetainedWorkBytes
        else works==1&&marginalBytes<=availableWorkspaceBytes
    }
}
