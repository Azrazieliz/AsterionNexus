package com.asterion.nexus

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
    /** Preserve every existing action/listener. Put operations most relevant
     * to this selected media first; other commands expand in the same sheet. */
    private fun groupActions(body:LinearLayout,type:String,embedded:Boolean=false){
        val activity=body.context
        val actions=(0 until body.childCount).mapNotNull{body.getChildAt(it) as? android.widget.Button}
        if(actions.isEmpty())return
        actions.forEach{body.removeView(it)}
        val primary=when{
            type.startsWith("image/")->setOf("Artwork metadata","Analyse artwork","Find similar artwork","Find exact copies","Find native visual matches")
            type.startsWith("video/")->setOf("Edit cloud video / transcode","Edit video / transcode")
            NexusBookIndex.supported(type)->setOf("Offline translation","Offline translation & book tools")
            else->setOf("Extract archive")
        }
        val remaining=actions.toMutableList()
        actions.filter{it.text.toString() in primary}.forEach{button->body.addView(button);remaining.remove(button)}
        fun group(label:String,labels:Set<String>){
            val children=remaining.filter{it.text.toString() in labels}
            if(children.isEmpty())return
            remaining.removeAll(children)
            val panel=LinearLayout(activity).apply{
                orientation=LinearLayout.VERTICAL
                visibility=android.view.View.GONE
            }
            val header=android.widget.Button(activity).apply{
                text=label+"  +"
                isAllCaps=false
                gravity=android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                textSize=14f
                minHeight=design.px(activity,48)
                setPadding(design.px(activity,14),0,design.px(activity,14),0)
                background=design.touch(activity,design.surface,12,design.border)
                setTextColor(design.primary)
                setOnClickListener{
                    val expanded=panel.visibility==android.view.View.VISIBLE
                    panel.visibility=if(expanded)android.view.View.GONE else android.view.View.VISIBLE
                    text=label+if(expanded)"  +" else "  −"
                }
            }
            children.forEach{panel.addView(it)}
            body.addView(header,design.lp(activity,4,4))
            body.addView(panel,design.lp(activity))
        }
        group("Organise",setOf("Add to collection","Move or rename","Confirm cosplay identity","Confirm model identity"))
        group("Media tools",setOf("Extract archive","Media inspection","Extract audio track","Extract video frame","Resize or convert","Edit cloud video / transcode","Edit video / transcode"))
        group("Book tools",setOf("Offline translation","Offline translation & book tools","Series lore & terminology","Book index","Edit PDF copy"))
        group(if(embedded)"Related" else "Related files and integrations",setOf(NexusCardMarker.ACTION,"Send to specialist","Related editions and outputs","Find similar artwork","Find native visual matches"))
        group(if(embedded)"Storage" else "Storage and integrity",setOf("Verify cloud identity","Pin offline","Upload to TeraBox","Local storage and cloud copy","Verify or recover original","Restore native preview"))
        if(remaining.isNotEmpty())group("Other file actions",remaining.map{it.text.toString()}.toSet())
    }

    private data class Target(val sha:String?,val coreId:Int?,val remote:NexusCloudOperations.Remote?=null,
                              val boundCloud:Boolean=false,val coreUri:String?=null,val retainedManual:Int?=null,
                              val localSource:StandaloneRuntime.NexusRatingSource?=null,
                              val deviceRevision:NexusDeviceRevision?=null)
    private data class Scores(val manual:Int,val pending:Int?)
    private fun identify(activity:Activity,uri:Uri,mime:String,metadataOnly:Boolean=false,
                         observed:NexusObservedDeviceImage?=null,active:()->Boolean={true}):Target {
        check(active()){"Rating cancelled"}
        val registry=NexusRegistry(activity)
        val remote=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
            NexusCloudIdentity.selected(activity,uri,requireChecksum=false) else null
        val stored=if(remote!=null&&mime.startsWith("image/"))
            NexusCloudIdentity.boundArtwork(activity,uri,remote) else null
        var deviceRevision:NexusDeviceRevision?=null
        val sha=if(uri.authority==activity.packageName+".library"&&
            uri.pathSegments.size==2&&uri.pathSegments[0]=="original"){
            val item=NexusLibraryProvider.selectedOriginal(activity,uri)
            item.sha256
        }else if(remote!=null){
            NexusCloudIdentity.knownForSelected(activity,uri,remote,
                allowLocalRead=!metadataOnly&&stored==null)
        }else if(!metadataOnly&&uri.authority in setOf("com.android.externalstorage.documents",
                "com.android.providers.media.documents","media")){
            // Local authorized content only: no whole-cloud-file downloads for ratings.
            val opened=(activity as? NexusReaderActivity)?.openedRatingRevision(uri)
            val current={NexusDeviceRevision.read(activity.applicationContext,uri)}
            deviceRevision=NexusLocalRatingSource.bind(opened,current(),
                observed?.bytes?.takeIf{it>0L},observed?.modified?.takeIf{it>0L})
            NexusLocalRatingSource.digest(deviceRevision,current,active){
                activity.contentResolver.openInputStream(uri)
            }
        }else null
        if(stored!=null)return Target(sha,stored.imageId,remote,true,stored.uri,stored.manual)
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
        return Target(sha,core,remote,bound,coreUri=localSource?.uri,localSource=localSource,
            deviceRevision=deviceRevision)
    }
    private fun checkDeviceRevision(activity:Activity,uri:Uri,target:Target){
        target.deviceRevision?.let{NexusLocalRatingSource.requireCurrent(it,
            NexusDeviceRevision.read(activity.applicationContext,uri))}
    }
    private fun read(activity:Activity,target:Target):Scores{
        val local=target.sha?.let{NexusRegistry(activity).fileRating(it)}?:-1
        val core=target.coreId?:return Scores(local,null)
        val rating=target.retainedManual?:StandaloneRuntime.manualArtworkRating(core)
        target.localSource?.let{check(StandaloneRuntime.nexusRatingSource(core)==it){"Rating source changed."}}
        return Scores(rating,local.takeIf{it>=0})
    }
    /** Always bind a suggestion to the same selection as the manual score.
     * A remote alias is accepted only with its current authorized binding.
     * This second check is local: no network call or automatic acquisition. */
    private fun suggestion(activity:Activity,uri:Uri,identity:Target):String{
        val id=identity.coreId?:return "Suggested rating unavailable · no verified artwork link"
        val remote=identity.remote
        val label=StandaloneRuntime.nexusRetainedRatingSuggestion(activity,id,identity.coreUri?:uri.toString())
        checkDeviceRevision(activity,uri,identity)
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
        return label
    }

    /** Read an existing manual rating only. Revealing metadata must not
     * hash an unindexed local file or start the recognition runtime. */
    internal fun ratingSummary(activity:Activity,uri:Uri,mime:String,includeEvidence:Boolean=false):String{
        val identity=identify(activity,uri,mime,metadataOnly=true)
        val rating=if(identity.sha==null&&identity.coreId==null)"Personal rating: open rating to verify identity"
        else {
            val scores=read(activity,identity)
            val manual=if(scores.manual>=0)"${scores.manual}/100" else "Unrated"
            if(scores.pending!=null)"Personal rating: $manual · saved content rating ${scores.pending}/100"
            else "Personal rating: $manual"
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
            if(mime.startsWith("image/"))append("\n"+try{
                suggestion(activity,uri,identity)
            }catch(_:Exception){"Suggested rating unavailable · open Rate to retry"})
            append("\nIdentity: "+evidence?.identities.orEmpty().joinToString().ifBlank{"Unconfirmed"})
            append("\nCanonical tags: "+evidence?.tags.orEmpty().joinToString().ifBlank{
                if(evidence==null)"Unknown" else "None recorded for this revision"
            })
            append("\nRecognition: "+(evidence?.provenance?:"Original not linked to verified evidence"))
        }
    }
    private fun write(activity:Activity,uri:Uri,target:Target,score:Int){
        check(score in -1..100)
        checkDeviceRevision(activity,uri,target)
        val registry=NexusRegistry(activity)
        if(target.coreId!=null){
            val previous=target.sha?.let{registry.fileRating(it)}?:-1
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
            if(previous>=0)target.sha?.let{registry.clearFileRatingIf(it,previous)}
        }else{
            val sha=target.sha?:throw IllegalStateException("No verified content identity")
            registry.setFileRating(sha,score)
            check(registry.fileRating(sha)==score){"Content rating could not be confirmed. Reopen to check."}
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
                      observed:NexusObservedDeviceImage?=null):android.view.View =
        checkNotNull(showInternal(activity,uri,mime,title,null,panel.rating,panel,observed))

    @JvmStatic fun show(activity:Activity,uri:Uri,mime:String?,title:String?){
        showInternal(activity,uri,mime,title,null)
    }
    internal fun showObserved(activity:Activity,uri:Uri,mime:String?,title:String?,observed:NexusObservedDeviceImage?){
        showInternal(activity,uri,mime,title,null,observed=observed)
    }
    @JvmStatic fun showWithOpen(activity:Activity,uri:Uri,mime:String?,title:String?,open:Runnable){
        showInternal(activity,uri,mime,title,open)
    }
    @JvmStatic fun showRating(activity:Activity,uri:Uri,mime:String?,title:String?){
        showInternal(activity,uri,mime,title,null,ratingOnly=true)
    }
    /** Read actual original bounds; shared by both file and artwork metadata. */
    internal fun readImageGeometry(activity:Activity,uri:Uri,signal:android.os.CancellationSignal?=null):Pair<Int,Int>? = runCatching{
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        signal?.throwIfCanceled()
        activity.contentResolver.openFileDescriptor(uri,"r",signal)?.use{handle->
            BitmapFactory.decodeFileDescriptor(handle.fileDescriptor,null,bounds)
        }
        signal?.throwIfCanceled()
        if(bounds.outWidth<=0||bounds.outHeight<=0)null else bounds.outWidth to bounds.outHeight
    }.getOrNull()

    internal fun describe(activity:Activity,uri:Uri,type:String,signal:android.os.CancellationSignal?=null):String {
        val resolver=activity.contentResolver
        val size=runCatching {
            if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
                FgTeraboxDocumentsProvider.sizeHint(uri)
            }else{
                resolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null,signal)?.use { cursor ->
                    if(cursor.moveToFirst()&&!cursor.isNull(0))cursor.getLong(0) else -1L
                }?:-1L
            }
        }.getOrDefault(-1L)
        signal?.throwIfCanceled()
        val geometry=if(type.startsWith("image/")) readImageGeometry(activity,uri,signal)
            ?.let{"${it.first} × ${it.second} px"} else null
        return listOfNotNull(geometry,size.takeIf { it>=0L }?.let { Formatter.formatFileSize(activity,it) },type)
            .joinToString(" · ")
    }
    private fun showInternal(activity:Activity,uri:Uri,mime:String?,title:String?,open:Runnable?,
                             ratingOnly:Boolean=false,panel:ViewerPanel?=null,observed:NexusObservedDeviceImage?=null):android.view.View?{
        val type=mime?:activity.contentResolver.getType(uri)?:"application/octet-stream"
        lateinit var dialog:AlertDialog
        fun visible()=panel?.visible?:dialog.isShowing
        fun closeSheet(){if(panel!=null)panel.close() else dialog.dismiss()}
        var target:Target?=null
        val body=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=design.px(activity,if(panel==null)20 else 10)
            setPadding(pad,pad,pad,pad)
        }
        val info=design.text(activity,type,12f,design.secondary)
        val status=design.text(activity,"Reading file metadata…",15f,design.white,true)
        val suggestionText=if(type.startsWith("image/")&&(panel==null||ratingOnly))
            design.text(activity,"Checking the suggested rating…",14f,design.secondary).apply{
                setPadding(0,design.px(activity,4),0,design.px(activity,4))
                setSingleLine(false)
                maxLines=6
            } else null
        val slider=SeekBar(activity).apply{
            max=100;progress=50;isEnabled=false;minHeight=design.px(activity,48)
            contentDescription="Personal rating from zero to one hundred"
            progressTintList=android.content.res.ColorStateList.valueOf(design.primary)
            thumbTintList=android.content.res.ColorStateList.valueOf(design.primary)
            progressBackgroundTintList=android.content.res.ColorStateList.valueOf(design.border)
        }
        if(!ratingOnly&&panel==null)body.addView(info)
        if(panel==null||ratingOnly){
            if(panel==null)section(body,"Personal rating")
            body.addView(status)
            suggestionText?.let{body.addView(it,design.lp(activity))}
            body.addView(slider)
        }
        val precisionRow=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL}
        val decrease=android.widget.Button(activity).apply{text="−1";isAllCaps=false;isEnabled=false
            contentDescription="Decrease personal rating by one"}
        val increase=android.widget.Button(activity).apply{text="+1";isAllCaps=false;isEnabled=false
            contentDescription="Increase personal rating by one"}
        precisionRow.addView(decrease,LinearLayout.LayoutParams(0,design.px(activity,48),1f))
        precisionRow.addView(increase,LinearLayout.LayoutParams(0,design.px(activity,48),1f))
        if(panel==null||ratingOnly)body.addView(precisionRow)
        fun ratingControls(enabled:Boolean){
            slider.isEnabled=enabled;decrease.isEnabled=enabled;increase.isEnabled=enabled
        }
        if(!ratingOnly){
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
        if (type.startsWith("image/")) body.addView(android.widget.Button(activity).apply {
            text = "Analyse artwork"
            setOnClickListener {
                closeSheet()
                NexusArtworkAnalysis.show(activity, uri, type, title ?: "Artwork")
            }
        })
        if(NexusArchiveOperation.available(activity,uri)||type.startsWith("image/")||uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
            body.addView(android.widget.Button(activity).apply{
                text="Add to collection"
                setOnClickListener{NexusCollectionActions.add(activity,uri,type)}
            })
        }
        if(uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
            body.addView(android.widget.Button(activity).apply{
                text="Verify cloud identity"
                setOnClickListener{NexusCloudActions.verifyIdentity(activity,uri,title?:"File",type){closeSheet();if(panel==null)showInternal(activity,uri,type,title,open)}}
            })
            if(type.startsWith("video/"))body.addView(android.widget.Button(activity).apply{
                text="Edit cloud video / transcode"
                setOnClickListener{NexusVideoCloudEdit.open(activity,uri,title?:"Video",type)}
            })
            body.addView(android.widget.Button(activity).apply{
                text="Pin offline"
                setOnClickListener{NexusCloudActions.pin(activity,uri,title?: "File",type)}
            })
            if(NexusCanonicalNaming.available(type,title.orEmpty()))body.addView(android.widget.Button(activity).apply{
                text=if(type.startsWith("image/"))"Confirm cosplay identity" else "Confirm model identity"
                setOnClickListener{NexusCanonicalNaming.show(activity,uri,title?:"File",type)}
            })
            body.addView(android.widget.Button(activity).apply{
                text="Move or rename"
                setOnClickListener{NexusCloudActions.move(activity,uri)}
            })
            if(FgTeraboxDocumentsProvider.revisionForUri(uri)!=null)body.addView(android.widget.Button(activity).apply{
                text="Delete selected original"
                setOnClickListener{closeSheet();NexusCloudActions.delete(activity,uri)}
            })
        }
        NexusDeviceOrganization.treeFor(activity,uri)?.let{tree->
            body.addView(android.widget.Button(activity).apply{
                text=if(NexusDeviceOrganization.hasWrite(activity,tree))"Move, rename, copy or delete" else "Copy to connected folder"
                setOnClickListener{closeSheet();NexusDeviceOrganizationActions.showDocument(activity,tree,uri)}
            })
        }
        if(NexusArchiveOperation.available(activity,uri)||
            uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
            body.addView(android.widget.Button(activity).apply{
                text="Send to specialist"
                setOnClickListener{NexusPartnerActions.show(activity,uri,title?:"File",type)}
            })
        }
        if(NexusArchiveOperation.available(activity,uri)){
            if(uri.getQueryParameter("location")!=null){
                val upload=android.widget.Button(activity).apply{
                    text="Upload to TeraBox";visibility=android.view.View.GONE
                    setOnClickListener{closeSheet();NexusPhoneUploadActions.offerLibrary(activity,uri)}
                }
                body.addView(upload)
                worker.execute{
                    val available=runCatching{NexusPhoneUpload.library(activity.applicationContext,uri)}.isSuccess
                    if(available)activity.runOnUiThread{
                        if(!activity.isFinishing&&!activity.isDestroyed)upload.visibility=android.view.View.VISIBLE
                    }
                }
            }
            body.addView(android.widget.Button(activity).apply{
                text="Local storage and cloud copy"
                setOnClickListener{NexusRetentionActions.show(activity,uri)}
            })
            body.addView(android.widget.Button(activity).apply{
                text="Related editions and outputs"
                setOnClickListener{
                    worker.execute{
                        val result=runCatching{NexusRegistry(activity).related(uri.lastPathSegment,80)}
                        activity.runOnUiThread{
                            if(!activity.isFinishing&&!activity.isDestroyed){
                                result.onSuccess{rows->
                                    val dialog=AlertDialog.Builder(activity).setTitle("Related files").setPositiveButton("Close",null)
                                    if(rows.isEmpty())dialog.setMessage("No recorded related files")
                                    else dialog.setItems(rows.map{it.displayName}.toTypedArray()){_,which->
                                        val item=rows[which]
                                        NexusFileOpen.open(activity,NexusLibraryProvider.uriFor(activity,item.sha256),item.mime,item.displayName)
                                    }
                                    dialog.show()
                                }.onFailure{status.text="Related files unavailable"}
                            }
                        }
                    }
                }
            })
            body.addView(android.widget.Button(activity).apply{
                text="Verify or recover original"
                setOnClickListener{
                    activity.startActivity(android.content.Intent(activity,NexusRecoveryActivity::class.java)
                        .putExtra("sha256",uri.lastPathSegment))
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
                text="Offline translation & book tools"
                setOnClickListener{
                    closeSheet()
                    NexusCloudActions.withVerifiedOriginal(activity,uri,title?:"Book",type){item->
                        showInternal(activity,NexusLibraryProvider.uriForItem(activity,item),
                            item.mime,item.displayName,open)
                    }
                }
            })
        }
        if(NexusArchiveOperation.available(activity,uri)&&NexusBookIndex.supported(type)){
            body.addView(android.widget.Button(activity).apply{
                text="Offline translation"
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
                                "Open Offline translation and choose the registered original before editing terminology."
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
                                            "Open Offline translation and choose the registered original to index this book."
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
            if(type.startsWith("image/")||type.startsWith("video/")){
                body.addView(android.widget.Button(activity).apply{
                    text=if(type.startsWith("video/"))"Extract video frame" else "Resize or convert"
                    setOnClickListener{mediaAction{NexusMediaActions.derivative(activity,it,type)}}
                })
            }
        }
        if(type.startsWith("image/")){
            val nativeSimilar=android.widget.Button(activity).apply{
                text="Find native visual matches";isEnabled=false
            }
            body.addView(nativeSimilar)
            val comparisonSignal=android.os.CancellationSignal()
            var comparisonBusy=false
            fun exactBefore(expected:Target,input:String){
                comparisonSignal.throwIfCanceled()
                val reopened=identify(activity,uri,type)
                require(reopened.sha==input&&reopened.remote==expected.remote&&
                    reopened.localSource==expected.localSource&&
                    (!expected.boundCloud||reopened.boundCloud&&reopened.coreUri==expected.coreUri)){
                    "The current original could not be reverified."
                }
            }
            fun matchingPage(expected:Target,input:String,after:NexusResultIndex.Cursor?){
                comparisonBusy=true;nativeSimilar.isEnabled=false;nativeSimilar.text="Checking the original…"
                worker.execute{
                    val found=runCatching{
                        exactBefore(expected,input)
                        NexusIdentificationSimilarity.forOriginal(activity.applicationContext,input,comparisonSignal,after)
                    }
                    activity.runOnUiThread nativePageUi@{
                        if(activity.isFinishing||activity.isDestroyed||!visible())return@nativePageUi
                        comparisonBusy=false;nativeSimilar.isEnabled=target?.sha!=null;nativeSimilar.text="Find native visual matches"
                        if(target?.sha!=input||target?.remote!=expected.remote)return@nativePageUi
                        found.onSuccess{(matches,next)->
                            val labels=matches.map{row->
                                (if(row.project.isNullOrEmpty())"Independent work" else "Project "+row.project.take(8))+
                                    " · "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(row.created))+
                                    " · E08 "+row.revision.take(8)
                            }+(if(next!=null)listOf("Continue through saved observations")else emptyList())
                            val sheet=AlertDialog.Builder(activity).setTitle("Choose an exact saved observation")
                                .setNegativeButton("Close",null)
                            if(labels.isEmpty())sheet.setMessage("No retained native visual response is indexed for this exact original. Identification can observe it on the phone with your approval. No new analysis ran.")
                            else sheet.setItems(labels.toTypedArray()){_,index->
                                val row=matches.getOrNull(index)
                                if(row==null&&next!=null)matchingPage(expected,input,next)
                                else if(row!=null){
                                    comparisonBusy=true;nativeSimilar.isEnabled=false;nativeSimilar.text="Checking the original…"
                                    worker.execute{
                                        val result=runCatching{
                                            exactBefore(expected,input)
                                            NexusIdentificationSimilarity.checkOriginal(activity.applicationContext,row,input,comparisonSignal)
                                        }
                                        activity.runOnUiThread nativeOpenUi@{
                                            if(activity.isFinishing||activity.isDestroyed||!visible())return@nativeOpenUi
                                            comparisonBusy=false;nativeSimilar.isEnabled=target?.sha!=null;nativeSimilar.text="Find native visual matches"
                                            if(target?.sha!=input||target?.remote!=expected.remote)return@nativeOpenUi
                                            result.onSuccess{activity.startActivity(NexusExecutableResultsActivity.similar(activity,row))}
                                                .onFailure{AlertDialog.Builder(activity).setMessage("The exact original or observation changed. Choose it again.")
                                                    .setPositiveButton("Close",null).show()}
                                        }
                                    }
                                }
                            }
                            sheet.show()
                        }.onFailure{
                            AlertDialog.Builder(activity).setMessage("Could not verify native visual evidence for this exact original.")
                                .setPositiveButton("Close",null).show()
                        }
                    }
                }
            }
            nativeSimilar.setOnClickListener{
                val original=target?:return@setOnClickListener
                val digest=original.sha?:return@setOnClickListener
                if(!comparisonBusy)matchingPage(original,digest,null)
            }
            nativeSimilar.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
                override fun onViewAttachedToWindow(v:android.view.View){}
                override fun onViewDetachedFromWindow(v:android.view.View){comparisonSignal.cancel()}
            })
            val similar=android.widget.Button(activity).apply{
                text="Find similar artwork";isEnabled=false
            }
            body.addView(similar)
            val copies=android.widget.Button(activity).apply{
                text="Find exact copies";isEnabled=false
            }
            body.addView(copies)
            var checkingSource=false
            fun compareArtwork(exact:Boolean){
                if(checkingSource)return
                val identity=target?:return
                val id=identity.coreId?:return
                checkingSource=true
                similar.isEnabled=false;copies.isEnabled=false
                val chosen=if(exact)copies else similar
                chosen.text="Checking original…"
                worker.execute{
                    val result=runCatching{
                        StandaloneRuntime.initialize(activity.applicationContext)
                        val reopened=identify(activity,uri,type)
                        check(reopened.coreId==id && reopened.remote==identity.remote &&
                            (identity.sha==null || reopened.sha==identity.sha) &&
                            reopened.localSource==identity.localSource &&
                            (!identity.boundCloud || reopened.boundCloud && reopened.coreUri==identity.coreUri)){
                            "The selected artwork changed. Reopen details."
                        }
                        val source=checkNotNull(StandaloneRuntime.nexusRatingSource(id)){
                            "The selected artwork is no longer available."
                        }
                        if(exact){
                            val remote=identity.remote
                            // A unique matching SHA can give the file a useful
                            // rating. It cannot select a different location as
                            // the owner's duplicate survivor.
                            check(if(remote==null)source==identity.localSource&&source.uri==uri.toString()
                                else source.account==remote.account&&source.path==remote.path&&
                                    source.remoteId==remote.fsId&&source.bytes==remote.bytes&&
                                    remote.md5.isNotBlank()&&source.checksum.equals(remote.md5,true)){
                                "The selected location needs its own analysed artwork record."
                            }
                        }
                        source
                    }
                    activity.runOnUiThread{
                        if(activity.isFinishing||activity.isDestroyed||!visible())return@runOnUiThread
                        checkingSource=false
                        copies.text="Find exact copies";copies.isEnabled=target?.coreId!=null
                        similar.text="Find similar artwork";similar.isEnabled=target?.coreId!=null
                        if(identity!==target)return@runOnUiThread
                        result.onSuccess{source->
                            if(exact)showNexusExactComparison(activity,id,source)
                            else showNexusVisualComparison(activity,id,source)
                        }.onFailure{
                            AlertDialog.Builder(activity).setMessage(if(exact)
                                "Could not verify this exact location. Check access and analyse the selected artwork, then reopen its details."
                                else "Visual search unavailable: "+it.message.orEmpty().take(120))
                                .setPositiveButton("Close",null).show()
                        }
                    }
                }
            }
            similar.setOnClickListener{compareArtwork(false)}
            copies.setOnClickListener{compareArtwork(true)}
            // The same verified Core identity used for rating controls access
            // to similarity search. Generic files do not invent a Core ID.
            val originalStatus=status
            originalStatus.addTextChangedListener(object:android.text.TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                    if(!checkingSource){
                        similar.isEnabled=target?.coreId!=null
                        copies.isEnabled=target?.coreId!=null
                    }
                    nativeSimilar.isEnabled=!comparisonBusy&&target?.sha!=null
                }
                override fun afterTextChanged(s:android.text.Editable?){}
            })
        }
        styleActions(body)
        groupActions(body,type,panel!=null)
        }
        var selected:Int?=null
        var saving=false
        val cancelled=java.util.concurrent.atomic.AtomicBoolean(false)
        val ratingActive={ !cancelled.get()&&!activity.isFinishing&&!activity.isDestroyed }
        val scroll=android.widget.ScrollView(activity).apply{addView(body)}
        val reads=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.Main.immediate)
        fun stopWatching(){
            if(cancelled.getAndSet(true))return
            reads.cancel()
            if(panel==null){
                val left=(openSheets[uri]?:1)-1
                if(left>0)openSheets[uri]=left else openSheets.remove(uri)
            }
        }
        fun startWatching(save:android.widget.Button,neutral:android.widget.Button){
            if(panel==null&&!ratingOnly)reads.launch{
                try{info.text=NexusMetadataRead.readWithSignal{signal->describe(activity,uri,type,signal)}}
                catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){info.text="$type · source dimensions unavailable"}
            }
            save.isEnabled=false;neutral.isEnabled=open!=null
            var suggestionJob:kotlinx.coroutines.Job?=null
            fun showSuggestion(identity:Target){
                val view=suggestionText?:return
                suggestionJob?.cancel()
                view.setOnClickListener(null)
                view.text="Checking the suggested rating…"
                suggestionJob=reads.launch{
                    try{
                        val label=NexusMetadataRead.read{suggestion(activity,uri,identity)}
                        if(visible()&&target===identity&&!activity.isFinishing&&!activity.isDestroyed)
                            view.text=label
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){
                        if(visible()&&target===identity&&!activity.isFinishing&&!activity.isDestroyed){
                            view.text="Suggested rating unavailable · tap to retry"
                            view.setOnClickListener{showSuggestion(identity)}
                        }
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
                        var current=identify(activity,uri,type,observed=observed,active=ratingActive)
                        check(current.remote==identity.remote &&
                            (identity.sha==null||current.sha==identity.sha) &&
                            (identity.coreId==null||current.coreId==identity.coreId) &&
                            (identity.deviceRevision==null||current.deviceRevision==identity.deviceRevision) &&
                            current.localSource==identity.localSource &&
                            (!identity.boundCloud||(current.boundCloud&&current.coreUri==identity.coreUri))){
                            "File identity changed; reopen details before saving"
                        }
                        // A selected remote object may be browsed before any SHA is
                        // cached. Resolve it inside Save, using the existing streaming
                        // verifier without a permanent copy or separate manual action.
                        if(current.remote!=null&&current.sha==null&&!current.boundCloud){
                            val expected=current.remote
                            val verified=NexusCloudIdentity.verifySelected(activity.applicationContext,uri,
                                title?:"File",type,expected,
                                {cancelled.get()||activity.isFinishing||activity.isDestroyed}){received,total->
                                activity.runOnUiThread{
                                    if(visible()&&!cancelled.get())status.text="Verifying unregistered original · "+
                                        android.text.format.Formatter.formatFileSize(activity,received)+" / "+
                                        android.text.format.Formatter.formatFileSize(activity,total)
                                }
                            }
                            current=identify(activity,uri,type,active=ratingActive)
                            check(current.remote==expected&&current.sha==verified.sha256){
                                "Selected cloud file changed during rating"
                            }
                        }
                        check(!cancelled.get()&&!activity.isFinishing&&!activity.isDestroyed){"Rating cancelled"}
                        check(current.sha!=null||current.coreId!=null){"Stable file identity unavailable"}
                        write(activity,uri,current,value)
                        current.copy(retainedManual=if(current.coreId!=null)value else null)
                    }
                    activity.runOnUiThread{
                        if(result.isSuccess)ratingRevision.intValue++
                        if(!visible()||activity.isFinishing||activity.isDestroyed)return@runOnUiThread
                        saving=false;ratingControls(true);neutral.isEnabled=true
                        result.onSuccess{resolved->
                            target=resolved
                            showSuggestion(resolved)
                            selected=null;status.text=if(value<0)"Rating cleared" else "Saved rating: "+value+"/100"
                        }.onFailure{
                            suggestionText?.text="Suggested rating unavailable · reopen to verify the original"
                            status.text="Save not confirmed ("+(if(value<0)"clear" else "$value/100")+"): "+it.message.orEmpty().take(120)
                            save.isEnabled=selected!=null
                        }
                    }
                }
            }
            slider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onStartTrackingTouch(bar:SeekBar){}
                override fun onStopTrackingTouch(bar:SeekBar){}
                override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){
                    if(fromUser&&!saving){
                        selected=value;status.text="Unsaved: "+value+"/100";save.isEnabled=target!=null
                    }
                }
            })
            fun selectScore(value:Int){
                if(saving||target==null)return
                val bounded=value.coerceIn(0,100)
                slider.progress=bounded
                selected=bounded;status.text="Unsaved: $bounded/100";save.isEnabled=true
            }
            decrease.setOnClickListener{selectScore(slider.progress-1)}
            increase.setOnClickListener{selectScore(slider.progress+1)}
            save.setOnClickListener{selected?.let(::commit)}
            neutral.setOnClickListener{if(open!=null){closeSheet();open.run()}else commit(-1)}
            fun loadRating(){
                status.setOnClickListener(null)
                status.text="Reading personal rating…"
                reads.launch{
                    try{
                        val (identity,scores)=NexusMetadataRead.read{
                            val current=identify(activity,uri,type,observed=observed,active=ratingActive)
                            check(current.sha!=null||current.coreId!=null||current.remote!=null){"Stable file identity unavailable"}
                            current to read(activity,current)
                        }
                        if(!visible()||activity.isFinishing||activity.isDestroyed)return@launch
                        target=identity
                        showSuggestion(identity)
                        slider.progress=if(scores.manual>=0)scores.manual else scores.pending?:50
                        ratingControls(true);neutral.isEnabled=true
                        status.text=when{
                            scores.pending!=null->"Core rating: "+(if(scores.manual>=0)scores.manual.toString() else "unrated")+
                                "; saved content rating: "+scores.pending+". Select and save to reconcile."
                            scores.manual>=0->"Rating: "+scores.manual+"/100"
                            identity.sha==null&&identity.coreId==null->"Personal rating not verified. Save verifies this original."
                            else->"Unrated"
                        }
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(failure:Exception){
                        suggestionText?.text="Suggested rating unavailable · retry the source lookup"
                        status.text="Rating unavailable: "+failure.message.orEmpty().take(100)+" · Tap to retry"
                        status.setOnClickListener{loadRating()}
                    }
                }
            }
            loadRating()
        }
        if(panel!=null){
            fun action(label:String)=android.widget.Button(activity).apply{
                text=label;isAllCaps=false;textSize=14f;minHeight=design.px(activity,48)
                contentDescription="$label personal rating"
                setTextColor(design.primary);background=design.touch(activity,design.raised,12,design.border)
            }
            val save=action("Save")
            val clear=action("Clear")
            if(ratingOnly)body.addView(LinearLayout(activity).apply{
                orientation=LinearLayout.HORIZONTAL
                addView(clear,LinearLayout.LayoutParams(0,design.px(activity,48),1f))
                addView(save,LinearLayout.LayoutParams(0,design.px(activity,48),1f))
            },design.lp(activity,6,0))
            panel.mount(::stopWatching)
            startWatching(save,clear)
            return scroll
        }
        dialog=AlertDialog.Builder(activity).setTitle(title?:"File details")
            .setView(scroll).setPositiveButton("Save rating",null)
            .setNegativeButton("Close",null)
            .setNeutralButton(if(open==null)"Clear rating" else "Open file",null).create()
        dialog.setOnDismissListener{stopWatching()}
        dialog.setOnShowListener{
            openSheets[uri]=(openSheets[uri]?:0)+1
            dialog.window?.setBackgroundDrawable(design.shape(activity,design.surface,24,design.border))
            listOf(AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL).forEach{which->
                dialog.getButton(which)?.apply{isAllCaps=false;textSize=14f;minHeight=design.px(activity,48);setTextColor(design.primary)}
            }
            startWatching(dialog.getButton(AlertDialog.BUTTON_POSITIVE),dialog.getButton(AlertDialog.BUTTON_NEUTRAL))
        }
        dialog.show()
        return null
    }
}
