package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Study typed structural continuations from actual tested K02 output and
 * independently authored syntax exercises. Not a substitute for complete
 * Creator construction, multimodal interpretation or domain knowledge. */
internal object NexusCreatorStructureLab {
    private val p=NexusCorpusProtocol
    private fun sample(work:String,text:String,source:String):JSONObject=
        JSONObject().put("work",work).put("sha256",NexusCreatorIntake.hash(p.utf8(text))).put("text",text).put("source",source)
    private fun fixtures(sealed:Boolean):List<JSONObject>{
        // Different authored record families, not perturbed copies of the
        // same exercise. All are structure-only examples, never canon.
        val entries=if(sealed)listOf(
            """{"nodes":[{"id":"a","kind":"parameter","unit":"mm"},{"id":"b","kind":"operator","inputs":["a"]}],"output":"b"}""",
            """{"roles":{"scene":{"dependsOn":["subject","environment"]},"subject":{"version":3}},"status":"unreviewed"}""",
            """{"procedure":{"before":"draft","after":"inspect","trace":["draft","inspect"]},"kind":"constraint"}""",
            """{"observations":[{"component":"edge","state":"unknown"},{"component":"surface","state":"measured"}]}"""
        )else listOf(
            """{"taxonomy":{"root":{"name":"Study","children":["measure","compare"]},"measure":{"unit":"s"}}}""",
            """{"rules":[{"id":"r1","kind":"preference","condition":{"from":"case","path":"/width","op":"ge","value":2}}]}""",
            """{"representations":{"outline":{"resource":"sample-a"},"detail":{"resource":"sample-b"}},"links":["outline","detail"]}""",
            """{"revision":{"parent":"previous","changes":[{"operation":"replace","path":"/label","value":"example"}]}}"""
        )
        return entries.mapIndexed{i,text->sample("authored-"+(if(sealed)"sealed" else "construction")+"-$i",text,"independent-structural-exercise")}
    }
    internal fun testedSample(item:JSONObject):JSONObject?{
        val full=item.optString("fullProposal").takeIf{it.isNotBlank()}
        val structure=full?:item.getJSONObject("structure").toString()
        if(p.utf8(structure).size !in 29..NexusJournalWire.request)return null
        if(full!=null)require(NexusCreatorIntake.hash(p.utf8(full))==item.getString("proposalSha256"))
        return sample(item.getString("namespace"),structure,if(full!=null)"reopened-complete-native-proposal" else "native-tested-output")
            .put("fileSha256",item.getString("fileSha256")).put("revision",item.getString("revision"))
            .put("observationSha256",item.getString("observationSha256")).put("ownerRating",item.opt("ownerRating")?:JSONObject.NULL).put("ratingScale",com.ailm.android.runtime.PersonalRating.SCHEMA)
    }
    fun population(c:Context,s:CancellationSignal,learned:Set<String> = emptySet()):JSONObject{
        val training=fixtures(false).toMutableList()
        val sealed=fixtures(true)
        for(item in NexusCreatorLabFeedback.testedConstructionSequence(c,s,learned)){
            if(training.size==NexusCreatorCurriculum.STEPS)break
            s.throwIfCanceled()
            val row=testedSample(item)?:continue
            if(training.none{it.getString("sha256")==row.getString("sha256")}&&sealed.none{it.getString("sha256")==row.getString("sha256")})training+=row
        }
        return JSONObject().put("schema","nexus.creator-structure-lab/1").put("construction",JSONArray(training))
            .put("sealed",JSONArray(sealed))
    }
    fun course(bank:JSONArray,id:String,binding:String,s:CancellationSignal):JSONObject{
        val course=NexusCreatorCurriculum(id,"E09",binding,bank.length())
        for(i in 0 until bank.length()){
            s.throwIfCanceled();val row=bank.getJSONObject(i);val bytes=p.utf8(row.getString("text"));val hash=row.getString("sha256")
            require(NexusCreatorIntake.hash(bytes)==hash)
            course.add(hash){count,emit->NexusCreatorExamples.text(bytes,true,count,emit)}
        }
        return course.request().also{it.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            .put("creatorStructureLab","independent-structure-lab/1")}
    }
}
