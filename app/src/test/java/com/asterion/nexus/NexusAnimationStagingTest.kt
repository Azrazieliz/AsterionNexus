package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationStagingTest{
    private val p=NexusCorpusProtocol
    private val uuid="ec16ff62-da2b-491f-b58d-e8b947969a02"
    private val art=E04Artwork("E01",uuid,"output-0.png",400L,p.digest("png"),uuid,p.digest("producer"),p.digest("revision"))
    private val layer=E04Layer(art,path=listOf(E04Pose(),E04Pose(at=23,z=-0.125)))
    private val a=E04Shot(instruction="Start",layers=listOf(layer))
    private val b=E04Shot(instruction="Continue",layers=listOf(layer.copy(path=listOf(layer.path.last().copy(at=0)))))
    private val take=E04Take("local",name="Stage",shots=listOf(a,b))

    @Test fun cutRetainsAStableActorButNeverInheritsTimingImplicitly(){
        assertEquals(48,take.check())
        val recovered=E04Take.read(JSONObject(p.canonical(take.json())))
        assertEquals(take,recovered)
        val cut=recovered.shots.last().layers.single()
        assertEquals(layer.id,cut.id)
        assertEquals(0,cut.path.single().at)
        assertEquals(-0.125,cut.path.single().z,0.0)
        val redacted=cut.json(publicView=true).getJSONObject("art")
        assertFalse(redacted.has("file")||redacted.has("result"))
        assertEquals(art.sha,redacted.get("sha256"))
    }
    @Test fun visibilityKeysCannotEscapeTheShotOrChangeIdentityUnderTheSameId(){
        fun invalid(bad:E04Layer)=runCatching{take.copy(shots=listOf(a,b.copy(layers=listOf(bad)))).check()}.isFailure
        assertTrue(invalid(layer.copy(art=art.copy(sha=p.digest("other")))))
        assertTrue(invalid(layer.copy(path=listOf(E04Pose(z=-1.0)))))
        assertTrue(invalid(layer.copy(path=layer.path+E04Pose(at=24))))
        assertTrue(invalid(layer.copy(path=layer.path+E04Pose(at=22))))
        assertTrue(invalid(layer.copy(matte=listOf(E04Point(0.2,0.9)))))
        assertTrue(runCatching{a.copy(layers=listOf(layer,layer)).check()}.isFailure)
    }
    @Test fun trackingReusesOnlyTheActualLayerTrackAndRejectsLensCollisions(){
        val eye=E04CameraKey(10,listOf(0.1,0.0,0.8,0.0,0.0,4.0,60.0))
        val cut=a.copy(cameraKeys=listOf(eye),focus=layer.id)
        val plan=take.copy(shots=listOf(cut,b))
        assertEquals(plan,E04Take.read(JSONObject(p.canonical(plan.json()))))
        assertEquals(0.8,cut.nearest,0.0)
        assertFalse(a.json().has("cameraKeys")||a.camera(0,4).has("focus"))
        val request=cut.camera(8,4)
        assertEquals(8,request.getInt("offset"))
        assertEquals(eye.frame,request.getJSONArray("cameraKeys").getJSONObject(0).getInt("frame"))
        val target=request.getJSONObject("focus")
        assertEquals(layer.id,target.getString("id"))
        assertEquals(p.canonical(layer.json().getJSONArray("path")),p.canonical(target.getJSONArray("path")))
        assertFalse(target.has("art"))
        fun invalid(bad:E04Shot)=runCatching{bad.check()}.isFailure
        assertTrue(invalid(cut.copy(cameraKeys=listOf(eye,eye))))
        assertTrue(invalid(cut.copy(cameraKeys=listOf(eye.copy(frame=23)))))
        assertTrue(invalid(cut.copy(cameraKeys=listOf(eye.copy(pose=eye.pose.toMutableList().apply{set(2,0.1)})))))
        assertTrue(invalid(cut.copy(layers=emptyList())))
        assertTrue(invalid(cut.copy(focus=b.id)))
        assertTrue(runCatching{cut.camera(21,4)}.isFailure)
    }
    @Test fun layerMotionIsPartOfTheProtectedShot(){
        val before=p.digest(take.json())
        val edit=b.copy(layers=listOf(layer.copy(path=listOf(E04Pose(opacity=0.2)))))
        val revision=take.copy(shots=listOf(a,edit),parent=before,reviseOnly=b.id)
        revision.checkTarget(take)
        assertTrue(runCatching{revision.copy(reviseOnly=a.id).checkTarget(take)}.isFailure)
    }
    @Test fun aRigidObservationCanMoveBetweenShotsButNotChangeItsSource(){
        val mesh=E04Surface(uuid,"output-0.glb",2000L,p.digest("mesh"),uuid,p.digest("E03"),p.digest("edition"))
        val turn=mesh.copy(to=mesh.to.toMutableList().apply{set(5,40.0)})
        val first=a.copy(surface=turn)
        val second=b.copy(surface=turn.copy(from=turn.to))
        val plan=take.copy(shots=listOf(first,second))
        assertEquals(48,plan.check())
        assertEquals(plan,E04Take.read(JSONObject(p.canonical(plan.json()))))
        val readable=turn.json(publicView=true)
        assertFalse(readable.has("result")||readable.has("file"))
        assertFalse(a.json().has("surface"))
        fun invalid(next:E04Surface)=runCatching{plan.copy(shots=listOf(first,second.copy(surface=next))).check()}.isFailure
        assertTrue(invalid(mesh.copy(sha=p.digest("different"))))
        assertTrue(invalid(mesh.copy(id=layer.id)))
        assertTrue(invalid(mesh.copy(to=mesh.to.toMutableList().apply{set(2,-0.1)})))
        assertTrue(invalid(mesh.copy(to=mesh.to.toMutableList().apply{set(2,-0.9)})))
        assertTrue(invalid(mesh.copy(to=mesh.to.toMutableList().apply{set(3,0.0)})))
        assertTrue(runCatching{first.copy(frames=1,layers=emptyList()).check()}.isFailure)
        val revision=plan.copy(shots=listOf(first.copy(surface=mesh),second),parent=p.digest(plan.json()),reviseOnly=first.id)
        revision.checkTarget(plan)
        assertTrue(runCatching{revision.copy(reviseOnly=second.id).checkTarget(plan)}.isFailure)
    }
}
