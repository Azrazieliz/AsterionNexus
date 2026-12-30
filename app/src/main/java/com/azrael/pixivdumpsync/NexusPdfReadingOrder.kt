package com.azrael.pixivdumpsync

import kotlin.math.*

/** Geometric reading-order evidence. Never confuse the native extractor's
 * left-to-right ordering with a proved logical order for tables, complex
 * columns, vertical text, or right-to-left layouts. Ambiguous pages retain
 * their original raster as the primary readable representation. */
internal object NexusPdfReadingOrder{
    data class Rect(val left:Double,val top:Double,val right:Double,val bottom:Double){
        fun valid()=listOf(left,top,right,bottom).all{it.isFinite()}&&right>left&&bottom>top
    }
    data class Block(val text:String,val lines:List<Rect>)
    data class Result(val text:List<String>,val method:String,val reflow:Boolean,val indices:List<Int> = emptyList())
    private data class Region(val index:Int,val box:Rect)
    fun order(input:List<Block>,pageWidth:Double):Result{
        val blocks=input.filter{it.text.isNotBlank()}
        val native=blocks.map{it.text}
        fun visual()=Result(native,"source-layout-primary-native-text-order",false,blocks.indices.toList())
        if(blocks.isEmpty())return Result(emptyList(),"source-layout-only",false)
        // Dense tables and glyph-level extraction can produce thousands of
        // blocks. Preserve the raster and every text block rather than spend
        // unbounded quadratic/cubic work inferring an ambiguous reading order.
        if(blocks.size>512)return visual()
        if(!pageWidth.isFinite()||pageWidth<=0||blocks.any{it.lines.isEmpty()||it.lines.any{b->!b.valid()}})return visual()
        // The platform's geometry is left-to-right regardless of locale.
        // Leave complex bidirectional and vertical layouts visually faithful
        // rather than claiming logical reflow from ambiguous text bounds.
        if(blocks.any{b->
            b.text.codePoints().anyMatch{cp->Character.getDirectionality(cp) in listOf(
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC)}
            ||b.lines.any{r->r.bottom-r.top>1.8*(r.right-r.left)&&b.text.codePointCount(0,b.text.length)>2}
        })return visual()
        val regions=blocks.mapIndexed{i,b->Region(i,Rect(b.lines.minOf{it.left},b.lines.minOf{it.top},
            b.lines.maxOf{it.right},b.lines.maxOf{it.bottom}))}
        val gap=max(12.0,pageWidth*0.025)
        fun yOverlap(a:Rect,b:Rect)=min(a.bottom,b.bottom)-max(a.top,b.top)
        fun sortedColumn(rs:List<Region>):List<Region>?{
            val ordered=rs.sortedWith(compareBy<Region>{it.box.top}.thenBy{it.box.left})
            if(ordered.zipWithNext().any{(a,b)->yOverlap(a.box,b.box)>max(2.0,min(a.box.bottom-a.box.top,b.box.bottom-b.box.top)*.15)})return null
            return ordered
        }
        // A genuine two-column gutter must have multiple independently
        // observed regions on each side and a shared vertical extent.
        val points=regions.flatMap{listOf(it.box.left,it.box.right)}.distinct().sorted()
        val candidates=ArrayList<List<Region>>()
        for((a,b) in points.zipWithNext()){
            if(b-a<gap)continue
            val split=(a+b)/2
            val left=regions.filter{it.box.right<=split-gap/2}
            val right=regions.filter{it.box.left>=split+gap/2}
            if(left.size<2||right.size<2)continue
            if(min(left.maxOf{it.box.bottom},right.maxOf{it.box.bottom})-
                max(left.minOf{it.box.top},right.minOf{it.box.top})<gap)continue
            val spanning=regions.filter{it !in left&&it !in right}.sortedBy{it.box.top}
            if(spanning.any{s->s.box.left>=split||s.box.right<=split||
                (left+right).any{yOverlap(it.box,s.box)>2.0}})continue
            val ordered=ArrayList<Region>()
            var prior=Double.NEGATIVE_INFINITY
            var valid=true
            for(span in spanning+listOf(Region(-1,Rect(0.0,Double.POSITIVE_INFINITY,pageWidth,Double.POSITIVE_INFINITY)))){
                val l=sortedColumn(left.filter{it.box.top>=prior-2.0&&it.box.bottom<=span.box.top+2.0})
                val r=sortedColumn(right.filter{it.box.top>=prior-2.0&&it.box.bottom<=span.box.top+2.0})
                if(l==null||r==null){valid=false;break}
                ordered.addAll(l);ordered.addAll(r)
                if(span.index>=0)ordered.add(span)
                prior=span.box.bottom
            }
            if(valid&&ordered.map{it.index}.distinct().size==regions.size)candidates.add(ordered)
        }
        val solutions=candidates.distinctBy{it.map{r->r.index}}
        if(solutions.size==1)return Result(solutions.single().map{blocks[it.index].text},"geometry-two-columns",true,solutions.single().map{it.index})
        if(solutions.size>1)return visual()
        val single=sortedColumn(regions)?:return visual()
        return Result(single.map{blocks[it.index].text},"geometry-single-column",true,single.map{it.index})
    }
}
