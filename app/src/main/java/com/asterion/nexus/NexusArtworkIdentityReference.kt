package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Host observes exact selected K01 source projections and an actual parent
 * crop. Learned feature extraction and reference intervention live in Files. */
internal object NexusArtworkIdentityReference {
    const val SCHEMA="asterion.artwork-k01-latent-reference-plan/2"
    private val p=NexusCorpusProtocol
    private fun bytes(hex:String):ByteArray{
        require(hex.length%2==0&&hex.all{it in '0'..'9'||it in 'a'..'f'})
        return ByteArray(hex.length/2){i->((hex[i*2].digitToInt(16)*16)+hex[i*2+1].digitToInt(16)).toByte()}
    }
    private fun sha(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun source(identity:String,pin:JSONObject,observations:JSONObject):JSONObject?{
        require(pin.getString("profile")=="K01"&&identity.isNotBlank()&&observations.getString("schema")=="asterion.character-regions/1")
        val originals=observations.getJSONArray("originals")
        if(originals.length()<2)return null
        // The signed study's first original remains its exact canonical
        // resource, never an externally looked-up or reconstructed image.
        require(originals.getJSONObject(0).getString("canonicalResourceSha256")==originals.getJSONObject(0).getString("sha256"))
        val detail=(0 until originals.length()).all{originals.getJSONObject(it).optString("detailRgba").length==64*64*8}
        val side=if(detail)64 else 32;val key=if(detail)"detailRgba" else "rgba"
        val views=JSONArray();val sourceIds=mutableSetOf<String>();val projections=mutableSetOf<String>()
        for(i in 0 until originals.length()){
            val row=originals.getJSONObject(i);val original=row.getString("sha256");val encoded=row.getString(key)
            require(p.sha.matches(original)&&encoded.length==side*side*8)
            val raw=bytes(encoded);val projection=sha(raw)
            // Same-origin or identical projections are not independent views.
            if(!sourceIds.add(original)||!projections.add(projection))continue
            views.put(JSONObject().put("originalSha256",original).put("projectionSha256",projection).put("width",side).put("height",side).put("rgba",encoded))
        }
        return if(views.length()<2)null else JSONObject().put("identity",identity).put("knowledgePin",p.copy(pin)).put("side",side).put("views",views)
    }
    fun manifest(references:JSONArray)=JSONArray((0 until references.length()).map{i->
        val row=p.copy(references.getJSONObject(i));val views=row.getJSONArray("views")
        for(j in 0 until views.length())views.getJSONObject(j).remove("rgba")
        row
    })
    data class Subject(val id:String,val box:List<Double>)
    /** Match the native authored subject bounds contract. No positional
     * inference, order-based ownership, or automatic face localization. */
    fun subjects(construction:JSONObject):List<Subject>?{
        val chars=construction.optJSONArray("characters")?:return null
        val scene=construction.optJSONObject("scene")?:return null
        val output=mutableListOf<Subject>()
        for(i in 0 until chars.length()){
            val id=chars.getJSONObject(i).getString("id");if(output.any{it.id==id})return null
            val matches=linkedSetOf<List<Double>>();val pending=ArrayDeque<Any>();pending.add(scene)
            while(pending.isNotEmpty())when(val value=pending.removeLast()){
                is JSONObject->{
                    if(listOf("characterIdentity","character","subject","identity").any{value.opt(it)==id}){
                        value.optJSONArray("bounds")?.takeIf{it.length()==4}?.let{bounds->
                            val box=(0..3).map{bounds.optDouble(it,Double.NaN)}
                            if(box.all{it.isFinite()&&it in 0.0..1.0}&&box[0]<box[2]&&box[1]<box[3])matches.add(box)
                        }
                    }
                    value.keys().asSequence().filter{it!="artworkObservation"}.forEach{key->value.opt(key)?.let{pending.add(it)}}
                }
                is JSONArray->for(j in 0 until value.length())value.opt(j)?.let{pending.add(it)}
            }
            if(matches.size!=1)return null;output.add(Subject(id,matches.single()))
        }
        return output.takeIf{it.isNotEmpty()}
    }
    private fun inside(box:List<Double>,x:Double,y:Double)=x>=box[0]&&x<box[2]&&y>=box[1]&&y<box[3]
    fun parent(file:RandomAccessFile,w:Int,h:Int,subject:Subject,all:List<Subject>,side:Int,rasterSha:String,cancel:()->Unit):JSONObject?{
        val a=subject.box;val spanW=a[2]-a[0];val spanH=a[3]-a[1]
        require(p.sha.matches(rasterSha)&&side>0&&w>0&&h>0)
        val rgba=NexusCanvasProjection.projectRegion(file,w,h,a[0]*w,a[1]*h,spanW*w,spanH*h,side,side,w,h,true,cancel)
        var visible=0
        for(y in 0 until side){cancel();for(x in 0 until side){
            val gx=a[0]+(x+0.5)*spanW/side;val gy=a[1]+(y+0.5)*spanH/side;val at=(y*side+x)*4
            val sx=(gx*w-0.5).coerceIn(0.0,w-1.0);val sy=(gy*h-0.5).coerceIn(0.0,h-1.0)
            val xs=if(sx==sx.toInt().toDouble())listOf(sx.toInt())else listOf(sx.toInt(),minOf(w-1,sx.toInt()+1))
            val ys=if(sy==sy.toInt().toDouble())listOf(sy.toInt())else listOf(sy.toInt(),minOf(h-1,sy.toInt()+1))
            // All actual source interpolation taps must remain in the
            // uniquely authored aperture. Never mix a competing subject
            // into this parent's reference moment through a crop edge.
            if(xs.any{ix->ys.any{iy->val px=(ix+0.5)/w;val py=(iy+0.5)/h;
                    !inside(a,px,py)||all.any{it.id!=subject.id&&inside(it.box,px,py)}}})rgba.fill(0,at,at+4)
            if((rgba[at+3].toInt() and 255)>0)visible++
        }}
        if(visible==0)return null
        return JSONObject().put("parentRasterSha256",rasterSha).put("projectionSha256",sha(rgba)).put("width",side).put("height",side).put("rgba",p.hex(rgba))
    }
    fun verifyPlan(plan:JSONObject,source:JSONObject,subject:Subject,parentSha:String,revision:String,head:String){
        require(plan.getString("schema")==SCHEMA&&plan.getString("identity")==subject.id&&plan.getString("identity")==source.getString("identity")&&
            plan.getString("parentRasterSha256")==parentSha&&plan.getString("producerRevision")==revision&&plan.getString("artworkHead")==head&&
            !plan.getBoolean("identityEstablished")&&p.sha.matches(plan.getString("digest"))&&p.same(plan.getJSONObject("knowledge"),source.getJSONObject("knowledgePin")))
        val bounds=plan.getJSONArray("bounds");require(bounds.length()==4&&(0..3).all{bounds.getDouble(it)==subject.box[it]})
        val observed=plan.getJSONArray("referenceViews");val expected=source.getJSONArray("views");require(observed.length()==expected.length())
        for(i in 0 until observed.length()){
            for(key in listOf("originalSha256","projectionSha256"))require(observed.getJSONObject(i).getString(key)==expected.getJSONObject(i).getString(key))
            for(key in listOf("width","height"))require(observed.getJSONObject(i).getInt(key)==expected.getJSONObject(i).getInt(key))
        }
        val delta=plan.getJSONArray("delta");require(delta.length()>0&&(0 until delta.length()).all{delta.getDouble(it).isFinite()})
        val local=plan.getJSONObject("local")
        require(local.getString("schema")=="asterion.artwork-k01-local-latent-consensus/1"&&!local.getBoolean("claimsNamedPart")&&!local.getBoolean("claimsIdentity"))
        fun grid(raw:JSONArray):Long{require(raw.length()==2&&raw.getLong(0)>0&&raw.getLong(1)>0);return Math.multiplyExact(raw.getLong(0),raw.getLong(1))}
        val extent=grid(local.getJSONArray("grid"));val reference=local.getJSONArray("referenceGrids")
        require(reference.length()==expected.length()&&(0 until reference.length()).all{reference.getJSONArray(it).toString()==local.getJSONArray("grid").toString()})
        val cells=local.getJSONArray("cells");val status=local.getString("status");require(status=="measured"||status=="resource-deferred"&&cells.length()==0);var last=-1L
        for(i in 0 until cells.length()){
            val row=cells.getJSONObject(i);val index=row.getLong("index");val direction=row.getJSONArray("delta")
            require(index>last&&index<extent&&direction.length()==delta.length()&&(0 until direction.length()).all{direction.getDouble(it).isFinite()}&&(0 until direction.length()).any{direction.getDouble(it)!=0.0});last=index
            val witnesses=row.getJSONArray("witnesses");val distinct=mutableSetOf<Int>();require(witnesses.length()>=2)
            for(j in 0 until witnesses.length()){val pair=witnesses.getJSONArray(j);val v=pair.getInt(0);val cell=pair.getLong(1);require(pair.length()==2&&v in 0 until reference.length()&&distinct.add(v)&&cell>=0&&cell<grid(reference.getJSONArray(v)))}
        }
    }
    fun hasDirection(plan:JSONObject)=plan.getJSONArray("delta").let{row->(0 until row.length()).any{row.getDouble(it)!=0.0}}||
        plan.getJSONObject("local").getJSONArray("cells").length()>0
    fun verifyApplied(plans:JSONArray,parentSha:String,actual:JSONObject){
        require(actual.getString("schema")=="asterion.artwork-k01-latent-reference-applied/2"&&!actual.getBoolean("namedPartEstablished")&&actual.getString("parentRasterSha256")==parentSha&&!actual.getBoolean("identityEstablished"))
        val digests=actual.getJSONArray("planDigests");require(digests.length()==plans.length()&&(0 until plans.length()).all{digests.getString(it)==plans.getJSONObject(it).getString("digest")})
        require(actual.getLong("changedLatentCells")>=0&&actual.getLong("changedLatentCodes")>=0&&actual.getLong("localChangedCells")>=0&&actual.getLong("localChangedCodes")>=0)
    }
}
