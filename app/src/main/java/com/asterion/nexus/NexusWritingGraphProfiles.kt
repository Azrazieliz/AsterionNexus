package com.asterion.nexus

import org.json.JSONObject

/** Reproducible, unsigned architecture choices. A larger topology is not
 * acquired competence. Every stage retains its own real supervision and
 * the ordinary native extractors use the exact trained canonical weights. */
internal enum class NexusWritingGraphProfiles(
    val id:String,val version:String,val width:Int,val depth:Int,val context:Int,
    val fullSha:String,val fullBytes:Int,val librarySha:String,val libraryBytes:Int,
    val bankParameters:Long,val largestStageParameters:Long,val libraryParameters:Long
){
    LEGACY("nexus.writing.raw.v1","v1",8,1,8,
        "120e63bf467416d753f183e6a82e13186396c00f5b4bf358a3bbaa372275cf1d",206752,
        "5df3ab991b71232b100f201f50dd6e6594ee1101bf0fd82c15c2726526b84f0f",31596,38811,19872,15616),
    SPECIALIST("nexus.writing.coherent.v2","v2",256,8,128,
        "e6374f32227b318366337dda78f0c7968b64704bb0e186344ad0402741d08eb7",681409,
        "ca2478546f87f5512d4cff35bc32ee1355ea1cc4d93ab253ca050b7af3462760",87027,41537027,17125376,9023232),
    LITERARY("nexus.writing.literary.v3","v3",768,16,256,
        "f20e476a5f086484d82b969d0ed3ceeb2c29e4334833745e3706fcba53e8d512",1232239,
        "e0fc51aade578f1d287a7cf04700bdbf2450aac1c1be4bc8be47ce8c09b63c0c",151488,697551875,280984064,142135040),
    FRONTIER("nexus.writing.long-form.v4","v4",1024,24,512,
        "80d2c480fc2090320a3a57bbe1c7cc378974d1c3c16aeff906358a91a4b6d9dd",1784115,
        "2179845b2ace4c0d20b6f4fde5cbc9ea26ae6a8c278df94164eeacb71f09e51f",215761,1911617539,772587520,392657920),
    DEEP_LITERARY("nexus.writing.deep-literary.v5","v5",1280,32,768,
        "e7a72a9d9ef94f8a3768636ec44b2e5ec7b3918c8f000d2e2344cb4d7b323d1d",2348947,
        "ed9c471cbf14b27f65bb6f5ee3d5d12588c55b544d8b070e6063ec6becab365b",282966,4043969539,1635083776,831478016),
    SPECIALIST_LITERARY("nexus.writing.specialist-literary.v6","v6",1536,40,1024,
        "54f28cfe6c67a195f259fa4591ecd7545932528d176ea5c8903a39b220558a41",2896645,
        "b313ceff9bb5e816ceff18ebe1afae0bb739d56dc5dee78f6b59e23e1d904ed2",346414,7292198915,2948099072,1498899968),
    STUDIO_LITERARY("nexus.writing.studio-literary.v7","v7",2048,44,1024,
        "3b0cf260be43c62d71be90040c14bab64718bd51738713cf6f079639c937d029",3175278,
        "9177ef377e8d97315a508a00ef1fad3f71db0cf6926678a48cd56a2dc79c81e1",379255,13958074371,5614682112,2831996928);
    val fullAsset get()="asterion/writing-graphs-$version.json"
    val libraryAsset get()="asterion/writing-library-graphs-$version.json"
    // Match the existing acquisition estimate: two full weight/optimizer
    // saves before content-addressed reuse. This is a conservative planning
    // estimate, not the native storage grant nor a product ceiling.
    val storageEstimate get()=Math.multiplyExact(bankParameters,40L)+2L*fullBytes
    // A lower bound for active weights + gradients, not whole-bank residency.
    val activeWorkingFloor get()=Math.multiplyExact(largestStageParameters,8L)
    val pagedWorkingEstimate get()=NexusPagedTextCapacity.estimate(fullAsset)
    val minimumWorkingEstimate get()=minOf(activeWorkingFloor,pagedWorkingEstimate)
    companion object{
        fun profile(id:String)=entries.singleOrNull{it.id==id}?:error("Unknown acquired Writing graph profile")
        fun frozen(row:JSONObject)=row.optString("graphProfile").takeIf{it.isNotBlank()}?.let(::profile)?:LEGACY
        fun architecture(source:JSONObject):NexusWritingGraphProfiles{
            val spec=source.getJSONObject("ownedArchitecture")
            return entries.singleOrNull{it.width==spec.getInt("width")&&it.depth==spec.getInt("depth")&&it.context==spec.getInt("context_width")}
                ?:error("Unknown retained Writing base architecture; preserve the exact parent before expanding.")
        }
        /** Start directly at the largest profile justified by available
         * resources. Historical/admitted parents remain pinned by caller. */
        fun fresh(storage:Long,working:Long):NexusWritingGraphProfiles =
            entries.lastOrNull{it.storageEstimate<=storage&&it.minimumWorkingEstimate<=working}?:LEGACY
    }
}
