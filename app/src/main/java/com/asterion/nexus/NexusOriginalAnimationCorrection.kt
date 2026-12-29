package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Reuse the ordinary targeted Director revision for an autonomous camera
 * that actually projected outside its generated scene. No authored owner
 * camera / explicit original references are altered. Exact protected shots,
 * timing and dependencies must remain unchanged; only measured projection
 * coverage improvement may replace the working result. */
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
    fun correct(c:Context,pin:NexusPrivateReviewSource.Binding,primary:NexusAnimationResult,request:JSONObject,initiative:String,
                history:JSONArray,signal:CancellationSignal,checkpoint:()->Unit):NexusAnimationResult {
        var best=primary
        val tried=mutableSetOf<String>()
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
            tried.add(shot)
            if(prior.getBoolean("improved")){
                val restored=NexusIntegratedResults.sequence(c,pin,prior.getString("candidatePlan"))
                require(restored.saved.sha==prior.getString("candidateSha")&&improves(best,restored,index))
                NexusIntegratedResults.verify(restored.file,restored.saved,signal)
                best=restored
            }
        }
        if(best.take.studioLoop||best.take.studioAuthoredMotion)return best
        // Breaks in a causal source-plane/appearance handoff need a broader
        // independently observable correction path; don't edit them here.
        val continuation=best.take.studioPlateContinuations.toSet()
        for(i in best.take.shots.indices){
            signal.throwIfCanceled()
            val oldShot=best.take.shots[i]
            if(oldShot.id in tried||oldShot.id in continuation||best.take.shots.getOrNull(i+1)?.id in continuation)continue
            val before=evidence(best)[i];val missing=before.getLong("coverageGaps")
            if(missing==0L)continue
            val nextShot=alternative(oldShot)?:continue
            exact()
            val priorPlan=p.digest(best.take.json())
            val revised=best.take.copy(parent=priorPlan,reviseOnly=oldShot.id,repair=null,
                shots=best.take.shots.map{if(it.id==oldShot.id)nextShot else it})
            revised.checkTarget(best.take)
            val key=NexusAnimationTakes.save(base,revised)
            require(key==p.digest(revised.json()))
            val entry=JSONObject().put("parent",best.saved.sha).put("shot",oldShot.id).put("candidatePlan",key)
                .put("coverageGapsBefore",missing).put("improved",false).put("independentQualityAccepted",false)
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
                val gain=improves(best,candidate,i)
                entry.put("candidateSha",candidate.saved.sha).put("coverageGapsAfter",evidence(candidate)[i].getLong("coverageGaps")).put("improved",gain)
                if(gain)replacement=candidate
            }catch(e:android.os.OperationCanceledException){throw e}
            catch(e:Exception){
                if(signal.isCanceled||NexusResidentBudget.retryablePressure(e))throw e
                entry.put("failureType",e.javaClass.simpleName).put("improved",false)
            }
            history.put(entry);checkpoint()
            replacement?.let{best=it}
        }
        return best
    }
}
