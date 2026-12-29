package com.asterion.nexus

import android.content.Context
import java.io.File

/** Shared acquisition protocol. Site methods discover and retrieve exact
 * originals; only the common agent runtime schedules, reconciles and publishes. */
internal object NexusDownloadV11Contract {
    val modules = listOf("Artworks", "Cosplays", "Porn", "Hentai", "Books", "Games", "Audio", "3D Assets", "Torrents")
    enum class Scope { HISTORY, RELEASES, SEARCH, OBJECTIVE }
    data class Source(val id:String,val url:String,val title:String,val module:String,
                      val method:String="adaptive",val metadata:String="{}",val enabled:Boolean=true)
    data class Member(val id:String,val url:String,val name:String,val mime:String="application/octet-stream",
                      val bytes:Long?=null,val sha256:String?=null,val method:String="direct",
                      val metadata:String="{}",val relativePath:String=name,val destinationModule:String?=null)
    data class Work(val id:String,val sourceId:String,val module:String,val title:String,val identity:String,
                    val edition:String,val members:List<Member>,val completeInventory:Boolean,
                    val metadata:String="{}",val kind:String="original",val score:Int?=null,
                    val explicit:Boolean=false,val followed:Boolean=false,val required:Boolean=false)
    /** Catalogue membership is a paged local relation, not a growing
     * JSON cursor. Every delta is committed with its exact discovery fence. */
    data class LedgerRow(val kind:String,val key:String,val value:String="",val sequence:Long=0,val availableAt:Long=0)
    data class LedgerKey(val kind:String,val key:String)
    data class LedgerDelta(val epoch:String,val rows:List<LedgerRow>,val removed:List<LedgerKey>)
    data class Page(val works:List<Work>,val nextCursor:String?,val complete:Boolean,
                    val ledger:List<LedgerDelta> = emptyList(),
                    /** Terminal source proof available to a receiving
                     * specialist before this page commits. Not an active
                     * continuation unless specialist inventory is unresolved. */
                    val resumeEvidence:String? = null)
    data class Output(val file:File,val name:String,val mime:String,val module:String,val memberIds:List<String>,
                      val relativePath:String=name,val metadata:String="{}")
    interface Adapter {
        fun supports(source:Source):Boolean
        fun discover(context:Context,source:Source,scope:Scope,cursor:String?,query:String?,stop:()->Boolean):Page
        /** Return the actual complete local member. The destination is disposable and may be resumed. */
        fun retrieve(context:Context,source:Source,work:Work,member:Member,destination:File,stop:()->Boolean):File
        /** True if one replacement package requires all input members. */
        fun requiresCompleteAssembly(work:Work):Boolean = false
        /** Logical work completion; all required members are already present and verified. */
        fun outputs(context:Context,source:Source,work:Work,files:Map<String,File>,directory:File,stop:()->Boolean):List<Output> =
            work.members.map { m->Output(checkNotNull(files[m.id]),m.name,m.mime,m.destinationModule?:work.module,listOf(m.id),m.relativePath) }
    }
    data class Receipt(val account:String,val path:String,val remoteId:Long,val bytes:Long,val sha256:String,val checksum:String)
    interface Publication {
        fun publish(context:Context,work:Work,output:Output,sha256:String,stop:()->Boolean):Receipt
        /** Existing object may represent another membership only when destination semantics fit. */
        fun canReuse(context:Context,work:Work,output:Output,receipt:Receipt):Boolean = false
        /** Must validate actual retained remote identity, not merely a filename. */
        fun verify(context:Context,receipt:Receipt,stop:()->Boolean):Boolean
    }
}
