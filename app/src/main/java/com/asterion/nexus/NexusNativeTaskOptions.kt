package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID

/** Host-only options for genuine native durable actions and cooperation.
 * Neither a package nor an incoming Intent may provide host paths or grants.
 * Upstream still owns all mechanism admission, resource use and execution. */
internal object NexusNativeTaskOptions {
    private const val MIB=1024L*1024
    private val fields=setOf("work","memory_bytes","read_bytes","output_bytes","wall_nanos","cpu_nanos")
    // Exact upstream Resources/Policy defaults, not a CPU/backend selection.
    fun defaultResources()=JSONObject().put("work",1_000_000_000L)
        .put("memory_bytes",256*MIB).put("read_bytes",1024*MIB).put("output_bytes",256*MIB)
        .put("wall_nanos",3_600_000_000_000L).put("cpu_nanos",3_600_000_000_000L)

    data class Admission(val trust:JSONObject,val resources:JSONObject,val maximumStoreBytes:Long,
                         val maximumScratchStorageBytes:Long=maximumStoreBytes,
                         val maximumScratchWriteBytes:Long=maximumStoreBytes,
                         val accelerationQualifications:JSONObject?=null)
    /** New automatic acquisition jobs use current physical storage, not
     * the free-space snapshot from when the independent seed first existed.
     * The retained signed source/identity and all existing job grants remain
     * unchanged. Only calls constructing a fresh automatic plan use this. */
    fun refreshAutomaticStorage(context:Context,source:Admission):Admission{
        val store=NexusCreatorSpans.range(NexusPhoneBudget.spendable(context.filesDir))
        val resources=JSONObject(source.resources.toString())
        resources.put("read_bytes",Math.multiplyExact(store,4L)).put("work",Math.multiplyExact(store,256L))
            .put("output_bytes",minOf(store,resources.getLong("memory_bytes")))
        return source.copy(resources=resources,maximumStoreBytes=store,maximumScratchStorageBytes=store,maximumScratchWriteBytes=store)
    }
    data class ScratchGrant(val storageBytes:Long,val writeBytes:Long)

    /** Numerical scratch is private and disposable, not the corpus, a
     * permanent model copy, or the durable task journal. Reserve at least
     * three quarters of the spendable volume and all of the phone reserve
     * for ordinary Nexus/device activity and existing durable jobs. The
     * owner ceilings are never enlarged. */
    fun scratchGrant(admission:Admission,usableBytes:Long):ScratchGrant?{
        val storage=minOf(admission.maximumScratchStorageBytes,NexusPhoneBudget.spendableFrom(usableBytes)/4)
        val writes=admission.maximumScratchWriteBytes
        return if(storage>=2*MIB&&writes>=MIB)ScratchGrant(storage,writes) else null
    }

