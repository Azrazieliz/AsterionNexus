package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Independent, full-resolution detail evidence for the Texturifier's actual
 * candidates. A five-scanline ring compares one- and two-pixel color
 * gradients with their orthogonal continuation. This distinguishes candidate
 * detail supported by neighboring structures from isolated high frequencies;
 * neither an artistic verdict nor a semantic detector is claimed.
 */
internal class NexusArtworkTextureEvidence(
    private val width:Int, private val height:Int,
    vertical:BooleanArray, horizontal:BooleanArray
) {
    init { require(width>0&&height>0&&vertical.size==width&&horizontal.size==height) }
    private val rows=Array(5){ByteArray(Math.multiplyExact(width,4))}
    private val nearX=nearBoundary(vertical);private val nearY=nearBoundary(horizontal)
    private var nextRow=0
    private var support=0L
    private var weights=0.0
    private var fine=0.0
    private var coherent=0.0
    private var isolated=0.0
    private var opposing=0.0
    private var eligible=false
    private var strongest=0.0
    private var strongestCoherent=0.0
    private var strongestReversal=0.0
    private fun nearBoundary(marked:BooleanArray):BooleanArray{
        val result=BooleanArray(marked.size)
        for(i in marked.indices)if(marked[i]){
            for(j in max(0,i-2)..min(marked.lastIndex,i+2))result[j]=true
        }
        return result
    }
    private fun pixel(x:Int,y:Int,c:Int)=rows[y%5][x*4+c].toInt() and 255
    private fun direction(x:Int,y:Int,dx:Int,dy:Int){
        val px=-dy;val py=dx
        // The entire central and side-support stencil must represent visible
        // source pixels. Fully hidden RGB must never become texture evidence.
        if(pixel(x-dx,y-dy,3)==0||pixel(x+dx,y+dy,3)==0||
            pixel(x-2*dx,y-2*dy,3)==0||pixel(x+2*dx,y+2*dy,3)==0||
            pixel(x+px-dx,y+py-dy,3)==0||pixel(x+px+dx,y+py+dy,3)==0||
            pixel(x-px-dx,y-py-dy,3)==0||pixel(x-px+dx,y-py+dy,3)==0)return
        eligible=true
        // Chromatic features are visible even when their luminance is nearly
        // equal. Use the strongest actual RGB channel consistently for the
        // central, coarse, side and reversal measurements of this stencil.
        var channel=0;var central=0
        for(c in 0..2){
            val gradient=pixel(x+dx,y+dy,c)-pixel(x-dx,y-dy,c)
            if(abs(gradient)>abs(central)){channel=c;central=gradient}
        }
        if(central==0)return
        val outer=pixel(x+2*dx,y+2*dy,channel)-pixel(x-2*dx,y-2*dy,channel)
        val detail=max(0.0,abs(central)-abs(outer)*0.5)
        if(detail==0.0)return
        val sideA=pixel(x+px+dx,y+py+dy,channel)-pixel(x+px-dx,y+py-dy,channel)
        val sideB=pixel(x-px+dx,y-py+dy,channel)-pixel(x-px-dx,y-py-dy,channel)
        val sign=if(central>0)1 else -1
        val continued=min(detail,max(0,min(sideA*sign,sideB*sign)).toDouble())
        // An edge responds to multiple directional stencils. Count its
        // dominant direction once; a coherent horizontal edge should not
        // simultaneously be called noise by a diagonal comparison.
        if(detail<strongest||(detail==strongest&&continued<=strongestCoherent))return
        strongest=detail;strongestCoherent=continued;strongestReversal=0.0
        val left=pixel(x-dx,y-dy,channel);val right=pixel(x+dx,y+dy,channel)
        val mid=pixel(x,y,channel)
        val innerA=(mid-left)*sign;val innerB=(right-mid)*sign
        // Adjacent sign reversals around an otherwise monotone central edge
        // are evidence of possible ringing, not proof: real narrow strokes
        // can also reverse. Keep it separate from isolated-noise evidence.
        if(innerA>=0&&innerB>=0){
            val previous=(left-pixel(x-2*dx,y-2*dy,channel))*sign
            val following=(pixel(x+2*dx,y+2*dy,channel)-right)*sign
            strongestReversal=min(detail,(max(0,-previous)+max(0,-following)).toDouble())*(1.0-continued/detail)
        }
    }
    fun append(rgba:ByteArray){
        require(nextRow<height&&rgba.size==rows[0].size)
        rgba.copyInto(rows[nextRow%5]);nextRow++
        if(nextRow<5||width<5)return
        val y=nextRow-3
        if(nearY[y])return
        for(x in 2 until width-2){
            if(nearX[x])continue
            val alpha=pixel(x,y,3);if(alpha==0)continue
            eligible=false;strongest=0.0;strongestCoherent=0.0;strongestReversal=0.0
            direction(x,y,1,0);direction(x,y,0,1)
            direction(x,y,1,1);direction(x,y,1,-1)
            if(eligible){
                support++;val weight=alpha/255.0;weights+=weight
                fine+=strongest*weight;coherent+=strongestCoherent*weight
                isolated+=(strongest-strongestCoherent)*weight;opposing+=strongestReversal*weight
            }
        }
    }
    fun receipt():JSONObject{
        check(nextRow==height)
        fun normalized(value:Double)=if(weights>0)value/(255.0*weights) else JSONObject.NULL
        return JSONObject().put("schema","nexus.artwork-texture-evidence/1")
            .put("width",width).put("height",height).put("observedDirections",support)
            .put("visibleDirectionWeight",weights).put("fineGradient",normalized(fine))
            .put("coherentFineGradient",normalized(coherent)).put("isolatedFineGradient",normalized(isolated))
            .put("adjacentReversal",normalized(opposing)).put("coherentFraction",if(fine>0)coherent/fine else JSONObject.NULL)
            .put("artisticAcceptance","unreviewed")
    }

    companion object {
        /** Strictly a matched-support detail preference. The tolerance is
         * below one 8-bit intensity step averaged over observed directions;
         * thresholds compare evidence, never restrict artwork dimensions or
         * declare that an original artistic choice is forbidden. */
        internal fun compare(before:JSONObject?,after:JSONObject?):Boolean?{
            if(before==null||after==null)return null
            if(before.optString("schema")!="nexus.artwork-texture-evidence/1"||after.optString("schema")!=before.optString("schema")||
                before.optInt("width")!=after.optInt("width")||before.optInt("height")!=after.optInt("height"))return null
            val a=before.optDouble("visibleDirectionWeight",0.0);val z=after.optDouble("visibleDirectionWeight",0.0)
            if(a<=0||z<=0||abs(a-z)>max(a,z)*0.01)return null
            fun delta(key:String):Double?{
                val old=before.optDouble(key,Double.NaN);val new=after.optDouble(key,Double.NaN)
                return if(old.isFinite()&&new.isFinite())new-old else null
            }
            val gain=delta("coherentFineGradient")?:return null
            val noise=delta("isolatedFineGradient")?:return null
            val reversal=delta("adjacentReversal")?:return null
            val floor=0.10/255.0
            if(gain< -floor)return false
            if(noise>max(floor,gain*0.35)||reversal>max(floor,gain*0.25))return false
            val coherence=delta("coherentFraction")
            if(coherence!=null&&coherence < -0.02)return false
            return if(gain>max(floor,before.getDouble("coherentFineGradient")*0.03))true else null
        }
    }
}
