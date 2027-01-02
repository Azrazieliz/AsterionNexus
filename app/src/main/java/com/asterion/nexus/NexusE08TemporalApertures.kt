package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/** Exact temporal correspondence observations in the actually acquired raw
 * E08 field. No semantic identity, subject mask or motion ground truth is
 * inferred from these numerical matches; ambiguity remains unobserved. */
internal object NexusE08TemporalApertures {
    private val p=NexusCorpusProtocol
    internal data class Anchor(val body:JSONObject){
        val digest get()=p.digest(body)
        val ordinal get()=body.getLong("ordinal")
        val projection get()=body.getJSONObject("projection")
    }
    fun anchor(source:String,bytes:Long,clock:String,track:Int,ordinal:Long,position:JSONObject,pixel:String,basis:String,
               projection:JSONObject):Anchor {
        require(p.sha.matches(source)&&p.sha.matches(clock)&&p.sha.matches(pixel)&&p.sha.matches(basis)&&bytes>0&&track>=0&&ordinal>=0)
        require(position.getLong("denominator")>0);position.getLong("numerator")
        require(projection.getString("schema")=="asterion.e08-ordinary-region-projection/1"&&
            projection.getString("encoding")=="relative-symmetric-int8/1"&&projection.opt("canonicalWrite")==false&&
            projection.opt("semanticLabelEstablished")==false)
        return Anchor(JSONObject().put("schema","nexus.e08-raw-video-aperture-anchor/1").put("source",source).put("bytes",bytes)
            .put("clock",clock).put("track",track).put("ordinal",ordinal).put("position",p.copy(position))
            .put("pixel",pixel).put("basis",basis).put("projectionDigest",p.digest(projection))
            .put("projection",p.copy(projection)).put("canonicalWrite",false).put("semanticIdentityEstablished",false))
    }
    fun restore(body:JSONObject,digest:String):Anchor{
        require(p.sha.matches(digest)&&p.digest(body)==digest&&body.getString("schema")=="nexus.e08-raw-video-aperture-anchor/1")
        val result=anchor(body.getString("source"),body.getLong("bytes"),body.getString("clock"),body.getInt("track"),body.getLong("ordinal"),
            body.getJSONObject("position"),body.getString("pixel"),body.getString("basis"),body.getJSONObject("projection"))
        require(result.digest==digest)
        return result
    }
    private data class Region(val id:Int,val bounds:LongArray,val vector:DoubleArray)
    private data class Projection(val regions:List<Region>,val global:DoubleArray)
    private fun normalized(row:DoubleArray):Boolean{
        val n=sqrt(row.sumOf{it*it})
        if(!n.isFinite()||n<=0.0)return false
        for(i in row.indices)row[i]/=n
        return true
    }
    private fun read(v:JSONObject,active:()->Boolean):Projection{
        val d=v.getInt("dimension");require(d>0)
        val extent=v.getJSONArray("sourceExtent");require(extent.length()==2)
        val w=extent.getLong(1);val h=extent.getLong(0);require(w>0&&h>0)
        val global=DoubleArray(d);val ids=HashSet<Int>()
        val rows=v.getJSONArray("regions")
        val regions=List(rows.length()){i->
            if(!active())throw java.io.InterruptedIOException("Temporal aperture evidence interrupted")
            val r=rows.getJSONObject(i);val id=r.getInt("region")
            require(id>=0&&id<v.getInt("sourceRegionRows")&&ids.add(id))
            val bounds=r.getJSONArray("sourceBounds");require(bounds.length()==4)
            val b=LongArray(4,bounds::getLong)
            require(b[0]>=0&&b[1]>=0&&b[2]>0&&b[3]>0&&b[0]<=w-b[2]&&b[1]<=h-b[3])
            val direction=r.getString("direction");require(direction.length.toLong()==d.toLong()*2L)
            val data=DoubleArray(d){j->
                val high=direction[j*2].digitToIntOrNull(16)?:error("Invalid acquired numerical direction")
                val low=direction[j*2+1].digitToIntOrNull(16)?:error("Invalid acquired numerical direction")
                ((high*16+low).toByte().toInt()).also{require(it in -127..127)}.toDouble()
            }
            require(normalized(data))
            val area=(b[2].toDouble()/w)*(b[3].toDouble()/h)
            for(j in 0 until d)global[j]+=data[j]*area
            Region(id,b,data)
        }
        // A feature field with no direction cannot establish independent
        // contrast to its scene. A zero mean remains explicitly zero.
        normalized(global)
        return Projection(regions,global)
    }
    private fun dot(a:DoubleArray,z:DoubleArray):Double{
        var v=0.0
        for(i in a.indices)v+=a[i]*z[i]
        return v.coerceIn(-1.0,1.0)
    }
    private class Winner {
        var index=-1;var best=Double.NEGATIVE_INFINITY;var second=Double.NEGATIVE_INFINITY
        fun consider(i:Int,score:Double){
            if(score>best){second=best;best=score;index=i}else if(score>second)second=score
        }
        val margin get()=best-second
    }
    /** One exact reciprocal rival comparison in each direction. No fixed
     * per-subject detector, spatial identity assumption or unobserved-region
     * completion. Bounded by actual operation and resident grants. */
    fun observe(left:Anchor,right:Anchor,memory:Long,work:Long,active:()->Boolean):JSONObject{
        fun result(state:String)=JSONObject().put("schema","nexus.e08-raw-temporal-aperture-evidence/1").put("state",state)
            .put("source",right.body.getString("source")).put("clock",right.body.getString("clock")).put("track",right.body.getInt("track"))
            .put("leftOrdinal",left.ordinal).put("rightOrdinal",right.ordinal).put("leftAnchor",left.digest).put("rightAnchor",right.digest)
            .put("semanticIdentityEstablished",false).put("physicalCorrespondenceEstablished",false).put("wholeVideoClassification",false)
            .put("canonicalWrite",false).put("pairs",JSONArray())
        fun position(a:Anchor)=a.body.getJSONObject("position")
        val lp=position(left);val rp=position(right)
        val lt=java.math.BigInteger.valueOf(lp.getLong("numerator")).multiply(java.math.BigInteger.valueOf(rp.getLong("denominator")))
        val rt=java.math.BigInteger.valueOf(rp.getLong("numerator")).multiply(java.math.BigInteger.valueOf(lp.getLong("denominator")))
        require(left.ordinal<right.ordinal)
        require(listOf("source","bytes","clock","track","basis").all{left.body.get(it)==right.body.get(it)})
        if(lt>=rt)return result("no-strictly-advancing-presentation-clock")
        if(left.body.getString("pixel")==right.body.getString("pixel"))return result("identical-observed-raster")
        val a=left.projection;val z=right.projection
        val d=a.getInt("dimension")
        require(d==z.getInt("dimension")&&a.getJSONArray("sourceExtent").toString()==z.getJSONArray("sourceExtent").toString())
        val n=a.getJSONArray("regions").length().toLong();val m=z.getJSONArray("regions").length().toLong()
        if(n<2||m<2)return result("no-independent-rival-roster")
        val needed=runCatching{Math.multiplyExact(n+m,Math.addExact(Math.multiplyExact(d.toLong(),16),512))}.getOrDefault(Long.MAX_VALUE)
        val arithmetic=runCatching{Math.multiplyExact(Math.multiplyExact(n,m),d.toLong())}.getOrDefault(Long.MAX_VALUE)
        if(needed>memory||arithmetic>work)return result("resource-deferred")
        val l=read(a,active);val r=read(z,active)
        val bestL=Array(l.regions.size){Winner()};val bestR=Array(r.regions.size){Winner()}
        for(i in l.regions.indices){
            if(!active())throw java.io.InterruptedIOException("Temporal aperture evidence interrupted")
            for(j in r.regions.indices){
                val score=dot(l.regions[i].vector,r.regions[j].vector)
                bestL[i].consider(j,score);bestR[j].consider(i,score)
            }
        }
        val pairs=JSONArray()
        for(i in l.regions.indices){
            val aWin=bestL[i];val j=aWin.index;if(j<0)continue
            val zWin=bestR[j]
            if(zWin.index!=i||aWin.margin<=1e-12||zWin.margin<=1e-12||aWin.best<=0.0)continue
            val u=l.regions[i];val v=r.regions[j]
            // Matching an entire scene direction cannot establish a local
            // correspondence; retain only distinctive reciprocal evidence.
            if(aWin.best<=dot(u.vector,r.global)+1e-12||aWin.best<=dot(v.vector,l.global)+1e-12)continue
            pairs.put(JSONObject().put("leftRegion",u.id).put("rightRegion",v.id).put("leftBounds",JSONArray(u.bounds.toList()))
                .put("rightBounds",JSONArray(v.bounds.toList())).put("appearanceCosine",aWin.best)
                .put("leftMargin",aWin.margin).put("rightMargin",zWin.margin).put("semanticIdentityEstablished",false))
        }
        return result("measured-reciprocal-appearance").put("pairs",pairs).put("leftRegions",n).put("rightRegions",m)
            .put("comparisonWork",arithmetic)
    }
}
