package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationStudioPlanTest {
    private fun original(id:Char)=E04Original(id.toString().repeat(64),100,512,512,"image/png")
    private fun knowledge(id:Char,role:String,title:String)=JSONObject().put("namespace",java.util.UUID.randomUUID().toString()).put("sha256",id.toString().repeat(64)).put("profile",role).put("title",title)
    @Test fun independentThemeVersionsAndControlsSurviveExactTakeReopening(){
        val first=knowledge('a',"K03","City")
        val second=knowledge('b',"K03","Weather")
        val selected=mapOf(first.getString("namespace") to NexusArtworkPlan.ThemeSelection("night",mapOf("/light" to 17.0)),
            second.getString("namespace") to NexusArtworkPlan.ThemeSelection("rain",choices=mapOf("/fog" to "true")))
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"",listOf(first,second),emptyList(),4,24,false,themeSelections=selected)
        assertEquals(selected,take.themeSelections);assertEquals(take,E04Take.read(take.json()))
        assertEquals(2,take.knowledge.size)
        assertThrows(IllegalArgumentException::class.java){NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"",listOf(first),emptyList(),4,24,false,themeSelections=selected)}
    }
    @Test fun ordinaryFractionalDurationAndUnconditionedCreationKeepTheirExactFrameCount(){
        val clock=NexusSpatialOutput.timing("8.5","24")
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"",emptyList(),emptyList(),
            clock.secondsCeiling,clock.fps,false,resolution=1280 to 720,ordinaryFrames=clock.frames)
        assertEquals(204,take.check())
        assertEquals(24,take.fps)
        assertEquals(1280 to 720,take.studioResolution)
    }

    @Test fun requiredOriginalMustHaveExactMeasuredOpeningKey(){
        val source=original('a')
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"Begin.\n\nContinue.",emptyList(),listOf(source),8,24,false)
        fun record(digest:String,plate:String)=JSONObject().put("shotEvidence",org.json.JSONArray(take.shots.map{shot->
            JSONObject().put("id",shot.id).apply{if(shot.originalKeys.isNotEmpty())put("originalKeys",org.json.JSONArray(
                shot.originalKeys.map{key->JSONObject().put("frame",key.frame).put("source",digest).put("plate",plate)}))}
        }))
        assertTrue(NexusExactAnimationReference.consumed(source,take,record(source.sha,"b".repeat(64))))
        assertFalse(NexusExactAnimationReference.consumed(source,take,record("c".repeat(64),"b".repeat(64))))
        assertFalse(NexusExactAnimationReference.consumed(source,take,record(source.sha,"missing")))
        assertFalse(NexusExactAnimationReference.consumed(original('d'),take,record(source.sha,"b".repeat(64))))
    }
    @Test fun exactLongFormClockAndAuthoredPlanAreRetained(){
        val plan="First scene: arrive in the city.\n\nSecond scene: meet a friend.\n\nFinal scene: depart."
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,plan,listOf(knowledge('a',"K01","Character")),listOf(original('b'),original('c')),1440,24,false)
        assertEquals(34560,take.check());assertEquals(3,take.shots.size);assertEquals(plan,take.studioBrief)
        assertEquals(2,take.shots.sumOf{it.originalKeys.size});assertEquals(take,E04Take.read(take.json()))
        assertTrue(take.shots[0].instruction.contains("arrive in the city"));assertTrue(take.shots[2].instruction.contains("depart"))
    }
    @Test fun ordinaryGeneralRigRetainsDistinctAuthoredCutsOnOneEditableClip(){
        val uuid=java.util.UUID.randomUUID().toString()
        val mesh=E04Surface(uuid,"output-0.glb",4096,"a".repeat(64),uuid,"b".repeat(64),"c".repeat(64),
            generalRigClip="d".repeat(64),generalRigStage=true)
        val take=NexusAnimationStudioPlan.build("scene",NexusAnimationStudioPlan.Mode.RIG,
            "Walk past an opening.\n\nTurn toward the camera.\n\nContinue walking.",emptyList(),emptyList(),12,24,false,surface=mesh)
        assertTrue(take.studioRigTimeline);assertEquals(3,take.shots.size);assertEquals(288,take.check())
        assertTrue(take.shots.all{it.surface==mesh});assertEquals(take,E04Take.read(take.json()))
        val legacy=take.copy(shots=listOf(take.shots.first().copy(frames=288)),studioRigTimeline=false)
        assertFalse(legacy.json().has("studioRigTimeline"));assertEquals(legacy,E04Take.read(legacy.json()))
    }
    @Test fun directIllustrationAndMultipleMotionsDoNotNeedAPlan(){
        val images=listOf(original('b'),original('c'));val roles=listOf(knowledge('d',"K06","Walk").put("visual",true),knowledge('e',"K06","Wind").put("visual",true))
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,"",roles,images,4,24,true)
        assertTrue(take.shotMotion&&take.studioLoop);assertEquals(96,take.check());assertEquals(images.first(),take.shots.single().originalKeys.first().original)
        assertEquals(images.first(),take.shots.single().originalKeys.last().original);assertEquals(95,take.shots.single().originalKeys.last().frame)
        assertEquals(2,take.knowledge.size);assertEquals(take,E04Take.read(take.json()))
    }
    @Test fun motionNameOrTimingOnlyEvidenceDoesNotInventTrajectory(){
        val timing=knowledge('a',"K06","Walk").put("motionPhaseIntent",true)
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"Walk.",listOf(timing),emptyList(),4,24,false)
        assertFalse(take.shotMotion);assertFalse(take.studioMotionTimeline)
        assertEquals(1,take.knowledge.size);assertEquals(take,E04Take.read(take.json()))
    }
    @Test fun explicitAuthoredMotionRendersOriginalResolutionWithoutLearnedScreenClock(){
        val source=E04Original("b".repeat(64),100,4096,2160,"image/png")
        val motion=knowledge('d',"K06","Authored motion").put("temporalMotion",true).put("visual",false)
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,"",listOf(motion),listOf(source),4,24,true,automaticTransport=true)
        assertTrue(take.studioAuthoredMotion);assertFalse(take.shotMotion);assertFalse(take.studioKeyContinuity)
        assertEquals(4096 to 2160,take.studioResolution);assertEquals(96,take.check());assertNull(take.shots.single().transport)
        assertEquals(take,E04Take.read(take.json()));assertEquals(E04Take.AUTHORED_SCREEN,take.json().getString("studioAuthoredMotion"))
        assertEquals(source,take.shots.single().originalKeys.last().original)
    }
    @Test fun authoredCutsShareOneExactMotionPhaseWithoutChangingOldTakeWire(){
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,
            "The traveler begins walking.\n\nCut 2: A new camera sees the ongoing walk.",
            listOf(knowledge('a',"K06","Walk").put("visual",true)),emptyList(),12,24,true)
        assertEquals(2,take.shots.size);assertEquals(288,take.check());assertTrue(take.studioMotionTimeline)
        assertEquals(E04Take.FILM_MOTION_CLOCK,take.json().getString("studioMotionTimeline"))
        assertEquals(take,E04Take.read(take.json()))
        val old=take.copy(studioMotionTimeline=false)
        assertFalse(old.json().has("studioMotionTimeline"));assertEquals(old,E04Take.read(old.json()))
        assertTrue(old.shotMotion);assertEquals(old.check(),take.check())
    }
    @Test fun plannedActionContinuationsPreserveExactIncomingEdgesAndResetNewScenes(){
        val plan="Scene 1: A traveler opens a gate.\n\nLift the gate higher.\nShot 3: Continue through the same gate.\nScene 2: A different city.\n\nLook around."
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,plan,emptyList(),emptyList(),12,24,false)
        assertEquals(5,take.shots.size)
        assertEquals(listOf(take.shots[1].id,take.shots[2].id,take.shots[4].id),take.studioPlateContinuations)
        assertEquals(take,E04Take.read(take.json()))
        val legacy=take.copy(studioPlateContinuations=emptyList())
        assertFalse(legacy.json().has("studioPlateContinuations"));assertEquals(legacy,E04Take.read(legacy.json()))
        val moved=take.withEditedShotOrder(listOf(take.shots[0],take.shots[2],take.shots[1],take.shots[3],take.shots[4]))
        assertEquals(listOf(take.shots[4].id),moved.studioPlateContinuations)
        val originalTake=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"Begin.\n\nContinue.",emptyList(),
            listOf(original('a'),original('b')),8,24,false)
        assertTrue(originalTake.studioPlateContinuations.isEmpty())
    }
    @Test fun ordinaryMultiReferenceUsesLearnedTransportWhenAvailableWithoutManualDirector(){
        val refs=listOf(original('a'),original('b'),original('c'))
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,"",emptyList(),refs,4,24,false,automaticTransport=true)
        assertEquals(70,take.shots.single().transport?.strength)
        assertEquals(96,take.check());assertEquals(take,E04Take.read(take.json()))
        val still=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,"",emptyList(),refs.take(1),4,24,false,automaticTransport=true)
        assertNull(still.shots.single().transport)
        val old=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,"",emptyList(),refs,4,24,false)
        assertNull(old.shots.single().transport)
    }
    @Test fun actualFrameRateIsPreservedByTheTakeAndReopening(){
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"A short scene",emptyList(),emptyList(),7,60,false,resolution=1280 to 720)
        assertEquals(1280 to 720,take.studioResolution);assertEquals(60,take.fps);assertEquals(420,take.check());assertEquals(take,E04Take.read(take.json()))
    }
    @Test fun timingAllocationDoesNotDropReferencesOrFrames(){
        assertEquals(listOf(4,6),NexusAnimationStudioPlan.allocate(10,listOf(2,2),listOf(1,2)))
        assertEquals(listOf(0,4,9),NexusAnimationStudioPlan.referenceKeys(listOf(original('a'),original('b'),original('c')),10,false).map{it.frame})
    }
    @Test fun longUnicodePlanIsAutomaticallySectionedForTheActualNativeContext(){
        val text=(1..30).joinToString(" "){i->"Scene $i: 空の光、夕方。"}
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,text,emptyList(),emptyList(),120,24,false,contextCapacity=80)
        assertEquals(text,take.studioBrief);assertEquals(2880,take.check())
        assertEquals(1,take.shots.size)
        val directions=NexusAnimationStudioPlan.timedDirections(take.shots.single().instruction,78,2880)
        assertTrue(directions.size>1);assertTrue(directions.all{it.text.toByteArray(Charsets.UTF_8).size<=78})
        assertEquals(text.filterNot{it.isWhitespace()},directions.joinToString(""){it.text}.filterNot{it.isWhitespace()})
        assertEquals(0,directions.first().first);assertEquals(2880,directions.last().end)
        assertTrue(directions.first().end>=2&&directions.zipWithNext().all{it.first.end==it.second.first})
    }

    @Test fun technicalTextWindowsStayWithinTheSameShotWhileAuthoredCutsRemainDistinct(){
        val first=(1..20).joinToString(" "){"Continue the same ongoing movement $it."};val plan="$first\nCut 2: Shift to the next scene."
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,plan,emptyList(),emptyList(),10,24,false,contextCapacity=80)
        assertEquals(2,take.shots.size);assertEquals(plan,take.studioBrief)
        val firstDirections=NexusAnimationStudioPlan.timedDirections(take.shots.first().instruction,78,take.shots.first().frames)
        assertTrue(firstDirections.size>1);assertEquals(take.shots.first().frames,firstDirections.last().end)
        assertTrue(take.shots[1].instruction.startsWith("Cut 2:"))
        val direct=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,first,emptyList(),listOf(original('d')),10,24,false,contextCapacity=80)
        assertEquals(first,direct.shots.single().instruction);assertTrue(NexusAnimationStudioPlan.timedDirections(first,78,240).size>1)
    }

    @Test fun truncatedTechnicalWindowsRetainOnlyTheActualPrecedingSamples(){
        val shot=E04Shot(instruction=(1..12).joinToString(" "){"Continue movement $it."},frames=63)
        val directions=NexusAnimationStudioPlan.timedDirections(shot.instruction,38,shot.frames)
        assertTrue(directions.size>1)
        val keys=NexusAnimationKeys(shot,4){error("No artwork key is configured")}
        var previous:ByteArray?=null;var offset=0
        for(direction in directions){
            assertEquals(direction.first,offset)
            while(offset<direction.end){
                if(offset>0)assertArrayEquals(ByteArray(8){i->(offset-2+i/4).toByte()},previous)
                keys.attach(JSONObject(),offset)
                val decoded=ByteArray(6*4){i->(offset+i/4).toByte()}
                val count=minOf(6,direction.end-offset)
                val emitted=keys.emitted(decoded.copyOf(count*4))
                assertEquals(count*4,emitted.size)
                if(offset+count<shot.frames)previous=keys.prior(previous,emitted)
                offset+=count
            }
        }
        assertEquals(shot.frames,offset);keys.finish(JSONObject())
    }

    @Test fun ordinaryAudioPreservesSingleCueLevelAndAccountsForOverlap(){
        fun sound(id:Char)=E04Sound("E05",java.util.UUID.randomUUID().toString(),"output-0.wav",id.toString().repeat(64),44+3L*48000,java.util.UUID.randomUUID().toString(),"a".repeat(64),"b".repeat(64),48000,1,48000)
        val first=sound('c');val other=sound('d')
        val brief="One scene";val single=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,brief,emptyList(),emptyList(),2,24,false,listOf(first))
        assertEquals(1.0,single.cues.single().gain,0.0)
        val mix=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,brief,emptyList(),emptyList(),2,24,false,listOf(first,other))
        assertTrue(mix.cues.all{it.gain==0.5});assertEquals(48,mix.check())
    }
    @Test fun fullAuthoredRigActionClockMatchesActualFinalShotsAndGuideSampleBoundaries(){
        val uuid=java.util.UUID.randomUUID().toString()
        val mesh=E04Surface(uuid,"output-0.glb",4096,"a".repeat(64),uuid,"b".repeat(64),"c".repeat(64),generalRigClip="d".repeat(64),generalRigStage=true)
        val plan="Arrive.\n\nCut 2: "+(1..12).joinToString(" "){"Continue motion $it."}+"\n\nCut 3: Return."
        val selected=listOf(knowledge('e',"K01","Actor"))
        val refs=listOf(original('a'),original('b'),original('c'));val fps=24;val total=288;val cap=80
        val take=NexusAnimationStudioPlan.build("scene",NexusAnimationStudioPlan.Mode.RIG,plan,selected,refs,12,fps,true,surface=mesh,contextCapacity=cap,rigAuthoredClock=true)
        val directions=NexusAnimationStudioPlan.rigDirections(plan,selected,refs,total,true,cap,true)
        var first=0
        val actual=take.shots.flatMap{shot->
            NexusAnimationStudioPlan.timedDirections(shot.instruction,cap-2,shot.frames).map{it.copy(first=it.first+first,end=it.end+first)}.also{first+=shot.frames}
        }
        assertEquals(actual,directions);assertEquals(total,first);assertEquals(directions,NexusAnimationStudioPlan.sampledDirections(directions,total,total))
        val lower=NexusAnimationStudioPlan.sampledDirections(directions,total,total/2)
        assertEquals(directions.map{it.text},lower.map{it.text});assertEquals(total/2,lower.last().end)
        assertTrue(lower.zipWithNext().all{it.first.end==it.second.first})
        assertEquals(24 to total,NexusAnimationRigGuide.guideClock(total,24,true,fullAuthoredLoop=true))
        assertEquals(24 to total/2,NexusAnimationRigGuide.guideClock(total,24,true))
    }
    @Test fun authoredTimingOnlyMotionNeverRequiresAnInventedVisualTrajectory(){
        val timing=knowledge('a',"K06","Authored action timing").put("motionPhaseIntent",true)
        assertFalse(NexusMotionPhaseCooperation.hasTrajectory(timing))
        val still=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"Action",listOf(timing),emptyList(),2,24,false)
        assertFalse(still.shotMotion);assertFalse(still.studioMotionTimeline)
        assertTrue(NexusMotionPhaseCooperation.hasTrajectory(timing.put("visual",true)))
    }
    @Test fun plannedSceneKeepsScreenMotionAndOtherInputsWithoutForcingDirectProjection(){
        val motion=knowledge('d',"K06","Screen law").put("temporalMotion",true).put("visual",false)
        val actor=knowledge('a',"K01","Character")
        val sources=listOf(original('b'),original('c'))
        val plan="The traveler turns and the cloth follows."
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,plan,listOf(motion,actor),sources,5,24,false,steps=4)
        assertFalse(take.studioAuthoredMotion)
        assertEquals(120,take.check())
        assertEquals(plan,take.studioBrief)
        assertEquals(listOf(motion.getString("sha256"),actor.getString("sha256")),take.knowledge)
        assertEquals(sources,take.shots.flatMap{it.originalKeys}.map{it.original})
        assertEquals(4,take.studioSteps)
        assertEquals(take,E04Take.read(take.json()))
    }
    @Test fun directScreenRouteDoesNotDiscardAdditionalReferenceOrDirections(){
        val motion=knowledge('d',"K06","Screen law").put("responsiveMotion",true)
        val refs=listOf(original('b'),original('c'))
        val direct=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,"",listOf(motion),refs.take(1),5,24,false)
        assertTrue(direct.studioAuthoredMotion)
        val combined=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,"A changing expression.",listOf(motion),refs,5,24,false)
        assertFalse(combined.studioAuthoredMotion)
        assertEquals(refs,combined.shots.single().originalKeys.map{it.original})
        assertEquals("A changing expression.",combined.studioBrief)
    }
    @Test fun ordinaryAudioChoosesFeasibleClockPositionInsteadOfDiscardingLongCue(){
        val sound=E04Sound("E05",java.util.UUID.randomUUID().toString(),"output-0.wav","a".repeat(64),44+3L*144000,java.util.UUID.randomUUID().toString(),"b".repeat(64),"c".repeat(64),48000,1,144000)
        val frame=NexusAnimationStudioPlan.audioStart(sound,96,120,24,48000)
        assertEquals(48,frame)
        assertEquals(E04Cue.tick(120,24,48000),E04Cue(sound,frame).place(120,24,48000).until)
        assertEquals(144000,E04Cue(sound,frame).end)
    }
    @Test fun referenceStudioKeepsExplicitCutsWithoutDiscardingEitherIllustration(){
        val refs=listOf(original('b'),original('c'))
        val plan="The traveler turns.\nCut 2: A different view."
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,plan,emptyList(),refs,5,24,false)
        assertEquals(2,take.shots.size)
        assertEquals(refs,take.shots.flatMap{it.originalKeys}.map{it.original})
        assertEquals(120,take.check())
        assertEquals(plan,take.studioBrief)
    }
    @Test fun ordinarySourceFreeLoopOptsIntoLearnedOpeningClosureWithoutChangingOldWire(){
        val take=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.PLANNED,"An invented continuous cycle.",emptyList(),emptyList(),10,24,true)
        assertTrue(take.studioGeneratedClosure)
        assertEquals(240,take.check())
        assertEquals("learned-opening-closure/1",take.json().getString("studioGeneratedClosure"))
        assertEquals(take,E04Take.read(take.json()))
        val old=take.copy(studioGeneratedClosure=false)
        assertFalse(old.json().has("studioGeneratedClosure"))
        assertEquals(old,E04Take.read(old.json()))
        val sourced=NexusAnimationStudioPlan.build(null,NexusAnimationStudioPlan.Mode.REFERENCE,"",emptyList(),listOf(original('b')),10,24,true)
        assertFalse(sourced.studioGeneratedClosure)
    }
}