    /** Map the four shared resource dimensions to the native opening ABI.
     * Depth and branch ceilings are the actual upstream Limits defaults;
     * wall/cpu limits remain in the native durable task policy. */
    fun sessionBudget(admission:Admission)=readBudget(admission.resources)
    /** A signed numerical acquisition already charges every visited branch
     * against its exact work allowance. Counting the same operation against
     * the small inspection default would stop a full graph before its first
     * update regardless of real CPU, memory, or retained storage capacity.
     * Keep the work limit authoritative, and do not widen other openings. */
    fun acquisitionBudget(admission:Admission)=sessionBudget(admission).also{
        it.put("branches",it.getLong("work"))
    }
    internal fun readBudget(resources:JSONObject):JSONObject{
        val r=validateResources(resources)
        return JSONObject().put("work",r.getLong("work")).put("read_bytes",r.getLong("read_bytes"))
            .put("output_bytes",r.getLong("output_bytes")).put("memory_bytes",r.getLong("memory_bytes"))
            .put("depth",128).put("branches",100_000L)
    }
    fun parse(raw:String):Admission{
        val value=JSONObject(raw)
        require(value.keys().asSequence().all{it in setOf("trustedKeys","revokedKeys","minimumEpochs","resources","maximumStoreBytes",
            "maximumScratchStorageBytes","maximumScratchWriteBytes","accelerationQualifications")}){
            "Only public trust roots, finite native resource ceilings and separately signed acceleration evidence are accepted"
        }
        val trust=JSONObject()
        for(key in listOf("trustedKeys","revokedKeys","minimumEpochs"))if(value.has(key))trust.put(key,value.get(key))
        val checked=NexusNativeDocumentSession.validatedTrust(trust.toString())
        val resources=if(value.has("resources"))validateResources(value.getJSONObject("resources")) else defaultResources()
        val maximum=if(value.has("maximumStoreBytes"))
            positiveInteger(value,"maximumStoreBytes") else 16L*1024*MIB
        require(maximum>=MIB){"The native journal requires at least one MiB"}
        val scratchStorage=if(value.has("maximumScratchStorageBytes"))
            positiveInteger(value,"maximumScratchStorageBytes") else maximum
        val scratchWrites=if(value.has("maximumScratchWriteBytes"))
            positiveInteger(value,"maximumScratchWriteBytes") else maximum
        val qualifications=if(value.has("accelerationQualifications"))
            validatedQualifications(value.getJSONObject("accelerationQualifications"),checked) else null
        return Admission(checked,resources,maximum,scratchStorage,scratchWrites,qualifications)
    }

    /** Reject coercion of strings, fractional numbers and rounded out-of-range
     * numbers. The grant ABI uses integral JSON tokens, not floating points. */
    internal fun positiveInteger(j:JSONObject,key:String):Long{
        val value=j.get(key)
        val n=when(value){
            is Int->value.toLong()
            is Long->value
            is java.math.BigInteger->value.longValueExact()
            else->throw IllegalArgumentException("Expected an exact integer native resource: "+key)
        }
        require(n>0){"Invalid positive native resource: "+key}
        return n
    }

    fun checkedSessionBudget(requested:JSONObject,admission:Admission):JSONObject{
        val shared=setOf("work","read_bytes","output_bytes","memory_bytes")
        val expected=shared+setOf("depth","branches")
        require(requested.keys().asSequence().toSet()==expected){"Invalid native opening budget"}
        val limits=validateResources(admission.resources)
        return JSONObject().also{checked->expected.sorted().forEach{field->
            val n=positiveInteger(requested,field)
            if(field in shared)require(n<=limits.getLong(field)){"Opening budget exceeds owner grant: "+field}
            if(field=="depth")require(n<=0xffff_ffffL){"Native depth exceeds ABI range"}
            checked.put(field,n)
        }}
    }

