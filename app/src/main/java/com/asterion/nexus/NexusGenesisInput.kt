package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.PublicKey

/** Only the signed terminal request and the corresponding immutable native
 * spans are inputs. A task label, component study, path or imported lowering
 * cannot substitute for a complete role. */
internal class NexusGenesisInput(private val request:ByteArray,private val requestSignature:ByteArray,
                                 private val progress:ByteArray,private val progressSignature:ByteArray,
                                 private val key:PublicKey,private val spans:File) {
    companion object {
        private val p=NexusCorpusProtocol
        private val bytes=ByteArray::class.java
        private val long=java.lang.Long.TYPE
        private val common=arrayOf(bytes,bytes,bytes,bytes,PublicKey::class.java,File::class.java,long)
        private fun runtime(name:String)=Class.forName("org.asterion.runtime.$name",false,NexusGenesisInput::class.java.classLoader)
        private fun declared(owner:String,name:String,flags:Int,vararg types:Class<*>)=
            runtime(owner).getDeclaredMethod(name,*types).also{require(it.modifiers==flags&&it.returnType==bytes)}
        private val publicStatic=Modifier.PUBLIC or Modifier.STATIC
        private val privateNative=Modifier.PRIVATE or Modifier.STATIC or Modifier.NATIVE
        private fun bridge(name:String,vararg tail:Class<*>)=
            declared("InitialAcquisition",name,publicStatic,*common,*tail)
        private fun inspectMethod()=bridge("inspectFirstStored")
        private fun lowerMethod()=bridge("lowerFirstStored",String::class.java,long,long,String::class.java,OutputStream::class.java)
        private fun verifyMethod()=bridge("verifyFirstStored",bytes,bytes,bytes,bytes,PublicKey::class.java,
            bytes,bytes,PublicKey::class.java)
        private fun pairMethod(name:String,vararg tail:Class<*>)=
            declared("InitialResolverBinding",name,publicStatic,*common,*common,bytes,bytes,PublicKey::class.java,*tail)
        private fun supports(probe:()->Unit)=try{
            probe();true
        }catch(_:ReflectiveOperationException){false}catch(_:LinkageError){false}catch(_:IllegalArgumentException){false}
        catch(_:SecurityException){false}
        fun available()=supports{
            inspectMethod();lowerMethod();verifyMethod()
            declared("InitialAcquisition","genesis0",privateNative,bytes,bytes,bytes,bytes,long,bytes,long,long,bytes,
                OutputStream::class.java,Array<ByteArray>::class.java)
        }
        private fun pairWriter(){
            declared("InitialAcquisition","checked",Modifier.STATIC,bytes,bytes,Integer.TYPE,PublicKey::class.java)
            declared("InitialResolverBinding","lower0",privateNative,bytes,bytes,bytes,long,bytes,bytes,bytes,long,
                bytes,bytes,bytes,OutputStream::class.java)
        }
        /** Presence of the read-only resolver is not a private lowering capability.
         * Never initialize either class. Linked symbols are independently checked at AAR admission. */
        fun pairAvailable(lowering:Boolean)=available()&&supports{
            pairMethod("inspectPairedStored")
            if(lowering){
                pairMethod("lowerPairedStored",OutputStream::class.java)
                pairWriter()
            }
        }
        /** Fresh independent Creator journals use lowerFirstStored, not
         * the historical paired writer. Require the exact admitted artifact
         * declaration rather than inferring direct support from an older
         * generic Genesis bridge. Actual lowering still verifies all bytes. */
        fun directCreatorAvailable()=available()&&supports {
            val marker=runtime("InitialAcquisition").getDeclaredMethod("initialDirectCreatorSchema")
            require(marker.modifiers==publicStatic&&marker.returnType==String::class.java&&
                marker.invoke(null)=="asterion.initial-owned-direct-creator/1")
        }
        /** The embedded E09 uses a signed operational scope, checked
         * journals and the paired writer. It neither consumes nor produces
         * a first-edition Motion witness. Probe that exact entry point. */
        fun operationalCreatorAvailable()=available()&&supports {
            pairMethod("lowerOperationalCreatorStored",OutputStream::class.java)
            pairWriter()
        }
        fun pairVerificationAvailable()=pairAvailable(true)&&supports{
            pairMethod("verifyPairedStored",bytes,bytes,bytes,bytes)
            declared("InitialResolverBinding","verify0",privateNative,bytes,bytes,bytes,long,bytes,bytes,bytes,long,
                bytes,bytes,bytes,bytes,bytes)
        }
        private fun creatorMethod(name:String,vararg tail:Class<*>)=
            pairMethod(name,bytes,bytes,bytes,PublicKey::class.java,*tail)
        fun creatorAvailable()=pairVerificationAvailable()&&supports{
            creatorMethod("lowerCreatorStored",OutputStream::class.java)
            creatorMethod("verifyCreatorStored",bytes,bytes,bytes,bytes)
            declared("InitialResolverBinding","creator0",privateNative,bytes,bytes,bytes,long,bytes,bytes,bytes,long,
                bytes,bytes,bytes,OutputStream::class.java,bytes,bytes,Array<ByteArray>::class.java)
        }
        fun sha(raw:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
        /** Files neutral::Digest::chunk(ChunkKind::NATIVE, bytes), not a bare SHA. */
        fun nativeDigest(size:Long):MessageDigest{
            val domain=p.utf8("chunk/v1/\u0006\u0000")
            fun length(n:Long)=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n).array()
            return MessageDigest.getInstance("SHA-256").apply{
                update(p.utf8("ASTERION\u0000SHA256\u0000"))
                update(length(domain.size.toLong()));update(domain);update(length(size))
            }
        }
        fun exact(raw:ByteArray,maximum:Int):String{
            require(raw.size in 1..maximum)
            return raw.toString(Charsets.UTF_8).also{require(p.utf8(it).contentEquals(raw))}
        }
        fun hash(value:String)=value.also{require(p.sha.matches(it)&&it.any{ch->ch!='0'})}
        fun terminal(request:JSONObject,id:String,profile:String):Int?{
            if(request.optString("job")!=id||request.optString("profile")!=profile||
                request.optString("schema")!="asterion.initial-native-acquisition/2"||
                !profile.matches(Regex("E0[1-9]")))return null
            val proposal=request.getJSONObject("proposal")
            val source=proposal.getJSONObject("architecture").getJSONObject("source")
            if(source.optString("author")!="asterion-developed"||
                source.optString("purpose")!="initial-owned-acquisition")return null
            source.getJSONObject("ownedArchitecture")
            source.getJSONObject("parameterNames")
            hash(source.getString("approvalBinding"))
            val plan=proposal.getJSONObject("acquisition")
            val stages=plan.getJSONArray("stages")
            val components=source.getJSONArray("acquisitionComponents")
            // Stage descriptors are ordinal; the registry is a distinct
            // roster. Multiple approved stages may train the same role.
            require(stages.length() in 1..128&&components.length()==stages.length())
            for(i in 0 until stages.length()){
                val name=p.text(stages.getJSONObject(i),"corpus")
                require(components.getJSONObject(i).get("component")==name)
            }
            return p.integer(plan,"steps",1,10_000_000).toInt()
        }
    }
    private val requestRow=NexusJournalWire.decode(request,NexusJournalWire.request)
    private val authority=requestRow.getJSONObject("authority")
    private val proposal=requestRow.getJSONObject("proposal")
    private val storage=NexusCreatorSpans.maximum(requestRow)
    private val source=proposal.getJSONObject("architecture").getJSONObject("source")
    val approval=hash(source.getString("approvalBinding"))
    val signer=sha(key.encoded)
    val profile=requestRow.getString("profile")
    val job=requestRow.getString("job")
    val step=checkNotNull(terminal(requestRow,job,profile))
    fun refine(targetRequest:ByteArray,targetSignature:ByteArray,previous:ByteArray?,previousSignature:ByteArray?,
               targetKey:PublicKey,targetSpans:File):ByteArray{
        require(key.encoded.contentEquals(targetKey.encoded)){"Refinement requires the same enrolled learning key"}
        val targetStorage=NexusCreatorSpans.maximum(NexusJournalWire.decode(targetRequest,NexusJournalWire.request))
        return bridge("advanceRefinedStored",bytes,bytes,bytes,bytes,File::class.java).invoke(null,
            targetRequest,targetSignature,previous,previousSignature,targetKey,targetSpans,targetStorage,
            request,requestSignature,progress,progressSignature,spans) as ByteArray
    }
    fun imageEvidence(checkpoint:JSONObject,resolver:NexusGenesisInput?):JSONObject?{
        val raw=checkpoint.optString("visualScope")
        if(raw.isBlank())return null
        require(p.digest(raw)==approval)
        val registry=inspect()
        val writing=resolver?.inspect()
        val roots=registry.getJSONObject("manifest").getJSONArray("evidence_roots")
        val related=writing?.getJSONObject("manifest")?.getJSONArray("evidence_roots")?:JSONArray()
        val note=JSONObject(source.getJSONObject("ownedAssets").getString("initialImageSupervision"))
        return JSONObject().put("scope",raw).put("approval",approval).put("roots",roots)
            .put("brief",note.getString("brief")).put("resolver",writing?.getString("modelRevision").orEmpty())
            .put("resolverRoots",related).put("checkpoint",checkpointSha)
            .put("parent",checkpoint.optString("parentCheckpoint")).put("comparison",checkpoint.optString("comparison"))
    }
    val requestSha=sha(request)
    val checkpointSha=sha(progress)
    /** Exact public proof material only. Private enrollment keys and original
     * sample pages are never part of a portable learning capsule. */
    internal data class PortableJournal(val request:ByteArray,val requestSignature:ByteArray,
        val progress:ByteArray,val progressSignature:ByteArray,val key:PublicKey,val spans:File)
    internal fun portableJournal()=PortableJournal(request.clone(),requestSignature.clone(),
        progress.clone(),progressSignature.clone(),key,spans)
    val components=source.getJSONArray("acquisitionComponents").let{a->
        (0 until a.length()).map{a.getJSONObject(it).getString("component")}.distinct()
    }
    val originals=authority.getJSONArray("originals").let{a->(0 until a.length()).map{hash(a.getString(it))}.toSet()}

    /** Include embedded writing studies and creator lessons, even when
     * only the enclosing serialized document was an acquisition root. */
    fun observedText():Set<String>{
        val assets=source.optJSONObject("ownedAssets")?:return emptySet()
        val out=linkedSetOf<String>()
        source.optJSONObject("libraryDerivedWriting")?.let{proof->
            val rows=proof.getJSONArray("rows")
            for(i in 0 until rows.length()){
                val evidence=rows.getJSONObject(i).getJSONObject("source")
                out.add(hash(evidence.getString("originalSha256")))
                out.add(hash(evidence.getString("projectionSha256")))
            }
        }
        val whitespace=Regex("\\s+")
        fun collect(text:String){
            val normalized=text.trim().lowercase().replace(whitespace," ")
            if(normalized.isNotEmpty()&&p.utf8(normalized).size<=512)out.add(p.digest(normalized))
        }
        fun read(value:Any?,depth:Int){
            if(depth>8)return
            when(value){
                is JSONObject->for(key in value.keys())read(value.get(key),depth+1)
                is JSONArray->for(i in 0 until value.length())read(value.get(i),depth+1)
                is String->{
                    if(value.length>128&&value.all{it in 'a'..'f'||it in '0'..'9'})return
                    if(value.trimStart().startsWith("{")){
                        val nested=runCatching{JSONObject(value)}.getOrNull()
                        if(nested!=null){read(nested,depth+1);return}
                    }
                    collect(value)
                    if('\n' in value)value.lineSequence().forEach(::collect)
                }
            }
        }
        if(profile=="E07")read(assets.optJSONObject("initialWriting")?.optJSONObject("studies"),0)
        if(profile=="E09")read(assets.optJSONObject("initialCreator")?.optJSONObject("lessons"),0)
        return out
    }

    fun requireTerminal(id:String,expected:String,count:Int){
        require(id==job&&expected==profile&&step==count&&p.uuid.matches(id)&&originals.isNotEmpty())
        require(spans.canonicalFile==spans&&spans.isDirectory)
        val row=NexusJournalWire.decode(progress,NexusJournalWire.progress)
        require(row.getString("schema")=="asterion.initial-native-progress/2"&&
            row.getString("storage")=="native-spans"&&row.getLong("maximumStorageBytes")==storage&&
            row.getString("profile")==profile&&row.getString("job")==job&&row.get("complete")==true&&
            row.getString("requestSha256")==requestSha&&row.getString("signerSha256")==signer&&
            row.getString("sourceRevision")==requestSha&&row.get("acquisitionPerformed")==true&&
            row.getJSONObject("checkpoint").getLong("step")==step.toLong()&&row.getJSONObject("last").getLong("step")==step.toLong())
        for(flag in listOf("qualityVerified","packageCreated","accepted","canonicalWrite","sealedTruthConsumed"))
            require(row.get(flag)==false)
    }
    fun checkEvidence(plan:JSONObject,heldOut:JSONArray){
        if(profile=="E05")NexusGenesisSoundEvidence.check(plan,
            source.getJSONObject("ownedAssets").getJSONObject("initialSound").getJSONObject("studies"),
            authority.getJSONArray("originals"),heldOut)
        if(profile=="E07")NexusGenesisWritingEvidence.check(plan,
            source.getJSONObject("ownedAssets").getJSONObject("initialWriting").getJSONObject("studies"),
            authority.getJSONArray("originals"),heldOut)
    }
    private fun args()=arrayOf(request,requestSignature,progress,progressSignature,key,spans,storage)
    fun inspect():JSONObject=NexusJournalWire.decode(inspectMethod().invoke(null,*args()) as ByteArray,NexusJournalWire.progress)
    /** Proof only. No fallback to inspecting one model when the paired ABI is absent. */
    fun inspectPair(resolver:NexusGenesisInput,scope:ByteArray,signature:ByteArray,operator:PublicKey):JSONObject{
        val method=pairMethod("inspectPairedStored")
        val raw=method.invoke(null,*args(),*resolver.args(),scope,signature,operator) as ByteArray
        return JSONObject(exact(raw,256*1024))
    }
    /** Distinct signed lowering purpose. Never dispatch to single-job lowering or inspection. */
    fun lowerPair(resolver:NexusGenesisInput,scope:ByteArray,signature:ByteArray,operator:PublicKey,pack:OutputStream):ByteArray=
        pairMethod("lowerPairedStored",OutputStream::class.java)
            .invoke(null,*args(),*resolver.args(),scope,signature,operator,pack) as ByteArray
    fun lowerOperationalCreator(resolver:NexusGenesisInput,scope:ByteArray,signature:ByteArray,operator:PublicKey,pack:OutputStream):ByteArray {
        require(profile=="E09"&&resolver.profile=="E07"&&operationalCreatorAvailable())
        return pairMethod("lowerOperationalCreatorStored",OutputStream::class.java)
            .invoke(null,*args(),*resolver.args(),scope,signature,operator,pack) as ByteArray
    }
    fun verifyPair(resolver:NexusGenesisInput,scope:ByteArray,signature:ByteArray,operator:PublicKey,
                   material:NexusGenesisJournal.Material):JSONObject{
        val raw=pairMethod("verifyPairedStored",bytes,bytes,bytes,bytes)
            .invoke(null,*args(),*resolver.args(),scope,signature,operator,material.lineage,material.lineageSignature,
                material.plan,material.signature) as ByteArray
        return JSONObject(exact(raw,256 shl 10))
    }
    /** E09 has no fallback to either ordinary pair lowering or single-job Genesis. */
    fun lowerCreator(resolver:NexusGenesisInput,scope:ByteArray,signature:ByteArray,operator:PublicKey,
                     gate:NexusGenesisCreator,pack:OutputStream):ByteArray {
        require(profile=="E09"&&resolver.profile=="E07"&&creatorAvailable())
        return creatorMethod("lowerCreatorStored",OutputStream::class.java)
            .invoke(null,*args(),*resolver.args(),scope,signature,operator,*gate.witness(),pack) as ByteArray
    }
    fun verifyCreator(resolver:NexusGenesisInput,scope:ByteArray,signature:ByteArray,operator:PublicKey,
                      gate:NexusGenesisCreator,material:NexusGenesisJournal.Material):JSONObject {
        require(profile=="E09"&&resolver.profile=="E07"&&creatorAvailable())
        val raw=creatorMethod("verifyCreatorStored",bytes,bytes,bytes,bytes)
            .invoke(null,*args(),*resolver.args(),scope,signature,operator,*gate.witness(),material.lineage,
                material.lineageSignature,material.plan,material.signature) as ByteArray
        return JSONObject(exact(raw,256 shl 10))
    }
    fun lower(namespace:String,epoch:Long,maximum:Long,seed:String?,pack:OutputStream):ByteArray=
        lowerMethod().invoke(null,*args(),namespace,epoch,maximum,seed,pack) as ByteArray
    fun verify(material:NexusGenesisJournal.Material,operator:PublicKey,checker:ByteArray?,
               proof:ByteArray?,checkerKey:PublicKey?):JSONObject{
        val raw=verifyMethod().invoke(null,*args(),material.lineage,material.lineageSignature,material.plan,
            material.signature,operator,checker,proof,checkerKey) as ByteArray
        return JSONObject(exact(raw,256*1024))
    }
}
