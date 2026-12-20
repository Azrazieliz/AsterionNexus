package com.asterion.nexus

/** Unsigned catalogue navigation only. No original, approval ID, teaching
 * authority or runnable state crosses from one reviewed group to the next. */
internal class NexusLibraryReviewCursor(
    val profile:String,
    val filter:String,
    val maximumOriginals:Int,
    val storageBytes:Long,
    val registryRevision:String,
    val beforeLocationId:Long
)
