package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/** Bounded locality for actual native frame features. Count sketch and
 * aggregate dispersion are numerical acquisition context, not semantic
 * identity or estimated video classification. No raster, ordered feature
 * sequence, soundtrack, or reconstructable media is retained here. */
internal object NexusVideoAppearanceContext {
    const val SPACE="e08-pooled-frame-count-sketch-context/1"
    const val WIDTH=24
    data class Accumulator(val count:Long,val dimension:Int,val sums:DoubleArray,val squares:DoubleArray){
        fun add(frame:JSONObject,active:()->Boolean):Accumulator {
            val vector=frame.getJSONArray("pooledFeatureMean")
            check(vector.length()>0&&(dimension==0||vector.length()==dimension))
            check(frame.getString("featureProjection")=="mean-of-actual-uncalibrated-region-features/1")
            var scale=0.0
            for(i in 0 until vector.length()){
                if((i and 1023)==0&&!active())throw java.io.InterruptedIOException("Video context observation paused")
                val v=vector.getDouble(i);check(v.isFinite());scale=maxOf(scale,abs(v))
            }
            if(scale==0.0)scale=1.0
            var norm=0.0
            for(i in 0 until vector.length()){
                if((i and 1023)==0&&!active())throw java.io.InterruptedIOException("Video context observation paused")
                val x=vector.getDouble(i)/scale;norm+=x*x
            }
            val divisor=sqrt(norm).coerceAtLeast(1e-12)
            val sketch=DoubleArray(WIDTH)
            for(i in 0 until vector.length()){
                // Fixed deterministic projection only for candidate indexing.
                // The incoming values are the acquired native E08 representation.
                if((i and 1023)==0&&!active())throw java.io.InterruptedIOException("Video context observation paused")
                var h=i.toLong()*0x9e3779b9L+0x7f4a7c15L
                h=(h xor (h ushr 16))*0x85ebca6bL
                val bin=((h ushr 1) and Long.MAX_VALUE).rem(WIDTH.toLong()).toInt()
                val sign=if((h and 1L)==0L)1.0 else -1.0
                sketch[bin]+=sign*(vector.getDouble(i)/scale)/divisor
            }
            val length=sqrt(sketch.sumOf{it*it}).coerceAtLeast(1e-12)
            for(i in sketch.indices){
                val v=(sketch[i]/length).coerceIn(-1.0,1.0)
                sums[i]+=v;squares[i]+=v*v
            }
            return Accumulator(Math.addExact(count,1L),vector.length(),sums,squares)
        }
        fun wire()=JSONObject().put("space",SPACE).put("count",count).put("dimension",dimension)
            .put("sum",JSONArray(sums.toList())).put("sumSquares",JSONArray(squares.toList()))
        fun descriptor():DoubleArray{
            check(count>0)
            return DoubleArray(WIDTH*2){i->
                val j=i%WIDTH;val mean=sums[j]/count
                if(i<WIDTH)mean.coerceIn(-1.0,1.0) else sqrt((squares[j]/count-mean*mean).coerceAtLeast(0.0)).coerceIn(0.0,1.0)
            }
        }
    }
    fun empty()=Accumulator(0,0,DoubleArray(WIDTH),DoubleArray(WIDTH))
    fun decode(row:JSONObject):Accumulator{
        check(row.getString("space")==SPACE)
        fun read(key:String):DoubleArray{
            val a=row.getJSONArray(key);check(a.length()==WIDTH)
            return DoubleArray(WIDTH){a.getDouble(it).also{v->check(v.isFinite())}}
        }
        val n=row.getLong("count");val d=row.getInt("dimension");check(n>=0&&d>=0)
        return Accumulator(n,d,read("sum"),read("sumSquares"))
    }
    // Six distinct sign-pattern bands, with dispersion above a coarse
    // boundary; union of bands is only an approximate retrieval index.
    fun bands(v:DoubleArray)=List(6){band->
        var key=0
        for(j in 0 until 4){
            val axis=band*4+j
            if(v[axis]>=0.0)key=key or (1 shl j)
            if(v[axis+WIDTH]>=0.18)key=key or (1 shl (j+4))
        }
        key
    }
    fun distance(a:DoubleArray,b:DoubleArray):Double{
        check(a.size==WIDTH*2&&b.size==a.size)
        return a.indices.sumOf{j->val d=a[j]-b[j];d*d}/a.size
    }
}
