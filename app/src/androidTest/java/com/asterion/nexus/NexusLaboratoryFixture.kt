package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AcquisitionRecoverySimulation

/** Executes the ordinary voluntary Laboratory evidence routes against
 * disposable independently readable works and the actual owner authority.
 * The application owner's Library and judgements are never opened. */
internal object NexusLaboratoryFixture {
    fun verify(context:Context){
        val c=AcquisitionRecoverySimulation.IsolatedContext(context)
        try{
            val model=NexusPersonalUnderstanding
            val registry=NexusRegistry(c)
            var stamp=System.currentTimeMillis()-10000L
            fun item(name:String,text:String,tone:String,setting:String,score:Int):NexusPersonalUnderstanding.Work{
                val bytes=text.toByteArray(Charsets.UTF_8);val sha=NexusVisualRights.hash(bytes)
                bytes.inputStream().use{registry.ingest(it,name,"text/plain","document","device","fixture:lab:$name",bytes.size.toLong(),sha)}
                val work=NexusPersonalUnderstanding.Work("documents","sha:$sha","sha:$sha",listOf(
                    NexusPersonalUnderstanding.Facet("treatment","prose-tone",tone),
                    NexusPersonalUnderstanding.Facet("observed","situation",setting)))
                model.recordRating(c,work,score,"fixture:lab:rating:$name",++stamp)
                return work
            }
            val a=item("Bright library.txt","The afternoon book room was calm.","clear","library",50)
            val b=item("Dense library.txt","The book room's furniture gave shelter.","dense","library",0)
            val d=item("Bright garden.txt","The flowers were pale in the garden.","clear","garden",-50)
            val e=item("Dense garden.txt","A deep and layered garden waited for rain.","dense","garden",10)
            // Existing agenda preparation, exact current offer, and shared
            // presentation disposition. Skipping adds no evidence event.
            var progressed=true;var iterations=0
            while(progressed&&iterations++<128)progressed=NexusPreferenceCalibrationAgenda.advance(c){false}
            check(!progressed){"Fixture agenda did not converge"}
            val firstQuestion=checkNotNull(NexusLaboratoryEvidence.nextQuestion(c))
            val oldRevision=model.revision(c)
            NexusLaboratoryEvidence.skip(c,firstQuestion)
            check(model.revision(c)==oldRevision)
            val nextQuestion=checkNotNull(NexusLaboratoryEvidence.nextQuestion(c))
            check(firstQuestion.id!=nextQuestion.id)
            check(NexusLaboratoryEvidence.answer(c,nextQuestion,0).receiptConfirmed)
            val statements=model.evidence(c,"documents").getJSONArray("evidence")
            check((0 until statements.length()).map(statements::getJSONObject).any{
                it.optBoolean("active")&&it.optString("kind")=="statement"&&it.getInt("score")==0
            })
            // Direct ordinal + equal supersedes the same exact pair,
            // without turning equal into a neutral rating.
            val left=checkNotNull(NexusLaboratoryEvidence.original(c,a.identity.removePrefix("sha:")))
            val right=checkNotNull(NexusLaboratoryEvidence.original(c,b.identity.removePrefix("sha:")))
            check(NexusLaboratoryEvidence.compatible(left,right))
            NexusLaboratoryEvidence.compare(c,left,right,NexusLaboratoryEvidence.Choice.FIRST)
            check(model.hasActiveExactComparison(c,left.work))
            NexusLaboratoryEvidence.compare(c,left,right,NexusLaboratoryEvidence.Choice.EQUAL)
            check(!model.hasActiveExactComparison(c,left.work))
            val comparisons=model.evidence(c,"documents").getJSONArray("evidence")
            val directional=(0 until comparisons.length()).map(comparisons::getJSONObject).filter{it.optString("kind")=="comparison"}
            val tied=(0 until comparisons.length()).map(comparisons::getJSONObject).single{it.optString("kind")=="comparison-equal"}
            check(directional.isNotEmpty()&&directional.none{it.getBoolean("active")})
            check(tied.getBoolean("active")&&tied.isNull("score")&&tied.getJSONArray("equalPair").length()==2)
            // Exact source feature answer deliberately does not overwrite
            // the overall score. Edit replaces the feature slot, not adds.
            val selected=NexusPersonalUnderstanding.Facet("observed","feature","paragraph rhythm")
            NexusLaboratoryEvidence.feature(c,left,selected,-100,true)
            NexusLaboratoryEvidence.feature(c,left,selected,100,true)
            val evidence=model.evidence(c,"documents").getJSONArray("evidence")
            val features=(0 until evidence.length()).map(evidence::getJSONObject).filter{
                it.optString("kind")=="feature"&&it.optJSONObject("facet")?.optString("value")=="paragraph rhythm"}
            check(features.size==2&&features.single{it.getBoolean("active")}.getInt("score")==100)
            check(model.ownerRating(c,a)==50&&model.ownerRating(c,b)==0&&model.ownerRating(c,d)==-50&&model.ownerRating(c,e)==10)
        }finally{c.dispose()}
    }
}
