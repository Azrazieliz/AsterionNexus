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
        "E03"->listOf(Source("studio-reference-articulation-v10",10_424_962_616L,768*MIB),Source("large-reference-articulation-v10",3_864_586_808L,512*MIB),Source("professional-reference-articulation-v10",627_367_224L,320*MIB))
        "E04"->listOf(Source("studio-spatial-travel-v3",13_243_622_421L,128*MIB),Source("large-spatial-travel-v3",4_944_963_605L,128*MIB),Source("professional-spatial-travel-v3",803_216_405L,128*MIB))
        else->error("Unsupported native spatial source profile")
    }
    /** Exact historical source identifiers are valid only when reopened,
     * never selected by a new E03 initialization. */
    private fun retainedOptions(profile:String):List<Source> = if(profile=="E03")
        options(profile)+listOf(Source("studio-articulated-hierarchy-v9",10_424_962_616L,768*MIB),Source("large-articulated-hierarchy-v9",3_864_586_808L,512*MIB),Source("professional-articulated-hierarchy-v9",627_367_224L,320*MIB),Source("studio-hierarchy-v8",10_424_962_616L,768*MIB),Source("large-hierarchy-v8",3_864_586_808L,512*MIB),Source("professional-hierarchy-v8",627_367_224L,320*MIB),Source("studio-source-brief-v7",10_424_962_616L,768*MIB),Source("large-source-brief-v7",3_864_586_808L,512*MIB),Source("professional-source-brief-v7",627_367_224L,320*MIB),Source("studio-assembly-surface-v6",10_424_962_616L,768*MIB),Source("large-assembly-surface-v6",3_864_586_808L,512*MIB),Source("professional-assembly-surface-v6",627_367_224L,320*MIB),Source("studio-morph-surface-v5",10_424_962_616L,768*MIB),Source("large-morph-surface-v5",3_864_586_808L,512*MIB),Source("professional-morph-surface-v5",627_367_224L,320*MIB),Source("studio-unmapped-pbr-rig-v4",10_424_962_616L,768*MIB),Source("large-unmapped-pbr-rig-v4",3_864_586_808L,512*MIB),Source("professional-unmapped-pbr-rig-v4",627_367_224L,320*MIB),Source("studio-pbr-rig-reference-v3",10_424_962_616L,768*MIB),Source("large-pbr-rig-reference-v3",3_864_586_808L,512*MIB),Source("professional-pbr-rig-reference-v3",627_367_224L,320*MIB),Source("studio-rig-reference-v2",10_424_962_616L,768*MIB),Source("studio-reference-v1",10_424_962_616L,768*MIB),Source("large-rig-reference-v2",3_864_586_808L,512*MIB),Source("professional-rig-reference-v2",627_367_224L,320*MIB),
            Source("large-reference-v1",3_864_586_808L,512*MIB),Source("professional-reference-v1",627_367_224L,320*MIB),
            Source("large",3_864_586_808L,512*MIB),Source("professional",627_367_224L,256*MIB))
        else if(profile=="E04")options(profile)+listOf(Source("studio-spatial-rotation-v2",13_243_622_421L,128*MIB),Source("large-spatial-rotation-v2",4_944_963_605L,128*MIB),Source("professional-spatial-rotation-v2",803_216_405L,128*MIB),Source("studio-appearance-memory-v1",13_243_622_421L,128*MIB),Source("large-appearance-memory-v1",4_944_963_605L,128*MIB),Source("professional-appearance-memory-v1",803_216_405L,128*MIB),Source("studio",13_243_622_421L,128*MIB),Source("large",4_944_963_605L,128*MIB),Source("professional",803_216_405L,128*MIB)) else options(profile)
    fun choose(profile:String,sourceMemory:Long,storage:Long):Source=
        options(profile).firstOrNull{sourceMemory>=it.sourceMemory&&storage>=it.retainedRollbackBytes}
            ?:error("A direct "+profile+" source requires available source-construction memory and at least "+
                options(profile).last().retainedRollbackBytes+" bytes for its complete retained and rollback native master and Adam banks. No intermediate model was selected.")
    fun verify(profile:String,expected:String,marker:JSONObject){
        if(expected=="legacy"){
            require(!marker.has("sourceTier"));return
        }
        val tier=marker.getJSONObject("sourceTier")
        val selected=retainedOptions(profile).single{it.key==expected}
        if(expected.endsWith("-rig-reference-v2"))require(tier.getString("derivedFromSourceTier")==expected.replace("-rig-reference-v2","-reference-v1")&&
            tier.getString("nativeRigSurfaceCurriculum")=="actual-original-bind-palette/2")
        if(expected.endsWith("-pbr-rig-reference-v3"))require(tier.getString("derivedFromSourceTier")==expected.replace("-pbr-rig-reference-v3","-rig-reference-v2")&&
            tier.getString("nativeMaterialMapCurriculum")=="glTF-PBR-map-role/3")
        if(expected.endsWith("-unmapped-pbr-rig-v4"))require(tier.getString("derivedFromSourceTier")==expected.replace("-unmapped-pbr-rig-v4","-pbr-rig-reference-v3")&&
            tier.getString("nativeUnmappedSurfaceCurriculum")=="actual-original-unmapped-surface/4")
        if(expected.endsWith("-morph-surface-v5"))require(tier.getString("derivedFromSourceTier")==expected.replace("-morph-surface-v5","-unmapped-pbr-rig-v4")&&
            tier.getString("nativeMorphSurfaceCurriculum")=="actual-original-morph-basis/5")
        if(expected.endsWith("-assembly-surface-v6"))require(tier.getString("derivedFromSourceTier")==expected.replace("-assembly-surface-v6","-morph-surface-v5")&&
            tier.getString("nativeAssemblySurfaceCurriculum")=="actual-shared-world-source-assembly/6")
        if(expected.endsWith("-source-brief-v7"))require(tier.getString("derivedFromSourceTier")==expected.replace("-source-brief-v7","-assembly-surface-v6")&&
            tier.getString("nativeSourceBriefCurriculum")=="actual-authored-and-measured-surface-brief/7")
        if(expected.endsWith("-hierarchy-v8"))require(tier.getString("derivedFromSourceTier")==expected.replace("-hierarchy-v8","-source-brief-v7")&&
            tier.getString("nativeHierarchyCurriculum")=="actual-original-local-surface-hierarchy/8")
        if(expected.endsWith("-articulated-hierarchy-v9"))require(tier.getString("derivedFromSourceTier")==expected.replace("-articulated-hierarchy-v9","-hierarchy-v8")&&
            tier.getString("nativeArticulatedHierarchyCurriculum")=="actual-original-articulated-surface-hierarchy/9")
        if(expected.endsWith("-reference-articulation-v10"))require(tier.getString("derivedFromSourceTier")==expected.replace("-reference-articulation-v10","-articulated-hierarchy-v9")&&
            tier.getString("nativeArticulatedReferenceCurriculum")=="actual-reference-conditioned-articulated-hierarchy/10")
        if(expected.endsWith("-appearance-memory-v1"))require(tier.getString("derivedFromSourceTier")==expected.removeSuffix("-appearance-memory-v1")&&
            tier.getString("nativeAppearanceMemoryCurriculum")=="observed-causal-appearance-regions/1")
        if(expected.endsWith("-spatial-rotation-v2"))require(tier.getString("derivedFromSourceTier")==expected.replace("-spatial-rotation-v2","-appearance-memory-v1")&&
            tier.getString("nativeSpatialMotionCurriculum")=="actual-authored-local-quaternion-motion/2")
        if(expected.endsWith("-spatial-travel-v3"))require(tier.getString("derivedFromSourceTier")==expected.replace("-spatial-travel-v3","-spatial-rotation-v2")&&
            tier.getString("nativeSpatialTranslationCurriculum")=="actual-authored-local-metric-translation/3")
        require(tier.getString("id")==selected.key&&tier.getLong("declaredTrainableParameters")==selected.parameters&&
            tier.getLong("physicalBytesForFullRetainedAndRollbackBanks")==selected.retainedRollbackBytes&&
            tier.getString("state")=="unacquired-native-source"&&!tier.getBoolean("learnedQualityEstablished"))
    }
}
