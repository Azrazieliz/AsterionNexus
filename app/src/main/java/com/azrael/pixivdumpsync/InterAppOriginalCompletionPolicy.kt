package com.azrael.pixivdumpsync

import android.app.DownloadManager

/** A system HTTP success is never proof of the requested original's bytes.
 * The cross-app bridge uses the same on-device file check as Downloads UI.
 */
internal object InterAppOriginalCompletionPolicy {
    fun resolve(systemStatus:Int, priorReceipt:String?,
                original:OriginalFileReceipt.Check?):String? = when(systemStatus){
        DownloadManager.STATUS_SUCCESSFUL->when{
            priorReceipt in setOf("INVALID","DISMISSED","STALLED")->"ERROR"
            // This original still belongs to the same Android transfer.
            // A temporary descriptor failure is neither invalid bytes nor
            // permission for the sender to submit a second acquisition.
            original?.retryRead==true->null
            original?.valid==true->"COMPLETED"
            else->"ERROR"
        }
        DownloadManager.STATUS_FAILED->"ERROR"
        else->null
    }
}
