package com.asterion.nexus

/** Manual draft authority, never a quality or activation receipt. The
 * withheld E04 camera route does not cover custom assets, keys or sound. */
internal object NexusDirectorReview {
    fun gate(pin:NexusPrivateReviewSource.Binding,take:E04Take):String?{
        if(take.reference==null&&take.shots.all{it.keyIn==null&&it.keyOut==null&&it.drawings.isEmpty()&&
            it.layers.isEmpty()&&it.surface==null&&it.writing==null&&it.cameraKeys.isEmpty()&&it.focus==null}&&take.cues.isEmpty()&&
            take.recall==0.25&&take.reviseOnly==null&&take.brief==null&&take.knowledge.isEmpty())return null
        val p=NexusCorpusProtocol
        return p.digest("nexus.e04.manual-draft/1:"+pin.namespace+":"+pin.revision+":"+pin.sha+":"+p.digest(take.json()))
    }
}
