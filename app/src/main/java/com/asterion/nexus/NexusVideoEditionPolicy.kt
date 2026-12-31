package com.asterion.nexus

/** Edition priority is applied only within a verified equivalent complete cut.
 * Neither matching titles nor similar dimensions prove equivalence. */
internal object NexusVideoEditionPolicy {
    enum class Edition { UNCENSORED, CENSORED, UNKNOWN }
    data class Rendition(val width:Int?,val height:Int?,val bitrate:Long?,val edition:Edition) {
        val shortEdge: Int? get()=if(width!=null&&height!=null)minOf(width,height) else height
        val pixels:Long get()=if(width!=null&&height!=null)width.toLong()*height else 0
    }

    fun declaration(raw:String?):Edition = when(raw?.trim()?.lowercase(java.util.Locale.ROOT)){
        "uncensored","unmasked"->Edition.UNCENSORED
        "censored","masked"->Edition.CENSORED
        else->Edition.UNKNOWN
    }

    /** Publisher IDs must be globally scoped stable work URIs rather than
     * unrelated sites' coincident local numeric identifiers. Still only a
     * comparison candidate: actual full decoded equivalence is required. */
    fun globalWorkIdentity(raw:String):String?{
        val value=runCatching{java.net.URI(raw.trim()).normalize()}.getOrNull()?:return null
        if(value.scheme!="https"||value.host.isNullOrBlank()||value.rawUserInfo!=null||
            value.rawQuery!=null||value.rawFragment!=null||value.rawPath.isNullOrBlank()||value.rawPath=="/")return null
        return "https://"+value.host.lowercase(java.util.Locale.ROOT)+(if(value.port in setOf(-1,443))"" else ":"+value.port)+value.rawPath
    }

