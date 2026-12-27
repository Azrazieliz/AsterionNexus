package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** The signed acquired head determines observation capacity; exact originals remain separate. */
internal object NexusCreatorPerceptionCore {
    data class Card(val context:Int,val tokens:Int,val operations:Map<String,String>,val windows:Map<String,List<Int>>) {
        companion object {
            fun parse(card:JSONObject,exports:JSONObject):Card? {
                val n=card.optInt("contextCapacity"); val t=card.optInt("tokenCapacity")
                if(n<=2||t<=2)return null
                val ops=card.optJSONObject("interpretationOperations")?:return null
                val windows=card.optJSONObject("observationWindows")?:JSONObject()
                val enrolled=ops.keys().asSequence().mapNotNull{m->
                    ops.optString(m).takeIf{it=="interpret/"+m&&exports.has(it)}?.let{m to it}
                }.toMap()
                val shape=windows.keys().asSequence().mapNotNull{m->
                    val a=windows.optJSONObject(m)?.optJSONArray("source_extent")?:return@mapNotNull null
                    val dims=(0 until a.length()).map{a.optInt(it)}
                    if(dims.isEmpty()||dims.any{it<=0})null else m to dims
                }.toMap()
                return Card(n,t,enrolled,shape)
            }
        }
        fun schema():JSONObject {
            val max=(tokens.toLong()*64).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            fun scalar()=JSONArray().put(JSONObject().put("type","string").put("maxLength",max))
                .put(JSONObject().put("type","number")).put(JSONObject().put("type","boolean")).put(JSONObject().put("type","null"))
            val values=scalar().put(JSONObject().put("type","array").put("maxItems",tokens).put("items",JSONObject().put("oneOf",scalar())))
            return JSONObject().put("type","object").put("minProperties",1).put("maxProperties",tokens)
                .put("propertyNames",JSONObject().put("type","string").put("minLength",1).put("maxLength",max))
                .put("additionalProperties",JSONObject().put("oneOf",values))
        }
    }
    data class Span(val start:Int,val end:Int,val text:String,val leftBoundaryCandidate:Boolean,val rightBoundaryCandidate:Boolean)
    /** Byte-exact complete Unicode scalars. Prefer natural sentence boundaries
     * when available but never drop a scalar or normalize the owned source.
     * A punctuation candidate is not proof of semantic independence. */
    fun spans(text:String,bytes:Int):Sequence<Span> = sequence {
        require(bytes>0)
        var at=0;var offset=0;var left=true
        while(at<text.length){
            val start=at;val prior=offset;var n=0
            var sentenceAt=-1;var sentenceBytes=0
            while(at<text.length){
                val cp=text.codePointAt(at);val chars=Character.charCount(cp)
                val width=String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
                if(width>bytes-n)break
                at+=chars;n+=width
                if(cp==10||cp==46||cp==33||cp==63||cp==0x3002||cp==0xff01||cp==0xff1f){sentenceAt=at;sentenceBytes=n}
            }
            // An unrepresentable Unicode scalar is a real acquired-head
            // resource mismatch, not permission to silently skip it.
            require(n>0){"The acquired text head cannot represent one complete source scalar."}
            var right=at==text.length
            if(!right&&sentenceAt>start){at=sentenceAt;n=sentenceBytes;right=true}
            offset+=n;yield(Span(prior,offset,text.substring(start,at),left,right));left=right
        }
    }
    /** Re-observe the actual source around a partition boundary. This gives
     * the acquired head evidence of cross-window local relationships without
     * concatenating generated summaries or inventing a missing context. */
    fun bridge(left:Span,right:Span,bytes:Int):Span? {
        if(left.end!=right.start||bytes<=1)return null
        fun prefixExtent(text:String,limit:Int):Pair<Int,Int>{
            var at=0;var n=0
            while(at<text.length){val cp=text.codePointAt(at);val count=Character.charCount(cp)
                val width=String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
                if(width>limit-n)break;at+=count;n+=width}
            return at to n
        }
        fun suffixExtent(text:String,limit:Int):Pair<Int,Int>{
            var at=text.length;var n=0
            while(at>0){val cp=text.codePointBefore(at);val count=Character.charCount(cp)
                val width=String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
                if(width>limit-n)break;at-=count;n+=width}
            return at to n
        }
        val first=suffixExtent(left.text,bytes/2);val second=prefixExtent(right.text,bytes-first.second)
        if(second.second==0)return null
        val start=suffixExtent(left.text,bytes-second.second)
        if(start.second==0)return null
        return Span(left.end-start.second,right.start+second.second,left.text.substring(start.first)+right.text.substring(0,second.first),
            start.first==0&&left.leftBoundaryCandidate,second.first==right.text.length&&right.rightBoundaryCandidate)
    }
    /** A nested partition of the actual encoded raster. Child extents are
     * disjoint and exhaust their parent, including irregular edge dimensions. */
    data class Region(val id:String,val parent:String?,val depth:Int,val left:Int,val top:Int,val right:Int,val bottom:Int){
        val width get()=right-left
        val height get()=bottom-top
        val area get()=width.toLong()*height
        fun nativeExtent(w:Int,h:Int)=width<=w&&height<=h
        fun coordinates()=JSONArray(listOf(left,top,right,bottom))
        fun children(w:Int,h:Int):List<Region>{
            if(nativeExtent(w,h))return emptyList()
            val xs=if(width>w)listOf(left,left+width/2,right)else listOf(left,right)
            val ys=if(height>h)listOf(top,top+height/2,bottom)else listOf(top,bottom)
            return (0 until ys.lastIndex).flatMap{y->(0 until xs.lastIndex).map{x->
                Region("$id/${y*2+x}",id,depth+1,xs[x],ys[y],xs[x+1],ys[y+1])
            }}
        }
    }
    class RasterPlan(val width:Int,val height:Int,val nativeWidth:Int,val nativeHeight:Int,survey:JSONObject?){
        init{require(width>0&&height>0&&nativeWidth>0&&nativeHeight>0)}
        val root=Region("r",null,0,0,0,width,height)
        private val retained=survey?.takeIf{it.optBoolean("completeNativeResolution")&&it.optInt("width")==width&&it.optInt("height")==height}
        private val cells=retained?.optJSONArray("cells")
        /** Integrate the measured edge energy and luminance variance over the
         * exact area overlapping each cell, not a guessed semantic category. */
        fun detail(region:Region):Double{
            if(cells==null||cells.length()!=256)return 0.0
            var evidence=0.0
            var total=0L
            for(i in 0 until 256){
                val x=i%16;val y=i/16
                val l=((x.toLong()*width+15)/16).toInt();val r=(((x+1L)*width+15)/16).toInt()
                val t=((y.toLong()*height+15)/16).toInt();val b=(((y+1L)*height+15)/16).toInt()
                val area=maxOf(0,minOf(r,region.right)-maxOf(l,region.left)).toLong() *
                    maxOf(0,minOf(b,region.bottom)-maxOf(t,region.top))
                if(area==0L)continue
                val c=cells.optJSONArray(i)?:continue
                val n=c.optLong(0);if(n<=0)continue
                val mean=c.optDouble(2)/n
                val variance=maxOf(0.0,c.optDouble(3)/n-mean*mean)
                val edge=(c.optDouble(4)+c.optDouble(5))/n
                evidence+=(kotlin.math.sqrt(variance)+edge)*area
                total+=area
            }
            return if(total==0L)0.0 else evidence/total
        }
        /** Breadth before detail prevents a textured corner consuming the
         * entire observation budget. The frontier grows only as visited. */
        private data class Ranked(val region:Region,val detail:Double)
        fun regions():Sequence<Region> = sequence{
            val pending=java.util.PriorityQueue<Ranked>(compareBy<Ranked>{it.region.depth}
                .thenByDescending{it.detail}.thenBy{it.region.id})
            pending.add(Ranked(root,detail(root)))
            while(pending.isNotEmpty()){
                val next=pending.remove().region
                yield(next)
                for(child in next.children(nativeWidth,nativeHeight))pending.add(Ranked(child,detail(child)))
            }
        }
    }
    /** Location and explicitly provisional parent hypotheses condition the
     * acquired local head, without turning a global guess into a fact.
     * Each field is whole or absent; we never truncate UTF-8/JSON values. */
    fun regionCondition(r:Region,parent:JSONObject?,bytes:Int):String{
        if(bytes<=0||r.parent==null)return ""
        fun fits(v:String)=v.toByteArray(Charsets.UTF_8).size<=bytes
        var context="rect=${r.left},${r.top},${r.right},${r.bottom};"
        if(!fits(context))context=""
        val alternatives=parent?.optJSONArray("alternatives")?:return context
        if(alternatives.length()==0)return context
        val first=alternatives.optJSONObject(0)?.optJSONObject("value")?:return context
        fun encoded(value:Any?)=JSONArray().put(value).toString()
        for(key in first.keys().asSequence().sorted()){
            val value=first.opt(key)
            // Only a value agreed by every returned alternative may be used
            // as parent context; it remains a hypothesis even on complete search.
            if(!(0 until alternatives.length()).all{i->
                val other=alternatives.optJSONObject(i)?.optJSONObject("value")
                other?.has(key)==true&&encoded(other.opt(key))==encoded(value)
            })continue
            val field="hyp?"+JSONObject.quote(key)+":"+encoded(value).let{it.substring(1,it.length-1)}+";"
            if(fits(context+field))context+=field
        }
        return context
    }
    /** Lazy disjoint native-size windows, breadth-first temporal bisection
     * after endpoints. Every source frame is covered once if work permits. */
    fun temporalPartitions(frames:Long,width:Int):Sequence<Long> = sequence{
        require(frames>0&&width>0)
        val count=(frames-1)/width+1
        yield(0L)
        if(count>1){
            yield(Math.multiplyExact(count-1,width.toLong()))
            val pending=java.util.ArrayDeque<Pair<Long,Long>>()
            pending.add(0L to count-1)
            while(pending.isNotEmpty()){
                val (left,right)=pending.removeFirst()
                if(right-left<=1)continue
                val middle=left+(right-left)/2
                yield(Math.multiplyExact(middle,width.toLong()))
                if(middle-left>1)pending.add(left to middle)
                if(right-middle>1)pending.add(middle to right)
            }
        }
    }
    /** Budget is optional observation effort only, never a creation acceptance criterion. */
    class Effort(grant:Long) {
        private val allowance=grant/3
        private var used=0L
        private var expected=0L
        fun next()=allowance>used&&(expected==0L||expected<=allowance-used)
        fun record(work:Long){if(work<=0){used=allowance;return};used=(used+work.coerceAtMost(Long.MAX_VALUE-used));expected=maxOf(expected,work)}
        fun prepare(work:Long){
            require(work>=0&&work<=remaining()){"E_RESOURCE_EXHAUSTED: exact literal preparation work"}
            used=Math.addExact(used,work)
        }
        fun spent()=used
        fun remaining()=(allowance-used).coerceAtLeast(0)
        fun fairShare(remainingSources:Int):Long {
            require(remainingSources>0)
            return remaining()/remainingSources
        }
        fun nextWithin(start:Long,share:Long):Boolean{
            if(!next()||start>used||share<0)return false
            val left=share-(used-start)
            return left>0&&(expected==0L||expected<=left)
        }
    }
    fun alternatives(output:JSONObject,text:String?,work:(Long)->Unit={},admit:(Long)->Boolean={true}):JSONArray {
        val source=text?.toByteArray(Charsets.UTF_8)
        require(source==null||String(source,Charsets.UTF_8)==text)
        var memory=source?.size?.toLong()?:0L
        fun reserve(n:Long){memory=Math.addExact(memory,n);require(admit(memory)){"E_RESOURCE_EXHAUSTED: exact literal preparation memory"}}
        val cache=hashMapOf<String,List<Pair<Int,Int>>>()
        fun spans(pattern:String):List<Pair<Int,Int>>{
            work(pattern.length.toLong()+1)
            return cache.getOrPut(pattern){
                val bytes=pattern.toByteArray(Charsets.UTF_8)
                if(String(bytes,Charsets.UTF_8)!=pattern)return@getOrPut emptyList()
                reserve(bytes.size.toLong()*9+128)
                val fail=IntArray(bytes.size);var state=0
                for(i in 1 until bytes.size){
                    work(1)
                    while(state>0&&bytes[state]!=bytes[i]){work(1);state=fail[state-1]}
                    if(bytes[state]==bytes[i])state++
                    fail[i]=state
                }
                state=0;val locations=ArrayList<Pair<Int,Int>>()
                checkNotNull(source).forEachIndexed{i,byte->
                    work(1)
                    while(state>0&&bytes[state]!=byte){work(1);state=fail[state-1]}
                    if(bytes[state]==byte)state++
                    if(state==bytes.size){
                        reserve(48);locations+=i+1-bytes.size to i+1
                        state=fail[state-1]
                    }
                }
                locations
            }
        }
        val result=JSONArray()
        // A syntactically complete value from truncated search remains a
        // hypothesis, never evidence that alternatives were exhausted.
        val rows=output.optJSONArray("values")?:return result
        for(i in 0 until rows.length()){
            val value=rows.optJSONObject(i)?.optJSONObject("value")?:continue
            if(value.length()==0)continue
            val literal=JSONArray()
            if(text!=null){
                fun visit(item:Any?,path:String){
                    when(item){
                        is JSONObject->item.keys().forEach{visit(item.opt(it),path+"/"+it.replace("~","~0").replace("/","~1"))}
                        is JSONArray->for(j in 0 until item.length())visit(item.opt(j),path+"/"+j)
                        is String->if(item.isNotEmpty()){
                            // Each literal scans the exact UTF-8 source only
                            // once, even when multiple alternatives reuse it.
                            for((start,end) in spans(item)){
                                work(path.length.toLong()+1);reserve(path.length.toLong()*2+256)
                                literal.put(JSONObject().put("path",path).put("startByte",start).put("endByte",end))
                            }
                        }
                    }
                }
                visit(value,"")
            }
            result.put(JSONObject().put("value",value).put("literalSupport",literal)
                .put("searchComplete",output.optBoolean("complete")).put("independentlyAccepted",false))
        }
        return result
    }
}
