package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/**
 * A Library hit is a locator, not authority. E09 may have appended to a
 * physical parent. Never send that container: an exact revision is not
 * consent to superseded content. Ask Files for the current signed closure
 * only, under a separate, explicit owner preparation step. No signing,
 * execution, acquisition, correspondence inference or publication here.
 */
internal object NexusControlKnowledge {
    private val p=NexusCorpusProtocol
    private val files=NexusKnowledgeFiles
    private const val ROOT="control-character-projections"
    private const val PAD=1L shl 20

    /** Private selection only. No local locator appears in a descriptor. */
    data class Origin(val namespace:String,val source:String,val temporary:String,val closure:String){
        init{
            require(p.uuid.matches(namespace)&&p.uuid.matches(temporary)&&p.sha.matches(source)&&p.sha.matches(closure))
        }
        val locator=p.digest("nexus.control.k01.library/1:"+namespace)
        fun json()=JSONObject().put("namespace",namespace).put("source",source)
            .put("temporary",temporary).put("closure",closure)
        companion object {
            fun read(row:JSONObject)=Origin(row.getString("namespace"),row.getString("source"),
                row.getString("temporary"),row.getString("closure"))
        }
    }
    data class Summary(val title:String,val manifest:String,val closure:String,val evidence:Int)
    data class Offer(val pin:NexusControlSources.Pin,val facts:Summary,val originalBytes:Long,val project:String?)
    private data class Source(val row:JSONObject,val file:File,val grant:NexusNativeTaskOptions.Admission)
    private fun root(base:File)=File(base.canonicalFile,ROOT).also{require(it.canonicalFile==it)}
    private fun temporary(base:File,key:String):File{
        require(p.uuid.matches(key))
        return File(root(base),"$key.asterion").also{require(it.canonicalFile==it)}
    }
    private fun remove(base:File,token:String){
        runCatching{temporary(base,token).let{if(it.isFile)it.delete()}}
    }
    fun abandon(base:File,pin:NexusControlSources.Pin){pin.knowledge?.let{remove(base,it.temporary)}}
    fun retire(base:File,items:List<ControlItem>){
        for(item in items)if(item.type=="K01")runCatching{
            val pin=NexusControlSources.parse(JSONObject(item.sourcePin))
            if(pin.itemId==item.itemId&&pin.revision==item.revision&&pin.sha256==item.sha256)abandon(base,pin)
        }
    }

    private fun source(c:Context,namespace:String,sha:String):Source{
        val row=files.resolve(c,namespace,sha)
        val pin=files.binding(row)
        require(pin.profile=="K01"&&pin.namespace==namespace&&pin.sha==sha&&pin.bytes in 200L..NexusControlSources.MAX_BYTES)
        require(!row.optBoolean("vocalEvidence")&&!row.optBoolean("visual")&&row.getJSONArray("pins").length()==0)
        val admission=files.admission(c,pin)
        val producer=NexusIntegratedExecutables.retainedBinding(c,"E09",row.getString("producerSha256"))
        require(producer.namespace==row.getString("producer")&&producer.revision==row.getString("producerRevision"))
        val e09=NexusIntegratedExecutables.retained(c,producer)
        require(!e09.candidate)
        // No caller-provided trust or signing key. This first promotion
        // profile admits only the retained integrated creator's own root.
        val trust=admission.trust.getJSONObject("trustedKeys")
        val keys=trust.getJSONArray(namespace)
        require(trust.length()==1&&keys.length()==1)
        val signer=keys.getString(0)
        val owners=e09.admission.trust.getJSONObject("trustedKeys").getJSONArray(producer.namespace)
        require(p.sha.matches(signer)&&(0 until owners.length()).any{owners.getString(it)==signer})
        for(roots in listOf(admission.trust,e09.admission.trust))roots.optJSONArray("revokedKeys")?.let{revoked->
            require((0 until revoked.length()).none{revoked.getString(it).equals(signer,true)})
        }
        return Source(row,files.file(c,pin),admission)
    }

    internal fun producer(row:JSONObject,discovery:JSONObject){
        require(discovery.keys().asSequence().toSet()==setOf("knowledgeProducer"))
        val origin=discovery.getJSONObject("knowledgeProducer")
        require(origin.keys().asSequence().toSet()==setOf("namespace","revision","sha256","resultSha256"))
        require(p.uuid.matches(origin.getString("namespace"))&&origin.get("namespace")==row.get("producer")&&
            origin.get("revision")==row.get("producerRevision")&&origin.get("sha256")==row.get("producerSha256"))
        for(k in listOf("revision","sha256","resultSha256"))require(p.sha.matches(origin.getString(k)))
        if(row.has("proposalId")||row.has("resultSha256"))require(origin.get("resultSha256")==row.get("resultSha256"))
    }

