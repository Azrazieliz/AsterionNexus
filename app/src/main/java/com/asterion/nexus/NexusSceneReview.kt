package com.asterion.nexus

import android.content.Context
import android.media.MediaMetadataRetriever
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.max

/** Visual repeat candidates for owner review only. Never classifies narrative or removes footage. */
internal object NexusSceneReview {
    const val STEP=2000L
    const val WIDTH=16
    const val HEIGHT=9
    const val WINDOW=180000L
    data class Frame(val time:Long,val rgb:IntArray)
    data class Span(val index:Int,val start:Long,val end:Long)
    data class Group(val early:Boolean,val spans:List<Span>,val samples:Int,val retainedIndex:Int=if(early)spans.first().index else spans.last().index,val label:String=if(early)"Repeated early scene" else "Repeated late scene",val shotEvidence:List<NexusShotBoundaryModel.Boundary> = emptyList())

    private fun distance(a:Frame,b:Frame):Double{
        if(a.rgb.size!=b.rgb.size||a.rgb.isEmpty())return Double.POSITIVE_INFINITY
        var sum=0L
        for(i in a.rgb.indices){
            val x=a.rgb[i];val y=b.rgb[i]
            sum+=abs((x shr 16 and 255)-(y shr 16 and 255))
            sum+=abs((x shr 8 and 255)-(y shr 8 and 255))
            sum+=abs((x and 255)-(y and 255))
        }
        return sum.toDouble()/(a.rgb.size*3)
    }
    private fun matches(a:Frame,b:Frame):Boolean=distance(a,b)<=12.0
    /** Exact sample cadence and visually varying runs; avoid matches from black or static footage. */
    fun common(episodes:List<List<Frame>>,early:Boolean):Group?=aligned(episodes,early,3)
    private fun checkStop(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException("Scene review cancelled")
    }
    private fun alignment(first:List<Frame>,other:List<Frame>,stop:()->Boolean):Array<Pair<Int,Int>>{
        val best=Array(first.size){0 to -1}
        val dp=Array(first.size+1){IntArray(other.size+1)}
        for(i in first.lastIndex downTo 0){
            checkStop(stop)
            for(j in other.lastIndex downTo 0){
                if(matches(first[i],other[j])){
                    val continuous=i<first.lastIndex&&j<other.lastIndex&&first[i+1].time-first[i].time==STEP&&other[j+1].time-other[j].time==STEP
                    dp[i][j]=1+if(continuous)dp[i+1][j+1]else 0
                    if(dp[i][j]>best[i].first)best[i]=dp[i][j] to j
                    else if(dp[i][j]==best[i].first)best[i]=dp[i][j] to -1
                }
            }
        }
        return best
    }
    private fun aligned(episodes:List<List<Frame>>,early:Boolean,minimum:Int,stop:()->Boolean={false}):Group?{
        if(episodes.size<minimum||episodes.any{it.size<8})return null
        val first=episodes.first()
        return selectAligned(episodes,episodes.drop(1).map{alignment(first,it,stop)},early,stop)
    }
    private fun selectAligned(episodes:List<List<Frame>>,alignments:List<Array<Pair<Int,Int>>>,
        early:Boolean,stop:()->Boolean):Group?{
        if(episodes.size<2||alignments.isEmpty())return null
        val first=episodes.first()
        var best:Group?=null
        for(i in first.indices){
            checkStop(stop)
            val count=alignments.minOf{it[i].first}
            if(count<8||count<=(best?.samples?:0)||i+count>first.size)continue
            fun varied(episode:List<Frame>,offset:Int):Boolean {
                if(offset<0 || offset+count>episode.size)return false
                return (offset+1 until offset+count).count{distance(episode[it-1],episode[it])>10}>=max(3,count/4)
            }
            if(!varied(first,i) || alignments.indices.any{!varied(episodes[it+1],alignments[it][i].second)})continue
            // Exclude the unsampled boundary at each end. Owner sees and explicitly approves every cut.
            val spans=mutableListOf(Span(0,first[i].time,first[i+count-1].time))
            alignments.forEachIndexed{k,alignment->
                val j=alignment[i].second
                val other=episodes[k+1]
                spans.add(Span(k+1,other[j].time,other[j+count-1].time))
            }
            best=Group(early,spans,count)
        }
        return best
    }
    /** Each contiguous edition of an opening/ending can have its own
     * independent witness. An unmatched episode breaks a group; an isolated
     * similar pair does not justify an opening/ending cut. */
    fun variants(episodes:List<List<Frame>>,early:Boolean,stop:()->Boolean={false}):List<Group>{
        val out=mutableListOf<Group>()
        var start=0
        while(start+2<episodes.size){
            checkStop(stop)
            val first=episodes[start]
            if(first.size<8){start++;continue}
            val alignments=mutableListOf<Array<Pair<Int,Int>>>()
            var best:Group?=null
            for(end in start+1 until episodes.size){
                checkStop(stop)
                if(episodes[end].size<8)break
                alignments.add(alignment(first,episodes[end],stop))
                val g=selectAligned(episodes.subList(start,end+1),alignments,early,stop)?:break
                if(end>=start+2)best=g
            }
            if(best==null){start++;continue}
            val group=best
            val spans=group.spans.map{it.copy(index=it.index+start)}
            out.add(group.copy(spans=spans,retainedIndex=group.retainedIndex+start,
                label=if(early)"Repeated early scene · episodes ${spans.first().index+1}–${spans.last().index+1}"
                    else "Repeated late scene · episodes ${spans.first().index+1}–${spans.last().index+1}"))
            start+=spans.size
        }
        return out
    }
    /** A recap and a preview can both occur at the same episode join.
     * Find maximal matches on each temporal diagonal, not just the longest
     * visual match across the whole pair. Both copies must vary and every
     * sampled step must exist. The outer boundary must actually have been
     * observed to infer a direction. Audio still needs independent proof. */
    fun adjacent(early:List<List<Frame>>,late:List<List<Frame>>,stop:()->Boolean={false}):List<Group> =
        adjacentAt(early,late,late.map{it.lastOrNull()?.time},stop)

