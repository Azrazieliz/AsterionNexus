package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSpatialThemeCompositionTest {
    private val p=NexusCorpusProtocol
    private fun scope(value:JSONObject,namespace:String,version:String="v1")=
        NexusSpatialThemeComposition.scope(value,JSONObject().put("namespace",namespace).put("revision","r1"),version,p.digest(value))
    @Test fun compatibleIndependentSourcesRetainEveryFactWithoutMutation(){
        val a=JSONObject("""{"subjects":[{"id":"actor-1","characterIdentity":"one","bounds":[0,0,0.3,1]}],"objects":[{"id":"object-1"}],"relations":[{"id":"relation-1","from":"actor-1","to":"object-1","ports":{"observer":"actor-1"}}],"lighting":{"ambient":"cold"},"tags":["water"]}""")
        val b=JSONObject("""{"subjects":[{"id":"actor-1","characterIdentity":"one","costume":"coat"},{"id":"actor-2","characterIdentity":"two"}],"objects":[{"id":"object-1"}],"relations":[{"id":"relation-1","from":"actor-1","to":"object-1","type":"independent"}],"lighting":{"sun":"low"},"tags":["water","rain"]}""")
        val beforeA=a.toString();val beforeB=b.toString()
        val left=scope(a,"theme-a");val right=scope(b,"theme-b")
        val scene=NexusSpatialThemeComposition.combine(left.scene,right.scene)
        val subjects=scene.getJSONArray("subjects");val objects=scene.getJSONArray("objects");val relations=scene.getJSONArray("relations")
        assertEquals(3,subjects.length());assertEquals(2,objects.length());assertEquals(2,relations.length())
        assertNotEquals(subjects.getJSONObject(0).getString("id"),subjects.getJSONObject(1).getString("id"))
        assertEquals("one",subjects.getJSONObject(0).getString("characterIdentity"))
        assertEquals("one",subjects.getJSONObject(1).getString("characterIdentity"))
        assertEquals("coat",subjects.getJSONObject(1).getString("costume"))
        for(i in 0..1){
            assertEquals(subjects.getJSONObject(i).getString("id"),relations.getJSONObject(i).getString("from"))
            assertEquals(objects.getJSONObject(i).getString("id"),relations.getJSONObject(i).getString("to"))
        }
        assertEquals(subjects.getJSONObject(0).getString("id"),relations.getJSONObject(0).getJSONObject("ports").getString("observer"))
        assertNotEquals(relations.getJSONObject(0).getString("id"),relations.getJSONObject(1).getString("id"))
        assertEquals("cold",scene.getJSONObject("lighting").getString("ambient"))
        assertEquals("low",scene.getJSONObject("lighting").getString("sun"))
        assertEquals(2,scene.getJSONArray("tags").length())
        assertEquals(beforeA,a.toString());assertEquals(beforeB,b.toString())
        assertEquals(p.canonical(scene),p.canonical(NexusSpatialThemeComposition.combine(JSONObject(scene.toString()),scope(a,"theme-a").scene)))
        assertNotEquals(p.digest(left.scene),p.digest(scope(a,"theme-a","v2").scene))
        assertEquals(p.canonical(left.bindings),p.canonical(scope(JSONObject(beforeA),"theme-a").bindings))
    }
    @Test fun explicitSharedOccurrenceAuthorityMergesOnlyCompatibleJointFact(){
        val authority="""{"schema":"asterion.scene-occurrence-authority/1","namespace":"joint-scene","revision":"exact","occurrence":"actor"}"""
        val a=JSONObject("""{"subjects":[{"id":"actor-local-a","occurrenceAuthority":$authority,"characterIdentity":"one","bounds":[0,0,0.3,1]}],"relations":[{"id":"relation-1","from":"actor-local-a","to":"external-target"}]}""")
        val b=JSONObject("""{"subjects":[{"id":"actor-local-b","occurrenceAuthority":$authority,"costume":"coat"}],"relations":[{"id":"relation-1","from":"actor-local-b","to":"external-target"}]}""")
        val left=scope(a,"theme-a");val right=scope(b,"theme-b")
        val scene=NexusSpatialThemeComposition.combine(left.scene,right.scene)
        val subjects=scene.getJSONArray("subjects")
        assertEquals(1,subjects.length());assertEquals("coat",subjects.getJSONObject(0).getString("costume"))
        val id=subjects.getJSONObject(0).getString("id");val relations=scene.getJSONArray("relations")
        assertEquals(2,relations.length())
        for(i in 0..1)assertEquals(id,relations.getJSONObject(i).getString("from"))
        assertEquals(p.canonical(scene),p.canonical(NexusSpatialThemeComposition.combine(JSONObject(scene.toString()),scope(b,"theme-b").scene)))
        val conflict=JSONObject("""{"subjects":[{"id":"different-local","occurrenceAuthority":$authority,"bounds":[0.1,0,1,1]}]}""")
        assertTrue(runCatching{NexusSpatialThemeComposition.combine(scene,scope(conflict,"theme-c").scene)}.isFailure)
    }
    @Test fun indexedSourceGraphsRemainExactAndConflictingGraphsStillFail(){
        val a=JSONObject("""{"subjects":[{"id":"actor-1"}],"physicalScene":{"materials":[1],"characterInstances":[{"id":"actor-1"}]},"artworkObservation":{"regions":[{"id":"actor-1"}]}}""")
        val scoped=scope(a,"theme-a").scene
        assertEquals(p.canonical(a.getJSONObject("physicalScene")),p.canonical(scoped.getJSONObject("physicalScene")))
        assertEquals(p.canonical(a.getJSONObject("artworkObservation")),p.canonical(scoped.getJSONObject("artworkObservation")))
        for((x,y) in listOf(
            """{"physicalScene":{"materials":[1]}}""" to """{"physicalScene":{"triangles":[1]}}""",
            """{"coordinates":[0,1]}""" to """{"coordinates":[1,2]}""")) {
            assertTrue(runCatching{NexusSpatialThemeComposition.combine(scope(JSONObject(x),"theme-a").scene,scope(JSONObject(y),"theme-b").scene)}.isFailure)
        }
    }
}
