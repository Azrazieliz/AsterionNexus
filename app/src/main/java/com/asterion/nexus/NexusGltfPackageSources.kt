package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.SeekableZip
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry

/** Existing authorized archive selection, opened selectively. Never expand
 * the package into a private directory or retain unrelated originals. */
internal object NexusGltfPackageSources {
    fun load(c:Context,uri:Uri,title:String?,motion:ByteArray?,signal:CancellationSignal?):ByteArray?{
        val cloudAddress=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
            FgTeraboxDocumentsProvider.scopedFile(uri) else null
        val registry=if(uri.authority==c.packageName+".library")NexusRegistry(c) else null
        val registered=registry?.let{NexusLibraryProvider.selectedOriginal(c,uri)}
        val name=cloudAddress?.path?:registered?.displayName?:title.orEmpty()
        if(!name.endsWith(".zip",true)&&c.contentResolver.getType(uri)!="application/zip")return null
        fun active(){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Model package opening cancelled")
        }
        active()
        val remote=registered?.takeIf{it.sourceKind=="cloud-verified"}?.let{registry!!.exactVerifiedCloudLocation(it)
            ?:throw IOException("Selected model package cloud original unavailable")}
        val scope=cloudAddress?.scope?:remote?.account
        val path=cloudAddress?.path?:remote?.path
        val client=scope?.let{FgTeraboxClient.forScope(c,it)}
        val sourcePin=if(client!=null){
            val owner=checkNotNull(scope);val address=checkNotNull(path)
            client.requireScope(owner)
            val observed=NexusViewerOriginalPin().bind(owner,address,cloudAddress?.size?:checkNotNull(remote).length,
                if(cloudAddress!=null)FgTeraboxDocumentsProvider.revisionForUri(uri) else null,client.selectedFileMetadata(address))
            if(remote!=null)observed.requireRetained(owner,address,remote.fsId,remote.length,remote.md5)
            if(!observed.hasChecksum)throw IOException("Selected package lacks a checksum-qualified revision")
            observed.qualifiedRevision()
        }else null
        val device=if(sourcePin==null&&registered==null)NexusDeviceRevision.read(c,uri) else null
        // Unknown/stream-only local source still uses ordinary fully observed
        // source path. Do not silently invent a seekable grant or revision.
        if(sourcePin==null&&registered==null&&device==null)return null
        if(registered!=null&&remote==null&&!registry!!.verifyOriginal(registered))
            throw IOException("Selected registered model package changed")
        val selected=if(sourcePin!=null)FgTeraboxDocumentsProvider.uriForAccountSelection(checkNotNull(scope),sourcePin) else uri
        fun confirm(){
            active()
            if(sourcePin!=null){
                client!!.requireScope(checkNotNull(scope))
                sourcePin.requireDetails(client.selectedFileMetadata(checkNotNull(path)))
            }
            if(device!=null&&NexusDeviceRevision.read(c,uri)!=device)throw IOException("Selected device model package changed")
            if(registered!=null){
                val row=NexusLibraryProvider.selectedOriginal(c,uri)
                require(row.locationId==registered.locationId&&row.sha256==registered.sha256&&row.accountKey==registered.accountKey&&
                    row.length==registered.length&&row.sourceKind==registered.sourceKind){"Selected model package location changed"}
                if(remote==null&&!registry!!.verifyOriginal(row))throw IOException("Selected registered model package changed")
            }
        }
        val budget=NexusGltfWorkspace.conversionLimit(c)
        require(budget>(motion?.size?:0)){"Model package conversion workspace unavailable"}
        val fd=c.contentResolver.openFileDescriptor(selected,"r",signal)?:throw IOException("Selected model package unavailable")
        fd.use{
            // Exact source is pinned; the parser scans only central metadata
            // and then streams actual selected members by validated offsets.
            val indexed=try{SeekableZip.modelPackage(fd)}catch(error:IOException){
                val errno=(error.cause as? android.system.ErrnoException)?.errno
                if(errno==android.system.OsConstants.ESPIPE||errno==android.system.OsConstants.EINVAL)return null
                throw error
            }
            indexed.use{zip->
                require(zip.size()==(sourcePin?.size?:registered?.length?:checkNotNull(device).size())){"Model package extent changed"}
                val names=zip.entries()
                var model:ZipEntry?=null
                while(names.hasMoreElements()){
                    active();val e=names.nextElement()
                    val safe=NexusGltfBundle.safePath(if(e.isDirectory)e.name.removeSuffix("/")else e.name)
                    if(e.isDirectory){
                        require(e.size==0L){"Nonempty archive directory entry"}
                        continue
                    }
                    val lower=safe.lowercase(Locale.ROOT)
                    if(listOf(".gltf",".glb",".pmx",".pmd",".obj").any{lower.endsWith(it)}){
                        require(model==null){"Package must contain exactly one selected model"}
                        model=e
                    }
                }
                val main=model?:throw IOException("No supported model in selected package")
                var retained=motion?.size?:0
                val resources=hashMapOf<String,ByteArray>()
                fun member(e:ZipEntry):ByteArray{
                    resources[e.name]?.let{return it}
                    active()
                    require(!e.isDirectory&&e.size in 1L..(budget-retained).toLong()&&
                        e.size<=NexusGltfWorkspace.heapRoom()/4){"Selected model dependency workspace unavailable"}
                    val data=ByteArray(e.size.toInt());val crc=CRC32()
                    zip.officeMember(e).use{input->
                        var done=0
                        while(done<data.size){
                            active();val n=input.read(data,done,minOf(data.size-done,128*1024))
                            if(n<=0)throw IOException("Incomplete selected model package member")
                            crc.update(data,done,n);done+=n
                        }
                        require(input.read()==-1&&crc.value==e.crc){"Model package member CRC/extent changed"}
                    }
                    retained=Math.addExact(retained,data.size);resources[e.name]=data
                    return data
                }
                val original=member(main)
                val result=NexusGltfBundle.model(original,{reference->
                    val relative=NexusGltfBundle.resolveResource(main.name,reference)
                    if(relative==main.name)throw IOException("A model cannot be its own dependency")
                    member(zip.getEntry(relative)?:throw IOException("Missing selected model dependency: "+relative))
                },motion)
                confirm()
                return result
            }
        }
    }
}
