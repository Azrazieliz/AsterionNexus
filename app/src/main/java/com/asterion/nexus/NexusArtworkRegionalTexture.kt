package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Full-resolution fine evidence in exact authored apertures. These are
 * Character/Theme construction bounds, NOT detected eyes, hair, materials
 * or independently proven semantic pixel masks. The very same technical
 * texture comparator as whole Artwork applies on matching visible support.
 * One region's coherent gain may not purchase degradation in another. */
internal object NexusArtworkRegionalTexture{
    const val SCHEMA="asterion.artwork-authored-regional-texture/1"
    private val p=NexusCorpusProtocol
    data class Scope(val id:String,val origin:String,val bounds:List<Double>,val authority:String){
        init{require(id.isNotBlank()&&bounds.size==4&&bounds.all{it.isFinite()&&it in 0.0..1.0}&&bounds[0]<bounds[2]&&bounds[1]<bounds[3]&&p.sha.matches(authority))}
        fun wire()=JSONObject().put("id",id).put("origin",origin).put("bounds",JSONArray(bounds)).put("authority",authority)
    }
    fun scopes(construction:JSONObject):List<Scope>{
        val scopes=linkedMapOf<String,Scope>()
        val identities=construction.optJSONArray("characters")
        val characterRows=(0 until (identities?.length()?:0)).map{checkNotNull(identities).getJSONObject(it)}.associateBy{it.getString("id")}
        for(subject in NexusArtworkIdentityReference.authoredSubjects(construction)){
            val row=characterRows[subject.id]?:continue
            val key=p.digest(JSONObject().put("kind","authored-character-aperture").put("identity",subject.id).put("bounds",JSONArray(subject.box)))
            // Exact selected Character context and authored bounds, not a
            // claim that the current generated pixels establish identity.
            val source=p.digest(JSONObject().put("selectedCharacter",row).put("bounds",JSONArray(subject.box)))
            scopes[key]=Scope(key,"authored-character-aperture",subject.box,source)
        }
        val theme=construction.optJSONObject("themeAuthority")
        val source=construction.optJSONObject("themeRasterSource")
        val wire=construction.optString("themeRasterWire")
        if(theme!=null&&source!=null&&theme.optString("profile")=="K03"&&source.optString("schema")=="asterion.theme-raster-observation/1"&&
            p.sha.matches(theme.optString("projectionSha256"))&&p.digest(wire)==theme.getString("projectionSha256")&&p.same(JSONObject(wire),source)){
            val regions=source.optJSONArray("regions")
            for(i in 0 until (regions?.length()?:0)){
                val region=checkNotNull(regions).getJSONObject(i)
                val id=region.optString("id").takeIf{it.isNotBlank()}?:continue
                val scope=region.optString("scope","visible-region")
                if(scope !in setOf("visible-region","image-plane"))continue
                val bounds=region.optJSONArray("bounds")?.takeIf{it.length()==4}?.let{a->(0..3).map{a.optDouble(it,Double.NaN)}}?:continue
                if(!bounds.all{it.isFinite()&&it in 0.0..1.0}||bounds[0]>=bounds[2]||bounds[1]>=bounds[3])continue
                val key=p.digest(JSONObject().put("theme",theme).put("region",id).put("bounds",JSONArray(bounds)))
                scopes[key]=Scope(key,"signed-theme-aperture",bounds,p.digest(JSONObject().put("authority",theme).put("region",region)))
            }
        }
        return scopes.values.sortedBy{it.id}
    }
    private data class Rect(val left:Int,val top:Int,val right:Int,val bottom:Int){
        val width get()=right-left
        val height get()=bottom-top
        fun wire()=JSONArray(listOf(left,top,right,bottom))
    }
    private data class Region(val scope:Scope,val rect:Rect,val evidence:NexusArtworkTextureEvidence,val row:ByteArray){
        fun wire()=JSONObject().put("scope",scope.wire()).put("originalPixelAperture",rect.wire()).put("texture",evidence.receipt())
    }
    class Collector(scopes:List<Scope>,private val width:Int,private val height:Int,vertical:BooleanArray,horizontal:BooleanArray){
        private val roster=JSONArray(scopes.map(Scope::wire))
        private val key=p.digest(JSONObject().put("width",width).put("height",height).put("scopes",roster))
        private val candidates=scopes.mapNotNull{scope->
            val b=scope.bounds
            val rect=Rect(ceil(b[0]*width).toInt(),ceil(b[1]*height).toInt(),floor(b[2]*width).toInt(),floor(b[3]*height).toInt())
            if(rect.width>=5&&rect.height>=5)scope to rect else null // actual five-sample stencil needs full visible support
        }
        private val estimate=candidates.fold(0L){total,(_,r)->Math.addExact(total,Math.addExact(r.width.toLong()*32,r.height.toLong()+4096))}
        private val vm=Runtime.getRuntime()
        private val deferred=estimate>(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/8
        private val regions=if(deferred)emptyList()else candidates.map{(scope,r)->
            Region(scope,r,NexusArtworkTextureEvidence(r.width,r.height,vertical.copyOfRange(r.left,r.right),horizontal.copyOfRange(r.top,r.bottom)),ByteArray(r.width*4))
        }
        private var y=0
        fun append(source:ByteArray){
            require(y<height&&source.size==width*4)
            for(region in regions)if(y in region.rect.top until region.rect.bottom){
                source.copyInto(region.row,0,region.rect.left*4,region.rect.right*4)
                region.evidence.append(region.row)
            }
            y++
        }
        fun receipt():JSONObject{
            require(y==height)
            return JSONObject().put("schema",SCHEMA).put("scopeDigest",key).put("roster",roster)
                .put("state",if(deferred)"resource-deferred" else if(regions.isEmpty())"no-measurable-apertures" else "actual-full-resolution")
                .put("regions",JSONArray(regions.map(Region::wire))).put("unmeasurableApertures",roster.length()-candidates.size)
                .put("claimsNamedPart",false).put("artisticAcceptance","unreviewed")
        }
    }

