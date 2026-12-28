package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.AdaptiveProviderUrl

internal object NexusDownloadV11CatalogueCoverage {
    /** A supplementary route does not get to erase original cards or
     * replace a conflicting continuation. Neither a sampled listing nor
     * the absence of a browser result certifies catalogue completeness. */
    internal fun reconcileCatalogue(generic:AdaptiveProviderEngine.Continuation,
                                    learned:AdaptiveProviderEngine.Continuation):AdaptiveProviderEngine.Continuation{
        if(generic.address!=null&&learned.address!=null&&
            !AdaptiveProviderUrl.sameSelection(generic.address,learned.address))
            return AdaptiveProviderEngine.Continuation(blocked=true)
        if(generic.explicitEnd&&learned.address!=null||learned.explicitEnd&&generic.address!=null)
            return AdaptiveProviderEngine.Continuation(blocked=true)
        val address=learned.address?:generic.address
        // An independently observed exact continuation may resolve an
        // opaque static load-more marker. An unproved end may not.
        val blocked=learned.blocked||generic.blocked&&
            (generic.address!=null||learned.address==null)
        return AdaptiveProviderEngine.Continuation(address,blocked,
            address==null&&!blocked&&(generic.explicitEnd||learned.explicitEnd))
    }

    internal fun needsSupplement(generic:Set<String>,learned:Set<String>,count:Long?,
                                 observed:Long,next:AdaptiveProviderEngine.Continuation):Boolean =
        !generic.containsAll(learned)||next.blocked||
            (count!=null&&observed<count&&next.address==null)||
            (count==null&&!next.explicitEnd&&next.address==null)

}
