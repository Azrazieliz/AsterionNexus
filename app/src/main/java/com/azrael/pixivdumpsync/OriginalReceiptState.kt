package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.nexus.NexusDownloadRequirement

/** Untrusted HTTP success never appears as a verified saved original. */
internal object OriginalReceiptState {
    private const val PREF="asterion_direct_receipt_state_v1"
    private fun key(id:Long)="download:"+id
    fun get(context:Context,id:Long):String =
        context.getSharedPreferences(PREF,Context.MODE_PRIVATE)
            .getString(key(id),"UNVERIFIED").orEmpty()
    @Synchronized fun set(context:Context,id:Long,state:String){
        require(state in setOf("VERIFIED","INVALID","UNVERIFIED","STALLED","MISSING",
            "NEEDS_GALLERY","DISMISSED","READ_RETRY","STORAGE_RETRY","SELECT_DESTINATION","CLEANUP_RETRY"))
        context.getSharedPreferences(PREF,Context.MODE_PRIVATE)
            .edit().putString(key(id),state).apply()
    }
    /** A metadata query that omits an ID is not a new verdict on its bytes. */
    @Synchronized internal fun markMissing(context:Context,id:Long,shown:String){
        if(get(context,id)!=shown||DirectRetryPolicy.retainsReceivedOriginal(shown)||
            shown in setOf("VERIFIED","STAGED","DISMISSED","STALLED","MISSING","SELECT_DESTINATION","CLEANUP_RETRY"))return
        set(context,id,"MISSING")
    }
    private fun retryKey(id:Long)="retry-requirement:"+id

    /** This is a fixed local remedy, not authorization or byte integrity. */
    internal fun retryBlock(context:Context,id:Long):NexusDownloadRequirement?{
        val value=context.getSharedPreferences(PREF,Context.MODE_PRIVATE).getString(retryKey(id),null)
        return NexusDownloadRequirement.entries.firstOrNull{it.name==value}
    }
    internal fun recordRetryBlock(context:Context,id:Long,issue:NexusDownloadRequirement?){
        val prefs=context.getSharedPreferences(PREF,Context.MODE_PRIVATE)
        val key=retryKey(id)
        if(prefs.getString(key,null)==issue?.name)return
        val edit=prefs.edit()
        // Optional diagnostic: a preference I/O failure cannot change the
        // live request, receipt state or replacement transaction.
        (if(issue==null)edit.remove(key) else edit.putString(key,issue.name)).commit()
    }

    private fun proof(id:Long)="handoff:"+id
    @Synchronized fun recordStaged(context:Context,id:Long,saved:DirectPublicationHandoff){
        check(context.getSharedPreferences(PREF,Context.MODE_PRIVATE).edit()
            .putString(proof(id),saved.encode()).putString(key(id),"STAGED").remove(retryKey(id)).commit()){
                "Temporary original handoff could not be saved"}
    }
    fun staged(context:Context,id:Long):DirectPublicationHandoff?=
        context.getSharedPreferences(PREF,Context.MODE_PRIVATE).getString(proof(id),null)
            ?.let(DirectPublicationHandoff::decode)

    @Synchronized fun clear(context:Context,id:Long){
        context.getSharedPreferences(PREF,Context.MODE_PRIVATE)
            .edit().remove(key(id)).remove(proof(id)).remove(retryKey(id)).apply()
    }
}