    /** null means no comparable regional gain/loss, not perfect detail.
     * If a parent region actually had visible measured support, losing
     * those observations (including a deferred candidate) cannot buy an
     * apparent gain. Existing exact matched-support tolerance is reused. */
    fun compare(before:JSONObject?,after:JSONObject?):Boolean?{
        if(before==null||before.optString("schema")!=SCHEMA)return null
        val original=before.optJSONArray("regions")?:return null
        if(before.optString("state")!="actual-full-resolution"||original.length()==0)return null
        val measured=(0 until original.length()).map(original::getJSONObject).filter{it.getJSONObject("texture").optDouble("visibleDirectionWeight",0.0)>0.0}
        if(measured.isEmpty())return null
        if(after==null||after.optString("schema")!=SCHEMA||after.optString("state")!="actual-full-resolution"||
            after.optString("scopeDigest")!=before.optString("scopeDigest"))return false
        val rows=after.getJSONArray("regions")
        val byId=(0 until rows.length()).map(rows::getJSONObject).associateBy{it.getJSONObject("scope").getString("id")}
        var gain=false
        for(row in measured){
            val next=byId[row.getJSONObject("scope").getString("id")]?:return false
            if(!p.same(row.getJSONObject("scope"),next.getJSONObject("scope"))||
                p.canonical(row.getJSONArray("originalPixelAperture"))!=p.canonical(next.getJSONArray("originalPixelAperture")))return false
            val a=row.getJSONObject("texture");val z=next.getJSONObject("texture")
            val oldWeight=a.getDouble("visibleDirectionWeight");val newWeight=z.optDouble("visibleDirectionWeight",0.0)
            if(newWeight<=0.0||abs(oldWeight-newWeight)>max(oldWeight,newWeight)*0.01)return false
            when(NexusArtworkTextureEvidence.compare(a,z)){
                false->return false
                true->gain=true
                null->Unit
            }
        }
        return if(gain)true else null
    }
}
