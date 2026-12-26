package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Independent evaluation of actual authored cyclic Motion laws at interior
 * times, including value and physical derivative. A constant or incorrect
 * function that happens to close at the period is not adequate. This tests
 * the owned law, not observational motion accuracy or rendered animation. */
internal object NexusCreatorMotionQualification {
    data class Sample(val position:List<Double>, val velocity:List<Double>)
    private fun vector(a:JSONArray):List<Double>?=(0 until a.length()).map{i->
        (a.opt(i) as? Number)?.toDouble()?.takeIf(Double::isFinite)?:return null
    }.takeIf{it.isNotEmpty()}
    fun period(source:JSONObject):Double?{
        val a=source.optJSONArray("period")?:return null
        if(a.length()!=2)return null
        val n=(a.opt(0) as? Number)?.toDouble()?:return null
        val d=(a.opt(1) as? Number)?.toDouble()?:return null
        return (n/d).takeIf{n>0&&d>0&&it>0&&it.isFinite()}
    }
    fun sample(source:JSONObject,time:Double):Sample?=runCatching{
        val period=period(source)?:return null;val shift=source.optDouble("phase",0.0)
        if(!time.isFinite()||!shift.isFinite())return null
        val raw=time/period+shift;val phase=raw-floor(raw)
        when(source.optString("basis")){
            "harmonic"->{
                val offset=vector(source.getJSONArray("offset"))?:return null
                val value=offset.toMutableList();val derivative=MutableList(value.size){0.0}
                val terms=source.getJSONArray("harmonics")
                repeat(terms.length()){j->
                    val term=terms.getJSONObject(j);val order=term.optDouble("order")
                    if(!order.isFinite()||order<=0||order!=floor(order))return null
                    val sine=vector(term.getJSONArray("sin"))?:return null
                    val cosine=vector(term.getJSONArray("cos"))?:return null
                    if(sine.size!=value.size||cosine.size!=value.size)return null
                    val angle=2*PI*order*phase;val speed=2*PI*order/period
                    for(i in value.indices){value[i]+=sine[i]*sin(angle)+cosine[i]*cos(angle)
                        derivative[i]+=speed*(sine[i]*cos(angle)-cosine[i]*sin(angle))}
                }
                Sample(value,derivative)
            }
            "periodic-cubic"->{
                val controls=source.getJSONArray("controls");val n=controls.length()
                if(n<4)return null
                val x=phase*n;val i=floor(x).toInt()%n;val t=x-floor(x)
                val points=listOf((i+n-1)%n,i,(i+1)%n,(i+2)%n).map{vector(controls.getJSONArray(it))?:return null}
                if(points.map{it.size}.distinct().size!=1)return null
                // Catmull-Rom as a cubic Bezier, independently evaluated
                // with de Casteljau and first-difference derivative.
                fun lerp(a:Double,b:Double)=(1-t)*a+t*b
                val value=mutableListOf<Double>();val derivative=mutableListOf<Double>()
                for(d in points[0].indices){
                    val p0=points[1][d];val p3=points[2][d]
                    val p1=p0+(points[2][d]-points[0][d])/6
                    val p2=p3-(points[3][d]-points[1][d])/6
                    val a=lerp(p0,p1);val b=lerp(p1,p2);val c=lerp(p2,p3)
                    value+=lerp(lerp(a,b),lerp(b,c))
                    val da=3*(p1-p0);val db=3*(p2-p1);val dc=3*(p3-p2)
                    derivative+=lerp(lerp(da,db),lerp(db,dc))*n/period
                }
                Sample(value,derivative)
            }
            else->return null
        }.takeIf{it.position.all(Double::isFinite)&&it.velocity.all(Double::isFinite)}
    }.getOrNull()
    fun probes(source:JSONObject):List<Double>{
        val period=period(source)?:return emptyList()
        val times=listOf(0.0,period*0.371,period*0.813,period*1.371)
        return times.takeIf{it.all{t->sample(source,t)!=null}}?:emptyList()
    }
    fun compare(driver:JSONObject,id:String,time:Double,result:JSONObject):Boolean{
        val expected=sample(driver,time)?:return false
        if(result.optBoolean("receiverModified",true))return false
        if(result.has("time")&&result.optDouble("time")!=time)return false
        val rows=result.optJSONArray("drivers")?:return false
        val row=(0 until rows.length()).mapNotNull{rows.optJSONObject(it)}.singleOrNull{it.optString("id")==id}?:return false
        for(key in listOf("target","frame","units","effect"))if(driver.has(key)&&row.opt(key)!=driver.opt(key))return false
        fun close(a:List<Double>,b:JSONArray?):Boolean{
            val values=b?.let(::vector)?:return false
            return a.size==values.size&&a.zip(values).all{(x,y)->abs(x-y)<=1e-8*maxOf(1.0,abs(x),abs(y))}
        }
        return close(expected.position,row.optJSONArray("value"))&&close(expected.velocity,row.optJSONArray("derivative"))
    }
}
