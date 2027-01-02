package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.io.InputStream

/** Actual independent public originals for the initial source-only visual
 * acquisition. These are not generated labels, private Library data, owner
 * tastes, an assumed photographic reconstruction, or professional artwork
 * qualifications. The existing native codec/corpus supplies self-supervision. */
internal object NexusNeutralVisualDataset {
    const val KIND="nexus-neutral-visual-laboratory"
    const val ROOT="asterion/neutral-visual/"
    const val SHA="bdad7589312e29e52a9afae207051b3184e64fb86387071ec39056ba84326f23"
    const val SCHEMA="nexus.neutral-visual-public-corpus/1"
    const val POPULATION="nexus.neutral-visual-population/1"
    private val p=NexusCorpusProtocol
    private val licenses=setOf("PDM-1.0","CC0-1.0")
    data class Part(val file:String,val sha:String,val bytes:Long){
        fun wire()=JSONObject().put("file",file).put("sha256",sha).put("bytes",bytes)
    }
    data class Source(val profile:String,val file:String,val sha:String,val bytes:Long,val mime:String,
                      val family:String,val work:String,val source:String,val license:String,val parts:List<Part>){
        fun identity()="neutral-public-visual/1/$profile/$sha"
        fun familyGroup()="neutral-visual-family/1/"+p.digest(family)
        fun workGroup()="neutral-visual-work/1/"+p.digest("$family\n$work")
        fun wire()=JSONObject().put("profile",profile).put("file",file).put("sha256",sha).put("bytes",bytes)
            .put("mime",mime).put("family",family).put("work",work).put("source",source).put("license",license).put("parts",JSONArray(parts.map{it.wire()}))
    }
    fun parse(raw:ByteArray):List<Source>{
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==SHA)
        val doc=JSONObject(String(raw,Charsets.UTF_8));require(doc.getString("schema")==SCHEMA)
        val a=doc.getJSONArray("files")
        val values=(0 until a.length()).map{index->val row=a.getJSONObject(index)
            val partRows=row.getJSONArray("parts")
            val parts=(0 until partRows.length()).map{i->val part=partRows.getJSONObject(i)
                Part(part.getString("file"),part.getString("sha256"),part.getLong("bytes"))}
            val source=Source(row.getString("profile"),row.getString("file"),row.getString("sha256"),row.getLong("bytes"),
                row.getString("mime"),row.getString("family"),row.getString("work"),row.getString("source"),row.getString("license"),parts)
            require(p.same(row,source.wire())&&source.profile in setOf("E01","E02")&&source.file.matches(Regex("[a-z0-9-]+\\.(png|jpg)"))&&
                p.sha.matches(source.sha)&&source.bytes>0&&source.mime==(if(source.file.endsWith(".png"))"image/png" else "image/jpeg"))
            require(source.family.isNotBlank()&&source.work.isNotBlank()&&source.source.startsWith("https://")&&source.license in licenses)
            require(parts.isNotEmpty()&&parts.map{it.file}.distinct().size==parts.size&&parts.fold(0L){n,part->Math.addExact(n,part.bytes)}==source.bytes)
            require(parts.withIndex().all{(i,part)->part.bytes>0&&p.sha.matches(part.sha)&&part.file==(if(parts.size==1)source.file else source.file+".part"+i.toString().padStart(3,'0'))})
            source
        }
        require(values.map{it.sha}.distinct().size==values.size&&values.map{it.file}.distinct().size==values.size)
        for(profile in setOf("E01","E02"))require(values.filter{it.profile==profile}.map{it.familyGroup()}.distinct().size>=3)
        return values
    }
    fun sources(c:Context,profile:String):List<Source>{
        require(profile in setOf("E01","E02"));return c.assets.open(ROOT+"manifest.json").use{parse(it.readBytes())}.filter{it.profile==profile}
    }
    /** Byte-preserving public source shards. Only one part is open at a
     * time; every shard and the complete original are independently checked.
     * Shard storage is a transport representation, not a content limit. */
    internal class ExactParts(private val source:Source,private val open:(Part)->InputStream,private val check:()->Unit):InputStream(){
        private var position=0;private var input:InputStream?=null;private var partRead=0L;private var totalRead=0L
        private var partHash=MessageDigest.getInstance("SHA-256");private val fullHash=MessageDigest.getInstance("SHA-256");private var complete=false
        override fun read():Int{val one=ByteArray(1);return if(read(one,0,1)<0)-1 else one[0].toInt() and 255}
        override fun read(bytes:ByteArray,offset:Int,length:Int):Int{
            require(offset>=0&&length>=0&&offset<=bytes.size-length);if(length==0)return 0
            check();if(complete)return -1
            while(position<source.parts.size){
                val part=source.parts[position];val current=input?:open(part).also{input=it;partRead=0;partHash=MessageDigest.getInstance("SHA-256")}
                if(partRead==part.bytes){require(current.read()==-1&&p.hex(partHash.digest())==part.sha);current.close();input=null;position++;continue}
                val n=current.read(bytes,offset,minOf(length.toLong(),part.bytes-partRead).toInt());require(n>0){"Incomplete public visual source shard"}
                partHash.update(bytes,offset,n);fullHash.update(bytes,offset,n);partRead+=n;totalRead+=n
                return n
            }
            require(totalRead==source.bytes&&p.hex(fullHash.digest())==source.sha);complete=true;return -1
        }
        override fun close(){input?.close();input=null}
        fun verified()=complete
    }

    /** Exact source asset and registry identity, before creating any memory
     * right. A previously withdrawn learning permission is never revived. */
    fun prepare(c:Context,approval:JSONObject,signal:CancellationSignal):JSONObject{
        val profile=approval.getString("profile")
        require(approval.getString("source")=="local-self-laboratory"&&approval.getString("neutralVisualCorpus")==SHA)
        val chosen=sources(c,profile);val rights=p.digest(approval);val registry=NexusRegistry(c)
        val entries=JSONArray()
        for(source in chosen){
            signal.throwIfCanceled()
            val item=registry.findSourceIdentity(KIND,"device",source.identity())?:ExactParts(source,{part->c.assets.open(ROOT+part.file)},signal::throwIfCanceled).use{input->
                registry.ingest(input,"Neutral source · "+source.file,source.mime,KIND,"device",source.identity(),source.bytes,source.sha).also{require(input.verified())}
            }
            require(item.sha256==source.sha&&item.length==source.bytes&&item.mime==source.mime&&registry.verifyOriginal(item))
            val file=registry.original(item);val boundary=BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false}
            BitmapFactory.decodeFile(file.path,boundary)
            require(boundary.outWidth>0&&boundary.outHeight>0&&boundary.outMimeType==source.mime)
            val proof=JSONObject().put("source",source.wire()).put("verifiedOriginal",true).put("width",boundary.outWidth).put("height",boundary.outHeight)
                .put("independentlyAuthored",true).put("predictedSemanticLabels",false).put("physicalCameraMeasured",false)
            val test=p.digest(proof)
            NexusCorpusEvidence.retainLaboratoryVisual(c,item,source.workGroup(),source.familyGroup(),source.wire(),test,rights,signal)
            entries.put(JSONObject().put("sha256",item.sha256).put("work",source.workGroup()).put("family",source.familyGroup())
                .put("test",test).put("location",item.locationId).put("descriptor",source.wire()))
        }
        signal.throwIfCanceled()
        return JSONObject().put("schema",POPULATION).put("profile",profile).put("corpusSha256",SHA).put("approval",rights).put("items",entries)
    }
    fun selection(population:JSONObject):JSONObject{
        require(population.getString("schema")==POPULATION&&population.getString("corpusSha256")==SHA&&population.getString("profile") in setOf("E01","E02"))
        val entries=population.getJSONArray("items");val roots=(0 until entries.length()).map{entries.getJSONObject(it).getString("sha256")}
        require(roots.isNotEmpty()&&roots.distinct().size==roots.size&&roots.all(p.sha::matches))
        return JSONObject().put("kind","visual-local-laboratory").put("lab",p.digest(population)).put("labOriginals",JSONArray(roots.sorted()))
            .put("profile",population.getString("profile")).put("publicCorpusSha256",SHA)
    }
    fun matches(c:Context,population:JSONObject):Boolean{
        val chosen=sources(c,population.getString("profile"));val rows=population.getJSONArray("items")
        return rows.length()==chosen.size&&chosen.indices.all{i->
            val row=rows.getJSONObject(i);val source=chosen[i]
            row.getString("sha256")==source.sha&&row.getString("work")==source.workGroup()&&row.getString("family")==source.familyGroup()&&p.same(row.getJSONObject("descriptor"),source.wire())
        }
    }
}
