package com.asterion.nexus

import android.content.Context
import android.content.ContextWrapper
import android.os.CancellationSignal
import com.azrael.pixivdumpsync.AcquisitionRecoverySimulation
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Real local repair entry point and study queue, using an independently
 * readable neutral triangle. No provider, production data or inferred vote. */
internal object NexusLocalMediaAvailabilityFixture {
    private fun model():ByteArray {
        val json="""{"asset":{"version":"2.0"},"buffers":[{"byteLength":48}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":12}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5125,"count":3,"type":"SCALAR"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}""".toByteArray()
        val n=(json.size+3) and -4
        return ByteBuffer.allocate(12+8+n+8+48).order(ByteOrder.LITTLE_ENDIAN).apply{
            putInt(0x46546c67).putInt(2).putInt(capacity()).putInt(n).putInt(0x4e4f534a).put(json)
            repeat(n-json.size){put(32.toByte())};putInt(48).putInt(0x004e4942)
            for(v in floatArrayOf(0f,0f,0f,2f,0f,0f,0f,3f,0f))putFloat(v)
            putInt(0).putInt(1).putInt(2)
        }.array()
    }
    /** The optional physical study needs Android's actual resource services.
     * Return false if the ordinary phone readiness gate prevents decoding;
     * the durable restore/queue assertions always execute. */
    fun verify(context:Context,resources:Context):Boolean{
        val isolated=AcquisitionRecoverySimulation.IsolatedContext(context)
        val c=object:ContextWrapper(isolated){
            override fun getApplicationContext():Context=this
            override fun getSystemService(name:String):Any?=resources.getSystemService(name)
        }
        try{
            val bytes=model();val sha=NexusVisualRights.hash(bytes);val registry=NexusRegistry(c)
            val item=bytes.inputStream().use{registry.ingest(it,"Neutral triangle.glb",NexusGeometryRetained.MIME,"document","device","fixture:local-media",bytes.size.toLong(),sha)}
            val work=checkNotNull(NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha))
            check(work.domain=="3D Assets")
            fun tickets():Int=registry.retainedResultIndex().use{h->
                h.readableDatabase.rawQuery("SELECT COUNT(*) FROM preference_original_available WHERE sha=?",arrayOf(sha)).use{r->r.moveToFirst();r.getInt(0)}
            }
            fun pending():Int=c.openOrCreateDatabase("nexus-local-media-preference.db",Context.MODE_PRIVATE,null).use{db->
                // The queue may not have been created yet.
                val present=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='pending'",null).use{it.moveToFirst()}
                if(!present)0 else db.rawQuery("SELECT COUNT(*) FROM pending WHERE sha=?",arrayOf(sha)).use{r->r.moveToFirst();r.getInt(0)}
            }
            val space="nexus.private-geometry-observation";val rev="geometry-trial-readback/2"
            // Initial exact bytes are lost before the original projection can
            // queue the independently rated geometry. Consume the real
            // unavailable ticket, and simulate clearing that dirty projection.
            val original=registry.original(item);check(original.delete())
            NexusPersonalUnderstanding.recordRating(c,work,0,"fixture:explicit-owner-zero",1L)
            NexusLocalMediaPreference.queue(c,sha,work.domain)
            check(NexusPreferenceEvidence.advanceOriginalAvailability(c){false})
            registry.retainedResultIndex().use{it.writableDatabase.delete("preference_library_dirty","sha=?",arrayOf(sha))}
            check(tickets()==0&&pending()==0&&!NexusPersonalUnderstanding.hasRepresentation(c,work,space,rev))
            val wrong=bytes.copyOf().apply{this[lastIndex]=(this[lastIndex].toInt() xor 1).toByte()}
            check(runCatching{wrong.inputStream().use{registry.recoverSelectedLocalOriginal(item,it){true}}}.exceptionOrNull() is java.io.IOException)
            check(tickets()==0&&!original.exists())
            val restored=bytes.inputStream().use{registry.recoverSelectedLocalOriginal(item,it){true}}
            check(!restored.alreadyVerified&&registry.verifyOriginal(item)&&tickets()==1)
            check(NexusPreferenceEvidence.advanceOriginalAvailability(c){false})
            check(tickets()==0&&pending()==1)
            // Redundant exact recoveries have one pending observation, not a
            // duplicate representation or a second owner judgement.
            bytes.inputStream().use{registry.recoverSelectedLocalOriginal(item,it){true}}
            check(NexusPreferenceEvidence.advanceOriginalAvailability(c){false})
            check(pending()==1&&NexusPersonalUnderstanding.ownerRating(c,work)==0)
            // The real signed-preference handler accepts a contextual,
            // explicitly owner-described nonvisual feature response without
            // changing the registered work's zero whole-work score.
            val peer=NexusPreferencePeerContract
            val state=NexusPersonalUnderstanding.authorityState(c)
            val authority=state.getString("knowledgeAuthority")
            val scope=org.json.JSONObject().put("situation","evening")
            val feature=org.json.JSONObject().put("role","composition").put("key","shape").put("value","triangular")
            var stamp=System.currentTimeMillis()-1000
            fun command(f:org.json.JSONObject,source:String,score:Int?)=org.json.JSONObject()
                .put("schema",peer.SCHEMA).put("domain",work.domain).put("context",scope)
                .put("sha256",sha).put("facet",f).put("featureSource",source).put("judgement","personal-appreciation")
                .put("eventId",java.util.UUID.randomUUID().toString()).put("ownerConfirmed",true)
                .put("observedAt",++stamp).put("expectedRevision",NexusPersonalUnderstanding.revision(c)).put("expectedAuthority",authority)
                .put("score",score?:org.json.JSONObject.NULL)
            fun respond(row:org.json.JSONObject)=NexusPreferencePeer.apply(c,peer.WORK_FEATURE_RATING,row.toString())
            val first=command(feature,"owner-described",0);check(respond(first).getInt("score")==0)
            check(NexusPersonalUnderstanding.hasActiveExactFeature(c,work)&&NexusPersonalUnderstanding.ownerRating(c,work)==0)
            val edited=command(feature,"owner-described",83);check(respond(edited).getInt("score")==83)
            val withdrawal=command(feature,"owner-described",null);check(respond(withdrawal).isNull("score"))
            check(!NexusPersonalUnderstanding.hasActiveExactFeature(c,work))
            val withdrawnRevision=NexusPersonalUnderstanding.revision(c)
            respond(first);check(!NexusPersonalUnderstanding.hasActiveExactFeature(c,work)&&NexusPersonalUnderstanding.revision(c)==withdrawnRevision)
            // Separately recognize an actual factual GLB feature only via
            // independent readback of the neutral source. It is not a
            // numerical quality estimate or a whole-work judgement.
            val observed=NexusGeometryTrialObservation.inspect(ByteBuffer.wrap(bytes),{})
            check(observed.getLong("triangles")==1L)
            val countFacet=NexusPersonalUnderstanding.Facet("observed","triangle-count","one")
            val recognized=org.json.JSONObject().put("role",countFacet.role).put("key",countFacet.key).put("value",countFacet.value)
            check(runCatching{respond(command(recognized,"verified-facet",95))}.isFailure)
            NexusPersonalUnderstanding.recordObservedFacets(c,work.identity,work.domain,listOf(countFacet),
                "fixture-glb-readback",NexusCorpusProtocol.digest(observed),"fixture-neutral-triangle-readback",++stamp)
            check(respond(command(recognized,"verified-facet",95)).getInt("score")==95)
            check(NexusPersonalUnderstanding.hasActiveExactFeature(c,work))
            NexusPersonalUnderstanding.recordObservedFacets(c,work.identity,work.domain,emptyList(),
                "fixture-glb-readback","fixture-corrected-readback","fixture-neutral-triangle-withdrawal",++stamp)
            check(!NexusPersonalUnderstanding.hasActiveExactFeature(c,work)&&NexusPersonalUnderstanding.ownerRating(c,work)==0)

            val signal=CancellationSignal()
            try{NexusPhoneBudget.ready(c,signal)}catch(_:NexusPhoneBudget.NotReady){return false}
            check(NexusLocalMediaPreference.advance(c,signal))
            check(NexusPersonalUnderstanding.hasRepresentation(c,work,space,rev)&&pending()==0)
            bytes.inputStream().use{registry.recoverSelectedLocalOriginal(item,it){true}}
            check(NexusPreferenceEvidence.advanceOriginalAvailability(c){false})
            check(pending()==0&&NexusPersonalUnderstanding.ownerRating(c,work)==0)
            check(NexusPersonalUnderstanding.ratingHistory(c,work).getJSONArray("history").length()==1)
            return true
        }finally{isolated.dispose()}
    }
}
