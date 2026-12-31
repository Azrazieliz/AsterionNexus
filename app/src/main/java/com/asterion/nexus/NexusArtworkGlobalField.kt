package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.pow
import kotlin.math.roundToInt

/** One actual whole-raster, aspect-preserving area observation, shared by
 * all local windows of a candidate. Every original pixel contributes; no
 * point-sampling that would drop smaller objects or thin highlight energy. */
internal object NexusArtworkGlobalField {
    const val PHYSICAL_COMPOSITION="asterion.artwork-physical-global-composition/1"
    fun verifyPhysicalComposition(request:JSONObject,proof:JSONObject){
        val view=request.getJSONObject("artworkOverview");val detail=request.getJSONObject("artworkPhysicalDetail")
        val parent=detail.getString("parentRasterSha256")
        require(sameIdentityParent(view,parent)&&proof.getString("schema")==PHYSICAL_COMPOSITION&&
            proof.getString("parentRasterSha256")==parent&&proof.getString("projectionSha256")==view.getString("projectionSha256")&&
            NexusCorpusProtocol.sha.matches(proof.getString("wholeParentLatentSha256"))&&
            proof.getBoolean("alignedGlobalFieldExecuted")&&proof.getBoolean("sameStateAndTime")&&
            proof.getLong("physicalChangedLatentCodes")>=0&&proof.getBoolean("physicalSourceEncoderExecuted").let{it||proof.getLong("physicalChangedLatentCodes")==0L})
    }
    const val IDENTITY_COMPOSITION="asterion.artwork-identity-global-composition/1"
    /** One exact preceding raster must authorize both local Character
     * plans and the aspect-preserving whole parent. A wider unbound crop
     * cannot stand in for the actual shared scene. */
    fun sameIdentityParent(view:JSONObject,parent:String?):Boolean=
        parent!=null&&NexusCorpusProtocol.sha.matches(parent)&&view.optString("schema")==SCHEMA&&view.optString("parentRasterSha256")==parent
    fun verifyIdentityComposition(request:JSONObject,proof:JSONObject){
        val view=request.getJSONObject("artworkOverview");val plans=request.getJSONArray("artworkIdentityReferencePlans")
        require(sameIdentityParent(view,request.getString("artworkIdentityParent"))&&
            proof.getString("schema")==IDENTITY_COMPOSITION&&proof.getString("parentRasterSha256")==request.getString("artworkIdentityParent")&&
            proof.getString("projectionSha256")==view.getString("projectionSha256")&&
            proof.getJSONArray("planDigests").toString()==JSONArray((0 until plans.length()).map{plans.getJSONObject(it).getString("digest")}).toString()&&
            NexusCorpusProtocol.sha.matches(proof.getString("wholeParentLatentSha256"))&&
            proof.getBoolean("localCharacterConditioningExecuted")&&proof.getBoolean("sameStateAndTime")&&proof.getBoolean("alignedGlobalFieldExecuted")&&
            !proof.getBoolean("canonicalIdentityEstablished"))
    }
    const val AXIS_LAYOUT="asterion.artwork-observed-scene-axis-layout/1"
    const val SCOPED_CONTEXT="asterion.artwork-local-appearance-pages/1"
    const val HYBRID_SUBJECT_CONTEXT="asterion.artwork-hybrid-subject-context/1"
    const val LOCALIZER_AREA_PROJECTION="asterion.artwork-localizer-area-projection/1"
    /** Exclusive identity support and unresolved shared appearance are
     * separate. The latter is allowed only as explicitly unassigned residual,
     * never as a successful localized identity. */
    fun scopedOwnershipObserved(scope:JSONObject,scopedPages:Long):Boolean{
        val residual=scope.optLong("unassignedAppearancePages",0)
        if(residual==0L)return scope.getBoolean("exclusiveApertureSupport")
        return residual in 1L..scopedPages&&scope.opt("exclusiveApertureSupport")==false&&
            scope.opt("unassignedAppearanceClaimsOwnership")==false&&scope.optString("hybridSubjectContext")==HYBRID_SUBJECT_CONTEXT
    }
    const val FOUNDATION_SUBJECT_CONTEXT="asterion.artwork-foundation-subject-pages/1"
    const val RELATIONAL_CONTEXT="asterion.artwork-typed-relation-pages/1"
    const val BAND="asterion.artwork-coarse-band-velocity/1"
    const val SCHEMA="asterion.artwork-parent-overview/3"
    const val REGISTRATION="asterion.artwork-observed-scene-similarity/1"
    const val LIGHT_FIELD="asterion.artwork-theme-relative-light-field/1"
    const val STYLE_FIELD="asterion.artwork-k04-regional-appearance/1"
    private const val RECEIPT="asterion.artwork-whole-parent-field/1"
    fun fit(w:Int,h:Int,tw:Int,th:Int):IntArray {
        require(minOf(w,h,tw,th)>0)
        val fw=if(tw.toLong()*h>th.toLong()*w)(th.toLong()*w/h).coerceIn(1,tw.toLong()).toInt() else tw
        val fh=if(tw.toLong()*h<th.toLong()*w)(tw.toLong()*h/w).coerceIn(1,th.toLong()).toInt() else th
        return intArrayOf((tw-fw)/2,(th-fh)/2,fw,fh)
    }
    private fun sha(v:ByteArray)=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(v))
    fun project(file:File,w:Int,h:Int,tw:Int,th:Int,parentSha:String,cancel:()->Unit):JSONObject {
        require(parentSha.matches(Regex("[0-9a-f]{64}"))&&file.isFile&&file.length()==Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),4L))
        val fit=fit(w,h,tw,th);val (left,top,fw,fh)=fit
        require(fw<=w&&fh<=h){"Whole Artwork field is a non-enlarging original observation"}
        val sums=DoubleArray(Math.multiplyExact(Math.multiplyExact(fw,fh),4))
        val horizontal=DoubleArray(Math.multiplyExact(fw,4))
        val line=ByteArray(Math.multiplyExact(w,4))
        val linear=DoubleArray(256){i->val u=i/255.0;if(u<=0.04045)u/12.92 else ((u+0.055)/1.055).pow(2.4)}
        val observed=MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file,"r").use{input->
            for(y in 0 until h){
                cancel();input.readFully(line);observed.update(line);horizontal.fill(0.0)
                for(x in 0 until w){
                    val offset=x*4;val alpha=(line[offset+3].toInt() and 255)/255.0
                    if(alpha==0.0)continue
                    val start=x.toLong()*fw;val end=start+fw
                    val r=linear[line[offset].toInt() and 255]*alpha
                    val g=linear[line[offset+1].toInt() and 255]*alpha
                    val b=linear[line[offset+2].toInt() and 255]*alpha
                    var cursor=start
                    while(cursor<end){
                        val dest=(cursor/w).toInt();val last=minOf(end,(dest.toLong()+1)*w);val mass=(last-cursor).toDouble();val d=dest*4
                        horizontal[d]+=mass*r;horizontal[d+1]+=mass*g;horizontal[d+2]+=mass*b;horizontal[d+3]+=mass*alpha
                        cursor=last
                    }
                }
                val start=y.toLong()*fh;val end=start+fh
                var cursor=start
                while(cursor<end){
                    val dest=(cursor/h).toInt();val last=minOf(end,(dest.toLong()+1)*h);val mass=(last-cursor).toDouble()
                    val at=dest*fw*4
                    for(i in horizontal.indices)sums[at+i]+=horizontal[i]*mass
                    cursor=last
                }
            }
        }
        require(NexusCorpusProtocol.hex(observed.digest())==parentSha){"Whole Artwork parent changed during projection"}
        val pixels=ByteArray(Math.multiplyExact(Math.multiplyExact(tw,th),4))
        val area=w.toDouble()*h.toDouble()
        fun srgb(x:Double):Byte {val z=x.coerceIn(0.0,1.0);return ((if(z<=0.0031308)12.92*z else 1.055*z.pow(1.0/2.4)-0.055)*255).roundToInt().coerceIn(0,255).toByte()}
        for(y in 0 until fh)for(x in 0 until fw){
            val p=(y*fw+x)*4;val dst=((top+y)*tw+left+x)*4
            val alpha=sums[p+3]
            val alphaCode=(alpha/area*255).roundToInt().coerceIn(0,255)
            if(alphaCode>0){for(k in 0..2)pixels[dst+k]=srgb(sums[p+k]/alpha);pixels[dst+3]=alphaCode.toByte()}
        }
        return JSONObject().put("schema",SCHEMA).put("width",tw).put("height",th).put("frame",JSONArray(listOf(0,0,w,h)))
            .put("fitted",JSONArray(fit.toList())).put("parentRasterSha256",parentSha).put("projectionSha256",sha(pixels)).put("rgba",NexusCorpusProtocol.hex(pixels))
    }
    fun verify(expected:JSONObject,actual:JSONObject,previousLatent:String?,previousKey:String?):Pair<String,String>{
        require(actual.getString("schema")==RECEIPT&&actual.getString("parentRasterSha256")==expected.getString("parentRasterSha256")&&
            actual.getString("projectionSha256")==expected.getString("projectionSha256")&&actual.getString("latentWireEncoding")=="f32le-hex"&&actual.getJSONArray("fitted").toString()==expected.getJSONArray("fitted").toString()&&
            actual.getJSONArray("projectionResolution").toString()==JSONArray(listOf(expected.getInt("width"),expected.getInt("height"))).toString())
        val key=actual.getString("encoderKey");val latent=actual.getString("latentSha256")
        require(key.matches(Regex("[0-9a-f]{64}"))&&latent.matches(Regex("[0-9a-f]{64}"))&&(previousLatent==null||previousLatent==latent)&&(previousKey==null||previousKey==key))
        actual.getBoolean("reusedEncoder")
        return key to latent
    }
}