    fun adjacentAt(early:List<List<Frame>>,late:List<List<Frame>>,lastRequested:List<Long?>,
                   stop:()->Boolean={false}):List<Group>{
        require(early.size==late.size && lastRequested.size==late.size)
        val out=mutableListOf<Group>()
        for(i in 0 until early.lastIndex){
            val a=late[i]
            val b=early[i+1]
            checkStop(stop)
            if(a.size<8 || b.size<8)continue
            val candidates=mutableListOf<Group>()
            fun record(x:Int,y:Int,n:Int){
                if(n<8)return
                val minimum=max(3,n/4)
                fun varies(episode:List<Frame>,offset:Int)=
                    (offset+1 until offset+n).count{distance(episode[it-1],episode[it])>10}>=minimum
                if(!varies(a,x)||!varies(b,y))return
                val left=Span(i,a[x].time,a[x+n-1].time)
                val right=Span(i+1,b[y].time,b[y+n-1].time)
                val tail=lastRequested[i]
                val recap=right.start<2*STEP && b.first().time==0L && a.last().time-left.end>2*STEP
                val preview=tail!=null && a.last().time==tail && tail-left.end<=2*STEP &&
                    right.start-b.first().time>=2*STEP
                val group=when{
                    recap&&!preview->Group(true,listOf(left,right),n,i,"Possible recap from preceding episode")
                    preview&&!recap->Group(false,listOf(left,right),n,i+1,"Possible preview of next episode")
                    else->Group(true,listOf(left,right),n,-1,"Repeated scene · unclear which copy is essential")
                }
                candidates+=group
            }
            for(offset in (1-b.size) until a.size){
                checkStop(stop)
                var x=max(0,offset)
                var y=max(0,-offset)
                var n=0
                while(x<a.size && y<b.size){
                    val same=matches(a[x],b[y])
                    if(n>0 && (!same || a[x].time-a[x-1].time!=STEP || b[y].time-b[y-1].time!=STEP)){
                        record(x-n,y-n,n)
                        n=0
                    }
                    if(same)n++
                    x++;y++
                }
                record(x-n,y-n,n)
            }
            // Keep disjoint occurrences in both directions. A shorter
            // periodic subalignment inside the same two windows is not a
            // second witness. Conflicting alignments of the same material
            // retain all copies rather than choosing a convenient episode.
            val groups=mutableListOf<Group>()
            for(group in candidates.sortedByDescending{it.samples}){
                checkStop(stop)
                if(groups.any{old->old.samples>group.samples &&
                    group.spans.all{span->old.spans.any{it.index==span.index &&
                        it.start<=span.start && it.end>=span.end}}})continue
                val collisions=groups.filter{other->
                    group.spans.any{span->other.spans.any{overlaps(it,span)}}
                }
                if(collisions.isEmpty())groups+=group else {
                    groups.removeAll(collisions.toSet())
                    // Merge protective windows, never a proposed cut. This
                    // keeps repetitive material bounded to two preview rows.
                    val all=collisions.flatMap{it.spans}+group.spans
                    val windows=all.groupBy{it.index}.map{(episode,spans)->
                        Span(episode,spans.minOf{it.start},spans.maxOf{it.end})
                    }
                    groups+=Group(true,windows,0,-1,"Overlapping matches · both episodes protected")
                }
            }
            out+=groups
        }
        return out
    }
    fun overlaps(a:Span,b:Span):Boolean=a.index==b.index&&a.start<b.end&&b.start<a.end
    fun protected(groups:List<Group>):List<Span> = groups.flatMap{g->
        if(g.retainedIndex<0)g.spans else g.spans.filter{it.index==g.retainedIndex}
    }
    fun subtract(start:Long,end:Long,cuts:List<Pair<Long,Long>>):List<Pair<Long,Long>>{
        require(start>=0&&end>start)
        val out=mutableListOf<Pair<Long,Long>>()
        var cursor=start
        for((a,b) in cuts.filter{it.second>it.first}.sortedBy{it.first}){
            val l=max(start,a);val r=min(end,b)
            if(r<=cursor||l>=end)continue
            if(l>cursor)out.add(cursor to l)
            cursor=max(cursor,r)
        }
        if(cursor<end)out.add(cursor to end)
        return out
    }
    fun scan(context:Context,sources:List<NexusVideoExport.Source>,stop:()->Boolean={false},
             includeShotEvidence:Boolean=true,progress:(Int,Int)->Unit={_,_->}):List<Group>{
        require(sources.size>=2&&sources.map{it.item.sha256}.distinct().size==sources.size)
        // The optional coarse visual comparison is limited by its actual
        // decoded observation population, not by an episode count. When
        // workspace is unavailable automatic assembly keeps full footage.
        val frames=sources.fold(0L){count,source->
            Math.addExact(count,Math.multiplyExact(2L,Math.floorDiv(Math.addExact(min(WINDOW,source.duration/4),STEP-1),STEP)))
        }
        NexusEpisodeResources.requireHeap(Math.addExact(Math.multiplyExact(frames,WIDTH.toLong()*HEIGHT*4L+192L),
            Math.multiplyExact(sources.size.toLong(),4096L)),"Optional complete scene observations")
        val early=mutableListOf<List<Frame>>()
        val late=mutableListOf<List<Frame>>()
        for((index,source) in sources.withIndex()){
            checkStop(stop)
            progress(index+1,sources.size)
            val item=source.item
            fun stillSelected(){
                checkStop(stop)
                val live=NexusVideoInputs.selected(context,item.sha256,item.locationId)
                check(live.locationId==item.locationId && live.accountKey==item.accountKey &&
                    live.sourceKind==item.sourceKind && live.length==item.length && live.mime==item.mime){
                    "The selected episode location changed."
                }
                checkStop(stop)
            }
            check(NexusOriginalStore.matches(source.file,item.length,item.sha256){checkStop(stop)}){"Original verification failed"}
            val duration=source.duration
            val key=NexusSceneObservationCache.key(source)
            stillSelected()
            val cached=NexusSceneObservationCache.read(context,key,duration)
            if(cached!=null){
                early.add(cached.early)
                late.add(cached.late)
                continue
            }
            val window=min(WINDOW,duration/4)
            val retriever=MediaMetadataRetriever()
            try{
                retriever.setDataSource(source.file.absolutePath)
                fun read(start:Long,end:Long):List<Frame>{
                    val frames=mutableListOf<Frame>()
                    var time=start
                    while(time<end){
                        checkStop(stop)
                        val bitmap=retriever.getScaledFrameAtTime(time*1000,MediaMetadataRetriever.OPTION_CLOSEST,WIDTH,HEIGHT)
                        if(bitmap!=null){
                            try{
                                val normalized=android.graphics.Bitmap.createScaledBitmap(bitmap,WIDTH,HEIGHT,true)
                                try{
                                    val pixels=IntArray(WIDTH*HEIGHT)
                                    normalized.getPixels(pixels,0,WIDTH,0,0,WIDTH,HEIGHT)
                                    frames.add(Frame(time,pixels))
                                }finally{if(normalized!==bitmap)normalized.recycle()}
                            }finally{bitmap.recycle()}
                        }
                        time+=STEP
                    }
                    return frames
                }
                early.add(read(0,window))
                late.add(read(duration-window,duration))
            }finally{retriever.release()}
            check(NexusOriginalStore.matches(source.file,item.length,item.sha256){checkStop(stop)}){"Original changed during scene review"}
            stillSelected()
            NexusSceneObservationCache.save(context,key,duration,NexusSceneObservationCache.Edges(early.last(),late.last()))
        }
        checkStop(stop)
        val tail=sources.map{source->
            val window=min(WINDOW,source.duration/4)
            if(window<=0L)null else source.duration-window+((window-1)/STEP)*STEP
        }
        val groups=variants(early,true,stop)+variants(late,false,stop)+adjacentAt(early,late,tail,stop)
        if(groups.isEmpty()||!includeShotEvidence)return groups
        // Model evidence is attached to a retained witness, not extrapolated to
        // other episodes. Decode at most six temporal windows per review.
        val model=runCatching{NexusShotBoundaryModel.open(context)}.getOrNull()?:return groups
        return model.use{engine->
            var remaining=6
            groups.map{g->
                checkStop(stop)
                val witness=g.spans.firstOrNull{it.index==g.retainedIndex}
                if(witness==null||remaining<2)g else{
                    remaining-=2
                    val boundaries=runCatching{
                        engine.around(sources[witness.index],witness.start)+engine.around(sources[witness.index],witness.end)
                    }.getOrElse{checkStop(stop);emptyList()}
                    g.copy(shotEvidence=boundaries.distinctBy{it.timeMs})
                }
            }
        }
    }
}
