package com.asterion.nexus

/** Ephemeral document-specific distributional retrieval. The original source
 * is the entire observation; no question answer, predicted label, or native
 * model output becomes an example. Retain exact source anchors, not inferred
 * identities. If the selected extent cannot fit the real grant, abstain here
 * without interrupting the ordinary full-document projection. */
internal class NexusDocumentLiteralRecall(private val question:String, private val memory:Long) {
    data class Result(val ranks:Map<NexusDocumentComprehensionCore.Anchor,Double>,
                      val eligiblePoints:Long,val retainedPoints:Long,val limitation:String)
    private val anchors=ArrayList<NexusDocumentComprehensionCore.Anchor>()
    private var bytes=0L
    private var selected=0L
    private var retained=0L
    private var deferred=false
    fun accept(evidence:NexusDocumentComprehensionCore.Evidence){
        val a=evidence.anchor()
        if(question.isBlank()||evidence.cell()!=null||a.source().isBlank()||a.coverage() !in setOf("native_text","certified_rendered_text"))return
        val points=a.endCodePoint()-a.startCodePoint()
        selected=Math.addExact(selected,points)
        if(deferred)return
        val cost=512L+2L*(a.source().length.toLong()+a.title().length+a.coverage().length)
        if(cost>memory.coerceAtLeast(0L)/4-bytes){
            // Do not present an arbitrary prefix as the entire local corpus.
            anchors.clear();bytes=0;retained=0;deferred=true;return
        }
        anchors.add(a);bytes=Math.addExact(bytes,cost);retained=Math.addExact(retained,points)
    }
    fun finish(checkCancellation:()->Unit={}):Result {
        checkCancellation()
        if(deferred)return Result(emptyMap(),selected,0,"Exact local source workspace unavailable for the selected extent")
        if(anchors.isEmpty())return Result(emptyMap(),selected,retained,"")
        val local=NexusWritingContextualRecall.evidence(question,anchors.asSequence().mapIndexed{i,a->
            NexusWritingContextualRecall.Source(i,a.source())
        },(memory-bytes).coerceAtLeast(0L),documentSpecificity=true,checkCancellation=checkCancellation)
        val ranks=linkedMapOf<NexusDocumentComprehensionCore.Anchor,Double>()
        for((i,terms) in local){checkCancellation();val score=terms.values.maxOrNull()?:continue
            if(score.isFinite()&&score>0.0)ranks[anchors[i]]=score.coerceAtMost(1.0)}
        return Result(ranks,selected,retained,if(ranks.isEmpty())"No source-local contextual match established within the current grant" else "")
    }
}
