package com.asterion.nexus

/** Exact registration identifiers can themselves contain colons. A
 * recommendation is not authorized to remove a similarly named site. */
internal object NexusDownloadSourceReviewIdentity {
    fun websiteKey(module:String,id:String):String {
        require(module.isNotBlank()&&id.isNotBlank())
        return "site:$module:$id"
    }
    fun websiteId(key:String,module:String):String? {
        if(module.isBlank())return null
        val prefix="site:$module:"
        return if(key.startsWith(prefix))key.removePrefix(prefix).takeIf{it.isNotBlank()}else null
    }
}
