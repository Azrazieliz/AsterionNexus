package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** Host-produced sample pages, distinct from native tensor/optimizer pages.
 * No document URI, caller path or path supplied by a sample crosses JNI. */
internal class NexusCreatorSpans(private val root: File, create: Boolean = true) {
    class StorageUnavailable : IllegalArgumentException(
        "The approved learning storage limit exceeds available private storage. Free space to resume this exact job, or review a separate smaller run."
    )
    internal data class ParentCapacity(val job:String,val checkpoint:String,val spans:Map<String,Long>)
    companion object {
        // Historical approvals use exactly this value. It is not the native
        // storage envelope and must never be substituted for a signed grant.
        const val MAX_BYTES = 128L * 1024 * 1024
        const val LEGACY_BYTES = MAX_BYTES
        const val MIN_BYTES = 4L shl 20
        const val STORAGE_LIMIT = 9_007_199_254_740_991L // largest exact JSON integer
        const val SCHEMA = "asterion.initial-native-acquisition/2"
        private const val PAGE = NexusJournalWire.SAMPLE

        fun range(value: Long): Long = value.also { require(it in MIN_BYTES..STORAGE_LIMIT) }
        fun scopeMaximum(scope: JSONObject): Long =
            NexusCorpusProtocol.integer(scope, "maximumStorageBytes", MIN_BYTES, STORAGE_LIMIT)
        fun maximum(request: JSONObject): Long {
            require(request.getString("schema") == SCHEMA)
            return scopeMaximum(request.getJSONObject("authority"))
        }
        /** Only the old in-process V1 container may omit a storage field.
         * Every signed V2 request carries its immutable numerical allowance. */
        fun approvedMaximum(request: JSONObject): Long {
            if (request.getString("schema") == SCHEMA) return maximum(request)
            require(request.getString("schema") == "asterion.initial-native-acquisition/1")
            val authority = request.getJSONObject("authority")
            return if (authority.has("maximumStorageBytes")) scopeMaximum(authority) else LEGACY_BYTES
        }
        fun fromMiB(text: String): Long? = text.toLongOrNull()?.takeIf {
            text.isNotEmpty() && text.all { c -> c in '0'..'9' } && it in 4L..(STORAGE_LIMIT shr 20)
        }?.let { it * (1L shl 20) }
        fun label(bytes: Long): String = if (bytes % (1L shl 20) == 0L) "${bytes / (1L shl 20)} MiB" else "$bytes bytes"

        /** Sizing-only credit from the exact selected signed predecessor's
         * actual numerical roster. Native still authenticates that parent,
         * links/copies bytes under its own grant and verifies their digests.
         * No unverified external path or nominal parameter count grants disk. */
        private fun potentialParentCredit(base:File,job:String,parent:ParentCapacity?,signal:android.os.CancellationSignal?,needed:Long=Long.MAX_VALUE):Long{
            if(parent==null||parent.job==job||needed==0L)return 0L
            require(NexusCorpusProtocol.uuid.matches(parent.job)&&NexusCorpusProtocol.sha.matches(parent.checkpoint))
            val source=File(base,"nexus-creator-components/${parent.job}/spans")
            val destination=File(base,"nexus-creator-components/$job/spans")
            require(source.canonicalFile==source&&destination.canonicalFile==destination)
            if(!source.isDirectory)return 0L
            val device=android.system.Os.stat(base.path).st_dev
            var total=0L
            for((digest,bytes) in parent.spans){
                signal?.throwIfCanceled();require(NexusCorpusProtocol.sha.matches(digest)&&bytes>0L)
                val name="acquisition-span-$digest";val original=File(source,name);val target=File(destination,name)
                // A retained child span is already counted by occupied().
                if(Files.exists(target.toPath(),LinkOption.NOFOLLOW_LINKS))continue
                if(!Files.exists(original.toPath(),LinkOption.NOFOLLOW_LINKS))continue
                val stat=android.system.Os.lstat(original.path)
                if(!android.system.OsConstants.S_ISREG(stat.st_mode)||stat.st_size!=bytes||stat.st_dev!=device||(stat.st_mode and 0x92)!=0)continue
                total=Math.addExact(total,bytes)
                if(total>=needed)break
            }
            return total
        }
        internal fun successorMaximum(base:File,job:String,physical:Long,parent:ParentCapacity?,signal:android.os.CancellationSignal):Long{
            val credit=potentialParentCredit(base,job,parent,signal)
            return range(NexusInheritedStorageBudget.maximum(physical,credit,STORAGE_LIMIT))
        }
        /** Current free space admits work; it never changes the approved cap.
         * Already retained spans count towards the same job's fixed grant so
         * reopening a partially completed job does not require a second copy. */
        fun admit(base: File, job: String, maximum: Long, signal:android.os.CancellationSignal?=null,parent:ParentCapacity?=null) {
            capacity(base,job,maximum,signal,parent){_,_->false}
        }

        /** During review only, permit a potential exact portable restore to
         * reach native authentication. A portable selection is not storage
         * authority. The separate exact internal parent is sizing evidence
         * only; native authenticates its bytes before adoption and writes. */
        fun review(c:android.content.Context,profile:String,job:String,maximum:Long,signal:android.os.CancellationSignal,parent:ParentCapacity?=null){
            capacity(c.noBackupFilesDir.canonicalFile,job,maximum,signal,parent){retained,missing->
                NexusPortableLearning.potentialOverlap(c,profile,retained,missing,signal)
            }
        }

        internal fun shortfall(maximum:Long,occupied:Long,free:Long):Long{
            range(maximum)
            if(occupied !in 0L..maximum||free<0L)throw StorageUnavailable()
            return NexusInheritedStorageBudget.shortfall(maximum,occupied,free)
        }

        /** A previously signed frame can be reinspected without promising
         * disk for future writes. Never ignore excess retained data or an
         * invalid span store on this path. */
        fun verifyRetained(base:File,job:String,maximum:Long,signal:android.os.CancellationSignal?=null){
            occupied(base,job,maximum,signal)
        }

        private fun occupied(base:File,job:String,maximum:Long,signal:android.os.CancellationSignal?):Pair<File,Long>{
            range(maximum)
            require(NexusCorpusProtocol.uuid.matches(job) && base.canonicalFile == base && base.isDirectory)
            val retained = File(base, "nexus-creator-components/$job/spans")
            require(retained.canonicalFile == retained)
            var occupied = 0L
            var files = 0L
            val entryLimit=maxOf(100_000L,maximum shr 16)
            if (retained.exists()) {
                require(Files.isDirectory(retained.toPath(), LinkOption.NOFOLLOW_LINKS))
                Files.newDirectoryStream(retained.toPath()).use { entries ->
                    for (entry in entries) {
                        signal?.throwIfCanceled()
                        require(++files <= entryLimit) { "The retained learning directory exceeds the native file index limit" }
                        require(Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS))
                        occupied = Math.addExact(occupied, Files.size(entry))
                    }
                }
            }
            if(occupied>maximum)throw StorageUnavailable()
            signal?.throwIfCanceled()
            return retained to occupied
        }

