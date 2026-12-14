package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray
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

    @Test fun adjacentDrawingsCarryOnlyTheEmittedFramesAndDoNotLoadTheWholeStoryboard(){
        fun pin(i:Int)=art.copy(sha=p.digest("drawing/"+i))
        val source=(0..4).map{pin(it)}
        val interior=listOf(E04Drawing(1,source[1]),E04Drawing(2,source[2]),E04Drawing(5,source[3]))
        val cut=a.copy(frames=8,layers=emptyList(),keyIn=source.first(),keyOut=source.last(),drawings=interior)
        cut.check()
        val reopened=E04Shot.read(JSONObject(p.canonical(cut.json())))
        assertEquals(cut,reopened)
        val samples=mutableListOf<Int>()
        val keys=NexusAnimationKeys(cut,1){key->
            val id=source.indexOf(key)
            samples.add(id)
            byteArrayOf(id.toByte())
        }
        fun attach(offset:Int,position:Int,duration:Int){
            val request=JSONObject()
            keys.attach(request,offset)
            val bracket=request.getJSONObject("keys")
            assertEquals(position,bracket.getInt("offset"))
            assertEquals(duration,bracket.getInt("duration"))
        }
        attach(0,0,2)
        assertEquals(listOf(0,1),samples)
        val first=keys.emitted(byteArrayOf(0,1,50,51))
        assertArrayEquals(byteArrayOf(0,1),first)
        val prior=keys.prior(null,first)
        attach(2,1,2)
        val one=keys.emitted(byteArrayOf(2,52))
        assertArrayEquals(byteArrayOf(1,2),keys.prior(prior,one))
        attach(3,1,4)
        keys.emitted(byteArrayOf(7,8))
        attach(5,3,4)
        keys.emitted(byteArrayOf(3,53))
        attach(6,1,3)
        keys.emitted(byteArrayOf(9,4,54))
        assertEquals(listOf(0,1,2,3,4),samples)
        val evidence=keys.finish(JSONObject())
        assertEquals(3,NexusAnimationKeys.verified(cut,evidence).length())
        evidence.getJSONArray("drawings").getJSONObject(2).put("source",art.sha)
        assertTrue(runCatching{NexusAnimationKeys.verified(cut,evidence)}.isFailure)
        assertTrue(runCatching{cut.copy(drawings=interior.reversed()).check()}.isFailure)
        assertTrue(runCatching{cut.copy(drawings=interior+interior.last()).check()}.isFailure)
        assertTrue(runCatching{cut.copy(keyIn=null,keyOut=null).check()}.isFailure)
        assertFalse(interior.first().json(true).getJSONObject("art").has("file"))
    }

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
    @Test fun planarAncestryIsIndependentFromStackOrderAndCarriesWithoutOverwriting(){
        val link=E04Joint(layer.id,E04Point(0.8,0.5),E04Point(0.2,0.4),1.0)
        val part=E04Layer(art,joint=link)
        val tip=E04Layer(art,joint=link.copy(parent=part.id))
        val row=listOf(tip,layer,part)
        val shot=a.copy(layers=row,focus=tip.id)
        shot.check()
        assertEquals(shot,E04Shot.read(JSONObject(p.canonical(shot.json()))))
        val target=checkNotNull(E04Joint.target(tip.id,JSONArray(row.map{it.json()})))
        assertEquals(part.id,target.getJSONArray("ancestors").getJSONObject(0).get("id"))
        assertEquals(layer.id,target.getJSONArray("ancestors").getJSONObject(1).get("id"))
        assertFalse(target.has("art"))
        assertEquals(tip.id,shot.camera(0,4,target).getJSONObject("focus").get("id"))
        assertTrue(runCatching{shot.camera(0,4)}.isFailure)
        assertTrue(E04Joint.candidates(row,layer.id).isEmpty())
        assertEquals(listOf(layer),E04Joint.candidates(row,part.id))
        val carried=E04Joint.carry(row,listOf(layer),tip.id)
        assertEquals(listOf(tip.id,part.id),carried.map{it.id})
        assertEquals(link,carried.last().joint)
        assertTrue(carried.all{it.path.single().at==0})
        assertTrue(runCatching{shot.copy(layers=listOf(tip,part)).check()}.isFailure)
        assertTrue(runCatching{shot.copy(layers=listOf(tip,part,layer.copy(joint=link.copy(parent=tip.id)))).check()}.isFailure)
        assertTrue(runCatching{link.copy(bindHeight=0.0)}.isFailure)
    }
    @Test fun anAcousticTurnRequiresAnExactHingeAndNamedOverlappingCue(){
        val sound=E04Sound("E06",uuid,"output-0.wav",p.digest("voice"),56L,uuid,
            p.digest("revision"),p.digest("producer"),24000,1,4)
        val cue=E04Cue(sound,frame=1)
        val joint=E04Joint(layer.id,E04Point(0.6,0.5),E04Point(0.3,0.7),1.0)
        val part=E04Layer(art,joint=joint,pulse=E04Pulse(cue.id,"hinge",10))
        fun linked(node:E04Layer)=take.copy(shots=listOf(a.copy(layers=listOf(layer,node)),b),cues=listOf(cue))
        val plan=linked(part)
        assertEquals(plan,E04Take.read(plan.json()))
        assertTrue(runCatching{linked(part.copy(joint=null)).check()}.isFailure)
        assertTrue(runCatching{plan.copy(cues=listOf(cue.copy(frame=a.frames))).check()}.isFailure)
        assertTrue(runCatching{plan.copy(cues=emptyList()).check()}.isFailure)
        val target=checkNotNull(E04Joint.target(part.id,JSONArray(listOf(layer.json(),part.json()))))
        assertEquals(cue.id,target.getJSONObject("pulse").getString("cue"))
        assertNull(E04Joint.carry(listOf(layer,part),listOf(layer),part.id).single().pulse)
    }
    @Test fun aHingeReceiptCoversAllWindowsAndNoPrivateFields(){
        fun report(start:Double,end:Double)=JSONObject().put("schema",E04JointWitness.SCHEMA)
            .put("parent",layer.id).put("frames",2).put("maximumError",0.0)
            .put("firstSocket",JSONArray(listOf(start,0.1,-0.2))).put("lastSocket",JSONArray(listOf(end,0.1,-0.2)))
            .put("file","private")
        val witness=E04JointWitness(layer.id)
        witness.observe(report(1.0,2.0),2)
        assertTrue(runCatching{witness.finish(4)}.isFailure)
        witness.observe(report(3.0,4.0),2)
        val summary=witness.finish(4)
        assertEquals(1.0,summary.getJSONArray("firstSocket").getDouble(0),0.0)
        assertEquals(4.0,summary.getJSONArray("lastSocket").getDouble(0),0.0)
        assertFalse(summary.has("file"))
        assertTrue(runCatching{E04JointWitness.verified(summary,a.id,4)}.isFailure)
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
