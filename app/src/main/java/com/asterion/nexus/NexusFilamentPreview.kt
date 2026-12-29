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
 * External siblings are not cached under the model checksum alone. Only
 * self-contained models or an exact selected package (all dependencies under
 * its one original revision) are eligible. */
internal object NexusFilamentPreview{
    const val KIND="filament-rest-preview-v1"
    private val lane=Semaphore(1,true)
    fun supports(name:String)=listOf(".glb",".gltf",".pmx",".pmd",
        ".glb.zip",".gltf.zip",".pmx.zip",".pmd.zip").any{name.endsWith(it,true)}
    private class NoPoster:IOException()
    private fun active(){if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Model preview cancelled")}
    private fun load(c:Context,uri:Uri,name:String):ByteBuffer?{
        val signal=CancellationSignal()
        val direct=NexusGltfSources.direct(c,uri,signal)
        val budget=direct?.budget?:NexusGltfWorkspace.direct(c)
        val bytes=if(direct==null){
            try{
                if(name.endsWith(".zip",true)){
                    NexusGltfPackageSources.load(c,uri,name,null,signal)?:return null
                }else{
                    val cloud=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)NexusCloudOperations.inspectSelected(c,uri) else null
                    if(cloud!=null&&!cloud.md5.matches(Regex("[0-9a-f]{32}")))throw IOException("Model preview checksum unavailable")
                    val limit=NexusGltfWorkspace.conversionLimit(c)
                    val selected=NexusModelInput.bytes(c,uri,limit,cloud?.bytes?:-1L,cloud?.md5.orEmpty(),signal)
                    if(cloud!=null)check(NexusCloudOperations.inspectSelected(c,uri)==cloud){"Model preview original changed"}
                    // No sibling resolver. A linked standalone original's
                    // model hash cannot certify changed external resources.
                    NexusGltfBundle.model(selected,null,null)
                }
            }catch(_:NexusGltfEmbedded.MissingResource){return null}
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
    fun extract(c:Context,uri:Uri,name:String):Bitmap?{
        if(!supports(name))return null
        if(!lane.tryAcquire())throw IOException("Model preview renderer busy")
        try{
            active()
            val source=load(c,uri,name)?:return null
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
        return try{
            val pixels=FgDerivedPreviewCache.load(c,key){
                client.requireScope(scope);selection.requireDetails(client.selectedFileMetadata(path))
                val image=extract(c,uri,name)
                try{
                    client.requireScope(scope);selection.requireDetails(client.selectedFileMetadata(path))
                    if(image==null)throw NoPoster()
                    FgDerivedPreviewCache.Produced(image,true)
                }catch(e:Exception){image?.recycle();throw e}
            }
            client.requireScope(scope);pixels
        }catch(_:NoPoster){null}
    }
}
