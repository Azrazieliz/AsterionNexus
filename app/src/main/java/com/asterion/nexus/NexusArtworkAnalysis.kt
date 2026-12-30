package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.provider.OpenableColumns
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.util.concurrent.Executors

/** Analyse the selected original using Core's native multi-stage Fusion workflow. */
internal object NexusArtworkAnalysis {
    private val worker = Executors.newSingleThreadExecutor()

    fun show(activity: Activity, uri: Uri, mime: String, name: String) {
        val dialog = AlertDialog.Builder(activity).setTitle(name)
            .setMessage("Reading the selected artwork for analysis")
            .setPositiveButton("Hide", null).show()
        worker.execute {
            val result = runCatching { analyze(activity, uri, mime, name) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val report = result.getOrElse { it.message?.take(200) ?: "Artwork analysis could not start." }
                if (dialog.isShowing) dialog.setMessage(report)
            }
        }
    }

    internal fun register(activity: Activity, uri: Uri, mime: String, name: String): Int =
        register(activity,uri,mime,name,null)

    // The opening screen can show a retained score before Core is ready.
    // Reuse only this attempt's live, account-checked receipt; don't make a
    // parallel fileDetails call, infer a manual rating or retain the receipt.
    internal fun register(activity: Activity, uri: Uri, mime: String, name: String,
                          onCloudRating:((String)->Unit)?): Int =
        registerSelection(activity,uri,mime,name,onCloudRating).id

    // A selected Library location is a source identity, like a pinned cloud
    // account. A content rating can follow bytes, but a SHA match in another
    // location must never choose the Core record to read, analyse or edit.
    internal fun lookupSha(sha:String?,cloud:Boolean,locationSelected:Boolean):String? =
        if(cloud||locationSelected)null else sha

    internal data class Selection(val id:Int,val pin:StandaloneRuntime.NexusRatingSource,
                                  val remote:NexusCloudOperations.Remote?,val locationSelected:Boolean)

