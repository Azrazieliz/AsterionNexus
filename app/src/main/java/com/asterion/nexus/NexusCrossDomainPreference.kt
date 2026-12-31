package com.asterion.nexus

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A transferable response is evidence only when the same exact native
 * representation predicts appreciation in whole domains it has never
 * trained on. Neither a source-domain mean nor a shared tag is a rating.
 * A fixed nonlinear response model is tested with domain-disjoint folds,
 * removing cross-domain work cohorts before fitting. Every retained number
 * is derived from actual, signed owner judgments.
 */
internal object NexusCrossDomainPreference {
    data class Row(val domain:String,val cohort:String,val event:String,val score:Int,val values:List<Double>)
    data class Result(val rating:Double,val confidence:Double,val support:Int,val references:List<String>)
    private data class Error(val learned:Double,val intercept:Double,val neutral:Double)
    internal class Qualified internal constructor(
        private val model:NexusObservedPreferenceRegressor.Model,
        private val donors:List<NexusObservedPreferenceRegressor.Model>,
        val domains:List<String>,val testedCohorts:Int,val error:Double
    ) {
        fun predict(values:List<Double>):Result? {
            val p=model.predict(values)?:return null
            val opinions=donors.mapNotNull{it.predict(values)}
            // No extrapolation merely because one source domain has broad
            // coverage. A query must be supported by more than one domain,
            // with independently fitted responses consistent at this point.
            if(opinions.size<2)return null
            val spread=opinions.maxOf{it.rating}-opinions.minOf{it.rating}
            if(spread>max(12.0,2.0*error))return null
            if(opinions.any{abs(it.rating-p.rating)>max(12.0,2.0*error)})return null
            val confidence=(min(1.0,p.weight/4.0)*min(1.0,testedCohorts/8.0)*
                (1.0-error/100.0).coerceIn(0.0,1.0)*(1.0-spread/100.0)).coerceIn(0.0,0.85)
            return Result(p.rating,confidence,p.support,p.references)
        }
    }
    private fun observation(r:Row)=NexusObservedPreferenceRegressor.Observation(r.cohort,r.event,r.score,r.values)
    private fun model(rows:List<Row>)=NexusObservedPreferenceRegressor.Model.fitSmall(rows.map(::observation))
    fun qualify(rows:List<Row>):Qualified? {
        // A work seen as e.g. artwork and video is not two independent
        // domains' evidence. Conflicted identity is removed from all folds.
        val duplicates=rows.groupBy{it.cohort}.filterValues{r->r.map{it.domain}.distinct().size>1}.keys
        val unique=rows.filter{it.cohort !in duplicates}.distinctBy{it.event}
        val groups=unique.groupBy{it.domain}.filterValues{g->g.map{it.cohort}.distinct().size>=3}.toSortedMap()
        if(groups.size<2)return null
        val pairs=mutableListOf<Error>()
        val donors=mutableListOf<NexusObservedPreferenceRegressor.Model>()
        for((domain,held) in groups) {
            val training=groups.filterKeys{it!=domain}.values.flatten()
            val fit=model(training)?:return null
            val own=model(held)?:return null
            donors+=own
            val baseline=training.groupBy{it.cohort}.values.map{r->r.map{it.score}.average()}.average()
            val byCohort=held.groupBy{it.cohort}
            val tested=byCohort.values.mapNotNull{items->
                val errors=items.mapNotNull{r->fit.predict(r.values)?.let{
                    Error(abs(it.rating-r.score),abs(baseline-r.score),abs(r.score.toDouble()))}}
                if(errors.isEmpty())null else Error(errors.map{it.learned}.average(),errors.map{it.intercept}.average(),errors.map{it.neutral}.average())
            }
            // Each entire donor domain must demonstrate a transfer gain;
            // otherwise averaging over a large easier domain hides conflict.
            if(tested.size<2||tested.size*2<byCohort.size||
                tested.sumOf{it.learned}>=0.95*tested.sumOf{it.intercept}||
                tested.sumOf{it.learned}>=0.95*tested.sumOf{it.neutral})return null
            pairs+=tested
        }
        // Independent paired outcomes, not a numerically improved average
        // driven by one unusual point. The fixed learner has no selection
        // pass looking through the held domain's outcomes for a better fit.
        val wins=pairs.count{it.learned+1e-8<it.intercept&&it.learned+1e-8<it.neutral}
        if(pairs.size<6||wins*3<pairs.size*2)return null
        val final=model(groups.values.flatten())?:return null
        return Qualified(final,donors,groups.keys.toList(),pairs.size,pairs.map{it.learned}.average())
    }
}
