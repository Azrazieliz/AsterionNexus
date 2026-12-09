package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Locale

/** Read a model and its actual relative resources from the same authorized
 * cloud folder. No network URL from the model is ever opened. No new local
 * original or permanent resource directory is created. */
internal object NexusGltfSources {
    private const val LIMIT=NexusMesh.MAX_BYTES
    private fun checkCancelled(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Model opening cancelled")
    }
    private fun read(context:Context,uri:Uri,maximum:Int,expected:Long=-1,md5:String=""):ByteArray{
        require(maximum>0&&expected<=maximum){"Model resources exceed the bounded preview budget"}
        val out=ByteArrayOutputStream(if(expected in 1..maximum.toLong())expected.toInt() else 65536)
        val digest=if(md5.isNotEmpty())MessageDigest.getInstance("MD5")else null
        context.contentResolver.openInputStream(uri)?.use{input->
            val buffer=ByteArray(65536)
            while(true){
                checkCancelled()
                val count=input.read(buffer)
                if(count<0)break
                if(count==0||count>maximum-out.size())throw IOException("Incomplete or oversized model resource")
                out.write(buffer,0,count);digest?.update(buffer,0,count)
            }
        }?:throw IOException("Model resource unavailable")
        require(out.size()>0&&(expected<0||expected==out.size().toLong())){"Model resource extent changed"}
        if(digest!=null){
            val actual=digest.digest().joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
            require(actual==md5){"Model resource checksum changed"}
        }
        checkCancelled();return out.toByteArray()
    }

    private fun motionBytes(context:Context,uri:Uri):ByteArray{
        require(uri.scheme=="content"){"A granted VMD document is required"}
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            val selected=FgTeraboxDocumentsProvider.scopedFile(uri)
            val pin=NexusCloudOperations.inspect(context,selected.scope,selected.path)
            require(pin.bytes in 1..LIMIT.toLong()&&pin.md5.matches(Regex("[0-9a-f]{32}"))){"VMD source has no stable cloud checksum"}
            val raw=read(context,uri,LIMIT,pin.bytes,pin.md5)
            require(NexusCloudOperations.inspect(context,pin.account,pin.path)==pin){"VMD source changed"}
            return raw
        }
        // Exact bytes selected by the owner; do not claim a provider-wide
        // revision when a SAF provider supplies no immutable version.
        return read(context,uri,LIMIT)
    }
    fun load(context:Context,uri:Uri,chosenTree:Uri?=null,motionUri:Uri?=null):ByteArray{
        val motion=motionUri?.let{motionBytes(context,it)}
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){
            return NexusGltfLocalSources.load(context,uri,chosenTree,motion,::read)
        }
        val selected=FgTeraboxDocumentsProvider.scopedFile(uri)
        val root=selected.path.substringBeforeLast('/',"").ifEmpty{"/"}
        val model=selected.path.substringAfterLast('/')
        val pins=linkedMapOf<String,NexusCloudOperations.Remote>()
        val resources=hashMapOf<String,ByteArray>()
        var retained=motion?.size?:0
        fun fetch(path:String,expected:Long=-1,dependency:Boolean=false):ByteArray{
            checkCancelled()
            resources[path]?.let{return it}
            val pin=NexusCloudOperations.inspect(context,selected.scope,path)
            require(expected<0||pin.bytes==expected){"Selected model extent changed"}
            require(!dependency||pin.md5.matches(Regex("[0-9a-f]{32}"))){"Model dependency has no stable checksum"}
            require(pins.size<257&&pin.bytes<=LIMIT-retained){"Model resource budget exceeded"}
            val actual=read(context,FgTeraboxDocumentsProvider.uriForAccount(pin.account,pin.path,pin.bytes),
                LIMIT-retained,pin.bytes,pin.md5)
            require(NexusCloudOperations.inspect(context,pin.account,pin.path)==pin){"Model resource revision changed"}
            val previous=pins.put(path,pin)
            require(previous==null||previous==pin){"Model dependency changed during opening"}
            retained=Math.addExact(retained,actual.size)
            resources[path]=actual
            return actual
        }
        val bytes=fetch(selected.path,selected.size)
        val glb=NexusGltfBundle.normalize(bytes,motion){reference->
            // Use the same strict URI/path resolver as archive resources.
            // A standalone model's explicit parent directory is its root.
            val relative=NexusGltfBundle.resolveResource(model,reference)
            val path=root.trimEnd('/')+"/"+relative
            require(path!=selected.path){"A model cannot be its own binary resource"}
            fetch(path,dependency=true)
        }
        for(pin in pins.values){
            checkCancelled()
            require(NexusCloudOperations.inspect(context,pin.account,pin.path)==pin){"Model or dependency changed during opening"}
        }
        return glb
    }
}
