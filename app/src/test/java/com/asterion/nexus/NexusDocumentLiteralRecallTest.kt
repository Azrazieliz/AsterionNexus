package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDocumentLiteralRecallTest {
    private fun anchor(section:Int,text:String,coverage:String="native_text")=NexusDocumentComprehensionCore.Anchor(section,"Page $section",text,0,text.codePointCount(0,text.length).toLong(),coverage)
    @Test fun exactSourceContextRetrievalWorksWithoutSemanticClaimOrNativeEdition(){
        val a=anchor(1,"The warden signed the register at dawn. The warden inspected the harbor near midnight.")
        val b=anchor(2,"The keeper signed the register under the lantern. The keeper inspected the harbor after sunrise.")
        val c=anchor(3,"Keeper promised to return before winter.")
        val excluded=anchor(4,"Keeper promised to abandon the lighthouse.","ocr_unvalidated")
        val recall=NexusDocumentLiteralRecall("warden",1_000_000L)
        for(x in listOf(a,b,c,excluded))recall.accept(NexusDocumentComprehensionCore.Evidence(x,null))
        val result=recall.finish()
        assertTrue(result.ranks.getValue(c)>0)
        assertFalse(result.ranks.containsKey(excluded))
        assertEquals(listOf(a,b,c).sumOf{it.endCodePoint()},result.eligiblePoints)
        assertEquals(result.eligiblePoints,result.retainedPoints)
    }
    @Test fun progressiveDocumentResponseCitesLearnedLocalPassageSeparatelyFromNativeClaims(){
        val a=anchor(1,"The warden signed the register at dawn. The warden inspected the harbor near midnight.")
        val b=anchor(2,"The keeper signed the register under the lantern. The keeper inspected the harbor after sunrise.")
        val c=anchor(3,"Keeper promised to return before winter.")
        val answer=NexusDocumentComprehensionCore.analyzeProgressively({receiver->
            listOf(a,b,c).forEach{receiver.accept(NexusDocumentComprehensionCore.Evidence(it,null))}
        },"What did the warden promise?",null,NexusDocumentComprehensionCore.Detail.DETAILED,4_000_000L,{question,source,receiver->
            val study=NexusDocumentLiteralRecall(question,1_000_000L)
            source.scan{item->receiver.accept(item);study.accept(item)}
            val learned=study.finish()
            NexusDocumentComprehensionCore.ContextEvidence.empty().withLocal(learned.ranks,
                NexusDocumentComprehensionCore.LocalCoverage(learned.eligiblePoints,learned.retainedPoints,learned.limitation))
        },{})
        assertTrue(answer.text(),answer.text().contains("not an asserted answer or acquired semantic reading"))
        assertTrue(answer.text(),answer.text().contains("Keeper promised to return before winter."))
        assertTrue(answer.citations().contains(c))
        assertTrue(answer.method().contains("source-local distributional retrieval"))
        assertFalse(answer.method().contains("acquired E07"))
    }
    @Test fun pervasiveAlternativeCannotOutrankMoreDistinctContextualWitness(){
        val literal=listOf("The warden signed the register at dawn. The warden inspected the harbor near midnight.",
            "The steward signed the register at sunrise. The steward inspected the harbor before noon.",
            "Steward promised to return before winter.")+
            List(70){"The keeper signed the register at dusk. The keeper inspected the harbor after midnight. Keeper promised to return in autumn."}
        val all=literal.mapIndexed{i,text->anchor(i,text)}
        val study=NexusDocumentLiteralRecall("warden",2_000_000L)
        all.forEach{study.accept(NexusDocumentComprehensionCore.Evidence(it,null))}
        val result=study.finish()
        val rare=result.ranks.getValue(all[2]);val pervasive=result.ranks[all.last()]?:0.0
        assertTrue("Distinct $rare versus pervasive $pervasive",rare>pervasive)
        // Historical manuscript distribution, which does not request the
        // document-specific policy, still retrieves the frequent alternative.
        val previous=NexusWritingContextualRecall.evidence("warden",all.asSequence().mapIndexed{i,a->NexusWritingContextualRecall.Source(i,a.source())},2_000_000L)
        assertTrue(previous.getValue(all.lastIndex).getValue("warden")>0)
    }
    @Test fun ubiquitousQuestionTermDoesNotOverrideDistinctSourceQueryEvidence(){
        val texts=listOf("The warden signed the register at dawn. The warden inspected the harbor near midnight.",
            "The steward signed the register at sunrise. The steward inspected the harbor before noon.",
            "Steward promised to return before winter.")+
            List(70){"Every keeper sorted apples. Every keeper picked fruit. The keeper stored the basket."}
        val source=texts.mapIndexed{i,text->anchor(i,"Every $text")}
        val plain=NexusDocumentLiteralRecall("warden",2_000_000L)
        val withCommon=NexusDocumentLiteralRecall("Every warden",2_000_000L)
        source.forEach{val row=NexusDocumentComprehensionCore.Evidence(it,null);plain.accept(row);withCommon.accept(row)}
        // Every occurs in every source unit. It contains no discriminatory
        // evidence in this document, regardless of its language or spelling.
        assertEquals(plain.finish().ranks,withCommon.finish().ranks)
        assertTrue(withCommon.finish().ranks.getValue(source[2])>0.0)
    }
    @Test fun sourceBeyondGrantIsScannedButNotMisrepresentedAsCompleteLocalLearning(){
        val recall=NexusDocumentLiteralRecall("warden",4096L)
        val originals=(1..128).map{anchor(it,"The warden signed the register at dawn.")}
        originals.forEach{recall.accept(NexusDocumentComprehensionCore.Evidence(it,null))}
        val result=recall.finish()
        assertTrue(result.ranks.isEmpty());assertEquals(0L,result.retainedPoints)
        assertEquals(originals.sumOf{it.endCodePoint()},result.eligiblePoints)
        assertTrue(result.limitation.contains("workspace unavailable"))
    }
}
