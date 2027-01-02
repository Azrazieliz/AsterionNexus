package com.asterion.nexus

/** One bounded exact-original provenance frontier. Historical certified
 * originals remain visible for genuine ratings; absent/unverified originals
 * never receive a fresh forecast merely because a provider once listed them. */
internal object NexusDownloadReviewRows {
    const val INDEX="""CREATE INDEX IF NOT EXISTS objects_source_review ON objects(account,sha) WHERE verified_at>0"""
    const val PAGE="""SELECT o.sha,MAX(CASE WHEN o.valid=1 THEN 1 ELSE 0 END) AS current_valid
        FROM objects o WHERE o.account=? AND o.verified_at>0 AND o.sha>?
        AND EXISTS(SELECT 1 FROM bindings b WHERE b.object_id=o.id AND b.verified_at>0)
        GROUP BY o.sha ORDER BY o.sha LIMIT ?"""
    /** Exact streaming cohort totals. Personal evidence supersedes
     * suggested ratings within the same genuine work group. */
    class Cohort {
        private var personalSum=0L
        private var personalCount=0L
        private val personalEvidence=linkedSetOf<String>()
        private var suggestedSum=0L
        private var suggestedCount=0L
        private val suggestedEvidence=linkedSetOf<String>()
        fun add(score:Int,personal:Boolean,evidence:List<String>){
            require(score in -100..100)
            if(personal){
                personalSum=Math.addExact(personalSum,score.toLong())
                personalCount=Math.addExact(personalCount,1L);personalEvidence.addAll(evidence)
            }else{
                suggestedSum=Math.addExact(suggestedSum,score.toLong())
                suggestedCount=Math.addExact(suggestedCount,1L);suggestedEvidence.addAll(evidence)
            }
        }
        val personal get()=personalCount>0
        val mean get()=if(personal)personalSum.toDouble()/personalCount else suggestedSum.toDouble()/suggestedCount
        val evidence:Set<String> get()=if(personal)personalEvidence else suggestedEvidence
    }
}
