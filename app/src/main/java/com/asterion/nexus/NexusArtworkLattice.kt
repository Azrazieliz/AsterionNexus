package com.asterion.nexus

import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*

/** A single spatial latent, not a mosaic of independently integrated tiles.
 * Every field window sees an immutable slice of the SAME global state at
 * the SAME Heun time. Both half steps merge weighted velocities before any
 * cell can advance. Only the resulting shared state reaches the decoder. */
internal object NexusArtworkLattice {
    private const val schema="nexus.artwork-shared-heun/1"
    private val hex="0123456789abcdef".toCharArray()
    data class Tile(val x:Int,val y:Int)
    data class Geometry(val w:Int,val h:Int,val channels:Int,val tw:Int,val th:Int,val px:Int,val py:Int,val expanded:Boolean=false){
        init{require(w>=tw&&h>=th&&channels>0&&tw>0&&th>0&&px>0&&py>0)}
        val count=Math.multiplyExact(Math.multiplyExact(w,h),channels)
        val nativeCount=Math.multiplyExact(Math.multiplyExact(tw,th),channels)
        val frameW=Math.multiplyExact(w,px);val frameH=Math.multiplyExact(h,py)
        val tileW=Math.multiplyExact(tw,px);val tileH=Math.multiplyExact(th,py)
        private fun origins(n:Int,t:Int):List<Int>{
            if(n==t)return listOf(0)
            if(!expanded||n<=t+t/2)return listOf(0,n-t)
            val step=(t*3L/4).toInt().coerceAtLeast(1)
            return buildList{var i=0;while(i<n-t){add(i);i=(i.toLong()+step).coerceAtMost((n-t).toLong()).toInt()};add(n-t)}
        }
        val tiles=origins(h,th).flatMap{y->origins(w,tw).map{x->Tile(x,y)}}
        init{require(expanded||w.toLong()<=2L*tw&&h.toLong()<=2L*th)}
        fun slice(state:FloatArray,tile:Tile):FloatArray{
            require(state.size==count&&tile in tiles)
            val out=FloatArray(nativeCount)
            for(c in 0 until channels)for(y in 0 until th){
                val start=(c*h+tile.y+y)*w+tile.x
                state.copyInto(out,(c*th+y)*tw,start,start+tw)
            }
            return out
        }
        fun workspace():Long=Math.addExact(count.toLong()*28,frameW.toLong()*frameH*24+nativeCount.toLong()*44+tileW.toLong()*tileH*8+(2L shl 20))
    }
    /** Coarse foundation expands the acquired receptive field while the
     * later normal five-pass raster remains at the requested dimensions.
     * The additional option is omitted when it is not actually affordable. */
    fun geometry(targetW:Int,targetH:Int,tileW:Int,tileH:Int,lw:Int,lh:Int,channels:Int):Geometry?{
        if(targetW<=0||targetH<=0||lw<=0||lh<=0||channels<=0||tileW%lw!=0||tileH%lh!=0)return null
        val sx=tileW/lw;val sy=tileH/lh
        if(sx<=0||sy<=0)return null
        val scale=minOf(1.0,1.75*tileW/targetW,1.75*tileH/targetH)
        val w=ceil(targetW*scale/sx).toInt().coerceAtLeast(lw)
        val h=ceil(targetH*scale/sy).toInt().coerceAtLeast(lh)
        if(w==lw&&h==lh)return null
        return try{Geometry(w,h,channels,lw,lh,sx,sy)}catch(_:ArithmeticException){null}
    }
    private fun weights(n:Int)=FloatArray(n){sin(Math.PI*(it+.5)/n).let{v->(v*v).toFloat()}}
    private fun unsigned(bytes:ByteArray,at:Int):Double{
        var n=0L
        repeat(4){i->n=n or ((bytes[at+i].toInt() and 255).toLong() shl (8*i))}
        return (n+.5)/4294967296.0
    }
    fun noise(g:Geometry,seed:String,cancel:()->Unit):FloatArray{
        require(seed.length==64)
        val md=MessageDigest.getInstance("SHA-256")
        val prefix=(schema+"/noise/"+seed+"/${g.w}/${g.h}/${g.channels}/").toByteArray(Charsets.UTF_8)
        val coordinate=ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        val state=FloatArray(g.count)
        for(c in 0 until g.channels)for(y in 0 until g.h){
            cancel()
            for(x in 0 until g.w){
                coordinate.clear();coordinate.putInt(c).putInt(x).putInt(y)
                md.update(prefix);val h=md.digest(coordinate.array())
                state[(c*g.h+y)*g.w+x]=(sqrt(-2*ln(unsigned(h,0)))*cos(2*PI*unsigned(h,4))).toFloat()
            }
        }
        return state
    }
    /** Pure merge, suitable for independently reproducible numeric tests.
     * An evaluation may not mutate the supplied snapshot. */
    fun field(g:Geometry,state:FloatArray,time:Float,cancel:()->Unit,evaluate:(Tile,FloatArray,Float)->FloatArray):FloatArray{
        require(state.size==g.count&&time in 0f..1f)
        val sum=FloatArray(g.count);val mass=FloatArray(g.w*g.h)
        val wx=weights(g.tw);val wy=weights(g.th)
        for(tile in g.tiles){
            cancel()
            val v=evaluate(tile,g.slice(state,tile),time)
            require(v.size==g.nativeCount&&v.all{it.isFinite()}){"Non-finite or incomplete acquired field"}
            for(y in 0 until g.th){cancel();for(x in 0 until g.tw){
                val weight=wx[x]*wy[y];val p=(tile.y+y)*g.w+tile.x+x
                mass[p]+=weight
                for(c in 0 until g.channels)sum[c*g.w*g.h+p]+=weight*v[(c*g.th+y)*g.tw+x]
            }}
        }
        for(i in sum.indices){
            if(i%4096==0)cancel()
            val m=mass[i%(g.w*g.h)]
            require(m>0f);sum[i]/=m;require(sum[i].isFinite())
        }
        return sum
    }
    data class State(val step:Int,val values:FloatArray)
    fun solve(g:Geometry,steps:Int,initial:State,cancel:()->Unit,save:(State)->Unit,
              evaluate:(Tile,FloatArray,Float)->FloatArray):State{
        require(steps>0&&initial.step in 0..steps&&initial.values.size==g.count&&initial.values.all{it.isFinite()})
        var state=initial.values
        val dt=1f/steps
        for(i in initial.step until steps){
            cancel()
            val first=field(g,state,i.toFloat()/steps,cancel,evaluate)
            val predictor=FloatArray(g.count){k->state[k]+dt*first[k]}
            require(predictor.all{it.isFinite()})
            val second=field(g,predictor,(i+1).toFloat()/steps,cancel,evaluate)
            val next=FloatArray(g.count){k->state[k]+dt*0.5f*(first[k]+second[k])}
            require(next.all{it.isFinite()})
            state=next
            save(State(i+1,state))
        }
        return State(steps,state)
    }
    fun wire(state:FloatArray):String{
        val out=CharArray(Math.multiplyExact(state.size,8))
        for(i in state.indices){
            val bits=state[i].toRawBits()
            for(k in 0..3){val b=bits ushr (8*k) and 255;out[i*8+k*2]=hex[b ushr 4];out[i*8+k*2+1]=hex[b and 15]}
        }
        return String(out)
    }
    fun parse(wire:String,count:Int):FloatArray{
        require(wire.length.toLong()==count.toLong()*8L)
        return FloatArray(count){i->
            var value=0
            for(k in 0..3){
                val a=wire[i*8+k*2].digitToInt(16);val b=wire[i*8+k*2+1].digitToInt(16)
                value=value or ((a*16+b) shl (8*k))
            }
            Float.fromBits(value).also{require(it.isFinite())}
        }
    }
    private fun binary(state:FloatArray):ByteArray {
        val b=ByteBuffer.allocate(Math.multiplyExact(state.size,4)).order(ByteOrder.LITTLE_ENDIAN)
        state.forEach{b.putFloat(it)};return b.array()
    }
    private fun proof(key:String,step:Int,bytes:ByteArray):ByteArray=
        MessageDigest.getInstance("SHA-256").apply{update((schema+"/$key/$step/").toByteArray(Charsets.UTF_8))}.digest(bytes)
    fun read(file:File,key:String,g:Geometry,steps:Int):State?{
        return try{
            DataInputStream(AtomicFile(file).openRead()).use{input->
                if(input.readUTF()!=schema||input.readUTF()!=key)return null
                val step=input.readInt();if(step !in 0..steps||input.readInt()!=g.count)return null
                val bytes=ByteArray(g.count*4);input.readFully(bytes);val digest=ByteArray(32);input.readFully(digest)
                if(input.read()!=-1||!proof(key,step,bytes).contentEquals(digest))return null
                val raw=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                State(step,FloatArray(g.count){raw.float}).takeIf{it.values.all(Float::isFinite)}
            }
        }catch(_:java.io.IOException){null}
    }
    fun save(file:File,key:String,state:State){
        val bytes=binary(state.values);val atomic=AtomicFile(file);val raw=atomic.startWrite()
        try{
            val out=DataOutputStream(raw)
            out.writeUTF(schema);out.writeUTF(key);out.writeInt(state.step);out.writeInt(state.values.size)
            out.write(bytes);out.write(proof(key,state.step,bytes));out.flush();atomic.finishWrite(raw)
        }catch(t:Throwable){atomic.failWrite(raw);throw t}
    }
    fun digest(state:FloatArray)=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(binary(state)))
    /** Decode exact overlapping slices only after both global Heun stages.
     * Use coverage-weighted linear colour, preserving actual alpha. */
    fun decode(g:Geometry,state:FloatArray,cancel:()->Unit,decode:(Tile,FloatArray)->ByteArray):ByteArray{
        val w=g.frameW;val h=g.frameH;val tw=g.tileW;val th=g.tileH
        val sums=FloatArray(Math.multiplyExact(Math.multiplyExact(w,h),4));val mass=FloatArray(w*h)
        val wx=weights(tw);val wy=weights(th)
        val linear=FloatArray(256){i->val v=i/255.0;(if(v<=.04045)v/12.92 else ((v+.055)/1.055).pow(2.4)).toFloat()}
        for(tile in g.tiles){
            cancel()
            val data=decode(tile,g.slice(state,tile));require(data.size==tw*th*4)
            for(y in 0 until th){cancel();for(x in 0 until tw){
                val p=((tile.y*g.py+y)*w+tile.x*g.px+x);val q=(y*tw+x)*4
                val weight=wx[x]*wy[y];val alpha=(data[q+3].toInt() and 255)/255f
                mass[p]+=weight
                for(c in 0..2)sums[p*4+c]+=weight*alpha*linear[data[q+c].toInt() and 255]
                sums[p*4+3]+=weight*alpha
            }}
        }
        return ByteArray(w*h*4){i->
            if(i%4096==0)cancel()
            val p=i/4;val c=i%4;val weight=mass[p];require(weight>0f)
            if(c==3)(255*sums[i]/weight).roundToInt().coerceIn(0,255).toByte()
            else if(sums[4*p+3]<=0f)0 else {
                val v=(sums[i]/sums[4*p+3]).coerceIn(0f,1f)
                (255*(if(v<=.0031308f)12.92*v else 1.055*v.toDouble().pow(1.0/2.4)-.055)).roundToInt().coerceIn(0,255).toByte()
            }
        }
    }
}