        private fun capacity(base:File,job:String,maximum:Long,signal:android.os.CancellationSignal?,parent:ParentCapacity?,
                             pending:(File,Long)->Boolean){
            val (retained,occupied)=occupied(base,job,maximum,signal)
            val free=NexusPhoneBudget.spendable(base)
            val deficit=shortfall(maximum,occupied,free)
            val credit=if(deficit==0L)0L else potentialParentCredit(base,job,parent,signal,deficit)
            val missing=NexusInheritedStorageBudget.shortfall(maximum,occupied,free,credit)
            if(missing>0&&(free<MIN_BYTES||!pending(retained,missing)))throw StorageUnavailable()
        }

        /** Filesystem measurements for the selected journal only. Hard
         * links and filesystem compression can affect actual freed capacity. */
        fun allocation(base:File,job:String,signal:android.os.CancellationSignal):String {
            require(NexusCorpusProtocol.uuid.matches(job)&&base.canonicalFile==base)
            val root=File(base,"nexus-creator-components/$job/spans")
            require(root.canonicalFile==root&&Files.isDirectory(root.toPath(),LinkOption.NOFOLLOW_LINKS))
            var pages=0L
            var length=0L
            var allocated=0L
            Files.newDirectoryStream(root.toPath(),"acquisition-span-*").use { entries ->
                for(entry in entries){
                    signal.throwIfCanceled()
                    val stat=android.system.Os.lstat(entry.toString())
                    require(android.system.OsConstants.S_ISREG(stat.st_mode)&&stat.st_blocks>=0&&stat.st_size>=0)
                    pages++
                    length=Math.addExact(length,stat.st_size)
                    allocated=Math.addExact(allocated,Math.multiplyExact(stat.st_blocks,512L))
                }
            }
            return "$pages retained tensor spans · $length logical bytes · $allocated bytes in reported disk blocks. Includes overlapping generations. Excludes signed editions, samples, metadata and scratch."
        }

