package com.asterion.nexus

import android.content.Context
import org.asterion.runtime.InitialAcquisition
import org.json.JSONObject
import java.util.UUID

/** One advanced selector across executable families. Admission always calls
 * native construction, including recovery of the actual serving heads. */
internal object NexusDomainSpecialistSelection {
    data class Choice(val title:String,val channels:Long,val attention:Boolean,
                      val build:((Int,Int,Int)->JSONObject)?,
                      val fixedSelection:((Context,NexusCreatorTraining.ArchitectureSource)->Unit)?=null)
    fun available(origin:NexusCreatorTraining.ArchitectureSource,profile:String):List<Choice>{
        val request=origin.request
        val arch=request.getJSONObject("proposal").getJSONObject("architecture")
        return when(profile){
            "E03","E04"->NexusSpatialSpecialistGrowth.available(arch).map{resolved->
                Choice(resolved.family.description,resolved.channels,
                    resolved.family.mode==NexusSpatialSpecialistGrowth.Mode.TEMPORAL_AXIS,{w,d,h->
                        NexusSpatialSpecialistGrowth.plan(arch,resolved.family.key,UUID.randomUUID().toString(),w.toLong(),d,h)
                    })
            }
            "E05","E06"->NexusAudioSpecialistGrowth.members.filter{it.profile==profile}.mapNotNull{member->
                val probe=runCatching{NexusAudioSpecialistGrowth.plan(request,member,16,2,0)}.getOrNull()?:return@mapNotNull null
                val component=probe.getJSONArray("components").getJSONObject(0)
                val graph=arch.getJSONObject("programs").getJSONObject(component.getString("graph")).getJSONArray("nodes")
                val row=(0 until graph.length()).map(graph::getJSONObject).single{it.getString("id")==component.getString("edge")}
                val shape=row.getJSONArray("shape")
                Choice(member.title,shape.getLong(2),true,{w,d,h->NexusAudioSpecialistGrowth.plan(request,member,w,d,h)})
            }
            "E08"->NexusRecognitionGrowth.roles(arch).map{role->
                Choice(role.scope,role.channels,true,{w,d,h->NexusRecognitionGrowth.plan(role,w,d,h).getJSONObject("plan")})
            }
            "E07","E09"->NexusTextSpecialistGrowth.available(arch,profile).map{key->
                Choice(key.replace('-',' '),0,false,null,{c,source->NexusArchitectureEvolution.selectTextSpecialist(c,profile,source,key)})
            }
            else->emptyList()
        }
    }
    fun select(c:Context,profile:String,origin:NexusCreatorTraining.ArchitectureSource,choice:Choice,width:Int,depth:Int,heads:Int){
        choice.fixedSelection?.let{it(c,origin);return}
        require(width>0&&depth>0&&(heads==0||choice.attention&&heads>0&&width%heads==0))
        val proposal=origin.request.getJSONObject("proposal")
        val plan=checkNotNull(choice.build)(width,depth,heads)
        val expanded=JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(proposal),
            NexusSymbolicRequest.value(plan)).toString(Charsets.UTF_8))
        val estimate=NexusAudioSpecialistGrowth.resourceEstimate(proposal,expanded)
        require(estimate.getLong("newParameters")==expanded.getJSONObject("architecture").getJSONObject("source")
            .getJSONObject("nativeEvolution").getLong("newLearnedParameters"))
        NexusIntegratedExecutables.selectExpansion(c,profile,JSONObject().put("plan",plan)
            .put("parentRequest",origin.requestSha256).put("baselineSha256",origin.baselineSha256)
            .put("parametersAdded",estimate.getLong("newParameters")).put("resourceEstimate",estimate)
            .put("description",choice.title))
    }
}
