package com.asterion.nexus

/** Manual draft authority, never a quality or activation receipt. The
 * withheld E04 camera route does not cover custom assets, keys or sound. */
internal object NexusDirectorReview {
    /** Even the extended certificate admits a single neutral shot only.
     * Strip just those two drawing inputs and re-use the ordinary custom
     * route veto. Additional layers, interior keys, camera or audio still
     * require the unrestricted edition and explicit owner consent. */
    fun bracket(pin:NexusPrivateReviewSource.Binding,take:E04Take):Boolean{
        val shot=take.shots.singleOrNull()?:return false
        val first=shot.keyIn?:return false
        val last=shot.keyOut?:return false
        if(pin.profile!="E04"||first.sha==last.sha||shot.from!=E04Shot.neutral||shot.to!=E04Shot.neutral||shot.originalKeys.isNotEmpty()||
            !shot.ease||take.shotMotion||take.seed!="0"||take.repair!=null||'/' in shot.instruction)return false
        return gate(pin,take.copy(shots=listOf(shot.copy(keyIn=null,keyOut=null))))==null
    }
    fun gate(pin:NexusPrivateReviewSource.Binding,take:E04Take):String?{
        if(take.reference==null&&take.studioBrief==null&&!take.studioLoop&&take.shots.all{it.originalKeys.isEmpty()&&it.keyIn==null&&it.keyOut==null&&it.drawings.isEmpty()&&
            it.layers.isEmpty()&&it.surface==null&&it.writing==null&&it.cameraKeys.isEmpty()&&it.focus==null&&
            it.transport==null}&&take.cues.isEmpty()&&
            take.recall==0.25&&take.reviseOnly==null&&take.brief==null&&take.knowledge.isEmpty())return null
        val p=NexusCorpusProtocol
        return p.digest("nexus.e04.manual-draft/1:"+pin.namespace+":"+pin.revision+":"+pin.sha+":"+p.digest(take.json()))
    }
}
