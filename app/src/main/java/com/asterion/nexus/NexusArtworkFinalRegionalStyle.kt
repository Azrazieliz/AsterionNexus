package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/** Observed final image-plane relation, not a segmentation, identity or style
 * quality verdict. The exact selected native registration and its held
 * original law define what may be measured; rejected candidates do not. */
internal object NexusArtworkFinalRegionalStyle {
    const val SCHEMA="nexus.artwork-final-regional-style/1"
    private val p=NexusCorpusProtocol
    private val metrics=listOf("relativeLuminance","relativeLocalContrast","relativeRedGreen","relativeBlueGreen")
    private val keys=listOf("profile","namespace","revision","sha256","manifestChunk")
    internal data class Law(val phase:String,val raster:String,val registration:String,val bounds:List<Double>,val row:JSONObject,val pairedBounds:List<Double>?=null)
    internal data class Plan(val style:JSONObject,val theme:JSONObject,val laws:List<Law>)
    private fun rows(a:JSONArray?)=(0 until (a?.length()?:0)).map{a!!.getJSONObject(it)}
    private fun binds(a:JSONObject,b:JSONObject)=keys.all{a.has(it)&&a.get(it)==b.opt(it)}
    fun plan(record:JSONObject):Plan?{
        val c=record.optJSONObject("artworkConstruction")?:return null
        val style=c.optJSONObject("styleReferenceAuthority")?:return null
        val theme=c.optJSONObject("themeAuthority")?:return null
        val source=c.optJSONObject("styleReferenceAppearanceEvidence")?:return null
        val projection=c.optJSONObject("themeRasterSource")?:return null
        if(style.optString("profile")!="K04"||theme.optString("profile")!="K03"||
            !binds(style,source.getJSONObject("authority"))||source.optBoolean("identityEstablished",true)||source.optBoolean("qualityAccepted",true)||
            p.digest(c.getString("styleReferenceWire"))!=style.optString("evidenceSha256")||
            !p.same(JSONObject(c.getString("styleReferenceWire")),source)||
            p.digest(c.getString("themeRasterWire"))!=theme.optString("projectionSha256")||
            !p.same(JSONObject(c.getString("themeRasterWire")),projection))return null
        val selected=rows(record.optJSONArray("artworkKnowledgeEvidence")).map{it.optJSONObject("source")?:it}
        if(selected.none{binds(style,it)}||selected.none{binds(theme,it)})return null
        val laws=linkedMapOf<Pair<String,String>,Law>()
        for(phase in rows(record.optJSONArray("artworkPhases"))){
            val winner=if(phase.optString("state")=="constructed")phase.optJSONObject("construction")?.takeIf{it.optString("rasterSha256")==phase.optString("rasterSha256")}
            else if(phase.optString("selection")=="candidate")rows(phase.optJSONArray("candidates")).singleOrNull{it.optString("seed")==phase.optString("winnerSeed")&&it.optString("rasterSha256")==phase.optString("winnerRasterSha256")}else null
            if(winner==null)continue
            val field=winner.optJSONObject("globalParentField")?:continue
            if(field.optLong("nativeObservedWindowsThisRun")<=0)continue
            val registration=field.optJSONObject("actualStyleRegistration")?:continue
            if(registration.optString("schema")!=NexusArtworkGlobalField.STYLE_FIELD||registration.optString("state")!="registered"||
                !registration.optBoolean("actualRegionalMeasurements")||!registration.optBoolean("visibleOwnershipUnchanged")||
                !registration.optBoolean("alphaUnchanged")||registration.optBoolean("rawSourcePixelsPasted",true)||
                !p.same(registration.getJSONObject("source"),style)||!p.same(registration.getJSONObject("themeSource"),theme))continue
            for(row in rows(registration.optJSONArray("relations"))){
                val reg=rows(projection.getJSONArray("regions")).singleOrNull{it.getString("id")==row.optString("region")}?:continue
                if(reg.optString("scope")!="image-plane"||reg.optBoolean("swatchInvariant"))continue
                val role=reg.optJSONObject("styleRegion")?:continue
                if(!p.same(role,row.getJSONObject("role")))continue
                val law=rows(source.optJSONArray("roleConditionedRelativeAppearance")).singleOrNull{
                    it.optString("acquiredRolePath")==role.optString("rolePath")&&it.optString("acquiredRegionLabel")==role.optString("regionLabel")}?:continue
                val metric=row.optString("metric");if(metric !in metrics)continue
                val m=rows(law.optJSONArray("conditionalRelativeAppearance")).singleOrNull{it.optString("metric")==metric}?:continue
                val range=row.getJSONArray("fitRange")
                val lo=range.optDouble(0);val hi=range.optDouble(1);val held=m.optDouble("heldMeasured")
                if(range.length()!=2||!lo.isFinite()||!hi.isFinite()||lo>hi||held !in lo..hi||!m.optBoolean("heldDirectionAgrees")||
                    p.canonical(range)!=p.canonical(m.getJSONArray("fitRange"))||p.canonical(row.getJSONArray("fitOriginals"))!=p.canonical(law.getJSONArray("fitOriginals"))||
                    row.optString("heldOriginal")!=law.optString("withheldOriginal"))continue
                val old=row.optDouble("beforeResidual");val after=row.optDouble("afterResidual")
                if(!old.isFinite()||!after.isFinite()||old<0||after<0||after>old+1e-12)continue
                val b=reg.getJSONArray("bounds");if(b.length()!=4)continue
                val bounds=(0..3).map{b.optDouble(it)}
                if(bounds.any{it !in 0.0..1.0}||bounds[0]>=bounds[2]||bounds[1]>=bounds[3])continue
                laws[row.getString("region") to metric]=Law(phase.getString("phase"),winner.getString("rasterSha256"),p.digest(registration),bounds,p.copy(row))
            }
            for(row in rows(registration.optJSONArray("pairedRelations"))){
                fun region(role:JSONObject):JSONObject?=rows(projection.getJSONArray("regions")).singleOrNull{
                    it.optString("scope")=="image-plane"&&!it.optBoolean("swatchInvariant")&&it.optJSONObject("styleRegion")?.let{r->p.same(r,role)}==true}
                fun bounds(reg:JSONObject):List<Double>?=reg.optJSONArray("bounds")?.takeIf{it.length()==4}?.let{a->
                    (0..3).map{a.optDouble(it)}.takeIf{v->v.all{it in 0.0..1.0}&&v[0]<v[2]&&v[1]<v[3]}}
                val left=row.optJSONObject("leftRole")?:continue;val right=row.optJSONObject("rightRole")?:continue
                val a=region(left)?:continue;val z=region(right)?:continue;val ab=bounds(a)?:continue;val zb=bounds(z)?:continue
                if(!(ab[2]<=zb[0]||zb[2]<=ab[0]||ab[3]<=zb[1]||zb[3]<=ab[1]))continue
                val law=rows(source.optJSONArray("pairedRoleRelativeAppearance")).singleOrNull{
                    p.same(it.getJSONObject("leftRole"),left)&&p.same(it.getJSONObject("rightRole"),right)}?:continue
                val metric=row.optString("metric");if(metric !in metrics)continue
                val m=rows(law.optJSONArray("conditionalRelativeAppearance")).singleOrNull{it.optString("metric")==metric}?:continue
                val range=row.getJSONArray("fitRange");val lo=range.optDouble(0);val hi=range.optDouble(1)
                if(range.length()!=2||m.optDouble("heldMeasured") !in lo..hi||!m.optBoolean("heldDirectionAgrees")||
                    p.canonical(range)!=p.canonical(m.getJSONArray("fitRange"))||p.canonical(row.getJSONArray("fitOriginals"))!=p.canonical(law.getJSONArray("fitOriginals"))||
                    row.optString("heldOriginal")!=law.optString("withheldOriginal"))continue
                val old=row.optDouble("beforeResidual");val after=row.optDouble("afterResidual")
                if(!old.isFinite()||!after.isFinite()||old<0||after<0||after>old+1e-12)continue
                laws["pair:"+a.getString("id")+":"+z.getString("id") to metric]=Law(phase.getString("phase"),winner.getString("rasterSha256"),
                    p.digest(registration),ab,p.copy(row),zb)
            }
        }
        return if(laws.isEmpty())null else Plan(style,theme,laws.values.toList())
    }
    private class Cell{
        var n=0L;var l=0.0;var l2=0.0;var rg=0.0;var bg=0.0
        fun add(r:Int,g:Int,b:Int){val light=((54*r+183*g+19*b+128) shr 8)/255.0;n++;l+=light;l2+=light*light;rg+=r/255.0-g/255.0;bg+=b/255.0-g/255.0}
        fun stats():DoubleArray{val m=l/n;return doubleArrayOf(m,sqrt((l2/n-m*m).coerceAtLeast(0.0)),rg/n,bg/n)}
    }
    internal class Capture(val width:Int,val height:Int,val plan:Plan){
        private val cells=Array(256){Cell()}
        private val pixel=IntArray(4);private var channel=0;private var x=0;private var y=0
        private fun grid(n:Int,k:Int)=((n.toLong()*k+15)/16).toInt()
        private fun cell(i:Int)=intArrayOf(grid(width,i%16),grid(height,i/16),grid(width,i%16+1),grid(height,i/16+1))
        fun add(bytes:ByteArray,offset:Int,length:Int){
            for(i in offset until offset+length){
                pixel[channel++]=bytes[i].toInt() and 255
                if(channel==4){
                    if(pixel[3]==255){val k=(y.toLong()*16/height).toInt()*16+(x.toLong()*16/width).toInt();cells[k].add(pixel[0],pixel[1],pixel[2])}
                    channel=0;if(++x==width){x=0;y++}
                }
            }
        }
        fun finish(raw:String,encoded:String):JSONObject{
            require(y==height&&x==0&&channel==0&&p.sha.matches(raw)&&p.sha.matches(encoded))
            val out=JSONArray()
            for(law in plan.laws){
                val sums=Array(2){DoubleArray(4)};val counts=LongArray(2);var incomplete=false
                for(i in cells.indices){
                    val r=cell(i);val a=doubleArrayOf(r[0].toDouble()/width,r[1].toDouble()/height,r[2].toDouble()/width,r[3].toDouble()/height)
                    val b=law.bounds
                    val inside=b[0]<=a[0]&&b[1]<=a[1]&&b[2]>=a[2]&&b[3]>=a[3]
                    val exterior=law.pairedBounds?.let{z->z[0]<=a[0]&&z[1]<=a[1]&&z[2]>=a[2]&&z[3]>=a[3]}
                        ?: (a[2]<=b[0]||a[3]<=b[1]||a[0]>=b[2]||a[1]>=b[3])
                    if(!inside&&!exterior)continue
                    val n=(r[2]-r[0]).toLong()*(r[3]-r[1]);if(n==0L)continue
                    val c=cells[i];if(c.n!=n){incomplete=true;break}
                    val k=if(exterior)1 else 0;counts[k]+=n;val stats=c.stats()
                    for(j in 0..3)sums[k][j]+=stats[j]*n
                }
                val row=p.copy(law.row).put("phase",law.phase).put("registeredCandidateRasterSha256",law.raster)
                    .put("registrationSha256",law.registration).put("bounds",JSONArray(law.bounds))
                law.pairedBounds?.let{row.put("pairedBounds",JSONArray(it))}
                if(incomplete||counts.any{it==0L})row.put("state","unresolved-opaque-support")
                else{
                    val j=metrics.indexOf(row.getString("metric"));val v=sums[0][j]/counts[0]-sums[1][j]/counts[1]
                    val range=row.getJSONArray("fitRange");val residual=maxOf(0.0,range.getDouble(0)-v,v-range.getDouble(1))
                    row.put("state","measured").put("insidePixels",counts[0]).put("outsidePixels",counts[1])
                        .put("final",v).put("finalResidual",residual)
                }
                out.put(row)
            }
            return JSONObject().put("schema",SCHEMA).put("source",plan.style).put("themeSource",plan.theme)
                .put("rgbaSha256",raw).put("encodedSha256",encoded).put("width",width).put("height",height)
                .put("cellGrid",16).put("scope","registered-image-plane-relative-opaque-raster")
                .put("relations",out).put("artisticAcceptance","unreviewed").put("causalUtilityEstablished",false)
        }
    }
}
