package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceView
import android.view.Gravity
import android.view.View
import android.widget.*
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.Skybox
import com.google.android.filament.utils.ModelViewer
import com.google.android.filament.utils.Manipulator
import com.google.android.filament.utils.Utils
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors

/** Self-contained GLB preview; no network resource resolution or source mutation. */
class NexusGltfActivity : Activity() {
    companion object {
        @JvmStatic fun supports(mime:String?,name:String?):Boolean =
            mime in setOf("model/gltf-binary","model/gltf+json","model/x-pmx","model/x-pmd","model/obj","text/x-wavefront-obj") ||
            name.orEmpty().lowercase(Locale.ROOT).let{n->listOf(".glb",".gltf",".pmx",".pmd",".obj",".gltf.zip",".glb.zip",".pmx.zip",".pmd.zip",".obj.zip").any{n.endsWith(it)}}
    }
    private val worker=Executors.newSingleThreadExecutor()
    private lateinit var root:FrameLayout
    private lateinit var chrome:LinearLayout
    private lateinit var status:TextView
    private var controlsTray:LinearLayout?=null
    private var animationControls:View?=null
    private var chromeVisible=true
    private var renderReady=false
    private var restoredAnimation=0
    private var restoredElapsed=0f
    private var viewer:ModelViewer?=null
    private var orbit:Manipulator?=null
    private var axisTray:LinearLayout?=null
    private var activeAxis=-1
    private var reversedAxis=false
    private var restoredEye:FloatArray?=null
    private var restoredTarget:FloatArray?=null
    private var renderSurface:SurfaceView?=null
    private var renderStage:FrameLayout?=null
    private var sky:Skybox?=null
    private var ambient:IndirectLight?=null
    private var active=false
    private var playing=true
    private var animation=0
    private var elapsed=0f
    private var previous=0L
    private var seek:SeekBar?=null
    private var updatingSeek=false
    private var scenePrimed=false
    private var renderBackend="unknown"
    private var lastRenderDiagnosticNs=0L
    private var resourceTree:Uri?=null
    private var mmdStatic=false
    private var mmdFeatures:org.json.JSONObject?=null
    private var objFeatures:org.json.JSONObject?=null
    private var morphControls:View?=null
    private var morphWeights=FloatArray(0)
    private var manualPose:NexusMmdManualPose?=null
    private var manualWeights=FloatArray(0)
    private var manualSelected=0
    private var restoredPoseHash:String?=null
    private var restoredPoseWeights:FloatArray?=null
    private var restoredPoseSelection=0
    private var openingGeneration=0
    private var reading:android.os.CancellationSignal?=null
    private data class Loaded(val digest:String,val buffer:ByteBuffer,val survey:NexusGltfSurvey,
                              val mmd:org.json.JSONObject?,val rig:NexusPivotStudy.Rig?,val obj:org.json.JSONObject?)
    private var modelDigest:String?=null
    private var survey:NexusGltfSurvey?=null
    private var selectedMaterial=0
    private var illumination=0
    private lateinit var inspect:Button
    private lateinit var pose:Button
    private lateinit var clearPose:Button
    private var rig:NexusPivotStudy.Rig?=null
    private var requestedPose:NexusPivotStudy.Turn?=null
    private var restoredMorphWeights:FloatArray?=null
    private var restoredMorphSelection=0
    private var selectedMorph=0
    private lateinit var retry:Button
    private lateinit var clearMotion:Button
    private lateinit var commandRow:LinearLayout
    private lateinit var headerScroll:ScrollView
    private var opening:java.util.concurrent.Future<*>?=null
    private lateinit var chooseFolder:Button
    private lateinit var chooseMotion:Button
    private var motionUri:Uri?=null
    private var openingError:String?=null
    private var morphAdmissionError=false
    private val callback=object:Choreographer.FrameCallback {
        override fun doFrame(now:Long) {
            if(!active)return
            val v=viewer?:return
            val surface=renderSurface
            if(surface==null||!surface.holder.surface.isValid||surface.width<=0||surface.height<=0){
                previous=0L
                Choreographer.getInstance().postFrameCallback(this);return
            }
            try {
                val animator=v.animator
                if(manualPose!=null){
                    animator?.updateBoneMatrices()
                }else if(animator!=null && animator.animationCount>animation) {
                    val duration=animator.getAnimationDuration(animation)
                    if(playing && previous>0 && duration>0) elapsed=(elapsed+((now-previous).coerceAtLeast(0L)/1e9).toFloat())%duration
                    animator.applyAnimation(animation,elapsed)
                    animator.updateBoneMatrices()
                    if(duration>0) {
                        updatingSeek=true
                        seek?.progress=(elapsed/duration*1000).toInt().coerceIn(0,1000)
                        updatingSeek=false
                    }
                }
                previous=now
                v.render(now)
                // Some Android drivers report the async glTF resource load as
                // complete before ModelViewer's swapchain callbacks publish
                // its renderables. Reconcile this once, on the rendering thread,
                // using only fully-loaded original mesh entities.
                if (!scenePrimed && v.progress>=1f && v.scene.renderableCount==0) {
                    v.asset?.let { asset ->
                        v.scene.addEntities(asset.entities)
                        scenePrimed=true
                    }
                }
                if (now-lastRenderDiagnosticNs>5_000_000_000L) {
                    lastRenderDiagnosticNs=now
                    Log.i("NexusGltf", "frames-active="+active+
                        " viewport="+v.view.viewport.width+"x"+v.view.viewport.height+
                        " texture="+surface.width+"x"+surface.height+
                        " progress="+v.progress+
                        " scene-renderables="+v.scene.renderableCount+
                        " scene-entities="+v.scene.entityCount+
                        " asset-entities="+(v.asset?.entities?.size?:0)+
                        " primed="+scenePrimed+
                        " backend="+renderBackend)
                }
                val label=openingError?:if(opening!=null)"Reading model resources…" else if(v.progress<1f) "Loading model resources…" else if(rig!=null) rigStatus() else if(mmdStatic||mmdFeatures!=null) mmdStatus() else if(objFeatures!=null) objStatus() else if((animator?.animationCount?:0)>0) "Model · ${animator!!.animationCount} animation clips" else "Model"
                if(status.text.toString()!=label)status.text=label
                if(v.progress>=1f&&!renderReady){renderReady=true;updateChrome()}
                Choreographer.getInstance().postFrameCallback(this)
            } catch(e:Exception) {
                failOpening("The renderer stopped. Retry, or reopen the original without motion.")
            }
        }
    }
    private var usageSession=NexusUsageEvidence.session()
    private var usageChosen=false
    private fun observeModel(){
        if(NexusFileOpen.reviewInspection(this)||!renderReady||isFinishing||isDestroyed)return
        // The card itself, not its temporary reconstructed display GLB, is
        // the selected work. Never attach a constructed model hash to a card.
        val source=intent.getStringExtra("nexus_card_source")?.let(Uri::parse)?:intent.data?:return
        if(!usageChosen){usageChosen=true;NexusUsageEvidence.observe(applicationContext,source,null,"model","choose",usageSession,-1L,-1L,false)}
        NexusUsageEvidence.observe(applicationContext,source,null,"model","view-interaction",usageSession,-1L,-1L,false)
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        usageSession=state?.getString("nexus-owner-usage-session")?:usageSession
        usageChosen=state?.getBoolean("nexus-owner-usage-chosen",false)==true
        val uri=intent.data?:run{finish();return}
        val name=intent.getStringExtra("title")?:"Model"
        mmdStatic=intent.type in setOf("model/x-pmx","model/x-pmd")||name.lowercase(Locale.ROOT).let{it.endsWith(".pmx")||it.endsWith(".pmd")||it.endsWith(".pmx.zip")||it.endsWith(".pmd.zip")}
        modelDigest=state?.getString("modelDigest")
        requestedPose=state?.getIntArray("study")?.takeIf{it.size==4&&modelDigest!=null}?.let{
            NexusPivotStudy.Turn(it[0],it[1],it[2],it[3]).takeIf{turn->turn.valid(65536)}
        }
        selectedMaterial=state?.getInt("selectedMaterial",0)?:0
        illumination=(state?.getInt("illumination",0)?:0).coerceIn(0,2)
        restoredMorphWeights=state?.getFloatArray("morphWeights")
        restoredMorphSelection=state?.getInt("morphSelection",0)?:0
        restoredPoseHash=state?.getString("manualPoseHash")
        restoredPoseWeights=state?.getFloatArray("manualPoseWeights")
        restoredPoseSelection=state?.getInt("manualPoseSelection",0)?:0
        restoredAnimation=state?.getInt("animation",0)?:0
        restoredElapsed=(state?.getFloat("elapsed",0f)?:0f).takeIf{it.isFinite()&&it>=0f}?:0f
        playing=state?.getBoolean("playing",true)?:true
        chromeVisible=state?.getBoolean("chrome",true)?:true
        restoredEye=state?.getFloatArray("cameraEye")?.takeIf{it.size==3&&it.all(Float::isFinite)}
        restoredTarget=state?.getFloatArray("cameraTarget")?.takeIf{it.size==3&&it.all(Float::isFinite)}
        activeAxis=state?.getInt("cameraAxis",-1)?.coerceIn(-1,2)?:-1
        reversedAxis=state?.getBoolean("cameraReverse",false)==true
        root=FrameLayout(this).apply{setBackgroundColor(NexusViewRoles.CANVAS)}
        chrome=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;setBackgroundColor(NexusViewRoles.OVERLAY)
        }
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        header.addView(TextView(this).apply{setPadding(NexusViewRoles.dp(this,12),0,0,0);text=name;setTextColor(NexusViewRoles.TEXT);textSize=16f;maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f))
        inspect=Button(this).apply{
            text="Inspect";visibility=View.GONE;NexusViewRoles.action(this)
            setOnClickListener{
                val report=survey?:return@setOnClickListener
                val sha=modelDigest?:return@setOnClickListener
                val model=viewer?:return@setOnClickListener
                NexusModelInspector.show(this@NexusGltfActivity,report,sha,selectedMaterial,
                    {if(viewer===model)selectedMaterial=it},{if(viewer===model)applyLight(model,it)})
            }
        }
        header.addView(inspect)
        header.addView(Button(this).apply{
            text="Rating";NexusViewRoles.action(this);setOnClickListener{
                val card=intent.getStringExtra("nexus_card_source")?.let(Uri::parse)
                NexusFileDetails.showRating(this@NexusGltfActivity,card?:uri,if(card!=null)"image/png" else intent.type,name)
            }
        })
        chrome.addView(header)
        status=TextView(this).apply{text="Reading model…";setTextColor(NexusViewRoles.MUTED);val d=NexusViewRoles.dp(this,12);setPadding(d,d/2,d,d/2)}
        chrome.addView(status)
        resourceTree=state?.getString("resourceTree")?.let(Uri::parse)
        chooseFolder=Button(this).apply{
            text="Select model folder";visibility=View.GONE
            setOnClickListener{
                startActivityForResult(android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),913)
            }
        }
        commandRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        chrome.addView(HorizontalScrollView(this).apply{addView(commandRow)})
        retry=Button(this).apply{
            text="Retry";visibility=View.GONE
            setOnClickListener{intent.data?.let(::openModel)}
        }
        commandRow.addView(retry)
        commandRow.addView(chooseFolder)
        motionUri=state?.getString("motionUri")?.let(Uri::parse)
        chooseMotion=Button(this).apply{
            text=if(motionUri==null)"Open VMD motion" else "Change VMD motion"
            visibility=if(mmdStatic)View.VISIBLE else View.GONE
            setOnClickListener{
                startActivityForResult(android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                    .setType("*/*").addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),914)
            }
            setOnLongClickListener{
                if(motionUri==null)false else{
                    clearSelectedMotion();true
                }
            }
        }
        commandRow.addView(chooseMotion)
        clearMotion=Button(this).apply{
            text="Remove motion"
            visibility=if(motionUri!=null)View.VISIBLE else View.GONE
            setOnClickListener{clearSelectedMotion()}
        }
        commandRow.addView(clearMotion)
        pose=Button(this).apply{
            text="Pose study";visibility=View.GONE
            setOnClickListener{
                val current=rig?:return@setOnClickListener
                NexusPivotDialog.show(this@NexusGltfActivity,current){change->
                    if(rig===current&&change!=current.turn()&&!isFinishing&&!isDestroyed){
                        requestedPose=change
                        intent.data?.let(::openModel)
                    }
                }
            }
        }
        clearPose=Button(this).apply{
            text="Rest pose";visibility=View.GONE
            setOnClickListener{
                requestedPose=null
                intent.data?.let(::openModel)
            }
        }
        commandRow.addView(pose);commandRow.addView(clearPose)
        listOf(chooseFolder,chooseMotion,clearMotion,retry,pose,clearPose).forEach(NexusViewRoles::action)
        headerScroll=ScrollView(this).apply{addView(chrome,FrameLayout.LayoutParams(-1,-2))}
        root.addView(headerScroll,FrameLayout.LayoutParams(-1,-2,Gravity.TOP))
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root){view,insets->
            val bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom);insets
        }
        setContentView(root)
        androidx.core.view.ViewCompat.requestApplyInsets(root)
        openModel(uri)
    }
    private fun clearSelectedMotion(){
        motionUri=null;chooseMotion.text="Open VMD motion"
        restoredElapsed=0f;restoredAnimation=0
        clearMotion.visibility=View.GONE
        intent.data?.let(::openModel)
    }

    private fun failOpening(message:String){
        releaseRenderer()
        openingError=message
        chromeVisible=true
        status.text=message
        retry.visibility=View.VISIBLE
        clearPose.visibility=if(requestedPose!=null)View.VISIBLE else View.GONE
        updateChrome()
    }

    private fun failureMessage(e:Throwable):String=when{
        e is SecurityException->"Read access expired. Choose the original and its folder again."
        e is NexusGltfEmbedded.MissingResource->"This model uses linked resources. Select the folder containing the exact model."
        e.message?.startsWith("Missing",ignoreCase=true)==true&&e.message?.contains("model",ignoreCase=true)==true->
            e.message.orEmpty()
        e.message?.contains("Wavefront",ignoreCase=true)==true||e.message?.contains("material",ignoreCase=true)==true->
            e.message.orEmpty()
        e is OutOfMemoryError||e.message?.contains("memory",true)==true->
            "Not enough memory for this model. Close other previews and retry."
        e.message?.contains("budget",true)==true->
            "These resources exceed the loaded preview budget. The original was not changed."
        requestedPose!=null->"Couldn’t verify this rig or pose. Return to rest and check access to the original."
        motionUri!=null->"Couldn’t open this model and motion together. Check access or remove the motion."
        else->"Couldn’t verify the model and its resources. Check the file, folder and read access before retrying."
    }

    private fun openModel(uri:Uri){
        val generation=++openingGeneration
        reading?.cancel();opening?.cancel(true)
        // Do not keep the old rig live while decoding a potentially large
        // replacement, or show old motion under the new selection.
        releaseRenderer()
        val signal=android.os.CancellationSignal()
        reading=signal
        val selectedTree=resourceTree
        val selectedMotion=motionUri
        val previousDigest=modelDigest
        val selectedPose=requestedPose
        chooseFolder.visibility=View.GONE
        clearMotion.visibility=if(selectedMotion==null)View.GONE else View.VISIBLE
        retry.visibility=View.GONE
        openingError=null
        status.text="Reading model resources…"
        opening=worker.submit {
            val result=runCatching {
                val direct=if(selectedMotion==null)NexusGltfSources.direct(applicationContext,uri,signal) else null
                val budget=direct?.budget?:NexusGltfWorkspace.direct(applicationContext)
                val bytes=if(direct==null)NexusGltfSources.load(applicationContext,uri,selectedTree,selectedMotion,signal,intent.getStringExtra("title")) else null
                val glb=direct?.buffer?:ByteBuffer.wrap(checkNotNull(bytes))
                signal.throwIfCanceled()
                val document=NexusGltfAdmission.inspectForViewer(glb,budget.sourceBytes,budget.metadataBytes,budget.renderBytes)
                if(intent.hasExtra("nexus_card_source")){
                    // A companion character export must contain an actual
                    // skinned/materialized 3D scene, not a PNG plane or an
                    // unrigged thumbnail model. Structural admission has
                    // already checked all referenced buffers and accessors.
                    val model=document.json()
                    require((model.optJSONArray("skins")?.length()?:0)>0&&
                        (model.optJSONArray("meshes")?.length()?:0)>0&&
                        (model.optJSONArray("materials")?.length()?:0)>0&&
                        (model.optJSONArray("images")?.length()?:0)>0){
                        "Returned character model lacks a complete rig or materials"
                    }
                }
                val report=NexusGltfSurvey.read(document,glb,signal,budget.renderBytes)
                val mmd=document.json().optJSONObject("extras")?.optJSONObject("nexusMmd")
                val obj=document.json().optJSONObject("extras")?.optJSONObject("nexusObj")
                val digest=direct?.sha?:NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(checkNotNull(bytes)))
                intent.getStringExtra("nexus_card_model_sha")?.let{expected->
                    require(expected==digest){"Verified character model bytes changed"}
                }
                signal.throwIfCanceled()
                val projection=NexusPivotStudy.project(document,glb,selectedPose.takeIf{previousDigest==digest})
                signal.throwIfCanceled()
                val buffer=projection?.display()?:if(glb.isDirect)glb else ByteBuffer.allocateDirect(glb.remaining()).apply{put(glb.duplicate());flip()}
                Loaded(digest,buffer,report,mmd,projection?.rig(),obj)
            }
            runOnUiThread {
                if(isDestroyed||isFinishing||generation!=openingGeneration||signal.isCanceled)return@runOnUiThread
                opening=null;reading=null
                result.onSuccess{loaded->
                    val digest=loaded.digest
                    // A different folder, texture, rig or motion invalidates
                    // every saved clip position and pose, even with the same
                    // file name, morph count or joint names.
                    if(modelDigest!=digest){
                        if(modelDigest!=null)Toast.makeText(this,"Model or resources changed. View reset.",Toast.LENGTH_SHORT).show()
                        restoredElapsed=0f;restoredAnimation=0
                        restoredPoseWeights=null;restoredPoseHash=null;restoredPoseSelection=0
                        restoredMorphWeights=null;restoredMorphSelection=0
                        illumination=0;selectedMaterial=0
                    }
                    modelDigest=digest
                    requestedPose=loaded.rig?.turn()
                    runCatching{showModel(loaded)}.onFailure{failOpening(failureMessage(it))}
                }.onFailure{
                    failOpening(failureMessage(it))
                    if(uri.authority!=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY&&
                        (it is NexusGltfEmbedded.MissingResource||selectedTree!=null))
                        chooseFolder.visibility=View.VISIBLE
                }
            }
        }
    }
    @Deprecated("Android activity result callback")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==913&&resultCode==RESULT_OK){
            val granted=data?:return
            val tree=granted.data?:return
            if(tree.scheme!="content"||!android.provider.DocumentsContract.isTreeUri(tree)||
                (granted.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)==0)return
            resourceTree=tree
            intent.data?.let(::openModel)
        }
        if(requestCode==914&&resultCode==RESULT_OK){
            val result=data?:return
            val selected=result.data?.takeIf{it.scheme=="content"}?:return
            if((result.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)==0)return
            if((result.flags and android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)!=0)
                runCatching{contentResolver.takePersistableUriPermission(selected,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)}
            motionUri=selected;chooseMotion.text="Change VMD motion"
            restoredElapsed=0f;restoredAnimation=0
            intent.data?.let(::openModel)
        }
    }
    private fun rigStatus():String{
        val profile=rig?:return "Model"
        val turn=profile.turn()
        return if(turn.atRest())"Rest pose · ${profile.parents().size} pivots · ${profile.sets()} weight sets"
        else "Pose preview · pivot-${turn.joint()} · X ${turn.x()}° · Y ${turn.y()}° · Z ${turn.z()}°"
    }
    private fun objStatus():String{
        val maps=objFeatures?.optJSONArray("unappliedMaterialMaps")
        return if(maps==null||maps.length()==0)"OBJ · authored geometry and supported materials"
            else "OBJ · "+maps.length()+" material map(s) are not applied (e.g. "+maps.getString(0)+")"
    }
    private fun mmdStatus():String{
        val f=mmdFeatures?:return "MMD · static rendering"
        val rig=if(f.optBoolean("linearSkin"))"linear rig" else "rest pose"
        val morph=f.optJSONArray("vertexMorphNames")?.length()?:0
        val motion=f.optJSONObject("motion")
        val clip=if(motion!=null)" · VMD FK ${motion.optInt("boneTracks")} bone / ${motion.optInt("vertexMorphTracks")} vertex / ${motion.optInt("boneMorphTracks")} bone-morph / ${motion.optInt("groupMorphTracks")} complete group tracks; ${motion.optInt("unappliedBoneTracks")+motion.optInt("unappliedMorphTracks")} unmatched or unsupported" else ""
        val groups=f.optInt("vertexGroupMorphs")
        val unsupported=f.optInt("unsupportedMorphs")
        val boneMorphs=f.optInt("boneMorphPreviewCount")
        val manual=manualPose
        val morphState=if(morphAdmissionError)"morph admission or application failed" else if(manual!=null)"${manual.count()} simultaneous signed morph controls; ${manual.unapplied()} unapplied" else "${morph-groups} vertex / $groups pure vertex group morphs / $boneMorphs individual bone morph previews; $unsupported unapplied"+(if(f.has("manualPoseUnavailable"))"; exact combined pose exceeds limits" else "")
        return "MMD · $rig · $morphState$clip · MMD constraints, physics and specialist shading not applied"
    }
    private fun showModel(loaded:Loaded) {
        val buffer=loaded.buffer
        survey=loaded.survey
        rig=loaded.rig
        mmdFeatures=loaded.mmd;objFeatures=loaded.obj
        chooseMotion.visibility=if(mmdFeatures!=null||mmdStatic)View.VISIBLE else View.GONE
        chooseMotion.text=if(motionUri==null)"Open VMD motion" else "Change VMD motion"
        val generation=openingGeneration
        Utils.init()
        val surface=SurfaceView(this)
        renderSurface=surface
        // ModelViewer constructs its orbit controller from the initial viewport.
        // Wait for measured, nonzero dimensions and use the composited texture
        // Filament renders into a native SurfaceView swapchain; its frames can be
        // checked directly with PixelCopy without TextureView compositor stale frames.
        val listener=object:View.OnLayoutChangeListener{
            override fun onLayoutChange(view:View,left:Int,top:Int,right:Int,bottom:Int,
                                        oldLeft:Int,oldTop:Int,oldRight:Int,oldBottom:Int){
                if(right<=left||bottom<=top)return
                surface.removeOnLayoutChangeListener(this)
                // Run after layout traversal so attaching Filament's texture
                // callbacks and adding playback controls cannot invalidate
                // the in-progress layout or start with an empty viewport.
                surface.post {
                    if(isDestroyed||isFinishing||generation!=openingGeneration||renderSurface!==surface||!surface.isAttachedToWindow)return@post
                    runCatching{initializeModel(surface,buffer)}.onFailure{
                        failOpening(failureMessage(it))
                    }
                }
            }
        }
        surface.addOnLayoutChangeListener(listener)
        // A fixed-size rendering stage owns the SurfaceView. Overlay controls
        // must never modify the measured buffer dimensions or the swapchain
        // can present stale-size buffers (observed by Android SurfaceFlinger).
        val stage=FrameLayout(this)
        renderStage=stage
        stage.addView(surface,FrameLayout.LayoutParams(-1,-1))
        root.addView(stage,0,FrameLayout.LayoutParams(-1,-1))
    }
    private fun applyLight(v:ModelViewer,preset:Int){
        val manager=v.engine.lightManager
        val instance=manager.getInstance(v.light)
        if(instance==0)return
        when(preset){
            1->manager.setDirection(instance,-.89f,-.33f,-.31f)
            2->manager.setDirection(instance,.38f,-.2f,.9f)
            else->manager.setDirection(instance,-.35f,-.5f,-.79f)
        }
        illumination=preset
    }
    private fun initializeModel(surface:SurfaceView,buffer:ByteBuffer){
        check(surface.width>0&&surface.height>0){"Invalid render viewport"}
        // SwiftShader/OpenGL emulators may never present a completed frame
        // despite a valid swapchain and fully loaded glTF entities. Prefer
        // Filament Vulkan when the driver supports it; retain OpenGL fallback
        // for phones without usable Vulkan rather than losing 3D altogether.
        // Android x86/x86_64 emulators may advertise a SwiftShader Vulkan
        // physical device while Filament 1.56 crashes in the native FEngine
        // thread during Vulkan initialization. Creation success is not a
        // reliable capability probe there; select OpenGL before allocating
        // the Vulkan engine. Real devices retain Vulkan with OpenGL fallback.
        val emulator=android.os.Build.HARDWARE.lowercase(Locale.ROOT).let{
            it=="ranchu"||it=="goldfish"
        }||android.os.Build.PRODUCT.lowercase(Locale.ROOT).startsWith("sdk_")||
            android.os.Build.FINGERPRINT.lowercase(Locale.ROOT).let{
                it.startsWith("generic")||it.contains("/generic_")
            }
        val engine=if(emulator){
            renderBackend="OpenGL (Android emulator)"
            Engine.create(Engine.Backend.OPENGL)
        }else runCatching{Engine.create(Engine.Backend.VULKAN)}
            .onSuccess{renderBackend="Vulkan"}
            .getOrElse{
                Log.w("NexusGltf","Vulkan unavailable; falling back to OpenGL")
                renderBackend="OpenGL"
                Engine.create(Engine.Backend.OPENGL)
            }
        val manipulator=Manipulator.Builder().viewport(surface.width,surface.height)
            .targetPosition(0f,0f,-4f).orbitHomePosition(0f,0f,0f)
            .panning(true).build(Manipulator.Mode.ORBIT)
        orbit=manipulator
        if(restoredEye!=null&&restoredTarget!=null){
            val e=restoredEye!!;val t=restoredTarget!!
            if(e.indices.sumOf{(e[it]-t[it]).toDouble()*(e[it]-t[it])}>0.0001)
                runCatching{manipulator.jumpToBookmark(cameraBookmark(surface,e,t))}
        }
        val v=try{ModelViewer(surface,engine=engine,manipulator=manipulator)}catch(failure:Throwable){
            runCatching{engine.destroy()}
            throw failure
        }
        viewer=v
        // Avoid unsupported high-cost post-process paths on feature-level-1
        // software OpenGL devices. The actual textured model is still rendered
        // and must satisfy the unchanged native-pixel acceptance assertions.
        if(emulator){
            v.view.setPostProcessingEnabled(false)
            v.view.setShadowingEnabled(false)
        }
        Log.i("NexusGltf","Selected Filament engine backend="+renderBackend)
        // A frontal key light makes front-facing textured geometry visible;
        // the default vertical light is tangent to planar models.
        applyLight(v,illumination)
        val gestures=android.view.GestureDetector(this,object:android.view.GestureDetector.SimpleOnGestureListener(){
            override fun onDown(event:android.view.MotionEvent)=true
            override fun onScroll(first:android.view.MotionEvent?,last:android.view.MotionEvent,dx:Float,dy:Float):Boolean{
                if(renderReady){observeModel();activeAxis=-1;chromeVisible=false;updateChrome()};return false
            }
            override fun onSingleTapConfirmed(event:android.view.MotionEvent):Boolean{
                chromeVisible=!chromeVisible;updateChrome();return true
            }
        })
        surface.setOnTouchListener{view,event->
            if(event.pointerCount>1&&renderReady&&event.actionMasked==android.view.MotionEvent.ACTION_MOVE){observeModel();chromeVisible=false;updateChrome()}
            gestures.onTouchEvent(event)
            v.onTouch(view,event)
        }
        surface.contentDescription="Interactive model. Drag to orbit, pinch to zoom, tap to show controls."
        surface.isFocusable=true
        androidx.core.view.ViewCompat.replaceAccessibilityAction(surface,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
            "Toggle model controls"){_,_->chromeVisible=!chromeVisible;updateChrome();true}
        sky=Skybox.Builder().color(0.055f,0.065f,0.085f,1f).build(v.engine)
        v.scene.skybox=sky
        ambient=IndirectLight.Builder().irradiance(1,floatArrayOf(1f,1f,1f)).intensity(30000f).build(v.engine)
        v.scene.indirectLight=ambient
        v.loadModelGlb(buffer)
        check(v.asset!=null){"GLB decoder rejected model"}
        val extent=v.asset!!.boundingBox.halfExtent
        check(extent.all{it.isFinite()&&it>=0f}&&extent.maxOrNull()!!>0f){"Invalid model bounds"}
        v.transformToUnitCube()
        installAxisControls(surface,manipulator)
        inspect.visibility=if(survey!=null)View.VISIBLE else View.GONE
        pose.visibility=if(rig!=null)View.VISIBLE else View.GONE
        clearPose.visibility=if(rig?.turn()?.atRest()==false)View.VISIBLE else View.GONE
        val animator=v.animator
        val count=animator?.animationCount?:0
        val combined=installManualPose(v)
        if(!combined&&count>0 && animator!=null) {
            val boneMorphPreview=mmdFeatures?.optInt("boneMorphPreviewCount",0)?.let{it>0}==true
            if(boneMorphPreview)playing=false
            val names=(0 until count).map { i -> animator.getAnimationName(i).takeIf{!it.isNullOrBlank()}?:"Animation ${i+1}" }
            val selector=Spinner(this)
            selector.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,names)
            animation=restoredAnimation.coerceIn(0,count-1)
            elapsed=restoredElapsed.coerceIn(0f,animator.getAnimationDuration(animation).takeIf{it.isFinite()&&it>0f}?:0f)
            selector.setSelection(animation)
            selector.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent:android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long) {
                    if(viewer===v&&position in 0 until count&&animation!=position){animation=position;elapsed=0f;previous=0}
                }
            }
            val density=resources.displayMetrics.density
            val overlay=LinearLayout(this).apply{
                orientation=LinearLayout.HORIZONTAL
                gravity=Gravity.CENTER_VERTICAL
                setBackgroundColor(NexusViewRoles.OVERLAY)
                setPadding((8*density).toInt(),0,(8*density).toInt(),0)
            }
            selector.minimumHeight=NexusViewRoles.dp(selector,48)
            overlay.addView(selector,LinearLayout.LayoutParams(0,-2,1f))
            seek=SeekBar(this).apply {
                minimumHeight=NexusViewRoles.dp(this,48)
                max=1000;contentDescription=if(boneMorphPreview)"Selected bone morph weight" else "Animation position"
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(bar:SeekBar) {}
                    override fun onStopTrackingTouch(bar:SeekBar) {}
                    override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean) {
                        if(viewer===v&&fromUser&&!updatingSeek){elapsed=animator.getAnimationDuration(this@NexusGltfActivity.animation)*value/1000f;previous=0}
                    }
                })
            }
            overlay.addView(seek,LinearLayout.LayoutParams(0,-2,1f))
            overlay.addView(Button(this).apply{
                text=if(boneMorphPreview)"Reset pose" else if(playing)"Pause" else "Play"
                setOnClickListener{
                    if(boneMorphPreview){elapsed=0f;previous=0}
                    else{playing=!playing;previous=0;text=if(playing)"Pause" else "Play"}
                }
            },LinearLayout.LayoutParams(-2,-2))
            // Overlay is a child of the stage, not of its vertically weighted
            // parent: showing / hiding animation controls leaves surface size
            // unchanged after Filament creates the swapchain.
            placeControls(overlay)
            animationControls=overlay;updateChrome()
        }
        if(!combined)installMorphControls(v)
        if(lifecycleActive)startFrames()
    }
    private fun cameraBookmark(surface:SurfaceView,eye:FloatArray,target:FloatArray):com.google.android.filament.utils.Bookmark{
        val candidate=Manipulator.Builder().viewport(surface.width,surface.height)
            .targetPosition(target[0],target[1],target[2]).orbitHomePosition(eye[0],eye[1],eye[2])
            .panning(true).build(Manipulator.Mode.ORBIT)
        return candidate.homeBookmark
    }

    private fun installAxisControls(surface:SurfaceView,manipulator:Manipulator){
        val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        val labels=listOf("X","Y","Z")
        val axes=ArrayList<TextView>()
        fun redraw(){
            for(i in axes.indices){
                axes[i].text=if(activeAxis==i&&reversedAxis)"−"+labels[i] else labels[i]
                axes[i].setTextColor(if(activeAxis==i)0xffc2dfef.toInt() else 0xffbdc8d0.toInt())
                axes[i].contentDescription="Align camera along "+labels[i]+if(activeAxis==i&&reversedAxis)" reverse" else ""
            }
        }
        fun control(label:String,action:()->Unit):TextView=TextView(this).apply{
            text=label;gravity=Gravity.CENTER;textSize=16f
            setTextColor(0xffc2dfef.toInt());minWidth=NexusViewRoles.dp(this,48);minHeight=NexusViewRoles.dp(this,48)
            isClickable=true;isFocusable=true;setOnClickListener{action()}
        }
        for(axis in 0..2){
            val view=control(labels[axis]){
                observeModel()
                reversedAxis=activeAxis==axis&&!reversedAxis
                activeAxis=axis
                val eye=FloatArray(3);val target=FloatArray(3);val up=FloatArray(3)
                manipulator.getLookAt(eye,target,up)
                val d=kotlin.math.sqrt(eye.indices.sumOf{(eye[it]-target[it]).toDouble()*(eye[it]-target[it])}).toFloat().coerceAtLeast(.1f)
                val e=target.clone()
                e[axis]+=d*(if(reversedAxis)-1f else 1f)
                // A tiny pole offset avoids an undefined orbit azimuth at ±Y.
                if(axis==1)e[2]+=d*0.00001f
                manipulator.jumpToBookmark(cameraBookmark(surface,e,target));redraw()
            }
            axes.add(view);row.addView(view)
        }
        row.addView(control("↺"){
            observeModel();activeAxis=-1;reversedAxis=false
            manipulator.jumpToBookmark(manipulator.homeBookmark);redraw()
        }.apply{contentDescription="Reset camera to opening view"})
        axisTray=row
        checkNotNull(renderStage).addView(row,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END).apply{
            topMargin=NexusViewRoles.dp(row,100)
        })
        redraw()
    }

    private fun installManualPose(v:ModelViewer):Boolean{
        val manifest=mmdFeatures?.optJSONObject("manualPose")?:return false
        if(mmdFeatures?.optJSONObject("motion")!=null)return false
        try{
            val pose=NexusMmdManualPose(manifest)
            val asset=checkNotNull(v.asset)
            val transform=v.engine.transformManager
            val instances=IntArray(pose.jointCount()){i->
                val entities=asset.getEntitiesByName(pose.jointName(i))
                check(entities.size==1){"Exact authored joint is unavailable"}
                transform.getInstance(entities[0]).also{check(it!=0){"Joint transform unavailable"}}
            }
            check(v.animator!=null){"Skin animator unavailable"}
            val manager=v.engine.renderableManager
            val renderables=asset.renderableEntities.map{manager.getInstance(it)}
                .filter{it!=0&&manager.getMorphTargetCount(it)>0}
            if(pose.vertexCount()>0)check(renderables.isNotEmpty()&&renderables.all{
                manager.getMorphTargetCount(it)==pose.vertexCount()
            }){"Exact vertex target population unavailable"}
            val restored=restoredPoseWeights
            manualWeights=if(restoredPoseHash==pose.fingerprint()&&restored!=null&&restored.size==pose.count()&&
                restored.all{it.isFinite()&&it>=-1f&&it<=1f})restored.clone() else FloatArray(pose.count())
            manualSelected=if(restoredPoseHash==pose.fingerprint())restoredPoseSelection.coerceIn(0,pose.count()-1)else 0
            restoredPoseWeights=null;restoredPoseHash=null
            fun apply(){
                // Evaluate the complete pose before touching the renderer.
                val state=pose.evaluate(manualWeights)
                transform.openLocalTransformTransaction()
                try{
                    for(i in instances.indices)transform.setTransform(instances[i],state.matrices()[i])
                }finally{transform.commitLocalTransformTransaction()}
                for(instance in renderables)manager.setMorphWeights(instance,state.vertexWeights(),0)
                v.animator?.updateBoneMatrices()
            }
            apply()
            val panel=LinearLayout(this).apply{
                orientation=LinearLayout.VERTICAL;setBackgroundColor(NexusViewRoles.OVERLAY)
            }
            val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            val select=Spinner(this)
            select.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,(0 until pose.count()).map{pose.label(it)})
            select.setSelection(manualSelected)
            var changing=false
            val label=TextView(this).apply{setTextColor(NexusViewRoles.TEXT);gravity=Gravity.CENTER}
            val slider=SeekBar(this).apply{minimumHeight=NexusViewRoles.dp(this,48);max=2000;contentDescription="Signed selected morph weight"}
            fun sync(){
                changing=true
                slider.progress=(manualWeights[manualSelected]*1000).toInt()+1000
                label.text=String.format(Locale.ROOT,"%+.3f",manualWeights[manualSelected])
                changing=false
            }
            select.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                override fun onNothingSelected(parent:AdapterView<*>?){}
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                    if(viewer!==v||position !in manualWeights.indices)return
                    manualSelected=position;sync()
                }
            }
            fun recover(previous:FloatArray){
                manualWeights=previous
                runCatching{apply()}.onFailure{morphAdmissionError=true}
                morphAdmissionError=true;sync()
            }
            slider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onStartTrackingTouch(bar:SeekBar){}
                override fun onStopTrackingTouch(bar:SeekBar){}
                override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){
                    if(viewer!==v||!fromUser||changing||manualSelected !in manualWeights.indices)return
                    val previous=manualWeights.clone()
                    manualWeights[manualSelected]=(value-1000)/1000f
                    try{apply();morphAdmissionError=false;sync()}catch(e:Exception){recover(previous)}
                }
            })
            select.minimumHeight=NexusViewRoles.dp(select,48)
            panel.addView(select,LinearLayout.LayoutParams(-1,-2))
            row.addView(slider,LinearLayout.LayoutParams(0,-2,1f));row.addView(label,LinearLayout.LayoutParams(-2,-2))
            row.addView(Button(this).apply{text="Reset all";setOnClickListener{
                if(viewer!==v)return@setOnClickListener
                val previous=manualWeights.clone();manualWeights.fill(0f)
                try{apply();morphAdmissionError=false;sync()}catch(e:Exception){recover(previous)}
            }})
            panel.addView(row);sync()
            placeControls(panel)
            morphControls=panel;manualPose=pose;playing=false;updateChrome()
            return true
        }catch(e:Exception){
            manualPose=null;manualWeights=FloatArray(0);morphAdmissionError=true
            Log.w("NexusGltf","Exact combined morph admission failed")
            return false
        }
    }
    private fun installMorphControls(v:ModelViewer){
        val names=mmdFeatures?.optJSONArray("vertexMorphNames")?:return
        // A VMD animation owns its authored morph weights. Manual controls
        // must not silently fight the animator's per-frame values.
        if(names.length()==0||mmdFeatures?.optJSONObject("motion")!=null)return
        val asset=v.asset?:return
        val manager=v.engine.renderableManager
        val instances=asset.renderableEntities.map{manager.getInstance(it)}.filter{it!=0&&manager.getMorphTargetCount(it)>0}
        if(instances.isEmpty()||instances.any{manager.getMorphTargetCount(it)!=names.length()}){
            morphAdmissionError=true;status.text="MMD vertex morphs cannot be admitted by this rendering backend";return
        }
        val restored=restoredMorphWeights
        morphWeights=if(restored!=null&&restored.size==names.length()&&restored.all{it.isFinite()&&it in 0f..1f})
            restored.clone() else FloatArray(names.length())
        restoredMorphWeights=null
        val panel=LinearLayout(this).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            setBackgroundColor(NexusViewRoles.OVERLAY)
        }
        val select=Spinner(this)
        select.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,(0 until names.length()).map{names.getString(it)})
        selectedMorph=restoredMorphSelection.coerceIn(0,names.length()-1)
        var changing=false
        val slider=SeekBar(this).apply{
            max=1000;contentDescription="Selected vertex morph weight"
            progress=(morphWeights[selectedMorph]*1000).toInt()
        }
        select.setSelection(selectedMorph)
        fun applyWeights(){
            if(viewer!==v)return
            runCatching{for(instance in instances)manager.setMorphWeights(instance,morphWeights,0)}
                .onFailure{morphAdmissionError=true}
        }
        applyWeights()
        select.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?){}
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                if(viewer!==v||position !in morphWeights.indices)return
                selectedMorph=position;changing=true;slider.progress=(morphWeights[position]*1000).toInt();changing=false
            }
        }
        slider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onStartTrackingTouch(bar:SeekBar){}
            override fun onStopTrackingTouch(bar:SeekBar){}
            override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){
                if(fromUser&&!changing&&viewer===v&&selectedMorph in morphWeights.indices){morphWeights[selectedMorph]=value/1000f;applyWeights()}
            }
        })
        select.minimumHeight=NexusViewRoles.dp(select,48)
        slider.minimumHeight=NexusViewRoles.dp(slider,48)
        panel.addView(select,LinearLayout.LayoutParams(0,-2,1f))
        panel.addView(slider,LinearLayout.LayoutParams(0,-2,1f))
        panel.addView(Button(this).apply{text="Reset morphs";setOnClickListener{
            if(viewer!==v)return@setOnClickListener
            morphWeights.fill(0f);changing=true;slider.progress=0;changing=false;applyWeights()
        }})
        placeControls(panel)
        morphControls=panel;updateChrome()
    }
    /** Size to the measured labels, not a fixed animation-row height. The
     * scrollable tray belongs to the overlay rather than the GL viewport. */
    private fun placeControls(control:View){
        val tray=controlsTray?:LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            val scroll=android.widget.ScrollView(this@NexusGltfActivity)
            scroll.addView(this,FrameLayout.LayoutParams(-1,-2))
            checkNotNull(renderStage).addView(scroll,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM))
            controlsTray=this
        }
        tray.addView(control,0,LinearLayout.LayoutParams(-1,-2))
    }
    private fun updateChrome(){
        headerScroll.visibility=if(chromeVisible||!renderReady)View.VISIBLE else View.GONE
        axisTray?.visibility=if(chromeVisible)View.VISIBLE else View.GONE
        animationControls?.visibility=if(chromeVisible)View.VISIBLE else View.GONE
        morphControls?.visibility=if(chromeVisible)View.VISIBLE else View.GONE
    }
    override fun onSaveInstanceState(state:Bundle){
        super.onSaveInstanceState(state)
        state.putString("nexus-owner-usage-session",usageSession);state.putBoolean("nexus-owner-usage-chosen",usageChosen)
        state.putInt("animation",if(viewer!=null)animation else restoredAnimation)
        state.putFloat("elapsed",if(viewer!=null)elapsed else restoredElapsed)
        state.putString("modelDigest",modelDigest)
        requestedPose?.let{state.putIntArray("study",intArrayOf(it.joint(),it.x(),it.y(),it.z()))}
        state.putInt("selectedMaterial",selectedMaterial);state.putInt("illumination",illumination)
        if(morphWeights.isNotEmpty()){
            state.putFloatArray("morphWeights",morphWeights.clone())
            state.putInt("morphSelection",selectedMorph)
        }else if(viewer==null){
            state.putFloatArray("morphWeights",restoredMorphWeights)
            state.putInt("morphSelection",restoredMorphSelection)
            state.putString("manualPoseHash",restoredPoseHash)
            state.putFloatArray("manualPoseWeights",restoredPoseWeights)
            state.putInt("manualPoseSelection",restoredPoseSelection)
        }
        state.putBoolean("playing",playing);state.putBoolean("chrome",chromeVisible)
        orbit?.let{
            val eye=FloatArray(3);val target=FloatArray(3);it.getLookAt(eye,target,FloatArray(3))
            state.putFloatArray("cameraEye",eye);state.putFloatArray("cameraTarget",target)
        }
        state.putInt("cameraAxis",activeAxis);state.putBoolean("cameraReverse",reversedAxis)
        manualPose?.let{state.putString("manualPoseHash",it.fingerprint());state.putFloatArray("manualPoseWeights",manualWeights.clone());state.putInt("manualPoseSelection",manualSelected)}
        resourceTree?.let{state.putString("resourceTree",it.toString())}
        motionUri?.let{state.putString("motionUri",it.toString())}
    }
    private var lifecycleActive=false
    private fun startFrames(){if(viewer!=null&&!active){active=true;previous=0;Choreographer.getInstance().postFrameCallback(callback)}}
    override fun onResume(){super.onResume();lifecycleActive=true;startFrames()}
    override fun onPause(){lifecycleActive=false;active=false;Choreographer.getInstance().removeFrameCallback(callback);super.onPause()}
    private fun releaseRenderer(){
        active=false;Choreographer.getInstance().removeFrameCallback(callback)
        viewer?.let{v->runCatching{
            v.scene.skybox=null;sky?.let{v.engine.destroySkybox(it)}
            v.scene.indirectLight=null;ambient?.let{v.engine.destroyIndirectLight(it)}
        }}
        // ModelViewer owns its engine and releases it on surface detach.
        viewer=null;orbit=null;axisTray=null;renderSurface=null;sky=null;ambient=null
        survey=null;mmdFeatures=null;objFeatures=null;inspect.visibility=View.GONE
        rig=null;pose.visibility=View.GONE;clearPose.visibility=View.GONE
        renderStage?.let{root.removeView(it)};renderStage=null
        seek=null;controlsTray=null;animationControls=null;morphControls=null;morphWeights=FloatArray(0)
        manualPose=null;manualWeights=FloatArray(0);manualSelected=0
        renderReady=false;scenePrimed=false;morphAdmissionError=false;previous=0L
        animation=0;elapsed=0f;lastRenderDiagnosticNs=0L;updateChrome()
    }
    override fun onDestroy(){
        openingGeneration++;reading?.cancel();reading=null;opening?.cancel(true);opening=null;worker.shutdownNow()
        if(::headerScroll.isInitialized)releaseRenderer()
        if(isFinishing&&intent.hasExtra("nexus_card_source"))
            intent.data?.let{NexusCardRenderCache.release(this,it)}
        super.onDestroy()
    }
}
