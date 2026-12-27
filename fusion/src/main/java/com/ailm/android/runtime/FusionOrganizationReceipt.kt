package com.ailm.android.runtime

/** One terminal contract for verified cloud moves and local relocations.
 * A proposed folder or a verified copy pending source cleanup isn't a move. */
internal object FusionOrganizationReceipt {
    private val complete=setOf("organized","already_organized","routed_content","already_routed")
    fun committed(result:Map<String,*>)=result["ok"]==true&&result["source_cleanup_pending"]!=true&&
        result["status"]?.toString() in complete
    /** Terminal no-change receipt for an exact currently verified source. */
    fun verifiedNoop(result:Map<String,*>,uri:String,sha:String?,account:String?)=
        committed(result)&&result["status"]=="already_organized"&&result["verified_noop"]==true&&
            result["uri"]==uri&&sha?.matches(Regex("[a-f0-9]{64}"))==true&&!account.isNullOrBlank()
}
