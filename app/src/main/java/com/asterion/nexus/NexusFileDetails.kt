package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating

import android.app.Activity
import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import com.ailm.android.runtime.NexusMetadataRead

/** Opened-file metadata only. Core's existing manual preference remains
 * authoritative for mapped artwork. Other verified contents use a SHA identity
 * independent of display name or storage location, never a path-based rating.
 */
object NexusFileDetails {
    private val worker=Executors.newSingleThreadExecutor()
    internal val ratingRevision=androidx.compose.runtime.mutableIntStateOf(0)
    private val openSheets=androidx.compose.runtime.mutableStateMapOf<Uri,Int>()
    internal fun sheetOpen(uri:Uri)=(openSheets[uri]?:0)>0
    private val design=com.azrael.pixivdumpsync.NocturneDesign
    private fun section(body:LinearLayout,label:String){
        val activity=body.context
        val heading=design.text(activity,label,15f,design.white,true).apply{
            includeFontPadding=false
            setPadding(0,design.px(activity,18),0,design.px(activity,8))
        }
        body.addView(heading,design.lp(activity))
    }
    private fun styleActions(body:LinearLayout){
        val context=body.context
        for(i in 0 until body.childCount){
            val button=body.getChildAt(i) as? android.widget.Button?:continue
            button.isAllCaps=false;button.textSize=14f;button.gravity=android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            button.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.NORMAL)
            button.minHeight=design.px(context,48)
            button.maxLines=2;button.ellipsize=android.text.TextUtils.TruncateAt.END
            button.setPadding(design.px(context,14),design.px(context,10),design.px(context,14),design.px(context,10))
            button.background=design.touch(context,design.raised,14,design.border)
            button.setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(design.subdued,design.white)))
            button.layoutParams=design.lp(context,4,4)
        }
    }
    /** Contextual actions are ordinary owner operations, not the catalogue
     * worker's tool inventory. Keep underlying services available to Core. */
    private fun groupActions(body:LinearLayout,type:String,embedded:Boolean=false){
        val actions=(0 until body.childCount).mapNotNull{body.getChildAt(it) as? android.widget.Button}
        actions.forEach{body.removeView(it)}
        val allowed=buildList{
            if(type.startsWith("image/"))addAll(listOf("Artwork metadata","Find similar artwork","Find exact copies"))
            if(NexusBookIndex.supported(type))addAll(listOf("Translation & book tools","Translation","Series lore & terminology"))
            if(type=="application/pdf")add("Edit PDF copy")
            addAll(listOf("Extract archive","Move or rename","Organize selected file","Delete selected original","About deleting this file"))
            // Explicit uploads of derived/local originals remain available.
            add("Upload to TeraBox")
        }
        for(label in allowed)actions.filter{it.text.toString()==label}.forEach{body.addView(it)}
    }

    /** Local eligibility is independent of whether a destination account
     * is connected. Don't publish a cloud pin as a local upload choice or
     * mistake an unreadable private copy for an account problem. */
    private fun bindUpload(activity:Activity,uri:Uri,button:android.widget.Button,
                           reads:kotlinx.coroutines.CoroutineScope,visible:()->Boolean,close:()->Unit){
        val receipt=uri.getQueryParameter("localReceipt")=="1"
        fun current()=!activity.isFinishing&&!activity.isDestroyed&&visible()
        fun checkCopy(){
            if(!current())return
            button.isEnabled=false
            button.text="Checking local copy…"
            reads.launch{
                try{
                    val (selected,edition)=NexusMetadataRead.read{
                        val app=activity.applicationContext
                        val completed=runCatching{NexusMediaEditionUpload.resolve(app,uri)}.getOrNull()
                        if(completed!=null)completed to true else
                            checkNotNull(NexusPhoneUpload.library(app,uri).registered) to false
                    }
                    if(!current())return@launch
                    button.text="Upload to TeraBox"
                    button.setOnClickListener{
                        if(current()){
                            close()
                            if(edition)NexusPhoneUploadActions.offerEdition(activity,uri)
                            else NexusPhoneUploadActions.offerLibrary(activity,uri,selected)
                        }
                    }
                    button.isEnabled=true
                    button.visibility=android.view.View.VISIBLE
                }catch(cancelled:CancellationException){throw cancelled}
                catch(refused:NexusPhoneUpload.Refused){
                    if(current()&&receipt){
                        button.text="Why upload is unavailable"
                        button.setOnClickListener{if(current())NexusPhoneUploadActions.notice(activity,refused.reason)}
                        button.isEnabled=true
                    }
                }catch(_:Exception){
                    if(current()&&receipt){
                        button.text="Couldn’t check local copy · Retry"
                        button.setOnClickListener{checkCopy()}
                        button.isEnabled=true
                    }
                }
            }
        }
        checkCopy()
    }

    private data class Target(val sha:String?,val coreId:Int?,val remote:NexusCloudOperations.Remote?=null,
                              val boundCloud:Boolean=false,val coreUri:String?=null,val retainedManual:Int?=null,
                              val localSource:StandaloneRuntime.NexusRatingSource?=null,
                              val cloudModified:Long=0L)
    private data class Scores(val manual:Int,val previous:Int?=null,val conflict:Boolean=false,val cleared:Boolean=false)
    private fun identify(activity:Activity,uri:Uri,mime:String,metadataOnly:Boolean=false):Target {
        val registry=NexusRegistry(activity)
        val cloudPin=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            val client=com.openlocal.office.core.FgTeraboxClient.forScope(activity,file.scope)
            client.requireScope(file.scope)
            NexusViewerOriginalPin().bind(file.scope,file.path,file.size,
                FgTeraboxDocumentsProvider.revisionForUri(uri),client.selectedFileMetadata(file.path)).also{
                client.requireScope(file.scope)
            }
        }else null
        val remote=cloudPin?.let{NexusCloudOperations.Remote(it.account,it.revision.objectId,
            it.revision.path,it.revision.size,it.md5)}
        val cloudModified=cloudPin?.revision?.modified?:0L
        val stored=if(remote!=null&&mime.startsWith("image/"))
            NexusCloudIdentity.boundArtwork(activity,uri,remote) else null
        val sha=if(uri.authority==activity.packageName+".library"&&
            uri.pathSegments.size==2&&uri.pathSegments[0]=="original"){
            val item=NexusLibraryProvider.selectedOriginal(activity,uri)
            item.sha256
        }else if(remote!=null){
            NexusCloudIdentity.knownForSelected(activity,uri,remote,
                allowLocalRead=false)
        }else if(!metadataOnly&&uri.authority in setOf("com.android.externalstorage.documents",
                "com.android.providers.media.documents","media")){
            // Local authorized content only: no whole-cloud-file downloads for ratings.
            val opened=(activity as? NexusReaderActivity)?.openedRatingRevision(uri)
            NexusLocalRatingSource.digest(opened,{NexusDeviceRevision.read(activity.applicationContext,uri)}){
                activity.contentResolver.openInputStream(uri)
            }
        }else null
        if(remote!=null&&sha!=null&&!metadataOnly&&registry.cloudObjectRating(remote.account,remote.fsId,remote.bytes,cloudModified,remote.md5)!=null)registry.resolveCloudObjectRating(remote.account,remote.fsId,
            remote.bytes,cloudModified,remote.md5,sha)
        if(stored!=null)return Target(sha,stored.imageId,remote,true,stored.uri,stored.manual,cloudModified=cloudModified)
        // A new cloud original may not have a Core row yet. That is not
        // a prerequisite for personal metadata; acquisition can join it later.
        if(remote!=null&&sha==null)return Target(null,null,remote,cloudModified=cloudModified)
        var bound=false
        val runtimeReady=com.ailm.android.startup.AppBootstrap.isRuntimeInitialized()
        val core=if(mime.startsWith("image/")&&
            (!metadataOnly||runtimeReady&&(sha!=null||remote!=null))&&
            (remote==null||sha!=null||runtimeReady)){
            StandaloneRuntime.initialize(activity.applicationContext)
            val locationSelected=uri.authority==activity.packageName+".library"&&uri.getQueryParameter("location")!=null
            val id=StandaloneRuntime.nexusArtworkId(uri.toString(),
                NexusArtworkAnalysis.lookupSha(sha,remote!=null,locationSelected))
            if(remote!=null&&id!=null){
                val catalogue=StandaloneRuntime.nexusArtworkCatalogStore()
                check(catalogue.matchesOriginal(id,remote.account,remote.path,remote.fsId,remote.md5)){
                    "Selected artwork identity changed; reopen after catalogue reconciliation"
                }
                bound=catalogue.matchesVerifiedBoundOriginal(id,uri.toString(),remote.account,remote.path,
                    remote.fsId,remote.bytes,remote.md5)
                // Never let SHA lookup select a byte-identical image from a
                // different account. A legacy path alone is insufficient.
                id.takeIf{bound || (sha!=null&&StandaloneRuntime.nexusArtworkFingerprintMatches(id,uri.toString(),sha))}
            }else id
        }else null
        val localSource=if(core!=null&&remote==null)
            checkNotNull(StandaloneRuntime.nexusLocalRatingSource(core,uri.toString(),sha)){
                "Original changed or is no longer available. Reopen details."
            } else null
        return Target(sha,core,remote,bound,coreUri=localSource?.uri,localSource=localSource,cloudModified=cloudModified)
    }
    private fun read(activity:Activity,uri:Uri,target:Target):Scores{
        val registry=NexusRegistry(activity);val remote=target.remote
        val generic=registry.galleryRatingDecisions(target.sha,remote?.account,remote?.fsId?:0L,
            remote?.bytes?:0L,target.cloudModified,remote?.md5).map{PersonalRating.Decision(it.score,it.observedAt)}+
            listOfNotNull(target.sha?.let{NexusGalleryEditionFacts.retained(activity,it)?.decision})
        fun settle(decisions:List<PersonalRating.Decision>,historical:Int?=null):Scores{
            val latest=decisions.maxOfOrNull{it.observedAt}
            val atLatest=decisions.filter{it.observedAt==latest}.map{it.score}.distinct()
            if(atLatest.size>1)return Scores(PersonalRating.UNRATED,conflict=true)
            val effective=atLatest.singleOrNull()
            val previous=(decisions.sortedByDescending{it.observedAt}.map{it.score}+listOfNotNull(historical)).firstOrNull{
                PersonalRating.isScore(it)&&it!=effective
            }
            return Scores(effective?:PersonalRating.UNRATED,previous,cleared=effective==PersonalRating.UNRATED)
        }
        val core=target.coreId?:return settle(generic)
        val stored=if(target.boundCloud&&remote!=null){
            NexusCloudIdentity.boundArtwork(activity,uri,remote).also{
                check(it!=null&&it.imageId==core&&it.uri==target.coreUri){"Rating source changed. Reopen the original."}
            }
        }else null
        val native=if(stored!=null)stored.decision else{
            val expected=target.localSource?:checkNotNull(StandaloneRuntime.nexusRatingSource(core))
            if(remote!=null)check(StandaloneRuntime.nexusArtworkFingerprintMatches(core,uri.toString(),
                target.sha?:error("Missing verified fingerprint"))){"Rating source changed. Reopen the original."}
            StandaloneRuntime.nexusCurrentArtworkRatingDecision(core,expected)
        }
        val historical=stored?.manual?:target.retainedManual?:StandaloneRuntime.manualArtworkRating(core)
        // Never resurrect an earlier score as current after an explicit clear.
        // A previous artwork depiction can remain inspectable without being a
        // personal judgement of its changed or unverified replacement.
        return settle(generic+listOfNotNull(native),historical)
    }
    /** Always bind a suggestion to the same selection as the manual score.
     * A remote alias is accepted only with its current authorized binding.
     * This second check is local: no network call or automatic acquisition. */
    private fun suggestion(activity:Activity,uri:Uri,identity:Target):StandaloneRuntime.GalleryRatingSuggestion?{
        fun exactGeneric():StandaloneRuntime.GalleryRatingSuggestion?=identity.sha?.let{sha->
            NexusPreferenceEvidence.galleryAssessment(activity,sha){
                val remote=identity.remote
                when{
                    remote!=null->NexusCloudIdentity.knownForSelected(activity,uri,remote,allowLocalRead=false)==sha
                    uri.authority==activity.packageName+".library"->NexusLibraryProvider.selectedOriginal(activity,uri).sha256==sha
                    else->(activity as? NexusReaderActivity)?.openedRatingRevision(uri)?.let{
                        it==NexusDeviceRevision.read(activity.applicationContext,uri)
                    }?:true
                }
            }
        }
        val id=identity.coreId?:return exactGeneric()
        val remote=identity.remote
        val assessment=StandaloneRuntime.nexusRetainedRatingAssessment(activity,id,identity.coreUri?:uri.toString())
        identity.localSource?.let{check(StandaloneRuntime.nexusRatingSource(id)==it)}
        if(remote!=null){
            com.openlocal.office.core.FgTeraboxClient.forScope(activity,remote.account).requireScope(remote.account)
            if(identity.boundCloud){
                val selected=NexusCloudIdentity.boundArtwork(activity,uri,remote)
                check(selected!=null&&selected.imageId==id&&selected.uri==(identity.coreUri?:uri.toString()))
            }else{
                check(StandaloneRuntime.nexusArtworkFingerprintMatches(id,uri.toString(),
                    identity.sha?:error("Missing verified fingerprint")))
            }
        }
        // A Core catalogue row does not make the common exact-original
        // learner unavailable. Use the existing verified generic work if
        // native personal inputs are missing or legitimately abstain. A
        // source conflict above still fails; it is not an alternate lookup.
        return assessment?:exactGeneric()
    }

    /** Read an existing manual rating only. Revealing metadata must not
     * hash an unindexed local file or start the recognition runtime. */
    private fun signedRating(score:Int)=if(score>0)"+$score" else if(score<0)"−"+(-score) else "0"
    internal fun ratingSummary(activity:Activity,uri:Uri,mime:String,includeEvidence:Boolean=false):String{
        val identity=identify(activity,uri,mime,metadataOnly=true)
        val scores=if(identity.sha==null&&identity.coreId==null&&identity.remote==null) null else read(activity,uri,identity)
        val forecast=if(scores!=null&&!scores.conflict&&!PersonalRating.isScore(scores.manual))
            runCatching{suggestion(activity,uri,identity)}.getOrNull() else null
        if(forecast==null&&scores?.let{!PersonalRating.isScore(it.manual)&&!it.conflict}==true)
            queueAssessment(activity,identity)
        val rating=when{
            scores?.conflict==true->"Rating: conflicting owner judgements · open Rate to resolve"
            scores!=null&&PersonalRating.isScore(scores.manual)->"Rating: ${signedRating(scores.manual)} · personal"
            forecast!=null->"Rating: ${signedRating(forecast.score)} · suggested"
            else->"Rating: assessment pending"
        }
        if(!includeEvidence)return rating
        val evidence=identity.coreId?.let{id->
            try{
                val retained=StandaloneRuntime.nexusRetainedEvidence(activity,id,identity.coreUri?:uri.toString())
                identity.localSource?.let{check(StandaloneRuntime.nexusRatingSource(id)==it)}
                if(identity.boundCloud&&identity.remote!=null&&
                    NexusCloudIdentity.boundArtwork(activity,uri,identity.remote)?.imageId!=id)null else retained
            }catch(_:Exception){null}
        }
        return buildString{
            append(rating)
            fun group(title:String,values:List<String>,empty:String?=null){
                if(values.isNotEmpty()||empty!=null)append("\n"+title+": "+values.joinToString().ifBlank{empty.orEmpty()})
            }
            if(mime.startsWith("image/")){
                group("Characters",evidence?.identities.orEmpty(),"Unconfirmed")
                group("Series",evidence?.series.orEmpty())
                group("Character attributes",evidence?.characterAttributes.orEmpty(),"Not recorded")
                group("Illustration tags",evidence?.illustrationTags.orEmpty(),"Not recorded")
                group("Content classification",evidence?.contentClassification.orEmpty())
                group("Other observations",evidence?.otherObservations.orEmpty())
                group("Unconfirmed suggestions",evidence?.analysisSuggestions.orEmpty())
                append("\nRecognition: "+(evidence?.provenance?:"Awaiting analysis"))
            }
        }
    }
    private fun queueAssessment(activity:Activity,target:Target){
        target.sha?.let{NexusLibraryPreferenceProjection.mark(activity,it,false)}
        NexusPreferenceEvidence.nudge(activity)
    }
    private fun write(activity:Activity,uri:Uri,target:Target,score:Int){
        check(PersonalRating.isInput(score))
        val registry=NexusRegistry(activity)
        if(target.coreId!=null){
            val previous=target.sha?.let{registry.fileRating(it)}?:PersonalRating.UNRATED
            val previousAt=target.sha?.let{registry.fileRatingObservedAt(it,previous)}
            StandaloneRuntime.initialize(activity.applicationContext)
            val remote=target.remote
            val saved=when{
                remote!=null&&target.boundCloud->StandaloneRuntime.setNexusBoundArtworkRating(target.coreId,score,
                    target.coreUri?:uri.toString(),remote.account,remote.path,remote.fsId,remote.bytes,remote.md5)
                remote!=null->StandaloneRuntime.setNexusFingerprintArtworkRating(target.coreId,score,uri.toString(),
                    target.sha?:error("Verified original fingerprint unavailable"))
                else->StandaloneRuntime.setSelectedArtworkRating(target.coreId,score,checkNotNull(target.localSource))
            }
            check(saved){"Core rating update failed or source identity changed"}
            val reopened=if(remote!=null&&target.coreUri!=null){
                val stored=NexusCloudIdentity.boundArtwork(activity,uri,remote)
                check(stored?.imageId==target.coreId&&stored?.uri==target.coreUri){"Rating source changed. Reopen to confirm."}
                stored?.manual
            }else StandaloneRuntime.manualArtworkRating(target.coreId)
            check(reopened==score&&
                (target.localSource==null||StandaloneRuntime.nexusRatingSource(target.coreId)==target.localSource)){
                "Rating could not be confirmed. Reopen to check."
            }
            // Do not clear a different generic score saved during a Core edit.
            if(PersonalRating.isScore(previous)&&previousAt!=null)target.sha?.let{registry.clearFileRatingIf(it,previous,previousAt)}
        }else{
            val sha=target.sha
            if(sha!=null){
                val observedMime=if(target.remote==null)runCatching{activity.contentResolver.getType(uri)}.getOrNull() else null
                registry.setObservedFileRating(sha,score,observedMime)
                check(registry.fileRating(sha)==score){"Content rating could not be confirmed. Reopen to check."}
            }else{
                val remote=checkNotNull(target.remote){"Stable file identity unavailable"}
                com.openlocal.office.core.FgTeraboxClient.forScope(activity,remote.account).requireScope(remote.account)
                registry.setCloudObjectRating(remote.account,remote.fsId,remote.bytes,target.cloudModified,remote.md5,score)
                check((registry.cloudObjectRating(remote.account,remote.fsId,remote.bytes,target.cloudModified,remote.md5)?:PersonalRating.UNRATED)==score){"Rating could not be saved"}
            }
        }
    }
    /** The viewer owns one in-place panel. It reuses the same live controls,
     * selection checks and operation listeners as non-viewer file actions. */
    internal class ViewerPanel(val rating:Boolean,private val onClose:()->Unit){
        private var cleanup:(()->Unit)?=null
        val visible get()=cleanup!=null
        fun mount(stop:()->Unit){check(cleanup==null);cleanup=stop}
        fun dispose(){val stop=cleanup;cleanup=null;stop?.invoke()}
        fun close(){if(visible){dispose();onClose()}}
    }
    internal fun show(activity:Activity,uri:Uri,mime:String,title:String,panel:ViewerPanel,
                      observed:NexusObservedDeviceImage?=null,device:NexusDeviceOrganization.RetainedDocument?=null,
                      refreshDeviceFolder:(()->Unit)?=null,cloudChanged:()->Unit={}):android.view.View =
        checkNotNull(showInternal(activity,uri,mime,title,null,panel.rating,panel,observed,device,refreshDeviceFolder,cloudChanged))

    internal fun showDevice(activity:Activity,uri:Uri,mime:String,title:String,
                            device:NexusDeviceOrganization.RetainedDocument,refresh:()->Unit,
                            changed:()->Unit){
        showInternal(activity,uri,mime,title,null,device=device,refreshDeviceFolder=refresh,changed=changed)
    }

    internal fun showCloud(activity:Activity,uri:Uri,mime:String,title:String,changed:()->Unit){
        val selected=runCatching {
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            val revision=checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(uri))
            NexusCloudTreeOrganization.Pick(file.scope,file.path,revision.objectId,false,file.size,revision.modified,revision.md5)
        }.getOrElse{
            AlertDialog.Builder(activity).setTitle("File changed").setMessage("Reopen Gallery to select its current revision.")
                .setPositiveButton("Close",null).show();return
        }
        NexusCloudTreeActions.show(activity,listOf(selected),listOf(uri),changed)
    }

    internal fun performCloudAction(activity:Activity,item:NexusGalleryItem,mode:String){
        val uri=item.uri
        val pick=runCatching{
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            val revision=checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(uri))
            NexusCloudTreeOrganization.Pick(file.scope,file.path,revision.objectId,false,file.size,revision.modified,revision.md5)
        }.getOrElse{
            AlertDialog.Builder(activity).setTitle("File changed").setMessage("Reopen Gallery to select its current revision.")
                .setPositiveButton("Close",null).show();return
        }
        NexusCloudTreeActions.performSelected(activity,listOf(pick),listOf(uri),mode,item.cloudChanged)
    }

    /** The caller must retain the exact active original while this runs.
     * Similarity is retrieval over verified library fingerprints, not an
     * unrelated search or identity correction. */
    internal suspend fun similarArtwork(activity:Activity,item:NexusGalleryItem):Boolean{
        val uri=item.uri
        val verified=kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){
            StandaloneRuntime.initialize(activity.applicationContext)
            item.deviceImage?.let{observed->
                val current=checkNotNull(NexusDeviceRevision.observe(activity,uri))
                check(observed.matches(current.size(),current.modified()))
            }
            val reopened=identify(activity,uri,item.mime)
            val id=reopened.coreId?:return@runInterruptible null
            val source=checkNotNull(StandaloneRuntime.nexusRatingSource(id))
            if(source.sha256!=null)id to source
            else StandaloneRuntime.nexusPrepareComparisonFingerprint(id,source)?.let{id to it}
        }?:return false
        if(activity.isFinishing||activity.isDestroyed)return false
        showNexusVisualComparison(activity,verified.first,verified.second)
        return true
    }

    /** Direct ordinary viewer action route. The selected original has
     * already been admitted by the viewer; no second details/action panel
     * or specialist toolbox should stand between it and Copy/Move/Delete. */
    internal fun showOrdinaryActions(activity:Activity,item:NexusGalleryItem):Boolean{
        val uri=item.uri
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            showCloud(activity,uri,item.mime,item.title,item.cloudChanged)
            return true
        }
        val retained=item.deviceDocument?.takeIf{it.matches(uri)}
        val tree=if(item.deviceDocument==null)NexusDeviceOrganization.treeFor(activity,uri) else retained?.tree
        if(tree==null)return false
        if(retained==null)NexusDeviceOrganizationActions.showDocument(activity,tree,uri,item.cloudChanged)
        else NexusDeviceOrganizationActions.show(activity,retained.tree,retained.parent,listOf(retained.pick),
            expectedEpoch=retained.epoch,refresh=item.refreshDeviceFolder?:{},changed=item.cloudChanged)
        return true
    }

    /** Internal specialist entry; never called by ordinary Gallery or viewers. */
    internal fun showSpecialist(activity:Activity,uri:Uri,mime:String?,title:String?){
        showInternal(activity,uri,mime,title,null,specialistTools=true)
    }

    @JvmStatic fun show(activity:Activity,uri:Uri,mime:String?,title:String?){
        showInternal(activity,uri,mime,title,null)
    }
    @JvmStatic fun showWithOpen(activity:Activity,uri:Uri,mime:String?,title:String?,open:Runnable){
        showInternal(activity,uri,mime,title,open)
    }
    @JvmStatic fun showRating(activity:Activity,uri:Uri,mime:String?,title:String?){
        showInternal(activity,uri,mime,title,null,ratingOnly=true)
    }
    /** Read actual original bounds; shared by both file and artwork metadata. */
    internal fun readImageGeometry(activity:Activity,uri:Uri):Pair<Int,Int>? = runCatching{
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        activity.contentResolver.openFileDescriptor(uri,"r")?.use{handle->
            BitmapFactory.decodeFileDescriptor(handle.fileDescriptor,null,bounds)
        }
        if(bounds.outWidth<=0||bounds.outHeight<=0)null else bounds.outWidth to bounds.outHeight
    }.getOrNull()

    /** Retained source-specific metadata is descriptive, not inferred taste
     * or confirmed attribution. No separate artist menu, raw source URL or
     * administrative record is exposed. */
    private fun contextualMedia(activity:Activity,uri:Uri,type:String):List<String>{
        if(type.startsWith("image/"))return emptyList()
        val cloud=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)FgTeraboxDocumentsProvider.revisionForUri(uri)else null
        val account=if(cloud!=null)FgTeraboxDocumentsProvider.scopedFile(uri).scope else null
        val native=if(cloud!=null&&account!=null)NexusNonvisualMediaObservation.retainedMetadata(activity,account,cloud)else null
        val embedded=native?.optJSONObject("embedded")
        val sha=when{
            cloud!=null&&account!=null&&cloud.size>0&&cloud.md5!=null->
                NexusCloudIdentity.knownForSelected(activity,uri,NexusCloudOperations.Remote(account,cloud.objectId,cloud.path,cloud.size,cloud.md5),allowLocalRead=false)
            uri.authority==activity.packageName+".library"->runCatching{NexusLibraryProvider.selectedOriginal(activity,uri).sha256}.getOrNull()
            else->null
        }
        val facets=sha?.let{NexusPreferenceEvidence.verifiedLibraryDescriptor(activity,it,requireCurrent=true)}?.facets.orEmpty()
        fun values(vararg keys:String)=facets.filter{it.key.lowercase(java.util.Locale.ROOT) in keys}.map{it.value}.filter{it.isNotBlank()}.distinct()
        return buildList{
            fun addValues(title:String,items:List<String>){if(items.isNotEmpty())add(title+": "+items.distinct().joinToString())}
            if(type.startsWith("audio/")){
                addValues("Title",listOfNotNull(embedded?.optString("title")?.takeIf(String::isNotBlank))+values("title"))
                addValues("Artist",listOfNotNull(embedded?.optString("artist")?.takeIf(String::isNotBlank))+values("artist","performer"))
                addValues("Genre",listOfNotNull(embedded?.optString("genre")?.takeIf(String::isNotBlank))+values("genre"))
                // Only established source tags may identify a recording's
                // performance type; never infer vocals from a filename.
                val vocal=values("arrangement","tag","vocal","instrumental").filter{it.equals("vocal",true)||it.equals("instrumental",true)||it.equals("a cappella",true)||it.equals("vocals",true)}
                addValues("Performance",vocal)
            }else{
                addValues("Series",values("series"));addValues("Characters",values("character"));addValues("Genres",values("genre"))
            }
            addValues("Tags",values("tag","attribute","theme","situation","material","classification"))
            native?.optInt("pages")?.takeIf{it>0}?.let{add("Pages: $it")}
            native?.optInt("chapters")?.takeIf{it>0}?.let{add("Chapters: $it")}
            embedded?.optString("durationMs")?.toLongOrNull()?.takeIf{it>0}?.let{ms->
                val seconds=ms/1000;add("Duration: ${seconds/60}:${(seconds%60).toString().padStart(2,'0')}")
            }
        }
    }

    internal fun describe(activity:Activity,uri:Uri,type:String):String {
        val resolver=activity.contentResolver
        val size=runCatching {
            if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
                FgTeraboxDocumentsProvider.sizeHint(uri)
            }else{
                resolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null)?.use { cursor ->
                    if(cursor.moveToFirst()&&!cursor.isNull(0))cursor.getLong(0) else -1L
                }?:-1L
            }
        }.getOrDefault(-1L)
        val geometry=if(type.startsWith("image/")) readImageGeometry(activity,uri)
            ?.let{"${it.first} × ${it.second} px"} else null
        val modified=runCatching{
            if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                FgTeraboxDocumentsProvider.revisionForUri(uri)?.modified
            else resolver.query(uri,arrayOf(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,null,null)?.use{row->if(row.moveToFirst()&&!row.isNull(0))row.getLong(0)else null}
        }.getOrNull()?.takeIf{it>0L}
        val basic=listOfNotNull(geometry,size.takeIf { it>=0L }?.let { Formatter.formatFileSize(activity,it) },type,
            modified?.let{java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))}).joinToString(" · ")
        val context=runCatching{contextualMedia(activity,uri,type)}.getOrDefault(emptyList())
        return (listOf(basic)+context).joinToString("\n")
    }
    private fun showInternal(activity:Activity,uri:Uri,mime:String?,title:String?,open:Runnable?,
                             ratingOnly:Boolean=false,panel:ViewerPanel?=null,observed:NexusObservedDeviceImage?=null,
                             device:NexusDeviceOrganization.RetainedDocument?=null,
                             refreshDeviceFolder:(()->Unit)?=null,changed:()->Unit={},
                             specialistTools:Boolean=false):android.view.View?{
        val type=NexusFileOpen.resolveMime(mime?:activity.contentResolver.getType(uri),title)
        lateinit var dialog:AlertDialog
        fun visible()=panel?.visible?:dialog.isShowing
        fun closeSheet(){if(panel!=null)panel.close() else dialog.dismiss()}
        val reads=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.Main.immediate)
        var target:Target?=null
        var relatedButton:android.widget.Button?=null
        var relatedSheet:AlertDialog?=null
        val body=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=design.px(activity,if(panel==null)20 else 10)
            setPadding(pad,pad,pad,pad)
        }
        val info=design.text(activity,type,12f,design.secondary)
        val status=design.text(activity,"Reading rating…",13f,design.secondary).apply{
            setPadding(0,design.px(activity,4),0,design.px(activity,8))
        }
        fun scoreLabel(value:Int)=when{
            value>0->"+$value"
            value<0->"−"+(-value)
            else->"0"
        }
        val scoreNumber=design.text(activity,"",38f,design.white,true).apply{
            includeFontPadding=false
            contentDescription="Personal appreciation"
            gravity=android.view.Gravity.CENTER
        }
        val suggestionText=if(!ratingOnly&&(panel==null))design.text(activity,"",14f,design.secondary)else null
        val slider=NexusRatingHairline(activity).apply{
            max=PersonalRating.MAX-PersonalRating.MIN;progress=-PersonalRating.MIN;isEnabled=false
            contentDescription="Rating from minus one hundred through neutral zero to plus one hundred"
        }
        if(!ratingOnly&&panel==null)body.addView(info)
        val ratingContent=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=design.px(activity,12)
            setPadding(pad,pad,pad,pad)
        }
        if(panel==null||ratingOnly){
            if(!ratingOnly)ratingContent.addView(design.text(activity,"Rating",14f,design.secondary,true))
            status.gravity=android.view.Gravity.CENTER
            ratingContent.addView(scoreNumber)
            ratingContent.addView(status)
            ratingContent.addView(slider,LinearLayout.LayoutParams(-1,design.px(activity,48)))
            ratingContent.addView(LinearLayout(activity).apply{
                orientation=LinearLayout.HORIZONTAL
                addView(design.text(activity,"−100",12f,design.secondary),LinearLayout.LayoutParams(0,-2,1f))
                addView(design.text(activity,"+100",12f,design.secondary))
            })
            suggestionText?.let{ratingContent.addView(it,design.lp(activity))}
        }
        fun ratingControls(enabled:Boolean){slider.isEnabled=enabled}
        if(panel==null||ratingOnly)body.addView(ratingContent,design.lp(activity))
        // These observations remain available to their owning specialist
        // workflow; ordinary Gallery rating exposes only the work's score.
        val purposeButton=if(specialistTools)android.widget.Button(activity).apply{
            text="Optional: what was this use for?";isAllCaps=false;isEnabled=false
            ratingContent.addView(this,design.lp(activity))
        }else null
        val featureButton=if(specialistTools)android.widget.Button(activity).apply{
            text="Rate a specific feature";isAllCaps=false;isEnabled=false
            ratingContent.addView(this,design.lp(activity))
        }else null
        var uploadButton:android.widget.Button?=null
        // Gallery's ordinary surface must not mount the historical toolbox.
        // The underlying specialist functions remain available to their own
        // workflows; opening an original is not an edit or publication grant.
        if(!ratingOnly&&!specialistTools&&uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            body.addView(android.widget.Button(activity).apply{
                text="File actions"
                setOnClickListener{showCloud(activity,uri,type,title?:"File"){if(visible())closeSheet();changed()}}
            })
            styleActions(body)
        }
        if(!ratingOnly&&!specialistTools&&uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){
            val retained=device?.takeIf{it.matches(uri)}
            val tree=if(device==null)NexusDeviceOrganization.treeFor(activity,uri) else retained?.tree
            if(tree!=null)body.addView(android.widget.Button(activity).apply{
                text="File actions"
                setOnClickListener{
                    val done={if(visible())closeSheet();changed()}
                    if(retained==null)NexusDeviceOrganizationActions.showDocument(activity,tree,uri,done)
                    else NexusDeviceOrganizationActions.show(activity,retained.tree,retained.parent,listOf(retained.pick),
                        expectedEpoch=retained.epoch,refresh=refreshDeviceFolder?:{},changed=done)
                }
            })
            styleActions(body)
        }
        if(!ratingOnly&&specialistTools){
        if(panel==null)section(body,"File actions")
        if(NexusCardMarker.possible(type,title.orEmpty()))body.addView(android.widget.Button(activity).apply{
            text=NexusCardMarker.ACTION
            setOnClickListener{NexusCardMarker.show(activity,uri,title?:"PNG original",observed)}
        })
        if(NexusPreviewRestoration.supported(uri,type,title.orEmpty())){
            body.addView(android.widget.Button(activity).apply{
                text="Restore native preview"
                setOnClickListener{NexusPreviewRestoration.show(activity,uri,type,title?:"File")}
            })
        }
        if(NexusArchiveOperation.supported(type,title)&&NexusArchiveOperation.extractable(activity,uri))body.addView(android.widget.Button(activity).apply{
            text="Extract archive"
            setOnClickListener{closeSheet();NexusArchiveOperation.show(activity,uri,title?:"Archive",type)}
        })
        if(type.startsWith("image/"))body.addView(android.widget.Button(activity).apply{
            text="Artwork metadata"
            setOnClickListener{closeSheet();NexusArtworkMetadataActivity.open(activity,uri,type,title?:"Artwork")}
        })
        if(uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
            body.addView(android.widget.Button(activity).apply{
                text="Verify cloud identity"
                setOnClickListener{NexusCloudActions.verifyIdentity(activity,uri,title?:"File",type){
                    if(visible()){
                        closeSheet()
                        if(panel==null)showInternal(activity,uri,type,title,open,changed=changed)
                    }
                }}
            })
            if(type.startsWith("video/"))body.addView(android.widget.Button(activity).apply{
                text="Edit cloud video / transcode"
                setOnClickListener{NexusVideoCloudEdit.open(activity,uri,title?:"Video",type)}
            })
            if(NexusCanonicalNaming.available(type,title.orEmpty()))body.addView(android.widget.Button(activity).apply{
                text=if(type.startsWith("image/"))"Confirm cosplay identity" else "Confirm model identity"
                setOnClickListener{NexusCanonicalNaming.show(activity,uri,title?:"File",type)}
            })
            body.addView(android.widget.Button(activity).apply{
                text="Move or rename"
                setOnClickListener{NexusCloudActions.move(activity,uri){if(visible())closeSheet();changed()}}
            })
            if(FgTeraboxDocumentsProvider.revisionForUri(uri)!=null)body.addView(android.widget.Button(activity).apply{
                text="Delete selected original"
                setOnClickListener{NexusCloudActions.delete(activity,uri){if(visible())closeSheet();changed()}}
            }) else body.addView(android.widget.Button(activity).apply{
                text="About deleting this file"
                setOnClickListener{
                    AlertDialog.Builder(activity).setTitle("Deletion is unavailable from this view")
                        .setMessage("Open this file in its TeraBox folder and refresh the listing before deleting. Nexus requires the exact current cloud revision.")
                        .setPositiveButton("Close",null).show()
                }
            })
        }
        // A connected-folder row already carries its exact parent, selected
        // revision and grant. Only an independently opened tree URI needs the
        // provider’s optional findDocumentPath operation as a fallback.
        val retained=device?.takeIf{it.matches(uri)}
        val tree=if(device==null)NexusDeviceOrganization.treeFor(activity,uri) else retained?.tree
        if(tree!=null)body.addView(android.widget.Button(activity).apply{
            text="Organize selected file"
            setOnClickListener{
                val done={if(visible())closeSheet();changed()}
                if(retained==null)NexusDeviceOrganizationActions.showDocument(activity,tree,uri,done,allowSpecialistActions=true)
                else NexusDeviceOrganizationActions.show(activity,retained.tree,retained.parent,listOf(retained.pick),
                    expectedEpoch=retained.epoch,refresh=refreshDeviceFolder?:{},allowSpecialistActions=true,changed=done)
            }
        })
        if(NexusArchiveOperation.available(activity,uri)||
            uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
            body.addView(android.widget.Button(activity).apply{
                text="Send to specialist"
                setOnClickListener{NexusPartnerActions.show(activity,uri,title?:"File",type)}
            })
        }
        if(NexusArchiveOperation.available(activity,uri)){
            if(uri.getQueryParameter("location")!=null&&!NexusLibraryProvider.retainedPin(activity,uri)){
                val upload=android.widget.Button(activity).apply{
                    text="Upload to TeraBox"
                    isEnabled=false
                    if(uri.getQueryParameter("localReceipt")!="1")visibility=android.view.View.GONE
                }
                uploadButton=upload
                body.addView(upload)
            }
            body.addView(android.widget.Button(activity).apply{
                text="Local storage and cloud copy"
                setOnClickListener{NexusRetentionActions.show(activity,uri)}
            })
            relatedButton=android.widget.Button(activity).apply{
                text="Related editions and outputs"
                body.addView(this)
            }
            body.addView(android.widget.Button(activity).apply{
                text="Verify or recover original"
                setOnClickListener{
                    activity.startActivity(android.content.Intent(activity,NexusRecoveryActivity::class.java)
                        .setData(uri))
                }
            })
        }
        if(type=="application/pdf"||title.orEmpty().endsWith(".pdf",true)){
            body.addView(android.widget.Button(activity).apply{
                text="Edit PDF copy"
                setOnClickListener{closeSheet();NexusPdfEditor.show(activity,uri,title?:"Document.pdf")}
            })
        }
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY&&NexusBookIndex.supported(type)){
            body.addView(android.widget.Button(activity).apply{
                text="Translation & book tools"
                setOnClickListener{
                    NexusCloudActions.withVerifiedOriginal(activity,uri,title?:"Book",type){item->
                        if(visible()){
                            // This command is the entry to book tools, not
                            // another generic sheet for the verified location.
                            val exact=NexusLibraryProvider.uriForItem(activity,item)
                            closeSheet()
                            NexusTranslationPanel(activity,exact).show()
                        }
                    }
                }
            })
        }
        if(NexusArchiveOperation.available(activity,uri)&&NexusBookIndex.supported(type)){
            body.addView(android.widget.Button(activity).apply{
                text="Translation"
                setOnClickListener{NexusTranslationPanel(activity,uri).show()}
            })
            body.addView(android.widget.Button(activity).apply{
                text="Series lore & terminology"
                setOnClickListener{
                    val sha=uri.lastPathSegment.orEmpty()
                    worker.execute{
                        val store=NexusLoreStore(activity)
                        val selection=runCatching{
                            val item=NexusLibraryProvider.selectedOriginal(activity,uri)
                            check(!NexusLibraryProvider.retainedPin(activity,uri)){
                                "Open Translation and choose the registered original before editing terminology."
                            }
                            val bound=NexusTranslationQueue(activity).cursorState(sha)?.location?:0L
                            check(bound==0L || bound==item.locationId){"Open the original used for this translation."}
                            check(item.sha256==sha && !NexusRegistry(activity).hasTranslationSource(sha)){
                                "Open the original book to set series terminology."
                            }
                            item.locationId to store.snapshot(sha)
                        }
                        activity.runOnUiThread loreUi@{
                            if(!activity.isFinishing&&!activity.isDestroyed){
                                val (location,snapshot)=selection.getOrElse{
                                    android.widget.Toast.makeText(activity,it.message?:"Original unavailable",
                                        android.widget.Toast.LENGTH_LONG).show()
                                    return@loreUi
                                }
                                val form=android.widget.LinearLayout(activity).apply{orientation=android.widget.LinearLayout.VERTICAL;setPadding(24,12,24,12)}
                                val series=android.widget.EditText(activity).apply{hint="Series name (same across volumes)";setSingleLine(true);setText(snapshot.label)}
                                val terms=android.widget.EditText(activity).apply{
                                    hint="Original name or phrase => Approved English"
                                    minLines=5
                                    setText(snapshot.terms.entries.joinToString("\n"){it.key+" => "+it.value})
                                }
                                form.addView(series);form.addView(terms)
                                val loreDialog=AlertDialog.Builder(activity).setTitle("Series lore")
                                    .setView(android.widget.ScrollView(activity).apply{addView(form)})
                                    .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
                                loreDialog.setOnShowListener{
                                    loreDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                                        val label=series.text.toString()
                                        val entries=terms.text.toString()
                                        if(label.trim()!=snapshot.label&&snapshot.terms.isNotEmpty()){
                                            terms.error="Choose the series first, then enter its terms. Clear this field to avoid copying terms from another series."
                                            if(entries.isNotBlank())return@setOnClickListener
                                        }
                                        worker.execute{
                                            val result=runCatching{
                                                check(NexusLibraryProvider.selectedOriginal(activity,uri).locationId==location){
                                                    "The selected copy changed. Reopen this book."
                                                }
                                                store.save(sha,label,entries,snapshot)
                                                NexusTranslationQueue(activity).regenerate(sha,location)
                                            }
                                            activity.runOnUiThread{
                                                if(result.isSuccess)loreDialog.dismiss()
                                                else terms.error=result.exceptionOrNull()?.message?:"Glossary could not be saved"
                                            }
                                        }
                                    }
                                }
                                loreDialog.show()
                            }
                        }
                    }
                }
            })
            val indexButton=android.widget.Button(activity).apply{text="Book index"}
            body.addView(indexButton)
            indexButton.setOnClickListener{
                worker.execute{
                    val sha=uri.lastPathSegment.orEmpty()
                    val index=NexusBookIndex(activity)
                    val original=runCatching{NexusLibraryProvider.selectedOriginal(activity,uri)}.getOrNull()
                    val state=if(original==null)"Reopen the selected original to check its index."
                        else runCatching{index.status(sha)}.getOrDefault("Index status unavailable")
                    activity.runOnUiThread{
                        if(!activity.isFinishing&&!activity.isDestroyed){
                            val coverage=AlertDialog.Builder(activity).setTitle("Private book index").setMessage(state)
                                .setPositiveButton("Close",null)
                                .setNeutralButton("Start / retry",null).show()
                            coverage.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{button->
                                button.isEnabled=false
                                coverage.setMessage("Checking the original and the private index…")
                                worker.execute{
                                    val next=runCatching{
                                        check(!NexusLibraryProvider.retainedPin(activity,uri)){
                                            "Open Translation and choose the registered original to index this book."
                                        }
                                        val current=NexusLibraryProvider.selectedOriginal(activity,uri)
                                        check(current.locationId==original?.locationId){"Reopen the selected original."}
                                        index.retry(sha,current.locationId)
                                    }.getOrElse{it.message?:"Indexing could not be queued for this original."}
                                    activity.runOnUiThread{
                                        if(coverage.isShowing&&!activity.isFinishing&&!activity.isDestroyed){
                                            coverage.setMessage(next)
                                            button.isEnabled=true
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if((NexusArchiveOperation.available(activity,uri)||uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)&&
            (type.startsWith("image/")||type.startsWith("video/")||type.startsWith("audio/"))){
            fun mediaAction(action:(Uri)->Unit){
                closeSheet()
                if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                    NexusMediaActions.withSelectedCloud(activity,uri,title?:"Media",type,action)
                else action(uri)
            }
            body.addView(android.widget.Button(activity).apply{
                text="Media inspection"
                setOnClickListener{mediaAction{NexusMediaActions.inspect(activity,it)}}
            })
            if(type.startsWith("video/")&&NexusArchiveOperation.available(activity,uri)){
                body.addView(android.widget.Button(activity).apply{
                    text="Edit video / transcode"
                    setOnClickListener{
                        isEnabled=false
                        Thread{
                            val row=runCatching{NexusLibraryProvider.selectedOriginal(activity,uri)}.getOrNull()
                            activity.runOnUiThread{
                                if(activity.isDestroyed || activity.isFinishing)return@runOnUiThread
                                isEnabled=true
                                if(row==null || row.locationId<=0 || !row.mime.startsWith("video/"))
                                    android.widget.Toast.makeText(activity,"Reopen this video location.",android.widget.Toast.LENGTH_LONG).show()
                                else NexusVideoEditActivity.openSelection(activity,listOf(row.sha256),
                                    title.orEmpty(),listOf(row.locationId))
                            }
                        }.start()
                    }
                })
            }
            if(type.startsWith("video/")||type.startsWith("audio/")){
                body.addView(android.widget.Button(activity).apply{
                    text="Extract audio track"
                    setOnClickListener{mediaAction{NexusMediaActions.audio(activity,it)}}
                })
            }
            if(type.startsWith("audio/")){
                body.addView(android.widget.Button(activity).apply{
                    text="Trim audio"
                    setOnClickListener{mediaAction{NexusMediaActions.trimAudio(activity,it)}}
                })
                body.addView(android.widget.Button(activity).apply{
                    text="Edit recording"
                    setOnClickListener{mediaAction{NexusSoundEditActivity.open(activity,it)}}
                })
            }
            if(type.startsWith("image/")||type.startsWith("video/")){
                body.addView(android.widget.Button(activity).apply{
                    text=if(type.startsWith("video/"))"Extract video frame" else "Resize or convert"
                    setOnClickListener{mediaAction{NexusMediaActions.derivative(activity,it,type)}}
                })
            }
        }
        if(type.startsWith("image/")){
            val similar=android.widget.Button(activity).apply{text="Find similar artwork"}
            val copies=android.widget.Button(activity).apply{text="Find exact copies"}
            body.addView(similar)
            body.addView(copies)
            // Do not put an explicit file action behind rating startup: the
            // rating may time out independently of this original and its pin.
            fun compareArtwork(exact:Boolean){
                val chosen=if(exact)copies else similar
                if(!chosen.isEnabled||!visible())return
                val identity=target
                similar.isEnabled=false;copies.isEnabled=false
                chosen.text="Checking original…"
                reads.launch{
                    val job=coroutineContext[kotlinx.coroutines.Job]!!
                    fun active()=job.isActive && visible() && chosen.isAttachedToWindow &&
                        !activity.isFinishing && !activity.isDestroyed
                    try{
                        val result=kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){
                            StandaloneRuntime.initialize(activity.applicationContext)
                            if(observed!=null){
                                val now=checkNotNull(NexusDeviceRevision.observe(activity,uri))
                                check(observed.matches(now.size(),now.modified()))
                            }
                            val reopened=identify(activity,uri,type)
                            if(identity!=null)check((identity.coreId==null||reopened.coreId==identity.coreId) &&
                                reopened.remote==identity.remote &&
                                (identity.sha==null || reopened.sha==identity.sha) &&
                                reopened.localSource==identity.localSource &&
                                (!identity.boundCloud || reopened.boundCloud && reopened.coreUri==identity.coreUri))
                            val id=reopened.coreId?:return@runInterruptible null
                            val source=checkNotNull(StandaloneRuntime.nexusRatingSource(id))
                            if(exact){
                                // A matching SHA elsewhere can give this file
                                // a rating. It cannot nominate a different
                                // location as a duplicate survivor.
                                val remote=reopened.remote
                                if(remote==null){
                                    check(source==reopened.localSource)
                                    if(source.uri!=uri.toString())return@runInterruptible null
                                }else check(source.account==remote.account && source.path==remote.path &&
                                    source.remoteId==remote.fsId && source.bytes==remote.bytes &&
                                    remote.md5.isNotBlank() && source.checksum.equals(remote.md5,true))
                            }
                            id to source
                        }
                        if(!active() || (identity!=null && target!==identity))return@launch
                        // A comparison can obtain the missing technical fingerprint
                        // itself. It is not a request for manual semantic analysis.
                        // Full original reads must not use the short metadata timeout.
                        val verified=if(result!=null&&result.second.sha256==null&&
                            (!exact||uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)){
                            kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){
                                StandaloneRuntime.nexusPrepareComparisonFingerprint(result.first,result.second)
                            }?.let{result.first to it}
                        }else result?.takeIf{it.second.sha256!=null}
                        if(!active() || (identity!=null && target!==identity))return@launch
                        if(verified==null&&exact&&uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
                            NexusCloudDuplicateCandidates.show(activity,uri,title?:"Artwork",type)
                        }else if(verified==null){
                            AlertDialog.Builder(activity).setTitle("Original comparison pending")
                                .setMessage("Automation has not retained a verified fingerprint for this original yet.")
                                .setPositiveButton("Close",null).show()
                        }else if(exact)showNexusExactComparison(activity,verified.first,verified.second)
                        else showNexusVisualComparison(activity,verified.first,verified.second)
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){
                        if(active()){
                            if(exact&&uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                                NexusCloudDuplicateCandidates.show(activity,uri,title?:"Artwork",type)
                            else AlertDialog.Builder(activity)
                                .setMessage("Could not verify this original. Check access or reopen the selected file.")
                                .setPositiveButton("Close",null).show()
                        }
                    }finally{
                        copies.text="Find exact copies";copies.isEnabled=true
                        similar.text="Find similar artwork";similar.isEnabled=true
                    }
                }
            }
            similar.setOnClickListener{compareArtwork(false)}
            copies.setOnClickListener{compareArtwork(true)}
        }
        styleActions(body)
        if(specialistTools)groupActions(body,type,panel!=null)
        else{
            val allowed=setOf("File actions","Find similar artwork")
            (0 until body.childCount).mapNotNull{body.getChildAt(it) as? android.widget.Button}
                .filter{it.text.toString() !in allowed}.forEach{body.removeView(it)}
        }
        }
        var selected:Int?=null
        var saving=false
        val cancelled=java.util.concurrent.atomic.AtomicBoolean(false)
        val scroll=android.widget.ScrollView(activity).apply{addView(body);isFillViewport=false;setBackgroundColor(android.graphics.Color.TRANSPARENT)}
        fun stopWatching(){
            if(cancelled.getAndSet(true))return
            reads.cancel()
            relatedSheet?.dismiss()
            relatedSheet=null
            if(panel==null){
                val left=(openSheets[uri]?:1)-1
                if(left>0)openSheets[uri]=left else openSheets.remove(uri)
            }
        }
        fun startWatching(save:android.widget.Button,neutral:android.widget.Button){
            relatedButton?.setOnClickListener{
                if(visible()&&relatedSheet?.isShowing!=true)
                    relatedSheet=NexusRelatedEditions(activity,uri,reads,::visible).show()
            }
            uploadButton?.let{bindUpload(activity,uri,it,reads,::visible,::closeSheet)}
            if(panel==null&&!ratingOnly)reads.launch{
                try{info.text=NexusMetadataRead.read{describe(activity,uri,type)}}
                catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){info.text="$type · source dimensions unavailable"}
            }
            save.isEnabled=false;neutral.isEnabled=ratingOnly||open!=null
            var suggestionJob:kotlinx.coroutines.Job?=null
            fun showSuggestion(identity:Target,manual:Boolean){
                suggestionJob?.cancel()
                suggestionText?.visibility=android.view.View.GONE
                if(manual)return // one authoritative score, not a second rating display
                suggestionJob=reads.launch{
                    try{
                        var estimate=NexusMetadataRead.read{suggestion(activity,uri,identity)}
                        if(estimate==null){
                            kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){queueAssessment(activity,identity)}
                            var wait=2000L
                            while(estimate==null&&visible()&&target===identity&&selected==null){
                                kotlinx.coroutines.delay(wait)
                                estimate=NexusMetadataRead.read{suggestion(activity,uri,identity)}
                                wait=(wait*2).coerceAtMost(15000L)
                            }
                        }
                        if(visible()&&target===identity&&!activity.isFinishing&&!activity.isDestroyed&&selected==null){
                            if(estimate!=null){
                                slider.showValue(estimate.score-PersonalRating.MIN)
                                scoreNumber.text=scoreLabel(estimate.score)
                                selected=estimate.score
                                save.isEnabled=true
                                status.text="Suggested"
                            }else{
                                slider.clearValue()
                                scoreNumber.text=""
                                status.text="Assessment pending"
                            }
                        }
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){
                        if(visible()&&target===identity&&!activity.isFinishing&&!activity.isDestroyed&&selected==null)
                            status.text="Assessment pending · reopen to retry"
                    }
                }
            }
            fun commit(value:Int){
                val identity=target?:return
                if(saving)return
                saving=true;save.isEnabled=false;neutral.isEnabled=false;ratingControls(false)
                suggestionJob?.cancel()
                suggestionText?.setOnClickListener(null)
                suggestionText?.text="Suggested rating · refreshing after save"
                status.text="Saving rating…"
                worker.execute{
                    val result=runCatching{
                        val current=identify(activity,uri,type)
                        check(current.remote==identity.remote && current.cloudModified==identity.cloudModified &&
                            (identity.sha==null||current.sha==identity.sha) &&
                            (identity.coreId==null||current.coreId==identity.coreId) &&
                            current.localSource==identity.localSource &&
                            (!identity.boundCloud||(current.boundCloud&&current.coreUri==identity.coreUri))){
                            "File identity changed; reopen details before saving"
                        }
                        // Personal metadata is not an acquisition job. The exact
                        // live revision is enough to save the owner's choice.
                        check(!cancelled.get()&&!activity.isFinishing&&!activity.isDestroyed){"Rating cancelled"}
                        check(current.sha!=null||current.coreId!=null||current.remote!=null){"Stable file identity unavailable"}
                        write(activity,uri,current,value)
                        current.copy(retainedManual=if(current.coreId!=null)value else null)
                    }
                    activity.runOnUiThread{
                        if(result.isSuccess)ratingRevision.intValue++
                        if(!visible()||activity.isFinishing||activity.isDestroyed)return@runOnUiThread
                        saving=false;ratingControls(true);neutral.isEnabled=true
                        result.onSuccess{resolved->
                            target=resolved
                            showSuggestion(resolved,PersonalRating.isScore(value))
                            selected=null;scoreNumber.text=if(!PersonalRating.isScore(value))"" else scoreLabel(value)
                            status.text=if(!PersonalRating.isScore(value))"Assessment pending" else "Personal"
                            if(ratingOnly&&PersonalRating.isScore(value))closeSheet()
                        }.onFailure{
                            suggestionText?.text="Suggested rating unavailable · reopen to verify the original"
                            status.text="Save not confirmed ("+(if(!PersonalRating.isScore(value))"clear" else "$value/100")+"): "+it.message.orEmpty().take(120)
                            save.isEnabled=selected!=null
                        }
                    }
                }
            }
            slider.onRatingChange={value->
                if(!saving&&target!=null){
                    val score=value+PersonalRating.MIN
                    selected=score;scoreNumber.text=scoreLabel(score)
                    status.text="Personal";save.isEnabled=true
                }
            }
            save.setOnClickListener{selected?.let(::commit)}
            neutral.setOnClickListener{
                if(ratingOnly)closeSheet()
                else if(open!=null){closeSheet();open.run()}else commit(PersonalRating.UNRATED)
            }
            purposeButton?.setOnClickListener{
                val identity=target?:return@setOnClickListener
                val sha=identity.sha?:return@setOnClickListener
                val labels=arrayOf("I genuinely appreciated this work","Inspection or correction","Translation","Reference or research","Work task","Other purpose")
                val purposes=arrayOf(NexusConsumptionPreference.APPRECIATION,"inspection","translation","reference","work-task","other")
                AlertDialog.Builder(activity).setTitle("What describes this encounter?")
                    .setItems(labels){_,choice->
                        val event="local-consumption:"+java.util.UUID.randomUUID().toString()
                        val observed=System.currentTimeMillis()
                        purposeButton.isEnabled=false
                        worker.execute{
                            val result=runCatching{
                                val current=identify(activity,uri,type)
                                check(current.sha==sha&&current.remote==identity.remote&&current.cloudModified==identity.cloudModified&&
                                    current.localSource==identity.localSource){"File identity changed; reopen before confirming"}
                                NexusUsageEvidence.confirm(activity.applicationContext,sha,"choose",purposes[choice],null,event,observed)
                            }
                            activity.runOnUiThread{
                                if(!visible()||activity.isDestroyed||activity.isFinishing)return@runOnUiThread
                                purposeButton.isEnabled=true
                                status.text=if(result.isSuccess)"Purpose saved · rating unchanged" else "Purpose not confirmed · reopen to retry"
                            }
                        }
                    }.setNegativeButton("Cancel",null).show()
            }
            featureButton?.setOnClickListener{
                val identity=target?:return@setOnClickListener
                val sha=identity.sha?:return@setOnClickListener
                featureButton.isEnabled=false
                reads.launch{
                    val w=runCatching{NexusMetadataRead.read{NexusPreferenceEvidence.verifiedLibraryDescriptor(activity,sha,requireCurrent=true)}}.getOrNull()
                    if(!visible()||activity.isFinishing||activity.isDestroyed)return@launch
                    featureButton.isEnabled=true
                    if(w==null||w.domain.equals("Library",true)){status.text="Feature assessment pending · reopen when original is verified";kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){queueAssessment(activity,identity)};return@launch}
                    val excluded=setOf("rating","score","technical-quality","classification","content-rating","identification-confidence","reference-usefulness","methodology-compliance")
                    val facets=w.facets.filter{it.role in setOf("observed","subject","narrative","treatment","composition","material","motion","acoustic")&&it.key !in excluded}.distinct()
                    fun rateFeature(f:NexusPersonalUnderstanding.Facet,source:String){
                        val number=android.widget.EditText(activity).apply{hint="−100 to +100";inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED}
                        fun commitFeature(score:Int?){
                            val event="local-feature:"+java.util.UUID.randomUUID().toString();val stamp=System.currentTimeMillis()
                            featureButton.isEnabled=false
                            worker.execute{
                                val result=runCatching{
                                    val current=identify(activity,uri,type)
                                    check(current.sha==sha&&current.remote==identity.remote&&current.cloudModified==identity.cloudModified&&current.localSource==identity.localSource){"Original changed"}
                                    val a=NexusPersonalUnderstanding.authorityState(activity)
                                    NexusPersonalUnderstanding.recordExactLibraryFeatureRating(activity,w.domain,emptyMap(),sha,f,source,score,event,stamp,
                                        a.getLong("revision"),a.getString("knowledgeAuthority")){exact->NexusPreferenceEvidence.verifiedLibraryDescriptor(activity,exact,requireCurrent=true)}
                                    NexusPreferenceEvidence.nudge(activity);NexusLibraryPreferenceProjection.mark(activity,sha)
                                }
                                activity.runOnUiThread{
                                    if(!visible()||activity.isFinishing||activity.isDestroyed)return@runOnUiThread
                                    featureButton.isEnabled=true
                                    status.text=if(result.isSuccess)"Feature judgement saved · whole-work rating unchanged" else "Feature judgement not saved · reopen to retry"
                                }
                            }
                        }
                        val d=AlertDialog.Builder(activity).setTitle(f.value).setMessage("Personal appreciation of this specific feature only").setView(number)
                            .setNegativeButton("Cancel",null).setNeutralButton("Clear",null).setPositiveButton("Save",null).create()
                        d.setOnShowListener{
                            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                                val value=number.text.toString().toIntOrNull()
                                if(value==null||!PersonalRating.isScore(value)){number.error="Enter −100 to +100";return@setOnClickListener}
                                d.dismiss();commitFeature(value)
                            }
                            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{d.dismiss();commitFeature(null)}
                        };d.show()
                    }
                    val choices=(facets.map{"${it.key}: ${it.value}"}+"Describe another feature…").toTypedArray()
                    AlertDialog.Builder(activity).setTitle("Which feature?").setItems(choices){_,i->
                        if(i<facets.size)rateFeature(facets[i],"verified-facet")
                        else{
                            val field=android.widget.EditText(activity).apply{hint="Feature you want to judge";isSingleLine=true}
                            val d=AlertDialog.Builder(activity).setTitle("Describe the feature").setView(field).setNegativeButton("Cancel",null).setPositiveButton("Continue",null).create()
                            d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                                val value=field.text.toString().trim()
                                if(value.isEmpty()||value.any{it.code<32}){field.error="Describe a specific feature";return@setOnClickListener}
                                d.dismiss();rateFeature(NexusPersonalUnderstanding.Facet("observed","feature",value),"owner-described")
                            }};d.show()
                        }
                    }.setNegativeButton("Cancel",null).show()
                }
            }
            fun loadRating(){
                purposeButton?.isEnabled=false;featureButton?.isEnabled=false
                status.setOnClickListener(null)
                status.text="Reading personal rating…"
                reads.launch{
                    try{
                        val (identity,scores)=kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){
                            val current=identify(activity,uri,type)
                            check(current.sha!=null||current.coreId!=null||current.remote!=null){"Stable file identity unavailable"}
                            current to read(activity,uri,current)
                        }
                        if(!visible()||activity.isFinishing||activity.isDestroyed)return@launch
                        target=identity
                        purposeButton?.isEnabled=identity.sha!=null;featureButton?.isEnabled=identity.sha!=null
                        val displayed=scores.manual.takeIf(PersonalRating::isScore)
                        if(displayed!=null&&!scores.conflict){
                            slider.showValue(displayed-PersonalRating.MIN)
                            scoreNumber.text=scoreLabel(displayed)
                            selected=displayed;save.isEnabled=true
                        }else slider.clearValue()
                        ratingControls(true);neutral.isEnabled=true
                        status.text=when{
                            scores.conflict->"Conflicting owner judgements. Save your choice."
                            displayed!=null->"Personal"
                            else->"Assessment pending"
                        }
                        showSuggestion(identity,scores.conflict||displayed!=null)
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(failure:Exception){
                        suggestionText?.text="Suggested rating unavailable · retry the source lookup"
                        status.text="Rating unavailable: "+failure.message.orEmpty().take(100)+" · Tap to retry"
                        status.setOnClickListener{loadRating()}
                    }
                }
            }
            // The action pane has its own exact handlers; there is no
            // visible rating to load, and it must never block comparisons.
            if(panel==null||ratingOnly)loadRating()
        }
        if(panel!=null){
            fun action(label:String)=android.widget.Button(activity).apply{
                text=label;isAllCaps=false;textSize=14f;minHeight=design.px(activity,48)
                contentDescription="$label personal rating"
                setTextColor(design.primary);background=android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            }
            val save=action("Save")
            val clear=action("Cancel")
            if(ratingOnly)body.addView(LinearLayout(activity).apply{
                orientation=LinearLayout.HORIZONTAL
                addView(clear,LinearLayout.LayoutParams(0,design.px(activity,48),1f))
                addView(save,LinearLayout.LayoutParams(0,design.px(activity,48),1f))
            },design.lp(activity,6,0))
            panel.mount(::stopWatching)
            startWatching(save,clear)
            return scroll
        }
        dialog=AlertDialog.Builder(activity).apply{
            if(!ratingOnly)setTitle(title?:"File details")
            setView(scroll).setPositiveButton(if(ratingOnly)"Save" else "Save rating",null)
            if(ratingOnly)setNeutralButton("Cancel",null)
            else setNegativeButton("Close",null).setNeutralButton(if(open==null)"Clear rating" else "Open file",null)
        }.create()
        dialog.setOnDismissListener{stopWatching()}
        dialog.setOnShowListener{
            openSheets[uri]=(openSheets[uri]?:0)+1
            if(!specialistTools){
                dialog.window?.apply{
                    setBackgroundDrawable(android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(0xE60E1013.toInt(),0xFF0E1013.toInt())))
                    setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                    setGravity(android.view.Gravity.BOTTOM)
                    clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                }
            }else dialog.window?.setBackgroundDrawable(design.shape(activity,design.surface,24,design.border))
            listOf(AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL).forEach{which->
                dialog.getButton(which)?.apply{isAllCaps=false;textSize=14f;minHeight=design.px(activity,48);setTextColor(design.primary)}
            }
            startWatching(dialog.getButton(AlertDialog.BUTTON_POSITIVE),dialog.getButton(AlertDialog.BUTTON_NEUTRAL))
        }
        dialog.show()
        return null
    }
}
