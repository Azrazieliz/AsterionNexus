package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Actual independent public rigged originals. The exact upstream glTF
 * package is retained even when a lossless GLB interchange representation
 * is required. Unnamed source tracks never become invented instructions. */
internal object NexusNeutralAnimationDataset {
    private val p=NexusCorpusProtocol
    const val KIND="nexus-neutral-public-animation"
    const val ROOT="asterion/animation-neutral-originals-v1/"
    const val SHA="479a4aed8c8be9ec0b1a2860e6274a6190740611798387eb6faf44b53d5ec54b"
    const val APPROVAL="neutralAnimationCorpus"
    private val name=Regex("[A-Za-z0-9_.-]+")
    private fun sha(raw:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    data class Member(val file:String,val sha:String,val bytes:Long){
        fun read(open:(String)->InputStream,check:()->Unit):ByteArray{
            check();require(bytes in 1..Int.MAX_VALUE.toLong())
            val raw=open(file).use{input->input.readNBytes(bytes.toInt()).also{require(it.size.toLong()==bytes&&input.read()==-1)}}
            check();require(NexusNeutralAnimationDataset.sha(raw)==sha);return raw
        }
    }
    data class Source(val work:String,val family:String,val model:Member,val originals:List<Member>,val wire:JSONObject){
        fun identity()="neutral-animation/1/"+model.sha
        fun workGroup()="public-animation-work/1:$family:$work"
        fun familyGroup()="public-animation-author/1:$family"
    }
    private fun member(row:JSONObject):Member=Member(row.getString("file"),row.getString("sha256"),row.getLong("bytes")).also{
        require(name.matches(it.file)&&!it.file.contains("..")&&p.sha.matches(it.sha)&&it.bytes>0)
    }
    internal fun parse(raw:ByteArray):List<Source>{
        require(sha(raw)==SHA);val d=JSONObject(raw.toString(Charsets.UTF_8));require(d.getString("schema")=="nexus.neutral-animation-originals/1")
        val a=d.getJSONArray("originals");val result=(0 until a.length()).map{i->
            val row=a.getJSONObject(i);val work=row.getString("work");val family=row.getString("family")
            require(name.matches(work)&&name.matches(family)&&row.getString("credit").isNotBlank()&&row.getString("rightsSource")=="https://github.com/KhronosGroup/glTF-Sample-Assets/blob/main/Models/$work/README.md")
            val licenses=row.getJSONArray("licenses");val urls=row.getJSONArray("licenseUrls");require(licenses.length()>0&&licenses.length()==urls.length())
            for(j in 0 until licenses.length())require(urls.getString(j)==when(licenses.getString(j)){
                "CC0-1.0"->"https://creativecommons.org/publicdomain/zero/1.0/";"CC-BY-4.0"->"https://creativecommons.org/licenses/by/4.0/";else->error("Unknown neutral animation rights")})
            val model=member(row.getJSONObject("model"));require(model.file.endsWith(".glb"))
            val original=row.getJSONArray("originalMembers");val members=(0 until original.length()).map{j->
                val part=original.getJSONObject(j);member(part).also{m->
                    require(part.getString("sourceUrl")=="https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/main/Models/$work/${if(row.getString("conversion")=="original-glb")"glTF-Binary" else "glTF"}/${m.file}")
                }
            }
            require(members.isNotEmpty()&&members.map{it.file}.distinct().size==members.size)
            when(row.getString("conversion")){
                "original-glb"->require(members.single()==model)
                "byte-preserving-buffer-consolidation/1"->require(members.count{it.file.endsWith(".gltf")}==1)
                else->error("Unknown source interchange conversion")
            }
            Source(work,family,model,members,row)
        }
        require(result.map{it.model.sha}.distinct().size==result.size&&result.map{it.workGroup()}.distinct().size==result.size&&result.map{it.familyGroup()}.distinct().size>=3)
        return result
    }
    fun sources(c:Context)=c.assets.open(ROOT+"manifest.json").use{parse(it.readBytes())}
    /** Independently compare every transformed view and every original
     * buffer byte. The original source component set remains immutable. */
    internal fun verifiedSource(source:Source,open:(String)->InputStream,check:()->Unit={}):ByteArray{
        val model=source.model.read(open,check)
        if(source.wire.getString("conversion")=="original-glb")return model
        val parts=source.originals.associate{it.file to it.read(open,check)}
        val doc=JSONObject(parts.getValue(source.originals.single{it.file.endsWith(".gltf")}.file).toString(Charsets.UTF_8))
        val actual=NexusAnimationLabModels.reopen(model);val buffers=doc.getJSONArray("buffers");var offset=0
        val offsets=IntArray(buffers.length());val used=hashSetOf<String>()
        for(i in 0 until buffers.length()){
            check();val row=buffers.getJSONObject(i);val key=row.getString("uri");val raw=parts.getValue(key);require(used.add(key)&&raw.size==row.getInt("byteLength")&&offset%4==0)
            offsets[i]=offset;val end=Math.addExact(offset,raw.size);require(end<=actual.binary.size&&raw.contentEquals(actual.binary.copyOfRange(offset,end)));offset=end
        }
        require(used.size+1==parts.size&&offset==actual.binary.size)
        val views=doc.getJSONArray("bufferViews")
        for(i in 0 until views.length()){
            val v=views.getJSONObject(i);v.put("byteOffset",Math.addExact(v.optInt("byteOffset",0),offsets[v.getInt("buffer")])).put("buffer",0)
        }
        doc.put("buffers",JSONArray().put(JSONObject().put("byteLength",offset)))
        require(p.same(doc,actual.document)){"Derived GLB changed authored source semantics"}
        return model
    }
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-neutral-animation-rest").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun restPath(c:Context,source:Source)=File(root(c),source.model.sha+".glb")
    private fun witnessPath(c:Context,source:Source)=AtomicFile(File(root(c),source.model.sha+".signed"))
    private fun writeRest(file:File,bytes:ByteArray){
        val atomic=AtomicFile(file);val out=atomic.startWrite()
        try{out.write(bytes);atomic.finishWrite(out)}catch(error:Throwable){atomic.failWrite(out);throw error}
    }
    private fun source(c:Context,row:JSONObject):Source=sources(c).single{it.model.sha==row.getString("sha256")}.also{
        require(p.same(it.wire,row.getJSONObject("descriptor")))
    }
    internal fun reservations(sources:List<Source>):Map<String,String>{
        // Fixed author-family order before any model losses. This source
        // roster reserves Fox's named action arm for independent trial;
        // unnamed tracks remain numeric, never invented semantic labels.
        val ordered=sources.sortedBy{it.familyGroup()};require(ordered.size>=3)
        val roles=listOf("construction","sealed","development")
        return ordered.withIndex().associate{it.value.model.sha to roles[it.index%3]}
    }
    fun prepare(c:Context,approval:JSONObject,signal:CancellationSignal):List<JSONObject>{
        require(approval.getString("profile")=="E04"&&approval.getString("source")=="local-self-laboratory"&&approval.getString(APPROVAL)==SHA)
        val registry=NexusRegistry(c);val rights=p.digest(approval)
        return sources(c).map{source->
            signal.throwIfCanceled()
            val raw=verifiedSource(source,{file->c.assets.open(ROOT+file)},signal::throwIfCanceled)
            // Actual authored rounding is interpreted exactly as the native
            // quaternion observer: finite nonzero orientation normalized.
            // Ordinary generated outputs retain their strict validation.
            val motion=NexusAnimationLabModels.observe(raw,normalizeAuthoredSource=true)
            val surface=NexusGeometryTrialObservation.inspect(ByteBuffer.wrap(raw),signal::throwIfCanceled,raw.size.toLong(),raw.size.toLong())
            require(NexusNeutralGeometryDataset.structurallySound(surface)&&surface.getInt("riggedPrimitives")>0)
            val isolated=NexusAnimationRestIsolation.isolate(raw,signal::throwIfCanceled)
            val rest=restPath(c,source);val restSha=sha(isolated.model)
            val proof=JSONObject().put("descriptor",source.wire).put("sourceOriginalSha256",source.model.sha).put("restSha256",restSha).put("restBytes",isolated.model.size)
                .put("removedMotionAccessors",isolated.removedAccessors).put("removedMotionViews",isolated.removedViews).put("scrubbedMotionBytes",isolated.scrubbedBytes)
                .put("action",motion.action).put("seconds",motion.duration).put("translationRotationChannels",motion.channels.size)
                .put("sourceRotationNormError",motion.sourceRotationNormError).put("sourceOrientationsNormalized",motion.sourceOrientationsNormalized)
                .put("structuralObservation",surface).put("futureSourceAnimationBytesProvided",false).put("personalPreferenceObserved",false)
            val checkRest=NexusGeometryTrialObservation.inspect(ByteBuffer.wrap(isolated.model),signal::throwIfCanceled,isolated.model.size.toLong(),isolated.model.size.toLong())
            require(NexusNeutralGeometryDataset.structurallySound(checkRest)&&listOf("vertices","triangles","measuredTriangles","zeroAreaTriangles","localSurfaceArea","riggedPrimitives","uvPrimitives","materials").all{surface.get(it)==checkRest.get(it)})
            val old=NexusPhoneReview.load(witnessPath(c,source))
            if(old!=null)require(p.same(old,proof))
            if(!rest.isFile||rest.length()!=isolated.model.size.toLong()||sha(rest.readBytes())!=restSha){
                writeRest(rest,isolated.model)
            }
            NexusPhoneReview.save(witnessPath(c,source),proof)
            val item=registry.findSourceIdentity(KIND,"device",source.identity())?:raw.inputStream().use{registry.ingest(it,"Neutral motion · "+source.model.file,NexusGeometryRetained.MIME,KIND,"device",source.identity(),source.model.bytes,source.model.sha)}
            require(item.sha256==source.model.sha&&item.length==source.model.bytes&&item.mime==NexusGeometryRetained.MIME&&registry.verifyOriginal(item))
            val test=p.digest(proof)
            NexusCorpusEvidence.retainLaboratoryPublicAnimation(c,item,source.workGroup(),source.familyGroup(),source.wire,test,rights,signal)
            JSONObject().put("sha256",item.sha256).put("originalSha256",item.sha256).put("work",source.workGroup()).put("family",source.familyGroup())
                .put("test",test).put("location",item.locationId).put("bytes",item.length).put("mime",item.mime).put("sourceKind",item.sourceKind)
                .put("source","independent-public-animation-original").put("sourceKey",source.identity()).put("descriptor",source.wire)
                .put("action",motion.action).put("seconds",motion.duration).put("authoredActionAvailable",motion.action.isNotBlank()).put("personalPreferenceObserved",false)
        }
    }
    fun restFile(c:Context,row:JSONObject,signal:CancellationSignal):File{
        val source=source(c,row);val proof=checkNotNull(NexusPhoneReview.load(witnessPath(c,source)))
        require(p.digest(proof)==row.getString("test")&&proof.getString("sourceOriginalSha256")==row.getString("sha256")&&
            proof.getString("action")==row.getString("action")&&!proof.getBoolean("futureSourceAnimationBytesProvided"))
        val rest=restPath(c,source);signal.throwIfCanceled()
        fun exact()=rest.isFile&&rest.length()==proof.getLong("restBytes")&&sha(rest.readBytes())==proof.getString("restSha256")
        if(!exact()){
            // Recover only from the same authorized immutable public source
            // and signed independent rest witness, never a new target.
            val raw=verifiedSource(source,{file->c.assets.open(ROOT+file)},signal::throwIfCanceled)
            val isolated=NexusAnimationRestIsolation.isolate(raw,signal::throwIfCanceled)
            require(isolated.model.size.toLong()==proof.getLong("restBytes")&&sha(isolated.model)==proof.getString("restSha256")&&
                isolated.removedAccessors==proof.getInt("removedMotionAccessors")&&isolated.removedViews==proof.getInt("removedMotionViews")&&isolated.scrubbedBytes==proof.getLong("scrubbedMotionBytes"))
            writeRest(rest,isolated.model)
        }
        require(exact());return rest
    }
}
