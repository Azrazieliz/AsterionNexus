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
    const val METHOD="page-gutters-and-text-bands/2"
    private const val LEGACY="page-gutters-and-text-bands/1"
    data class Block(val key:String,val left:Int,val top:Int,val right:Int,val bottom:Int) {
        init { require(left>=0 && top>=0 && left<right && top<bottom) }
    }
    fun validKeys(keys:List<String>)=keys.size<=10000 && keys.distinct().size==keys.size && keys.all{SHA.matches(it)}
    data class Choice(val event:Long,val keys:List<String>){
        init{require(event>0 && keys.size>=2 && validKeys(keys))}
    }
    data class Plan(val keys:List<String>,val gutters:Int,val event:Long?=null,val unmatched:Boolean=false,val ambiguous:Int=0) {
        fun withOwner(choice:Choice?):Plan {
            if(choice==null)return this
            return if(choice.keys.size==keys.size && choice.keys.toSet()==keys.toSet())
                copy(keys=choice.keys,event=choice.event,unmatched=false)
            else copy(event=choice.event,unmatched=true)
        }
        val confirmed get()=!unmatched&&(event!=null||ambiguous==0)
        fun receipt()=JSONObject().put("method",METHOD).put("keys",JSONArray(keys))
            .put("observed_gutters",gutters).put("ambiguous_sections",ambiguous).put("owner_event",event?:JSONObject.NULL)
            .put("order",when{unmatched->"changed_regions";event!=null->"owner";ambiguous>0->"ambiguous";else->"suggested"})
    }

    /** x=true means a vertical gutter; start..<end is wholly free of
     * recognized groups at this level. Require a continuous light or dark
     * margin across the actual local extent, not merely a broad OCR gap. */
    internal fun gutter(x:Boolean,start:Int,end:Int,from:Int,to:Int,pixel:(Int,Int)->Int):Boolean {
        if(end-start<3 || to-from<12)return false
        val count=minOf(128,to-from)
        fun shade(p:Int):Int?{
            if((p ushr 24)<240)return null
            val r=(p ushr 16) and 255;val g=(p ushr 8) and 255;val b=p and 255
            if(maxOf(r,g,b)-minOf(r,g,b)>22)return null
            return ((r+g+b)/3).takeUnless{it in 40..216}
        }
        fun at(cross:Int,along:Int)=if(x)pixel(cross,along) else pixel(along,cross)
        // A blank line through a speech bubble is not a panel boundary.
        // Require two distinct continuously matching strips and actual
        // contrasting flanks on BOTH sides of that corridor.
        val strips=(1..3).map{start+((end-start).toLong()*it/4).toInt()}.distinct()
        val qualified=ArrayList<Int>()
        for(cross in strips){
            val values=IntArray(count){i->shade(at(cross,from+((to-from-1L)*i/(count-1)).toInt()))?:-1}
            val reference=values.firstOrNull{it>=0}?:continue
            if(values.count{it>=0&&abs(it-reference)<=18}*100>=count*95)qualified.add(reference)
        }
        val reference=qualified.firstOrNull{v->qualified.count{abs(it-v)<=18}>=2}?:return false
        var left=0;var right=0
        for(i in 0 until count){
            val along=from+((to-from-1L)*i/(count-1)).toInt()
            fun contrasted(cross:Int):Boolean{val p=at(cross,along)
                return (p ushr 24)>=240&&listOf((p ushr 16) and 255,(p ushr 8) and 255,p and 255).any{abs(it-reference)>=28}}
            if(contrasted(start-1))left++
            if(contrasted(end))right++
        }
        return left*100>=count*25&&right*100>=count*25
    }

    private data class Cut(val x:Boolean,val at:Int,val gap:Int,val observed:Boolean,val balance:Int)
    fun plan(blocks:List<Block>,language:String,stop:()->Boolean,
             divider:(Boolean,Int,Int,Int,Int)->Boolean):Plan {
        require(language in setOf("ja","ko","zh"))
        if(language!="zh")return directional(blocks,language=="ja",stop,divider)
        // Chinese can use either horizontal reading direction in page
        // geometry, including vertical traditional editions. A language
        // declaration alone is not an observed panel reading direction.
        val left=directional(blocks,false,stop,divider)
        val right=directional(blocks,true,stop,divider)
        return if(left.keys==right.keys&&left.confirmed&&right.confirmed)left
        else left.copy(ambiguous=maxOf(1,left.ambiguous,right.ambiguous))
    }
    private fun directional(blocks:List<Block>,rtl:Boolean,stop:()->Boolean,
                            divider:(Boolean,Int,Int,Int,Int)->Boolean):Plan{
        require(blocks.size<=10000 && blocks.distinctBy{it.key}.size==blocks.size)
        val output=ArrayList<String>(blocks.size)
        var gutters=0
        var ambiguous=0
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
            // Prefer source-observed separators to mere OCR gaps. If both
            // axis hierarchies are plausible and disagree, keep a reviewable
            // proposal and explicitly withhold autonomous order authority.
            if(across!=null&&down!=null&&across.observed==down.observed){
                val top=byY.subList(0,across.at).map{it.key}.toSet()
                val side=(if(rtl)byX.subList(down.at,byX.size) else byX.subList(0,down.at)).map{it.key}.toSet()
                // Opposite tiers conflict only when each ordering puts a
                // distinct block before the other; nested prefixes agree.
                if(top.any{it !in side}&&side.any{it !in top})ambiguous++
            }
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
            // No guillotine separation: actual overlapping blocks have
            // interlocking geometry, so cannot prove independent ordering.
            ambiguous++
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
        return Plan(output,gutters,ambiguous=ambiguous)
    }

    fun permitsAutomatic(receipt:JSONObject):Boolean {
        val order=receipt.optJSONObject("dialogue_order")?:return false
        return when(order.optString("order")){
            "owner"->true
            "suggested"->order.optString("method")==METHOD&&order.optInt("ambiguous_sections",-1)==0
            else->false
        }
    }

    fun keys(receipt:JSONObject):List<String>? {
        val order=receipt.optJSONObject("dialogue_order")?:return null
        require(order.getString("method") in setOf(METHOD,LEGACY))
        val raw=order.getJSONArray("keys")
        require(raw.length() in 0..10000)
        val keys=List(raw.length()){raw.getString(it)}
        require(validKeys(keys))
        return keys
    }
}
