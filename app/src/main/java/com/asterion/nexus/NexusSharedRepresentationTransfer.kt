package com.asterion.nexus

import kotlin.math.*

/** A small target-domain calibration of a genuinely shared, measured native
 * representation. A source medium contributes a learned response function,
 * never an absolute score for another medium. Independent target judgments
 * establish orientation, strength and offset; incompatible or sparse target
 * evidence abstains. A small cross-fit grants further study, never an accepted numerical rating; sealed independent target validation may qualify an ordinary suggestion. */
private typealias SharedObservation = NexusObservedPreferenceRegressor.Observation

internal object NexusSharedRepresentationTransfer {

    data class Prediction(val rating:Double,val confidence:Double,val targetCohorts:Int,
        val sourceCohorts:Int,val error:Double,val neutralError:Double,val targetOnlyError:Double,
        val references:List<String>,val independentlyQualified:Boolean,val sealedCohorts:Int)
    private data class Point(val cohort:String,val feature:Double,val score:Double,val events:List<String>,
        val nativeRows:List<SharedObservation>)
    private data class Calibration(val center:Double,val mean:Double,val slope:Double,val lower:Double,val upper:Double) {
        fun predict(feature:Double):Double? {
            // A learned association in the target medium isn't permission
            // to extrapolate through previously unseen target preferences.
            val margin=(upper-lower)*0.10
            if(!feature.isFinite()||feature<lower-margin||feature>upper+margin)return null
            return (mean+slope*(feature-center)).coerceIn(-100.0,100.0)
        }
    }
    private fun calibration(points:List<Point>,positiveOnly:Boolean=false):Calibration? {
        if(points.size<2)return null
        val x=points.map{it.feature}.average();val y=points.map{it.score}.average()
        val xx=points.sumOf{(it.feature-x).pow(2)}
        if(xx<=1e-10)return null
        val xy=points.sumOf{(it.feature-x)*(it.score-y)}
        // Fixed regularization. Target evidence may establish a reversed
        // response as readily as a positive transfer; no presumed alignment.
        val slope=xy/(xx+25.0)
        if(!slope.isFinite()||positiveOnly&&slope<=0.0)return null
        return Calibration(x,y,slope,points.minOf{it.feature},points.maxOf{it.feature})
    }
    private data class MeasuredResponse(val value:Double,val weight:Double,val references:List<String>)
    private data class Qualified(val source:(List<Double>)->MeasuredResponse?,val calibration:Calibration,
        val target:List<Point>,val error:Double,val neutralError:Double,val targetOnlyError:Double,
        val evaluated:Int,val sourceCohorts:Int,val sealed:Seal?)
    private data class Seal(val groups:Int,val error:Double,val neutral:Double,val incumbent:Double,val signTail:Double)
    private data class Errors(val bridge:Double,val neutral:Double,val targetOnly:Double)
    private fun against(held:Point,others:List<Point>,fit:Calibration,allowOutside:Boolean):Errors?{
        val predicted=if(allowOutside)(fit.mean+fit.slope*(held.feature-fit.center)).coerceIn(-100.0,100.0)
            else fit.predict(held.feature)?:return null
        val neutral=others.map{it.score}.average()
        val incumbent=NexusObservedPreferenceRegressor.Model.fitSmall(others.flatMap{it.nativeRows})
        val predictions=held.nativeRows.map{r->incumbent?.predict(r.values)?.rating}
        val ordinary=if(predictions.all{it!=null})predictions.filterNotNull().average() else neutral
        return Errors(abs(predicted-held.score),abs(neutral-held.score),abs(ordinary-held.score))
    }
    internal fun signTail(wins:Int,losses:Int):Double{
        val total=wins+losses
        if(total==0||wins<=losses)return 1.0
        var mass=0.5.pow(total);var tail=0.0
        for(k in 0..total){
            if(k>=wins)tail+=mass
            if(k<total)mass*=((total-k).toDouble()/(k+1))
        }
        return tail.coerceIn(0.0,1.0)
    }
    /** Predeclared independent target partition; each retained target score
     * is unavailable to the source response and calibration during its
     * sealed evaluation. The sign-tail requirement determines sufficiency
     * from actual improvement, not a hard training population threshold. */
    private fun seal(points:List<Point>,positiveOnly:Boolean=false):Seal?{
        // Partition by the already fitted foreign response, never a target
        // rating. Keep both support boundaries in calibration and seal
        // evenly spread interior cohorts where predictions can be meaningful.
        val ordered=points.sortedWith(compareBy<Point>({it.feature},{it.cohort}))
        val heldCount=max(3,ordered.size/3)
        if(ordered.size-heldCount<3)return null
        val positions=(1..heldCount).map{i->
            (i.toDouble()*(ordered.size-1)/(heldCount+1)).roundToInt().coerceIn(1,ordered.size-2)
        }.toSet()
        if(positions.size!=heldCount)return null
        val held=ordered.filterIndexed{i,_->i in positions}
        val train=ordered.filterIndexed{i,_->i !in positions}
        val fitted=calibration(train,positiveOnly)?:return null
        val errors=held.mapNotNull{against(it,train,fitted,false)}
        // A work outside the qualified target scope is unknown, not a
        // manufactured heldout success.
        if(errors.size*4<held.size*3||errors.isEmpty())return null
        val error=errors.sumOf{it.bridge};val neutral=errors.sumOf{it.neutral};val ordinary=errors.sumOf{it.targetOnly}
        if(neutral<=1e-9||ordinary<=1e-9||error>=0.95*neutral||error>=0.95*ordinary)return null
        fun p(base:(Errors)->Double):Double=signTail(errors.count{it.bridge+1e-8<base(it)},errors.count{it.bridge>base(it)+1e-8})
        val probability=max(p{it.neutral},p{it.targetOnly})
        if(probability>0.125)return null
        return Seal(errors.size,error/errors.size,neutral/errors.size,ordinary/errors.size,probability)
    }
    private fun qualify(target:List<SharedObservation>,source:List<SharedObservation>):Qualified? {
        val targetGroups=target.distinctBy{it.event}.groupBy{it.cohort}
        if(targetGroups.size<3)return null
        val safe=source.filter{it.cohort !in targetGroups.keys}.distinctBy{it.event}
        val sourceCohorts=safe.map{it.cohort}.distinct().size
        if(sourceCohorts<4)return null
        val model=NexusObservedPreferenceRegressor.Model.fitSmall(safe)?:return null
        return qualifyResponse(target,sourceCohorts,false){values->model.predict(values)?.let{
            MeasuredResponse(it.rating,it.weight,it.references)
        }}
    }
    private fun qualifyResponse(target:List<SharedObservation>,sourceCohorts:Int,positiveOnly:Boolean,
        response:(List<Double>)->MeasuredResponse?):Qualified?{
        val targetGroups=target.distinctBy{it.event}.groupBy{it.cohort}
        if(targetGroups.size<3)return null
        val points=targetGroups.mapNotNull{(cohort,rows)->
            val predictions=rows.mapNotNull{row->response(row.values)?.let{it to row}}
            if(predictions.size!=rows.size)return@mapNotNull null
            Point(cohort,predictions.map{it.first.value}.average(),rows.map{it.score.toDouble()}.average(),
                rows.map{it.event},rows)
        }
        if(points.size<3||points.size*4<targetGroups.size*3)return null
        val errors=points.mapNotNull{held->
            val others=points.filter{it.cohort!=held.cohort}
            val fit=calibration(others,positiveOnly)?:return@mapNotNull null
            against(held,others,fit,true)
        }
        val error=errors.sumOf{it.bridge};val neutral=errors.sumOf{it.neutral};val ordinary=errors.sumOf{it.targetOnly}
        if(errors.size<3||errors.size!=points.size||neutral<=1e-9||ordinary<=1e-9||
            error>=0.95*neutral||error>=0.95*ordinary)return null
        val final=calibration(points,positiveOnly)?:return null
        return Qualified(response,final,points,error/errors.size,neutral/errors.size,ordinary/errors.size,errors.size,sourceCohorts,seal(points,positiveOnly))
    }
    private val cache=object:LinkedHashMap<String,Qualified?>(16,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Qualified?>?)=size>32
    }
    private fun certified(target:List<SharedObservation>,source:List<SharedObservation>):Qualified?{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        fun add(text:String){
            val bytes=text.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes)
        }
        for((kind,rows)in listOf("target" to target,"source" to source)){
            add(kind)
            for(row in rows.sortedBy{it.event}){
                add(row.event);add(row.cohort);add(row.score.toString())
                add(row.values.size.toString());row.values.forEach{add(it.toBits().toString())}
            }
        }
        val key=digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
        synchronized(cache){if(cache.containsKey(key))return cache[key]}
        val fit=qualify(target,source)
        synchronized(cache){cache[key]=fit}
        return fit
    }
    private fun certifiedOrdinal(target:List<SharedObservation>,pairs:List<NexusOrdinalNativeResponse.Choice>):Qualified?{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        fun add(text:String){
            val bytes=text.toByteArray(Charsets.UTF_8);digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes)
        }
        add("ordinal-native-response/1")
        for(row in target.sortedBy{it.event}){
            add(row.event);add(row.cohort);add(row.score.toString());add(row.values.size.toString());row.values.forEach{add(it.toBits().toString())}
        }
        add("actual-pairs")
        for(pair in pairs.sortedBy{it.event}){
            add(pair.event);add(pair.preferredCohort);add(pair.otherCohort)
            for(values in listOf(pair.preferred,pair.other)){add(values.size.toString());values.forEach{add(it.toBits().toString())}}
        }
        val key=digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
        synchronized(cache){if(cache.containsKey(key))return cache[key]}
        val fit=NexusOrdinalNativeResponse.Model.fit(pairs,target.map{it.cohort}.toSet())?.let{(model,independent)->
            qualifyResponse(target,independent,true){values->
                model.predict(values)?.let{MeasuredResponse(it.feature,it.weight,it.references)}
            }
        }
        synchronized(cache){cache[key]=fit}
        return fit
    }
    fun admitsStudy(target:List<SharedObservation>,source:List<SharedObservation>):Boolean=certified(target,source)!=null
    fun admitsOrdinalStudy(target:List<SharedObservation>,pairs:List<NexusOrdinalNativeResponse.Choice>)=certifiedOrdinal(target,pairs)!=null
    fun estimateOrdinal(target:List<SharedObservation>,pairs:List<NexusOrdinalNativeResponse.Choice>,query:List<Double>):Prediction?=
        certifiedOrdinal(target,pairs)?.let{prediction(it,query)}
    fun estimate(target:List<SharedObservation>,source:List<SharedObservation>,query:List<Double>):Prediction?=
        certified(target,source)?.let{prediction(it,query)}
    private fun prediction(fit:Qualified,query:List<Double>):Prediction?{
        val descriptor=fit.source(query)?:return null
        val score=fit.calibration.predict(descriptor.value)?:return null
        val seal=fit.sealed
        val confidence=if(seal!=null){
            ((1.0-seal.signTail)*min(1.0,descriptor.weight/4.0)*
                (1.0-seal.error/100.0).coerceIn(0.0,1.0)).coerceIn(0.0,0.99)
        }else (fit.evaluated.toDouble()/(fit.evaluated+8.0)*min(1.0,descriptor.weight/4.0)*
            (1.0-fit.error/100.0).coerceIn(0.0,1.0)).coerceIn(0.0,1.0)
        val closest=fit.target.sortedBy{abs(it.feature-descriptor.value)}.flatMap{it.events.take(1)}
        return Prediction(score,confidence,fit.evaluated,fit.sourceCohorts,seal?.error?:fit.error,
            seal?.neutral?:fit.neutralError,seal?.incumbent?:fit.targetOnlyError,
            (closest.take(12)+descriptor.references).distinct().take(24),seal!=null,seal?.groups?:0)
    }
}