    /** A cut qualifier is publisher-scoped; the same stable global work
     * URI is independently retained by both discovered releases. */
    fun verifiedCut(work:String?,cut:String?):String?{
        val identity=globalWorkIdentity(work.orEmpty())?:return null
        val qualifier=cut?.trim()?.takeIf{it.isNotBlank()&&!it.any(Char::isISOControl)}?:return null
        return identity+"\n"+qualifier
    }
    /** Without an explicit cut qualifier, exact full decoded evidence may
     * establish one; a declared difference can never be ignored in that case. */
    fun comparisonIdentity(work:String?,cut:String?):String?{
        val identity=globalWorkIdentity(work.orEmpty())?:return null
        if(cut.isNullOrBlank())return identity+"\n"
        return verifiedCut(identity,cut)
    }
    /** Explicitly declared fixed differing visual region (normalized
     * coordinates in thousandths). Never infer a region from image content. */
    data class Mask(val left:Int,val top:Int,val right:Int,val bottom:Int){
        init{ require(left>=0&&top>=0&&right<=1000&&bottom<=1000&&left<right&&top<bottom) }
        fun covers(x:Int,y:Int,w:Int,h:Int):Boolean =
            (x.toLong()+1L)*1000L>left.toLong()*w&&x.toLong()*1000L<right.toLong()*w&&
            (y.toLong()+1L)*1000L>top.toLong()*h&&y.toLong()*1000L<bottom.toLong()*h
    }
    data class CutGrid(val width:Int,val height:Int,val priorScale:Int,val nextScale:Int)
    fun cutGrid(aWidth:Int,aHeight:Int,bWidth:Int,bHeight:Int):CutGrid?{
        if(minOf(aWidth,aHeight,bWidth,bHeight)<=0||aWidth.toLong()*bHeight!=bWidth.toLong()*aHeight)return null
        fun gcd(a:Int,b:Int):Int{var x=a;var y=b;while(y!=0){val r=x%y;x=y;y=r};return x}
        val w=gcd(aWidth,bWidth);val h=gcd(aHeight,bHeight)
        if(w%2!=0||h%2!=0)return null
        val a=aWidth/w;val b=bWidth/w
        return CutGrid(w,h,a,b).takeIf{a==aHeight/h&&b==bHeight/h}
    }
    /** Both decoded display grids must describe the same aspect to within
     * an integral-pixel padding/rounding difference. This is eligibility for
     * non-destructive correspondence, never an exact retirement proof. */
    fun correspondenceGrid(aWidth:Int,aHeight:Int,bWidth:Int,bHeight:Int):Pair<Int,Int>?{
        if(minOf(aWidth,aHeight,bWidth,bHeight)<=0)return null
        val error=kotlin.math.abs(aWidth.toLong()*bHeight-bWidth.toLong()*aHeight)
        if(error>maxOf(aHeight,bHeight).toLong())return null
        val w=minOf(aWidth,bWidth) and -2;val h=minOf(aHeight,bHeight) and -2
        return (w to h).takeIf{w>=2&&h>=2}
    }
    fun preferredPair(a:Rendition,b:Rendition):Int?{
        if(a.edition==Edition.UNKNOWN||b.edition==Edition.UNKNOWN||a.width==null||a.height==null||b.width==null||b.height==null||
            minOf(a.width,a.height,b.width,b.height)<=0)return null
        return when{preferredReplacement(a,b)->1;preferredReplacement(b,a)->0;else->null}
    }
    /** True only when both censorship choices and the actual geometry are
     * known, so an unspecified label can never retire the previous edition.
     * Same-preference resolution upgrades still need decoded spatial detail. */
    fun preferredReplacement(previous:Rendition,next:Rendition):Boolean{
        if(previous.edition==Edition.UNKNOWN||next.edition==Edition.UNKNOWN||
            previous.width==null||previous.height==null||next.width==null||next.height==null||
            minOf(previous.width,previous.height,next.width,next.height)<=0)return false
        // Tie does not replace a retained original.
        return choose(listOf(previous,next))==1
    }
    fun choose(alternates:List<Rendition>):Int? {
        val order=compareBy<Int>{alternates[it].shortEdge?:0}
            .thenBy{alternates[it].pixels}.thenBy{alternates[it].bitrate?:0L}.thenBy{-it}
        fun best(edition:Edition)=alternates.indices.filter{alternates[it].edition==edition}.maxWithOrNull(order)
        val uncensored=best(Edition.UNCENSORED)
        val censored=best(Edition.CENSORED)
        if(uncensored!=null){
            val u=alternates[uncensored].shortEdge
            val v=censored?.let{alternates[it].shortEdge}
            return if(u!=null&&u<720&&v!=null&&v>u)censored else uncensored
        }
        // Unspecified edition does not assert either censorship state.
        return alternates.indices.maxWithOrNull(order)
    }

    /** Actual publisher membership and primary extent provide a route
     * independent of genre labels and human-authored "complete" markers. */
    fun observedPrimary(completeInventory:Boolean,primaryCount:Int,authoritativeMembership:Boolean,
                        durationSeconds:Double?,exactExtent:Boolean,role:String?):Boolean =
        completeInventory&&primaryCount==1&&authoritativeMembership&&exactExtent&&
            durationSeconds!=null&&durationSeconds.isFinite()&&durationSeconds>0&&
            workKind(role) !in setOf("excerpt","clip","sample","preview","trailer")

    fun durationMatches(expectedSeconds:Double,actualMillis:Long):Boolean{
        if(expectedSeconds<=0||!expectedSeconds.isFinite()||actualMillis<=0)return false
        // Allow coarse publisher rounding; very short productions receive
        // proportionately tighter tolerance instead of a fixed two seconds.
        val tolerance=minOf(500.0,maxOf(20.0,expectedSeconds*50.0))
        return kotlin.math.abs(expectedSeconds*1000.0-actualMillis)<=tolerance
    }

    /** Standalone short works qualify via actual completeness, not duration.
     * An explicitly incomplete piece remains excluded even when playable. */
    fun workKind(raw:String?):String= when(val value=raw?.substringAfterLast('/')?.lowercase(java.util.Locale.ROOT)){
        "excerpt","clip","sample","preview","trailer"->value
        "original","full","complete","standalone","release","episode","short","short-film","complete-short","standalone-short"->"original"
        else->"unknown"
    }
}
