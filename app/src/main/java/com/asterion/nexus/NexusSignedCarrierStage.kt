package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest

/** Private temporary copy of the exact SAF selection, not an installed
 * Knowledge edition or owner grant. Its independently approved receiver
 * still decides whether any contained task can run. */
internal class NexusSignedCarrierStage private constructor(private val stage:File,private val lease:NexusPortableStage.Lease,
                                                           private val cloudScope:String?,private val carrier:JSONObject) : Closeable {
    fun descriptor()=NexusCorpusProtocol.copy(carrier)
    fun file():File {
        check(stage.canonicalFile==stage&&stage.isFile&&stage.length()==carrier.getLong("bytes"))
        return stage
    }
    /** The verified private snapshot remains exact; it does not turn a
     * changed or revoked TeraBox account into permission for a later Run. */
    fun requireCurrent(c:Context){
        file()
        cloudScope?.let{require(FgTeraboxClient.scopeActive(c,it)){"The selected TeraBox access changed."}}
    }
    override fun close(){lease.close()}

    companion object{
        private val p=NexusCorpusProtocol
        private data class Original(val uri:Uri,val scope:String?=null,val extent:Long?=null,val md5:String?=null)

        private fun original(c:Context,uri:Uri):Original{
            require(uri.scheme=="content")
            if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return Original(uri)
            val observed=NexusPlaybackHistory.bind(c,NexusFileOpen.PlaybackItem(
                uri,NexusAsterionPackage.MIME,"Knowledge task",uri.toString()),null)
                ?:error("Reopen that exact original in TeraBox.")
            val exact=NexusPlaybackHistory.boundCloudUri(uri,observed)
            val scoped=FgTeraboxDocumentsProvider.scopedFile(exact)
            val qualified=checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(exact))
            require(qualified.size==scoped.size&&scoped.size>0)
            return Original(exact,scoped.scope,scoped.size,qualified.md5)
        }

        fun stage(c:Context,uri:Uri,receiver:NexusPrivateReviewSource.Binding,expectedProfile:String,
                  signal:CancellationSignal):NexusSignedCarrierStage=
            stage(c,uri,receiver,setOf(expectedProfile),signal)

        fun stage(c:Context,uri:Uri,receiver:NexusPrivateReviewSource.Binding,profiles:Set<String>,
                  signal:CancellationSignal):NexusSignedCarrierStage=NexusPhoneBudget.exclusive(c,signal){
            require(profiles.isNotEmpty()&&profiles.all{it.matches(Regex("K0[1-6]"))})
            val admission=NexusIntegratedExecutables.retained(c,receiver).also{require(!it.candidate)}.admission
            val read=NexusNativeTaskOptions.positiveInteger(admission.resources,"read_bytes")
            val scratch=c.cacheDir.canonicalFile
            val maximum=minOf(read,admission.maximumStoreBytes,NexusPhoneBudget.spendable(scratch))
            require(maximum>0){"Not enough private space to check the selected task."}
            signal.throwIfCanceled()
            val selected=original(c,uri)
            selected.extent?.let{require(it in 1..maximum){"The selected Knowledge exceeds its receiver’s read allowance."}}
            val lease=NexusPortableStage.open(scratch,signal::throwIfCanceled)
            val local=File(lease.directory,"selected.asterion")
            val md5=selected.md5?.let{MessageDigest.getInstance("MD5")}
            try{
                require(local.canonicalFile==local&&local.createNewFile())
                val copied=local.outputStream().use{output->
                    val snapshot=requireNotNull(c.contentResolver.openAssetFileDescriptor(selected.uri,"r",signal)){
                        "Can’t open the selected Knowledge file."
                    }.use{descriptor->
                        descriptor.createInputStream().use{input->
                            signal.setOnCancelListener{runCatching{input.close()}}
                            try{
                                val checked=md5?.let{DigestInputStream(input,it)}?:input
                                NexusIdentificationOriginal.copy(checked,output,selected.extent?:maximum,signal::throwIfCanceled){at,count->
                                    if(at%(4L shl 20)<count)
                                        require(NexusPhoneBudget.spendable(scratch)>=count){"Not enough private space for the task."}
                                }
                            }finally{signal.setOnCancelListener(null)}
                        }
                    }
                    signal.throwIfCanceled()
                    output.fd.sync()
                    snapshot
                }
                require(copied.size>0&&local.length()==copied.size&&(selected.extent==null||copied.size==selected.extent))
                if(md5!=null)require(p.hex(md5.digest())==selected.md5){"The selected TeraBox original changed."}
                if(selected.scope!=null)require(original(c,selected.uri)==selected){"The selected TeraBox revision changed."}
                val sha=p.hex(copied.digest)
                val pin=probe(c,local,sha,copied.size,admission,profiles,signal)
                signal.throwIfCanceled()
                NexusSignedCarrierStage(local,lease,selected.scope,pin)
            }catch(problem:Throwable){
                try{lease.close()}catch(cleanup:Throwable){problem.addSuppressed(cleanup)}
                throw problem
            }
        }

        private fun probe(c:Context,local:File,sha:String,extent:Long,admission:NexusNativeTaskOptions.Admission,
                          profiles:Set<String>,signal:CancellationSignal):JSONObject=
            open(c,local,admission,signal,null,null){native->
                val info=JSONObject(native.request("""{"method":"capabilities"}"""))
                val profile=info.getString("profile")
                require(info.getString("protocol")=="asterion.native/1"&&info.getString("authority")=="Authorized"&&profile in profiles&&
                    info.get("compute")==false&&info.get("edit")==false&&info.get("tasks")==false){
                    "The selected file is not Knowledge signed by a publisher this edition trusts."
                }
                val revision=info.getString("revision")
                val namespace=info.getString("namespace")
                require(p.sha.matches(revision)&&p.uuid.matches(namespace))
                val q=JSONObject().put("method","verifyClosure").put("namespace",namespace).put("revision",revision)
                    .put("history",false).put("includeOptional",false).put("maximumClosureBytes",admission.maximumStoreBytes)
                val verified=JSONObject(native.request(q.toString()))
                val report=verified.getJSONObject("report")
                require(verified.getBoolean("complete")&&report.getString("authority")=="authorized-for-observation"&&
                    report.getString("namespace")==namespace&&report.getString("revision")==revision&&
                    report.getString("profile")==profile&&report.getLong("physicalBytes")==extent&&
                    report.getLong("committedBytes")==extent&&report.getLong("ignoredTailBytes")==0L&&
                    !report.getBoolean("retainedLogicalRevision")&&!report.getBoolean("mechanismsExecuted")){
                    "The selected Knowledge does not have a complete exact signed revision."
                }
                val manifest=report.getString("signedManifestChunk")
                require(p.sha.matches(manifest))
                JSONObject().put("path",local.canonicalPath).put("profile",profile).put("namespace",namespace)
                    .put("revision",revision).put("sha256",sha).put("bytes",extent).put("manifestChunk",manifest)
            }

        fun <T> open(c:Context,path:File,admission:NexusNativeTaskOptions.Admission,signal:CancellationSignal,
                     revision:String?,sha:String?,block:(NativePackage)->T):T{
            signal.throwIfCanceled()
            require((revision==null)==(sha==null))
            NexusNativeHost.initialize(c)
            val options=p.copy(admission.trust).put("compute",false).put("edit",false)
            if(revision!=null)options.put("revision",revision).put("preservedBaselineSha256",sha)
            NexusNativeTaskOptions.applyOpeningGrant(options,admission)
            NexusResidentBudget.requireInspection(c,options)
            return NativePackage.openEmbedded(path,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                signal.setOnCancelListener(native::cancel)
                try{signal.throwIfCanceled();block(native)}finally{signal.setOnCancelListener(null)}
            }
        }
    }
}
