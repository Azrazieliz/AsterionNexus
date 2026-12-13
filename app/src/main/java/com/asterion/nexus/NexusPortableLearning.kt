package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import android.util.Base64
import org.asterion.runtime.InitialAcquisition
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.DigestInputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec

/** Optional confidential transport of exact retained optimizer state. A capsule
 * cannot enroll its own source edition, key, permissions or acquisition data.
 * Selection is only consumed after a new, separately approved teaching job. */
internal object NexusPortableLearning {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.portable-learning-capsule/1"
    private const val MAX_STORAGE=NexusCreatorSpans.STORAGE_LIMIT
    private const val META=16 shl 10
    private data class Span(val sha:String,val native:String,val bytes:Long)
    private class Packet(val metadata:JSONObject,val request:ByteArray,val progress:ByteArray,
                         val approval:ByteArray?) {
        // Only parse an imported span roster *after* verifying both exact
        // hashes against the edition and both historical P-256 signatures.
        private var authenticated: List<Span>? = null
        val spans: List<Span> get() = checkNotNull(authenticated)
        fun bind(progressRow: JSONObject) {
            check(authenticated == null)
            authenticated = NexusPortableLearning.spans(progressRow)
        }
    }
    /** Native recovery inventories metadata and optimizer spans together. */
    private fun inventory(packet:Packet):Long = packet.spans.fold(
        packet.request.size.toLong()+packet.progress.size+(packet.approval?.size?:0)
    ){total,span->Math.addExact(total,span.bytes)}
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-portable-learning").also {
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun requireProfile(profile:String){require(profile.matches(Regex("E0[1-9]")))}
    private fun file(dir:File,name:String)=File(dir,name).also{require(it.canonicalFile==it)}
    private fun spanFile(dir:File,span:Span)=file(dir,"acquisition-span-${span.sha}")
    private fun fields(value:JSONObject,vararg names:String){require(value.keys().asSequence().toSet()==names.toSet())}
    private fun bounded(file:File,max:Int):ByteArray {
        require(Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))
        return file.inputStream().use { input ->
            val length=input.channel.size()
            require(length in 1..max.toLong())
            NexusJournalWire.admit(length.toInt(),max)
            val out=ByteArray(length.toInt());DataInputStream(input).readFully(out);require(input.read()==-1);out
        }
    }
    private fun bytes(input:DataInputStream,max:Int):ByteArray {
        val count=input.readInt();NexusJournalWire.admit(count,max)
        return ByteArray(count).also(input::readFully)
    }
    private fun write(out:DataOutputStream,raw:ByteArray){out.writeInt(raw.size);out.write(raw)}
    private fun persist(file:File,raw:ByteArray){FileOutputStream(file).use{it.write(raw);it.fd.sync()}}
    private fun sync(dir:File){
        val fd=android.system.Os.open(dir.path,android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
    }
    private fun base64(raw:ByteArray)=Base64.encodeToString(raw,Base64.NO_WRAP)
    private fun decode(text:String,limit:Int):ByteArray {
        require(text.length in 1..((limit+2)/3*4))
        return Base64.decode(text,Base64.NO_WRAP).also{require(it.size in 1..limit&&base64(it)==text)}
    }
    private fun digest(raw:ByteArray)=NexusGenesisInput.sha(raw)
    private fun hash(text:String)=NexusGenesisInput.hash(text)
    private fun rawHash(text:String):ByteArray=hash(text).chunked(2).map{it.toInt(16).toByte()}.toByteArray()
    private fun spans(progress:JSONObject):List<Span> {
        val rows=progress.getJSONObject("checkpoint").getJSONObject("parameters")
        require(rows.length()>0)
        val result=sortedMapOf<String,Span>();var total=0L
        for(name in rows.keys())for(slot in listOf("tensor","first","second")){
            val parts=rows.getJSONObject(name).getJSONObject(slot).getJSONArray("nativeSpans")
            require(parts.length()>0)
            for(i in 0 until parts.length()){
                val row=parts.getJSONObject(i);fields(row,"sha256","nativeDigest","bytes")
                val span=Span(hash(row.getString("sha256")),hash(row.getString("nativeDigest")),row.getLong("bytes"))
                require(span.bytes in 1..MAX_STORAGE)
                val old=result[span.sha]
                if(old==null){require(total<=MAX_STORAGE-span.bytes);total+=span.bytes;result[span.sha]=span}
                else require(old==span){"Conflicting native span descriptors"}
            }
        }
        return result.values.toList()
    }
    /** Bounded full hashing while copying. The native continuation also checks
     * f32/f64 values, exact tensor coverage, variance signs and learning clocks. */
    private fun transfer(input:InputStream,output:OutputStream?,span:Span,signal:CancellationSignal,whole:Boolean,
                         freshSpan:Boolean=false) {
        val raw=MessageDigest.getInstance("SHA-256");val native=NexusGenesisInput.nativeDigest(span.bytes)
        val buffer=ByteArray(65536);var left=span.bytes
        // This option is restricted to freshly truncated private files. In
        // particular the authenticated capsule stream always receives every byte.
        val sparse=if(freshSpan)(output as FileOutputStream).also{require(it.channel.size()==0L)}else null
        try{
            while(left>0){
                val n=minOf(left,buffer.size.toLong()).toInt()
                var filled=0
                while(filled<n){
                    signal.throwIfCanceled()
                    val step=input.read(buffer,filled,n-filled)
                    require(step>0){"Truncated portable optimizer span"}
                    filled+=step
                }
                raw.update(buffer,0,n);native.update(buffer,0,n)
                if(sparse==null)output?.write(buffer,0,n) else {
                    var offset=0
                    var start=0
                    while(offset+4096<=n){
                        var i=offset
                        while(i<offset+4096&&buffer[i]==0.toByte())i++
                        if(i==offset+4096){
                            if(offset>start)sparse.write(buffer,start,offset-start)
                            start=i
                            sparse.channel.position(span.bytes-left+i)
                        }
                        offset+=4096
                    }
                    if(n>start)sparse.write(buffer,start,n-start)
                }
                left-=n
            }
            if(sparse!=null)android.system.Os.ftruncate(sparse.fd,span.bytes)
            if(whole)require(input.read()==-1){"Optimizer span length changed"}
            require(p.hex(raw.digest())==span.sha&&p.hex(native.digest())==span.native){"Portable optimizer span digest differs"}
        }finally{buffer.fill(0)}
    }
    private fun validate(packet:Packet,current:NexusIntegratedExecutables.Revision,origin:JSONObject) {
        val row=packet.metadata;val pin=current.binding;val old=origin.getJSONArray("lineage").getJSONObject(0)
        fields(row,"schema","profile","namespace","sourceRevision","sourceSha256","requestSha256","checkpointSha256",
            "historicalSignerSha256","historicalJob","publicSpki","requestSignature","progressSignature","approvalAvailable")
        require(row.getString("schema")==SCHEMA&&row.getString("profile")==pin.profile&&
            row.getString("namespace")==pin.namespace&&row.getString("sourceRevision")==pin.revision&&
            row.getString("sourceSha256")==pin.sha){"Select the exact authenticated Executable edition before importing its learning checkpoint"}
        for(key in listOf("requestSha256","checkpointSha256"))require(row.getString(key)==old.getString(key))
        require(digest(packet.request)==old.getString("requestSha256")&&digest(packet.progress)==old.getString("checkpointSha256")&&
            row.getString("historicalSignerSha256")==old.getString("signerSha256"))
        val publicKey=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(row.getString("publicSpki"),512)))
        val verified=InitialAcquisition.verifyPortableJournal(packet.request,decode(row.getString("requestSignature"),128),
            packet.progress,decode(row.getString("progressSignature"),128),publicKey,rawHash(old.getString("signerSha256")))
        require(verified.size==2&&verified[0].contentEquals(packet.request)&&verified[1].contentEquals(packet.progress))
        val request=NexusJournalWire.decode(packet.request,NexusJournalWire.request)
        val progress=NexusJournalWire.decode(packet.progress,NexusJournalWire.progress)
        require(NexusCreatorSpans.scopeMaximum(progress)==NexusCreatorSpans.maximum(request))
        val job=request.getString("job");require(p.uuid.matches(job)&&job==row.getString("historicalJob")&&
            progress.getString("job")==job&&request.getString("profile")==pin.profile&&progress.getString("profile")==pin.profile&&
            progress.getBoolean("complete")&&progress.getString("requestSha256")==row.getString("requestSha256")&&
            progress.getString("signerSha256")==old.getString("signerSha256"))
        val count=checkNotNull(NexusGenesisInput.terminal(request,job,pin.profile))
        require(progress.getJSONObject("checkpoint").getLong("step")==count.toLong())
        require(row.getBoolean("approvalAvailable")==(packet.approval!=null))
        packet.approval?.let{require(digest(it)==old.getString("approvalBinding"))}
        packet.bind(progress)
        require(inventory(packet)<=MAX_STORAGE){"The exact optimizer checkpoint and signed metadata exceed the native recovery storage envelope"}
    }
    private fun readPacket(dir:File):Packet {
        val metadata=JSONObject(NexusGenesisInput.exact(bounded(file(dir,"capsule.json"),META),META))
        val request=bounded(file(dir,"request.json"),NexusJournalWire.request);val progress=bounded(file(dir,"progress.json"),NexusJournalWire.progress)
        val approval=if(metadata.getBoolean("approvalAvailable"))bounded(file(dir,"approval.json"),1 shl 20)else null
        return Packet(metadata,request,progress,approval)
    }
    private fun selection(c:Context,profile:String):JSONObject? {
        requireProfile(profile);val target=AtomicFile(file(root(c),"$profile.selection.json"))
        if(!target.baseFile.exists()&&!File(target.baseFile.path+".bak").exists())return null
        return target.openRead().use {
            require(it.channel.size() in 1..4096)
            JSONObject(NexusGenesisInput.exact(it.readBytes(),4096)).also{row->
                fields(row,"schema","profile","capsule","sourceRevision","sourceSha256")
                require(row.getString("schema")=="nexus.portable-learning-selection/1"&&row.getString("profile")==profile)
                hash(row.getString("capsule"));hash(row.getString("sourceRevision"));hash(row.getString("sourceSha256"))
            }
        }
    }
    fun selected(c:Context,profile:String):String?=selection(c,profile)?.let{"Exact optimizer checkpoint selected for ${it.getString("sourceRevision")}"}
    fun clearSelection(c:Context,profile:String){NexusIntegratedExecutables.learningLease(c,profile){
        AtomicFile(file(root(c),"$profile.selection.json")).delete();sync(root(c))
    }}
    fun exportCheckpoint(c:Context,profile:String,output:OutputStream,password:CharArray,signal:CancellationSignal) {
        NexusIntegratedExecutables.learningLease(c,profile){
            val current=checkNotNull(NexusIntegratedExecutables.current(c,profile,signal)){"No authenticated acquired edition"}
            val origin=NexusLearningRecovery.origin(c,current,signal);val old=origin.getJSONArray("lineage").getJSONObject(0)
            val journal=checkNotNull(NexusIntegratedExecutables.operationalJournal(c,profile)){"The complete historical learning journal is unavailable"}
            require(!journal.optBoolean("weightsOnly")){"Weight-only restart has no historical optimizer state to export"}
            val source=checkNotNull(NexusCreatorTraining.fullTerminal(c,journal.getString("job"),profile,signal))
            require(source.requestSha==old.getString("requestSha256")&&source.checkpointSha==old.getString("checkpointSha256")&&
                source.signer==old.getString("signerSha256")){"Learning journal does not belong to this exact operational edition"}
            val material=source.portableJournal()
            val scope=journal.optString("visualScope").takeIf{it.isNotBlank()}?.toByteArray(Charsets.UTF_8)
                ?.takeIf{it.size<=(1 shl 20)&&digest(it)==old.getString("approvalBinding")}
            val metadata=JSONObject().put("schema",SCHEMA).put("profile",profile).put("namespace",current.binding.namespace)
                .put("sourceRevision",current.binding.revision).put("sourceSha256",current.binding.sha)
                .put("requestSha256",source.requestSha).put("checkpointSha256",source.checkpointSha)
                .put("historicalSignerSha256",source.signer).put("historicalJob",source.job)
                .put("publicSpki",base64(material.key.encoded)).put("requestSignature",base64(material.requestSignature))
                .put("progressSignature",base64(material.progressSignature)).put("approvalAvailable",scope!=null)
            val packet=Packet(metadata,material.request,material.progress,scope);validate(packet,current,origin)
            val meta=p.utf8(metadata.toString());require(meta.size<=META)
            NexusLearningCapsule.encrypt(output,password,signal){out->
                write(out,meta);write(out,packet.request);write(out,packet.progress)
                out.writeInt(scope?.size?:0);scope?.let(out::write);out.writeInt(packet.spans.size)
                for(span in packet.spans){
                    signal.throwIfCanceled();val path=spanFile(material.spans,span)
                    require(Files.isRegularFile(path.toPath(),LinkOption.NOFOLLOW_LINKS)&&path.length()==span.bytes)
                    out.write(span.sha.toByteArray(Charsets.US_ASCII));out.writeLong(span.bytes)
                    path.inputStream().use{transfer(it,out,span,signal,true)}
                }
            }
        }
    }
    // A hard link is only an immutable staging alias. The final job always
    // receives independent, fully verified numerical files from native restore.
    private fun link(source:File,dest:File):Boolean{
        if(!Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS))return false
        return try{
            android.system.Os.chmod(source.path,256) // owner read only
            Files.createLink(dest.toPath(),source.toPath())
            true
        }catch(_:android.system.ErrnoException){false}
        catch(_:java.io.IOException){false}
        catch(_:UnsupportedOperationException){false}
    }
    fun importCheckpoint(c:Context,profile:String,input:InputStream,password:CharArray,signal:CancellationSignal,importLimit:Long=8L shl 30):String =
        NexusIntegratedExecutables.learningLease(c,profile){
            val current=checkNotNull(NexusIntegratedExecutables.current(c,profile,signal)){"Import the authenticated Executable edition first"}
            val origin=NexusLearningRecovery.origin(c,current,signal);val base=root(c)
            val stage=Files.createTempDirectory(base.toPath(),"import-").toFile().canonicalFile
            try {
                val sha=MessageDigest.getInstance("SHA-256")
                val packet=NexusLearningCapsule.decrypt(DigestInputStream(input,sha),password,signal){source->
                    val metadata=JSONObject(NexusGenesisInput.exact(bytes(source,META),META))
                    val request=bytes(source,NexusJournalWire.request);val progress=bytes(source,NexusJournalWire.progress)
                    val n=source.readInt();require(n in 0..(1 shl 20))
                    val approval=if(n==0)null else ByteArray(n).also(source::readFully)
                    val packet=Packet(metadata,request,progress,approval);validate(packet,current,origin)
                    require(source.readInt()==packet.spans.size)
                    val extent=inventory(packet)
                    require(extent<=NexusCreatorSpans.range(importLimit)){"Checkpoint exceeds the approved import size"}
                    val prior=selection(c,profile)?.takeIf{it.getString("sourceSha256")==current.binding.sha&&
                        it.getString("sourceRevision")==current.binding.revision}?.let{file(base,it.getString("capsule"))}
                    require(NexusPhoneBudget.spendable(base)>extent-packet.spans.sumOf{it.bytes}+META){"Insufficient private storage for the optimizer checkpoint"}
                    persist(file(stage,"capsule.json"),p.utf8(metadata.toString()));persist(file(stage,"request.json"),request)
                    persist(file(stage,"progress.json"),progress);approval?.let{persist(file(stage,"approval.json"),it)}
                    for(span in packet.spans){
                        signal.throwIfCanceled();val name=ByteArray(64).also(source::readFully).toString(Charsets.US_ASCII)
                        require(name==span.sha&&source.readLong()==span.bytes){"Portable checkpoint span roster differs"}
                        val dst=spanFile(stage,span)
                        val available=prior?.let{spanFile(it,span)}?.takeIf{it.length()==span.bytes}
                        val reuse=available!=null&&Files.isRegularFile(available.toPath(),LinkOption.NOFOLLOW_LINKS)&&try{
                            available.inputStream().use{transfer(it,null,span,signal,true)}
                            link(available,dst)
                        }catch(_:IllegalArgumentException){false}catch(_:java.io.IOException){false}
                        if(reuse){
                            // The stream and reused inode must independently match
                            // the signed incoming roster, even on a dedup hit.
                            transfer(source,null,span,signal,false)

                        }else{
                            require(NexusPhoneBudget.spendable(base)>span.bytes){"Insufficient private storage for a new checkpoint span"}
                            FileOutputStream(dst).use{out->transfer(source,out,span,signal,false,freshSpan=true);out.fd.sync()}
                        }
                    }
                    packet
                }
                // No selection or native grant exists until every encrypted
                // frame and the mandatory authenticated terminator succeeded.
                signal.throwIfCanceled();sync(stage)
                val id=p.hex(sha.digest());val destination=file(base,id)
                if(destination.exists()){
                    val existing=readPacket(destination);validate(existing,current,origin)
                    require(p.same(existing.metadata,packet.metadata)&&existing.request.contentEquals(packet.request)&&
                        existing.progress.contentEquals(packet.progress))
                    for(span in existing.spans)spanFile(destination,span).inputStream().use{transfer(it,null,span,signal,true)}
                }else require(stage.renameTo(destination)){"Could not retain the imported learning checkpoint"}
                sync(base)
                val selected=JSONObject().put("schema","nexus.portable-learning-selection/1").put("profile",profile)
                    .put("capsule",id).put("sourceRevision",current.binding.revision).put("sourceSha256",current.binding.sha)
                val target=AtomicFile(file(base,"$profile.selection.json"));val out=target.startWrite()
                try{out.write(p.utf8(selected.toString()));target.finishWrite(out)}catch(t:Throwable){target.failWrite(out);throw t}
                sync(base)
                "Authenticated optimizer checkpoint retained for the next approved learning job; native state recovery and successor qualification remain required"
            } finally { if(stage.exists())stage.deleteRecursively() }
        }
    internal data class Prepared(val grant:JSONObject,val branches:Long)
    /** Caller already owns the learning lease. Only fixed names enter a fresh
     * job's sibling import directory; archive metadata never chooses a path. */
    internal fun prepare(c:Context,current:NexusIntegratedExecutables.Revision,job:String,spans:File,
                         enrolledKey:PublicKey,maximum:Long,signal:CancellationSignal):Prepared? {
        NexusCreatorSpans.range(maximum)
        val selected=selection(c,current.binding.profile)?:return null
        require(selected.getString("sourceRevision")==current.binding.revision&&selected.getString("sourceSha256")==current.binding.sha){
            "The selected portable checkpoint belongs to a different edition; explicitly clear it or restore its source edition"
        }
        val vault=file(root(c),selected.getString("capsule"));require(vault.isDirectory)
        val packet=readPacket(vault);val origin=NexusLearningRecovery.origin(c,current,signal);validate(packet,current,origin)
        val base=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-components/$job")
        require(p.uuid.matches(job)&&base.canonicalFile==base&&spans==File(base,"spans")&&spans.canonicalFile==spans)
        val extent=inventory(packet)
        require(extent<=maximum){"This job's approved storage limit cannot contain the imported optimizer checkpoint and its signed metadata"}
        val target=file(base,"portable-import")
        if(!target.exists()){
            val need=packet.spans.fold(0L){total,span->
                val destination=spanFile(spans,span)
                if(Files.isRegularFile(destination.toPath(),LinkOption.NOFOLLOW_LINKS)&&destination.length()==span.bytes)total
                else Math.addExact(total,span.bytes)
            }
            require(NexusPhoneBudget.spendable(base)>need+packet.request.size+packet.progress.size+(4L shl 20)){"Insufficient private storage for portable learning recovery"}
            val stage=Files.createTempDirectory(base.toPath(),"portable-staging-").toFile().canonicalFile
            try {
                persist(file(stage,"request.json"),packet.request);persist(file(stage,"progress.json"),packet.progress)
                packet.approval?.let{persist(file(stage,"approval.json"),it)}
                for(span in packet.spans){
                    val source=spanFile(vault,span);require(Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS))
                    signal.throwIfCanceled()
                    val dest=spanFile(stage,span)
                    if(!link(source,dest)){
                        require(NexusPhoneBudget.spendable(base)>need+span.bytes){"Insufficient storage for isolated import on this filesystem"}
                        FileOutputStream(dest).use{out->source.inputStream().use{transfer(it,out,span,signal,true,freshSpan=true)};out.fd.sync()}
                    }
                }
                sync(stage);signal.throwIfCanceled();require(stage.renameTo(target));sync(base)
            }finally{if(stage.exists())stage.deleteRecursively()}
        }
        require(bounded(file(target,"request.json"),NexusJournalWire.request).contentEquals(packet.request)&&
            bounded(file(target,"progress.json"),NexusJournalWire.progress).contentEquals(packet.progress))
        packet.approval?.let{require(bounded(file(target,"approval.json"),1 shl 20).contentEquals(it))}
        val expected=packet.spans.map{"acquisition-span-${it.sha}"}.toSet()+setOf("request.json","progress.json")+
            if(packet.approval!=null)setOf("approval.json")else emptySet()
        require(target.list()?.toSet()==expected){"Portable recovery directory has unexpected contents"}
        for(span in packet.spans)spanFile(target,span).inputStream().use{transfer(it,null,span,signal,true)}
        val grant=JSONObject().put("directory",target.absolutePath)
            .put("historicalSignerSha256",packet.metadata.getString("historicalSignerSha256"))
            .put("enrolledSignerSha256",digest(enrolledKey.encoded)).put("signaturesVerified",true)
            .put("signatureAlgorithm","SHA256withECDSA-P256")
        return Prepared(grant,Math.addExact(100000L,packet.spans.size.toLong()*16L))
    }
}
