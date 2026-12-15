package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Two independent source-art points, each meeting a point on one prop.
 * Coordinates are fitted only at render time. Neither attachment infers
 * the hand, facing direction, or material of a subject. */
internal data class E04Contact(val source:String,val socket:E04Point,val grip:E04Point){
    init{require(NexusCorpusProtocol.uuid.matches(source))}
    fun json()=JSONObject().put("source",source).put("socket",socket.json()).put("grip",grip.json())
    companion object{
        fun read(row:JSONObject):E04Contact{
            fun point(field:String):E04Point{
                val uv=row.getJSONArray(field)
                require(uv.length()==2)
                return E04Point(uv.getDouble(0),uv.getDouble(1))
            }
            return E04Contact(row.getString("source"),point("socket"),point("grip"))
        }
    }
}

internal data class E04Hold(val a:E04Contact,val b:E04Contact,val start:Int,val end:Int,val factor:Double){
    init{
        require(start>=0&&end in start until Int.MAX_VALUE&&factor.isFinite()&&factor>=1.0)
        require(a.source!=b.source&&a.grip!=b.grip){"Use two holders and two different points on the prop."}
    }
    fun uses(id:String)=id==a.source||id==b.source
    fun json()=JSONObject().put("schema",SCHEMA).put("start",start).put("end",end).put("factor",factor)
        .put("a",a.json()).put("b",b.json())
    fun fitted(id:String,fit:(String,E04Point)->E04Point):E04Hold{
        fun pin(value:E04Contact)=value.copy(socket=fit(value.source,value.socket),grip=fit(id,value.grip))
        return copy(a=pin(a),b=pin(b))
    }
    fun verified(row:JSONObject,frames:Int):JSONObject{
        require(end<frames)
        return E04HoldWitness(this).apply{observe(row,0,frames)}.finish(frames)
    }
    companion object{
        const val SCHEMA="e04.planar-hold/1"
        fun read(row:JSONObject):E04Hold{
            val link=E04Hold(E04Contact.read(row.getJSONObject("a")),E04Contact.read(row.getJSONObject("b")),
                row.get("start") as Int,row.get("end") as Int,row.getDouble("factor"))
            require(NexusCorpusProtocol.same(row,link.json()))
            return link
        }
        fun check(layers:List<E04Layer>,focus:String?){
            if(layers.none{it.hold!=null})return
            val byId=layers.associateBy{it.id}
            for(prop in layers){
                prop.joint?.let{require(byId[it.parent]?.hold==null){"A held prop cannot drive another part."}}
                val hold=prop.hold?:continue
                require(prop.id!=focus){"Track a holder instead of the prop."}
                for(point in listOf(hold.a,hold.b)){
                    val source=requireNotNull(byId[point.source]){"Both holders must be in this shot."}
                    require(source.hold==null&&source.id!=prop.id){"Held props cannot drive another hold."}
                }
            }
        }
    }
}

/** Fold every emitted window, including windows wholly outside a hold.
 * A prefix draft proves only its own interval. Do not copy unrecognized
 * native fields or return private source locators to a project consumer. */
internal class E04HoldWitness(private val hold:E04Hold){
    private var cursor=0
    private var held=0
    private var first:JSONArray?=null
    private var last:JSONArray?=null
    private var peak=1.0
    private var error=0.0
    private fun active(until:Int)=(minOf(until,hold.end+1)-hold.start).coerceAtLeast(0)
    fun observe(row:JSONObject,offset:Int,count:Int){
        require(offset==cursor&&count>0)
        val next=Math.addExact(offset,count)
        val n=active(next)-active(offset)
        val sources=row.getJSONArray("sources")
        require(row.get("schema")==E04Hold.SCHEMA&&sources.length()==2&&
            sources.get(0)==hold.a.source&&sources.get(1)==hold.b.source&&
            row.get("start")==hold.start&&row.get("end")==hold.end&&row.get("held")==n)
        val factor=row.getDouble("factor")
        val scale=row.getDouble("peakFactor")
        val residual=row.getDouble("peakRelativeError")
        require(factor.isFinite()&&abs(factor/hold.factor-1.0)<1e-14)
        require(scale.isFinite()&&scale>=1.0&&scale/hold.factor<=1.0+1e-13&&residual in 0.0..1e-13)
        if(n==0){
            require(row.get("first")==JSONObject.NULL&&row.get("last")==JSONObject.NULL&&scale==1.0&&residual==0.0)
        }else{
            fun sample(field:String):JSONArray{
                val values=row.getJSONArray(field)
                require(values.length()==8)
                val v=List(8){values.getDouble(it)}
                require(v.all{it.isFinite()}&&(v[0]!=v[2]||v[1]!=v[3])&&v[4]<=0&&v[5]>0&&
                    abs(v[6]*v[6]+v[7]*v[7]-1.0)<1e-12)
                return JSONArray(v)
            }
            val opening=sample("first")
            val closing=sample("last")
            if(n==1)require(NexusCorpusProtocol.canonical(opening)==NexusCorpusProtocol.canonical(closing))
            if(first==null)first=opening
            last=closing
        }
        cursor=next;held=Math.addExact(held,n)
        peak=maxOf(peak,scale);error=maxOf(error,residual)
    }
    fun finish(frames:Int):JSONObject{
        require(frames>0&&frames==cursor&&held==active(frames))
        return JSONObject().put("schema",E04Hold.SCHEMA).put("sources",JSONArray().put(hold.a.source).put(hold.b.source))
            .put("start",hold.start).put("end",hold.end).put("factor",hold.factor)
            .put("held",held).put("first",first?:JSONObject.NULL).put("last",last?:JSONObject.NULL)
            .put("peakFactor",peak).put("peakRelativeError",error)
    }
}
