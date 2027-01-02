package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.security.MessageDigest

/** Independently authored public GLBs, not learned weights, owner preference
 * evidence, synthetic semantic labels, or a claim of artistic quality.
 * Exact whole source and rights identity survive enrollment and reopening. */
internal object NexusNeutralGeometryDataset {
    private val p=NexusCorpusProtocol
    const val KIND="nexus-neutral-public-geometry"
    const val ROOT="asterion/geometry-neutral-originals-v1/"
    const val SHA="067e4666c35b074dd46c6e66f5aa48097ad6758d7f667e6b3ca09bca6b1a3922"
    const val APPROVAL="neutralGeometryCorpus"
    private val name=Regex("[A-Za-z0-9_-]+")
    data class Source(val file:String,val sha:String,val bytes:Long,val family:String,val work:String,
        val credit:String,val sourceUrl:String,val rightsSource:String){
        fun familyGroup()="public-geometry-author/1:"+family
        fun workGroup()="public-geometry-work/1:"+family+":"+work
        fun identity()="neutral-geometry/1/"+sha
        fun wire()=JSONObject().put("file",file).put("sha256",sha).put("bytes",bytes).put("family",family)
            .put("work",work).put("credit",credit).put("sourceUrl",sourceUrl).put("rightsSource",rightsSource)
            .put("license","CC0-1.0").put("licenseUrl","https://creativecommons.org/publicdomain/zero/1.0/")
    }
    internal fun parse(raw:ByteArray):List<Source>{
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==SHA)
        val manifest=JSONObject(raw.toString(Charsets.UTF_8));require(manifest.getString("schema")=="nexus.neutral-geometry-originals/1")
        val a=manifest.getJSONArray("originals")
        val sources=(0 until a.length()).map{i->
            val row=a.getJSONObject(i)
            val source=Source(row.getString("file"),row.getString("sha256"),row.getLong("bytes"),row.getString("family"),row.getString("work"),
                row.getString("credit"),row.getString("sourceUrl"),row.getString("rightsSource"))
            require(source.file==source.work+".glb"&&name.matches(source.work)&&name.matches(source.family)&&p.sha.matches(source.sha)&&source.bytes>0&&source.credit.isNotBlank())
            require(source.sourceUrl=="https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/main/Models/${source.work}/glTF-Binary/${source.file}"&&
                source.rightsSource=="https://github.com/KhronosGroup/glTF-Sample-Assets/blob/main/Models/${source.work}/README.md"&&p.same(row,source.wire()))
            source
        }
        require(sources.map{it.sha}.distinct().size==sources.size&&sources.map{it.workGroup()}.distinct().size==sources.size&&sources.map{it.familyGroup()}.distinct().size>=3)
        return sources
    }
    fun sources(c:Context)=c.assets.open(ROOT+"manifest.json").use{parse(it.readBytes())}
    /** Reserve original author families before looking at any observed
     * parameter loss, eligibility or target candidate. Source history still
     * takes precedence if an identical work was previously enrolled. */
    internal fun reservations(sources:List<Source>):Map<String,String>{
        val families=sources.map{it.familyGroup()}.distinct().sorted()
        require(families.size>=3)
        val roles=listOf("construction","development","sealed")
        return sources.associate{it.sha to roles[families.indexOf(it.familyGroup())%roles.size]}
    }
    internal fun structurallySound(proof:JSONObject):Boolean=
        proof.optBoolean("independentStructuralReadback")&&proof.optLong("vertices",0)>0&&proof.optLong("triangles",0)>0&&
        proof.optLong("triangles")==proof.optLong("measuredTriangles",-1)&&proof.optLong("zeroAreaTriangles",-1)==0L&&
        proof.optLong("unmeasuredPrimitives",-1)==0L&&proof.optDouble("localSurfaceArea",0.0)>0.0
    /** Public originals are enrolled in the same measured source pipeline,
     * with their actual author/work groups attached. No personal rating or
     * inferred anatomical/material truth is written into source evidence. */
    fun prepare(c:Context,approval:JSONObject,signal:CancellationSignal,
                observe:(NexusRegistry.Item)->JSONObject):List<JSONObject>{
        require(approval.getString("source")=="local-self-laboratory"&&approval.getString("profile")=="E03"&&approval.getString(APPROVAL)==SHA)
        val rights=p.digest(approval);val registry=NexusRegistry(c)
        return sources(c).map{source->
            signal.throwIfCanceled()
            val item=registry.findSourceIdentity(KIND,"device",source.identity())?:c.assets.open(ROOT+source.file).use{input->
                registry.ingest(input,"Neutral source · "+source.file,NexusGeometryRetained.MIME,KIND,"device",source.identity(),source.bytes,source.sha)
            }
            require(item.sha256==source.sha&&item.length==source.bytes&&item.mime==NexusGeometryRetained.MIME&&registry.verifyOriginal(item))
            val measured=observe(item);require(structurallySound(measured)){"Public original has an unresolved structural defect"}
            val proof=JSONObject().put("source",source.wire()).put("structuralObservation",measured).put("independentlyAuthored",true)
                .put("predictedSemanticLabels",false).put("personalPreferenceObserved",false)
            val test=p.digest(proof)
            NexusCorpusEvidence.retainLaboratoryPublicGeometry(c,item,source.workGroup(),source.familyGroup(),source.wire(),test,rights,signal)
            JSONObject().put("sha256",item.sha256).put("work",source.workGroup()).put("family",source.familyGroup()).put("test",test)
                .put("location",item.locationId).put("source","independent-public-geometry-original")
                .put("bytes",item.length).put("mime",item.mime).put("sourceKind",item.sourceKind)
                // The existing local course uses neutral selection weight
                // 50, not a personal file rating or preference observation.
                .put("preference",50.0).put("personalPreferenceObserved",false).put("descriptor",source.wire())
        }
    }
}
