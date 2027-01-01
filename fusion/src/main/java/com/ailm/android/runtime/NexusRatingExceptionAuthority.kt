package com.ailm.android.runtime

import android.os.CancellationSignal

/** Narrow host adapter for the existing exact Core rating review. It does
 * not perform learning, set the automatic deletion threshold or create new
 * ratings. The immutable proof in each returned row stays in memory. */
object NexusRatingExceptionAuthority {
    data class Page(val rows:List<Map<String,Any>>,val next:Int?)
    @Suppress("UNCHECKED_CAST")
    fun page(threshold:Int,after:Int,kept:Boolean,signal:CancellationSignal):Page {
        require(PersonalRating.isScore(threshold)&&after>=0)
        val result=StandaloneRuntime.lowRatingDeletionSuggestions(threshold,after,12,kept,signal)
        val rows=(result["suggestions"] as? List<Map<String,Any>>).orEmpty()
        val next=(result["next_cursor"] as? Number)?.toInt()?.takeIf{result["has_more"]==true&&it>after}
        check(result["has_more"]!=true||next!=null){"Rating search did not advance"}
        return Page(rows,next)
    }
    fun open(row:Map<String,Any>):String{
        val checked=StandaloneRuntime.openRatingReview(row)
        return checkNotNull(checked["path"]?.toString()?.takeIf{it.isNotBlank()})
    }
    /** The underlying exact action returns false for a successful Undo Keep.
     * Its exceptions, not this boolean, represent failure to commit. */
    fun decide(row:Map<String,Any>){StandaloneRuntime.keepLowRatedArtwork(row)}
    fun requestDelete(activity:android.app.Activity,row:Map<String,Any>,changed:()->Unit):Boolean=
        StandaloneRuntime.requestLowRatingDeletion(activity,row,changed)
}
