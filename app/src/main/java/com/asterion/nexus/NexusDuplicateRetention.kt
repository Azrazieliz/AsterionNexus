package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AppPower
import com.ailm.android.runtime.DuplicateCopies
import com.ailm.android.runtime.DuplicateRetention
import com.openlocal.office.core.FgTeraboxClient

/** Only a Nexus-managed unpinned acquisition can yield its offline bytes
 * to this exact verified TeraBox survivor. Never delete an independent
 * device document, a second provider original, or a remote object. */
internal class NexusDuplicateRetention(private val context:Context):DuplicateRetention {
    private fun local(copies:DuplicateCopies):NexusRegistry.Item {
        check(copies.current())
        val keeper=copies.keeper
        val donor=copies.donor
        val item=NexusLibraryProvider.selectedOriginal(context,android.net.Uri.parse(donor.uri))
        check(donor.account==null && donor.sha256==item.sha256 && item.sourceKind!="cloud-verified" &&
            (donor.uri==NexusLibraryProvider.uriFor(context,item.sha256).toString() ||
                donor.uri==NexusLibraryProvider.uriForItem(context,item).toString()))
        check(keeper.account!=null && keeper.remoteId!=null && keeper.path!=null &&
            keeper.checksum?.matches(Regex("[a-f0-9]{32}"))==true &&
            keeper.sha256==item.sha256 && donor.bytes==item.length && keeper.bytes==item.length)
        return item
    }

    private fun matches(copies:DuplicateCopies,remote:NexusRegistry.RemoteLocation):Boolean {
        val pin=copies.keeper
        return pin.account==remote.account && pin.path==remote.path && pin.remoteId==remote.fsId &&
            pin.checksum==remote.md5 && pin.sha256==remote.sha256 && pin.bytes==remote.length
    }

    // Review selects an exact survivor, not a row in the capped storage
    // chooser. A later publication of the same bytes must not displace it.
    private fun survivor(copies:DuplicateCopies):NexusRegistry.RemoteLocation {
        val item=local(copies)
        val account=checkNotNull(copies.keeper.account)
        val id=checkNotNull(copies.keeper.remoteId)
        val registry=NexusRegistry(context)
        check(registry.localPresent(item) && FgTeraboxClient.accounts(context).any{it.scope==account})
        return checkNotNull(registry.cleanupCandidate(item.sha256,account,id)).also { check(matches(copies,it)) }
    }

    override fun powerGate():()->Boolean {
        val ticket=AppPower.ticket()
        return {AppPower.current(context,ticket)}
    }

    override fun eligible(copies:DuplicateCopies):Boolean = runCatching {
        survivor(copies)
        true
    }.getOrDefault(false)

    override fun isOffline(copies:DuplicateCopies,active:()->Boolean):Boolean {
        check(active())
        val item=local(copies)
        val registry=NexusRegistry(context)
        if(registry.localPresent(item)) {
            check(active() && registry.verifyOriginal(item) && active() && copies.current())
            return true
        }
        val retained=checkNotNull(registry.evictedLocation(item))
        check(matches(copies,retained) && active())
        val current=NexusCloudOperations.inspect(context,retained.account,retained.path)
        check(current.fsId==retained.fsId && current.md5==retained.md5 && current.bytes==retained.length)
        check(active() && copies.current())
        return false
    }

    override fun release(copies:DuplicateCopies,active:()->Boolean) {
        check(active())
        val selected=survivor(copies)
        val folder=selected.path.substringBeforeLast('/').ifEmpty{"/"}
        NexusPublicationLock.withFolderLock(context.filesDir,selected.account,folder,{!active()}){
            check(!NexusCloudTreeOrganization.conflicts(context,selected.account,listOf(selected.path)))
            val proof=NexusCloudRetention.verify(context,selected){!active()}
            check(matches(copies,proof.remote))
            NexusCloudPublication.withArtworkIntakeLock(context) {
                check(active() && copies.current())
                // A stop or stale pair during the final local rehash is a
                // veto right up to unlink, not just at the start of cleanup.
                NexusCloudRetention.evictLocked(context,proof){!active() || !copies.current()}
            }
        }
    }

    override fun restore(copies:DuplicateCopies,active:()->Boolean) {
        val item=local(copies)
        val remote=checkNotNull(NexusRegistry(context).evictedLocation(item))
        check(matches(copies,remote) && active())
        val ticket=AppPower.ticket()
        val authorised={active()&&AppPower.current(context,ticket)}
        NexusCloudOperations.restoreDuplicate(context,item,remote,authorised){authorised() && copies.current()}
    }
}
