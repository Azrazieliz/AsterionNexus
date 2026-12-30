package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import android.os.CancellationSignal
import java.io.InterruptedIOException

/** Read a model and its actual relative resources from the same authorized
 * cloud folder. No network URL from the model is ever opened. No new local
 * original or permanent resource directory is created. */
internal object NexusGltfSources {
    fun direct(c:Context,uri:Uri,signal:CancellationSignal?)=NexusModelInput.directGlb(c,uri,signal)
    private fun checkCancelled(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Model opening cancelled")
    }
    private fun motionBytes(context:Context,uri:Uri,signal:CancellationSignal?):ByteArray{
        require(uri.scheme=="content"){"A granted VMD document is required"}
        val motionLimit=NexusGltfWorkspace.conversionLimit(context)
        require(motionLimit>0){"VMD source workspace unavailable"}
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            val pin=NexusCloudOperations.inspectSelected(context,uri)
            require(pin.bytes in 1..motionLimit.toLong()&&pin.md5.matches(Regex("[0-9a-f]{32}"))){"VMD source has no stable cloud checksum"}
            val raw=NexusModelInput.bytes(context,uri,motionLimit,pin.bytes,pin.md5,signal)
            require(NexusCloudOperations.inspect(context,pin.account,pin.path)==pin){"VMD source changed"}
            return raw
        }
        // Exact bytes selected by the owner; do not claim a provider-wide
        // revision when a SAF provider supplies no immutable version.
        return NexusModelInput.bytes(context,uri,motionLimit,-1L,"",signal)
    }
    fun load(context:Context,uri:Uri,chosenTree:Uri?=null,motionUri:Uri?=null,signal:CancellationSignal?=null,title:String?=null,roster:((List<com.openlocal.office.core.FgCloudRevision.Selection>)->Unit)?=null):ByteArray{
        signal?.throwIfCanceled()
        // A registered cloud file opened through Library history or an
        // internal search still belongs to its actual cloud directory.
        // Do not feed that location to the SAF resolver and lose relative
        // texture/buffer dependencies. Retained local-only pins must not
        // escape to the network.
        if(uri.authority==context.packageName+".library"&&!NexusLibraryProvider.retainedPin(context,uri)){
            val item=NexusLibraryProvider.selectedOriginal(context,uri)
            if(item.sourceKind=="cloud-verified"){
                val registry=NexusRegistry(context)
                val remote=registry.exactVerifiedCloudLocation(item)?:error("Verified model location unavailable")
                val client=com.openlocal.office.core.FgTeraboxClient.forScope(context,remote.account)
                val row=NexusCloudOperations.exactFileDetails(client,remote.account,remote.path)
                val pin=NexusViewerOriginalPin().bind(remote.account,remote.path,remote.length,null,row)
                pin.requireRetained(remote.account,remote.path,remote.fsId,remote.length,remote.md5)
                val exact=FgTeraboxDocumentsProvider.uriForAccountVersion(remote.account,remote.path,remote.length,
                    remote.fsId.toString(),pin.revision.modified,remote.md5)
                val result=load(context,exact,chosenTree,motionUri,signal,title?:item.displayName,roster)
                val latest=NexusLibraryProvider.selectedOriginal(context,uri)
                check(latest.locationId==item.locationId&&latest.sha256==item.sha256&&latest.accountKey==item.accountKey&&latest.length==item.length){
                    "Registered model location changed"
                }
                check(NexusCloudOperations.inspectSelected(context,exact)==NexusCloudOperations.Remote(remote.account,
                    remote.fsId,remote.path,remote.length,remote.md5)){"Model revision changed"}
                return result
            }
        }
        val motion=motionUri?.let{motionBytes(context,it,signal)}
        NexusGltfPackageSources.load(context,uri,title,motion,signal)?.let{return it}
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){
            return NexusGltfLocalSources.load(context,uri,chosenTree,motion,signal){c,u,limit,expected,md5->
                NexusModelInput.bytes(c,u,limit,expected,md5,signal)
            }
        }
        val selected=FgTeraboxDocumentsProvider.scopedFile(uri)
        val root=selected.path.substringBeforeLast('/',"").ifEmpty{"/"}
        val model=selected.path.substringAfterLast('/')
        val pins=linkedMapOf<String,NexusCloudOperations.Remote>()
        val revisions=linkedMapOf<String,com.openlocal.office.core.FgCloudRevision.Selection>()
        val client=com.openlocal.office.core.FgTeraboxClient.forScope(context,selected.scope)
        val resources=hashMapOf<String,ByteArray>()
        var retained=motion?.size?:0
        val limit=NexusGltfWorkspace.conversionLimit(context)
        require(limit>retained){"Model conversion workspace unavailable"}
        fun fetch(path:String,expected:Long=-1,dependency:Boolean=false):ByteArray{
            signal?.throwIfCanceled();checkCancelled()
            resources[path]?.let{return it}
            val pin=if(dependency)NexusCloudOperations.inspect(context,selected.scope,path)
                else NexusCloudOperations.inspectSelected(context,uri)
            require(expected<0||pin.bytes==expected){"Selected model extent changed"}
            require(!dependency||pin.md5.matches(Regex("[0-9a-f]{32}"))){"Model dependency has no stable checksum"}
            require(pin.bytes<=limit-retained&&512L*(pins.size+1L)<=NexusGltfWorkspace.heapRoom()/8){"Model dependency workspace exceeded"}
            if(roster!=null){
                val row=NexusCloudOperations.exactFileDetails(client,selected.scope,path)
                val revision=com.openlocal.office.core.FgCloudRevision.Selection(path,pin.fsId,pin.bytes,
                    com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(com.openlocal.office.core.FgCloudRevision.number(row,"server_mtime",-1L)),pin.md5)
                revision.requireDetails(row)
                revisions[path]=revision
            }
            val source=if(dependency)FgTeraboxDocumentsProvider.uriForAccount(pin.account,pin.path,pin.bytes)else uri
            val actual=NexusModelInput.bytes(context,source,limit-retained,pin.bytes,pin.md5,signal)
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
            signal?.throwIfCanceled();checkCancelled()
            require(NexusCloudOperations.inspect(context,pin.account,pin.path)==pin){"Model or dependency changed during opening"}
        }
        if(roster!=null){
            for(revision in revisions.values)revision.requireDetails(NexusCloudOperations.exactFileDetails(client,selected.scope,revision.path))
            roster(revisions.values.toList())
        }
        return glb
    }
}