    internal fun admission(report:JSONObject,metadata:JSONObject):String{
        require(report.get("state")=="structurally-admissible"&&report.getJSONArray("failures").length()==0)
        val voice=report.getJSONObject("vocalAvailability")
        require(voice.get("scope")=="actual-retained-content-and-bindings"&&voice.getLong("sampleCount")==0L&&
            voice.get("playbackAvailable")==false&&voice.get("identityRealizationAvailable")==false)
        require(metadata.get("complete")==true&&metadata.get("canonicalMutation")==false&&
            metadata.get("observation")=="actual-signed-manifest"&&metadata.getJSONArray("dependencies").length()==0)
        require(metadata.getJSONObject("exports").keys().asSequence().none{
            (it.startsWith("character.voice")&&it!="character.voice.status")||it in setOf("character.observations","character.appearance","character.compare")
        })
        return voice.getString("canonicalIdentity").also{require(it.isNotBlank()&&it.none{ch->ch.isISOControl()})}
    }

    private fun inspect(native:NativePackage,row:JSONObject,sha:String,bytes:Long,check:()->Unit):Summary{
        val namespace=row.getString("namespace");val revision=row.getString("revision")
        val manifest=row.getString("manifestChunk");require(p.sha.matches(manifest))
        fun exact(j:JSONObject)=j.get("namespace")==namespace&&j.get("revision")==revision&&j.get("profile")=="K01"
        fun call(method:String,extra:JSONObject=JSONObject()):JSONObject{
            check()
            return JSONObject(native.request(extra.put("method",method).put("namespace",namespace).put("revision",revision).toString()))
        }
        val caps=call("capabilities")
        require(exact(caps)&&caps.get("protocol")=="asterion.native/1"&&caps.get("authority")=="Authorized"&&
            caps.get("preservedBaselineSha256")==sha&&caps.get("edit")==false&&caps.get("compute")==false&&caps.get("tasks")==false)
        val info=call("inspect")
        require(exact(info));producer(row,info.getJSONObject("discovery"))
        val closure=call("verifyClosure",JSONObject().put("history",true).put("includeOptional",false)
            .put("semanticTables",true).put("maximumClosureBytes",NexusControlSources.MAX_BYTES))
        val report=closure.getJSONObject("report");val contents=closure.getJSONObject("closure")
        require(closure.get("complete")==true&&exact(report)&&report.get("signedManifestChunk")==manifest&&
            report.get("authority")=="authorized-for-observation"&&report.getLong("physicalBytes")==bytes&&
            report.getLong("committedBytes")==bytes&&report.getLong("ignoredTailBytes")==0L&&
            report.get("retainedLogicalRevision")==false&&report.get("mechanismsExecuted")==false&&
            contents.get("complete")==true&&contents.get("includeReplay")==true&&contents.get("includeOptional")==false&&
            contents.getLong("chunks")>0&&contents.getLong("pinsChecked")==0L)
        for(name in listOf("objects","mechanisms")){
            val table=closure.getJSONObject("semanticTables").getJSONObject(name)
            require(table.get("complete")==true&&table.getLong("entries")>0)
        }
        val digest=contents.getString("closureDigest");require(p.sha.matches(digest))
        val metadata=call("nativeQuery",JSONObject().put("operation","manifestMetadata").put("manifestChunk",manifest))
        require(exact(metadata)&&metadata.get("manifestChunk")==manifest)
        val validity=call("derivativeValidate")
        require(validity.get("revision")==revision&&validity.get("profile")=="K01")
        val title=admission(validity,metadata)
        val reference=JSONObject().put("profile","K01").put("namespace",namespace).put("revision",revision).put("manifestChunk",manifest)
        require("character.correspondence" in NexusInitialRoutes.read(reference){request->check();native.request(request)})
        return Summary(title,manifest,digest,metadata.getJSONArray("evidenceRoots").length())
    }

    private fun <T> read(c:Context,source:Source,file:File,sha:String,allowance:Long,signal:CancellationSignal?,
                         block:(NativePackage)->T):T{
        signal?.throwIfCanceled()
        val grant=source.grant
        val policy=NexusNativeTaskOptions.sessionBudget(grant)
        fun cap(name:String,n:Long){policy.put(name,minOf(n,policy.getLong(name)))}
        cap("work",1_000_000_000L);cap("read_bytes",NexusControlSources.MAX_BYTES)
        cap("memory_bytes",128L shl 20);cap("output_bytes",allowance)
        val opening=p.copy(grant.trust).put("preservedBaselineSha256",sha)
            .put("compute",false).put("edit",false).put("budget",policy)
        NexusNativeHost.initialize(c)
        NexusResidentBudget.requireOpening(c,opening)
        return NativePackage(file,opening.toString()).use{native->
            signal?.setOnCancelListener(native::cancel)
            try{signal?.throwIfCanceled();block(native)}finally{signal?.setOnCancelListener(null)}
        }
    }

