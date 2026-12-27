package com.ailm.android.runtime

import org.json.JSONObject
import org.json.JSONArray

/** Exact observations and completed acquisition are different. A finished
 * projection which produced no usable vector is terminal for that producer;
 * a withheld or missing projection remains eligible for retained recovery. */
internal object CoreE08LearningRecovery{
    data class Requirements(val allowed:Boolean,val image:Boolean,val subject:Boolean){
        fun complete(imageAcquired:Boolean,subjectAcquired:Boolean)=allowed&&(!image||imageAcquired)&&(!subject||subjectAcquired)
    }
    fun normalizedMean(vectors:List<JSONArray>):DoubleArray?{
        if(vectors.isEmpty())return null
        val d=vectors.first().length();if(d==0||vectors.any{it.length()!=d})return null
        val mean=DoubleArray(d)
        for(vector in vectors) for(i in 0 until d){
            val x=vector.optDouble(i,Double.NaN);if(!x.isFinite())return null;mean[i]+=x/vectors.size
        }
        val norm=kotlin.math.sqrt(mean.sumOf{it*it});if(!norm.isFinite()||norm==0.0)return null
        for(i in mean.indices)mean[i]/=norm
        return mean
    }
    /** Canonical exact binary64 feature extent and values. Numerical
     * equality is required as well as independently verified raster equality;
     * this is not a learned distance or approximate similarity threshold. */
    fun exactFeatureDigest(vector:DoubleArray):String{
        require(vector.isNotEmpty()&&vector.all{it.isFinite()})
        val h=java.security.MessageDigest.getInstance("SHA-256")
        h.update("asterion.e08-population-feature/1".toByteArray(Charsets.UTF_8))
        val bytes=java.nio.ByteBuffer.allocate(8)
        fun add(value:Long){bytes.clear();bytes.putLong(value);h.update(bytes.array())}
        add(vector.size.toLong())
        for(value in vector)add(if(value==0.0)0L else value.toBits())
        return h.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    fun requirements(projected:JSONObject):Requirements?{
        val subjects=projected.optJSONArray("subjects")?:return null
        return Requirements(projected.optBoolean("learningAllowed"),normalizedMean(listOfNotNull(projected.optJSONArray("image")))!=null,
            normalizedMean((0 until subjects.length()).mapNotNull{subjects.optJSONObject(it)?.optJSONArray("embedding")})!=null)
    }
    fun complete(projected:JSONObject?,imageAcquired:Boolean,subjectAcquired:Boolean,retained:Boolean):Boolean{
        if(projected==null)return if(retained)imageAcquired&&subjectAcquired else imageAcquired
        return requirements(projected)?.complete(imageAcquired,subjectAcquired)==true
    }
    fun verify(old:JSONObject,proof:String,recovered:JSONObject):JSONObject{
        val source=old.getJSONObject("original").getString("sha256")
        require(recovered.getString("schema")=="nexus.e08-retained-feature-recovery/1"&&
            recovered.getString("priorProof")==proof&&recovered.getString("sourceSha256")==source&&
            recovered.getString("task")==old.getString("task")&&recovered.getString("object")==old.getString("object")&&
            recovered.get("canonicalWrite")==false)
        val a=old.getJSONObject("checkpoint");val b=recovered.getJSONObject("checkpoint")
        require(a.getString("task")==b.getString("task")&&a.getString("checkpoint")==b.getString("checkpoint")&&
            a.getLong("stage")==b.getLong("stage")&&b.getBoolean("recoveredActualBytes")&&!b.getBoolean("newExecution"))
        val features=recovered.getJSONObject("features")
        require(features.has("learningAllowed")&&features.getInt("groupCount")>=0&&features.getJSONArray("subjects").length()<=features.getInt("groupCount"))
        return features
    }
}
