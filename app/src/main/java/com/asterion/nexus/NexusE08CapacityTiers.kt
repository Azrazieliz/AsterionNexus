package com.asterion.nexus

/** Generated exact paired E08 source templates. Estimates are physical
 * planning inputs, never a quality claim or allocation of the whole graph. */
internal object NexusE08CapacityTiers {
    data class Tier(val id:String,val full:String,val raw:String,val fullSha:String,val rawSha:String,val fullBytes:Int,val rawBytes:Int,
        val fullParameters:Long,val rawParameters:Long,val storeBytes:Long,val workspaceBytes:Long,
        val residentWorkspaceBytes:Long,val work:Long)
    val tiers=listOf(
        Tier("historic","recognition-graphs-v2.json","recognition-library-graphs-v1.json","bd84af8ade9bfcc3baf6bf62e6c7ab6940af54928794d890866c352d4279b568","4c2cea31b07b8d4f67f2ab98e1b503b1f72e4e487dc2e7076e16fb4eedd639b6",283355,13260,101287L,19901L,4051480L,33554432L,33554432L,127390144L),
        Tier("wide","recognition-graphs-wide-v1.json","recognition-library-graphs-wide-v1.json","686072da693054a6878944decaf92f5b9745adb43c742d1a3a9d97ef0e7b0db8","aeae50cf382e6e3dd911ab59a996d80556057614919453ee1361848c572e16c7",407093,24132,36158351L,31524485L,1446334040L,266338304L,301989888L,15095495104L),
        Tier("deep","recognition-graphs-deep-v1.json","recognition-library-graphs-deep-v1.json","1e42366f933c6eb67fbe6a0c4461c3a303929ab2e73cbd35c90a72c92418026c","a4ef4368d7400f855350bef15cb7b31fe0cb44b45baab987afa5da0f2a2576a1",585744,24159,151949071L,126061829L,6077962840L,422576128L,1207959552L,67034014144L),
        Tier("massive","recognition-graphs-massive-v1.json","recognition-library-graphs-massive-v1.json","0a310881a4d344ed343f32b43d1a25a9600bba633976f32fca61211791f04aca","f81ea8ce04bc3925a25e89f702dfeeaae91cc4ad709d7ee520263d2449d48ac9",772416,24237,729576463L,592527365L,29183058520L,614465536L,4831838208L,376651811264L),
        Tier("frontier","recognition-graphs-frontier-v1.json","recognition-library-graphs-frontier-v1.json","cc714ce87ba2cc0c434756a1d04ff1eacb6920fb9fa9cc20a64bb090694d79e6","ebd29ee8608b451eed6f8793b35f8a78dce8e6fbe10b1083d0d8d66e6d95d93d",1693184,24256,1811061263L,596922885L,72442450520L,2138046464L,4831838208L,1290352382400L),
        Tier("studio","recognition-graphs-studio-v1.json","recognition-library-graphs-studio-v1.json","be4331100ee4ad6bb0dd4dd251ba20eb0525ed6dbd8df75a2dccdd7842e16c37","52166b04f69fbcd619ff2b62b987b263883dbd472ac7ab84e8ddf7ef1658fede",2441886,24267,9444327695L,607911685L,377773107800L,4025483264L,4831838208L,7784077193664L)
    )
    fun get(id:String)=tiers.single{it.id==id}
    fun workCeiling(store:Long):Long{
        require(store>0)
        val max=9007199254740991L
        // Match native private_work exactly. The topology estimate already
        // includes forward and gradient arithmetic; do not multiply its
        // cost so much that a viable paged semantic bank can never be chosen.
        return 16_000_000_000L+64L*minOf(store,(max-16_000_000_000L)/64)
    }
    fun select(memory:Long,store:Long,work:Long):Tier=tiers.lastOrNull{it.workspaceBytes<=memory&&it.storeBytes<=store&&it.work<=work/2}?:tiers.first()
    fun bindWork(request:org.json.JSONObject,frozen:Boolean=false){
        val authority=request.getJSONObject("authority")
        val tier=get(request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optString("recognitionCapacityTier","historic"))
        if((tier.id!="historic"||request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").has("pairedVisualGrowth"))&&!frozen&&!authority.has("maximumSliceWork"))
            authority.put("maximumSliceWork",workCeiling(authority.getLong("maximumStorageBytes")))
    }
}
