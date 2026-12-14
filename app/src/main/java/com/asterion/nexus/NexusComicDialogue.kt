package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException
import kotlin.math.abs

/** One reading pass over closed bubbles, captions and open lettering.
 * Geometry gives a proposed order, not the identity of a speaker or proof
 * of narrative continuity. Never change a repair mask to impose an order. */
internal object NexusComicDialogue {
    private val SHA=Regex("[a-f0-9]{64}")
    const val METHOD="page-gutters-and-text-bands/1"
    data class Block(val key:String,val left:Int,val top:Int,val right:Int,val bottom:Int) {
        init { require(left>=0 && top>=0 && left<right && top<bottom) }
    }
    fun validKeys(keys:List<String>)=keys.size<=10000 && keys.distinct().size==keys.size && keys.all{SHA.matches(it)}
    data class Choice(val event:Long,val keys:List<String>){
        init{require(event>0 && keys.size>=2 && validKeys(keys))}
    }
    data class Plan(val keys:List<String>,val gutters:Int,val event:Long?=null,val unmatched:Boolean=false) {
        fun withOwner(choice:Choice?):Plan {
            if(choice==null)return this
            return if(choice.keys.size==keys.size && choice.keys.toSet()==keys.toSet())
                copy(keys=choice.keys,event=choice.event,unmatched=false)
            else copy(event=choice.event,unmatched=true)
        }
        fun receipt()=JSONObject().put("method",METHOD).put("keys",JSONArray(keys))
            .put("observed_gutters",gutters).put("owner_event",event?:JSONObject.NULL)
            .put("order",when{unmatched->"changed_regions";event!=null->"owner";else->"suggested"})
    }

    /** x=true means a vertical gutter; start..<end is wholly free of
     * recognized groups at this level. Require a continuous light or dark
     * margin across the actual local extent, not merely a broad OCR gap. */
    internal fun gutter(x:Boolean,start:Int,end:Int,from:Int,to:Int,pixel:(Int,Int)->Int):Boolean {
        if(end-start<3 || to-from<12)return false
        val count=minOf(80,to-from)
        for(fraction in 1..3) {
            val cross=start+((end-start).toLong()*fraction/4).toInt()
            var first=-1
            var matching=0
            for(i in 0 until count) {
                val along=from+((to-from-1L)*i/(count-1)).toInt()
                val p=if(x)pixel(cross,along) else pixel(along,cross)
                if((p ushr 24)<240)continue
                val r=(p ushr 16) and 255;val g=(p ushr 8) and 255;val b=p and 255
                if(maxOf(r,g,b)-minOf(r,g,b)>22)continue
                val gray=(r+g+b)/3
                if(gray in 40..216)continue
                if(first<0)first=gray
                if(abs(gray-first)<=18)matching++
            }
            if(matching*100>=count*95)return true
        }
        return false
    }

    private data class Cut(val x:Boolean,val at:Int,val gap:Int,val observed:Boolean,val balance:Int)
    fun plan(blocks:List<Block>,language:String,stop:()->Boolean,
             divider:(Boolean,Int,Int,Int,Int)->Boolean):Plan {
        require(language=="ja" || language=="ko")
        require(blocks.size<=10000 && blocks.distinctBy{it.key}.size==blocks.size)
        val rtl=language=="ja"
        val output=ArrayList<String>(blocks.size)
        var gutters=0
        fun active(){if(stop() || Thread.currentThread().isInterrupted)throw InterruptedIOException("Comic order paused")}
        fun section(rows:List<Block>,depth:Int) {
            active()
            if(rows.size<=1){rows.firstOrNull()?.let{output.add(it.key)};return}
            val byY=rows.sortedWith(compareBy<Block>{it.top}.thenBy{it.left}.thenBy{it.key})
            val byX=rows.sortedWith(compareBy<Block>{it.left}.thenBy{it.top}.thenBy{it.key})
            fun split(items:List<Block>,x:Boolean):Cut? {
                if(depth>=28)return null
                val from=if(x)byY.first().top else byX.first().left
                val to=if(x)rows.maxOf{it.bottom} else rows.maxOf{it.right}
                var edge=0
                var best:Cut?=null
                for((i,b) in items.withIndex()) {
                    val start=if(x)b.left else b.top
                    if(i>0 && start>edge){
                        if(i%16==0)active()
                        val measured=divider(x,edge,start,from,to)
                        val candidate=Cut(x,i,start-edge,measured,minOf(i,items.size-i))
                        val prior=best
                        if(prior==null || measured && !prior.observed ||
                            measured==prior.observed && (candidate.gap>prior.gap ||
                                candidate.gap==prior.gap && candidate.balance>prior.balance))best=candidate
                    }
                    edge=maxOf(edge,if(x)b.right else b.bottom)
                }
                return best
            }
            val across=split(byY,false)
            val down=split(byX,true)
            // Prefer complete horizontal tiers unless the illustrated page
            // itself provides stronger separation into side-by-side panels.
            val cut=when{
                across==null->down
                down==null->across
                down.observed && !across.observed->down
                else->across
            }
            if(cut!=null){
                if(cut.observed)gutters++
                val sorted=if(cut.x)byX else byY
                val a=sorted.subList(0,cut.at)
                val b=sorted.subList(cut.at,sorted.size)
                val reverse=cut.x && rtl
                section(if(reverse)b else a,depth+1)
                section(if(reverse)a else b,depth+1)
                return
            }
            // Interlocking panels or deep irregular pages: keep overlapping
            // speech in the same band. A fixed fraction of page height
            // would separate adjacent speech on a short or a very tall page.
            var i=0
            while(i<byY.size){
                val first=byY[i]
                val band=first.top+(first.bottom-first.top)/2
                var j=i+1
                while(j<byY.size && byY[j].top<=band)j++
                byY.subList(i,j).sortedWith(compareBy<Block>{if(rtl)-it.right else it.left}
                    .thenBy{it.top}.thenBy{it.key}).forEach{output.add(it.key)}
                i=j
            }
        }
        section(blocks,0)
        check(output.size==blocks.size)
        return Plan(output,gutters)
    }

    fun keys(receipt:JSONObject):List<String>? {
        val order=receipt.optJSONObject("dialogue_order")?:return null
        require(order.getString("method")==METHOD)
        val raw=order.getJSONArray("keys")
        require(raw.length() in 0..10000)
        val keys=List(raw.length()){raw.getString(it)}
        require(validKeys(keys))
        return keys
    }
}
