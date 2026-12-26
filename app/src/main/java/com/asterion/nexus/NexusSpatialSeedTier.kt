package com.asterion.nexus

import org.json.JSONObject

/** Choose a direct fresh source topology, not a series of intermediate
 * acquisition runs. Existing signed source records never use this chooser.
 * Storage reflects current native f32 masters plus two f64 Adam slots
 * (20 B/parameter), and independent full retained and rollback banks.
 * Selective/reversible physical reuse may lower this only after qualification.
 * All source construction, learning and promotion need their own real grants. */
internal object NexusSpatialSeedTier{
    private const val MIB=1024L*1024L
    data class Source(val key:String,val parameters:Long,val sourceMemory:Long){
        val denseStateBytes get()=Math.multiplyExact(parameters,20)
        val retainedRollbackBytes get()=Math.multiplyExact(denseStateBytes,2)
    }
    fun options(profile:String):List<Source> = when(profile){
        "E03"->listOf(Source("large",3_864_586_808L,512*MIB),Source("professional",627_367_224L,256*MIB))
        "E04"->listOf(Source("large",4_944_963_605L,128*MIB),Source("professional",803_216_405L,128*MIB))
        else->error("Unsupported native spatial source profile")
    }
    fun choose(profile:String,sourceMemory:Long,storage:Long):Source=
        options(profile).firstOrNull{sourceMemory>=it.sourceMemory&&storage>=it.retainedRollbackBytes}
            ?:error("A direct "+profile+" source requires available source-construction memory and at least "+
                options(profile).last().retainedRollbackBytes+" bytes for its complete retained and rollback native master and Adam banks. No intermediate model was selected.")
    fun verify(profile:String,expected:String,marker:JSONObject){
        if(expected=="legacy"){
            require(!marker.has("sourceTier"));return
        }
        val tier=marker.getJSONObject("sourceTier")
        val selected=options(profile).single{it.key==expected}
        require(tier.getString("id")==selected.key&&tier.getLong("declaredTrainableParameters")==selected.parameters&&
            tier.getLong("physicalBytesForFullRetainedAndRollbackBanks")==selected.retainedRollbackBytes&&
            tier.getString("state")=="unacquired-native-source"&&!tier.getBoolean("learnedQualityEstablished"))
    }
}
