package com.asterion.nexus

/** Comparing saved features is not an instruction to fetch or open an
 * original. Preview and actual opening retain their existing checks. */
internal enum class NexusVisualSourceUse {
    Preview, Reference, Open;

    fun <T:Any> cloudRevision(retained:T?, verifyCurrent:()->T):T = when(this){
        Preview->retained?:verifyCurrent()
        Reference->retained?:throw ReferenceUnavailable()
        Open->verifyCurrent()
    }

    fun verifyLocalOriginal(verifyBytes:()->Unit){if(this==Open)verifyBytes()}

    class ReferenceUnavailable:IllegalStateException(
        "This saved analysis has no complete TeraBox revision. Refresh the image in Library and try again.")
}