    internal fun registerSelection(activity:Activity,uri:Uri,mime:String,name:String,
                                   onCloudRating:((String)->Unit)?,expected:Selection?=null):Selection {
        val context = activity.applicationContext
        val resolver = context.contentResolver
        val cloud = uri.authority == FgTeraboxDocumentsProvider.AUTHORITY
        fun ensureActive(){
            if(Thread.currentThread().isInterrupted||activity.isFinishing||activity.isDestroyed)
                throw java.io.InterruptedIOException("Artwork registration cancelled")
        }
        ensureActive()
        val remote=if(cloud)NexusCloudIdentity.selected(context,uri,requireChecksum=false) else null
        val stored=remote?.let{NexusCloudIdentity.boundArtwork(context,uri,it)}
        // The catalogue uses the stable scoped document ID. A versioned
        // viewer URI is an admission pin, not a second Core image identity.
        val canonical=remote?.let{FgTeraboxDocumentsProvider.uriForAccount(it.account,it.path,it.bytes).toString()}
        var coreUri=stored?.uri?:canonical?:uri.toString()
        val (folder, length) = if (cloud) {
            val file = FgTeraboxDocumentsProvider.scopedFile(uri)
            val client = FgTeraboxClient.forScope(context, file.scope)
            client.requireScope(file.scope)
            if(NexusCardMarker.possible(mime,name))NexusCardMarker.requireArtwork(context,uri,remote)
            require(NexusFolderPolicy.visible("Gallery", file.path, mime, false)) { "This file belongs in Assets/Files." }
            val parent = file.path.substringBeforeLast('/').ifEmpty { "/" }
            FgTeraboxDocumentsProvider.folderUriForAccount(file.scope, parent).toString() to file.size
        } else {
            if(NexusCardMarker.possible(mime,name))NexusCardMarker.requireArtwork(context,uri,null)
            val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
            } ?: 0L
            "" to size
        }
        require(length > 0) { "The original file size is unavailable." }
        ensureActive()
        // Only a fully validated source binding can contribute an early
        // catalogue score. An absent binding is not an unrated artwork.
        if(remote!=null&&onCloudRating!=null&&stored!=null){
            FgTeraboxClient.forScope(context,remote.account).requireScope(remote.account)
            onCloudRating(if(PersonalRating.isScore(stored.manual))"Personal rating: ${stored.manual}/100"
                else "Personal rating: Unrated")
        }
        StandaloneRuntime.initialize(context)
        ensureActive()
        val sha=when{
            remote!=null->NexusCloudIdentity.knownForSelected(context,uri,remote,allowLocalRead=false)
            uri.authority==activity.packageName+".library"&&uri.pathSegments.firstOrNull()=="original"->
                NexusLibraryProvider.selectedOriginal(context,uri).sha256
            else->null
        }
        // A byte-identical original in another cloud account can share content
        // evidence, but it is not the selected source. Keep its Core identity
        // and Review location pinned to this account's exact original URI.
        ensureActive()
        val locationSelected=uri.authority==activity.packageName+".library"&&uri.getQueryParameter("location")!=null
        // The metadata cursor may be days behind a newly selected original.
        // Admit the exact live object through normal Core catalogue rules,
        // without advancing the cursor, doing recognition, or copying bytes.
        if(remote!=null&&stored==null&&remote.md5.isNotEmpty()){
            val client=FgTeraboxClient.forScope(context,remote.account)
            val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
            val selected=NexusViewerOriginalPin().bind(remote.account,remote.path,remote.bytes,requested,
                client.selectedFileDetails(remote.path))
            check(selected.revision.objectId==remote.fsId&&selected.md5==remote.md5){"Original changed during registration"}
            val canonicalUri=checkNotNull(canonical)
            val stable=StandaloneRuntime.nexusArtworkId(canonicalUri,null)
            val provisional=if(canonicalUri!=uri.toString())StandaloneRuntime.nexusArtworkId(uri.toString(),null)else stable
            // Do not create a second row over historical unbound recognition.
            check(provisional==null||stable==provisional){"Previous artwork identity requires catalogue reconciliation"}
            val parent=remote.path.substringBeforeLast('/').ifEmpty{"/"}
            val catalogue=StandaloneRuntime.nexusArtworkCatalogStore()
            val admitted=catalogue.admitSelected(com.ailm.android.runtime.NexusArtworkCatalogEntry(
                remote.account,remote.path,remote.fsId,canonicalUri,
                FgTeraboxDocumentsProvider.folderUriForAccount(remote.account,"/").toString(),
                FgTeraboxDocumentsProvider.folderUriForAccount(remote.account,parent).toString(),
                remote.path.substringAfterLast('/'),mime,remote.bytes,selected.revision.modified,remote.md5
            )){
                ensureActive()
                client.requireScope(remote.account)
                true
            }
            check(admitted.conflicts==0&&admitted.excluded==0){"Selected artwork is unavailable to the active catalogue"}
            client.requireScope(remote.account)
        }
        val existing=if(stored!=null)stored.imageId else if(remote!=null){
            val stable=StandaloneRuntime.nexusArtworkId(coreUri,null)
            val provisional=if(coreUri!=uri.toString())StandaloneRuntime.nexusArtworkId(uri.toString(),null)else stable
            check(stable==null||provisional==null||stable==provisional){"Multiple Core identities require review"}
            // Preserve a previously saved provisional row rather than
            // creating a second alias. The importer can adopt its identity.
            if(stable==null&&provisional!=null)coreUri=uri.toString()
            stable?:provisional
        }else StandaloneRuntime.nexusArtworkId(coreUri,lookupSha(sha,cloud,locationSelected))
        // An open metadata pane is pinned to one catalogue item. Do not
        // register a replacement or adopt its rating after a changed lookup.
        check(expected==null||(existing==expected.id&&remote==expected.remote&&locationSelected==expected.locationSelected)){
            "Artwork selection changed. Reopen metadata."
        }
        val id=existing?:StandaloneRuntime.nexusRegisterSelectedArtwork(coreUri,folder,name,mime,length)
        ensureActive()
        val localSource=if(remote==null)checkNotNull(StandaloneRuntime.nexusLocalRatingSource(id,coreUri,sha)){
            "Original changed or is outside the active Library. Reopen metadata."
        }else null
        if(remote!=null)check(StandaloneRuntime.nexusArtworkCatalogStore().matchesOriginal(
            id,remote.account,remote.path,remote.fsId,remote.md5)){"Original changed during registration"}
        val pin=localSource?:checkNotNull(StandaloneRuntime.nexusRatingSource(id))
        check((remote==null||pin.uri==coreUri)&&(pin.bytes==null||pin.bytes==length)&&
            (expected==null||expected.pin.matchesRevision(pin))){"Original changed. Reopen metadata."}
        // Adopt a previously saved verified file rating only if Core does not
        // already contain a manual rating. Conflicting scores remain intact.
        if(sha!=null){
            val registry=NexusRegistry(context)
            val saved=registry.fileRating(sha)
            val observedAt=registry.fileRatingObservedAt(sha,saved)
            if(PersonalRating.isScore(saved)&&observedAt!=null){
                if(remote!=null&&onCloudRating!=null){
                    ensureActive()
                    FgTeraboxClient.forScope(context,remote.account).requireScope(remote.account)
                    val label=stored?.manual?.takeIf(PersonalRating::isScore)?.let{"Personal rating: $it/100"}
                    onCloudRating((label?.plus(" · ") ?: "")+"Saved content rating: $saved/100")
                }
                val native=StandaloneRuntime.manualArtworkRating(id)
                if(!PersonalRating.isScore(native)){
                    ensureActive()
                    val adopted=StandaloneRuntime.adoptNexusRatingIfUnset(id,saved,observedAt){
                        when{
                            remote==null->localSource!=null&&StandaloneRuntime.nexusRatingSource(id)==localSource
                            StandaloneRuntime.nexusArtworkCatalogStore().matchesVerifiedBoundOriginal(id,coreUri,
                                remote.account,remote.path,remote.fsId,remote.bytes,remote.md5)->true
                            else->StandaloneRuntime.nexusArtworkFingerprintMatches(id,coreUri,sha)
                        }
                    }
                    // If the original is not yet provably associated with Core,
                    // retain the content rating until the catalogue reconciles it.
                    if(adopted&&StandaloneRuntime.manualArtworkRating(id)==saved&&
                        (localSource==null||StandaloneRuntime.nexusRatingSource(id)==localSource))
                        registry.clearFileRatingIf(sha,saved,observedAt)
                }
            }
        }
        check(pin.matchesRevision(StandaloneRuntime.nexusRatingSource(id))){"Original changed. Reopen metadata."}
        return Selection(id,pin,remote,locationSelected)
    }

    internal fun analyze(activity: Activity, uri: Uri, mime: String, name: String, expected:Selection?=null): String {
        val selected=registerSelection(activity,uri,mime,name,null,expected)
        val response=StandaloneRuntime.runSelectedArtworkWorkflow(selected.id,selected.pin)
        // The metadata pane refreshes its own evidence below the compact
        // status. The standalone dialog must use the same scoped projection,
        // never the unfiltered subject cache or a previous run's observations.
        val retained=if(expected!=null||response["ok"]!=true)null else try{
            StandaloneRuntime.nexusRetainedEvidence(activity,selected.id,selected.pin.uri)
        }catch(_:Exception){null}
        if(selected.locationSelected)NexusLibraryProvider.selectedOriginal(activity,uri)
        selected.remote?.let{remote->
            FgTeraboxClient.forScope(activity,remote.account).requireScope(remote.account)
            check(StandaloneRuntime.nexusArtworkCatalogStore().matchesOriginal(
                selected.id,remote.account,remote.path,remote.fsId,remote.md5)){"Artwork source changed. Reopen metadata."}
        }
        check(selected.pin.matchesRevision(StandaloneRuntime.nexusRatingSource(selected.id))){
            "Artwork source changed. Reopen metadata."
        }
        return report(response,retained)
    }

    internal fun report(response:Map<String,Any>,retained:StandaloneRuntime.RetainedArtworkEvidence?):String =
        buildString {
            // Lead with pending work even when no subjects were extracted or
            // the sheet only has room for a few lines of status.
            val ok=response["ok"]==true
            append(when(response["automation_state"]){
                "review_pending"->"Review pending. Open Organising → Review."
                "retry_required"->"Analysis needs a retry."
                "waiting_for_knowledge"->"Analysis is waiting for reference knowledge."
                "complete"->if(ok)"Analysis complete." else "Analysis incomplete."
                else->if(ok)"Analysis response" else "Analysis unavailable."
            })
            response["message"]?.toString()?.trim()?.takeIf{it.isNotEmpty()}?.let{append("\n"+it.take(200))}
            if(ok&&retained!=null){
                append("\n\nRetained evidence · "+retained.provenance)
                if(retained.identities.isNotEmpty())append("\nIdentity: "+retained.identities.joinToString())
                if(retained.tags.isNotEmpty())append("\nCanonical tags: "+retained.tags.joinToString())
            }
        }
}
