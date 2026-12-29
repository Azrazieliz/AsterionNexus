package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import android.util.Base64
import org.asterion.runtime.InitialAcquisition
import org.json.JSONObject
import org.json.JSONArray
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec

/** Optional confidential transport of exact retained optimizer state. A capsule
 * cannot enroll its own source edition, key, permissions or acquisition data.
 * Selection is only consumed after a new, separately approved teaching job. */
internal object NexusPortableLearning {
    class Capacity(message:String):IllegalStateException(message)
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.portable-learning-capsule/1"
    private const val PAIR_SCHEMA="nexus.portable-learning-pair/1"
    private const val VOICE_SCHEMA="nexus.portable-composite-voice/1"
    private const val MAX_STORAGE=NexusCreatorSpans.STORAGE_LIMIT
    private const val META=16 shl 10
    private data class Span(val sha:String,val native:String,val bytes:Long)
    private class Packet(val metadata:JSONObject,val request:ByteArray,val progress:ByteArray,
                         val approval:ByteArray?) {
        // Only parse an imported span roster *after* verifying both exact
        // hashes against the edition and both historical P-256 signatures.
        private var authenticated: Inventory? = null
        val spans: List<Span> get() = checkNotNull(authenticated).spans
        val references: Long get() = checkNotNull(authenticated).references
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
    private data class Inventory(val spans:List<Span>,val references:Long)
    private fun spans(progress:JSONObject):Inventory {
        val rows=progress.getJSONObject("checkpoint").getJSONObject("parameters")
        require(rows.length()>0)
        val result=sortedMapOf<String,Span>();var total=0L;var references=0L
        for(name in rows.keys())for(slot in listOf("tensor","first","second")){
            val parts=rows.getJSONObject(name).getJSONObject(slot).getJSONArray("nativeSpans")
            require(parts.length()>0)
            references=Math.addExact(references,parts.length().toLong())
            for(i in 0 until parts.length()){
                val row=parts.getJSONObject(i);fields(row,"sha256","nativeDigest","bytes")
                val span=Span(hash(row.getString("sha256")),hash(row.getString("nativeDigest")),row.getLong("bytes"))
                require(span.bytes in 1..MAX_STORAGE)
                val old=result[span.sha]
                if(old==null){require(total<=MAX_STORAGE-span.bytes);total+=span.bytes;result[span.sha]=span}
                else require(old==span){"Conflicting native span descriptors"}
            }
        }
        return Inventory(result.values.toList(),references)
    }
    /** Refresh against the actual volume while writing. Charge only literal
     * runs slated for disk, block-rounded; sparse holes and hard links do
     * not reserve a second logical tensor. Metadata is charged separately. */
    private class RestoreBudget(val c:Context,val dir:File,val signal:CancellationSignal){
        private val block=android.os.StatFs(dir.path).blockSizeLong.coerceAtLeast(4096)
        private var allowance=0L
        private var nextCheck=0L
        fun tick(){
            signal.throwIfCanceled()
            val now=android.os.SystemClock.elapsedRealtime()
            if(now>=nextCheck){
                // Owner-actionable resource errors are distinct from a
                // wrong password, damaged evidence, or wrong edition.
                try{NexusPhoneBudget.ready(c,signal)}
                catch(stop:IllegalStateException){
                    throw Capacity(stop.message?:"Phone resources are temporarily unavailable.")
                }
                nextCheck=now+1000L
                allowance=0L
            }
        }
        fun write(bytes:Long){
            require(bytes>0)
            tick()
            val blocks=1+((bytes-1)/block)
            // A run can start within a partially filled block.
            val charge=Math.multiplyExact(Math.addExact(blocks,1),block)
            if(allowance<charge)allowance=minOf(maxOf(charge,1L shl 20),NexusPhoneBudget.spendable(dir))
            if(allowance<charge)throw Capacity("Not enough private storage above the phone reserve for these checkpoint bytes.")
            allowance-=charge
        }
    }
    /** Bounded full hashing while copying. The native continuation also checks
     * f32/f64 values, exact tensor coverage, variance signs and learning clocks. */
    private fun transfer(input:InputStream,output:OutputStream?,span:Span,signal:CancellationSignal,whole:Boolean,
                         freshSpan:Boolean=false,budget:RestoreBudget?=null) {
        val raw=MessageDigest.getInstance("SHA-256");val native=NexusGenesisInput.nativeDigest(span.bytes)
        val buffer=ByteArray(65536);var left=span.bytes
        // This option is restricted to freshly truncated private files. In
        // particular the authenticated capsule stream always receives every byte.
        val sparse=if(freshSpan)(output as FileOutputStream).also{require(it.channel.size()==0L)}else null
        fun literal(start:Int,count:Int){
            if(count<=0)return
            budget?.write(count.toLong())
            output?.write(buffer,start,count)
        }
        try{
            while(left>0){
                budget?.tick()
                val n=minOf(left,buffer.size.toLong()).toInt()
                var filled=0
                while(filled<n){
                    signal.throwIfCanceled()
                    val step=input.read(buffer,filled,n-filled)
                    require(step>0){"Truncated portable optimizer span"}
                    filled+=step
                }
                raw.update(buffer,0,n);native.update(buffer,0,n)
                if(sparse==null){if(output!=null)literal(0,n)} else {
                    var offset=0
                    var start=0
                    while(offset+4096<=n){
                        var i=offset
                        while(i<offset+4096&&buffer[i]==0.toByte())i++
                        if(i==offset+4096){
                            literal(start,offset-start)
                            start=i
                            sparse.channel.position(span.bytes-left+i)
                        }
                        offset+=4096
                    }
                    literal(start,n-start)
                }
                left-=n
            }
            if(sparse!=null){
                // A trailing hole still needs a durable inode/extent update.
                budget?.write(4096)
                android.system.Os.ftruncate(sparse.fd,span.bytes)
            }
            if(whole)require(input.read()==-1){"Optimizer span length changed"}
            require(p.hex(raw.digest())==span.sha&&p.hex(native.digest())==span.native){"Portable optimizer span digest differs"}
        }finally{buffer.fill(0)}
    }
    /** Authenticate an envelope as transport data. This is not enrollment
     * authority: only validate() binds a selected packet to an independently
     * reopened Executable and its exact historical signer. The other member
     * of a pair can be checked and skipped even if its package is offline. */
    private fun validateTransport(packet:Packet,profile:String,acoustic:Boolean=false) {
        val row=packet.metadata
        fields(row,"schema","profile","namespace","sourceRevision","sourceSha256","requestSha256","checkpointSha256",
            "historicalSignerSha256","historicalJob","publicSpki","requestSignature","progressSignature","approvalAvailable")
        require(row.getString("schema")==SCHEMA&&row.getString("profile")==profile)
        hash(row.getString("sourceRevision"));hash(row.getString("sourceSha256"))
        require(digest(packet.request)==hash(row.getString("requestSha256"))&&
            digest(packet.progress)==hash(row.getString("checkpointSha256")))
        val signer=hash(row.getString("historicalSignerSha256"))
        val publicKey=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(row.getString("publicSpki"),512)))
        val verified=InitialAcquisition.verifyPortableJournal(packet.request,decode(row.getString("requestSignature"),128),
            packet.progress,decode(row.getString("progressSignature"),128),publicKey,rawHash(signer))
        require(verified.size==2&&verified[0].contentEquals(packet.request)&&verified[1].contentEquals(packet.progress))
        val request=NexusJournalWire.decode(packet.request,NexusJournalWire.request)
        val progress=NexusJournalWire.decode(packet.progress,NexusJournalWire.progress)
        require(NexusCreatorSpans.scopeMaximum(progress)==NexusCreatorSpans.maximum(request))
        val job=request.getString("job");require(p.uuid.matches(job)&&job==row.getString("historicalJob")&&
            progress.getString("job")==job&&request.getString("profile")==profile&&progress.getString("profile")==profile&&
            progress.getBoolean("complete")&&progress.getString("requestSha256")==row.getString("requestSha256")&&
            progress.getString("signerSha256")==signer)
        val count=if(acoustic){
            val proposal=request.getJSONObject("proposal")
            val source=proposal.getJSONObject("architecture").getJSONObject("source")
            require(profile=="E06"&&source.getString("purpose")=="private-component-study"&&
                source.getString("task")=="voice.waveform-continuation"&&source.has("voiceIncumbentAcoustic"))
            p.integer(proposal.getJSONObject("acquisition"),"steps",1,10_000_000).toInt()
        }else checkNotNull(NexusGenesisInput.terminal(request,job,profile))
        require(progress.getJSONObject("checkpoint").getLong("step")==count.toLong())
        require(row.getBoolean("approvalAvailable")== (packet.approval!=null))
        packet.bind(progress)
        require(inventory(packet)<=MAX_STORAGE){"The exact optimizer checkpoint and signed metadata exceed the native recovery storage envelope"}
    }
    private fun validate(packet:Packet,current:NexusIntegratedExecutables.Revision,origin:JSONObject) {
        val row=packet.metadata;val pin=current.binding;val old=origin.getJSONArray("lineage").getJSONObject(0)
        require(row.getString("profile")==pin.profile&&row.getString("namespace")==pin.namespace&&
            row.getString("sourceRevision")==pin.revision&&row.getString("sourceSha256")==pin.sha){
            "Select the exact authenticated Executable edition before importing its learning checkpoint"
        }
        for(key in listOf("requestSha256","checkpointSha256"))require(row.getString(key)==old.getString(key))
        require(row.getString("historicalSignerSha256")==old.getString("signerSha256"))
        packet.approval?.let{require(digest(it)==old.getString("approvalBinding"))}
        // The transport verifier receives the exact signer already matched
        // to the signed embedded edition above, never archive-supplied trust.
        validateTransport(packet,pin.profile)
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
    /** A read-only preflight estimate, not evidence or authority. Check
     * potential same-profile aliases not already present in this exact job.
     * Protected operations still verify all bytes, permissions and budgets. */
    internal fun potentialOverlap(c:Context,profile:String,retained:File,shortfall:Long,signal:CancellationSignal):Boolean{
        requireProfile(profile)
        require(shortfall>0L&&retained.canonicalFile==retained)
        val base=File(c.noBackupFilesDir.canonicalFile,"nexus-portable-learning")
        if(!base.isDirectory||base.canonicalFile!=base)return false
        val choice=selection(c,profile)?:return false
        val selected=file(base,choice.getString("capsule"))
        if(!Files.isDirectory(selected.toPath(),LinkOption.NOFOLLOW_LINKS))return false
        var need=shortfall
        Files.newDirectoryStream(selected.toPath(),"acquisition-span-*").use{entries->
            for(path in entries){
                signal.throwIfCanceled()
                val name=path.fileName.toString()
                if(!p.sha.matches(name.removePrefix("acquisition-span-"))||
                    !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))return false
                if(Files.notExists(File(retained,name).toPath(),LinkOption.NOFOLLOW_LINKS)){
                    val bytes=Files.size(path)
                    if(bytes !in 1L..MAX_STORAGE)return false
                    if(bytes>=need)return true
                    need-=bytes
                }
            }
        }
        return false
    }

    fun selected(c:Context,profile:String):String?=selection(c,profile)?.let{"Exact optimizer checkpoint selected for ${it.getString("sourceRevision")}"}
    fun clearSelection(c:Context,profile:String){NexusIntegratedExecutables.learningLease(c,profile){
        AtomicFile(file(root(c),"$profile.selection.json")).delete();sync(root(c))
    }}
    private data class ExportPacket(val packet:Packet,val directory:File)
    private fun exportSource(c:Context,profile:String,current:NexusIntegratedExecutables.Revision,
                             journal:JSONObject,signal:CancellationSignal):ExportPacket {
        val origin=NexusLearningRecovery.origin(c,current,signal);val old=origin.getJSONArray("lineage").getJSONObject(0)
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
        return ExportPacket(packet,material.spans)
    }
    private fun header(out:DataOutputStream,packet:Packet){
        val meta=p.utf8(packet.metadata.toString());require(meta.size<=META)
        write(out,meta);write(out,packet.request);write(out,packet.progress)
        out.writeInt(packet.approval?.size?:0);packet.approval?.let(out::write)
    }
    private fun header(input:DataInputStream,metadata:JSONObject=JSONObject(NexusGenesisInput.exact(bytes(input,META),META))):Packet{
        val request=bytes(input,NexusJournalWire.request);val progress=bytes(input,NexusJournalWire.progress)
        val n=input.readInt();require(n in 0..(1 shl 20))
        val approval=if(n==0)null else ByteArray(n).also(input::readFully)
        return Packet(metadata,request,progress,approval)
    }
    /** Two separately authenticated editions share only identical exact
     * numerical content. Their signed optimizer histories remain independent. */
    private fun union(packets:List<Packet>):List<Span>{
        require(packets.size in 1..2)
        if(packets.size==1)return packets.single().spans
        val result=sortedMapOf<String,Span>();var total=0L
        for(packet in packets)for(span in packet.spans){
            val old=result.putIfAbsent(span.sha,span)
            require(old==null||old==span){"Paired checkpoint span identity conflicts"}
            if(old==null)total=Math.addExact(total,span.bytes)
        }
        require(total<=MAX_STORAGE)
        return result.values.toList()
    }
    fun exportCheckpoint(c:Context,profile:String,output:OutputStream,password:CharArray,signal:CancellationSignal,
                         predecessor:Boolean=false):String =
        NexusIntegratedExecutables.learningLease(c,profile){
            val (current,journal)=if(predecessor)NexusIntegratedExecutables.rollbackCheckpoint(c,profile,signal)
                else {
                    val head=checkNotNull(NexusIntegratedExecutables.current(c,profile,signal)){"No authenticated acquired edition"}
                    if(profile=="E06"&&NexusLearningRecovery.origin(c,head,signal).getJSONArray("lineage").getJSONObject(0).has("voiceAcousticSuccessor"))
                        return@learningLease exportVoice(c,head,output,password,signal)
                    head to checkNotNull(NexusIntegratedExecutables.operationalJournal(c,profile)){"The complete historical learning journal is unavailable"}
                }
            if(journal.has("voiceAcousticSuccessor"))return@learningLease exportVoice(c,current,output,password,signal)
            val primary=exportSource(c,profile,current,journal,signal)
            // Default backup retains the exact accepted predecessor too
            // when its independent journal is available, without a second
            // copy of unchanged parameter or Adam pages. A single old
            // archive and an explicitly predecessor-only export stay valid.
            val secondary=if(predecessor)null else try{
                val (old,history)=NexusIntegratedExecutables.rollbackCheckpoint(c,profile,signal)
                exportSource(c,profile,old,history,signal)
            }catch(_:Exception){signal.throwIfCanceled();null}
            val entries=listOfNotNull(primary,secondary)
            val all=union(entries.map{it.packet})
            NexusLearningCapsule.encrypt(output,password,signal){out->
                if(secondary!=null){
                    write(out,p.utf8(JSONObject().put("schema",PAIR_SCHEMA).put("profile",profile)
                        .put("editions",JSONArray(entries.map{it.packet.metadata.getString("sourceSha256")})).toString()))
                }
                for(entry in entries)header(out,entry.packet)
                out.writeInt(all.size)
                for(span in all){
                    signal.throwIfCanceled()
                    val entry=entries.first{it.packet.spans.binarySearchBy(span.sha){part->part.sha}>=0}
                    val path=spanFile(entry.directory,span)
                    require(Files.isRegularFile(path.toPath(),LinkOption.NOFOLLOW_LINKS)&&path.length()==span.bytes)
                    out.write(span.sha.toByteArray(Charsets.US_ASCII));out.writeLong(span.bytes)
                    path.inputStream().use{transfer(it,out,span,signal,true)}
                }
            }
            if(secondary!=null)"Encrypted current and accepted rollback checkpoints saved with shared exact pages."
            else if(predecessor)"Encrypted accepted rollback checkpoint saved."
            else "Encrypted current checkpoint saved."
        }
    // Only immutable private payloads may be adopted. No existing source
    // is opened for writing or chmod'd while decrypting an incoming stream.
    // Mode is sealed after complete verification, before native adoption.
    private fun link(source:File,dest:File):Boolean{
        if(!Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS))return false
        return try{
            Files.createLink(dest.toPath(),source.toPath())
            true
        }catch(_:java.io.IOException){false}
        catch(_:UnsupportedOperationException){false}
    }
    private fun inspectSlot(directory:File,packet:Packet,capsule:Boolean,budget:RestoreBudget){
        NexusCheckpointAdoption.inspect(directory){name->
            budget.tick()
            when(name){
                "capsule.json"->capsule
                "request.json","progress.json"->true
                "approval.json"->packet.approval!=null
                else->name.startsWith("acquisition-span-")&&
                    packet.spans.binarySearchBy(name.removePrefix("acquisition-span-")){it.sha}>=0
            }
        }
    }

    private fun intact(file:File,span:Span,budget:RestoreBudget):Boolean{
        if(!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)||file.length()!=span.bytes)return false
        return try{
            file.inputStream().use{transfer(it,null,span,budget.signal,true,budget=budget)}
            true
        }catch(_:IllegalArgumentException){false}
    }

    /** The deterministic ID is derived only from an authenticated packet.
     * Decryption must already have consumed the final authenticated frame.
     * Every ready tensor was independently checked against both signed hashes.
     * Reopen after repairing and before changing the selection pointer. */
    private fun repairVault(stage:File,dest:File,packet:Packet,budget:RestoreBudget):Int{
        require(dest.name==retainedId(packet)&&stage.parentFile==dest.parentFile)
        inspectSlot(dest,packet,true,budget)
        var repaired=0
        fun metadata(name:String,raw:ByteArray){
            budget.tick()
            if(NexusCheckpointAdoption.repair(file(stage,name),file(dest,name)){NexusCheckpointAdoption.identical(it,raw)})repaired++
        }
        metadata("capsule.json",p.utf8(packet.metadata.toString()))
        metadata("request.json",packet.request)
        metadata("progress.json",packet.progress)
        packet.approval?.let{metadata("approval.json",it)}
        for(span in packet.spans){
            budget.tick()
            val from=spanFile(stage,span);val to=spanFile(dest,span)
            // Both names can already reference the same immutable payload.
            // It still gets the post-repair full verification below.
            if(Files.isRegularFile(to.toPath(),LinkOption.NOFOLLOW_LINKS)&&Files.isSameFile(from.toPath(),to.toPath()))continue
            if(NexusCheckpointAdoption.repair(from,to){intact(it,span,budget)})repaired++
        }
        sync(dest)
        return repaired
    }

    fun importCheckpoint(c:Context,profile:String,input:InputStream,password:CharArray,signal:CancellationSignal,importLimit:Long?=null):String =
        NexusIntegratedExecutables.learningLease(c,profile){
            val current=checkNotNull(NexusIntegratedExecutables.current(c,profile,signal)){"Import the authenticated Executable edition first"}
            val origin=NexusLearningRecovery.origin(c,current,signal);val base=root(c)
            if(origin.getJSONArray("lineage").getJSONObject(0).has("voiceAcousticSuccessor"))
                return@learningLease importVoice(c,current,origin,input,password,signal,importLimit)
            importLimit?.let{NexusCreatorSpans.range(it)}
            val budget=RestoreBudget(c,base,signal)
            val staging=NexusPortableStage.open(base,signal::throwIfCanceled){budget.write(META.toLong())}
            val stage=staging.directory
            try {
                val packet=NexusLearningCapsule.decrypt(input,password,signal){source->
                    val marker=JSONObject(NexusGenesisInput.exact(bytes(source,META),META))
                    val packets=if(marker.optString("schema")==PAIR_SCHEMA){
                        fields(marker,"schema","profile","editions")
                        require(marker.getString("profile")==profile)
                        val ids=marker.getJSONArray("editions")
                        require(ids.length()==2)
                        val shas=(0 until ids.length()).map{hash(ids.getString(it))}
                        require(shas.distinct().size==2&&current.binding.sha in shas){
                            "Select one of the independently accepted editions in this paired checkpoint"
                        }
                        shas.map{sha->
                            signal.throwIfCanceled()
                            val exact=header(source)
                            require(exact.metadata.getString("sourceSha256")==sha)
                            if(sha==current.binding.sha)validate(exact,current,origin)
                            else validateTransport(exact,profile)
                            exact
                        }
                    }else listOf(header(source,marker).also{validate(it,current,origin)})
                    val packet=packets.single{it.metadata.getString("sourceSha256")==current.binding.sha}
                    val all=union(packets)
                    require(source.readInt()==all.size)
                    val extent=inventory(packet)
                    if(importLimit!=null&&extent>importLimit)throw Capacity("The verified checkpoint exceeds the chosen size limit.")
                    val same=file(base,retainedId(packet)).takeIf{it.isDirectory}
                    val prior=selection(c,profile)?.takeIf{it.getString("sourceSha256")==current.binding.sha&&
                        it.getString("sourceRevision")==current.binding.revision}?.let{file(base,it.getString("capsule"))}
                    budget.write(extent-packet.spans.sumOf{it.bytes}+META)
                    persist(file(stage,"capsule.json"),p.utf8(packet.metadata.toString()));persist(file(stage,"request.json"),packet.request)
                    persist(file(stage,"progress.json"),packet.progress);packet.approval?.let{persist(file(stage,"approval.json"),it)}
                    for(span in all){
                        signal.throwIfCanceled();val name=ByteArray(64).also(source::readFully).toString(Charsets.US_ASCII)
                        require(name==span.sha&&source.readLong()==span.bytes){"Portable checkpoint span roster differs"}
                        if(packet.spans.binarySearchBy(span.sha){it.sha}<0){
                            // Authenticate the complete paired stream, but
                            // allocate local pages only for the selected
                            // exact edition. No duplicate rollback residency.
                            transfer(source,null,span,signal,false,budget=budget)
                            continue
                        }
                        val dst=spanFile(stage,span)
                        val reuse=sequenceOf(same,prior).filterNotNull().distinct().any{candidate->
                            val available=spanFile(candidate,span)
                            Files.isRegularFile(available.toPath(),LinkOption.NOFOLLOW_LINKS)&&
                                available.length()==span.bytes&&try{
                                available.inputStream().use{transfer(it,null,span,signal,true,budget=budget)}
                                link(available,dst)
                            }catch(_:IllegalArgumentException){false}catch(_:java.io.IOException){false}
                        }
                        if(reuse){
                            // The stream and reused inode must independently match
                            // the signed incoming roster, even on a dedup hit.
                            transfer(source,null,span,signal,false,budget=budget)
                        }else{
                            FileOutputStream(dst).use{out->
                                transfer(source,out,span,signal,false,freshSpan=true,budget=budget)
                                out.fd.sync()
                            }
                        }
                    }
                    packet
                }
                // No selection or native grant exists until every encrypted
                // frame and the mandatory authenticated terminator succeeded.
                signal.throwIfCanceled();sync(stage)
                val id=retainedId(packet);val destination=file(base,id)
                val repairing=destination.exists()
                val repaired=if(repairing)repairVault(stage,destination,packet,budget) else 0
                if(repairing){
                    val existing=readPacket(destination);validate(existing,current,origin)
                    require(p.same(existing.metadata,packet.metadata)&&existing.request.contentEquals(packet.request)&&
                        existing.progress.contentEquals(packet.progress)&&
                        (packet.approval==null||packet.approval.contentEquals(checkNotNull(existing.approval))))
                    for(span in existing.spans)spanFile(destination,span).inputStream().use{transfer(it,null,span,signal,true,budget=budget)}
                }else require(stage.renameTo(destination)){"Could not retain the imported learning checkpoint"}
                sync(base)
                budget.tick()
                val selected=JSONObject().put("schema","nexus.portable-learning-selection/1").put("profile",profile)
                    .put("capsule",id).put("sourceRevision",current.binding.revision).put("sourceSha256",current.binding.sha)
                val target=AtomicFile(file(base,"$profile.selection.json"));val out=target.startWrite()
                try{out.write(p.utf8(selected.toString()));target.finishWrite(out)}catch(t:Throwable){target.failWrite(out);throw t}
                sync(base)
                (if(repaired>0)"Repaired $repaired missing or damaged checkpoint entries. " else "")+
                    "Checkpoint authenticated and retained for the next approved recovery job. Native recovery and successor qualification remain required."
            } finally { staging.close() }
        }
    /** Unlike a rollback pair, both authorities are indispensable. The
     * selected authenticated executable binds the exact composite lineage;
     * neither packet is a separately selectable full production edition. */
    private fun voiceMarker(current:NexusIntegratedExecutables.Revision,origin:JSONObject):JSONObject =
        JSONObject().put("schema",VOICE_SCHEMA).put("profile","E06").put("namespace",current.binding.namespace)
            .put("sourceRevision",current.binding.revision).put("sourceSha256",current.binding.sha)
            .put("modelRevision",origin.getString("modelRevision"))
    private fun voiceRole(packet:Packet,current:NexusIntegratedExecutables.Revision,origin:JSONObject,index:Int){
        val row=packet.metadata;val anchor=origin.getJSONArray("lineage").getJSONObject(0)
        val successor=anchor.getJSONObject("voiceAcousticSuccessor")
        val expected=successor.getJSONObject(if(index==0)"incumbent" else "component")
        require(current.binding.profile=="E06"&&row.getString("namespace")==current.binding.namespace&&
            row.getString("sourceRevision")==current.binding.revision&&row.getString("sourceSha256")==current.binding.sha)
        for(key in listOf("requestSha256","checkpointSha256"))require(row.getString(key)==expected.getString(key))
        require(row.getString("historicalJob")==expected.getString("job")&&
            row.getString("historicalSignerSha256")==anchor.getString("signerSha256")&&
            (index==0||row.getString("historicalSignerSha256")==expected.getString("signerSha256")))
        require(packet.approval==null) // no historical source permission is transported
        validateTransport(packet,"E06",acoustic=index==1)
    }
    private fun voicePair(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject,signal:CancellationSignal):List<ExportPacket>{
        val lineage=origin.getJSONArray("lineage").getJSONObject(0).getJSONObject("voiceAcousticSuccessor")
        return NexusCreatorTraining.voiceSuccessorJournals(c,lineage,signal).mapIndexed{index,journal->
            val request=NexusJournalWire.decode(journal.request,NexusJournalWire.request)
            val metadata=JSONObject().put("schema",SCHEMA).put("profile","E06").put("namespace",current.binding.namespace)
                .put("sourceRevision",current.binding.revision).put("sourceSha256",current.binding.sha)
                .put("requestSha256",digest(journal.request)).put("checkpointSha256",digest(journal.progress))
                .put("historicalSignerSha256",digest(journal.key.encoded)).put("historicalJob",request.getString("job"))
                .put("publicSpki",base64(journal.key.encoded)).put("requestSignature",base64(journal.requestSignature))
                .put("progressSignature",base64(journal.progressSignature)).put("approvalAvailable",false)
            val packet=Packet(metadata,journal.request,journal.progress,null);voiceRole(packet,current,origin,index)
            ExportPacket(packet,journal.spans)
        }
    }
    private fun namedRole(index:Int)=if(index==0)"full" else "acoustic"
    private fun voiceId(marker:JSONObject,packets:List<Packet>):String = digest(p.utf8(VOICE_SCHEMA+"\n"+
        p.canonical(marker)+"\n"+packets.joinToString("\n"){p.canonical(it.metadata)}))
    private fun voiceExtent(packets:List<Packet>,spans:List<Span>):Long{
        val metadata=packets.fold(0L){n,v->Math.addExact(n,v.request.size.toLong()+v.progress.size+META)}
        return spans.fold(metadata){n,v->Math.addExact(n,v.bytes)}.also{require(it<=MAX_STORAGE)}
    }
    private fun inspectVoiceVault(vault:File,packets:List<Packet>,budget:RestoreBudget){
        val all=union(packets)
        require(vault.canonicalFile==vault&&Files.isDirectory(vault.toPath(),LinkOption.NOFOLLOW_LINKS))
        Files.newDirectoryStream(vault.toPath()).use{entries->for(path in entries){
            budget.tick();val name=path.fileName.toString()
            when(name){
                "full","acoustic"->require(Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS))
                "capsule.json"->require(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))
                else->require(name.startsWith("acquisition-span-")&&Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&
                    all.binarySearchBy(name.removePrefix("acquisition-span-")){it.sha}>=0)
            }
        }}
        for(index in packets.indices){
            val dir=file(vault,namedRole(index));if(!dir.exists())continue
            NexusCheckpointAdoption.inspect(dir){name->budget.tick();name in setOf("capsule.json","request.json","progress.json")}
        }
    }
    private fun retainedVoice(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject):Pair<File,List<Packet>>?{
        val selected=selection(c,"E06")?.takeIf{it.getString("sourceRevision")==current.binding.revision&&it.getString("sourceSha256")==current.binding.sha}
        val qualified=if(selected==null)candidateProof(c,current,origin)else null
        val id=selected?.getString("capsule")?:qualified?.getString("capsule")?:return null
        return openVoiceVault(c,current,origin,id)
    }
    private fun openVoiceVault(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject,id:String):Pair<File,List<Packet>>{
        val vault=file(root(c),hash(id));require(Files.isDirectory(vault.toPath(),LinkOption.NOFOLLOW_LINKS))
        val marker=JSONObject(NexusGenesisInput.exact(bounded(file(vault,"capsule.json"),META),META))
        require(p.same(marker,voiceMarker(current,origin)))
        val packets=(0..1).map{index->readPacket(file(vault,namedRole(index))).also{voiceRole(it,current,origin,index)}}
        require(vault.name==voiceId(marker,packets));voiceExtent(packets,union(packets))
        return vault to packets
    }
    private fun exportVoice(c:Context,current:NexusIntegratedExecutables.Revision,output:OutputStream,password:CharArray,signal:CancellationSignal):String{
        val origin=NexusLearningRecovery.origin(c,current,signal);val marker=voiceMarker(current,origin)
        val entries=retainedVoice(c,current,origin)?.let{(vault,packets)->packets.map{ExportPacket(it,vault)}}
            ?:voicePair(c,current,origin,signal)
        writeVoiceArchive(marker,entries,output,password,signal)
        return "Encrypted exact composite Voice saved with both historical journals and shared numerical pages."
    }
    private fun writeVoiceArchive(marker:JSONObject,entries:List<ExportPacket>,output:OutputStream,password:CharArray,signal:CancellationSignal){
        val packets=entries.map{it.packet};val all=union(packets);voiceExtent(packets,all)
        NexusLearningCapsule.encrypt(output,password,signal){out->
            write(out,p.utf8(marker.toString()));for(packet in packets)header(out,packet)
            out.writeInt(all.size)
            for(span in all){
                signal.throwIfCanceled()
                val entry=entries.first{it.packet.spans.binarySearchBy(span.sha){part->part.sha}>=0}
                val path=spanFile(entry.directory,span)
                require(Files.isRegularFile(path.toPath(),LinkOption.NOFOLLOW_LINKS)&&path.length()==span.bytes)
                out.write(span.sha.toByteArray(Charsets.US_ASCII));out.writeLong(span.bytes)
                path.inputStream().use{transfer(it,out,span,signal,true)}
            }
        }
    }
    private fun importVoice(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject,input:InputStream,password:CharArray,
                            signal:CancellationSignal,limit:Long?):String{
        val (dest,_)=retainVoice(c,current,origin,input,password,signal,limit)
        val base=root(c);val id=dest.name
        val pointer=JSONObject().put("schema","nexus.portable-learning-selection/1").put("profile","E06")
            .put("capsule",id).put("sourceRevision",current.binding.revision).put("sourceSha256",current.binding.sha)
        saveVoicePointer(base,"E06.selection.json",pointer)
        return "Both historical Voice authorities authenticated and retained; next approved native recovery will reconstruct their exact combined optimizer."
    }
    private fun retainVoice(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject,input:InputStream,password:CharArray,
                            signal:CancellationSignal,limit:Long?,reuse:List<ExportPacket> = emptyList()):Pair<File,List<Packet>>{
        val base=root(c);limit?.let{NexusCreatorSpans.range(it)};val budget=RestoreBudget(c,base,signal)
        val staging=NexusPortableStage.open(base,signal::throwIfCanceled){budget.write(META.toLong())};val stage=staging.directory
        try{
            val id=NexusLearningCapsule.decrypt(input,password,signal){source->
                val marker=JSONObject(NexusGenesisInput.exact(bytes(source,META),META));require(p.same(marker,voiceMarker(current,origin)))
                val packets=(0..1).map{index->header(source).also{voiceRole(it,current,origin,index)}}
                val all=union(packets);val extent=voiceExtent(packets,all)
                if(limit!=null&&extent>limit)throw Capacity("The exact two-journal checkpoint exceeds the chosen size limit.")
                require(source.readInt()==all.size)
                val id=voiceId(marker,packets);val existing=file(base,id)
                budget.write(extent-all.sumOf{it.bytes}+META);persist(file(stage,"capsule.json"),p.utf8(marker.toString()))
                for((index,packet) in packets.withIndex()){
                    val dir=file(stage,namedRole(index));require(dir.mkdir())
                    persist(file(dir,"capsule.json"),p.utf8(packet.metadata.toString()));persist(file(dir,"request.json"),packet.request)
                    persist(file(dir,"progress.json"),packet.progress);sync(dir)
                }
                for(span in all){
                    signal.throwIfCanceled()
                    val name=ByteArray(64).also(source::readFully).toString(Charsets.US_ASCII)
                    require(name==span.sha&&source.readLong()==span.bytes)
                    val dst=spanFile(stage,span);val prior=spanFile(existing,span)
                    val available=sequenceOf(prior)+reuse.asSequence().filter{it.packet.spans.binarySearchBy(span.sha){part->part.sha}>=0}
                        .map{spanFile(it.directory,span)}
                    val linked=available.distinct().any{candidate->intact(candidate,span,budget)&&
                        (candidate==prior||(android.system.Os.stat(candidate.path).st_mode and 146)==0)&&link(candidate,dst)}
                    if(linked)transfer(source,null,span,signal,false,budget=budget)
                    else FileOutputStream(dst).use{out->transfer(source,out,span,signal,false,freshSpan=true,budget=budget);out.fd.sync()}
                }
                id
            }
            // Decryption has consumed the authenticated terminator. Publish
            // only after it, without replacing an incumbent or prior vault.
            signal.throwIfCanceled();sync(stage);val dest=file(base,id)
            if(dest.exists()){
                require(Files.isDirectory(dest.toPath(),LinkOption.NOFOLLOW_LINKS))
                // Repair exact immutable content transactionally, retaining
                // the existing vault if an interruption occurs mid-repair.
                val marker=JSONObject(NexusGenesisInput.exact(bounded(file(stage,"capsule.json"),META),META))
                val packets=(0..1).map{index->readPacket(file(stage,namedRole(index))).also{voiceRole(it,current,origin,index)}}
                require(id==voiceId(marker,packets));inspectVoiceVault(dest,packets,budget)
                fun repairMeta(from:File,to:File,max:Int){val raw=bounded(from,max);NexusCheckpointAdoption.repair(from,to){NexusCheckpointAdoption.identical(it,raw)}}
                repairMeta(file(stage,"capsule.json"),file(dest,"capsule.json"),META)
                for(index in 0..1){
                    val from=file(stage,namedRole(index));val to=file(dest,namedRole(index))
                    require(Files.isDirectory(to.toPath(),LinkOption.NOFOLLOW_LINKS)||to.mkdir())
                    repairMeta(file(from,"capsule.json"),file(to,"capsule.json"),META)
                    repairMeta(file(from,"request.json"),file(to,"request.json"),NexusJournalWire.request)
                    repairMeta(file(from,"progress.json"),file(to,"progress.json"),NexusJournalWire.progress);sync(to)
                }
                for(span in union(packets)){
                    val from=spanFile(stage,span);val to=spanFile(dest,span)
                    if(!intact(to,span,budget))NexusCheckpointAdoption.repair(from,to){intact(it,span,budget)}
                }
                sync(dest)
            }else require(stage.renameTo(dest))
            sync(base)
            return openVoiceVault(c,current,origin,id)
        }finally{staging.close()}
    }

    private fun saveVoicePointer(base:File,name:String,row:JSONObject){
        val target=AtomicFile(file(base,name));val out=target.startWrite()
        try{out.write(p.utf8(row.toString()));target.finishWrite(out)}catch(t:Throwable){target.failWrite(out);throw t}
        sync(base)
    }
    private fun voiceProofName(current:NexusIntegratedExecutables.Revision)="${hash(current.binding.sha)}.voice-recovery.json"
    private fun proofBytes(body:JSONObject)=p.utf8("nexus.voice-portable-candidate-proof/1\n"+p.canonical(body))
    private fun signedVoiceProof(c:Context,current:NexusIntegratedExecutables.Revision):JSONObject?{
        val target=AtomicFile(file(root(c),voiceProofName(current)))
        if(!target.baseFile.exists()&&!File(target.baseFile.path+".bak").exists())return null
        val result=target.openRead().use{inp->
            require(inp.channel.size() in 1L..META.toLong());JSONObject(NexusGenesisInput.exact(inp.readBytes(),META))
        }
        fields(result,"body","signature");val body=result.getJSONObject("body")
        val signature=result.getString("signature")
        require(signature.matches(Regex("[0-9a-f]{128,160}"))&&signature.length%2==0)
        require(java.security.Signature.getInstance("SHA256withECDSA").run{
            initVerify(NexusExecutableKeys.operator());update(proofBytes(body));verify(signature.chunked(2).map{it.toInt(16).toByte()}.toByteArray())
        })
        require(body.getString("schema")=="nexus.voice-portable-candidate-proof/1"&&body.getBoolean("authenticatedRoundTrip")&&
            body.getBoolean("nativeWarmBankReadback")&&!body.getBoolean("activationAuthorized"))
        hash(body.getString("capsule"));hash(body.getString("nativeReceiptSha256"));return result
    }
    private fun candidateProof(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject):JSONObject?{
        val body=signedVoiceProof(c,current)?.getJSONObject("body")?:return null
        require(p.same(body.getJSONObject("binding"),voiceMarker(current,origin))&&
            body.getString("lineageSha256")==p.digest(p.canonical(origin.getJSONArray("lineage")))&&
            body.getString("successorSha256")==p.digest(origin.getJSONArray("lineage").getJSONObject(0).getJSONObject("voiceAcousticSuccessor")))
        return body
    }
    /** Final registry admission independently reopens the signed durable
     * qualification and both exact authenticated transport headers. A proof
     * for a different candidate, historical pair or comparison is invalid. */
    internal fun requireQualifiedVoiceCandidate(c:Context,current:NexusIntegratedExecutables.Revision,journal:JSONObject,claim:JSONObject,signal:CancellationSignal){
        val retained=checkNotNull(signedVoiceProof(c,current));require(p.same(retained,claim))
        val body=retained.getJSONObject("body");val marker=body.getJSONObject("binding")
        require(current.candidate&&current.binding.profile=="E06"&&marker.getString("sourceSha256")==current.binding.sha&&
            marker.getString("sourceRevision")==current.binding.revision&&marker.getString("namespace")==current.binding.namespace&&
            marker.getString("modelRevision")==journal.getString("voiceSuccessorModel")&&
            body.getString("successorSha256")==p.digest(journal.getJSONObject("voiceAcousticSuccessor")))
        val vault=file(root(c),body.getString("capsule"));require(Files.isDirectory(vault.toPath(),LinkOption.NOFOLLOW_LINKS))
        require(p.same(JSONObject(NexusGenesisInput.exact(bounded(file(vault,"capsule.json"),META),META)),marker))
        val lineage=journal.getJSONObject("voiceAcousticSuccessor")
        val packets=(0..1).map{index->readPacket(file(vault,namedRole(index))).also{packet->
            val expected=lineage.getJSONObject(if(index==0)"incumbent" else "component")
            require(packet.metadata.getString("historicalJob")==expected.getString("job")&&packet.approval==null&&
                packet.metadata.getString("historicalSignerSha256")==lineage.getJSONObject("component").getString("signerSha256"))
            for(k in listOf("requestSha256","checkpointSha256"))require(packet.metadata.getString(k)==expected.getString(k))
            for(k in listOf("namespace","sourceRevision","sourceSha256"))require(packet.metadata.getString(k)==marker.getString(k))
            validateTransport(packet,"E06",acoustic=index==1)
        }}
        require(vault.name==voiceId(marker,packets))
        val budget=RestoreBudget(c,vault,signal);inspectVoiceVault(vault,packets,budget)
        for(span in union(packets))require(intact(spanFile(vault,span),span,budget)){"The qualified portable bank is no longer intact"}
    }
    /** Candidate qualification is independent of the selected operational
     * capsule. Stream the genuine encrypted transport through bounded RAM,
     * authenticate its terminator, retain a content-addressed shared vault,
     * and recover both optimizer parents into a disposable isolated bank.
     * No learning job is published or selected, no existing edition changed. */
    internal fun qualifyVoiceCandidate(c:Context,pin:NexusPrivateReviewSource.Binding,journal:JSONObject,suite:JSONObject,signal:CancellationSignal):JSONObject{
        require(pin.profile=="E06"&&suite.getBoolean("activate"))
        val candidate=NexusIntegratedExecutables.candidates(c,"E06").single{it.binding==pin&&it.candidate}
        val origin=NexusVisualKnowledge.comparison(c,pin,signal,suite){native->
            NexusJournalWire.decode(native.request(JSONObject().put("method","nativeLearningOrigin").put("expected",pin.revision).toString()).toByteArray(Charsets.UTF_8),NexusJournalWire.progress)
        }
        require(origin.getString("modelRevision")==journal.getString("voiceSuccessorModel")&&
            p.same(origin.getJSONArray("lineage").getJSONObject(0).getJSONObject("voiceAcousticSuccessor"),journal.getJSONObject("voiceAcousticSuccessor")))
        // A prior valid proof remains evidence of the original qualification,
        // but the vault is reopened on every subsequent comparison, never
        // treating historical success as present availability.
        val known=candidateProof(c,candidate,origin)
        val retained=if(known!=null)openVoiceVault(c,candidate,origin,known.getString("capsule")) else {
            val entries=voicePair(c,candidate,origin,signal)
            val input=java.io.PipedInputStream(256*1024);val output=java.io.PipedOutputStream(input)
            val random=java.security.SecureRandom();val password=CharArray(48){('a'.code+random.nextInt(26)).toChar()}
            val failed=java.util.concurrent.atomic.AtomicReference<Throwable?>()
            val writer=kotlin.concurrent.thread(start=true,isDaemon=true,name="voice-candidate-capsule"){
                try{output.use{writeVoiceArchive(voiceMarker(candidate,origin),entries,it,password,signal)}}
                catch(t:Throwable){failed.set(t)}finally{runCatching{output.close()}}
            }
            try{
                val result=input.use{retainVoice(c,candidate,origin,it,password,signal,null,entries)}
                writer.join();failed.get()?.let{throw it};result
            }finally{runCatching{input.close()};runCatching{output.close()};writer.join();password.fill('\u0000')}
        }
        val packets=retained.second;val extent=voiceExtent(packets,union(packets))
        val maximum=packets.maxOf{NexusCreatorSpans.maximum(NexusJournalWire.decode(it.request,NexusJournalWire.request))}
        require(extent<=maximum){"Existing numerical storage grant cannot contain both exact historical journals"}
        val base=root(c);val budget=RestoreBudget(c,base,signal)
        val temporary=NexusPortableStage.open(base,signal::throwIfCanceled){budget.write(4096)}
        try{
            val components=file(temporary.directory,"nexus-creator-components");require(components.mkdir())
            val job=java.util.UUID.randomUUID().toString();val spans=file(file(components,job),"spans");require(spans.mkdirs())
            val key=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(packets[0].metadata.getString("publicSpki"),512)))
            val raw=recoverVoiceVault(c,candidate,origin,retained,job,spans,key,maximum,signal)
            val receipt=NexusJournalWire.decode(raw,NexusJournalWire.progress)
            require(NexusLearningRecovery.requireReceipt(receipt)&&receipt.getString("job")==job&&receipt.getString("sourceRevision")==pin.revision)
            val proof=JSONObject().put("schema","nexus.voice-portable-candidate-proof/1").put("binding",voiceMarker(candidate,origin))
                .put("capsule",retained.first.name).put("lineageSha256",p.digest(p.canonical(origin.getJSONArray("lineage"))))
                .put("successorSha256",p.digest(journal.getJSONObject("voiceAcousticSuccessor")))
                .put("nativeReceiptSha256",digest(raw)).put("authenticatedRoundTrip",true).put("nativeWarmBankReadback",true)
                .put("activationAuthorized",false).put("verifiedAt",System.currentTimeMillis())
            val envelope=JSONObject().put("body",proof).put("signature",p.hex(NexusExecutableKeys.sign(proofBytes(proof))))
            signal.throwIfCanceled();saveVoicePointer(base,voiceProofName(candidate),envelope)
            return envelope
        }finally{temporary.close()}
    }

    /** Restore into two disposable private journal aliases, never into
     * the original job directories. The native operation validates complete
     * historical graphs and both page banks, recomputes the signed composite
     * model, and re-enrolls only the resulting warm numerical state. */
    internal fun recoverVoice(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject,job:String,spans:File,
                              enrolled:PublicKey,maximum:Long,signal:CancellationSignal):ByteArray?{
        val retained=retainedVoice(c,current,origin)?:return null
        return recoverVoiceVault(c,current,origin,retained,job,spans,enrolled,maximum,signal)
    }
    private fun recoverVoiceVault(c:Context,current:NexusIntegratedExecutables.Revision,origin:JSONObject,
                                  retained:Pair<File,List<Packet>>,job:String,spans:File,enrolled:PublicKey,maximum:Long,
                                  signal:CancellationSignal):ByteArray{
        val (vault,packets)=retained
        val all=union(packets);require(voiceExtent(packets,all)<=maximum)
        val work=checkNotNull(spans.parentFile);val budget=RestoreBudget(c,work,signal)
        inspectVoiceVault(vault,packets,budget)
        val staging=NexusPortableStage.open(work,signal::throwIfCanceled){budget.write(4096)}
        try{
            val components=file(staging.directory,"nexus-creator-components");require(components.mkdir())
            val dirs=packets.map{packet->
                val id=packet.metadata.getString("historicalJob");require(p.uuid.matches(id)&&id!=job)
                val dir=file(file(components,id),"spans");require(dir.mkdirs())
                require(file(dir,"LOCK").createNewFile());dir
            }
            require(dirs[0]!=dirs[1])
            // Every immutable span is verified once before aliasing. Both
            // signed rosters are then independently checked in native reopen.
            for(span in all){
                val src=spanFile(vault,span);require(intact(src,span,budget))
                var reusable=src
                for(index in 0..1){
                    if(packets[index].spans.binarySearchBy(span.sha){it.sha}<0)continue
                    val dst=spanFile(dirs[index],span)
                    if(!link(reusable,dst)){
                        FileOutputStream(dst).use{out->src.inputStream().use{transfer(it,out,span,signal,true,freshSpan=true,budget=budget)};out.fd.sync()}
                        reusable=dst
                    }
                    // These exact private numerical pages can be shared by
                    // native copy-on-write recovery, never edited in place.
                    android.system.Os.chmod(dst.path,256)
                }
            }
            dirs.forEach(::sync)
            val a=packets[0];val b=packets[1]
            val key=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(a.metadata.getString("publicSpki"),512)))
            require(key.encoded.contentEquals(decode(b.metadata.getString("publicSpki"),512)))
            fun signature(packet:Packet,name:String)=decode(packet.metadata.getString(name),128)
            fun max(packet:Packet)=NexusCreatorSpans.maximum(NexusJournalWire.decode(packet.request,NexusJournalWire.request))
            signal.throwIfCanceled()
            val byte=ByteArray::class.java;val long=java.lang.Long.TYPE
            val types=arrayOf(byte,byte,byte,byte,File::class.java,long,byte,byte,byte,byte,File::class.java,long,
                PublicKey::class.java,PublicKey::class.java,File::class.java,long,String::class.java,String::class.java,String::class.java,String::class.java)
            val args=arrayOf<Any>(a.request,signature(a,"requestSignature"),a.progress,signature(a,"progressSignature"),
                dirs[0],max(a),b.request,signature(b,"requestSignature"),b.progress,signature(b,"progressSignature"),dirs[1],max(b),key,enrolled,
                spans,maximum,job,current.binding.namespace,current.binding.revision,origin.getString("modelRevision"))
            val raw=InitialAcquisition::class.java.getDeclaredMethod("recoverVoiceSuccessorPortable",*types).invoke(null,*args) as ByteArray
            val receipt=NexusJournalWire.decode(raw,NexusJournalWire.progress)
            require(receipt.getString("recoveryClass")=="verified-composite-voice-exact-optimizer"&&
                p.canonical(receipt.getJSONArray("sourceLineage"))==p.canonical(origin.getJSONArray("lineage"))&&
                p.same(receipt.getJSONObject("sourceParameterAcquisition"),origin.getJSONObject("parameter_acquisition"))&&
                receipt.getJSONObject("reenrollment").getString("enrolledSignerSha256")==digest(enrolled.encoded))
            val bank=receipt.getJSONObject("parameters");val expected=origin.getJSONObject("parameters")
            require(bank.length()==expected.length())
            for(name in bank.keys())require(bank.getJSONObject(name).getJSONObject("tensor").getString("sha256")==
                expected.getJSONObject(name.removePrefix("parameter/")).getString("sha256"))
            signal.throwIfCanceled();return raw
        }finally{staging.close()}
    }

    /** Transport salts/nonces must not create another retained logical copy.
     * This key is used only for verified packets, then all payload bindings
     * are independently rechecked before selecting an existing directory. */
    private fun retainedId(packet:Packet):String =
        digest(p.utf8("nexus.portable-learning-retained/1\n"+p.canonical(packet.metadata)))

    /** A matching signed manifest can survive a killed import with a
     * missing or damaged numerical entry. Repair only a private alias under
     * this job; preserve an intact alias even if the vault is now damaged. */
    private fun restoreAlias(base:File,vault:File,target:File,span:Span,budget:RestoreBudget){
        val dst=spanFile(target,span)
        if(intact(dst,span,budget))return
        val source=spanFile(vault,span)
        require(Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS)){
            "Restore the matching encrypted checkpoint to supply a missing optimizer span."
        }
        val staging=NexusPortableStage.open(base,budget.signal::throwIfCanceled){budget.write(4096)}
        val stage=staging.directory
        try{
            val ready=spanFile(stage,span)
            if(!link(source,ready)){
                FileOutputStream(ready).use{out->
                    source.inputStream().use{transfer(it,out,span,budget.signal,true,freshSpan=true,budget=budget)}
                    out.fd.sync()
                }
            }
            NexusCheckpointAdoption.repair(ready,dst){intact(it,span,budget)}
            sync(target)
        }finally{staging.close()}
    }

    internal fun branchGrant(unique:Long,references:Long):Long{
        require(unique>0&&references>=unique)
        // Native verifies each reference, even aliases of the same zero
        // span. Only the storage census uses distinct content addresses.
        return Math.addExact(100000L,Math.addExact(Math.multiplyExact(unique,8L),Math.multiplyExact(references,8L)))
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
            val budget=RestoreBudget(c,base,signal)
            val staging=NexusPortableStage.open(base,signal::throwIfCanceled){
                budget.write(packet.request.size.toLong()+packet.progress.size+(packet.approval?.size?:0)+META)
            }
            val stage=staging.directory
            try {
                persist(file(stage,"request.json"),packet.request);persist(file(stage,"progress.json"),packet.progress)
                packet.approval?.let{persist(file(stage,"approval.json"),it)}
                for(span in packet.spans){
                    val source=spanFile(vault,span);require(Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS))
                    signal.throwIfCanceled()
                    val dest=spanFile(stage,span)
                    if(!link(source,dest)){
                        FileOutputStream(dest).use{out->
                            source.inputStream().use{transfer(it,out,span,signal,true,freshSpan=true,budget=budget)}
                            out.fd.sync()
                        }
                    }
                }
                sync(stage);signal.throwIfCanceled();require(stage.renameTo(target));sync(base)
            }finally{staging.close()}
        }
        require(bounded(file(target,"request.json"),NexusJournalWire.request).contentEquals(packet.request)&&
            bounded(file(target,"progress.json"),NexusJournalWire.progress).contentEquals(packet.progress))
        packet.approval?.let{require(bounded(file(target,"approval.json"),1 shl 20).contentEquals(it))}
        val readBudget=RestoreBudget(c,base,signal)
        inspectSlot(target,packet,false,readBudget)
        var privateSharing=true
        for(span in packet.spans){
            readBudget.tick()
            restoreAlias(base,vault,target,span,readBudget)
            val payload=spanFile(target,span)
            try{android.system.Os.chmod(payload.path,256)} // 0400
            catch(_:android.system.ErrnoException){privateSharing=false}
        }
        sync(target)
        readBudget.tick()
        val grant=JSONObject().put("directory",target.absolutePath)
            .put("historicalSignerSha256",packet.metadata.getString("historicalSignerSha256"))
            .put("enrolledSignerSha256",digest(enrolledKey.encoded)).put("signaturesVerified",true)
            .put("signatureAlgorithm","SHA256withECDSA-P256")
        if(privateSharing)grant.put("spanPolicy","private-readonly-copy-on-write/1")
        return Prepared(grant,branchGrant(packet.spans.size.toLong(),packet.references))
    }
}
