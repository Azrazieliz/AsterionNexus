package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.UnifiedDownloadsUi
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.util.Locale

/** A display receipt is not a reusable cloud URL. Only an explicit Open
 * resolves the observed provider version. Never silently fall back to a
 * same-length file, a different account, or another copy sharing a SHA. */
internal object NexusPublicationSelection {
    enum class Operation {OPEN,PRIMARY,PAUSE,CANCEL}

    internal fun pin(row:NduCloudQueue.NexusPublication,details:JSONObject):FgCloudRevision.Selection{
        check(row.state=="VERIFIED"&&row.receiptValid)
        val checksum=checkNotNull(row.md5).lowercase(Locale.ROOT)
        check(checksum.matches(Regex("[0-9a-f]{32}"))&&details.optString("md5").lowercase(Locale.ROOT)==checksum)
        val selected=NexusSearchSelection.pin(checkNotNull(row.path),row.size,checkNotNull(row.fsId).toString(),0L){details}
        // Keep the receipt checksum through deferred reader/player opens,
        // not just this one details request. An unchanged path, id, length
        // and timestamp alone cannot stand in for the saved revision.
        return FgCloudRevision.Selection(selected.path,selected.objectId,selected.size,selected.modified,checksum)
            .also{it.requireDetails(details)}
    }

    /** The saving board is another entry point to the same retained
     * selection. A currently mapped account cannot replace its exact pin. */
    internal fun boundBrowser(context:Context,row:NduCloudQueue.NexusPublication,
                              current:String?,registry:NexusRegistry=NexusRegistry(context)):String?{
        if(current==null)return null
        val location=row.editionLocation
        if(location==null||!row.obligationKey.startsWith("videos:"))return current
        val uri=Uri.parse(row.uri)
        val sha=uri.lastPathSegment?:return null
        if(uri!=NexusLibraryProvider.uriFor(context,sha))return null
        val item=registry.findLocation(location,sha)?:return null
        if(item.sourceKind!=com.asterion.videoflow.VideoPublication.KIND)return current
        val pinned=registry.videoSelectionDestination(item)?:return null
        return current.takeIf{it==pinned.browser()&&pinned.scope()==row.scope&&item.accountKey==row.scope&&
            item.displayName==row.name&&pinned.path()==row.destination&&pinned.folder()==row.folderId}
    }

    /** Local ledger proof only: no provider request occurs during a board
     * refresh. The existing explicit Open still resolves and pins live. */
    internal fun acquisitionLocations(context:Context,registry:NexusRegistry,row:NduCloudQueue.NexusPublication,
                                      browser:String?):Set<Long>{
        if(browser==null||row.state!="VERIFIED"||!row.receiptValid||row.verifiedAt<=0L||row.size<=0L)return emptySet()
        val category=row.obligationKey.substringBefore(':',"")
        if(category.isBlank()||category=="phone-upload")return emptySet()
        val sha=row.sha256?:return emptySet()
        val fsId=row.fsId?:return emptySet()
        val path=row.path?:return emptySet()
        val destination=row.destination?:return emptySet()
        val md5=row.md5?.lowercase(Locale.ROOT)?:return emptySet()
        if(row.uri!=NexusLibraryProvider.uriFor(context,sha).toString()||
            !registry.hasVerifiedCloudLocation(browser,fsId,path,row.size,md5,sha))return emptySet()
        return registry.publicationDownloadLocations(sha,category,row.scope,row.name,destination,row.editionLocation)
    }

    internal fun resolve(context:Context,row:NduCloudQueue.NexusPublication,browser:String):Uri{
        val registry=NexusRegistry(context)
        val path=checkNotNull(row.path)
        val fsId=checkNotNull(row.fsId)
        val sha=checkNotNull(row.sha256)
        val md5=checkNotNull(row.md5).lowercase(Locale.ROOT)
        fun bound(){
            check(row.state=="VERIFIED"&&row.receiptValid&&row.uri==NexusLibraryProvider.uriFor(context,sha).toString())
            check(boundBrowser(context,row,NduSettings.browserForReceipt(context,row.scope),registry)==browser)
            check(registry.hasVerifiedCloudLocation(browser,fsId,path,row.size,md5,sha))
        }
        bound()
        val client=FgTeraboxClient.forScope(context,browser)
        client.requireScope(browser)
        val pin=pin(row,client.selectedFileDetails(path))
        client.requireScope(browser)
        bound()
        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(browser,pin)
        val scoped=FgTeraboxDocumentsProvider.scopedFile(uri)
        check(scoped.scope==browser&&scoped.path==pin.path&&scoped.size==pin.size)
        check(FgTeraboxDocumentsProvider.revisionForUri(uri)?.suffix()==pin.suffix())
        return uri
    }

    /** Resolution is repeated when the owner confirms the account dialog.
     * Never substitute the currently selected account or infer one from a
     * matching file name, SHA, label, or a one-element account list. */
    fun reconnectTarget(activity:Activity,shown:UnifiedDownloadsUi.NexusQueueEntry):FgTeraboxClient.Account{
        check(shown.reconnectPublication)
        val row=NduCloudQueue(activity).use{checkNotNull(it.publication(checkNotNull(shown.publicationId)))}
        val fresh=UnifiedDownloadsUi.publicationEntries(activity,listOf(row)).single()
        check(shown.sameReconnectSubject(fresh))
        val browser=checkNotNull(fresh.publicationBrowser)
        check(NexusCloudPublication.hasUploadAccount(activity,browser))
        check(NduSettings.browserForReceipt(activity,row.scope)==browser)
        return FgTeraboxClient.accounts(activity).single{it.scope==browser}
    }

    /** The archive and the live board dispatch through the same exact
     * callback. A change to account, folder, receipt or failure invalidates
     * the displayed action. No provider lookup runs while browsing history. */
    suspend fun apply(activity:Activity,shown:UnifiedDownloadsUi.NexusQueueEntry,operation:Operation,
                      stillHere:()->Boolean){
        if(!stillHere())return
        val id=checkNotNull(shown.publicationId)
        val (entry,selected,observed)=runInterruptible(Dispatchers.IO){
            val row=NduCloudQueue(activity).use{checkNotNull(it.publication(id))}
            val entry=UnifiedDownloadsUi.publicationEntries(activity,listOf(row)).single()
            check(entry.sameSubject(shown))
            val selected=if(operation==Operation.OPEN){
                check(entry.canOpenPublication)
                resolve(activity,row,checkNotNull(entry.publicationBrowser)).also{
                    NduCloudQueue(activity).use{queue->check(queue.publication(id)==row)}
                }
            }else null
            Triple(entry,selected,row)
        }
        if(activity.isFinishing||activity.isDestroyed||!stillHere())return
        when(operation){
            Operation.OPEN->NexusFileOpen.openSaved(activity,checkNotNull(selected),entry.mime,entry.title)
            Operation.PAUSE->runInterruptible(Dispatchers.IO){
                NduCloudQueue(activity).use{queue->
                    check(queue.command(observed,NduCloudQueue.PublicationAction.PAUSE))
                }
            }
            Operation.CANCEL->runInterruptible(Dispatchers.IO){checkNotNull(entry.remove).invoke()}
            Operation.PRIMARY->{
                val action=checkNotNull(entry.perform)
                if(entry.actionLabel=="Map destination")action()
                else runInterruptible(Dispatchers.IO){action()}
            }
        }
    }
}
