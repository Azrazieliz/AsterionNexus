package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Source-supervised signed-distance support interpolation for an explicitly
 * observed intermediate view between two equally spaced, registered views.
 * It learns a shared residual from actual source triples, not class labels
 * or copied object templates. It is not a pose estimator, an identity
 * classifier, missing-surface generator or proof of canonical geometry. */
internal object NexusLearnedViewSupport {
    const val SCHEMA="nexus.learned-view-support/1"
    private const val DIM=30
    private const val ALIGNED_DIM=35
    private const val BINS=1024
    private const val INF=Double.POSITIVE_INFINITY
    private fun array(values:DoubleArray)=JSONArray(values.toList())
    private fun doubles(raw:JSONArray,count:Int)=DoubleArray(count){raw.getDouble(it).also{v->require(v.isFinite())}}.also{require(raw.length()==count)}
    private fun longs(raw:JSONArray,count:Int)=LongArray(count){raw.getLong(it).also{v->require(v>=0)}}.also{require(raw.length()==count)}
    class Field internal constructor(val w:Int,val h:Int,internal val signed:DoubleArray){
        init{require(w>0&&h>0&&signed.size==Math.multiplyExact(w,h)&&signed.all{it.isFinite()&&it in -1.0..1.0})}
        internal fun value(x:Int,y:Int)=signed[y.coerceIn(0,h-1)*w+x.coerceIn(0,w-1)]
    }
    /** Exact squared Euclidean distance transform, finite sites only. Two
     * separable passes require linear working sets; no pairwise pixel grid. */
    private fun transform(input:DoubleArray,n:Int,output:DoubleArray,sites:IntArray,breaks:DoubleArray){
        var k=-1
        for(q in 0 until n){if(!input[q].isFinite())continue
            if(k<0){k=0;sites[0]=q;breaks[0]=Double.NEGATIVE_INFINITY;breaks[1]=INF;continue}
            fun intersect(p:Int):Double=((input[q]+q.toDouble()*q)-(input[p]+p.toDouble()*p))/(2.0*(q-p))
            var x=intersect(sites[k])
            while(k>0&&x<=breaks[k]){k--;x=intersect(sites[k])}
            k++;sites[k]=q;breaks[k]=x;breaks[k+1]=INF
        }
        if(k<0){output.fill(INF,0,n);return}
        var j=0;for(q in 0 until n){while(j<k&&breaks[j+1]<q)j++;val delta=(q-sites[j]).toDouble();output[q]=delta*delta+input[sites[j]]}
    }
    private fun distance(mask:BooleanArray,w:Int,h:Int,target:Boolean,check:()->Unit):DoubleArray{
        val n=max(w,h);val input=DoubleArray(n);val output=DoubleArray(n);val sites=IntArray(n);val breaks=DoubleArray(n+1);val raster=DoubleArray(mask.size)
        for(y in 0 until h){check();for(x in 0 until w)input[x]=if(mask[y*w+x]==target)0.0 else INF
            transform(input,w,output,sites,breaks);output.copyInto(raster,y*w,0,w)}
        for(x in 0 until w){check();for(y in 0 until h)input[y]=raster[y*w+x]
            transform(input,h,output,sites,breaks);for(y in 0 until h)raster[y*w+x]=output[y]}
        return raster
    }
    fun field(mask:BooleanArray,w:Int,h:Int,check:()->Unit={}):Field{
        require(w>0&&h>0&&mask.size==Math.multiplyExact(w,h)&&mask.any{it}&&mask.any{!it})
        val inside=distance(mask,w,h,false,check);val outside=distance(mask,w,h,true,check);val radius=min(w,h)*10.0/48.0
        return Field(w,h,DoubleArray(mask.size){i->((sqrt(inside[i])-sqrt(outside[i]))/radius).coerceIn(-1.0,1.0)})
    }
    /** An actual alpha image supplies explicit support; opaque images only
     * offer a provisional foreground contrast mask when their measured
     * background border is low variation. No segmentation inferred for
     * cluttered, fully occluding or unmeasurable backgrounds. */
    fun observedSupport(rgba:ByteArray,w:Int,h:Int):BooleanArray?{
        require(w>=2&&h>=2&&rgba.size==Math.multiplyExact(Math.multiplyExact(w,h),4))
        fun code(i:Int,k:Int)=rgba[i*4+k].toInt() and 255
        val n=w*h
        if((0 until n).any{code(it,3)<255}){
            val alpha=BooleanArray(n){code(it,3)>=128}
            return alpha.takeIf{it.any{v->v}&&it.any{v->!v}}
        }
        val border=IntArray(2*w+2*h);var j=0
        for(x in 0 until w){border[j++]=x;border[j++]=(h-1)*w+x}
        for(y in 0 until h){border[j++]=y*w;border[j++]=y*w+w-1}
        fun median(values:IntArray):Double{values.sort();val m=values.size/2;return if(values.size%2==1)values[m].toDouble() else (values[m-1]+values[m])*.5}
        val color=DoubleArray(3){k->median(IntArray(border.size){code(border[it],k)})}
        fun delta(i:Int)=maxOf(abs(code(i,0)-color[0]),abs(code(i,1)-color[1]),abs(code(i,2)-color[2]))
        val noise=DoubleArray(border.size){delta(border[it])};noise.sort()
        val at=.75*(noise.size-1);val low=at.toInt();val high=min(low+1,noise.lastIndex)
        val spread=noise[low]+(noise[high]-noise[low])*(at-low)
        if(spread>20.0)return null
        val threshold=max(6.0,spread*3+2)
        val mask=BooleanArray(n){delta(it)>threshold};val fraction=mask.count{it}.toDouble()/n
        // Grid needs both actual support and actual background. A nearly
        // full canvas cannot establish the registered visible boundary.
        return mask.takeIf{fraction in .02.. .95}
    }
    private fun compatible(a:Field,b:Field){require(a.w==b.w&&a.h==b.h)}
    private data class Moments(val cx:Double,val cy:Double,val sx:Double,val sy:Double)
    private fun moments(field:Field):Moments?{
        var n=0L;var x=0.0;var y=0.0;var xx=0.0;var yy=0.0
        for(i in field.signed.indices)if(field.signed[i]>0){val a=(i%field.w).toDouble();val b=(i/field.w).toDouble();n++;x+=a;y+=b;xx+=a*a;yy+=b*b}
        if(n==0L)return null
        val cx=x/n;val cy=y/n;val vx=xx/n-cx*cx;val vy=yy/n-cy*cy
        if(vx<=0.0||vy<=0.0)return null
        return Moments(cx,cy,sqrt(vx),sqrt(vy))
    }
    /** Geometric correspondence is derived from actual observed support
     * moments. Equal framing is still required: the midpoint support
     * transform does not pretend to infer a camera or a hidden 3D surface. */
    private class Alignment(val a:Field,val b:Field,val left:Moments,val right:Moments){
        private val cx=(left.cx+right.cx)*.5;private val cy=(left.cy+right.cy)*.5
        private val sx=sqrt(left.sx*right.sx);private val sy=sqrt(left.sy*right.sy)
        val displacement=hypot((left.cx-right.cx)/a.w,(left.cy-right.cy)/a.h)+abs(ln(left.sx/right.sx))+abs(ln(left.sy/right.sy))
        private fun sample(field:Field,source:Moments,x:Int,y:Int):Double?{
            val fx=(x-cx)*source.sx/sx+source.cx;val fy=(y-cy)*source.sy/sy+source.cy
            if(fx<0||fy<0||fx>field.w-1||fy>field.h-1)return null
            val x0=fx.toInt();val y0=fy.toInt();val x1=min(field.w-1,x0+1);val y1=min(field.h-1,y0+1)
            val u=fx-x0;val v=fy-y0;val scale=sqrt((sx/source.sx)*(sy/source.sy))
            val d=(field.value(x0,y0)*(1-u)*(1-v)+field.value(x1,y0)*u*(1-v)+field.value(x0,y1)*(1-u)*v+field.value(x1,y1)*u*v)*scale
            return d.coerceIn(-1.0,1.0)
        }
        fun feature(x:Int,y:Int,z:Double,d:Double,out:DoubleArray,offset:Int){
            val l=sample(a,left,x,y);val r=sample(b,right,x,y)
            if(l==null||r==null){out.fill(0.0,offset,offset+5);return}
            val shift=(l+r)*.5-z
            out[offset]=shift;out[offset+1]=shift*d;out[offset+2]=shift*abs(z)
            out[offset+3]=shift*displacement;out[offset+4]=abs(l-r)-d
        }
    }
    private fun alignment(a:Field,b:Field,enabled:Boolean):Alignment?{
        if(!enabled)return null
        val l=moments(a)?:return null;val r=moments(b)?:return null
        return Alignment(a,b,l,r)
    }
    private fun features(a:Field,b:Field,x:Int,y:Int,out:DoubleArray,alignment:Alignment?=null):Double{
        val av=a.value(x,y);val bv=b.value(x,y);val z=(av+bv)*.5;val d=abs(av-bv);var k=0
        for(dy in -1..1)for(dx in -1..1)out[k++]=abs(a.value(x+dx,y+dy)-b.value(x+dx,y+dy))
        for(dy in -1..1)for(dx in -1..1)out[k++]=.5*(a.value(x+dx,y+dy)+b.value(x+dx,y+dy))*d
        for(dy in -1..1)for(dx in -1..1)if(dx!=0||dy!=0)out[k++]=abs((a.value(x+dx,y+dy)-av)-(b.value(x+dx,y+dy)-bv))
        out[k++]=d*d;out[k++]=d*abs(z);out[k++]=d*max(av,bv);out[k++]=d*min(av,bv)
        check(k==DIM)
        if(out.size==ALIGNED_DIM){if(alignment!=null)alignment.feature(x,y,z,d,out,k)else out.fill(0.0,k,out.size)}
        return z
    }
    class Stats(var pixels:Long=0,val gram:DoubleArray=DoubleArray(DIM*DIM),val rhs:DoubleArray=DoubleArray(DIM)){
        val dimension get()=rhs.size
        init{require(pixels>=0&&dimension in setOf(DIM,ALIGNED_DIM)&&gram.size==dimension*dimension&&gram.all(Double::isFinite)&&rhs.all(Double::isFinite))}
        fun add(row:Stats){require(dimension==row.dimension);pixels=Math.addExact(pixels,row.pixels);for(i in gram.indices)gram[i]+=row.gram[i];for(i in rhs.indices)rhs[i]+=row.rhs[i]}
        fun wire()=JSONObject().put("pixels",pixels).put("gram",array(gram)).put("rhs",array(rhs))
        companion object{
            fun empty(aligned:Boolean)=if(aligned)Stats(0,DoubleArray(ALIGNED_DIM*ALIGNED_DIM),DoubleArray(ALIGNED_DIM))else Stats()
            fun open(row:JSONObject):Stats{val d=row.getJSONArray("rhs").length();require(d in setOf(DIM,ALIGNED_DIM))
                return Stats(row.getLong("pixels"),doubles(row.getJSONArray("gram"),d*d),doubles(row.getJSONArray("rhs"),d))}
        }
    }
    data class Model(val w:Int,val h:Int,val weights:DoubleArray,val ridge:Double,val constructionFamilies:Int,val pixels:Long,val confidenceBin:Int=BINS,val constructionRisk:Double?=null){
        init{require(w>1&&h>1&&weights.size in setOf(DIM,ALIGNED_DIM)&&weights.all(Double::isFinite)&&ridge>0&&ridge.isFinite()&&constructionFamilies>=2&&pixels>0&&confidenceBin in 0..BINS&&(constructionRisk==null||constructionRisk.isFinite()&&constructionRisk<0.0))}
        fun wire()=JSONObject().put("schema",SCHEMA).put("width",w).put("height",h).put("weights",array(weights)).put("ridge",ridge)
            .put("constructionFamilies",constructionFamilies).put("trainingPixels",pixels).put("confidenceBin",confidenceBin).put("confidenceBins",BINS)
            .put("midpointAtInference",false).put("sameFrameEqualCameraSpacingRequired",true).put("canonicalIdentityEstablished",false)
            .also{if(weights.size==ALIGNED_DIM)it.put("alignmentGeometry","observed-support-moment-transport/1");constructionRisk?.let{risk->it.put("constructionFamilyResidualRisk",risk)}}
        companion object{fun open(row:JSONObject):Model{
            require(row.getString("schema")==SCHEMA&&row.getInt("confidenceBins")==BINS&&!row.getBoolean("midpointAtInference")&&row.getBoolean("sameFrameEqualCameraSpacingRequired"))
            require(!row.has("alignmentGeometry")||row.getString("alignmentGeometry")=="observed-support-moment-transport/1")
            val d=if(row.has("alignmentGeometry"))ALIGNED_DIM else DIM
            return Model(row.getInt("width"),row.getInt("height"),doubles(row.getJSONArray("weights"),d),row.getDouble("ridge"),row.getInt("constructionFamilies"),row.getLong("trainingPixels"),row.getInt("confidenceBin"),if(row.has("constructionFamilyResidualRisk"))row.getDouble("constructionFamilyResidualRisk")else null)
        }}
    }
    fun observe(left:Field,right:Field,midpoint:Field,aligned:Boolean=false,check:()->Unit={}):Stats{
        compatible(left,right);compatible(left,midpoint);val row=Stats.empty(aligned);val d=row.dimension
        val f=DoubleArray(d);val geometry=alignment(left,right,aligned)
        for(y in 0 until left.h){check();for(x in 0 until left.w){
            val z=features(left,right,x,y,f,geometry);val r=midpoint.value(x,y)-z
            for(a in 0 until d){row.rhs[a]+=f[a]*r;for(b in a until d)row.gram[a*d+b]+=f[a]*f[b]}
            row.pixels++
        }};return row
    }
    private class Fold(val d:Int){
        val g=DoubleArray(d*d);val r=DoubleArray(d);var families=0L
        fun add(row:Stats){require(row.dimension==d&&row.pixels>0);val n=1.0/row.pixels
            for(a in 0 until d){r[a]+=row.rhs[a]*n;for(b in a until d){val value=row.gram[a*d+b]*n;g[a*d+b]+=value;if(a!=b)g[b*d+a]+=value}}
            families=Math.addExact(families,1L)
        }
        fun add(other:Fold){require(d==other.d);families=Math.addExact(families,other.families)
            for(i in g.indices)g[i]+=other.g[i];for(i in r.indices)r[i]+=other.r[i]}
        fun system():Pair<DoubleArray,DoubleArray>{require(families>0);val n=1.0/families
            return DoubleArray(g.size){g[it]*n} to DoubleArray(r.size){r[it]*n}}
        fun risk(weights:DoubleArray):Double{require(weights.size==d)
            var v=0.0;for(a in 0 until d){v-=2*weights[a]*r[a];for(b in 0 until d)v+=weights[a]*g[a*d+b]*weights[b]};return v}
    }
    fun fit(w:Int,h:Int,families:List<Stats>,check:()->Unit={}):Model?=fit(w,h,families.size,families.asSequence(),check)
    /** Whole source families select shrinkage. Family sufficient statistics
     * stream into a bounded number of exact fold sums; even a large
     * population does not retain one matrix per physical source in RAM.
     * Each family receives equal weight regardless of source visit count. */
    fun fit(w:Int,h:Int,familyCount:Int,families:Sequence<Stats>,check:()->Unit={}):Model?{
        require(familyCount>=2);val foldCount=min(5,familyCount);var folds:Array<Fold>?=null
        var supplied=0;var pixels=0L
        for(row in families){check();require(supplied<familyCount)
            val actual=folds?:Array(foldCount){Fold(row.dimension)}.also{folds=it}
            actual[supplied%foldCount].add(row);supplied++;pixels=Math.addExact(pixels,row.pixels)}
        require(supplied==familyCount);val actual=checkNotNull(folds);val d=actual[0].d
        var best:Pair<Double,Double>?=null
        for(ridge in listOf(1e-5,1e-4,1e-3,1e-2)){var score=0.0;var valid=true
            for(i in actual.indices){check();val training=Fold(d);for(j in actual.indices)if(j!=i)training.add(actual[j])
                val (g,r)=training.system();val weights=NexusLearnedVisualPrior.solve(g,r,ridge)
                if(weights==null){valid=false;break};score+=actual[i].risk(weights)
            }
            if(valid&&score.isFinite()&&(best==null||score<best.first))best=score to ridge
        }
        val chosen=best?:return null;if(chosen.first>=0.0)return null
        val total=Fold(d);actual.forEach(total::add);val (g,r)=total.system()
        return NexusLearnedVisualPrior.solve(g,r,chosen.second)?.let{Model(w,h,it,chosen.second,familyCount,pixels,constructionRisk=chosen.first)}
    }
    class Prediction internal constructor(val baseline:DoubleArray,val learned:DoubleArray,val confidence:IntArray,val support:BooleanArray)
    /** Endpoint order is immaterial for the registered midpoint. The
     * actual target never enters this inference call. Unknown shape outside
     * both endpoint supports remains unqualified, not extrapolated. */
    fun predict(left:Field,right:Field,model:Model,check:()->Unit={}):Prediction{
        compatible(left,right);require(left.w==model.w&&left.h==model.h)
        val n=left.signed.size;val base=DoubleArray(n);val learned=DoubleArray(n);val confidence=IntArray(n){-1};val support=BooleanArray(n);val f=DoubleArray(model.weights.size)
        val geometry=alignment(left,right,model.weights.size==ALIGNED_DIM)
        for(y in 0 until left.h){check();for(x in 0 until left.w){val i=y*left.w+x;val z=features(left,right,x,y,f,geometry)
            var p=z;for(a in f.indices)p+=model.weights[a]*f[a];p=p.coerceIn(-1.0,1.0)
            base[i]=z;learned[i]=p;val before=z>0;val after=p>0
            if(before!=after&&((left.signed[i]>0)!=(right.signed[i]>0))){
                val d=abs(left.signed[i]-right.signed[i]);val score=abs(p)/(abs(z)+abs(p)+d+1e-12)
                confidence[i]=(score*BINS).toInt().coerceIn(0,BINS-1)
            }
            support[i]=if(confidence[i]>=model.confidenceBin)after else before
        }};return Prediction(base,learned,confidence,support)
    }
    class Calibration(val correct:LongArray=LongArray(BINS),val wrong:LongArray=LongArray(BINS)){
        init{require(correct.size==BINS&&wrong.size==BINS&&correct.all{it>=0}&&wrong.all{it>=0})}
        fun add(row:Calibration){for(i in 0 until BINS){correct[i]=Math.addExact(correct[i],row.correct[i]);wrong[i]=Math.addExact(wrong[i],row.wrong[i])}}
        fun wire()=JSONObject().put("correct",JSONArray(correct.toList())).put("wrong",JSONArray(wrong.toList()))
        companion object{fun open(row:JSONObject)=Calibration(longs(row.getJSONArray("correct"),BINS),longs(row.getJSONArray("wrong"),BINS))}
    }
    fun calibration(left:Field,right:Field,midpoint:Field,model:Model,check:()->Unit={}):Calibration{
        compatible(left,midpoint);val p=predict(left,right,model,check);val result=Calibration()
        for(i in p.confidence.indices){if(i%left.w==0)check();val bin=p.confidence[i];if(bin<0)continue
            if((p.learned[i]>0)==(midpoint.signed[i]>0))result.correct[bin]++ else result.wrong[bin]++}
        return result
    }
    /** Freeze a confidence threshold on independent calibration families,
     * never on development/sealed results. Require no net support-error
     * gain from luck in one family to compensate a loss in another. */
    fun calibrated(model:Model,families:List<Calibration>,requireZeroWrong:Boolean=false):Model=
        calibrated(model,families.asSequence(),requireZeroWrong)
    fun calibrated(model:Model,families:Sequence<Calibration>,requireZeroWrong:Boolean=false,check:()->Unit={}):Model{
        val minimum=LongArray(BINS){Long.MAX_VALUE};val totalNet=LongArray(BINS);val totalWrong=LongArray(BINS);var count=0L
        for(family in families){check();var net=0L;var wrong=0L;count=Math.addExact(count,1L)
            for(bin in BINS-1 downTo 0){net=Math.addExact(net,family.correct[bin]-family.wrong[bin]);wrong=Math.addExact(wrong,family.wrong[bin])
                minimum[bin]=min(minimum[bin],net);totalNet[bin]=Math.addExact(totalNet[bin],net);totalWrong[bin]=Math.addExact(totalWrong[bin],wrong)}}
        require(count>0);var best=0L;var threshold=BINS
        for(bin in BINS-1 downTo 0)if(minimum[bin]>=0&&(!requireZeroWrong||totalWrong[bin]==0L)&&totalNet[bin]>best){best=totalNet[bin];threshold=bin}
        return model.copy(confidenceBin=threshold)
    }
    class Observation(var views:Long=0,var beforeIou:Double=0.0,var learnedIou:Double=0.0,var admittedIou:Double=0.0,var beforeDistance:Double=0.0,var learnedDistance:Double=0.0,var correctChanges:Long=0,var wrongChanges:Long=0){
        fun add(o:Observation){views=Math.addExact(views,o.views);beforeIou+=o.beforeIou;learnedIou+=o.learnedIou;admittedIou+=o.admittedIou;beforeDistance+=o.beforeDistance;learnedDistance+=o.learnedDistance;correctChanges=Math.addExact(correctChanges,o.correctChanges);wrongChanges=Math.addExact(wrongChanges,o.wrongChanges)}
        fun nonRegression()=views>0&&admittedIou>=beforeIou&&correctChanges>=wrongChanges
        fun qualified()=nonRegression()&&correctChanges>wrongChanges
        fun wire()=JSONObject().put("views",views).put("beforeIouSum",beforeIou).put("ungatedLearnedIouSum",learnedIou).put("admittedIouSum",admittedIou).put("beforeSignedDistanceSquaredError",beforeDistance).put("learnedSignedDistanceSquaredError",learnedDistance)
            .put("correctChanges",correctChanges).put("wrongChanges",wrongChanges).put("supportNonRegression",nonRegression()).put("supportGain",qualified()).put("hiddenGeometryEstablished",false)
        companion object{fun open(row:JSONObject)=Observation(row.getLong("views"),row.getDouble("beforeIouSum"),row.getDouble("ungatedLearnedIouSum"),row.getDouble("admittedIouSum"),row.getDouble("beforeSignedDistanceSquaredError"),row.getDouble("learnedSignedDistanceSquaredError"),row.getLong("correctChanges"),row.getLong("wrongChanges")).also{require(it.views>=0&&it.correctChanges>=0&&it.wrongChanges>=0&&listOf(it.beforeIou,it.learnedIou,it.admittedIou,it.beforeDistance,it.learnedDistance).all{v->v.isFinite()&&v>=0})}}
    }
    fun evaluate(left:Field,right:Field,midpoint:Field,model:Model,check:()->Unit={}):Observation{
        compatible(left,midpoint);val p=predict(left,right,model,check);val out=Observation(views=1)
        val intersection=LongArray(3);val union=LongArray(3)
        for(i in midpoint.signed.indices){if(i%left.w==0)check();val t=midpoint.signed[i];val target=t>0
            val base=p.baseline[i]>0;val learned=p.learned[i]>0;val final=p.support[i]
            if(target&&base)intersection[0]++;if(target||base)union[0]++
            if(target&&learned)intersection[1]++;if(target||learned)union[1]++
            if(target&&final)intersection[2]++;if(target||final)union[2]++
            val b=p.baseline[i]-t;val f=p.learned[i]-t;out.beforeDistance+=b*b;out.learnedDistance+=f*f
            if(base!=final){if(final==target)out.correctChanges++ else out.wrongChanges++}
        }
        fun iou(i:Int)=intersection[i].toDouble()/max(1L,union[i])
        out.beforeIou=iou(0);out.learnedIou=iou(1);out.admittedIou=iou(2);return out
    }
}