    /** This checks the selected host envelope only. The upstream native
     * runtime verifies each signature, epoch, subject, device, topology,
     * validity interval and exact protected boundary before any reuse.
     * An evaluation plan is not a qualification receipt. */
    private fun validatedQualifications(configuration:JSONObject,trust:JSONObject):JSONObject{
        require(configuration.keys().asSequence().all{it in setOf("authorities","receipts","evaluationPlans")})
        val roots=trust.getJSONObject("trustedKeys")
        val allowed=configuration.getJSONArray("authorities")
        require(allowed.length() in 1..256)
        val authorities=LinkedHashSet<String>()
        for(i in 0 until allowed.length()){
            val issuer=allowed.get(i)
            require(issuer is String&&roots.has(issuer)&&authorities.add(issuer)){"Expected distinct approved evaluator namespaces"}
        }
        val revoked=trust.optJSONArray("revokedKeys")?:JSONArray()
        val denied=(0 until revoked.length()).map{revoked.getString(it).lowercase()}.toSet()
        fun envelopes(name:String,schema:String){
            val rows=configuration.getJSONArray(name)
            require(rows.length()<=4096)
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                require(row.keys().asSequence().toSet()==setOf("body","proof"))
                val body=row.getJSONObject("body")
                val proof=row.getJSONObject("proof")
                require(proof.keys().asSequence().toSet()==setOf("publicKey","signature"))
                val issuer=body.get("issuer")
                require(issuer is String&&issuer in authorities&&body.get("schema")==schema)
                val subject=body.getJSONObject("subject").get("namespace")
                require(subject is String&&subject.isNotBlank()&&subject!=issuer){"Qualification must be independently issued"}
                val key=proof.get("publicKey")
                val signature=proof.get("signature")
                require(key is String&&key.matches(Regex("[0-9a-fA-F]{64}"))&&
                    signature is String&&signature.matches(Regex("[0-9a-fA-F]{128}"))){"Expected signed evaluator envelope"}
                val approved=roots.getJSONArray(issuer)
                require(key.lowercase() !in denied&&(0 until approved.length()).any{
                    approved.getString(it).equals(key,ignoreCase=true)
                }){"Evaluator key is not currently approved"}
            }
        }
        envelopes("receipts","asterion.accelerator-qualification/1")
        if(configuration.has("evaluationPlans"))envelopes("evaluationPlans","asterion.accelerator-evaluation-plan/1")
        return JSONObject(configuration.toString())
    }

    /** Only the explicitly selected host grant may add this opening field. */
    fun applyOpeningGrant(options:JSONObject,admission:Admission){
        require(!options.has("accelerationQualifications")){"Acceleration evidence is owner-selected"}
        val budget=if(options.has("budget"))options.getJSONObject("budget") else sessionBudget(admission)
        options.put("budget",checkedSessionBudget(budget,admission))
        admission.accelerationQualifications?.let{
            options.put("accelerationQualifications",validatedQualifications(it,admission.trust))
        }
    }
    private fun validateResources(j:JSONObject):JSONObject{
        require(j.keys().asSequence().toSet()==fields){"Supply all six upstream task resource fields"}
        return JSONObject().also{result->fields.sorted().forEach{key->result.put(key,positiveInteger(j,key))}}
    }
    /** Project context changes the location of the existing native journal,
     * not the scheduler or authority. Keep the historical independent path
     * byte-for-byte unchanged; no legacy task is relabeled or moved. */
    internal fun journalRelativePath(revision:String,project:String?=null):String{
        require(revision.matches(Regex("[0-9a-f]{64}"))){"Exact inspected native revision required"}
        if(project==null)return "asterion-native-tasks/$revision/journal.sqlite"
        require(UUID.fromString(project).toString()==project){"Exact retained production project required"}
        return "asterion-native-project-tasks/$project/$revision/journal.sqlite"
    }
    internal fun journalCapacity(maximum:Long,existing:Long,usable:Long):Long{
        require(maximum>=MIB&&existing>=0L)
        // The retained footprint is already reflected in the free-space
        // report. Meter only growth and do not consume the phone reserve.
        // Clamp the increment before adding to avoid overflow on large
        // capacities or an invalid existing footprint.
        require(existing<=maximum){"The retained journal exceeds the owner grant"}
        val growth=minOf(maximum-existing,NexusPhoneBudget.spendableFrom(usable)/2)
        return (existing+growth).also{require(it>=MIB){"Insufficient admitted native journal storage"}}
    }
    fun durable(context:Context,revision:String,admission:Admission,project:String?=null,ordinaryRetention:Boolean=false):JSONObject{
        val base=context.noBackupFilesDir.canonicalFile
        val relative=journalRelativePath(revision,project)
        val path=File(base,if(ordinaryRetention)"ordinary-output-retention/$relative" else relative)
        val journal=path.canonicalFile
        val directory=checkNotNull(journal.parentFile)
        require(journal==path.absoluteFile&&directory.path.startsWith(base.path+File.separator)){"Invalid private journal path"}
        check(directory.isDirectory||directory.mkdirs()||directory.isDirectory){"Native task journal directory unavailable"}
        val resources=validateResources(admission.resources)
        // Retaining the same path allows exact native task recovery after
        // reopening the same signed revision. Never delete retained work to
        // satisfy a later resource request.
        val existing=listOf(journal,File(directory,"journal.sqlite-wal"),File(directory,"journal.sqlite-shm"),
            File(directory,"journal.sqlite-journal")).sumOf{it.length()}
        val store=journalCapacity(admission.maximumStoreBytes,existing,directory.usableSpace)
        val taskCapacity=maxOf(1L,store/1024)
        val recordCapacity=minOf(store,resources.getLong("memory_bytes")/8,Int.MAX_VALUE.toLong()-65536)
        val policy=JSONObject().put("max_tasks",taskCapacity).put("max_running",minOf(16L,taskCapacity))
            .put("queue_scan",128).put("max_dependencies",4096)
            .put("max_record_bytes",recordCapacity).put("max_store_bytes",store)
            .put("capacity",resources)
        return JSONObject().put("journal",journal.path).put("worker","nexus-"+UUID.randomUUID())
            .put("resources",resources).put("schedulerPolicy",policy)
            .put("taskGrant",true).put("executionAuthorized",true).apply{if(ordinaryRetention)put("directRetention",true)}
    }

    /** Hold exact selected dependency descriptors throughout native session
     * use. Native opens and verifies signed roots itself; no path supplied
     * by a computational package is used. */
    class DependencyPins private constructor(
        val bindings:JSONArray,private val descriptors:List<ParcelFileDescriptor>
    ):Closeable{
        override fun close(){
            var failure:IOException?=null
            for(fd in descriptors.asReversed())try{fd.close()}catch(e:IOException){
                if(failure==null)failure=e else failure.addSuppressed(e)
            }
            failure?.let{throw it}
        }
        companion object{
            fun open(context:Context,uris:List<Uri>,signal:CancellationSignal,retainedMethodology:Boolean=false):DependencyPins{
                require(uris.size<=256&&uris.distinct().size==uris.size){"Select distinct compatible Knowledge or Executable files"}
                val descriptors=ArrayList<ParcelFileDescriptor>()
                val bindings=JSONArray()
                try{
                    for(uri in uris){
                        signal.throwIfCanceled()
                        require(uri.scheme=="content"){"A granted Android file URI is required"}
                        if(retainedMethodology&&uri.authority==context.packageName+".native-review"){
                            val pin=NexusPrivateReviewSource.parse(context,uri)
                            require(pin.kind in setOf("integrated","knowledge"))
                            val original=NexusPrivateReviewSource.file(context,pin)
                            require(original.isFile&&original.canonicalFile==original&&original.length()==pin.bytes)
                            // The native preserved reader verifies whole bytes
                            // and holds a physical read lock. Its path remains
                            // valid after Android closes a transient descriptor.
                            bindings.put(JSONObject().put("path",original.path).put("revision",pin.revision)
                                .put("preservedSha256",pin.sha))
                            continue
                        }
                        val fd=context.contentResolver.openFileDescriptor(uri,"r",signal)
                            ?:throw IOException("Selected dependency is unavailable")
                        descriptors.add(fd)
                        try{
                            val stat=Os.fstat(fd.fileDescriptor)
                            require(OsConstants.S_ISREG(stat.st_mode)&&stat.st_size>0){"A seekable native dependency is required"}
                            Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_CUR)
                        }catch(e:Exception){
                            throw IOException("The selected dependency provider cannot supply a seekable native file. No whole-file copy was made.",e)
                        }
                        bindings.put(JSONObject().put("path","/proc/self/fd/"+fd.fd))
                    }
                    return DependencyPins(bindings,descriptors)
                }catch(e:Throwable){
                    for(fd in descriptors.asReversed())try{fd.close()}catch(close:Throwable){e.addSuppressed(close)}
                    throw e
                }
            }
        }
    }
}
