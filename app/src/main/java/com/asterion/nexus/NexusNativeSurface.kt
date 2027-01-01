package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.azrael.pixivdumpsync.NocturneDesign
import org.asterion.runtime.PackageView
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Current neutral package surface. The shared PackageView handles the actual
 * representations, native actions and rendering. Nexus supplies only the
 * installed Library port, owner trust and Android input selection. */
internal class NexusNativeSurface(
    private val activity:Activity,
    private val intent:Intent,
    private val selectDocument:(Intent,Int)->Unit,
    private val onClose:()->Unit,
    private val embedded:Boolean=false,
    private val expectedProfile:String?=null,
    private val inspected:(org.json.JSONObject)->Unit={},
    private val onInteraction:()->Unit={},
    private val productionProject:String?=null
):android.content.ContextWrapper(activity),java.io.Closeable{
    lateinit var content:android.view.View
        private set
    private val isDestroyed get()=activity.isDestroyed
    private val window get()=activity.window
    private fun finish()=onClose()
    private fun setContentView(value:android.view.View){content=value}
    private fun runOnUiThread(action:()->Unit)=activity.runOnUiThread(action)
    private fun startActivityForResult(value:Intent,request:Int)=selectDocument(value,request)
    private val RESULT_OK=Activity.RESULT_OK
    private val io=Executors.newSingleThreadExecutor()
    private val disposed=AtomicBoolean(false)
    private var active:NexusNativeDocumentSession?=null // worker-owned
    private var signal:CancellationSignal?=null
    private var retentionSignal:CancellationSignal?=null
    private var methodologyReplayHold:java.io.Closeable?=null
    private var selectionSignal:CancellationSignal?=null
    private var view:PackageView?=null
    private data class InputChoice(val surface:PackageView,val multiple:Boolean,val selection:PackageView.InputSelection)
    private var inputChoice:InputChoice?=null
    private data class TrustChoice(val surface:PackageView,val revision:String,val dependencies:List<Uri>)
    private var trustChoice:TrustChoice?=null
    private var dependencyChoice:PackageView?=null
    private data class OutputChoice(val surface:PackageView,val selection:PackageView.OutputSelection)
    private var outputChoice:OutputChoice?=null
    private var rasterReview:NexusRasterRefinementPanel?=null
    private lateinit var source:Uri
    private lateinit var panel:LinearLayout
    private lateinit var status:TextView
    private lateinit var action:Button
    private lateinit var dependencyAction:Button
    private lateinit var recognitionAction:Button
    private lateinit var productionAction:Button
    private var executableTools:Button?=null
    private var dependencyIssue:String?=null
    private var recognitionReview:NexusNativeRecognitionReviewDialog?=null
    private var dependencyUris:List<Uri> = emptyList()
    private var dependencyCatalog=false
    // Keep originals selected during this Activity protected across exact
    // session reopens. These identifiers do not restore their grants.
    private val sessionInputs=linkedSetOf<Uri>()
    private val artworkPins=linkedSetOf<Uri>()
    private var selectedArtwork:Uri?=null
    private var selectedArtworkMime:String?=null
    private var selectedArtworkName:String="Selected artwork"
    private var displayedRevision:String?=null
    private var retainedState:Bundle?=null
    private var privateReview:NexusPrivateReviewSource.Binding?=null
    private var privateTrust:JSONObject?=null
    private val packedExecutable get()=privateReview?.kind=="pack"
    private val integratedExecutable get()=privateReview?.kind=="integrated"
    private val ownedKnowledge get()=privateReview?.kind=="knowledge"
    private var completeMethodology=false
    private var themeMethodCreation=false
    private val savedMethodology get()=ownedKnowledge&&privateReview?.profile=="K02"&&completeMethodology
    private var completeTheme=false
    private val savedTheme get()=ownedKnowledge&&privateReview?.profile=="K03"&&completeTheme
    private var completeStyle=false
    private val savedStyle get()=ownedKnowledge&&privateReview?.profile=="K04"&&completeStyle
    private var completeArtist=false
    private val savedArtist get()=ownedKnowledge&&privateReview?.profile=="K05"&&completeArtist
    private var completeMotion=false
    private val savedMotion get()=ownedKnowledge&&privateReview?.profile=="K06"&&completeMotion
    private val savedCreativeKnowledge get()=savedMethodology||savedTheme||savedStyle||savedArtist||savedMotion
    private var pendingMethodologyProducer:Uri?=null
    private var pendingArtistVoice:Uri?=null
    private val canChooseCooperators get()=if(savedCreativeKnowledge)active?.durableTasks!=true else !compute
    private var pendingImprovement=false
    @Volatile private var approvedKnowledge:JSONObject?=null
    @Volatile private var measured:List<NexusMeasuredProduction.Route> = emptyList()
    private var busy=false
    private var compute=false
    private var productionTrust:NexusNativeOpeningSettings.Saved?=null
    private val trustRequest=821
    private val mediaRequest=822
    private val dependencyRequest=823
    private val outputRequest=824
    private val styleGrantRequest=825
    private var styleGrantPending=false

    private fun unavailableEntry(reason:String){
        // Invalid or revoked launches are expected. Keep a recoverable
        // screen rather than looking like the app vanished on tap.
        val message=TextView(this).apply{
            text=reason
            textSize=16f
            setTextColor(NocturneDesign.white)
        }
        val back=Button(this).apply{text="Back to workspace";isAllCaps=false;setOnClickListener{finish()}}
        val pad=(resources.displayMetrics.density*20).toInt()
        setContentView(LinearLayout(this).apply{
            setBackgroundColor(NocturneDesign.background)
            setPadding(pad,pad,pad,pad)
            orientation=LinearLayout.VERTICAL
            addView(message,LinearLayout.LayoutParams(-1,-2))
            addView(back,LinearLayout.LayoutParams(-1,-2))
        })
    }

    fun create(state:Bundle?){
        retainedState=state?:Bundle()
        content=TextView(activity).apply{text="Opening Asterion…"}
        val selected=intent?.data
        if(selected==null||selected.scheme!="content"){
            unavailableEntry("The selected file is unavailable. Go back and choose it again.")
            return
        }
        source=selected
        if(selected.authority==packageName+".native-review"){
            try{
                privateReview=NexusPrivateReviewSource.parse(this,selected).also{binding->
                    retainedState?.getString("nexus.inspectedRevision")?.let{expected->require(binding.revision==expected)}
                }
                if(ownedKnowledge){
                    val row=NexusKnowledgeFiles.metadata(applicationContext,checkNotNull(privateReview))
                    updateKnowledgeWorkspace(row)
                }
                if(!integratedExecutable&&!ownedKnowledge)
                    privateTrust=NexusNativeDocumentSession.validatedTrust(intent.getStringExtra("reviewPublicTrust")
                        ?:throw IOException("Exact public trust is required for private review"))
            }catch(_:Exception){
                unavailableEntry("This private revision could not be verified. Go back and reopen it from its workspace.")
                return
            }
        }
        if(ownedKnowledge)pendingMethodologyProducer=intent.getStringExtra(when(privateReview?.profile){
            "K03"->"themeProducer";"K04"->"styleProducer";"K05"->"artistProducer";"K06"->"motionProducer";else->"methodologyProducer"})?.let(Uri::parse)
        if(integratedExecutable&&privateReview?.profile=="E06"){
            pendingArtistVoice=intent.getStringExtra(NexusVoiceArtists.EXTRA)?.let(Uri::parse)
        }
        selectedArtwork=intent.getStringExtra("selectedArtwork")?.let(Uri::parse)?.takeIf{it.scheme=="content"&&it!=source}
        selectedArtworkMime=intent.getStringExtra("selectedArtworkMime")?.takeIf{it.startsWith("image/")}
        selectedArtworkName=intent.getStringExtra("selectedArtworkName")?.takeIf{it.isNotBlank()}?:"Selected artwork"
        if(selectedArtwork!=null&&selectedArtworkMime==null){
            unavailableEntry("The selected artwork has no supported image format. Go back and choose a verified image.")
            return
        }
        val root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(NocturneDesign.background)
        }
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        val back=Button(this).apply{ text="Back";isAllCaps=false;setOnClickListener{finish()} }
        val title=TextView(this).apply{
            text=intent.getStringExtra("title")?.takeIf{it.isNotBlank()}?:"Asterion"
            textSize=17f;setTextColor(NocturneDesign.white);maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
        }
        action=Button(this).apply{
            text="Enable computation";isAllCaps=false
            setOnClickListener{
                if(savedCreativeKnowledge){
                    val revision=displayedRevision
                    if(revision==null){open(null,retainedRevision());return@setOnClickListener}
                    if(active?.durableTasks==true){open(null,revision);return@setOnClickListener}
                    if(dependencyIssue!=null){status.text=dependencyIssue;return@setOnClickListener}
                    AlertDialog.Builder(this@NexusNativeSurface).setTitle(when{savedTheme->"Open Theme workspace?";savedStyle->"Open Art Style studio?";savedArtist->"Open Artist studio?";savedMotion->"Open Motion studio?";else->"Open Methodology Laboratory?"})
                        .setMessage("Use this exact saved Knowledge and the selected cooperating files. Native results and experiments are retained separately; the original file is unchanged.")
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton(when{savedTheme->"Open workspace";savedStyle||savedArtist||savedMotion->"Open studio";else->"Open Laboratory"}){_,_->open(null,revision,durable=true)}.show()
                    return@setOnClickListener
                }
                if(compute)open(null,displayedRevision)
                else if(displayedRevision!=null){
                    val surface=view?:return@setOnClickListener
                    if(pickerPending())return@setOnClickListener
                    if(dependencyIssue!=null){status.text=dependencyIssue;return@setOnClickListener}
                    val choice=TrustChoice(surface,checkNotNull(displayedRevision),dependencyUris.toList())
                    val saved=if(packedExecutable)null else NexusNativeOpeningSettings.read(this@NexusNativeSurface,source,choice.revision,choice.dependencies,productionProject)
                    if(saved!=null)loadTrust(choice,saved.uri,saved)
                    else selectTrust(choice)
                }else open(null,retainedRevision())
            }
            setOnLongClickListener{
                val current=view
                val revision=displayedRevision
                if(!compute&&!busy&&current!=null&&revision!=null&&!pickerPending()&&dependencyIssue==null){
                    selectTrust(TrustChoice(current,revision,dependencyUris.toList()));true
                }else false
            }
        }
        dependencyAction=Button(this).apply{
            text="Files";isAllCaps=false
            contentDescription="Select cooperating Knowledge and Executable files"
            setOnClickListener{
                val surface=view
                if(!busy&&canChooseCooperators&&!pickerPending()&&surface!=null){
                    if(savedCreativeKnowledge)chooseMethodologyFiles(surface) else pickCooperators(surface)
                }
            }
            setOnLongClickListener{
                if(!busy&&canChooseCooperators&&!pickerPending()&&displayedRevision!=null){
                    AlertDialog.Builder(this@NexusNativeSurface).setTitle("Clear cooperating files?")
                        .setMessage("Remove only this workspace's retained file selection. Original files and native tasks remain untouched.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->
                            if(!busy&&canChooseCooperators&&!pickerPending())retainDependencies(emptyList())
                        }.show();true
                }else false
            }
        }
        header.addView(back);header.addView(title,LinearLayout.LayoutParams(0,-2,1f));header.addView(dependencyAction);header.addView(action)
        privateReview?.takeIf{integratedExecutable&&NexusExecutableTraining.creative(it.profile)}?.let{pin->
            title.text=pin.profile+" / "+NexusAstraTrainingState.label(pin.profile)
            val training=Button(this).apply{
                text="Training";isAllCaps=false
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                setTextColor(android.graphics.Color.rgb(194,223,239))
                setOnClickListener{activity.startActivity(NexusExecutableLearningActivity.training(activity,pin.profile))}
            }
            header.addView(training)
            executableTools=Button(this).apply{
                text="⋯";contentDescription="Inspect executable operations"
                isAllCaps=false;visibility=android.view.View.GONE
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                setTextColor(android.graphics.Color.rgb(194,223,239))
            }.also{header.addView(it)}
        }
        if(privateReview!=null&&!packedExecutable&&!savedCreativeKnowledge){dependencyAction.visibility=android.view.View.GONE;action.visibility=android.view.View.GONE}
        status=TextView(this).apply{
            setTextColor(NocturneDesign.white)
            setPadding(12,4,12,4)
        }
        panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        recognitionAction=Button(this).apply{text="Review retained recognition";isAllCaps=false;visibility=android.view.View.GONE}
        if(ownedKnowledge){
            listOf(back,dependencyAction,action).forEach{control->
                control.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                control.setTextColor(NocturneDesign.white)
                control.minHeight=0
            }
            title.text=privateReview?.profile.orEmpty()
        }
        root.addView(header,LinearLayout.LayoutParams(-1,-2))
        productionAction=Button(this).apply{
            text="Production";isAllCaps=false;visibility=android.view.View.GONE
            contentDescription="Open actual retained native production tasks"
            setOnClickListener{
                if(!busy&&!pickerPending()&&recognitionReview==null){
                    if(savedMethodology&&themeMethodCreation){
                        val pin=checkNotNull(privateReview)
                        activity.startActivity(NexusKnowledgeCreationActivity.themeMethod(activity,pin,
                            this@NexusNativeSurface.intent.getStringExtra("project").orEmpty()))
                        return@setOnClickListener
                    }
                    if(savedCreativeKnowledge){view?.showRetainedTasks();return@setOnClickListener}
                    AlertDialog.Builder(this@NexusNativeSurface).setTitle("Native production")
                        .setItems(arrayOf("Inspect retained tasks","Continue a task in background","Open native jobs")){_,which->
                            if(!busy&&!pickerPending())when(which){
                                0->view?.showRetainedTasks()
                                1->chooseBackgroundProduction()
                                2->activity.startActivity(Intent(activity,NexusNativeAcquisitionActivity::class.java))
                            }
                        }.show()
                }
            }
        }
        val statusRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        statusRow.addView(status,LinearLayout.LayoutParams(0,-2,1f));statusRow.addView(productionAction)
        privateReview?.takeIf{it.kind=="first"&&it.profile.matches(Regex("K0[1-6]"))}?.let{pin->
            statusRow.addView(Button(this).apply{
                text="Ask";isAllCaps=false;contentDescription="Ask this exact Knowledge file"
                setOnClickListener{activity.startActivity(NexusKnowledgeQuestionsActivity.intent(activity,pin))}
            })
            if(pin.kind=="knowledge"&&pin.profile=="K01")statusRow.addView(Button(this).apply{
                text="Facts";isAllCaps=false;contentDescription="Inspect this Character's signed identity facts"
                setOnClickListener{activity.startActivity(NexusCharacterFactsActivity.intent(activity,pin))}
            })
            if(pin.kind=="knowledge"&&pin.profile=="K02")statusRow.addView(Button(this).apply{
                text="Writing";isAllCaps=false;contentDescription="Retrieve this Methodology's original writing"
                setOnClickListener{activity.startActivity(NexusWrittenMethodologyActivity.intent(activity,pin))}
            })
        }
        root.addView(statusRow,LinearLayout.LayoutParams(-1,-2))
        root.addView(recognitionAction,LinearLayout.LayoutParams(-1,-2))
        root.addView(panel,LinearLayout.LayoutParams(-1,0,1f))
        if(!embedded)WindowCompat.setDecorFitsSystemWindows(window,false)
        if(!embedded)ViewCompat.setOnApplyWindowInsetsListener(root){v,insets->
            val safe=insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(safe.left,safe.top,safe.right,safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root);ViewCompat.requestApplyInsets(root)
        // A recreated Activity recovers the exact previously displayed
        // revision, not whatever newer revision happens to be available.
        // Never restore trust, signing, task or compute grants from a Bundle.
        if(integratedExecutable||ownedKnowledge&&!savedCreativeKnowledge){
            action.visibility=android.view.View.GONE
            dependencyAction.visibility=android.view.View.GONE
        }
        open(null,if(integratedExecutable||ownedKnowledge)privateReview?.revision else retainedRevision())
    }
    // A retry after a transient opening error must not silently open a
    // newer provider revision. A fresh explicit selection owns a new pin.
    private fun retainedRevision():String?=privateReview?.revision?:retainedState?.getString("nexus.inspectedRevision")

    fun saveState(outState:Bundle){
        displayedRevision?.let{outState.putString("nexus.inspectedRevision",it)}
        view?.currentAtlasTab()?.let{outState.putString("nexus.atlasTab",it)}
        val session=active
        val presentation=view?.currentPresentation()
        if(session!=null&&presentation!=null)NexusNativeKnowledgePresentation.save(outState,
            session.inspection.optString("profile"),session.revision,session.inspection.optString("namespace"),presentation)
    }

    private fun selectTrust(choice:TrustChoice){
        trustChoice=choice
        try{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("application/json").addCategory(Intent.CATEGORY_OPENABLE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),trustRequest)}
        catch(e:Exception){trustChoice=null;status.text=e.message?:"Trust document picker unavailable"}
    }

    private fun pickerPending()=styleGrantPending||inputChoice!=null||outputChoice!=null||trustChoice!=null||dependencyChoice!=null||rasterReview!=null
    private fun granted(uri:Uri,flags:Int,required:Int):Boolean =
        uri.scheme=="content"&&(flags and required)==required&&
            (checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),required)==
                android.content.pm.PackageManager.PERMISSION_GRANTED||
                // Same-UID providers need not create a separate URI grant.
                // Keep the explicit selection flags and actual provider I/O.
                packageManager.resolveContentProvider(uri.authority.orEmpty(),0)
                    ?.applicationInfo?.uid==android.os.Process.myUid())

    private fun selectedUris(data:Intent,maximum:Int):List<Uri>{
        val values=linkedSetOf<Uri>()
        data.clipData?.let{clip->
            require(clip.itemCount<=maximum){"Too many selected originals"}
            for(i in 0 until clip.itemCount){
                val uri=clip.getItemAt(i).uri?:throw IOException("Selection has no document URI")
                require(granted(uri,data.flags,Intent.FLAG_GRANT_READ_URI_PERMISSION)){"Selection has no live read grant"}
                values.add(uri)
            }
        }
        data.data?.let{uri->
            require(granted(uri,data.flags,Intent.FLAG_GRANT_READ_URI_PERMISSION)){"Selection has no live read grant"}
            values.add(uri)
        }
        require(values.size in 1..maximum){"Select the exact authorized document count"}
        return values.toList()
    }

    private fun releaseView():CountDownLatch{
        active?.cancelCatalog()
        retentionSignal?.cancel();retentionSignal=null
        selectionSignal?.cancel();selectionSignal=null
        recognitionReview?.dismiss();recognitionReview=null
        if(::recognitionAction.isInitialized)recognitionAction.visibility=android.view.View.GONE
        if(::productionAction.isInitialized)productionAction.visibility=android.view.View.GONE
        rasterReview?.close();rasterReview=null
        inputChoice=null;outputChoice=null;trustChoice=null;dependencyChoice=null
        artworkPins.forEach(NexusNativeArtworkProvider::revoke);artworkPins.clear()
        // PackageView owns a second serialized native worker. Cancelling
        // its actions does not establish that it has returned all descriptors,
        // media and native request handles. Never release the receiver session
        // until its explicit worker-drained callback has fired.
        val drained=CountDownLatch(1)
        retainedState?.let{if(view!=null)saveState(it)}
        val old=view;view=null
        val hold=methodologyReplayHold;methodologyReplayHold=null
        if(old==null){hold?.close();drained.countDown()} else old.closeWithRelease{hold?.close();drained.countDown()}
        panel.removeAllViews()
        return drained
    }

    private fun updateKnowledgeWorkspace(row:JSONObject){
        val available=NexusKnowledgeWorkspace.available(row)
        when(row.getString("profile")){
            "K02"->{completeMethodology=available;themeMethodCreation=row.optJSONObject("themeAutomaticDraw")!=null}
            "K03"->completeTheme=available
            "K04"->completeStyle=available
            "K05"->completeArtist=available
            "K06"->completeMotion=available
        }
    }

    private fun open(grant:NexusNativeTaskOptions.Admission?,expected:String?,durable:Boolean=false,
                     publicTrust:NexusNativeOpeningSettings.Saved?=null){
        if(busy||disposed.get()||pickerPending()||recognitionReview!=null)return
        if(privateReview!=null&&((durable&&!savedCreativeKnowledge)||(!packedExecutable&&grant!=null)))return
        val artistDependency=if(integratedExecutable&&privateReview?.profile=="E06"&&!durable)
            (pendingArtistVoice?:dependencyUris.singleOrNull())?.takeIf{uri->
                runCatching{NexusPrivateReviewSource.parse(applicationContext,uri).let{it.kind=="knowledge"&&it.profile in setOf("K01","K05")}}.getOrDefault(false)
            }else null
        val dependencies=if(artistDependency!=null)listOf(artistDependency)else if(grant!=null||durable&&savedCreativeKnowledge)dependencyUris.toList()else emptyList()
        val lazyCatalog=durable&&savedCreativeKnowledge&&dependencyCatalog
        busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
        val drained=releaseView()
        status.text="Opening exact package revision…"
        val cancellation=CancellationSignal()
        signal=cancellation
        io.execute{
            var failure:Throwable?=null
            var admittedDependencies=dependencies
            var admittedCatalog=lazyCatalog
            var autoMethodologyCatalogue=false
            try{
                // A failed reopen must never leave the old compute grant
                // active after the owner has requested revocation. Release
                // the prior exact session before admitting a new one.
                drained.await()
                val previous=active;active=null
                previous?.close()
                cancellation.throwIfCanceled()
                measured=emptyList()
                if(ownedKnowledge){
                    val pin=checkNotNull(privateReview)
                    NexusKnowledgeFiles.file(applicationContext,pin,cancellation)
                    val exact=NexusKnowledgeFiles.operationalMetadata(applicationContext,pin,cancellation)
                    updateKnowledgeWorkspace(exact)
                    require(!durable||savedCreativeKnowledge){"This exact signed Knowledge does not expose the requested production workspace."}
                }
                val priorWorkspace=if(savedCreativeKnowledge&&durable)
                    NexusNativeOpeningSettings.dependencies(applicationContext,source,checkNotNull(expected),productionProject) else null
                if(savedMethodology&&durable&&(dependencies.isEmpty()&&priorWorkspace==null||priorWorkspace?.automatic==true)){
                    // Newly available held Executables are selectable without
                    // overwriting the exact editions needed by earlier native
                    // tasks. A deliberate owner selection remains untouched.
                    val available=NexusMethodologyCooperators.executableChoices(applicationContext,cancellation).map{it.uri}
                    admittedDependencies=(dependencies+priorWorkspace?.uris.orEmpty()+available).distinct()
                    admittedCatalog=admittedDependencies.isNotEmpty()
                    autoMethodologyCatalogue=admittedCatalog
                }
                if(savedCreativeKnowledge&&durable&&(!savedMethodology||admittedDependencies.isNotEmpty()||priorWorkspace!=null))
                    NexusNativeOpeningSettings.rememberDependencies(applicationContext,source,checkNotNull(expected),productionProject,
                        admittedDependencies,admittedCatalog,automatic=autoMethodologyCatalogue)
                if(integratedExecutable)
                    pendingImprovement=NexusIntegratedExecutables.retained(applicationContext,checkNotNull(privateReview)).candidate
                approvedKnowledge=privateReview?.takeIf{it.kind=="integrated"}?.let{pin->
                    val all=NexusIntegratedExecutables.measuredRoutes(applicationContext,pin.profile,includeSuperseded=true)
                    require(all.none{it.pin==pin}){"Open the measured route from the main workspace, not as a general edition."}
                    measured=NexusMeasuredProduction.retainedCombination(all).filter{it.general==pin.sha}
                    NexusIntegratedExecutables.productionKnowledge(applicationContext,pin)
                }
                cancellation.throwIfCanceled()
                val next=NexusNativeDocumentSession.open(applicationContext,source,grant,expected,cancellation,durable,admittedDependencies,if(grant==null)privateTrust else null,productionProject,ownedArtistVoice=artistDependency!=null,lazyCatalog=admittedCatalog)
                val binding=privateReview
                if(binding!=null&&(next.inspection.optString("namespace")!=binding.namespace||
                    next.inspection.optString("profile")!=binding.profile||next.revision!=binding.revision)){
                    next.close();throw IOException("Private artifact native identity changed")
                }
                if(expectedProfile!=null&&next.inspection.optString("profile")!=expectedProfile){
                    next.close();throw IOException("Select a "+expectedProfile+" Asterion file for this workspace")
                }
                if(selectedArtwork!=null&&next.inspection.optString("profile")!="E08"){
                    next.close();throw IOException("Select the actual native E08 Identification file for this artwork")
                }
                if(next.inspection.optString("profile") in (1..6).map{"K0"+it}){
                    try{
                        NexusNativeKnowledgePresentation.restore(next,retainedState)?.let{notice->
                            retainedState?.putString("nexus.presentationNotice",notice)
                        }?:retainedState?.remove("nexus.presentationNotice")
                        if(savedMethodology&&durable)next.runtime.request(JSONObject().put("method","viewSection")
                            .put("expected",next.revision).put("section","laboratory").toString())
                    }
                    catch(problem:Exception){next.close();throw problem}
                }
                if(disposed.get()||cancellation.isCanceled){next.close();return@execute}
                if(durable&&NexusNativeAcquisitionJobs.productionActive(applicationContext,next.inspection.getString("namespace"),next.revision,productionProject)){
                    next.close();throw IOException("This exact native production journal has active background work. Pause it in Jobs before opening task controls.")
                }
                if(binding?.kind=="integrated"&&!durable&&next.compute){
                    cancellation.setOnCancelListener(next.runtime::cancel)
                    try{NexusOrdinaryOutputRecovery.recover(applicationContext,binding,productionProject,next.runtime,cancellation)}
                    catch(failure:Exception){
                        if(cancellation.isCanceled){next.close();return@execute}
                        android.util.Log.w("NexusNativeSurface","Ordinary native output remains pending recovery",failure)
                    }finally{cancellation.setOnCancelListener(null)}
                }
                active=next
            }catch(e:Exception){failure=e}
            catch(e:LinkageError){failure=e}
            catch(e:OutOfMemoryError){failure=e}
            val session=active
            val restored=if(grant==null&&session!=null&&!durable&&(privateReview==null||savedCreativeKnowledge))
                runCatching{NexusNativeOpeningSettings.dependencies(applicationContext,source,session.revision,productionProject)}
                else null
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                signal=null;busy=false;action.isEnabled=true
                displayedRevision=session?.revision
                displayedRevision?.let{retainedState?.putString("nexus.inspectedRevision",it)}
                compute=session?.compute==true
                productionTrust=if(session?.durableTasks==true)publicTrust else null
                if(autoMethodologyCatalogue&&session!=null){
                    dependencyUris=admittedDependencies;dependencyCatalog=admittedCatalog
                    sessionInputs.addAll(admittedDependencies)
                    dependencyAction.text="Files ("+dependencyUris.size+")"
                }
                if(restored!=null){
                    restored.fold(onSuccess={saved->
                        if(saved!=null){
                            dependencyUris=saved.uris;dependencyCatalog=saved.catalog
                            dependencyIssue=if(saved.available)null else "A cooperating file's retained access was revoked. Reselect the exact files before computation."
                            sessionInputs.addAll(saved.uris)
                        }
                    },onFailure={dependencyIssue="Retained cooperating file selection unavailable. Reselect the exact files."})
                    dependencyAction.text=if(dependencyUris.isEmpty())"Files" else "Files ("+dependencyUris.size+")"
                }
                if(integratedExecutable&&privateReview?.profile=="E06"&&!durable&&session!=null){
                    pendingArtistVoice?.let{chosen->
                        pendingArtistVoice=null
                        val actual=runCatching{
                            val pin=NexusPrivateReviewSource.parse(applicationContext,chosen)
                            require(pin.kind=="knowledge"&&pin.profile in setOf("K01","K05"))
                            val row=NexusKnowledgeFiles.metadata(applicationContext,pin)
                            require(NexusVoiceArtists.acceptsOrdinary(row,productionProject.orEmpty())&&NexusKnowledgeFiles.requireStudySelection(applicationContext,row)==pin)
                            pin
                        }.getOrNull()
                        if(actual!=null){
                            dependencyUris=(dependencyUris.filterNot{uri->runCatching{NexusPrivateReviewSource.parse(applicationContext,uri).profile in setOf("K01","K05")}.getOrDefault(false)}+chosen).distinct()
                            dependencyAction.text="Files ("+dependencyUris.size+")"
                        }else dependencyIssue="The selected vocal Knowledge revision changed. Select its exact source again."
                    }
                }
                if(savedCreativeKnowledge&&!durable&&session!=null){
                    pendingMethodologyProducer?.let{chosen->
                        pendingMethodologyProducer=null
                        // The executable workspace only selects its immutable
                        // receiver. No task runs until Open Laboratory.
                        val verified=runCatching{NexusPrivateReviewSource.parse(applicationContext,chosen)}
                            .getOrNull()?.takeIf{it.kind=="integrated"}
                        if(verified!=null){
                            dependencyUris=(dependencyUris+chosen).distinct()
                            dependencyAction.text="Files ("+dependencyUris.size+")"
                        }
                    }
                }
                dependencyAction.isEnabled=canChooseCooperators
                action.text=if(savedCreativeKnowledge){
                    if(session==null)"Retry exact revision" else if(session.durableTasks){when{savedTheme->"Close workspace";savedStyle||savedArtist||savedMotion->"Close studio";else->"Close Laboratory"}}
                    else when{savedTheme->"Open workspace";savedStyle||savedArtist||savedMotion->"Open studio";else->"Open Laboratory"}
                }else if(compute)"Disable computation" else if(session==null)"Retry exact revision" else "Enable computation"
                if(integratedExecutable||ownedKnowledge)
                    action.visibility=if(savedCreativeKnowledge||session==null)android.view.View.VISIBLE else android.view.View.GONE
                status.text=openingProblem(failure)?:when{
                    integratedExecutable&&pendingImprovement->if(compute)"Trial learned revision · comparison pending" else "Candidate runtime unavailable"
                    integratedExecutable&&compute&&approvedKnowledge!=null->"Ready · "+privateReview?.profile+
                        " · pinned Knowledge in compatible forms ("+approvedKnowledge?.length()+")"
                    integratedExecutable->if(compute)"Ready · "+privateReview?.profile else "Intelligence unavailable"
                    savedMethodology&&session?.durableTasks==true->"Methodology Laboratory · retained local production"
                    savedMethodology->"Methodology · open Laboratory; add optional cooperating files as needed"
                    savedTheme&&session?.durableTasks==true->"Theme workspace · retained native construction"
                    savedTheme->"Theme · choose cooperating files, then open workspace"
                    savedStyle&&session?.durableTasks==true->"Art Style studio · retained construction and comparisons"
                    savedStyle->"Art Style · choose cooperating files, then open studio"
                    savedArtist&&session?.durableTasks==true->"Artist studio · retained musical and vocal studies"
                    savedArtist->"Artist · choose cooperating files, then open studio"
                    savedMotion&&session?.durableTasks==true->"Motion studio · retained native motion studies"
                    savedMotion->"Motion · choose cooperating files, then open studio"
                    ownedKnowledge->"Operational Knowledge · empirical quality acceptance pending"
                    packedExecutable->if(compute)"Executable · trusted computation · read-only original" else "Executable · inspection only · computation disabled"
                    privateReview?.kind=="first"->"Private first edition · inspection only · benchmark not implied"
                    privateReview?.kind=="candidate"->"Private signed candidate · independent acceptance pending"
                    privateReview?.kind=="published"->"Independently reviewed published revision · inspection only"
                    session?.durableTasks==true->"Trusted local tasks · inherited Library read"
                    compute->"Trusted computation · inherited Library read"
                    else->"Inspection · computation disabled"
                }
                dependencyIssue?.let{issue->if(canChooseCooperators&&session!=null)status.append(" · "+issue)}
                session?.cooperationNotice?.let{status.append(" · "+it)}
                retainedState?.getString("nexus.presentationNotice")?.let{status.append(" · "+it)}
                productionAction.text=if(themeMethodCreation)"Create" else "Production"
                productionAction.visibility=if(session?.durableTasks==true||savedMethodology&&themeMethodCreation)android.view.View.VISIBLE else android.view.View.GONE
                if(session!=null){
                    runCatching{inspected(session.inspection)}.onFailure{status.text="Workspace state could not be retained: "+it.javaClass.simpleName}
                    if(selectedArtwork!=null)status.append(" · selected artwork available in native image input")
                    try{attach(session)}
                    catch(e:OutOfMemoryError){retireFailedMount(session,e)}
                    catch(e:LinkageError){retireFailedMount(session,e)}
                }
            }
        }
    }

    private fun openingProblem(failure:Throwable?):String?=when(failure){
        null->null
        is OutOfMemoryError->"Not enough memory to open this exact revision. Close another workspace and retry."
        is LinkageError->"The matching Android native runtime is missing or could not link. No revision was changed."
        else->failure.message?:"The exact revision could not be opened."
    }

    private fun retireFailedMount(session:NexusNativeDocumentSession,failure:Throwable){
        val drained=releaseView()
        active=null
        displayedRevision=null
        compute=false
        productionTrust=null
        status.text=openingProblem(failure)
        action.text="Retry exact revision"
        action.visibility=android.view.View.VISIBLE
        io.execute{
            try{drained.await();session.close()}
            catch(problem:Exception){android.util.Log.w("NexusNativeAsterion","Failed mount cleanup incomplete",problem)}
            catch(problem:LinkageError){android.util.Log.w("NexusNativeAsterion","Native cleanup unavailable",problem)}
        }
    }

    private fun attach(session:NexusNativeDocumentSession){
        val surface=PackageView(this,session.runtime)
        privateReview?.takeIf{session.durableTasks&&NexusMethodologyCharacterRetention.eligible(it)}?.let{method->
            val outputSignal=CancellationSignal().also{retentionSignal=it}
            methodologyReplayHold=NexusMethodologyCharacterReplay.hold(method,productionProject)
            surface.setTaskStateObserver{native,result->
                NexusMethodologyCharacterReplay.remember(applicationContext,method,productionProject,native,JSONObject(result))
            }
            surface.setTaskResultObserver{native,result->
                NexusMethodologyCharacterRetention.accept(applicationContext,method,productionProject,native,result,outputSignal)
            }
        }
        surface.setCreativeContextOnly(session.inspection.optString("profile") in
            setOf("K01","K02","K03","K04","K05","K06","E01","E02","E03","E04","E05","E06","E07","E09"))
        if(session.hasLazyCatalog)surface.setContextSourceResolver(object:PackageView.ContextSourceResolver{
            override fun prepare(namespace:String,revision:String){
                session.prepareCatalogSource(applicationContext,namespace,revision)
            }
            override fun selected(namespace:String,revision:String,active:Boolean){
                if(session.isCatalogSource(namespace,revision))NexusNativeOpeningSettings.noteCatalogSource(applicationContext,source,session.revision,productionProject,namespace,revision,active)
            }
        })
        // If UI mounting fails part-way, releaseView must see this owner.
        view=surface
        if(embedded){
            val slop=android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat()
            var downX=0f;var downY=0f
            // Observe activity without consuming or replacing native gestures.
            surface.setOnTouchListener{_,event->
                when(event.actionMasked){
                    android.view.MotionEvent.ACTION_DOWN->{downX=event.x;downY=event.y}
                    android.view.MotionEvent.ACTION_MOVE->if(!disposed.get()&&
                        (kotlin.math.abs(event.x-downX)>slop||kotlin.math.abs(event.y-downY)>slop||event.pointerCount>1))onInteraction()
                }
                false
            }
        }
        if(privateReview!=null&&!integratedExecutable&&!ownedKnowledge&&(!packedExecutable||!session.compute)){
            view=surface
            panel.addView(surface,LinearLayout.LayoutParams(-1,-1))
            return
        }
        surface.setInputPicker{types,multiple,selection->
            if(!disposed.get()&&!busy&&view===surface&&!pickerPending()){
                fun browse(){
                    if(disposed.get()||busy||view!==surface||pickerPending())return
                    inputChoice=InputChoice(surface,multiple,selection)
                    val picker=Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .setType(if(types.size==1)types[0] else "*/*")
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multiple)
                    if(types.size>1)picker.putExtra(Intent.EXTRA_MIME_TYPES,types)
                    try{startActivityForResult(picker,mediaRequest)}
                    catch(e:Exception){inputChoice=null;status.text=e.message?:"No authorized original input picker"}
                }
                val original=selectedArtwork
                val mime=selectedArtworkMime
                if(original!=null&&mime!=null&&NexusNativeArtworkProvider.accepts(types,mime)){
                    AlertDialog.Builder(this).setTitle("Native image input")
                        .setItems(arrayOf("Capture "+selectedArtworkName,"Choose another original")){_,which->
                            if(which==1)browse()
                            else if(!disposed.get()&&view===surface&&!busy&&!pickerPending()){
                                busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
                                io.execute{
                                    val captured=runCatching{NexusNativeArtworkProvider.pin(applicationContext,original,selectedArtworkName)}
                                    runOnUiThread{
                                        busy=false;action.isEnabled=true;dependencyAction.isEnabled=!compute
                                        captured.fold(onSuccess={uri->
                                            if(disposed.get()||view!==surface)NexusNativeArtworkProvider.revoke(uri)
                                            else{
                                                artworkPins.removeAll{!NexusNativeArtworkProvider.isActive(it)}
                                                artworkPins.add(uri);sessionInputs.add(original);selection.selected(listOf(uri))
                                            }
                                        },onFailure={status.text=it.message?:"Selected artwork unavailable"})
                                    }
                                }
                            }
                        }.setNegativeButton("Cancel",null).show()
                }else browse()
            }
        }
        // The shared WP09 retained-result pane supplies the actual admitted
        // MIME and filename, streams native export ranges and verifies the
        // destination. Nexus only acquires the explicit Android write grant.
        surface.setOutputPicker{mime,name,selection->
            fun save(){
                if(disposed.get()||busy||view!==surface||pickerPending())return
                outputChoice=OutputChoice(surface,selection)
                try{
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .setType(mime).addCategory(Intent.CATEGORY_OPENABLE)
                        .putExtra(Intent.EXTRA_TITLE,name)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION),outputRequest)
                }catch(e:Exception){
                    outputChoice=null
                    status.text=e.message?:"No authorized export destination picker"
                }
            }
            if(!disposed.get()&&!busy&&view===surface&&!pickerPending()){
                val cohort=if(session.compute&&mime=="image/png"&&session.inspection.optString("profile") in setOf("E01","E02"))
                    runCatching{surface.retainedRefinementReviewCohort()?.let{NexusRasterRefinement.visible(session.inspection,it)}}.getOrNull()
                    else null
                if(cohort==null)save()
                else{
                    val review=NexusRasterRefinementPanel(activity,io,surface,session,cohort,
                        {!disposed.get()&&!busy&&view===surface&&compute&&displayedRevision==cohort.revision},
                        ::startActivityForResult){rasterReview=null}
                    rasterReview=review
                    review.offer(name,::save)
                }
            }
        }
        view=surface
        val executableInspection=integratedExecutable&&privateReview?.profile?.let(NexusExecutableTraining::creative)==true
        val inspectionActions=if(executableInspection)LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}else panel
        measured.filter{it.general==privateReview?.sha}.forEach{route->
            val target=when(route.pin.profile){
                "E01","E02"->NexusCanvasActivity::class.java
                "E03"->NexusMeasuredGeometryActivity::class.java
                "E04"->NexusAnimationSequenceActivity::class.java
                "E05","E06"->NexusArrangementActivity::class.java
                "E07"->NexusWritingSequenceActivity::class.java
                "E08"->NexusIdentificationEvidenceActivity::class.java
                "E09"->NexusKnowledgeCreationActivity::class.java
                else->error("No independent production form")
            }
            inspectionActions.addView(Button(activity).apply{
                text="Reviewed route · "+route.title+" · "+route.pin.revision.take(10)
                isAllCaps=false
                setOnClickListener{
                    val form=if(route.pin.profile=="E09")NexusKnowledgeCreationActivity.intent(activity,"K03")else Intent(activity,target)
                    activity.startActivity(form.setData(NexusPrivateReviewSource.uri(activity,route.pin))
                    .putExtra("project",productionProject).putExtra(NexusMeasuredProduction.EXTRA,route.certificate))}
            })
            inspectionActions.addView(android.widget.TextView(activity).apply{
                text="Other controls keep the general edition. The measured route uses only its reviewed Knowledge and conditions."
            })
        }
        if(integratedExecutable&&privateReview?.profile in setOf("E02","E03")){
            val sourcePin=checkNotNull(privateReview)
            if(sourcePin.profile=="E03")inspectionActions.addView(Button(activity).apply{
                text="Build a rigged model · general edition"
                isAllCaps=false
                setOnClickListener{activity.startActivity(Intent(activity,NexusMeasuredGeometryActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,sourcePin)).putExtra("project",productionProject))}
            })
            inspectionActions.addView(Button(activity).apply{
                text=if(sourcePin.profile=="E02")"New view from calibrated cameras" else "Reconstruct from a calibrated stereo pair"
                setOnClickListener{activity.startActivity(Intent(activity,NexusStereoActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,sourcePin)).putExtra("project",productionProject))}
            })
        }
        if(integratedExecutable&&privateReview?.profile=="E04"){
            val sourcePin=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Direct or revise a sequence"
                setOnClickListener{activity.startActivity(Intent(activity,NexusAnimationSequenceActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,sourcePin)).putExtra("project",productionProject))}
            })
        }
        if(integratedExecutable&&privateReview?.profile=="E08"){
            val sourcePin=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Inspect an original and compare appearances"
                setOnClickListener{activity.startActivity(Intent(activity,NexusIdentificationEvidenceActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,sourcePin)).putExtra("project",productionProject))}
            })
        }
        if(integratedExecutable&&privateReview?.profile=="E07"){
            val sourcePin=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Write or revise a document in sections"
                setOnClickListener{activity.startActivity(Intent(activity,NexusWritingSequenceActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,sourcePin)).putExtra("project",productionProject))}
            })
        }
        if(integratedExecutable&&privateReview?.profile in setOf("E05","E06")){
            val sourcePin=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text=if(sourcePin.profile=="E05")"Arrange and continue a score" else "Render speech and singing phrases"
                setOnClickListener{activity.startActivity(Intent(activity,NexusArrangementActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,sourcePin)).putExtra("project",productionProject))}
            })
        }
        if(integratedExecutable&&privateReview?.profile=="E08"){
            val sourcePin=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Compare Characters across the original"
                setOnClickListener{activity.startActivity(Intent(activity,NexusRegionComparisonActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,sourcePin)).putExtra("project",productionProject))}
            })
        }
        if(integratedExecutable&&privateReview?.profile in setOf("E01","E02")){
            val sourcePin=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Progressive canvas · generate or edit"
                setOnClickListener{activity.startActivity(Intent(activity,NexusCanvasActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,sourcePin)).putExtra("project",productionProject))}
            })
        }
        if(integratedExecutable&&privateReview?.profile in (1..8).map{"E0"+it}){
            val receiver=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Use a complete Methodology"
                isAllCaps=false
                setOnClickListener{chooseOperativeMethodology(surface,receiver)}
            })
        }
        if(integratedExecutable&&privateReview?.profile in setOf("E01","E02","E03","E04","E07")){
            val receiver=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Use a complete Theme"
                isAllCaps=false
                setOnClickListener{chooseOperativeMethodology(surface,receiver,"K03")}
            })
        }
        if(integratedExecutable&&privateReview?.profile in setOf("E01","E02")){
            val receiver=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Use a complete Art Style";isAllCaps=false
                setOnClickListener{chooseOperativeMethodology(surface,receiver,"K04")}
            })
        }
        if(integratedExecutable&&privateReview?.profile=="E05"){
            val receiver=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Use a complete Artist";isAllCaps=false
                setOnClickListener{chooseOperativeMethodology(surface,receiver,"K05")}
            })
        }
        if(integratedExecutable&&privateReview?.profile=="E06"){
            val receiver=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Use a Character or Artist voice";isAllCaps=false
                setOnClickListener{chooseArtistVoice(surface,receiver)}
            })
        }
        if(integratedExecutable&&privateReview?.profile=="E04"){
            val receiver=checkNotNull(privateReview)
            inspectionActions.addView(Button(activity).apply{
                text="Use a complete Motion";isAllCaps=false
                setOnClickListener{chooseOperativeMethodology(surface,receiver,"K06")}
            })
        }
        if((savedStyle||savedArtist||savedMotion)&&active?.durableTasks==true||integratedExecutable&&privateReview?.profile=="E06"&&active?.compute==true&&dependencyUris.size==1){
            inspectionActions.addView(Button(activity).apply{
                text="Enroll signed cooperation grant";isAllCaps=false
                setOnClickListener{
                    if(!busy&&!pickerPending()&&!disposed.get()){
                        styleGrantPending=true
                        try{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json")
                            .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),styleGrantRequest)}
                        catch(error:Exception){styleGrantPending=false;status.text=error.message?:"Grant selection unavailable"}
                    }
                }
            })
        }
        if(executableInspection){
            executableTools?.apply{
                val controls=(0 until inspectionActions.childCount).map(inspectionActions::getChildAt).filterIsInstance<Button>()
                visibility=if(controls.isEmpty())android.view.View.GONE else android.view.View.VISIBLE
                setOnClickListener{
                    if(!disposed.get()&&!busy&&!pickerPending()&&view===surface)
                        AlertDialog.Builder(activity).setTitle("Inspect or revise this executable")
                            .setItems(controls.map{it.text}.toTypedArray()){_,which->controls[which].performClick()}
                            .setNegativeButton("Cancel",null).show()
                }
            }
        }
        panel.addView(surface,LinearLayout.LayoutParams(-1,-1))
        if(integratedExecutable){
            val pin=checkNotNull(privateReview)
            if(pin.profile in listOf("E01","E02","E03","E04","E05","E06","E07","E08")){
                val approved=approvedKnowledge
                surface.setVisualKnowledge(object:PackageView.VisualKnowledge{
                    // Null means the operator-approved default. An explicit
                    // empty selection is custom work without Knowledge.
                    @Volatile private var choice:Pair<List<JSONObject>,String?>?=null
                    override fun select(summary:Button){
                        selectionSignal?.cancel()
                        val opening=CancellationSignal().also{selectionSignal=it}
                        io.execute{
                            val entries=try{NexusVisualKnowledge.list(applicationContext,pin.profile,opening)}
                            catch(problem:Exception){
                                runOnUiThread{
                                    if(disposed.get()||view!==surface||opening.isCanceled)return@runOnUiThread
                                    AlertDialog.Builder(activity).setTitle("Knowledge could not be opened")
                                        .setMessage(problem.message?:"Check the selected revisions. Your previous selection is unchanged.")
                                        .setNegativeButton("Keep selection",null)
                                        .setPositiveButton("Try again"){_,_->if(!disposed.get()&&view===surface)select(summary)}.show()
                                }
                                return@execute
                            }
                            runOnUiThread{
                                if(disposed.get()||view!==surface||opening.isCanceled)return@runOnUiThread
                                val checked=BooleanArray(entries.size){i->choice?.first?.any{
                                    it.getString("sha256")==entries[i].getString("sha256")
                                }?:false}
                                AlertDialog.Builder(activity)
                                    .setTitle(if(approved!=null)"Custom inputs · outside the qualified combination"
                                    else if(entries.isEmpty())"No compatible Knowledge retained" else when(pin.profile){
                                        "E08"->"Character comparisons and optional K07 reference"
                                        "E07"->"Writing memory · full or focused proof groups"
                                        "E05"->"Artist spectral and dynamic contrast"
                                        "E06"->"Attributed vocal balance · generated identity unverified"
                                        "E03"->"Surface textures and paired XYZ proportions"
                                        "E04"->"Motion timing and frame rendering"
                                        else->"Character, Theme, Art Style and Methodology"
                                    })
                                    .setMultiChoiceItems(entries.map(NexusVisualKnowledge::label).toTypedArray(),checked){_,i,on->checked[i]=on}
                                    .apply{
                                        if(approved==null)setNegativeButton("Cancel",null)
                                        else setNegativeButton("Use pinned set"){_,_->
                                            choice=null
                                            summary.text="Approved Knowledge · "+approved.keys().asSequence().sorted()
                                                .joinToString{role->role.substringBefore(':')+" "+approved.getString(role).take(12)}
                                        }
                                        fun choose(policy:String?){
                                            val selected=entries.filterIndexed{i,_->checked[i]}
                                            choice=selected to policy
                                            summary.text=(if(approved!=null)"Custom inputs · not jointly qualified\n" else "")+
                                                if(selected.isEmpty())"No Knowledge selected" else
                                                (when(policy){
                                                    "proof-revision/1"->"Focused memory with one checked correction if every draft conflicts.\n"
                                                    "proof-focus/1"->"Focus on relevant claims and their premises. Check the result against full memory.\n"
                                                    else->""
                                                })+
                                                selected.joinToString("\n"){NexusVisualKnowledge.label(it)}
                                        }
                                        if(pin.profile=="E07")setNeutralButton("Focus"){_,_->
                                            AlertDialog.Builder(activity).setTitle("Check focused writing")
                                                .setMessage("If all drafts conflict, the writer can make one more attempt on the leading draft. It must preserve supported clauses and correct explicit denials. The same writer checks its work. This uses the current resource allowance.")
                                                .setNegativeButton("Check only"){_,_->choose("proof-focus/1")}
                                                .setPositiveButton("Allow one revision"){_,_->choose("proof-revision/1")}.show()
                                        }
                                        setPositiveButton(if(pin.profile=="E07")"Use full" else "Use"){_,_->choose(null)}
                                    }.show()
                            }
                        }
                    }
                    override fun resolve():String=try{
                        val custom=choice
                        val operators=if(custom==null&&approved!=null)
                            NexusJointActivation.production(applicationContext,pin,approved,CancellationSignal())
                        else NexusVisualKnowledge.production(applicationContext,pin.profile,custom?.first.orEmpty(),CancellationSignal())
                        if(pin.profile=="E07")custom?.second?.let{policy->
                            for(i in 0 until operators.length())operators.getJSONObject(i).put("writingContext",policy)
                        }
                        operators.toString()
                    }catch(e:Exception){throw IOException(e.message?:"Knowledge unavailable",e)}
                })
            }
            val outputSignal=CancellationSignal().also{retentionSignal=it}
            surface.setProductionObserver{native,result->
                NexusOrdinaryOutputRecovery.deliver(applicationContext,pin,productionProject,native,result,outputSignal)
            }
            surface.openIntegratedProduction(pin.profile,NexusIntegratedExecutables.retained(this,pin).manifest,
                intent.getStringExtra("nexus.knowledge-type"))
        }
        val original=selectedArtwork
        if(original!=null&&session.durableTasks&&session.compute&&session.inspection.optString("profile")=="E08"){
            recognitionAction.visibility=android.view.View.VISIBLE
            recognitionAction.setOnClickListener{
                if(!disposed.get()&&!busy&&view===surface&&!pickerPending()&&recognitionReview==null){
                    action.isEnabled=false;dependencyAction.isEnabled=false;recognitionAction.isEnabled=false
                    panel.visibility=android.view.View.INVISIBLE
                    val review=NexusNativeRecognitionReviewDialog(activity,io,session,original,selectedArtworkName){
                        recognitionReview=null
                        if(!disposed.get()&&view===surface){
                            panel.visibility=android.view.View.VISIBLE
                            action.isEnabled=true;dependencyAction.isEnabled=!compute;recognitionAction.isEnabled=true
                        }
                    }
                    recognitionReview=review;review.show()
                }
            }
        }
    }

    @Deprecated("Android document picker")
    fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        if(requestCode==NexusRasterRefinementPanel.SAVE_LIST||requestCode==NexusRasterRefinementPanel.READ_REVIEW){
            rasterReview?.result(requestCode,resultCode,data,::granted,
                listOf(source)+dependencyUris+sessionInputs+listOfNotNull(selectedArtwork)){sessionInputs.add(it)}
            return
        }
        if(requestCode==styleGrantRequest){
            val wasPending=styleGrantPending;styleGrantPending=false
            val uri=data?.data
            val receiver=privateReview
            if(!wasPending||resultCode!=RESULT_OK||uri==null||receiver==null||busy||disposed.get()||
                !((savedStyle||savedArtist||savedMotion)&&active?.durableTasks==true||integratedExecutable&&receiver.profile=="E06"&&active?.compute==true&&dependencyUris.size==1)||
                !granted(uri,data?.flags?:0,Intent.FLAG_GRANT_READ_URI_PERMISSION))return
            val exact=dependencyUris.toList();val revision=displayedRevision?:return
            val session=active?:return
            busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
            io.execute{
                val result=runCatching{
                    val cancellation=CancellationSignal()
                    val grant=NexusStyleCooperationGrants.read(applicationContext,uri,cancellation)
                    if(session.hasLazyCatalog){
                        grant.optJSONObject("recipient")?.let{
                            require(it.getString("namespace")==receiver.namespace&&it.getString("revision")==receiver.revision){
                                "Open cooperating files together to enroll a nested callback grant."
                            }
                        }
                        session.prepareCatalogSource(applicationContext,grant.getString("namespace"),grant.getString("revision"))
                    }
                    NexusStyleCooperationGrants.enroll(applicationContext,session.runtime,receiver,exact,grant)
                    if(session.hasLazyCatalog)NexusNativeOpeningSettings.noteCatalogSource(applicationContext,source,session.revision,productionProject,
                        grant.getString("namespace"),grant.getString("revision"),true)
                }
                runOnUiThread{
                    if(disposed.get())return@runOnUiThread
                    busy=false;action.isEnabled=true
                    result.fold(onSuccess={open(null,revision,durable=receiver.profile!="E06")},onFailure={
                        status.text=it.message?:"Signed cooperation grant was not admitted"
                    })
                }
            }
            return
        }
        if(requestCode==outputRequest){
            val choice=outputChoice;outputChoice=null
            if(resultCode!=RESULT_OK||choice==null||choice.surface!==view||busy||disposed.get())return
            val uri=data?.data
            val flags=data?.flags?:0
            val required=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            // Native export reopens the destination to verify the bytes.
            // A write-only grant cannot complete that operation. Keep every
            // source, cooperating file and selected original protected.
            val protected=listOf(source)+dependencyUris+sessionInputs+listOfNotNull(selectedArtwork)
            if(uri==null||!granted(uri,flags,required)||
                !NexusNativeOutputGrant.admitted(flags,required,NexusNativeOutputGrant.identity(this,uri),
                    protected.map{NexusNativeOutputGrant.identity(this,it)})){
                status.text="Export rejected: select a new readable and writable document, not an original or dependency."
                return
            }
            // ACTION_CREATE_DOCUMENT may still return an existing document.
            // Never dispatch native's truncating writer to nonempty bytes.
            busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
            val cancellation=CancellationSignal();signal=cancellation
            io.execute{
                val admitted=runCatching{NexusNativeOutputGrant.requireEmpty(applicationContext,uri,cancellation)}
                runOnUiThread{
                    if(signal===cancellation)signal=null
                    busy=false;action.isEnabled=true;dependencyAction.isEnabled=!compute
                    if(disposed.get()||choice.surface!==view||cancellation.isCanceled)return@runOnUiThread
                    admitted.fold(onSuccess={choice.selection.selected(uri)},
                        onFailure={status.text=it.message?:"Export destination could not be verified as empty"})
                }
            }
            return
        }
        if(requestCode==dependencyRequest){
            val choice=dependencyChoice;dependencyChoice=null
            if(choice==null||choice!==view||resultCode!=RESULT_OK||data==null||busy||!canChooseCooperators||disposed.get())return
            val selected=try{selectedUris(data,256)}catch(e:Exception){status.text=e.message?:"Invalid dependencies";return}
            val identities=selected.map{NexusNativeOutputGrant.identity(this,it)}
            val receiver=NexusNativeOutputGrant.identity(this,source)
            if(identities.any{NexusNativeOutputGrant.overlaps(it,receiver)}||
                identities.indices.any{i->(0 until i).any{j->NexusNativeOutputGrant.overlaps(identities[i],identities[j])}}){
                status.text="Select distinct cooperating documents, not the receiver or an unresolved alias";return
            }
            retainDependencies(selected)
            return
        }
        if(requestCode==mediaRequest){
            val choice=inputChoice;inputChoice=null
            if(resultCode!=RESULT_OK||choice==null||choice.surface!==view||data==null||busy||disposed.get())return
            val uris=try{selectedUris(data,if(choice.multiple)256 else 1)}
                catch(e:Exception){status.text=e.message?:"Invalid original selection";return}
            sessionInputs.addAll(uris)
            choice.selection.selected(uris)
            return
        }
        if(requestCode!=trustRequest)return
        val choice=trustChoice;trustChoice=null
        if(choice==null||choice.surface!==view||choice.revision!=displayedRevision||
            choice.dependencies!=dependencyUris||resultCode!=RESULT_OK||data?.data==null||busy||disposed.get())return
        val trustUri=data.data?:return
        if(!granted(trustUri,data.flags,Intent.FLAG_GRANT_READ_URI_PERMISSION)){
            status.text="Trust document no longer grants read access";return
        }
        loadTrust(choice,trustUri,null)
    }

    private fun chooseOperativeMethodology(surface:PackageView,producer:NexusPrivateReviewSource.Binding,profile:String="K02"){
        if(busy||disposed.get()||view!==surface)return
        selectionSignal?.cancel()
        val cancellation=CancellationSignal().also{selectionSignal=it}
        io.execute{
            val rows=runCatching{NexusKnowledgeFiles.entries(applicationContext,cancellation).filter{row->
                row.optString("profile")==profile&&NexusKnowledgeWorkspace.available(row)
            }}
            runOnUiThread{
                if(disposed.get()||view!==surface||cancellation.isCanceled)return@runOnUiThread
                rows.fold(onSuccess={choices->
                    val builder=AlertDialog.Builder(activity).setTitle(when(profile){"K03"->"Theme · native workspace";"K04"->"Art Style · native studio";"K05"->"Artist · native studio";"K06"->"Motion · native studio";else->"Methodology · native Laboratory"})
                        .setNegativeButton("Cancel",null)
                    if(choices.isEmpty())builder.setMessage(when(profile){"K03"->"No complete Theme is retained. Create a K03 first.";"K04"->"No complete Art Style is retained. Create a K04 first.";"K05"->"No complete Artist is retained. Create a K05 first.";"K06"->"No complete Motion is retained. Create a K06 first.";else->"No complete Methodology is retained. Create or import a K02 first."})
                    else builder.setItems(choices.map(NexusVisualKnowledge::label).toTypedArray()){_,index->
                        try{
                            val exact=NexusKnowledgeFiles.opening(activity,choices[index])
                                .putExtra(when(profile){"K03"->"themeProducer";"K04"->"styleProducer";"K05"->"artistProducer";"K06"->"motionProducer";else->"methodologyProducer"},NexusPrivateReviewSource.uri(activity,producer).toString())
                                .putExtra("project",productionProject)
                            activity.startActivity(exact)
                        }catch(failure:Exception){status.text=failure.message?:"The exact Methodology could not be opened"}
                    }
                    builder.show()
                },onFailure={status.text=it.message?:"Methodology library could not be read"})
            }
        }
    }

    /** Reuse the exact native Artist vocal route from the shared Voice
     * workspace. A K05 voice must not be passed through a K01 Character
     * envelope or reduced to the E05 spectral contrast metadata. */
    private fun chooseArtistVoice(surface:PackageView,producer:NexusPrivateReviewSource.Binding){
        if(busy||disposed.get()||view!==surface)return
        selectionSignal?.cancel()
        val cancellation=CancellationSignal().also{selectionSignal=it}
        val project=productionProject.orEmpty()
        io.execute{
            val choices=runCatching{NexusKnowledgeFiles.entries(applicationContext,cancellation).filter{NexusVoiceArtists.acceptsOrdinary(it,project)}}
            runOnUiThread{
                if(disposed.get()||view!==surface||cancellation.isCanceled)return@runOnUiThread
                choices.fold(onSuccess={rows->
                    val builder=AlertDialog.Builder(activity).setTitle("Knowledge voice · native Voice workspace").setNegativeButton("Cancel",null)
                    if(rows.isEmpty())builder.setMessage("No retained Character or Artist with an owned vocal operation is available.")
                    else builder.setItems(rows.map(NexusVisualKnowledge::label).toTypedArray()){_,index->
                        val selected=rows[index]
                        selectionSignal?.cancel()
                        val access=CancellationSignal().also{selectionSignal=it}
                        status.text="Reopening the selected native vocal source and Voice edition…"
                        io.execute{
                            val exact=runCatching{
                                val artist=NexusVoiceArtists.exactOrdinary(applicationContext,selected,project,access)
                                require(NexusVoiceArtists.compatible(applicationContext,producer,access,artist.profile)){"This Voice edition does not declare the selected native vocal cooperation role."}
                                Intent(activity,NexusNativeAsterionActivity::class.java)
                                    .setData(NexusPrivateReviewSource.uri(applicationContext,producer))
                                    .putExtra(NexusVoiceArtists.EXTRA,NexusPrivateReviewSource.uri(applicationContext,artist).toString())
                                    .putExtra("project",project).putExtra("title","Voice · "+selected.optString("title"))
                            }
                            runOnUiThread launch@{
                                if(disposed.get()||view!==surface||access.isCanceled)return@launch
                                exact.fold(onSuccess={activity.startActivity(it)},onFailure={status.text=it.message?:"Native Knowledge voice could not be reopened"})
                            }
                        }
                    }
                    builder.show()
                },onFailure={status.text=it.message?:"Artist Knowledge could not be read"})
            }
        }
    }

    private fun pickCooperators(surface:PackageView){
        dependencyChoice=surface
        try{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),dependencyRequest)}
        catch(e:Exception){dependencyChoice=null;status.text=e.message?:"Dependency document picker unavailable"}
    }

    private fun chooseMethodologyFiles(surface:PackageView){
        val receiver=privateReview?:return
        if(busy||!savedCreativeKnowledge||!canChooseCooperators)return
        busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
        val cancellation=CancellationSignal();signal=cancellation
        status.text="Finding retained native files…"
        io.execute{
            val result=runCatching{NexusMethodologyCooperators.choices(applicationContext,receiver,cancellation)}
            runOnUiThread{
                if(signal===cancellation)signal=null
                if(disposed.get())return@runOnUiThread
                busy=false;action.isEnabled=true;dependencyAction.isEnabled=canChooseCooperators
                if(view!==surface||!canChooseCooperators||cancellation.isCanceled)return@runOnUiThread
                result.fold(onSuccess={choices->
                    val checked=BooleanArray(choices.size){choices[it].uri in dependencyUris}
                    val available=choices.map{it.uri}.toSet()
                    AlertDialog.Builder(this@NexusNativeSurface).setTitle("Cooperating native files")
                        .setMultiChoiceItems(choices.map{it.title}.toTypedArray(),checked){_,i,selected->checked[i]=selected}
                        .setNegativeButton("Cancel",null)
                        .setNeutralButton("Choose from storage"){_,_->if(view===surface)pickCooperators(surface)}
                        .setPositiveButton("Use selected files"){_,_->
                            if(view===surface&&canChooseCooperators){
                                val selected=(dependencyUris.filter{it !in available}+choices.filterIndexed{i,_->checked[i]}.map{it.uri}).distinct()
                                if(selected.isNotEmpty()&&selected.all{it.authority==packageName+".native-review"}){
                                    AlertDialog.Builder(this@NexusNativeSurface).setTitle("How to use cooperating files")
                                        .setMessage("Open together to retain the selected files in the active context, or keep an exact catalogue and activate only the signed sources needed for a task.")
                                        .setNegativeButton("Cancel",null)
                                        .setNeutralButton("Open together"){_,_->if(view===surface)retainDependencies(selected)}
                                        .setPositiveButton("Use catalogue"){_,_->if(view===surface)retainDependencies(selected,true)}
                                        .show()
                                }else retainDependencies(selected)
                            }
                        }.show()
                },onFailure={status.text=it.message?:"Saved native files are unavailable."})
            }
        }
    }

    private fun retainDependencies(selected:List<Uri>,catalog:Boolean=false){
        val revision=displayedRevision?:return
        if(busy||!canChooseCooperators||disposed.get())return
        busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
        io.execute{
            val saved=runCatching{
                if(!packedExecutable)NexusNativeOpeningSettings.rememberDependencies(applicationContext,source,revision,productionProject,selected,catalog)
            }
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                busy=false;action.isEnabled=true;dependencyAction.isEnabled=canChooseCooperators
                if(displayedRevision!=revision||!canChooseCooperators)return@runOnUiThread
                saved.fold(onSuccess={
                    dependencyUris=selected;dependencyCatalog=catalog;dependencyIssue=null;sessionInputs.addAll(selected)
                    dependencyAction.text=if(selected.isEmpty())"Files" else "Files ("+selected.size+")"
                    status.text=if(packedExecutable)"Files selected for this session only. Native authority will be verified on opening."
                        else if(catalog)"Exact source catalogue retained. Originals and signed grants are verified only when selected for context."
                        else "Exact cooperating files retained. Native authority will be verified on opening."
                },onFailure={status.text=it.message?:"Cooperating file access could not be retained"})
            }
        }
    }

    private fun loadTrust(choice:TrustChoice,trustUri:Uri,remembered:NexusNativeOpeningSettings.Saved?){
        if(disposed.get()||busy||choice.surface!==view||choice.revision!=displayedRevision||choice.dependencies!=dependencyUris)return
        sessionInputs.add(trustUri)
        val expected=choice.revision
        busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
        io.execute{
            val parsed=runCatching{
                val bytes=ByteArrayOutputStream()
                val input=contentResolver.openInputStream(trustUri)?:throw IOException("Trust roots unavailable")
                input.use{
                    val block=ByteArray(8192)
                    while(true){
                        val n=it.read(block);if(n<0)break
                        if(disposed.get())throw java.io.InterruptedIOException()
                        if(n==0||bytes.size()+n>256*1024)throw IOException("Invalid trust-root extent")
                        bytes.write(block,0,n)
                    }
                }
                val digest=NexusNativeOpeningSettings.digest(bytes.toByteArray())
                require(remembered==null||remembered.digest==digest){"Saved public trust settings changed; select the current configuration again"}
                NexusNativeTaskOptions.parse(bytes.toString("UTF-8")) to digest
            }
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                busy=false;action.isEnabled=true;dependencyAction.isEnabled=!compute
                if(choice.surface!==view||expected!=displayedRevision||choice.dependencies!=dependencyUris)return@runOnUiThread
                parsed.fold(onSuccess={(grant,digest)->
                    fun admit(durable:Boolean){
                        if(choice.surface!==view||expected!=displayedRevision||choice.dependencies!=dependencyUris||pickerPending())return
                        if(remembered==null&&!packedExecutable)runCatching{NexusNativeOpeningSettings.remember(this,source,expected,choice.dependencies,
                            NexusNativeOpeningSettings.Saved(trustUri,digest,durable),productionProject)}
                        open(grant,expected,durable,NexusNativeOpeningSettings.Saved(trustUri,digest,durable))
                    }
                    if(packedExecutable){
                        AlertDialog.Builder(this).setTitle("Run this Executable?")
                            .setMessage("Use the selected public trust and "+dependencyUris.size+
                                " cooperating file(s) for this session only, with inherited Library read access. "+
                                "The original remains read-only. No background tasks, signing or learning.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton("Enable computation"){_,_->admit(false)}.show()
                        return@fold
                    }
                    if(remembered!=null){admit(remembered.durable);return@fold}
                    AlertDialog.Builder(this).setTitle("Authorize exact native computation?")
                        .setMessage("Verify the selected public trust roots. Native computation uses the exact inspected revision and "+dependencyUris.size+
                            " selected cooperating file(s). Local tasks additionally retain a bounded native journal. "+
                            (if(productionProject!=null)"Tasks belong to the selected production project. Existing independent tasks remain in Independent work. " else "")+
                            (if(grant.accelerationQualifications!=null)"The selected independent acceleration evidence is subject to native signature and scope verification. " else "")+
                            "Neither option grants canonical writes, construction signing authority or learning.")
                        .setNegativeButton("Cancel",null)
                        .setNeutralButton("Compute only"){_,_->admit(false)}
                        .setPositiveButton("Local tasks"){_,_->admit(true)}.show()
                },onFailure={
                    if(remembered!=null)NexusNativeOpeningSettings.forget(this,source,expected,choice.dependencies,productionProject)
                    status.text=it.message?:"Trust roots rejected"
                })
            }
        }
    }

    /** No second production implementation: only select an existing native
     * task after PackageView has returned every worker/descriptor lease. */
    private fun chooseBackgroundProduction(after:Long?=null){
        val trust=productionTrust
        if(trust==null&&!savedCreativeKnowledge){status.text="Select durable public trust before scheduling native work.";return}
        if(busy||!compute||pickerPending()||recognitionReview!=null||disposed.get())return
        busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
        val drained=releaseView()
        status.text="Reading retained native production tasks…"
        io.execute{
            var page:JSONObject?=null;var problem:Exception?=null
            try{
                drained.await()
                val session=checkNotNull(active)
                require(session.durableTasks)
                val request=JSONObject().put("method","derivativeTask").put("operation","list").put("limit",32)
                if(after!=null)request.put("after",after)
                page=JSONObject(session.runtime.request(request.toString()))
                require(page.getString("protocol")=="asterion.action-task-list/1")
            }catch(e:Exception){problem=e}
            val session=active
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                busy=false;action.isEnabled=true;dependencyAction.isEnabled=!compute
                if(session!=null){attach(session);productionAction.visibility=android.view.View.VISIBLE}
                status.text=problem?.message?:"Retained native production"
                val result=page?:return@runOnUiThread
                try{
                    val rows=result.getJSONArray("tasks")
                    val candidates=(0 until rows.length()).map{rows.getJSONObject(it).getJSONObject("task")}
                        .filter{it.optString("status") in setOf("queued","paused","running")}
                    val labels=candidates.map{it.getString("id")+" · "+it.getString("status")+" · stage "+it.getLong("stage")}.toTypedArray()
                    val builder=AlertDialog.Builder(this@NexusNativeSurface).setTitle("Continue existing native task")
                        .setNegativeButton("Close",null)
                    if(candidates.isEmpty())builder.setMessage("No unfinished tasks on this page.")
                    else builder.setItems(labels){_,index->
                        val selected=candidates[index]
                        AlertDialog.Builder(this@NexusNativeSurface).setTitle("Continue this exact task?")
                            .setMessage("Use its existing immutable inputs and native journal outside this workspace. Completed results remain available for native inspection. No new submission, learning or publication.")
                            .setNegativeButton("Cancel",null).setPositiveButton("Continue"){_,_->
                                enqueueBackgroundProduction(selected,trust)
                            }.show()
                    }
                    val next=if(result.isNull("after"))null else result.getLong("after")
                    if(next!=null&&!result.optBoolean("complete")&&(after==null||next>after))
                        builder.setNeutralButton("More"){_,_->chooseBackgroundProduction(next)}
                    builder.show()
                }catch(e:Exception){status.text=e.message?:"Retained production list unavailable"}
            }
        }
    }
    private fun enqueueBackgroundProduction(selected:JSONObject,trust:NexusNativeOpeningSettings.Saved?){
        if(busy||!compute||productionTrust!=trust||trust==null&&!savedCreativeKnowledge||pickerPending()||recognitionReview!=null||disposed.get())return
        busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
        val drained=releaseView()
        val dependencies=dependencyUris.toList()
        val lazyCatalog=dependencyCatalog
        io.execute{
            val result=runCatching{
                drained.await()
                val session=checkNotNull(active)
                require(session.durableTasks)
                val report=JSONObject(session.runtime.request(JSONObject().put("method","derivativeTask")
                    .put("operation","state").put("task",selected.getString("id")).toString()))
                val actual=NexusNativeProductionContinuation.state(report)
                require(actual.spec==selected.getString("spec")&&actual.id==selected.getString("id")){"Selected production task changed"}
                NexusNativeAcquisitionJobs.enqueueProduction(applicationContext,source,trust,session.inspection.getString("namespace"),
                    session.revision,session.inspection.getString("profile"),productionProject,dependencies,report,lazyCatalog=lazyCatalog)
            }
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                busy=false;action.isEnabled=true;dependencyAction.isEnabled=!compute
                val revision=displayedRevision
                open(null,revision)
                result.fold(onSuccess={id->
                    activity.startActivity(Intent(activity,NexusNativeAcquisitionActivity::class.java))
                },onFailure={failure->
                    AlertDialog.Builder(this@NexusNativeSurface).setTitle("Production not scheduled")
                        .setMessage(failure.message?:"The exact retained native task could not be scheduled.")
                        .setPositiveButton("Close",null).show()
                })
            }
        }
    }

    override fun close(){
        if(!disposed.compareAndSet(false,true))return
        signal?.cancel()
        val drained=if(::panel.isInitialized)releaseView() else CountDownLatch(0)
        io.execute{
            try{drained.await();active?.close()}
            catch(failure:Exception){android.util.Log.w("NexusNativeAsterion","Native session release incomplete",failure)}
            catch(failure:LinkageError){android.util.Log.w("NexusNativeAsterion","Native session linkage unavailable during release",failure)}
            finally{active=null}
        }
        io.shutdown()
    }
}
