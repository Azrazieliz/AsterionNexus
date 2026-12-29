package com.asterion.nexus

import java.security.MessageDigest
import kotlin.math.*

/** A deliberate owner-confirmed consumption purpose is a qualitative fact,
 * never an absolute appreciation score. Only actual later owner ratings of
 * exact independent originals can qualify a small adjustment to an already
 * qualified numerical forecast. */
internal object NexusConsumptionPreference {
    const val APPRECIATION="personal-appreciation"
    val actions=setOf("read","replay","return","choose","finish")
    val purposes=setOf(APPRECIATION,"inspection","translation","reference","work-task","other")
    data class Report(val event:String,val purpose:String,val scope:Map<String,String>,val stamp:Long)
    data class Trial(val cohort:String,val report:String,val feedback:String,val family:String,val confidence:Double,val prediction:Int,val actual:Int)
    data class Fit(val offset:Double,val cohorts:Int,val references:List<String>)
    private fun applies(scope:Map<String,String>,context:Map<String,String>)=scope.all{context[it.key]==it.value}
    fun appreciation(history:List<Report>,context:Map<String,String>):Report? {
        val applicable=history.filter{applies(it.scope,context)}
        val maximal=applicable.filter{a->applicable.none{b->b.scope.size>a.scope.size&&applies(a.scope,b.scope)}}
        // Conflicting/incomparable purposes are not a positive observation.
        if(maximal.isEmpty()||maximal.any{it.purpose!=APPRECIATION})return null
        return maximal.maxWithOrNull(compareBy({it.scope.size},{it.stamp}))
    }
    private fun band(c:Double)=when{c<0.5->0;c<0.7->1;else->2}
    private fun hash(id:String)=MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun chance(wins:Int,tested:Int):Double {
        if(tested==0)return 1.0
        var p=0.5.pow(tested);var sum=0.0
        for(i in 0..tested){if(i>=wins)sum+=p;if(i<tested)p*=((tested-i).toDouble()/(i+1))}
        return sum.coerceIn(0.0,1.0)
    }
    fun fit(rows:List<Trial>,family:String,confidence:Double):Fit? {
        val groups=rows.filter{it.family==family&&it.confidence.isFinite()&&band(it.confidence)==band(confidence)&&
            it.actual in -100..100&&it.prediction in -100..100}.distinctBy{it.feedback}.groupBy{it.cohort}.toSortedMap()
        val ordered=groups.keys.sortedBy(::hash)
        val held=ordered.filterIndexed{i,_->i%3==0}.toSet()
        val calibration=groups.filterKeys{it !in held}.values
        if(calibration.isEmpty()||held.isEmpty())return null
        // Deliberately weak, shrunk adjustment; neither the report nor its
        // repetition receives a manufactured numerical label.
        val offset=(calibration.map{items->items.map{(it.actual-it.prediction).toDouble()}.average()}.average()*0.25).coerceIn(0.0,8.0)
        if(offset<1.0)return null
        val errors=held.map{cohort->val items=groups.getValue(cohort)
            items.map{abs(it.actual-it.prediction).toDouble()}.average() to
                items.map{abs(it.actual-(it.prediction+offset).roundToInt().coerceIn(-100,100)).toDouble()}.average()
        }
        val nonTies=errors.filter{abs(it.first-it.second)>1e-8};val wins=nonTies.count{it.second<it.first}
        if(nonTies.size*2<held.size||chance(wins,nonTies.size)>0.05||errors.sumOf{it.second}>=0.95*errors.sumOf{it.first})return null
        return Fit(offset,groups.size,groups.values.map{it.first().report+"\u001f"+it.first().feedback}.take(12).flatMap{it.split("\u001f")})
    }
}
