package com.asterion.nexus

import kotlin.math.abs

/** Actual signed geometry decoder slots: preserve every admitted canonical
 * identity anchor, then stream distinct original structural observations. */
internal class NexusGeometryViewCoverage<T>(private val capacity:Int,private val width:Int,private val height:Int,private val canonicalSlots:Int,private val check:()->Unit){
    data class View<T>(val group:String,val source:String,val projection:String,val canonical:Boolean,val rgba:ByteArray,val value:T)
    private data class Entry<T>(val view:View<T>,val signature:FloatArray)
    private val selected=ArrayList<Entry<T>>();private val seen=HashSet<Pair<String,String>>()
    private val area=Math.multiplyExact(width,height)
    init{require(capacity>0&&width>0&&height>0&&canonicalSlots in 0..capacity)}
    val views:List<View<T>> get()=selected.map{it.view}
    private fun signature(rgba:ByteArray):FloatArray{
        require(rgba.size==Math.multiplyExact(area,4));val lum=FloatArray(area);val alpha=FloatArray(area)
        for(i in 0 until area){if(i%4096==0)check();val n=i*4;val a=(rgba[n+3].toInt() and 255)/255f;alpha[i]=a;lum[i]=a*((rgba[n].toInt() and 255)*0.2126f+(rgba[n+1].toInt() and 255)*0.7152f+(rgba[n+2].toInt() and 255)*0.0722f)/255f}
        val signature=FloatArray(Math.multiplyExact(area,3))
        for(y in 0 until height){check();for(x in 0 until width){val i=y*width+x;val left=if(x==0)i else i-1;val right=if(x==width-1)i else i+1;val top=if(y==0)i else i-width;val bottom=if(y==height-1)i else i+width
            signature[i*3]=alpha[i];signature[i*3+1]=(lum[right]-lum[left])*0.5f;signature[i*3+2]=(lum[bottom]-lum[top])*0.5f}}
        return signature
    }
    private fun distance(a:FloatArray,b:FloatArray):Double{var total=0.0;for(i in a.indices){if(i%12288==0)check();total+=abs(a[i]-b[i])};return total/area}
    private fun contribution(e:Entry<T>,others:List<Entry<T>>):Double=others.asSequence().filter{it.view.group==e.view.group&&it!==e}.map{distance(e.signature,it.signature)}.minOrNull()?:1.0
    private data class FitCoverage(val complete:Int,val supported:Int):Comparable<FitCoverage>{
        override fun compareTo(other:FitCoverage)=compareValuesBy(this,other,FitCoverage::complete,FitCoverage::supported)
    }
    // Three distinct source views allow the ordinary native geometry
    // solver to hold out a whole original while fitting two. Prioritize
    // completing that evidence for multiple identities before increasing
    // redundant density. Actual capacity remains the signed graph slots.
    private fun fitCoverage(rows:List<Entry<T>>):FitCoverage{
        val counts=rows.groupingBy{it.view.group}.eachCount().values
        return FitCoverage(counts.count{it>=3},counts.sumOf{minOf(it,3)})
    }
    fun offer(view:View<T>):String{
        check();require(view.rgba.size==Math.multiplyExact(area,4));if(!seen.add(view.group to view.source))return "duplicate-source"
        if(!view.canonical&&selected.none{it.view.group==view.group&&it.view.canonical})return "unavailable-canonical-slot"
        if(!view.canonical&&selected.any{it.view.projection==view.projection})return "duplicate-projection"
        if(view.canonical){if(selected.count{it.view.canonical}>=canonicalSlots)return "signed-view-capacity";selected.add(Entry(view,signature(view.rgba)));return "selected-canonical"}
        val feature=signature(view.rgba)
        if(feature.indices.none{if(it%3==0)feature[it]!=feature[0]else feature[it]!=0f})return "no-observed-image-structure"
        val entry=Entry(view,feature);if(contribution(entry,selected)==0.0)return "identical-measured-structure"
        if(selected.count{!it.view.canonical}<capacity-canonicalSlots){selected.add(entry);return "selected-distinct-view"}
        val eligible=selected.indices.filter{!selected[it].view.canonical};if(eligible.isEmpty())return "signed-view-capacity"
        val prior=fitCoverage(selected)
        val ranked=eligible.map{i->val others=selected.filterIndexed{j,_->i!=j}
            Triple(i,fitCoverage(others+entry),contribution(selected[i],selected))
        }
        val best=ranked.maxWithOrNull(compareBy<Triple<Int,FitCoverage,Double>>{it.second}.thenBy{-it.third}.thenBy{it.first})!!
        if(best.second<prior)return "retained-independent-fitting-views"
        val worst=best.first;val previous=selected[worst];val others=selected.filterIndexed{i,_->i!=worst}
        if(best.second==prior&&contribution(entry,others)<=contribution(previous,others))return "lower-measured-coverage"
        selected[worst]=entry
        return if(best.second>prior)"selected-independent-character-view-coverage" else "selected-coverage-improvement"
    }
}
