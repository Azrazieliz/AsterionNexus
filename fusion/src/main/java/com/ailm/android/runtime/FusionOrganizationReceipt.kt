package com.ailm.android.runtime

/** One terminal contract for verified cloud moves and local relocations.
 * A proposed folder or a verified copy pending source cleanup isn't a move. */
internal object FusionOrganizationReceipt {
    private val complete=setOf("organized","already_organized","routed_content","already_routed")
    fun committed(result:Map<String,*>)=result["ok"]==true&&result["source_cleanup_pending"]!=true&&
        result["status"]?.toString() in complete
}
