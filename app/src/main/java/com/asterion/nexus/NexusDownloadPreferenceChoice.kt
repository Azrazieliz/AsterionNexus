package com.asterion.nexus

/** Personal appreciation is not acquisition authority. Each module makes
 * its own discretionary decision using confirmed or uncertain estimates;
 * explicit objectives, exhaustive intake and mandatory content are handled
 * independently by the ordinary acquisition rules. */
internal object NexusDownloadPreferenceChoice {
    data class Value(val rating:Int,val confidence:Double,val confirmed:Boolean=false){
        init {require(rating in -100..100 && confidence.isFinite()&&confidence in 0.0..1.0)}
    }
    data class Opportunity(val value:Value?,val memberBytes:Long?,val typicalBytes:Long?,val followedArtist:Boolean=false)
    enum class Result { ACQUIRE, EXPLORE, DEFER }
    fun evaluate(o:Opportunity):Result{
        val value=o.value?:return Result.EXPLORE
        if(value.confirmed&&value.rating<0)return Result.DEFER
        val confidence=if(value.confirmed)1.0 else value.confidence
        val benefit=value.rating*confidence
        if(benefit<=0.0)return if(confidence<0.5&&!value.confirmed)Result.EXPLORE else Result.DEFER
        // Unknown transfer cost contributes uncertainty, never a false
        // zero-cost acquisition. Relative cost adjusts opportunity cost;
        // it does not permanently cap allowed original size.
        val ordinary=o.typicalBytes?.takeIf{it>0}
        val relative=if(ordinary!=null&&o.memberBytes!=null&&o.memberBytes>0)
            o.memberBytes.toDouble()/ordinary.toDouble() else null
        val effort=relative?.let{3.0*kotlin.math.ln(1.0+it)}?:5.0
        val uncertainty=(1.0-confidence)*12.0
        val follow=if(o.followedArtist&&benefit>0.0)2.0 else 0.0
        return when {
            benefit+follow>effort+uncertainty->Result.ACQUIRE
            confidence<0.7->Result.EXPLORE
            else->Result.DEFER
        }
    }
    /** A discretionary exploration opportunity is not an estimated owner
     * rating. Compare actual relative original cost with the uncertainty and
     * known evidence; a low-confidence prediction is not an exclusion. The
     * agent must choose an exact work independently before any transfer.
     * Missing cost, a genuine owner judgement or established confident
     * dislike does not authorize exploratory acquisition. */
    fun explorationValue(o:Opportunity,unfamiliar:Boolean,contrast:NexusPreferenceExplorationEvidence.Contrast?=null,
        history:NexusPreferenceExplorationEvidence.History?=null):Double?{
        val meaningfulCombination=contrast?.let{it.presentTargetCohorts<2&&it.magnitude>0.0&&it.references.isNotEmpty()}==true
        if((!unfamiliar&&!meaningfulCombination)||evaluate(o)!=Result.EXPLORE||o.value?.confirmed==true)return null
        val cost=o.memberBytes?.takeIf{it>0}?:return null
        val typical=o.typicalBytes?.takeIf{it>0}?:return null
        val relative=cost.toDouble()/typical.toDouble()
        if(!relative.isFinite()||relative<=0)return null
        val confidence=o.value?.confidence?:0.0
        val benefit=o.value?.let{it.rating*confidence}?:0.0
        // The second term is value of an unfamiliar, low-evidence
        // opportunity, not a fictional positive score. Cost is relative to
        // verified ordinary originals, never a permanent file-size ceiling.
        val opportunity=benefit+12.0*(1.0-confidence)-3.0*kotlin.math.ln(1.0+relative)-3.0*relative
        if(!opportunity.isFinite()||opportunity<=0.0)return null
        // The original cost-aware gate still governs. Favor an untested
        // measured combination over equally unfamiliar generic catalogue
        // options. Historical surprise can strengthen an evidence-sensitive
        // choice, not create a predicted rating, permit a costly transfer or
        // substitute for an informative comparison.
        val information=contrast?.let{8.0*(it.magnitude/200.0).coerceIn(0.0,1.0)*(1.0-confidence)}?:0.0
        val historical=history?.conservativeSurprise?.coerceIn(0.0,1.0)?:0.0
        return opportunity+information*(1.0+historical)
    }
    /** Catalogue exploration is a decision about where to investigate
     * next, not an appreciation prediction or a download authorization.
     * Actual search outcomes can adjust investigation priorities without
     * ever becoming owner ratings. An untried direction has uncertainty;
     * repeated unproductive directions lose that advantage. */
    data class DiscoveryHistory(val pages:Long,val productiveMass:Double){
        init{require(pages>=0&&productiveMass.isFinite()&&productiveMass>=0.0&&productiveMass<=pages.toDouble())}
        fun observed(distinct:Int,promising:Int):DiscoveryHistory{
            require(distinct>=0&&promising in 0..distinct)
            val actual=if(distinct==0)0.0 else promising.toDouble()/distinct
            return DiscoveryHistory(Math.addExact(pages,1L),productiveMass+actual)
        }
    }
    data class Direction(val key:String,val signal:Double,val history:DiscoveryHistory){
        init{require(key.isNotBlank()&&signal.isFinite()&&signal in 0.0..1.0)}
    }
    fun discoveryValue(direction:Direction,modulePages:Long):Double{
        require(modulePages>=0)
        val observations=direction.history.pages.toDouble()
        val expected=(direction.history.productiveMass+1.0)/(observations+2.0)
        // Bounded uncertainty is computed from actual observations, not
        // a fixed one-in-N turn or a permanent exploration quota.
        val uncertainty=kotlin.math.sqrt(kotlin.math.ln(2.0+modulePages)/(1.0+observations)).coerceAtMost(1.0)
        return direction.signal*expected+uncertainty*(1.0-expected)
    }
    fun chooseDirection(directions:List<Direction>,modulePages:Long):Direction?=
        directions.maxWithOrNull(compareBy<Direction>{discoveryValue(it,modulePages)}.thenByDescending{it.key})

    fun establishedTopic(strength:Double,confidence:Double,support:Int,contradiction:Int):Boolean=
        strength.isFinite()&&confidence.isFinite()&&confidence>=0.65&&kotlin.math.abs(strength)>=0.25&&support>=3&&support>contradiction
    /** The exploration rule is subordinate to the receiving module. No
     * preference exploration can override exhaustive coverage, choose a
     * new game, select torrents, or collect an entire audio album. */
    fun moduleCanExplore(module:String,kind:String,members:Int,customPolicy:String?=null):Boolean=when(module){
        "Porn","Hentai","Books","3D Assets"->true
        "Audio"->!kind.equals("audiobook",true)&&members==1
        "Artworks","Cosplays","Games","Torrents","Unassigned"->false
        else->customPolicy in setOf("preference","storage-aware")
    }
    /** A project-specific requirement must actually exist even for an
     * unrated candidate; no speculative transfer is created by a taste
     * query, an estimate, or a putative future use. Independent obligations
     * are evaluated elsewhere and do not need a reference exception. */
    data class ReferenceNeed(val project:String,val revision:String,val detail:String,val exactWork:String,
                             val active:Boolean,val required:Boolean,val ownedAlternative:Boolean)
    fun projectNeedsOriginal(need:ReferenceNeed):Boolean=
        listOf(need.project,need.revision,need.detail,need.exactWork).all{it.isNotBlank()}&&
            need.active&&need.required&&!need.ownedAlternative
}
