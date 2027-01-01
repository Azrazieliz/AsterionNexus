package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** A separately owner-selected native revision, not a model or corpus route.
 * Materialize only the reachable signed closure of that exact revision. An
 * appended physical source, prior revisions, task grants and private paths are
 * never sent to the peer. The package is temporary until consent is revoked. */
internal object NexusControlPortableRevision {
    private val p=NexusCorpusProtocol
    val profiles=setOf("K02","K03","K04","K05","K06","E01","E02","E03","E04","E05","E06","E07","E09")
    private const val ROOT="control-portable-revisions"
    private const val PAD=1L shl 20
    const val TYPE_PREFIX="native."
    data class Origin(val source:NexusPrivateReviewSource.Binding,val temporary:String,val closure:String){
        init{NexusPrivateReviewSource.validate(source);require(source.profile in profiles&&source.kind==(if(source.profile.startsWith("K"))"knowledge" else "integrated"));require(p.uuid.matches(temporary)&&p.sha.matches(closure))}
        val locator=p.digest("nexus.control.portable/1:"+source.profile+":"+source.namespace)
        fun json()=JSONObject().put("kind",source.kind).put("key",source.key).put("namespace",source.namespace)
            .put("profile",source.profile).put("revision",source.revision).put("sha256",source.sha).put("bytes",source.bytes)
            .put("temporary",temporary).put("closure",closure)
        companion object{fun read(j:JSONObject)=Origin(NexusPrivateReviewSource.Binding(j.getString("kind"),j.getString("key"),j.getString("namespace"),j.getString("profile"),j.getString("revision"),j.getString("sha256"),j.getLong("bytes")),j.getString("temporary"),j.getString("closure"))}
    }
    private data class Source(val pin:NexusPrivateReviewSource.Binding,val file:File,val manifest:String,val grant:NexusNativeTaskOptions.Admission)
    data class Summary(val manifest:String,val closure:String,val chunks:Long,val evidence:Int,val exports:Int)
    data class Offer(val pin:NexusControlSources.Pin,val summary:Summary)
    private fun root(base:File)=File(base.canonicalFile,ROOT).also{require(it.canonicalFile==it)}
    private fun temporary(base:File,id:String):File{require(p.uuid.matches(id));return File(root(base),"$id.asterion").also{require(it.canonicalFile==it)}}
    private fun remove(base:File,id:String){runCatching{temporary(base,id).let{if(it.isFile)it.delete()}}}
    fun abandon(base:File,pin:NexusControlSources.Pin){pin.portable?.let{remove(base,it.temporary)}}
    fun retire(base:File,items:List<ControlItem>){items.filter{it.type.startsWith(TYPE_PREFIX)}.forEach{item->runCatching{abandon(base,NexusControlLibraryProvider.matched(item))}}}
    private fun source(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal?):Source{
        NexusPrivateReviewSource.validate(pin);require(pin.profile in profiles)
        if(pin.kind=="knowledge"){
            val row=NexusKnowledgeFiles.resolve(c,pin.namespace,pin.sha)
            require(NexusKnowledgeFiles.binding(row)==pin)
            return Source(pin,NexusKnowledgeFiles.file(c,pin,signal),row.getString("manifestChunk"),NexusKnowledgeFiles.admission(c,pin))
        }
        require(pin.kind=="integrated"&&NexusIntegratedExecutables.retainedBinding(c,pin.profile,pin.sha)==pin)
        val edition=NexusIntegratedExecutables.retained(c,pin);require(!edition.candidate)
        return Source(pin,NexusIntegratedExecutables.file(c,pin,signal?:CancellationSignal()),edition.manifest,edition.admission)
    }
    private fun <T> read(c:Context,s:Source,f:File,sha:String,output:Long,signal:CancellationSignal?,body:(NativePackage)->T):T{
        signal?.throwIfCanceled();val budget=NexusNativeTaskOptions.sessionBudget(s.grant)
        fun cap(key:String,value:Long){budget.put(key,minOf(value,budget.getLong(key)))}
        cap("work",1_000_000_000L);cap("memory_bytes",128L shl 20);cap("read_bytes",NexusControlSources.MAX_BYTES);cap("output_bytes",output)
        val options=p.copy(s.grant.trust).put("preservedBaselineSha256",sha).put("revision",s.pin.revision)
            .put("compute",false).put("edit",false).put("budget",budget)
        NexusNativeHost.initialize(c);NexusResidentBudget.requireOpening(c,options)
        return NativePackage(f,options.toString()).use{native->signal?.setOnCancelListener(native::cancel);try{signal?.throwIfCanceled();body(native)}finally{signal?.setOnCancelListener(null)}}
    }
    private fun inspect(native:NativePackage,s:Source,sha:String,bytes:Long,portable:Boolean,check:()->Unit):Summary{
        val pin=s.pin
        fun exact(row:JSONObject)=row.get("profile")==pin.profile&&row.get("namespace")==pin.namespace&&row.get("revision")==pin.revision
        fun call(method:String,extra:JSONObject=JSONObject()):JSONObject{check();return JSONObject(native.request(extra.put("method",method).put("namespace",pin.namespace).put("revision",pin.revision).toString()))}
        val caps=call("capabilities");require(exact(caps)&&caps.get("protocol")=="asterion.native/1"&&caps.get("authority")=="Authorized"&&
            caps.get("preservedBaselineSha256")==sha&&caps.get("compute")==false&&caps.get("edit")==false&&caps.get("tasks")==false)
        val info=call("inspect");require(exact(info)&&info.optJSONObject("discovery")?.has("privateClinicalDraft")!=true)
        val observation=call("verifyClosure",JSONObject().put("history",true).put("includeOptional",false).put("semanticTables",true).put("maximumClosureBytes",NexusControlSources.MAX_BYTES))
        val report=observation.getJSONObject("report");val closure=observation.getJSONObject("closure")
        require(observation.get("complete")==true&&exact(report)&&report.get("authority")=="authorized-for-observation"&&
            report.get("signedManifestChunk")==s.manifest&&report.getLong("physicalBytes")==bytes&&report.get("mechanismsExecuted")==false&&
            closure.get("complete")==true&&closure.get("includeOptional")==false&&closure.get("includeReplay")==true&&closure.getLong("chunks")>0)
        if(portable)require(report.getLong("committedBytes")==bytes&&report.getLong("ignoredTailBytes")==0L&&report.get("retainedLogicalRevision")==false)
        for(name in listOf("objects","mechanisms")){val table=observation.getJSONObject("semanticTables").getJSONObject(name);require(table.get("complete")==true&&table.getLong("entries")>0)}
        val metadata=call("nativeQuery",JSONObject().put("operation","manifestMetadata").put("manifestChunk",s.manifest))
        require(exact(metadata)&&metadata.get("manifestChunk")==s.manifest&&metadata.get("complete")==true&&metadata.get("canonicalMutation")==false)
        // Missing dependencies are never silently ignored. The same read-only
        // closure must also reopen without a foreign mounted source below.
        val valid=call("derivativeValidate");require(valid.get("revision")==pin.revision&&valid.get("profile")==pin.profile&&valid.get("state")=="structurally-admissible"&&valid.getJSONArray("failures").length()==0)
        val digest=closure.getString("closureDigest");require(p.sha.matches(digest))
        return Summary(s.manifest,digest,closure.getLong("chunks"),metadata.getJSONArray("evidenceRoots").length(),metadata.getJSONObject("exports").length())
    }
    private fun digest(file:File,check:()->Unit):String{val d=MessageDigest.getInstance("SHA-256");val b=ByteArray(128*1024);file.inputStream().use{input->while(true){check();val n=input.read(b);if(n<0)break;require(n>0);d.update(b,0,n)}};return p.hex(d.digest())}
    private fun first(file:File,manifest:String){RandomAccessFile(file,"r").use{r->require(r.length()>112);r.seek(r.length()-112);val trailer=ByteArray(112);r.readFully(trailer);NexusFirstRevision.firstTrailer(trailer,r.length(),manifest)}}
    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Offer{
        NexusPhoneBudget.ready(c,signal);val s=source(c,pin,signal)
        require(digest(s.file,signal::throwIfCanceled)==pin.sha)
        val base=c.noBackupFilesDir;val dir=root(base);require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val before=System.currentTimeMillis()-2*NexusControlGrants.MAX_AGE_MS
        java.nio.file.Files.newDirectoryStream(dir.toPath(),"*.asterion").use{entries->for(entry in entries){val old=entry.toFile();if(p.uuid.matches(old.nameWithoutExtension)&&old.canonicalFile==old&&old.lastModified() in 1L until before)remove(base,old.nameWithoutExtension)}}
        val scratch=requireNotNull(NexusNativeTaskOptions.scratchGrant(s.grant,NexusPhoneBudget.spendable(dir)))
        val maximum=minOf(scratch.storageBytes,scratch.writeBytes,NexusControlSources.MAX_BYTES,s.grant.resources.getLong("output_bytes")-PAD)
        require(maximum>=200);val id=UUID.randomUUID().toString();val out=temporary(base,id);require(!out.exists());var prepared=false
        try{
            val summary=read(c,s,s.file,pin.sha,maximum+PAD,signal){native->
                val facts=inspect(native,s,pin.sha,pin.bytes,false,signal::throwIfCanceled)
                val request=JSONObject().put("method","nativeMaterializePortable").put("namespace",pin.namespace).put("revision",pin.revision)
                    .put("materializationGrant",true).put("materializationRoot",dir.path).put("path",out.path).put("maximumPortableBytes",maximum)
                val proof=JSONObject(native.request(request.toString()))
                require(proof.get("state")=="native_portable_materialization"&&proof.get("namespace")==pin.namespace&&proof.get("revision")==pin.revision&&proof.get("manifestChunk")==facts.manifest&&proof.get("sourceUnchanged")==true&&proof.get("includedReplay")==true&&proof.get("includedOptional")==false&&out.isFile&&out.canonicalFile==out&&out.length() in 200L..maximum&&proof.getLong("bytes")==out.length());facts
            }
            signal.throwIfCanceled();val sha=digest(out,signal::throwIfCanceled);first(out,s.manifest)
            require(read(c,s,out,sha,16L shl 20,signal){inspect(it,s,sha,out.length(),true,signal::throwIfCanceled)}==summary)
            val origin=Origin(pin,id,summary.closure)
            val exported=NexusControlSources.Pin(pin.revision,TYPE_PREFIX+pin.profile,out.length(),sha,NexusAsterionPackage.MIME,
                pin.profile+" · exact portable revision",origin.locator,s.manifest,portable=origin)
            signal.throwIfCanceled();return Offer(exported,summary).also{prepared=true}
        }finally{if(!prepared)remove(base,id)}
    }
    fun open(c:Context,pin:NexusControlSources.Pin,check:()->Unit):NexusControlSources.Session{
        val origin=requireNotNull(pin.portable);val s=source(c,origin.source,null);require(s.manifest==pin.anchor&&pin.revision==s.pin.revision)
        val file=temporary(c.noBackupFilesDir,origin.temporary);val bytes=s.file.length();val stamp=s.file.lastModified()
        fun current(){require(file.canonicalFile==file&&file.isFile&&file.length()==pin.bytes&&s.file.canonicalFile==s.file&&s.file.isFile&&s.file.length()==bytes&&s.file.lastModified()==stamp)}
        current();require(digest(s.file,check)==s.pin.sha);check();first(file,s.manifest)
        read(c,s,file,pin.sha256,16L shl 20,null){require(inspect(it,s,pin.sha256,pin.bytes,true,check).closure==origin.closure)}
        check();return NexusControlSources.Session.open(file.inputStream(),pin,check,::current)
    }
}
