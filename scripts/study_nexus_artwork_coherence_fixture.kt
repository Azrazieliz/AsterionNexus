@file:JvmName("NexusArtworkCoherenceStudy")
package com.asterion.nexus
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.*

/** Controlled visible-support losses on independent actual CC0 pixels.
 * The former production arithmetic is kept as a comparison arm; the new
 * plan and blend are actual source. Not an artwork/semantic qualification. */
fun main(args:Array<String>){
    val root=File(args[0]);val manifest=JSONArray(File(root,"manifest.json").readText())
    val linear=DoubleArray(256){i->val v=i/255.0;if(v<=.04045)v/12.92 else ((v+.055)/1.055).pow(2.4)}
    fun code(a:ByteArray,i:Int)=a[i].toInt() and 255
    fun sha(a:ByteArray)=MessageDigest.getInstance("SHA-256").digest(a).joinToString(""){b->"%02x".format(b)}
    fun same(a:ByteArray,b:ByteArray,idx:Int)=(0..3).all{a[idx+it]==b[idx+it]}
    fun error(a:ByteArray,b:ByteArray,idx:Int):Double{
        val ap=code(a,idx+3)/255.0;val bp=code(b,idx+3)/255.0;var total=(ap-bp)*(ap-bp)
        for(k in 0..2){val d=linear[code(a,idx+k)]*ap-linear[code(b,idx+k)]*bp;total+=d*d}
        return total
    }
    for(n in 0 until manifest.length()){
        val row=manifest.getJSONObject(n);val w=row.getInt("width");val h=row.getInt("height")
        val original=File(root,row.getString("file")).readBytes();require(sha(original)==row.getString("sha256")&&original.size==w*h*4)
        val ow=(w/4).coerceAtLeast(1);val oh=(h/4).coerceAtLeast(1)
        for((arm,box) in listOf(listOf(ow/4,oh/4,ow*3/4,oh*3/4),listOf(0,oh/3,ow*2/3,oh*2/3),listOf(ow/3,oh/3,ow-1,oh-1)).withIndex()){
            val old=JSONObject().put("observedResolution",JSONArray(listOf(ow,oh)))
                .put("parts",JSONArray().put(JSONObject().put("box",JSONArray(listOf(box.take(2),box.drop(2))))))
            val delta=JSONObject().put("losses",JSONArray(listOf("absent/0")))
            val plan=NexusArtworkCoherence.plan(old,delta,w,h);val core=plan.regions.single().core
            val alternate=original.copyOf()
            for(i in 0 until w*h){val at=i*4;if(code(alternate,at+3)==0)for(k in 0..2)alternate[at+k]=(255-code(alternate,at+k)).toByte()}
            val damaged=original.copyOf();val altered=alternate.copyOf()
            var visible=0L;var unwanted=0L
            for(y in core.top until core.bottom)for(x in core.left until core.right){
                val at=(y*w+x)*4
                if(code(original,at+3)>0){visible++;damaged[at+3]=0;altered[at+3]=0;damaged[at]=255.toByte();damaged[at+1]=0;damaged[at+2]=0
                    altered[at]=0;altered[at+1]=255.toByte();altered[at+2]=255.toByte()}
                else{unwanted++;for(target in listOf(damaged,altered)){
                    target[at]=180.toByte();target[at+1]=40;target[at+2]=210.toByte();target[at+3]=255.toByte()}}
            }
            val former=damaged.copyOf();val formerAlt=altered.copyOf();val next=damaged.copyOf();val nextAlt=altered.copyOf()
            val left=core.left-3;val top=core.top-3;val right=core.right+3;val bottom=core.bottom+3
            var oldError=0.0;var newError=0.0;var oldRestored=0L;var newRestored=0L;var oldLeak=0L;var newLeak=0L;var outsideChanges=0L
            for(y in 0 until h){val active=plan.active(y)
                for(x in 0 until w){val i=(y*w+x)*4
                    val weight=minOf(min(x-left,right-x-1),min(y-top,bottom-y-1)).coerceIn(0,4)
                    if(weight>0)for(k in 0..2){
                        former[i+k]=((code(former,i+k)*(5-weight)+code(original,i+k)*weight)/5).toByte()
                        formerAlt[i+k]=((code(formerAlt,i+k)*(5-weight)+code(alternate,i+k)*weight)/5).toByte()
                    }
                    val v=plan.weight(x,y,active);NexusArtworkCoherence.blend(next,original,i,v);NexusArtworkCoherence.blend(nextAlt,alternate,i,v)
                    if(core.contains(x,y)){
                        oldError+=error(former,original,i);newError+=error(next,original,i)
                        if(same(former,original,i))oldRestored++;if(same(next,original,i))newRestored++
                    }
                    if(v==0.0&&!same(next,damaged,i))outsideChanges++
                    if(code(former,i+3)>0&&!same(former,formerAlt,i))oldLeak++
                    if(code(next,i+3)>0&&!same(next,nextAlt,i))newLeak++
                }
            }
            println(row.getString("source")+" arm="+arm+" actualLostVisible="+visible+" insertedUnwantedCoverage="+unwanted+
                " core="+((core.right-core.left).toLong()*(core.bottom-core.top))+" oldExact="+oldRestored+" newExact="+newRestored+
                " oldPremultipliedRGBAError="+oldError+" newError="+newError+" oldHiddenColorVisibleLeak="+oldLeak+" newLeak="+newLeak+" exactExteriorChanges="+outsideChanges)
            require(newRestored==(core.right-core.left).toLong()*(core.bottom-core.top)&&newError==0.0&&newLeak==0L&&outsideChanges==0L&&oldError>newError)
        }
    }
}
