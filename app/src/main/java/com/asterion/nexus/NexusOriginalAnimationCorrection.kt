package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Reuse the ordinary targeted Director revision for an autonomous camera
 * that actually projected outside its generated scene. No authored owner
 * camera / explicit original references are altered. Exact protected shots,
 * timing, sound and causal source-plane dependencies must remain unchanged;
 * only a measured camera coverage or exact incoming causal-edge repair may
 * replace the working result. */
internal object NexusOriginalAnimationCorrection {
    private val p=NexusCorpusProtocol
    internal fun alternative(shot:E04Shot):E04Shot?{
        if(shot.surface!=null||shot.focus!=null||shot.keyIn!=null||shot.keyOut!=null||shot.writing!=null||shot.layers.isNotEmpty()||
            shot.drawings.isNotEmpty()||shot.originalKeys.isNotEmpty()||shot.transport!=null)return null
        fun adjust(camera:List<Double>)=camera.mapIndexed{i,value->
            // Preserve optical distance and focal angle. Reduce only the
            // translation/rotation excursion into uncovered scene space.
            if(i in setOf(0,1,3,4,5))value/2.0 else value
        }
        val next=shot.copy(from=adjust(shot.from),to=adjust(shot.to),cameraKeys=shot.cameraKeys.map{it.copy(pose=adjust(it.pose))})
        return next.takeUnless{it==shot}
    }
    private fun evidence(result:NexusAnimationResult):List<JSONObject>{
        val rows=result.record.getJSONArray("shotEvidence")
        require(rows.length()==result.take.shots.size)
        return List(rows.length()){i->
            rows.getJSONObject(i).also{row->require(row.getString("id")==result.take.shots[i].id&&
                row.getInt("frames")==result.take.shots[i].frames&&row.getLong("coverageGaps")>=0&&p.sha.matches(row.getString("rgbaSha256")))}
        }
    }
    internal fun improves(before:NexusAnimationResult,after:NexusAnimationResult,index:Int):Boolean{
        val a=evidence(before);val b=evidence(after)
        if(a.size!=b.size||index !in a.indices||!before.record.getBoolean("exactTiming")||!after.record.getBoolean("exactTiming"))return false
        if(after.take.fps!=before.take.fps||after.take.check()!=before.take.check())return false
        return a.indices.all{i->if(i==index)b[i].getLong("coverageGaps")<a[i].getLong("coverageGaps") else
            a[i].getString("rgbaSha256")==b[i].getString("rgbaSha256")&&a[i].getLong("coverageGaps")==b[i].getLong("coverageGaps")}
    }
    private fun compare(before:NexusAnimationResult,after:NexusAnimationResult,index:Int,reason:String):JSONObject{
        evidence(before);evidence(after)
        after.take.checkTarget(before.take)
        require(after.take.reviseOnly==before.take.shots[index].id)
        return NexusAnimationCausalRepair.compare(before.record,after.record,index,before.take.studioPlateContinuations.toSet(),
            before.take.cues.isNotEmpty(),reason)
    }
    fun correct(c:Context,pin:NexusPrivateReviewSource.Binding,primary:NexusAnimationResult,request:JSONObject,initiative:String,
                history:JSONArray,signal:CancellationSignal,checkpoint:()->Unit):NexusAnimationResult {
        var best=primary
        val tried=mutableSetOf<Pair<String,String>>()
        val base=NexusAnimationTakes.base(c,pin)
        fun exact(){
            NexusOriginalInitiative.checkInitiative(c,initiative,signal)
            require(NexusControlAssetWork.general(c,"E04")==pin)
            val rows=request.getJSONArray("knowledge")
            val shas=(0 until rows.length()).map{i->
                val ref=rows.getJSONObject(i);val pin= NexusPrivateReviewSource.parse(c,Uri.parse(ref.getString("uri")))
                val row=NexusKnowledgeFiles.metadata(c,pin)
                require(row.getString("manifestChunk")==ref.getString("manifest")&&NexusKnowledgeFiles.binding(row)==pin)
                NexusKnowledgeFiles.requireStudySelection(c,row);pin.sha
            }
            require(shas==primary.take.knowledge)
        }
        for(i in 0 until history.length()){
            val prior=history.getJSONObject(i)
            require(prior.getString("parent")==best.saved.sha)
            val shot=prior.getString("shot");val index=best.take.shots.indexOfFirst{it.id==shot};require(index>=0)
            val reason=prior.optString("reason","coverage")
            tried.add(shot to reason)
            if(prior.getBoolean("improved")){
                val restored=NexusIntegratedResults.sequence(c,pin,prior.getString("candidatePlan"))
                require(restored.saved.sha==prior.getString("candidateSha"))
                NexusIntegratedResults.verify(restored.file,restored.saved,signal)
                if(prior.optString("protocol")==NexusAnimationCausalRepair.SCHEMA){
                    val comparison=compare(best,restored,index,reason)
                    require(comparison.getBoolean("selected")&&p.same(comparison,prior.getJSONObject("comparison")))
                    if(restored.take.cues.isNotEmpty()){
                        NexusAnimationMovie.verified(base,best,signal)
                        NexusAnimationMovie.verified(base,restored,signal)
                    }
                }else require(improves(best,restored,index)) // reopen the historical exact contract
                best=restored
            }
        }
        // A targeted Director revision cannot currently re-render a
        // high-resolution temporal lattice, an authored-screen motion or a
        // closed loop; these remain exact working originals.
        if(best.take.studioLoop||best.take.studioAuthoredMotion||best.record.has("nativeLayout")||best.take.studioRigTimeline)return best
        if(best.take.cues.isNotEmpty())NexusAnimationMovie.verified(base,best,signal)
        val continuation=best.take.studioPlateContinuations.toSet()
        for(i in best.take.shots.indices){
            signal.throwIfCanceled()
            // Repair an observed broken incoming causal edge even when every
            // projected pixel was previously covered. Replay the exact
            // shot with the actual retained predecessor, not a new prompt.
            // If that replay would invalidate a protected outgoing edge,
            // leave the usable predecessor untouched.
            for(reason in listOf("causal-edge","coverage")){
                val oldShot=best.take.shots[i]
                if(oldShot.id to reason in tried)continue
                val rows=evidence(best);val before=rows[i];val missing=before.getLong("coverageGaps")
                val edge=if(i>0&&oldShot.id in continuation&&oldShot.surface==null&&best.take.shots[i-1].surface==null&&
                    oldShot.originalKeys.isEmpty()&&oldShot.keyIn==null)NexusAnimationCausalRepair.edge(rows[i-1],before)
                    else NexusAnimationCausalRepair.Edge.UNMEASURED
                val nextShot=when(reason){
                    "causal-edge"->if(edge.defect)oldShot else continue
                    else->if(missing>0)alternative(oldShot)?:continue else continue
                }
                exact()
                val priorPlan=p.digest(best.take.json())
                val revised=best.take.copy(parent=priorPlan,reviseOnly=oldShot.id,repair=null,
                    shots=best.take.shots.map{if(it.id==oldShot.id)nextShot else it})
                revised.checkTarget(best.take)
                val key=NexusAnimationTakes.save(base,revised)
                require(key==p.digest(revised.json()))
                val entry=JSONObject().put("protocol",NexusAnimationCausalRepair.SCHEMA).put("reason",reason)
                    .put("parent",best.saved.sha).put("shot",oldShot.id).put("candidatePlan",key)
                    .put("incomingEdgeBefore",edge.name).put("coverageGapsBefore",missing).put("improved",false).put("independentQualityAccepted",false)
                var replacement:NexusAnimationResult?=null
                try{
                    if(!NexusAnimationTakes.published(base,key)){
                        val observed=NexusAnimationSequence.run(c,pin,revised,signal,consent=NexusDirectorReview.gate(pin,revised),
                            ordinaryCurrent=::exact,report={})
                        require(observed==key)
                    }
                    val candidate=NexusIntegratedResults.sequence(c,pin,key)
                    require(candidate.take==revised)
                    NexusIntegratedResults.verify(candidate.file,candidate.saved,signal)
                    if(candidate.take.cues.isNotEmpty())NexusAnimationMovie.verified(base,candidate,signal)
                    val comparison=compare(best,candidate,i,reason)
                    val gain=comparison.getBoolean("selected")
                    entry.put("candidateSha",candidate.saved.sha).put("coverageGapsAfter",evidence(candidate)[i].getLong("coverageGaps"))
                        .put("comparison",comparison).put("improved",gain)
                    if(gain)replacement=candidate
                }catch(e:android.os.OperationCanceledException){throw e}
                catch(e:Exception){
                    if(signal.isCanceled||NexusResidentBudget.retryablePressure(e))throw e
                    entry.put("failureType",e.javaClass.simpleName).put("improved",false)
                }
                history.put(entry);checkpoint();tried.add(oldShot.id to reason)
                replacement?.let{best=it}
            }
        }
        return best
    }
}
