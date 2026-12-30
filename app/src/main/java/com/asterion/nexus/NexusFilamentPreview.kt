package com.asterion.nexus

import android.content.*
import android.graphics.Bitmap
import android.net.Uri
import android.os.*
import android.system.OsConstants
import com.openlocal.office.core.FgDerivedPreviewCache
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Native rendered rest preview, never a texture masquerading as a model.
 * External siblings are never cached under the model checksum alone. A
 * complete, verified current catalogue roster receives a distinct token;
 * self-contained models and exact selected packages retain their original key. */
internal object NexusFilamentPreview{
    const val KIND="filament-rest-preview-v1"
    const val STATIC_GEOMETRY_KIND="static-glb-geometry-v1"
    private val lane=Semaphore(1,true)
    fun wavefront(name:String)=name.endsWith(".obj",true)||name.endsWith(".obj.zip",true)
    fun supports(name:String)=wavefront(name)||listOf(".glb",".gltf",".pmx",".pmd",
        ".glb.zip",".gltf.zip",".pmx.zip",".pmd.zip").any{name.endsWith(it,true)}
    private class NoPoster:IOException()
    private fun active(){if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Model preview cancelled")}
    private fun load(c:Context,uri:Uri,name:String,roster:((List<FgCloudRevision.Selection>)->Unit)?=null):ByteBuffer?{
        val signal=CancellationSignal()
        // OBJ is known to require conversion. For a cloud Wavefront
        // source, resolve the exact parent/MTL/textures in one admission
        // pass with the existing dependency roster. Do not fetch the
        // complete OBJ once to discover a linked material and a second
        // time to actually render it.
        val obj=wavefront(name)
        val direct=if(obj)null else NexusGltfSources.direct(c,uri,signal)
        val budget=direct?.budget?:NexusGltfWorkspace.direct(c)
        val bytes=if(obj&&name.endsWith(".obj",true)&&roster!=null&&uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            NexusGltfSources.load(c,uri,signal=signal,title=name,roster=roster)
        }else if(direct==null){
            try{
                if(name.endsWith(".zip",true)){
                    NexusGltfPackageSources.load(c,uri,name,null,signal)?:return null
                }else{
                    val cloud=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)NexusCloudOperations.inspectSelected(c,uri) else null
                    if(cloud!=null&&!cloud.md5.matches(Regex("[0-9a-f]{32}")))throw IOException("Model preview checksum unavailable")
                    val limit=NexusGltfWorkspace.conversionLimit(c)
                    val selected=NexusModelInput.bytes(c,uri,limit,cloud?.bytes?:-1L,cloud?.md5.orEmpty(),signal)
                    if(cloud!=null)check(NexusCloudOperations.inspectSelected(c,uri)==cloud){"Model preview original changed"}
                    // Try self-contained first. A linked cloud source is
                    // accepted only through the roster-aware fallback below.
                    NexusGltfBundle.model(selected,null,null)
                }
            }catch(_:NexusGltfEmbedded.MissingResource){
                if(roster==null||uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return null
                NexusGltfSources.load(c,uri,signal=signal,title=name,roster=roster)
            }
        }else null
        val source=direct?.buffer?:ByteBuffer.wrap(checkNotNull(bytes))
        val doc=NexusGltfAdmission.inspectForViewer(source,budget.sourceBytes,budget.metadataBytes,budget.renderBytes)
        val images=doc.json().optJSONArray("images")
        for(i in 0 until (images?.length()?:0))
            if(checkNotNull(images).getJSONObject(i).getString("mimeType") !in setOf("image/png","image/jpeg","image/ktx2"))return null
        NexusGltfSurvey.verifyTextureWorkspace(doc,source,signal,budget.renderBytes)
        val projection=NexusPivotStudy.project(doc,source,null)
        projection?.let{return it.display()}
        // Generic Filament skinning cannot be claimed exact for an authored
        // multi-influence rig when the dedicated exact projection is not
        // applicable. Preserve typed representation for such models.
        val meshes=doc.json().optJSONArray("meshes")
        for(i in 0 until (meshes?.length()?:0)){
            val primitives=checkNotNull(meshes).getJSONObject(i).getJSONArray("primitives")
            for(j in 0 until primitives.length()){
                val attributes=primitives.getJSONObject(j).getJSONObject("attributes")
                if(attributes.keys().asSequence().any{it.startsWith("JOINTS_")&&it!="JOINTS_0"})return null
            }
        }
        // MMD renders the same real diffuse/linear rest representation as
        // the ordinary viewer. Do not cache a nonlinear/unsupported bind.
        val mmd=doc.json().optJSONObject("extras")?.optJSONObject("nexusMmd")
        if(mmd!=null&&(mmd.optBoolean("nonlinearDeform")||
                mmd.optInt("boneCount")>0&&!mmd.optBoolean("linearSkin")))return null
        return source
    }
    fun extract(c:Context,uri:Uri,name:String,roster:((List<FgCloudRevision.Selection>)->Unit)?=null):Bitmap?{
        if(!supports(name))return null
        if(!lane.tryAcquire())throw IOException("Model preview renderer busy")
        try{
            active()
            val source=load(c,uri,name,roster)?:return null
            active()
            // Shared-memory duplication is allowed only within this wake's
            // measured device capacity; the child validates independently.
            require(source.remaining().toLong()<=NexusGltfWorkspace.bridgeBytes(c)){"Model preview shared workspace unavailable"}
            val memory=SharedMemory.create("Nexus-admitted-model",source.remaining())
            memory.use{
                val mapped=memory.mapReadWrite()
                try{mapped.put(source.duplicate())}finally{SharedMemory.unmap(mapped)}
                check(memory.setProtect(OsConstants.PROT_READ))
                return render(c.applicationContext,memory)
            }
        }finally{lane.release()}
    }
    private fun render(c:Context,memory:SharedMemory):Bitmap{
        check(Looper.myLooper()!=Looper.getMainLooper()){"Model preview must not block foreground"}
        val token=UUID.randomUUID().toString()
        val done=CountDownLatch(1)
        val reply=AtomicReference<SharedMemory?>()
        val server=AtomicReference<Messenger?>()
        val accepting=AtomicBoolean(true)
        val handler=Handler(Looper.getMainLooper()){m->
            if(m.what!=NexusModelRenderService.RESULT||m.data.getString("token")!=token)return@Handler true
            @Suppress("DEPRECATION")
            val result=m.data.getParcelable<SharedMemory>("pixels")
            if(!accepting.get())result?.close()
            else{
                reply.getAndSet(result)?.close()
                if(!accepting.get())reply.getAndSet(null)?.close()
                done.countDown()
            }
            true
        }
        val callback=Messenger(handler)
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,binder:IBinder){
                if(!accepting.get())return
                val target=Messenger(binder);server.set(target)
                try{
                    target.send(Message.obtain(null,NexusModelRenderService.RENDER).apply{
                        replyTo=callback
                        data=Bundle().apply{putString("token",token);putParcelable("source",memory)}
                    })
                }catch(_:Exception){done.countDown()}
            }
            override fun onServiceDisconnected(name:ComponentName){done.countDown()}
            override fun onBindingDied(name:ComponentName){done.countDown()}
            override fun onNullBinding(name:ComponentName){done.countDown()}
        }
        val bound=c.bindService(Intent(c,NexusModelRenderService::class.java),connection,Context.BIND_AUTO_CREATE)
        if(!bound)throw IOException("Native model preview renderer unavailable")
        try{
            val deadline=SystemClock.elapsedRealtime()+55_000L
            while(!done.await(100,TimeUnit.MILLISECONDS)){
                active()
                if(SystemClock.elapsedRealtime()>=deadline)throw IOException("Native model preview renderer timed out")
            }
            active()
            val result=reply.getAndSet(null)?:throw IOException("Native model readback not certified")
            result.use{
                val edge=NexusModelRenderService.EDGE
                require(result.size==edge*edge*4){"Invalid native model readback extent"}
                val pixels=IntArray(edge*edge)
                val mapped=result.mapReadOnly()
                try{mapped.order(ByteOrder.nativeOrder()).asIntBuffer().get(pixels)}finally{SharedMemory.unmap(mapped)}
                return Bitmap.createBitmap(pixels,edge,edge,Bitmap.Config.ARGB_8888)
            }
        }catch(e:InterruptedException){Thread.currentThread().interrupt();throw InterruptedIOException("Native model preview cancelled")}
        finally{
            accepting.set(false)
            reply.getAndSet(null)?.close()
            runCatching{server.get()?.send(Message.obtain(null,NexusModelRenderService.CANCEL).apply{data=Bundle().apply{putString("token",token)}})}
            runCatching{c.unbindService(connection)}
        }
    }
    fun prepareCloud(c:Context,client:FgTeraboxClient,path:String,name:String,size:Long,modified:Long,id:String,md5:String?):Bitmap?{
        val scope=client.metadataScope();client.requireScope(scope)
        if(md5==null||!md5.matches(Regex("[0-9a-f]{32}")))throw IOException("Checksum-qualified model preview revision unavailable")
        val key=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,id,size,modified,KIND,md5)
        val selection=FgCloudRevision.Selection(path,id.toLong(),size,modified,md5)
        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(scope,selection)
        val existing=com.openlocal.office.core.FgModelPreviewDependencies.cached(c,scope,path,id,size,modified,md5)
        if(existing!=null){
            // A whole unchanged model and its unchanged relative resources
            // can move together. Persist their new exact roster before using
            // the old durable rendered pixels, without opening originals.
            com.openlocal.office.core.FgTeraboxSearchIndex(c,client,scope,null).use{index->
                if(index.rebindModelPreview(path,id,size,modified,md5,existing))
                    FgDerivedPreviewCache.loadCached(c,existing)?.let{return it}
            }
        }
        FgDerivedPreviewCache.loadCached(c,key)?.let{return it}
        if(name.endsWith(".obj",true)){
            val geometryKey=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,id,size,modified,NexusMeshPreview.KIND,md5)
            // Legacy geometry was emitted only for self-contained surfaces
            // with no authored material references. Its exact durable key
            // remains a real geometry-only fallback, not a linked-model
            // render or a material-fidelity receipt.
            FgDerivedPreviewCache.loadCached(c,geometryKey)?.let{return it}
        }
        if(name.endsWith(".glb",true)){
            val geometryKey=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,id,size,modified,STATIC_GEOMETRY_KIND,md5)
            FgDerivedPreviewCache.loadCached(c,geometryKey)?.let{return it}
            // For a source that cannot reside in the current admitted full
            // renderer/bridge workspace, avoid fetching its whole BIN and
            // trying the same impossible allocation on every wake. Only the
            // strict unmaterialized static scene subset can use actual
            // geometry rendering. Other models stay pending.
            val budget=NexusGltfWorkspace.direct(c)
            if(size>budget.sourceBytes||size>NexusGltfWorkspace.bridgeBytes(c)){
                return FgDerivedPreviewCache.load(c,geometryKey){
                    client.requireScope(scope);selection.requireDetails(client.selectedFileMetadata(path))
                    val mesh=NexusGlb.openStaticRanges(size){offset,count->
                        client.readOriginalVerificationRange(selection,offset,count)
                    }
                    val pixels=NexusMeshPreview.raster(mesh)
                    try{
                        selection.requireDetails(client.selectedFileMetadata(path))
                        client.requireScope(scope)
                        FgDerivedPreviewCache.Produced(pixels,true)
                    }catch(changed:Exception){pixels.recycle();throw changed}
                }
            }
        }
        client.requireScope(scope);selection.requireDetails(client.selectedFileMetadata(path))
        var pins:List<FgCloudRevision.Selection>?=null
        val image=extract(c,uri,name){pins=it}?:return null
        try{
            selection.requireDetails(client.selectedFileMetadata(path))
            val roster=pins
            val actualKey=if(roster!=null&&roster.size>1){
                val fields=roster.sortedBy{it.path}.flatMap{listOf(it.path,it.objectId.toString(),it.size.toString(),it.modified.toString(),checkNotNull(it.md5))}
                val framed=FgDerivedPreviewCache.identity("linked-model-preview-v1",scope,path,*fields.toTypedArray())
                val digest=java.security.MessageDigest.getInstance("SHA-256").digest(framed.toByteArray(Charsets.UTF_8)).joinToString(""){ "%02x".format(it.toInt() and 255) }
                val token=FgDerivedPreviewCache.identity("linked-model-preview-v1",digest)
                com.openlocal.office.core.FgTeraboxSearchIndex(c,client,scope,null).use{it.admitModelPreview(path,token,roster)}
                token
            }else key
            var consumed=false
            val pixels=try{FgDerivedPreviewCache.load(c,actualKey){consumed=true;FgDerivedPreviewCache.Produced(image,true)}}finally{if(!consumed)image.recycle()}
            if(actualKey!=key&&com.openlocal.office.core.FgModelPreviewDependencies.cached(c,scope,path,id,size,modified,md5)!=actualKey)
                throw IOException("Linked model changed during preview")
            client.requireScope(scope)
            return pixels
        }catch(e:Exception){throw e}
    }
}
