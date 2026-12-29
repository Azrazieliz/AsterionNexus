package com.asterion.nexus

import android.app.Service
import android.content.Intent
import android.os.*
import android.system.OsConstants
import com.google.android.filament.*
import com.google.android.filament.gltfio.*
import com.google.android.filament.utils.Utils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Filament 1.56's native headless swapchain/readPixels API. This private
 * process owns its own engine, resource loader and Android main Looper.
 * SharedMemory transports only one admitted GLB and one rendered image;
 * neither an Activity/screenshot nor an original file is used. */
class NexusModelRenderService:Service(){
    private val handler=Handler(Looper.getMainLooper())
    private var current:Capture?=null
    private val inbox=Messenger(Handler(Looper.getMainLooper()){m->
        if(m.sendingUid>=0&&m.sendingUid!=applicationInfo.uid)return@Handler true
        val token=m.data.getString("token").orEmpty()
        if(m.what==CANCEL){
            current?.takeIf{it.token==token}?.finish(null)
            return@Handler true
        }
        if(m.what!=RENDER||token.isBlank())return@Handler true
        @Suppress("DEPRECATION")
        val memory=m.data.getParcelable<SharedMemory>("source")
        val reply=m.replyTo
        if(memory==null||reply==null){memory?.close();return@Handler true}
        if(current!=null){memory.close();answer(reply,token,null);return@Handler true}
        val capture=Capture(token,memory,reply)
        current=capture
        try{capture.begin()}catch(_:Throwable){capture.finish(null)}
        true
    })
    override fun onBind(intent:Intent?):IBinder=inbox.binder
    override fun onUnbind(intent:Intent?):Boolean{current?.finish(null);return false}
    override fun onDestroy(){current?.finish(null);super.onDestroy()}
    override fun onTrimMemory(level:Int){
        super.onTrimMemory(level)
        // This service never displays UI. UI_HIDDEN alone is not memory
        // pressure and must not cancel every legitimate background render.
        if(level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW||
            level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL||
            level>=android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE)current?.finish(null)
    }
    override fun onLowMemory(){super.onLowMemory();current?.finish(null)}
    private fun answer(reply:Messenger,token:String,result:SharedMemory?){
        try{
            reply.send(Message.obtain(null,RESULT).apply{
                data=Bundle().apply{putString("token",token);putParcelable("pixels",result)}
            })
        }catch(_:RemoteException){}finally{result?.close()}
    }
    private inner class Capture(val token:String,private val input:SharedMemory,private val reply:Messenger){
        private var source:ByteBuffer?=null
        private var engine:Engine?=null
        private var renderer:Renderer?=null
        private var swap:SwapChain?=null
        private var scene:Scene?=null
        private var view:View?=null
        private var loader:AssetLoader?=null
        private var provider:UbershaderProvider?=null
        private var resources:ResourceLoader?=null
        private var asset:FilamentAsset?=null
        private var sky:Skybox?=null
        private var ambient:IndirectLight?=null
        private var cameraEntity=0
        private var lightEntity=0
        private var activeLoad=false
        private var closed=false
        private var phase=0
        private var requested=false
        private var baseline:IntArray?=null
        private var model:IntArray?=null
        private var pendingRead:ByteBuffer?=null
        private val deadline=SystemClock.elapsedRealtime()+45_000L
        private val tick=Runnable{try{advance()}catch(_:Throwable){finish(null)}}
        fun begin(){
            val budget=NexusGltfWorkspace.direct(this@NexusModelRenderService)
            require(input.size.toLong()<=budget.sourceBytes){"Headless source workspace unavailable"}
            val original=input.mapReadOnly();source=original
            // Revalidate the actual received model and its full native upload
            // geometry/texture extents on this process, before any JNI call.
            val doc=NexusGltfAdmission.inspectForViewer(original,budget.sourceBytes,budget.metadataBytes,budget.renderBytes)
            NexusGltfSurvey.verifyTextureWorkspace(doc,original,CancellationSignal(),budget.renderBytes)
            val images=doc.json().optJSONArray("images")
            for(i in 0 until (images?.length()?:0))
                require(checkNotNull(images).getJSONObject(i).getString("mimeType") in setOf("image/png","image/jpeg","image/ktx2")){"No exact native thumbnail texture provider"}
            Utils.init()
            val e=Engine.create(Engine.Backend.OPENGL);engine=e
            swap=e.createSwapChain(EDGE,EDGE,SwapChainFlags.CONFIG_READABLE)
            val r=e.createRenderer();renderer=r
            r.setDisplayInfo(Renderer.DisplayInfo().apply{refreshRate=0f})
            r.setClearOptions(Renderer.ClearOptions().apply{clear=true;discard=true;clearColor=floatArrayOf(0f,0f,0f,1f)})
            val s=e.createScene();scene=s
            val v=e.createView();view=v
            v.scene=s;v.viewport=Viewport(0,0,EDGE,EDGE)
            // Preserve Filament's normal color correction, but disable
            // temporal dithering for independent fixed-frame consistency.
            v.setPostProcessingEnabled(true)
            v.setDithering(View.Dithering.NONE)
            v.setShadowingEnabled(false)
            cameraEntity=e.entityManager.create()
            val camera=e.createCamera(cameraEntity);v.camera=camera
            camera.setExposure(16f,1f/125f,100f)
            camera.setProjection(43.0,1.0,0.05,30.0,Camera.Fov.VERTICAL)
            camera.lookAt(1.7,0.8,4.7,0.0,0.0,0.0,0.0,1.0,0.0)
            lightEntity=e.entityManager.create()
            LightManager.Builder(LightManager.Type.DIRECTIONAL).color(1f,1f,1f).intensity(100000f)
                .direction(-.35f,-.5f,-.79f).castShadows(false).build(e,lightEntity)
            s.addEntity(lightEntity)
            sky=Skybox.Builder().color(.055f,.065f,.085f,1f).build(e).also{s.skybox=it}
            ambient=IndirectLight.Builder().irradiance(1,floatArrayOf(1f,1f,1f)).intensity(30000f).build(e).also{s.indirectLight=it}
            val p=UbershaderProvider(e);provider=p
            val l=AssetLoader(e,p,EntityManager.get());loader=l
            val a=l.createAsset(original.duplicate())?:error("Native model rejected");asset=a
            require(a.resourceUris.isEmpty()&&a.renderableEntities.isNotEmpty()){"Unresolved native model resources"}
            val center=a.boundingBox.center;val half=a.boundingBox.halfExtent
            require(center.all{it.isFinite()}&&half.all{it.isFinite()&&it>=0f})
            val extent=half.maxOrNull()?:0f
            require(extent>0f)
            val scale=1f/extent
            val matrix=floatArrayOf(scale,0f,0f,0f,0f,scale,0f,0f,0f,0f,scale,0f,
                -scale*center[0],-scale*center[1],-scale*center[2],1f)
            require(matrix.all{it.isFinite()})
            e.transformManager.setTransform(e.transformManager.getInstance(a.root),matrix)
            val resource=ResourceLoader(e,true);resources=resource
            require(resource.asyncBeginLoad(a)){"Native model resource loading refused"}
            activeLoad=true
            handler.post(tick)
        }
        private fun advance(){
            if(closed)return
            if(SystemClock.elapsedRealtime()>=deadline){finish(null);return}
            val resource=checkNotNull(resources)
            if(activeLoad){
                resource.asyncUpdateLoad()
                if(resource.asyncGetLoadProgress()<1f){handler.postDelayed(tick,20L);return}
                activeLoad=false
                // Model has no user-selected animation/pose. Its authored
                // weights and initial rig transforms stay intact at rest.
                val a=checkNotNull(asset)
                a.instance.animator.updateBoneMatrices()
                a.releaseSourceData()
            }
            val r=checkNotNull(renderer);val s=checkNotNull(swap);val v=checkNotNull(view)
            if(r.beginFrame(s,System.nanoTime())){
                try{
                    r.render(v)
                    if(!requested){
                        requested=true
                        val pixels=ByteBuffer.allocateDirect(EDGE*EDGE*4).order(ByteOrder.nativeOrder())
                        // A failed native read cannot masquerade as an empty
                        // or finished rendered image.
                        for(i in 0 until pixels.capacity())pixels.put(i,(0xA5 xor (i and 255)).toByte())
                        pendingRead=pixels
                        val capturePhase=phase
                        r.readPixels(0,0,EDGE,EDGE,Texture.PixelBufferDescriptor(
                            pixels,Texture.Format.RGBA,Texture.Type.UBYTE,1,0,0,EDGE,handler,
                            Runnable{try{readback(capturePhase,pixels)}catch(_:Throwable){finish(null)}}))
                    }
                }finally{r.endFrame()}
            }
            // Native readPixels completion may need further frames. No
            // output is accepted before its actual driver callback.
            if(!closed)handler.postDelayed(tick,24L)
        }
        private fun readback(captured:Int,buffer:ByteBuffer){
            if(closed||captured!=phase||pendingRead!==buffer)return
            pendingRead=null
            val pixels=IntArray(EDGE*EDGE)
            for(i in pixels.indices){
                val at=i*4
                pixels[i]=android.graphics.Color.rgb(buffer.get(at).toInt() and 255,buffer.get(at+1).toInt() and 255,buffer.get(at+2).toInt() and 255)
            }
            when(phase){
                0->{
                    // The empty-scene control must be a real cohesive clear,
                    // not noisy/uninitialised headless backend memory.
                    val base=pixels[pixels.size/2]
                    require(pixels.count{distance(it,base)>6}<=pixels.size/100)
                    baseline=pixels
                    val a=checkNotNull(asset);checkNotNull(scene).addEntities(a.entities)
                    require(checkNotNull(scene).renderableCount>0)
                }
                1->{
                    val empty=checkNotNull(baseline)
                    require(pixels.indices.count{distance(pixels[it],empty[it])>10}>=16){"Native model not visible"}
                    model=pixels
                }
                else->{
                    // Independently read a second fixed native frame to
                    // reject noise, stale buffer and empty-scene readbacks.
                    val previous=checkNotNull(model)
                    require(pixels.indices.count{distance(pixels[it],previous[it])>12}<=pixels.size/100)
                    require(pixels.indices.count{distance(pixels[it],checkNotNull(baseline)[it])>10}>=16)
                    val output=SharedMemory.create("Nexus-model-poster",pixels.size*4)
                    try{
                        val mapped=output.mapReadWrite()
                        try{mapped.order(ByteOrder.nativeOrder()).asIntBuffer().put(pixels)}finally{SharedMemory.unmap(mapped)}
                        check(output.setProtect(OsConstants.PROT_READ))
                        finish(output);return
                    }catch(t:Throwable){output.close();throw t}
                }
            }
            phase++
            requested=false
        }
        fun finish(result:SharedMemory?){
            if(closed){result?.close();return}
            closed=true;handler.removeCallbacks(tick)
            var okay=true
            fun clean(action:()->Unit){try{action()}catch(_:Throwable){okay=false}}
            val e=engine
            if(e!=null){
                // Stop decoder jobs and drain any pending GPU write before
                // unmapping the source or allowing a posted callback to run.
                if(activeLoad)clean{resources?.asyncCancelLoad()}
                clean{e.flushAndWait()}
                asset?.let{a->clean{scene?.removeEntities(a.entities)};clean{loader?.destroyAsset(a)}}
                clean{resources?.destroy()};clean{loader?.destroy()}
                clean{provider?.destroyMaterials()};clean{provider?.destroy()}
                clean{scene?.skybox=null};clean{scene?.indirectLight=null}
                sky?.let{clean{e.destroySkybox(it)}};ambient?.let{clean{e.destroyIndirectLight(it)}}
                if(lightEntity!=0){clean{e.destroyEntity(lightEntity)};clean{e.entityManager.destroy(lightEntity)}}
                view?.let{clean{e.destroyView(it)}};scene?.let{clean{e.destroyScene(it)}}
                if(cameraEntity!=0){clean{e.destroyCameraComponent(cameraEntity)};clean{e.entityManager.destroy(cameraEntity)}}
                renderer?.let{clean{e.destroyRenderer(it)}};swap?.let{clean{e.destroySwapChain(it)}}
                clean{e.destroy()}
            }
            source?.let{clean{SharedMemory.unmap(it)}};clean{input.close()}
            pendingRead=null;baseline=null;model=null
            if(current===this)current=null
            if(okay)answer(reply,token,result)else{result?.close();answer(reply,token,null)}
        }
    }
    companion object{
        internal const val EDGE=512
        internal const val RENDER=1
        internal const val CANCEL=2
        internal const val RESULT=3
        private fun distance(a:Int,b:Int)=maxOf(abs(android.graphics.Color.red(a)-android.graphics.Color.red(b)),
            abs(android.graphics.Color.green(a)-android.graphics.Color.green(b)),abs(android.graphics.Color.blue(a)-android.graphics.Color.blue(b)))
    }
}