    private fun digest(file:File,check:()->Unit):String{
        val h=MessageDigest.getInstance("SHA-256")
        val block=ByteArray(NexusControlSources.MAX_READ)
        file.inputStream().use{input->
            while(true){
                check()
                val count=input.read(block)
                if(count<0)break
                require(count>0);h.update(block,0,count)
            }
        }
        return p.hex(h.digest())
    }
    private fun portable(file:File,manifest:String){
        RandomAccessFile(file,"r").use{input->
            val total=input.length()
            input.seek(total-112)
            val trailer=ByteArray(112);input.readFully(trailer)
            // Exactly one physical commit. The logical parent digest is
            // signed and retained, but old physical documents are not.
            NexusFirstRevision.firstTrailer(trailer,total,manifest)
        }
    }

    fun prepare(c:Context,selected:NexusResultIndex.Ref,signal:CancellationSignal):Offer{
        require(selected.knowledge&&selected.profile=="K01"&&selected.asset==selected.sha)
        NexusPhoneBudget.ready(c,signal)
        val source=source(c,selected.id,selected.asset)
        require(NexusResultIndex.knowledge(source.row)==selected)
        val base=c.noBackupFilesDir
        val dir=root(base)
        require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        // A process can die before the owner approves or rejects a prepared file.
        // Only remove abandoned, internally named projections beyond the longest
        // possible grant and preparation lifetime, never a Knowledge source.
        val before=System.currentTimeMillis()-2*NexusControlGrants.MAX_AGE_MS
        java.nio.file.Files.newDirectoryStream(dir.toPath(),"*.asterion").use{entries->
            for(path in entries){
                signal.throwIfCanceled()
                val old=path.toFile()
                if(p.uuid.matches(old.nameWithoutExtension)&&old.canonicalFile==old&&old.lastModified() in 1L until before){
                    remove(base,old.nameWithoutExtension)
                }
            }
        }
        val scratch=requireNotNull(NexusNativeTaskOptions.scratchGrant(source.grant,NexusPhoneBudget.spendable(dir)))
        val maximum=minOf(scratch.storageBytes,scratch.writeBytes,NexusControlSources.MAX_BYTES,
            source.grant.resources.getLong("output_bytes")-PAD)
        require(maximum>=200)
        val temporaryId=UUID.randomUUID().toString()
        val file=temporary(base,temporaryId)
        require(!file.exists())
        var prepared=false
        try{
            val summary=read(c,source,source.file,selected.sha,maximum+PAD,signal){native->
                val facts=inspect(native,source.row,selected.sha,selected.bytes,signal::throwIfCanceled)
                NexusPhoneBudget.ready(c,signal)
                val q=JSONObject().put("method","nativeMaterializePortable")
                    .put("namespace",selected.id).put("revision",selected.revision)
                    .put("materializationGrant",true).put("materializationRoot",dir.path)
                    .put("path",file.path).put("maximumPortableBytes",maximum)
                val proof=JSONObject(native.request(q.toString()))
                require(proof.get("state")=="native_portable_materialization"&&proof.get("namespace")==selected.id&&
                    proof.get("revision")==selected.revision&&proof.get("manifestChunk")==facts.manifest&&
                    proof.get("sourceUnchanged")==true&&proof.get("includedReplay")==true&&proof.get("includedOptional")==false&&
                    file.isFile&&file.canonicalFile==file&&file.length() in 200L..maximum&&proof.getLong("bytes")==file.length())
                facts
            }
            signal.throwIfCanceled()
            val sha=digest(file,signal::throwIfCanceled)
            portable(file,summary.manifest)
            read(c,source,file,sha,16L shl 20,signal){native->
                require(inspect(native,source.row,sha,file.length(),signal::throwIfCanceled)==summary)
            }
            val origin=Origin(selected.id,selected.sha,temporaryId,summary.closure)
            val pin=NexusControlSources.Pin(selected.revision,"K01",file.length(),sha,NexusAsterionPackage.MIME,
                "Character · Library "+selected.id.take(8),origin.locator,p.digest(source.row),knowledge=origin)
            signal.throwIfCanceled()
            return Offer(pin,summary,selected.bytes,selected.project).also{prepared=true}
        }finally{if(!prepared)remove(base,temporaryId)}
    }

    fun open(c:Context,pin:NexusControlSources.Pin,check:()->Unit):NexusControlSources.Session{
        val ref=requireNotNull(pin.knowledge)
        val source=source(c,ref.namespace,ref.source)
        require(p.digest(source.row)==pin.anchor&&source.row.getString("revision")==pin.revision)
        val file=temporary(c.noBackupFilesDir,ref.temporary)
        val bytes=source.file.length();val stamp=source.file.lastModified()
        fun current(){
            require(file.canonicalFile==file&&file.isFile&&file.length()==pin.bytes&&
                source.file.canonicalFile==source.file&&source.file.isFile&&source.file.length()==bytes&&
                source.file.lastModified()==stamp)
        }
        current()
        require(digest(source.file,check)==ref.source)
        check()
        return NexusControlSources.Session.openCharacter(file.inputStream(),pin,check,::current){
            portable(file,source.row.getString("manifestChunk"))
            read(c,source,file,pin.sha256,16L shl 20,null){native->
                require(inspect(native,source.row,pin.sha256,pin.bytes,check).closure==ref.closure)
            }
        }
    }
}
