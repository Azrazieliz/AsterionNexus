package com.asterion.nexus

import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

/** Research-only assessment on independent anonymous public *historical*
 * rating cohorts. No demographics, titles, user identities, ratings or
 * model parameters are returned. The five-point public rating scale is
 * mapped to the signed research scale solely for numerical comparison. */
private data class ResearchRating(val user:Int,val work:Int,val score:Int,val whenRated:Long)
private fun orderKey(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
private data class Result(var users:Int=0,var held:Int=0,var neutral:Double=0.0,var native:Double=0.0,var coverage:Int=0,
    var challenger:Double=0.0,var selected:Int=0,var selectedHeld:Int=0,var selectedNeutral:Double=0.0,var selectedError:Double=0.0,var gains:Int=0,var regressions:Int=0)

fun main(args:Array<String>){
    val root=File(args.single())
    val features=File(root,"u.item").readLines(Charsets.ISO_8859_1).associate{r->val x=r.split('|');x[0].toInt() to x.takeLast(19).map(String::toDouble)}
    val ratings=File(root,"u.data").readLines().map{val x=it.split('\t');ResearchRating(x[0].toInt(),x[1].toInt(),50*(x[2].toInt()-3),x[3].toLong())}.groupBy{it.user}
    require(features.size==1682&&ratings.size==943&&ratings.values.sumOf{it.size}==100000)
    val population=ratings.entries.sortedBy{orderKey("independent-user:20270102:"+it.key)}
    for((arm,selected) in listOf("initial" to population.take(180),"disjoint-shrinkage" to population.drop(180).take(180))){
        val result=Result()
        for((_,source) in selected){
            // No timestamp shared between calibration and held. An entire
            // rated work belongs to one chronological split; ties are never
            // broken based on the rating. Reject unavailable study support.
            val byTime=source.groupBy{it.whenRated}.toSortedMap().values.toList();if(byTime.size<3)continue
            val ordered=byTime.flatten();if(ordered.size<20)continue
            val t0=ordered[(ordered.size*0.60).toInt()].whenRated;val t1=ordered[(ordered.size*0.80).toInt()].whenRated
            if(t0>=t1)continue
            val fit=ordered.filter{it.whenRated<t0};val dev=ordered.filter{it.whenRated in t0 until t1};val held=ordered.filter{it.whenRated>=t1}
            if(fit.size<8||dev.size<3||held.size<3)continue
            fun rows(data:List<ResearchRating>)=data.map{NexusObservedPreferenceRegressor.Observation("film:${it.work}","${it.user}:${it.work}",it.score,features.getValue(it.work))}
            // Research-only shrinkage coefficient, learned from the earlier
            // calibration residuals. Weighted median is the exact scalar
            // absolute-loss minimizer. No held rating selects a coefficient.
            val mean=fit.map{it.score}.average();val early=NexusObservedPreferenceRegressor.Model.fit(rows(fit))
            val pairs=dev.map{r->(early?.predict(features.getValue(r.work))?.rating?:mean) to r.score.toDouble()}
            val knots=pairs.mapNotNull{(p,y)->if(abs(p-mean)<1e-10)null else ((y-mean)/(p-mean)).coerceIn(0.0,1.0) to abs(p-mean)}.sortedBy{it.first}
            val sum=knots.sumOf{it.second};var cumulative=0.0
            val alpha=knots.firstOrNull{cumulative+=it.second;cumulative>=sum/2}?.first?:0.0
            val neutralDev=pairs.sumOf{abs(mean-it.second)};val fullDev=pairs.sumOf{abs(it.first-it.second)};val mixedDev=pairs.sumOf{abs(mean+alpha*(it.first-mean)-it.second)}
            val use=arm!="initial"&&knots.size>=5&&knots.size*2>=pairs.size&&mixedDev<0.95*neutralDev&&mixedDev<0.95*fullDev
            val refit=fit+dev;val neutral=refit.map{it.score}.average();val model=NexusObservedPreferenceRegressor.Model.fit(rows(refit))
            var base=0.0;var learned=0.0;var candidate=0.0
            for(item in held){
                val prediction=model?.predict(features.getValue(item.work));val actual=prediction?.rating?:neutral
                if(prediction!=null)result.coverage++
                base+=abs(neutral-item.score);learned+=abs(actual-item.score)
                candidate+=abs((if(use)neutral+alpha*(actual-neutral)else neutral)-item.score)
            }
            result.users++;result.held+=held.size;result.neutral+=base;result.native+=learned;result.challenger+=candidate
            if(use){result.selected++;result.selectedHeld+=held.size;result.selectedNeutral+=base;result.selectedError+=candidate
                if(candidate<base-1e-10)result.gains++ else if(candidate>base+1e-10)result.regressions++}
        }
        println("$arm users=${result.users} held=${result.held} covered=${result.coverage} neutralMAE=${result.neutral/result.held} actualNativeRegressorMAE=${result.native/result.held} researchChallengerMAE=${result.challenger/result.held} selectedUsers=${result.selected} selectedHeld=${result.selectedHeld} selectedNeutralMAE=${if(result.selectedHeld>0)result.selectedNeutral/result.selectedHeld else null} selectedChallengerMAE=${if(result.selectedHeld>0)result.selectedError/result.selectedHeld else null} selectedUserGains=${result.gains} selectedUserRegressions=${result.regressions}")
    }
    println("researchOnly=true noPersonalData=true modelAdmitted=false noPopulationOrDataExport=true noArtistIndependenceClaim=true")
}
