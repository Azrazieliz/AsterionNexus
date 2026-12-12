package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.provider.OpenableColumns
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.KoikatsuCards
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
                          onCloudRating:((String)->Unit)?): Int {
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
        val coreUri=stored?.uri?:uri.toString()
        val (folder, length) = if (cloud) {
            val file = FgTeraboxDocumentsProvider.scopedFile(uri)
            val client = FgTeraboxClient.forScope(context, file.scope)
            client.requireScope(file.scope)
            if (mime == "image/png" && KoikatsuCards.isCharacterCard(file.size) { offset, count ->
                    ensureActive()
                    client.readRange(file.path, offset, count,file.size,FgTeraboxDocumentsProvider.revisionForUri(uri))
                }) throw IllegalArgumentException("Koikatsu character card. Find its specialist actions in Assets/Files.")
            require(NexusFolderPolicy.visible("Gallery", file.path, mime, false)) { "This file belongs in Assets/Files." }
            val parent = file.path.substringBeforeLast('/').ifEmpty { "/" }
            FgTeraboxDocumentsProvider.folderUriForAccount(file.scope, parent).toString() to file.size
        } else {
            if (mime == "image/png" && KoikatsuCards.isCharacterCard(context, uri))
                throw IllegalArgumentException("Koikatsu character card. Find its specialist actions in Assets/Files.")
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
            onCloudRating(if(stored.manual in 0..100)"Personal rating: ${stored.manual}/100"
                else "Personal rating: Unrated")
        }
        StandaloneRuntime.initialize(context)
        ensureActive()
        val sha=when{
            remote!=null->NexusCloudIdentity.knownForSelected(context,uri,remote,allowLocalRead=false)
            uri.authority==activity.packageName+".library"->NexusRegistry(context).find(uri.lastPathSegment)?.sha256
            else->null
        }
        // A byte-identical original in another cloud account can share content
        // evidence, but it is not the selected source. Keep its Core identity
        // and Review location pinned to this account's exact original URI.
        ensureActive()
        val id=stored?.imageId?:StandaloneRuntime.nexusArtworkId(uri.toString(),if(cloud)null else sha)
            ?:StandaloneRuntime.nexusRegisterSelectedArtwork(uri.toString(),folder,name,mime,length)
        ensureActive()
        if(remote!=null)check(StandaloneRuntime.nexusArtworkCatalogStore().matchesOriginal(
            id,remote.account,remote.path,remote.fsId,remote.md5)){"Original changed during registration"}
        // Adopt a previously saved verified file rating only if Core does not
        // already contain a manual rating. Conflicting scores remain intact.
        if(sha!=null){
            val registry=NexusRegistry(context)
            val saved=registry.fileRating(sha)
            if(saved>=0){
                if(remote!=null&&onCloudRating!=null){
                    ensureActive()
                    FgTeraboxClient.forScope(context,remote.account).requireScope(remote.account)
                    val label=stored?.manual?.takeIf{it in 0..100}?.let{"Personal rating: $it/100"}
                    onCloudRating((label?.plus(" · ") ?: "")+"Saved content rating: $saved/100")
                }
                val native=StandaloneRuntime.manualArtworkRating(id)
                if(native<0){
                    ensureActive()
                    val adopted=StandaloneRuntime.adoptNexusRatingIfUnset(id,saved){
                        when{
                            remote==null->true
                            StandaloneRuntime.nexusArtworkCatalogStore().matchesVerifiedBoundOriginal(id,coreUri,
                                remote.account,remote.path,remote.fsId,remote.bytes,remote.md5)->true
                            else->StandaloneRuntime.nexusArtworkFingerprintMatches(id,coreUri,sha)
                        }
                    }
                    // If the original is not yet provably associated with Core,
                    // retain the content rating until the catalogue reconciles it.
                    if(adopted&&StandaloneRuntime.manualArtworkRating(id)==saved)registry.clearFileRatingIf(sha,saved)
                }
            }
        }
        return id
    }

    internal fun analyze(activity: Activity, uri: Uri, mime: String, name: String): String {
        val id=register(activity,uri,mime,name)
        val response = StandaloneRuntime.runAutonomousImageWorkflow(mapOf("image_id" to id,
            "retain_original_location" to true, "independent_request" to true))
        val details = StandaloneRuntime.viewerDetails(id)
        return buildString {
            append(response["message"]?.toString()?.take(200) ?: if (response["ok"] == true)
                "Artwork analysis finished." else "Artwork analysis is unavailable.")
            if (response["ok"] == true && details != null) {
                for (subject in details.subjects) {
                    append("\n\n")
                    append(subject.identity ?: "Subject " + (subject.index + 1))
                    if (subject.tags.isNotEmpty()) append("\n" + subject.tags.values.distinct().joinToString(", "))
                }
                if (response["automation_state"] == "review_pending") append("\n\nReview the outstanding observations in Organising.")
            }
        }
    }
}
