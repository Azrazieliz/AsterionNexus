package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** A compact, actually fitted same-original visual representation. The
 * learner receives actual decoded source pixels; its inference receives only
 * area-reduced premultiplied-linear light, never the fine target. Reflection
 * augmentation ties corresponding subpixel phase neighborhoods, and current
 * author/work families select regularization and support independently.
 * This is a local reconstruction prior, not an artwork generator, anatomy
 * classifier, identity decision or substitute for the full native codec. */
internal object NexusLearnedVisualPrior {
    const val SCHEMA="nexus.learned-local-visual-prior/1"
    private const val MAX_RADIUS=2
    private const val SIDE=2*MAX_RADIUS+1
    private const val DIM=SIDE*SIDE
    private val linear=DoubleArray(256){i->val v=i/255.0;if(v<=.04045)v/12.92 else ((v+.055)/1.055).pow(2.4)}
    private fun array(values:DoubleArray)=JSONArray(values.toList())
    private fun doubles(raw:JSONArray,count:Int)=DoubleArray(count){raw.getDouble(it).also{v->require(v.isFinite())}}.also{require(raw.length()==count)}
    class Coarse internal constructor(val w:Int,val h:Int,val cw:Int,val ch:Int,internal val cells:DoubleArray){
        internal fun value(x:Int,y:Int,k:Int)=cells[(y.coerceIn(0,ch-1)*cw+x.coerceIn(0,cw-1))*4+k]
    }
    class Stats(var observations:Long=0L,val gram:DoubleArray=DoubleArray(DIM*DIM),val rhs:DoubleArray=DoubleArray(DIM)){
        init{require(observations>=0&&gram.size==DIM*DIM&&rhs.size==DIM&&gram.all(Double::isFinite)&&rhs.all(Double::isFinite))}
        fun add(other:Stats){observations=Math.addExact(observations,other.observations);for(i in gram.indices)gram[i]+=other.gram[i];for(i in rhs.indices)rhs[i]+=other.rhs[i]}
        fun wire()=JSONObject().put("observations",observations).put("gram",array(gram)).put("rhs",array(rhs))
        companion object{fun open(row:JSONObject)=Stats(row.getLong("observations"),doubles(row.getJSONArray("gram"),DIM*DIM),doubles(row.getJSONArray("rhs"),DIM))}
    }
    data class Model(val radius:Int,val regularization:Double,val weights:DoubleArray,val observations:Long,val families:Int){
        init{require(radius in 1..MAX_RADIUS&&regularization.isFinite()&&regularization>0&&weights.size==(2*radius+1).let{it*it}&&weights.all(Double::isFinite)&&observations>0&&families>=2)}
        fun wire()=JSONObject().put("schema",SCHEMA).put("radius",radius).put("regularization",regularization).put("coefficients",array(weights))
            .put("observations",observations).put("constructionFamilies",families).put("fineTargetAtInference",false)
        companion object{fun open(row:JSONObject):Model{
            require(row.getString("schema")==SCHEMA&&!row.getBoolean("fineTargetAtInference"));val r=row.getInt("radius");require(r in 1..MAX_RADIUS)
            return Model(r,row.getDouble("regularization"),doubles(row.getJSONArray("coefficients"),(2*r+1).let{it*it}),row.getLong("observations"),row.getInt("constructionFamilies"))
        }}
    }
    data class Errors(var pixels:Double=0.0,var edges:Double=0.0,var conservation:Double=0.0){
        fun add(other:Errors){pixels+=other.pixels;edges+=other.edges;conservation=max(conservation,other.conservation)}
        fun wire()=JSONObject().put("premultipliedLinearSquaredError",pixels).put("gradientSquaredError",edges).put("maximumCoarseMassError",conservation)
        companion object{fun open(row:JSONObject)=Errors(row.getDouble("premultipliedLinearSquaredError"),row.getDouble("gradientSquaredError"),row.getDouble("maximumCoarseMassError")).also{require(listOf(it.pixels,it.edges,it.conservation).all{v->v.isFinite()&&v>=0})}}
    }
    data class Observation(val baseline:Errors=Errors(),val learned:Errors=Errors(),var pixels:Long=0){
        fun add(other:Observation){baseline.add(other.baseline);learned.add(other.learned);pixels=Math.addExact(pixels,other.pixels)}
        fun nonRegression()=pixels>0&&baseline.pixels>=learned.pixels&&baseline.edges>=learned.edges&&learned.conservation<=1e-10
        fun qualified()=nonRegression()&&baseline.pixels>learned.pixels
        fun wire()=JSONObject().put("baseline",baseline.wire()).put("learned",learned.wire()).put("observedPixels",pixels)
            .put("independentLocalGain",qualified()).put("artisticCompetenceEstablished",false)
        companion object{fun open(row:JSONObject)=Observation(Errors.open(row.getJSONObject("baseline")),Errors.open(row.getJSONObject("learned")),row.getLong("observedPixels"))}
    }
    /** Whole-source gain does not establish independent scale preservation. */
    fun qualifiedScales(total:Observation,scales:Map<String,Observation>):Boolean=
        total.qualified()&&(scales.keys==setOf("whole-native")||scales.keys==setOf("detail","overview"))&&
            scales.values.all{it.nonRegression()}&&scales.values.fold(0L){n,v->Math.addExact(n,v.pixels)}==total.pixels
    private fun checkExtent(rgba:ByteArray,w:Int,h:Int){require(w>0&&h>0&&rgba.size==Math.multiplyExact(Math.multiplyExact(w,h),4))}
    private fun actual(rgba:ByteArray,i:Int,k:Int):Double{val a=(rgba[i+3].toInt() and 255)/255.0;return if(k==3)a else linear[rgba[i+k].toInt() and 255]*a}
    fun coarse(rgba:ByteArray,w:Int,h:Int,check:()->Unit={}):Coarse{
        checkExtent(rgba,w,h);val cw=w/2+w%2;val ch=h/2+h%2
        val out=DoubleArray(Math.multiplyExact(Math.multiplyExact(cw,ch),4))
        for(y in 0 until h){check();for(x in 0 until w){val i=(y*w+x)*4;val p=((y/2)*cw+x/2)*4
            for(k in 0..3)out[p+k]+=actual(rgba,i,k)
        }}
        for(y in 0 until ch)for(x in 0 until cw){val n=min(2,w-2*x)*min(2,h-2*y);val i=(y*cw+x)*4;for(k in 0..3)out[i+k]/=n.toDouble()}
        return Coarse(w,h,cw,ch,out)
    }
    private fun base(c:Coarse,x:Int,y:Int,k:Int):Double{
        val lx=x/2;val ly=y/2;val sx=if(x%2==0)-1 else 1;val sy=if(y%2==0)-1 else 1
        return .5625*c.value(lx,ly,k)+.1875*c.value(lx+sx,ly,k)+.1875*c.value(lx,ly+sy,k)+.0625*c.value(lx+sx,ly+sy,k)
    }
    private fun features(c:Coarse,x:Int,y:Int,k:Int,radius:Int,value:Double,into:DoubleArray){
        val lx=x/2;val ly=y/2;val sx=if(x%2==0)-1 else 1;val sy=if(y%2==0)-1 else 1;var j=0
        for(dy in -radius..radius)for(dx in -radius..radius)into[j++]=c.value(lx+dx*sx,ly+dy*sy,k)-value
    }
    /** Every stride covers all four subpixel phases in the same actual
     * source cell. Actual source extent and supplied resource-aware stride
     * determine observations; no fixed corpus, author or example ceiling. */
    fun observe(reference:ByteArray,w:Int,h:Int,cellStride:Int=1,check:()->Unit={}):Stats{
        require(cellStride>0);val c=coarse(reference,w,h,check);val out=Stats();val f=DoubleArray(DIM)
        for(cy in 0 until c.ch step cellStride){check();for(cx in 0 until c.cw step cellStride){
            for(y in cy*2 until min(h,cy*2+2))for(x in cx*2 until min(w,cx*2+2))for(k in 0..2){
                val i=(y*w+x)*4;val value=base(c,x,y,k);val residual=actual(reference,i,k)-value
                features(c,x,y,k,MAX_RADIUS,value,f)
                for(a in 0 until DIM){out.rhs[a]+=f[a]*residual;val p=a*DIM;for(z in a until DIM)out.gram[p+z]+=f[a]*f[z]}
                out.observations++
            }
        }}
        return out
    }
    private fun slots(radius:Int)=buildList{for(y in -radius..radius)for(x in -radius..radius)add((y+MAX_RADIUS)*SIDE+x+MAX_RADIUS)}
    private fun combined(list:List<Stats>,slots:List<Int>):Pair<DoubleArray,DoubleArray>{
        require(list.isNotEmpty()&&list.all{it.observations>0});val d=slots.size;val g=DoubleArray(d*d);val r=DoubleArray(d)
        for(row in list){val norm=1.0/(row.observations.toDouble()*list.size)
            for(a in 0 until d){val i=slots[a];r[a]+=row.rhs[i]*norm;for(z in a until d){val j=slots[z];val value=row.gram[min(i,j)*DIM+max(i,j)]*norm;g[a*d+z]+=value;if(a!=z)g[z*d+a]+=value}}
        };return g to r
    }
    internal fun solve(matrix:DoubleArray,rhs:DoubleArray,ridge:Double):DoubleArray?{
        val d=rhs.size;val a=matrix.copyOf();val z=rhs.copyOf();for(i in 0 until d)a[i*d+i]+=ridge
        // Positive definite ridge system solved in place. Pivot ties keep
        // deterministic canonical feature order; no unbounded inverse.
        for(i in 0 until d){var pivot=i;for(j in i+1 until d)if(abs(a[j*d+i])>abs(a[pivot*d+i]))pivot=j
            if(a[pivot*d+i]==0.0||!a[pivot*d+i].isFinite())return null
            if(pivot!=i){for(j in i until d){val t=a[i*d+j];a[i*d+j]=a[pivot*d+j];a[pivot*d+j]=t};val t=z[i];z[i]=z[pivot];z[pivot]=t}
            for(j in i+1 until d){val factor=a[j*d+i]/a[i*d+i];for(k in i until d)a[j*d+k]-=factor*a[i*d+k];z[j]-=factor*z[i]}
        }
        val w=DoubleArray(d);for(i in d-1 downTo 0){var sum=z[i];for(j in i+1 until d)sum-=a[i*d+j]*w[j];w[i]=sum/a[i*d+i];if(!w[i].isFinite())return null};return w
    }
    private fun risk(row:Stats,features:List<Int>,weights:DoubleArray):Double{
        val (g,r)=combined(listOf(row),features);var value=0.0;val d=weights.size
        for(i in 0 until d){value-=2*weights[i]*r[i];for(j in 0 until d)value+=weights[i]*weights[j]*g[i*d+j]};return value
    }
    /** Entire source families, not pixels, select aperture and shrinkage.
     * Held-out families never enter fitting or hyperparameter selection. */
    fun fit(families:List<Stats>,check:()->Unit={}):Model?{
        require(families.size>=2&&families.all{it.observations>0})
        var best:Triple<Double,Int,Double>?=null
        for(radius in 1..MAX_RADIUS){val ids=slots(radius)
            for(lambda in listOf(1e-6,1e-5,1e-4,1e-3)){check();var score=0.0;var valid=true
                for(i in families.indices){val (g,r)=combined(families.filterIndexed{j,_->j!=i},ids);val w=solve(g,r,lambda)
                    if(w==null){valid=false;break};score+=risk(families[i],ids,w)}
                if(valid&&score.isFinite()&&(best==null||score<best.first))best=Triple(score,radius,lambda)
            }
        }
        val selected=best?:return null;if(selected.first>=0.0)return null
        val ids=slots(selected.second);val (g,r)=combined(families,ids);val w=solve(g,r,selected.third)?:return null
        return Model(selected.second,selected.third,w,families.fold(0L){n,s->Math.addExact(n,s.observations)},families.size)
    }
    /** Project only within an actually observed coarse cell. The exact
     * area mass is known. A finite piecewise-linear bound solver preserves
     * it without extrapolating unseen alpha or out-of-range color. */
    private fun preserve(values:DoubleArray,upper:DoubleArray,n:Int,target:Double,out:DoubleArray){
        val cap=(0 until n).sumOf{upper[it]};require(target>=-1e-12&&target<=cap+1e-12)
        val goal=target.coerceIn(0.0,cap)
        if(goal==0.0){for(i in 0 until n)out[i]=0.0;return}
        if(goal==cap){for(i in 0 until n)out[i]=upper[i];return}
        val breaks=DoubleArray(n*2){i->if(i<n)-values[i] else upper[i-n]-values[i-n]};breaks.sort()
        fun mass(lambda:Double)=(0 until n).sumOf{i->(values[i]+lambda).coerceIn(0.0,upper[i])}
        var shift=breaks.last()
        for(i in 0 until breaks.lastIndex){val lo=breaks[i];val hi=breaks[i+1];if(hi==lo)continue
            val a=mass(lo);val b=mass(hi);if(goal>=a-1e-12&&goal<=b+1e-12&&b>a){shift=lo+(hi-lo)*((goal-a)/(b-a)).coerceIn(0.0,1.0);break}}
        var left=goal;for(i in 0 until n){out[i]=(values[i]+shift).coerceIn(0.0,upper[i]);left-=out[i]}
        // Close only arithmetic residue within the same physical cell.
        for(i in 0 until n){val delta=left.coerceIn(-out[i],upper[i]-out[i]);out[i]+=delta;left-=delta}
        require(abs(left)<=1e-10)
    }
    /** No fine target can enter inference: this API accepts only Coarse. */
    fun reconstruct(c:Coarse,model:Model?,check:()->Unit={}):DoubleArray{
        val out=DoubleArray(Math.multiplyExact(Math.multiplyExact(c.w,c.h),4));val values=DoubleArray(4);val upper=DoubleArray(4);val projected=DoubleArray(4)
        val indices=IntArray(4);val feature=DoubleArray(model?.weights?.size?:1)
        for(cy in 0 until c.ch){check();for(cx in 0 until c.cw){var n=0
            for(y in 2*cy until min(c.h,2*cy+2))for(x in 2*cx until min(c.w,2*cx+2)){indices[n++]=y*c.w+x}
            for(k in 3 downTo 0){for(i in 0 until n){val index=indices[i];val x=index%c.w;val y=index/c.w;val b=base(c,x,y,k);var v=b
                    if(k<3&&model!=null){features(c,x,y,k,model.radius,b,feature);for(j in feature.indices)v+=feature[j]*model.weights[j]}
                    require(v.isFinite());values[i]=v;upper[i]=if(k==3)1.0 else out[index*4+3]
                }
                preserve(values,upper,n,c.value(cx,cy,k)*n,projected)
                for(i in 0 until n)out[indices[i]*4+k]=projected[i]
            }
        }};return out
    }
    private fun errors(reference:ByteArray,c:Coarse,raster:DoubleArray,check:()->Unit):Errors{
        val e=Errors();for(y in 0 until c.h){check();for(x in 0 until c.w){val i=(y*c.w+x)*4
            for(k in 0..2){val d=raster[i+k]-actual(reference,i,k);e.pixels+=d*d
                if(x>0){val z=i-4;val g=d-(raster[z+k]-actual(reference,z,k));e.edges+=g*g}
                if(y>0){val z=i-4*c.w;val g=d-(raster[z+k]-actual(reference,z,k));e.edges+=g*g}
            }
        }}
        for(cy in 0 until c.ch)for(cx in 0 until c.cw)for(k in 0..3){var sum=0.0;var n=0
            for(y in 2*cy until min(c.h,2*cy+2))for(x in 2*cx until min(c.w,2*cx+2)){sum+=raster[(y*c.w+x)*4+k];n++}
            e.conservation=max(e.conservation,abs(sum-c.value(cx,cy,k)*n))}
        return e
    }
    fun evaluate(reference:ByteArray,w:Int,h:Int,model:Model,check:()->Unit={}):Observation{
        val c=coarse(reference,w,h,check);val baseline=errors(reference,c,reconstruct(c,null,check),check)
        val learned=errors(reference,c,reconstruct(c,model,check),check)
        return Observation(baseline,learned,w.toLong()*h)
    }
    /** Convert the learned area-preserving premultiplied result to the
     * producer's existing straight-RGBA8 texture evidence wire. */
    fun rgba(c:Coarse,model:Model,check:()->Unit={}):ByteArray{
        val recovered=reconstruct(c,model,check);val out=ByteArray(recovered.size)
        for(i in recovered.indices step 4){if(i%(c.w*4)==0)check();val a=recovered[i+3];out[i+3]=(a*255).roundToInt().coerceIn(0,255).toByte()
            for(k in 0..2){val v=if(a==0.0)0.0 else (recovered[i+k]/a).coerceIn(0.0,1.0);val s=if(v<=.0031308)12.92*v else 1.055*v.pow(1.0/2.4)-.055;out[i+k]=(s*255).roundToInt().coerceIn(0,255).toByte()}}
        return out
    }
}