        /** Only the caller's verified native observation names a sample.
         * No directory creation, discovery, tensor read or provider access. */
        fun observed(base: File, job: String, sha: String): ByteArray {
            require(NexusCorpusProtocol.uuid.matches(job))
            val folder = File(base.canonicalFile, "nexus-creator-components/$job/spans")
            val spans = NexusCreatorSpans(folder, create = false)
            val extent = spans.path(sha).length()
            require(extent in 1..PAGE.toLong())
            return checkNotNull(spans.verify(sha,extent.toInt(),true){})
        }
    }
    private val p = NexusCorpusProtocol
    init {
        require(root.canonicalFile == root && (root.isDirectory || (create && root.mkdir())))
    }

    private fun path(sha: String): File {
        require(p.sha.matches(sha))
        return File(root, "sample-" + sha + ".json").also { require(it.canonicalFile == it) }
    }
    /** Ordinary resume needs only an authenticated digest. Materialize a
     * single page solely for the explicit mesh observation reader. */
    private fun verify(sha:String,size:Int,collect:Boolean=false,check:()->Unit):ByteArray?{
        val page=path(sha)
        require(size in 1..PAGE && Files.isRegularFile(page.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            page.length()==size.toLong())
        if(collect)NexusJournalWire.admit(size,PAGE)
        val digest=MessageDigest.getInstance("SHA-256")
        val bytes=ByteArray(if(collect)size else minOf(size,64 shl 10))
        DataInputStream(page.inputStream()).use{input->
            var used=0
            while(used<size){
                check()
                val offset=if(collect)used else 0
                val count=minOf(64 shl 10,size-used)
                input.readFully(bytes,offset,count)
                digest.update(bytes,offset,count)
                used+=count
            }
            require(input.read()==-1)
        }
        check()
        require(p.hex(digest.digest())==sha){"A retained original sample page changed"}
        return if(collect)bytes else null
    }

    private fun retain(source:JSONObject,row:JSONObject,pin:NexusSymbolicRequest.Sample,check:()->Unit){
        val dest=path(pin.sha)
        val directory=checkNotNull(root.parentFile)
        // The exact draft lease protects this job-local private scratch
        // name. No uncommitted file is ever accepted as signed evidence.
        val tmp=File(directory,"staging-"+p.digest(root.path)+"-"+pin.sha+".pending")
        require(tmp.canonicalFile==tmp)
        check()
        if(Files.exists(tmp.toPath(),LinkOption.NOFOLLOW_LINKS)){
            require(Files.isRegularFile(tmp.toPath(),LinkOption.NOFOLLOW_LINKS))
            Files.delete(tmp.toPath())
        }
        if(!Files.exists(dest.toPath(),LinkOption.NOFOLLOW_LINKS)){
            val channel=FileChannel.open(tmp.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)
            try{
                channel.use{file->
                    val sink=NexusJournalWire.Pending(Channels.newOutputStream(file),pin.bytes.toLong(),
                        {NexusPhoneBudget.spendable(directory)},check)
                    val emitted=NexusSymbolicRequest.sample(source,row,pin.bytes.toLong(),sink,check)
                    require(emitted==pin){"The approved observation changed while it was staged"}
                    sink.finish()
                    file.force(true)
                }
                check()
                // Link rather than overwrite if a prior exact page survived.
                try{Files.createLink(dest.toPath(),tmp.toPath())}
                catch(_:java.nio.file.FileAlreadyExistsException){/* verify below */}
            }finally{Files.deleteIfExists(tmp.toPath())}
        }
        verify(pin.sha,pin.bytes,check=check)
    }

    /** Order is the stage sampler's authority, even for duplicate data. */
    fun stage(source: JSONObject, check: () -> Unit): JSONObject {
        require(source.getString("schema") == "asterion.initial-native-acquisition/1")
        val rows = source.getJSONArray("samples")
        require(rows.length() in 1..4096)
        val maximum = approvedMaximum(source)
        var budget = maximum
        val manifest = JSONArray()
        for (i in 0 until rows.length()) {
            check()
            val sample = rows.getJSONObject(i)
            val pin=NexusSymbolicRequest.sample(source,sample,budget,check=check)
            budget-=pin.bytes
            retain(source,sample,pin,check)
            manifest.put(JSONObject().put("stage", sample.getString("stage")).put("evidence", sample.getJSONArray("evidence"))
                .put("sampleSha256",pin.sha).put("sampleBytes",pin.bytes))
        }
        val authority = p.copy(source.getJSONObject("authority")).put("maximumStorageBytes", maximum)
        return JSONObject().put("schema", SCHEMA).put("job", source.getString("job"))
            .put("profile", source.getString("profile")).put("authority", authority)
            .put("proposal", source.getJSONObject("proposal")).put("samples", manifest)
    }

    fun recheck(request: JSONObject,check:()->Unit={}) {
        val storage = maximum(request)
        val rows = request.getJSONArray("samples")
        require(rows.length() in 1..4096)
        var budget = storage
        for (i in 0 until rows.length()) {
            val ref = rows.getJSONObject(i)
            check()
            require(ref.keys().asSequence().toSet()==setOf("stage","evidence","sampleBytes","sampleSha256"))
            val size=NexusNativeTaskOptions.positiveInteger(ref,"sampleBytes")
            require(size<=PAGE&&size<=budget)
            budget-=size
            verify(ref.getString("sampleSha256"),size.toInt(),check=check)
        }
    }
}
