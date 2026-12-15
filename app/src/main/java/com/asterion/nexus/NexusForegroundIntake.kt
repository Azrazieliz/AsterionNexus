package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/**
 * A selected, explicitly authorized local source, not a document-supplied
 * graph. Implementations freshly reopen all rights and bytes on each call.
 * The host owns the lease, immutable sample pages, signature and witnesses.
 */
internal sealed interface NexusForegroundIntake {
    val profile: String
    val job: String
    val binding: String
    val maximumStorageBytes: Long
    fun continuation():JSONObject
    fun prepare(c: Context, signal: CancellationSignal): JSONObject
    fun recheck(c: Context, signal: CancellationSignal)
}
