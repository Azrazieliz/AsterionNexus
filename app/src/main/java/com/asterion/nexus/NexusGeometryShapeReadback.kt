package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Independent scene-space surface distribution. Integrates actual triangle
 * area and continuous barycentric second moments, not vertex counts or
 * sampled points (otherwise changing tessellation looks like a new shape).
 * Invariant to rigid motion and uniform scale. These are coarse geometric
 * fidelity measurements, never a professional/artistic quality score. */
internal object NexusGeometryShapeReadback {
    private const val SCHEMA="nexus.world-surface-distribution/1"
    private const val COMPARISON="nexus.matched-world-shape-comparison/1"

    class Accumulator{
        private var mass=0.0
        private val mean=DoubleArray(3)
        private val covariance=DoubleArray(9)
        private val center=DoubleArray(3)
        private val delta=DoubleArray(3)
        private var faces=0L
        private var unsupported=false

        fun triangle(a:DoubleArray,b:DoubleArray,c:DoubleArray,area:Double){
            if(unsupported)return
            if(area<0.0||!area.isFinite()||a.size!=3||b.size!=3||c.size!=3||
                a.any{!it.isFinite()}||b.any{!it.isFinite()}||c.any{!it.isFinite()}){
                unsupported=true;return
            }
            faces=Math.addExact(faces,1L)
            if(area==0.0)return
            val total=mass+area
            if(!total.isFinite()||total<=0.0){unsupported=true;return}
            for(i in 0..2){center[i]=a[i]/3.0+b[i]/3.0+c[i]/3.0;delta[i]=center[i]-mean[i]}
            val fraction=area/total
            val prior=mass/total
            // E[(X-center)(X-center)^T] on a uniform triangle is
            // the sum of its three centered outer products divided by 12.
            // Normalize during each merge to avoid multiplying two huge areas.
            for(i in 0..2)for(j in 0..2){
                val local=((a[i]-center[i])*(a[j]-center[j])+
                    (b[i]-center[i])*(b[j]-center[j])+
                    (c[i]-center[i])*(c[j]-center[j]))/12.0
                val at=i*3+j
                covariance[at]=prior*covariance[at]+fraction*local+prior*fraction*delta[i]*delta[j]
            }
            for(i in 0..2)mean[i]=if(mass==0.0)center[i]else mean[i]+fraction*delta[i]
            mass=total
            unsupported=covariance.any{!it.isFinite()}||mean.any{!it.isFinite()}
        }

        /** Actual complete default scene may contain unsupported instances,
         * active morphs or compressed accessors. Do not treat partial
         * evidence as the whole reference or emitted shape. */
        fun finish(expectedFaces:Long,allPrimitivesMeasured:Boolean):JSONObject?{
            if(unsupported||!allPrimitivesMeasured||expectedFaces!=faces||faces<=0||mass<=0.0)return null
            val trace=covariance[0]+covariance[4]+covariance[8]
            if(!trace.isFinite()||trace<=0.0)return null
            val normalized=DoubleArray(9){covariance[it]/trace}
            val spectrum=spectrum(normalized)?:return null
            val compactness=mass/trace
            if(!compactness.isFinite()||compactness<=0.0)return null
            return JSONObject().put("schema",SCHEMA).put("observedFaces",faces).put("completeDefaultScene",true)
                .put("principalSurfaceVarianceFractions",JSONArray(spectrum.toList()))
                .put("surfaceAreaPerTotalVariance",compactness)
                .put("independentSemanticQualityEstablished",false)
        }
    }

    /** Stable symmetric 3×3 Jacobi diagonalization. Normalized trace is
     * one; tiny negative entries from finite arithmetic are numerical
     * residuals, but a materially non-PSD covariance is not admitted. */
    private fun spectrum(a:DoubleArray):DoubleArray?{
        if(a.size!=9||a.any{!it.isFinite()})return null
        repeat(24){
            var p=0;var q=1;var largest=abs(a[1])
            for(i in 0..2)for(j in i+1..2){val v=abs(a[i*3+j]);if(v>largest){largest=v;p=i;q=j}}
            if(largest<=1e-14)return@repeat
            val app=a[p*3+p];val aqq=a[q*3+q];val apq=a[p*3+q]
            val angle=0.5*atan2(2*apq,aqq-app);val cs=cos(angle);val sn=sin(angle)
            for(k in 0..2)if(k!=p&&k!=q){
                val x=a[k*3+p];val z=a[k*3+q]
                val nextP=cs*x-sn*z;val nextQ=sn*x+cs*z
                a[k*3+p]=nextP;a[p*3+k]=nextP;a[k*3+q]=nextQ;a[q*3+k]=nextQ
            }
            a[p*3+p]=cs*cs*app-2*sn*cs*apq+sn*sn*aqq
            a[q*3+q]=sn*sn*app+2*sn*cs*apq+cs*cs*aqq
            a[p*3+q]=0.0;a[q*3+p]=0.0
        }
        val values=doubleArrayOf(a[0],a[4],a[8])
        if(values.any{!it.isFinite()||it < -1e-9})return null
        val positive=values.map{max(0.0,it)}.sortedDescending()
        val sum=positive.sum()
        if(!sum.isFinite()||sum<=0.0)return null
        return DoubleArray(3){positive[it]/sum}
    }

    /** Compare two complete, independently observed model surfaces. Keep
     * the individual dimensions: a scalar/genre score cannot substitute
     * for the actual geometry differences. */
    fun compare(reference:JSONObject?,candidate:JSONObject?):JSONObject?{
        fun valid(value:JSONObject?)=value!=null&&value.optString("schema")==SCHEMA&&value.optBoolean("completeDefaultScene")
        if(!valid(reference)||!valid(candidate))return null
        val a=checkNotNull(reference);val z=checkNotNull(candidate)
        fun fractions(row:JSONObject)=row.getJSONArray("principalSurfaceVarianceFractions").let{r->
            require(r.length()==3);DoubleArray(3){r.getDouble(it).also{v->require(v.isFinite()&&v in 0.0..1.0)}}
        }
        val x=fractions(a);val y=fractions(z)
        val areaA=a.getDouble("surfaceAreaPerTotalVariance");val areaZ=z.getDouble("surfaceAreaPerTotalVariance")
        require(areaA.isFinite()&&areaA>0.0&&areaZ.isFinite()&&areaZ>0.0)
        return JSONObject().put("schema",COMPARISON)
            .put("sourceSpectrum",JSONArray(x.toList())).put("candidateSpectrum",JSONArray(y.toList()))
            .put("principalVarianceDifferences",JSONArray(List(3){abs(x[it]-y[it])}))
            .put("relativeCompactnessDifference",abs(areaA-areaZ)/max(areaA,areaZ))
            .put("completeIndependentSurfaceMeasurements",true)
            .put("artisticQualityEstablished",false)
    }
    fun errors(comparison:JSONObject?):DoubleArray?{
        if(comparison==null||comparison.optString("schema")!=COMPARISON||!comparison.optBoolean("completeIndependentSurfaceMeasurements"))return null
        val values=comparison.getJSONArray("principalVarianceDifferences");require(values.length()==3)
        return DoubleArray(4){i->(if(i<3)values.getDouble(i)else comparison.getDouble("relativeCompactnessDifference"))
            .also{require(it.isFinite()&&it>=0.0)}}
    }
}
