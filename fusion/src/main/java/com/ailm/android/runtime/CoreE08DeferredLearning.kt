package com.ailm.android.runtime

/** A failed exact acquisition is unfinished work, never a learned example.
 * Prefer retained-native recovery before reopening an original, and back
 * off each independent failure without holding the Library keyset cursor. */
internal object CoreE08DeferredLearning {
    const val ORIGINAL=1
    const val RETAINED=2
    private const val MINUTE=60_000L
    fun key(imageId:Int,source:StandaloneRuntime.NexusRatingSource):String{
        ReviewProcessing.revision(imageId,source)?.let{return it}
        // A pre-fingerprint local catalogue entry is not a recognition
        // proof. This digest identifies only the retry scheduling snapshot.
        val h=java.security.MessageDigest.getInstance("SHA-256")
        for(value in listOf("e08-deferred-source-v1",imageId,source.uri,source.bytes,source.modified,
            source.sha256,source.account,source.path,source.remoteId,source.checksum)){
            val text=value?.toString()
            h.update(("${text?.length?:-1}:"+text.orEmpty()).toByteArray(Charsets.UTF_8))
        }
        return h.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    fun nextAttempt(now:Long,attempts:Long,providerRetry:Long?,retained:Boolean):Long{
        // Delay is not an acquisition cap; a failed sample remains queued.
        // Prioritize local retained recovery on the next available window.
        val base=if(retained)MINUTE else 2*MINUTE
        val shift=(attempts-1).coerceIn(0,8).toInt()
        val delay=(base shl shift).coerceAtMost(30*MINUTE)
        val due=now.coerceAtLeast(0).coerceAtMost(Long.MAX_VALUE-delay)+delay
        return maxOf(due,providerRetry?:0L)
    }
}
