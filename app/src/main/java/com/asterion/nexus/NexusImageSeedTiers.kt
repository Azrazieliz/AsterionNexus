package com.asterion.nexus

// Generated from exact owned source-only image graphs by generate_image_training_seed.py.
// These are source selection estimates, never trained capacity or runtime guarantees.
internal object NexusImageSeedTiers {
    data class Tier(val id:String,val declaredParameters:Long,val storeBytes:Long,val workspaceBytes:Long,val work:Long)
    private val catalog=listOf(
        "E01" to Tier("wide",635894293L,25435771720L,134217728L,5209246048256L),
        "E02" to Tier("wide",745879573L,29835182920L,134217728L,6110245462016L),
        "E01" to Tier("deep",1923745429L,76949817160L,169869312L,15759322554368L),
        "E02" to Tier("deep",1961939733L,78477589320L,209715200L,16072210292736L)
    )
    fun select(profile:String,memoryBytes:Long,storeBytes:Long,work:Long):String {
        require(profile in setOf("E01","E02")&&memoryBytes>0L&&storeBytes>0L&&work>0L)
        return catalog.asSequence().filter{it.first==profile}.map{it.second}
            .filter{it.storeBytes<=storeBytes&&it.workspaceBytes<=memoryBytes&&it.work<=work}
            .maxByOrNull{it.declaredParameters}?.id?:"historic"
    }
}
