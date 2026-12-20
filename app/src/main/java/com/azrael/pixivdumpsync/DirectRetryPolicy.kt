package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusDownloadRequirement

/** Connection-only auto retry for Android DownloadManager; auth, missing
 * originals, storage errors and invalid media never loop automatically.
 * Manual user retry still requires a terminated/paused request.
 */
internal object DirectRetryPolicy {
    private val transientHttp=setOf(408,425,429,500,502,503,504)
    // Android DownloadManager.ERROR_HTTP_DATA_ERROR: transient read, response,
    // or transport failure. The other 1000-series codes represent storage,
    // unsupported HTTP, routing or non-resumable file corruption.
    private const val HTTP_DATA_ERROR=1004

    fun transientFailure(reason:Int):Boolean=
        reason in transientHttp || reason==HTTP_DATA_ERROR

    fun shouldAttempt(failed:Boolean,reason:Int,attempts:Int,after:Long,
                      now:Long,manual:Boolean):Boolean=
        failed && (manual || (attempts<5 && now>=after &&
            transientFailure(reason)))

    /** Reconnect or a mapping adjustment never opts a stopped request into
     * replacing its old transfer. Transient VPN/storage state is separate. */
    internal fun mayAttemptAfterAdmission(block:NexusDownloadRequirement?,manual:Boolean):Boolean =
        manual||block !in setOf(NexusDownloadRequirement.ACCOUNT,NexusDownloadRequirement.FOLDER)

    /** A short sign-in or refusal is not a damaged media file. */
    internal fun shouldRetryInvalidReceipt(receipt:OriginalFileReceipt.Check,attempts:Int,after:Long,
                                           now:Long,manual:Boolean):Boolean=
        !receipt.valid&&!receipt.retryRead&&(manual||(!receipt.accessPage&&attempts<2&&now>=after))

    internal fun retainsReceivedOriginal(receipt:String):Boolean=
        receipt=="READ_RETRY"||receipt=="STORAGE_RETRY"

    /** A local verification action never authorizes a replacement GET, even
     * if the exact Android row momentarily disappears or its state changes. */
    internal fun mayReplace(receipt:String,localOnly:Boolean):Boolean=
        !localOnly&&!retainsReceivedOriginal(receipt)

    internal fun replacementAttemptBase(previous:Int,manual:Boolean):Int =
        if(manual)0 else previous

    fun manualRetryable(failed:Boolean,paused:Boolean,
                        invalidSavedFile:Boolean):Boolean=
        failed || paused || invalidSavedFile

    fun backoffMs(previousAttempts:Int,reason:Int=HTTP_DATA_ERROR):Long {
        if(reason==429)return 10L*60_000L
        return (15_000L shl previousAttempts.coerceIn(0,4))
            .coerceAtMost(240_000L)
    }
}
