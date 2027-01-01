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

/** Exact task carrier: a leased SAF snapshot or an unchanged app-private
 * Knowledge head. Neither is a grant; the receiver still verifies the task. */
internal class NexusSignedCarrierStage private constructor(private val stage:File,private val lease:NexusPortableStage.Lease?,
                                                           private val cloudScope:String?,private val carrier:JSONObject,
                                                           private val retained:RetainedChoice?=null) : Closeable {
    data class RetainedChoice(val pin:NexusPrivateReviewSource.Binding,val manifest:String,val project:String,val label:String){
        internal fun checkCarrier(carrier:JSONObject){
            require(carrier.get("namespace")==pin.namespace&&carrier.get("revision")==pin.revision&&
                carrier.get("sha256")==pin.sha&&carrier.get("profile")==pin.profile&&
                carrier.getLong("bytes")==pin.bytes&&carrier.get("manifestChunk")==manifest){
                "The saved Knowledge does not match the exact signed revision."
            }
        }
    }
    data class RetainedList(val rows:List<RetainedChoice>,val unavailable:Int)
    fun descriptor()=NexusCorpusProtocol.copy(carrier)
    fun file():File {
        check(stage.canonicalFile==stage&&stage.isFile&&stage.length()==carrier.getLong("bytes"))
        return stage
    }
    /** The verified private snapshot remains exact; it does not turn a
     * changed or revoked TeraBox account into permission for a later Run. */
    fun requireCurrent(c:Context){
        val current=file()
        cloudScope?.let{require(FgTeraboxClient.scopeActive(c,it)){"The selected TeraBox access changed."}}
        retained?.let{require(retainedFile(c,it)==current){"The saved Knowledge changed."}}
    }
    override fun close(){lease?.close()}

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
                  signal:CancellationSignal):NexusSignedCarrierStage=
            stageWithAdmission(c,uri,NexusIntegratedExecutables.retained(c,receiver).also{require(!it.candidate)}.admission,profiles,signal)

        /** External Knowledge import uses explicit public publisher authority,
         * never an imported package's self-declared trust or an E09 result. */
        fun stageWithAdmission(c:Context,uri:Uri,admission:NexusNativeTaskOptions.Admission,profiles:Set<String>,
                               signal:CancellationSignal):NexusSignedCarrierStage=NexusPhoneBudget.exclusive(c,signal){
            require(profiles.isNotEmpty()&&profiles.all{it.matches(Regex("K0[1-6]"))})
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

        fun choices(c:Context,project:String,profiles:Set<String>,signal:CancellationSignal):RetainedList{
            var unavailable=0
            fun choice(row:JSONObject,first:Boolean):RetainedChoice?{
                signal.throwIfCanceled()
                if(row.optBoolean("incomplete")){unavailable++;return null}
                val scope=row.optString("project")
                if(row.optString("profile") !in profiles||(scope.isNotEmpty()&&scope!=project))return null
                val manifest=row.optString("manifestChunk")
                if(!p.sha.matches(manifest)){unavailable++;return null}
                return try{
                    val pin=if(first)NexusFirstFiles.binding(row)else NexusKnowledgeFiles.binding(row)
                    val label=if(first)pin.profile+" First edition" else NexusVisualKnowledge.label(row)
                    RetainedChoice(pin,manifest,scope,label)
                }catch(_:org.json.JSONException){unavailable++;null}
                catch(_:IllegalArgumentException){unavailable++;null}
            }
            // The two local stores are independent. If one volume or
            // damaged parent is unreadable, keep exact eligible rows from
            // the other store instead of making the whole generator blank.
            fun scan(read:()->List<RetainedChoice>):List<RetainedChoice>{
                signal.throwIfCanceled()
                return try{read()}
                catch(stop:android.os.OperationCanceledException){throw stop}
                catch(stop:kotlinx.coroutines.CancellationException){throw stop}
                catch(stop:java.io.InterruptedIOException){throw stop}
                catch(_:Exception){signal.throwIfCanceled();unavailable++;emptyList()}
            }
            val saved=scan{NexusKnowledgeFiles.entries(c,signal){unavailable++}.mapNotNull{choice(it,false)}}
            val issued=scan{NexusFirstFiles.entries(c).mapNotNull{choice(it,true)}}
            signal.throwIfCanceled()
            return RetainedList((saved+issued).distinctBy{it.pin}
                .sortedWith(compareBy({it.label},{it.pin.namespace},{it.pin.revision})),unavailable)
        }

        private fun retainedFile(c:Context,choice:RetainedChoice):File{
            val pin=choice.pin
            val row=if(pin.kind=="first")NexusFirstFiles.receipt(c,pin.key).also{
                require(NexusFirstFiles.binding(it)==pin)
            }else NexusKnowledgeFiles.metadata(c,pin).also{
                require(NexusKnowledgeFiles.requireStudySelection(c,it)==pin)
            }
            require(row.getString("manifestChunk")==choice.manifest&&row.optString("project")==choice.project){
                "The saved Knowledge changed. Choose it again."
            }
            return NexusPrivateReviewSource.file(c,pin)
        }

        fun fromRetained(c:Context,choice:RetainedChoice,receiver:NexusPrivateReviewSource.Binding,project:String,
                         profiles:Set<String>,signal:CancellationSignal):NexusSignedCarrierStage=NexusPhoneBudget.exclusive(c,signal){
            val pin=choice.pin
            require(pin.profile in profiles&&(choice.project.isEmpty()||choice.project==project)){"Choose Knowledge for this tool and project."}
            val admission=NexusIntegratedExecutables.retained(c,receiver).also{require(!it.candidate)}.admission
            val read=NexusNativeTaskOptions.positiveInteger(admission.resources,"read_bytes")
            require(pin.bytes in 1..minOf(read,admission.maximumStoreBytes)){"The selected Knowledge exceeds its receiver’s read allowance."}
            val local=retainedFile(c,choice)
            signal.throwIfCanceled()
            require(NexusOriginalStore.matches(local,pin.bytes,pin.sha){signal.throwIfCanceled()}){
                "The saved Knowledge no longer matches its recorded bytes."
            }
            val descriptor=probe(c,local,pin.sha,pin.bytes,admission,profiles,signal)
            choice.checkCarrier(descriptor)
            signal.throwIfCanceled()
            NexusSignedCarrierStage(local,null,null,descriptor,choice).also{it.requireCurrent(c)}
        }

        /** The built-in source compiler runs only through the app-private
         * signed writer. This is not a general file:// import or a trust
         * shortcut. Reopen and verify the actual local signed candidate by
         * the same carrier probe used for external Knowledge. */
        fun bundledMethodology(c:Context,local:File,admission:NexusNativeTaskOptions.Admission,
                               signal:CancellationSignal):NexusSignedCarrierStage{
            val directory=File(c.noBackupFilesDir.canonicalFile,"nexus-owner-methodology-stage")
            require(directory.canonicalFile==directory&&local.canonicalFile==local&&local.parentFile==directory&&local.isFile)
            val extent=local.length()
            require(extent>0&&extent<=admission.maximumStoreBytes&&extent<=admission.resources.getLong("read_bytes"))
            val digest=MessageDigest.getInstance("SHA-256")
            local.inputStream().buffered().use{input->
                val block=ByteArray(128*1024);var read=0L
                while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                    require(n>0&&n.toLong()<=extent-read);digest.update(block,0,n);read+=n}
                require(read==extent)
            }
            return NexusSignedCarrierStage(local,null,null,probe(c,local,p.hex(digest.digest()),extent,admission,setOf("K02"),signal))
        }

        private fun probe(c:Context,local:File,sha:String,extent:Long,admission:NexusNativeTaskOptions.Admission,
                          profiles:Set<String>,signal:CancellationSignal):JSONObject=
            open(c,local,admission,signal,null,null,methodology=profiles==setOf("K02")){native->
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
                     revision:String?,sha:String?,methodology:Boolean=false,block:(NativePackage)->T):T{
            signal.throwIfCanceled()
            require((revision==null)==(sha==null))
            NexusNativeHost.initialize(c)
            val options=p.copy(admission.trust).put("compute",false).put("edit",false)
            if(revision!=null)options.put("revision",revision).put("preservedBaselineSha256",sha)
            if(methodology)options.put("budget",NexusNativeTaskOptions.acquisitionBudget(admission))
            NexusNativeTaskOptions.applyOpeningGrant(options,admission)
            NexusResidentBudget.requireInspection(c,options)
            return NativePackage.openEmbedded(path,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                signal.setOnCancelListener(native::cancel)
                try{signal.throwIfCanceled();block(native)}finally{signal.setOnCancelListener(null)}
            }
        }
    }
}
