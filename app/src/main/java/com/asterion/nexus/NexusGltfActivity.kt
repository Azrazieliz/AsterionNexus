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
import com.google.android.filament.utils.Utils
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors

/** Self-contained GLB preview; no network resource resolution or source mutation. */
class NexusGltfActivity : Activity() {
    companion object {
        @JvmStatic fun supports(mime:String?,name:String?):Boolean =
            mime=="model/gltf-binary" || mime=="model/gltf+json" || name.orEmpty().lowercase(Locale.ROOT).let{it.endsWith(".glb")||it.endsWith(".gltf")||it.endsWith(".gltf.zip")||it.endsWith(".glb.zip")}
    }
    private val worker=Executors.newSingleThreadExecutor()
    private lateinit var root:LinearLayout
    private lateinit var status:TextView
    private var viewer:ModelViewer?=null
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
                if(animator!=null && animator.animationCount>animation) {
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
                val label=if(v.progress<1f) "Loading model resources…" else if((animator?.animationCount?:0)>0) "Model · ${animator!!.animationCount} animation clips" else "Model"
                if(status.text.toString()!=label)status.text=label
                Choreographer.getInstance().postFrameCallback(this)
            } catch(e:Exception) {
                status.text="Rendering stopped: "+(e.message?:e.javaClass.simpleName)
                Log.e("NexusGltf","Rendering stopped",e)
                active=false
            }
        }
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val uri=intent.data?:run{finish();return}
        val name=intent.getStringExtra("title")?:"Model"
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(0xff101216.toInt())}
        val header=LinearLayout(this)
        header.addView(TextView(this).apply{text=name;setTextColor(-1);textSize=16f;maxLines=1},LinearLayout.LayoutParams(0,-2,1f))
        header.addView(Button(this).apply{text="Details";setOnClickListener{NexusFileDetails.show(this@NexusGltfActivity,uri,intent.type,name)}})
        root.addView(header)
        status=TextView(this).apply{text="Reading model…";setTextColor(0xffcbd1db.toInt());setPadding(16,12,16,12)}
        root.addView(status)
        setContentView(root)
        worker.execute {
            val result=runCatching {
                val bytes=contentResolver.openInputStream(uri)?.use { input ->
                    val out=ByteArrayOutputStream()
                    val buffer=ByteArray(131072)
                    while(true) {
                        check(!Thread.currentThread().isInterrupted){"Cancelled"}
                        val n=input.read(buffer);if(n<0)break
                        check(n<=NexusMesh.MAX_BYTES-out.size()){"Model exceeds bounded 48 MiB preview"}
                        out.write(buffer,0,n)
                    }
                    out.toByteArray()
                }?:error("Model unavailable")
                val glb=NexusGltfBundle.normalize(bytes)
                NexusGltfAdmission.verify(glb)
                ByteBuffer.allocateDirect(glb.size).apply{put(glb);flip()}
            }
            runOnUiThread {
                if(isDestroyed||isFinishing)return@runOnUiThread
                result.onSuccess{buffer->runCatching{showModel(buffer)}.onFailure{status.text="Model unavailable: "+it.message}}
                    .onFailure{status.text="Model unavailable: "+it.message}
            }
        }
    }
    private fun showModel(buffer:ByteBuffer) {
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
                    if(isDestroyed||isFinishing||!surface.isAttachedToWindow)return@post
                    runCatching{initializeModel(surface,buffer)}.onFailure{
                        status.text="Model unavailable: "+(it.message?:it.javaClass.simpleName)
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
        root.addView(stage,LinearLayout.LayoutParams(-1,0,1f))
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
            .getOrElse{error->
                Log.w("NexusGltf","Vulkan unavailable; falling back to OpenGL",error)
                renderBackend="OpenGL"
                Engine.create(Engine.Backend.OPENGL)
            }
        val v=ModelViewer(surface,engine=engine)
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
        val lightManager=v.engine.lightManager
        lightManager.setDirection(lightManager.getInstance(v.light),-.35f,-.5f,-.79f)
        surface.setOnTouchListener(v)
        surface.contentDescription="Interactive model. Drag to orbit and pinch to zoom."
        sky=Skybox.Builder().color(0.055f,0.065f,0.085f,1f).build(v.engine)
        v.scene.skybox=sky
        ambient=IndirectLight.Builder().irradiance(1,floatArrayOf(1f,1f,1f)).intensity(30000f).build(v.engine)
        v.scene.indirectLight=ambient
        v.loadModelGlb(buffer)
        check(v.asset!=null){"GLB decoder rejected model"}
        val extent=v.asset!!.boundingBox.halfExtent
        check(extent.all{it.isFinite()&&it>=0f}&&extent.maxOrNull()!!>0f){"Invalid model bounds"}
        v.transformToUnitCube()
        val animator=v.animator
        val count=animator?.animationCount?:0
        if(count>0 && animator!=null) {
            val names=(0 until count).map { i -> animator.getAnimationName(i).takeIf{!it.isNullOrBlank()}?:"Animation ${i+1}" }
            val selector=Spinner(this)
            selector.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,names)
            selector.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent:android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long) {
                    animation=position;elapsed=0f;previous=0
                }
            }
            val density=resources.displayMetrics.density
            val overlay=LinearLayout(this).apply{
                orientation=LinearLayout.HORIZONTAL
                gravity=Gravity.CENTER_VERTICAL
                setBackgroundColor(0xe5101216.toInt())
                setPadding((8*density).toInt(),0,(8*density).toInt(),0)
            }
            overlay.addView(selector,LinearLayout.LayoutParams((148*density).toInt(),-2))
            seek=SeekBar(this).apply {
                max=1000;contentDescription="Animation position"
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(bar:SeekBar) {}
                    override fun onStopTrackingTouch(bar:SeekBar) {}
                    override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean) {
                        if(fromUser&&!updatingSeek){elapsed=animator.getAnimationDuration(this@NexusGltfActivity.animation)*value/1000f;previous=0}
                    }
                })
            }
            overlay.addView(seek,LinearLayout.LayoutParams(0,-2,1f))
            overlay.addView(Button(this).apply{
                text="Pause"
                setOnClickListener{playing=!playing;previous=0;text=if(playing)"Pause" else "Play"}
            },LinearLayout.LayoutParams(-2,-2))
            // Overlay is a child of the stage, not of its vertically weighted
            // parent: showing / hiding animation controls leaves surface size
            // unchanged after Filament creates the swapchain.
            val stage=checkNotNull(renderStage)
            stage.addView(overlay,FrameLayout.LayoutParams(-1,(64*density).toInt(),Gravity.BOTTOM))
        }
        if(lifecycleActive)startFrames()
    }
    private var lifecycleActive=false
    private fun startFrames(){if(viewer!=null&&!active){active=true;previous=0;Choreographer.getInstance().postFrameCallback(callback)}}
    override fun onResume(){super.onResume();lifecycleActive=true;startFrames()}
    override fun onPause(){lifecycleActive=false;active=false;Choreographer.getInstance().removeFrameCallback(callback);super.onPause()}
    override fun onDestroy(){
        active=false;Choreographer.getInstance().removeFrameCallback(callback);worker.shutdownNow()
        viewer?.let{v->runCatching{
            v.scene.skybox=null;sky?.let{v.engine.destroySkybox(it)}
            v.scene.indirectLight=null;ambient?.let{v.engine.destroyIndirectLight(it)}
        }}
        // ModelViewer owns the engine and destroys it on TextureView detach.
        viewer=null;renderSurface=null;renderStage=null;super.onDestroy()
    }
}
