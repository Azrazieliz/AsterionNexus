package com.asterion.nexus

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusControlCreativeBriefTest {
    @get:Rule val folder=TemporaryFolder()
    private val api=NexusControlCreativeBrief
    private val p=NexusCorpusProtocol
    private val who=NexusControlGrants.OWNER
    private val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
    private val a=E04Shot(instruction="Still scene")
    private val b=E04Shot(instruction="Turn toward the horizon")
    private fun body()=JSONObject().put("schema",api.SCHEMA).put("project","neutral")
        .put("owner",who.packageName).put("signer",who.signerSha256).put("scope","opening")
        .put("engine","test").put("engineVersion","1").put("target","phone").put("usage","local review only")
        .put("authorization","prepare-private-plan-only").put("action","create").put("revision",1)
        .put("sequence","821ff1f4-bcb8-4ed8-b354-fa7dde5b3e39").put("name","Shot study")
        .put("request","1cf62928-0446-443a-bb30-77026c1c3455").put("seed","horizon").put("fps",24)
        .put("recall",0.25).put("shots",JSONArray().put(a.json()).put(b.json())).put("knowledge",JSONArray())
        .put("constraints",api.constraints()).put("acceptance","Maintain the point of focus across cuts")
    private fun sign(body:JSONObject,domain:String=api.SIGN):String{
        val sig=Signature.getInstance("SHA256withECDSA").run{
            initSign(keys.private);update(p.utf8(domain+p.canonical(body)));sign()
        }
        return p.canonical(JSONObject().put("body",body).put("signature",p.hex(sig)).put("publicKey",p.hex(keys.public.encoded)))
    }
    @Test fun projectedScopeAndContentStayPinned(){
        val wire=sign(body())
        val proposal=api.parse(who,wire)
        assertEquals(48,proposal.plan("owner-chosen",null).check())
        assertEquals(proposal.digest,api.parse(who,sign(body())).digest)
        for(bad in listOf(wire.replace("horizon","morning"),wire+" ",sign(body(),api.RETURN),
            sign(body().put("authorization","train")),sign(body().put("run",true)),
            sign(body().put("constraints",api.constraints().put("audio","sound"))),
            sign(body().put("fps","24")),sign(body().put("project","..")),
            sign(body().put("shots",JSONArray().put(a.json()).put(a.json()))))){
            assertTrue(runCatching{api.parse(who,bad)}.isFailure)
        }
        assertTrue(runCatching{api.parse(who.copy(signerSha256=p.digest("other")),wire)}.isFailure)
    }
    @Test fun feedbackCanReplaceOneShotButNeverRetimesOrTouchesAnother(){
        val first=api.parse(who,sign(body()))
        val prior=first.plan("owner-selected",null)
        val feedback=JSONObject().put("parent",first.digest).put("delivery",p.digest("receipt")).put("asset",p.digest("image"))
            .put("integration",p.digest("revision")).put("shot",b.id).put("diagnostics","framing")
            .put("observed","focus lost").put("violated","continuity").put("correction","keep horizon centered")
        val edit=body().put("action","revise-shot").put("revision",2).put("feedback",feedback)
        fun revise(x:E04Shot,y:E04Shot)=api.parse(who,sign(edit.put("shots",JSONArray().put(x.json()).put(y.json())))).plan("owner-selected",prior)
        val fixed=b.copy(instruction="Keep the horizon centered")
        assertEquals(b.id,revise(a,fixed).reviseOnly)
        assertTrue(runCatching{revise(a.copy(frames=12),fixed)}.isFailure)
        assertTrue(runCatching{revise(a,b)}.isFailure)
        assertTrue(runCatching{revise(a,fixed.copy(frames=12))}.isFailure)
    }
    @Test fun directRigIsNotAnAliasForStereoOrOneSetSkinning(){
        val service=NexusControlAssets
        val shape=NexusCreativeMedia.format("E03",JSONObject().put("skin",true)
            .put("joints",5).put("textureWidth",128).put("textureHeight",64))
        assertEquals(2,shape.getInt("weightSets"))
        val asset=body().apply{
            for(key in listOf("sequence","seed","fps","recall","shots","knowledge"))remove(key)
            put("schema",service.REQUEST);put("authorization","request-owner-selected-export-only")
            put("action","deliver");put("profile","E03");put("slot","15b8def4-3711-41f4-aa98-a41893f33706")
            put("name","prop");put("direction","A jointed leaf");put("license","owner approved");put("provenance","owner")
            put("constraints",shape)
        }
        assertEquals("E03",service.parse(who,sign(asset,service.SIGN)).profile)
        for(bad in listOf("skin" to false,"weightSets" to 1,"joints" to 65537,"retarget" to "auto",
            "material" to "baked-display-baseColor","textureWidth" to -1)){
            val changed=p.copy(asset)
            changed.getJSONObject("constraints").put(bad.first,bad.second)
            assertTrue(runCatching{service.parse(who,sign(changed,service.SIGN))}.isFailure)
        }
        val surface=JSONObject().put("vertices",3).put("triangles",1).put("weightedJoints",5)
            .put("positionOffset",32).put("uvOffset",104).put("paletteOffset",128).put("indexOffset",272)
            .put("inverseBindOffset",284).put("pngOffset",604).put("pngBytes",37)
        for(name in listOf("skeleton","position","normal","uv","influence","index","inverseBind","png")){
            surface.put(name+"Sha256",p.digest(name))
        }
        NexusCreativeRig.bounds(644,shape,surface)
        assertTrue(runCatching{NexusCreativeRig.bounds(648,shape,surface)}.isFailure)
        assertTrue(runCatching{NexusCreativeRig.bounds(644,shape,p.copy(surface).put("paletteOffset",124))}.isFailure)
        assertTrue(runCatching{NexusCreativeRig.bounds(644,shape,p.copy(surface).put("weightedJoints",6))}.isFailure)
        assertTrue(runCatching{NexusCreativeRig.bounds(644,shape,p.copy(surface).put("pngBytes",Long.MAX_VALUE))}.isFailure)
    }
    @Test fun aJointClipNeedsThePreviouslyDeliveredRigAndANewGrant(){
        val service=NexusControlAssets
        val shape=NexusCreativeMedia.format("E03",JSONObject().put("skin",true)
            .put("joints",5).put("textureWidth",128).put("textureHeight",64))
        val rig=body().apply{
            for(key in listOf("sequence","seed","fps","recall","shots","knowledge"))remove(key)
            put("schema",service.REQUEST);put("authorization","request-owner-selected-export-only")
            put("action","deliver");put("profile","E03");put("slot","15b8def4-3711-41f4-aa98-a41893f33706")
            put("name","sail");put("direction","A jointed sail");put("license","owner approved");put("provenance","owner")
            put("constraints",shape)
        }
        val issuer=service.parse(who,sign(rig,service.SIGN)).key
        val prior=JSONObject().put("issuer",issuer).put("brief",rig).put("technical",shape).put("sha256",p.digest("source"))
            .put("dependencies",JSONObject().put("surface",JSONObject().put("paletteSha256",p.digest("palette"))))
        val info=NexusCreativeMedia.format("E04",p.copy(shape).put("shot",b.id).put("frames",48).put("fps",24)
            .put("sourceSha256",p.digest("source")).put("sourceDelivery",p.digest("delivery")).put("paletteSha256",p.digest("palette")))
        val request=p.copy(rig).put("profile","E04").put("slot",a.id).put("request",b.id)
            .put("constraints",info).put("name","full-sail")
        fun accept(q:JSONObject,witness:JSONObject=prior){
            val parsed=service.parse(who,sign(q,service.SIGN))
            assertTrue(NexusControlRigClip.requested(parsed.body))
            NexusControlRigClip.requireSource(parsed.body,parsed.key,witness)
        }
        accept(request)
        val developed=NexusCreativeMedia.format("E04",p.copy(info).put("morph",true))
        accept(p.copy(request).put("constraints",developed))
        val voice=NexusCreativeMedia.format("E06",JSONObject().put("sampleRate",24000).put("channels",1))
        val earlier=p.copy(rig).put("profile","E06").put("constraints",voice)
            .put("slot","a13a946e-8157-4fa5-a759-7bc909d4429c")
        val witness=JSONObject().put("issuer",issuer).put("brief",earlier).put("technical",voice).put("sha256",p.digest("speech"))
        val sound=NexusCreativeMedia.format("E04",p.copy(developed).put("cueDelivery",p.digest("receipt"))
            .put("cueSourceSha256",p.digest("speech")).put("cue",earlier.get("slot")))
        val linked=p.copy(request).put("constraints",sound)
        accept(linked)
        NexusControlRigClip.requireCue(linked,issuer,witness)
        assertTrue(runCatching{NexusControlRigClip.requireCue(linked,issuer,prior)}.isFailure)
        assertTrue(runCatching{NexusControlRigClip.requireCue(linked,issuer,p.copy(witness).put("sha256",p.digest("other")))}.isFailure)
        assertTrue(runCatching{accept(p.copy(request).put("constraints",p.copy(developed).put("targetCount",2)))}.isFailure)
        assertTrue(runCatching{accept(p.copy(request).put("constraints",p.copy(info).put("morph",true)))}.isFailure)
        for(bad in listOf("frames" to 1,"fps" to 65536,"loop" to true,"interpolation" to "LINEAR",
            "motion" to "none","weightSets" to 1,"shot" to "first","paletteSha256" to p.digest("wrong"),
            "sourceSha256" to p.digest("other"),"sourceDelivery" to "url","uri" to "local")){
            val changed=p.copy(request)
            changed.getJSONObject("constraints").put(bad.first,bad.second)
            assertTrue(runCatching{accept(changed)}.isFailure)
        }
        for(name in listOf("project","usage","license","scope","engine","engineVersion","target"))
            assertTrue(runCatching{accept(p.copy(request).put(name,"another"))}.isFailure)
        assertTrue(runCatching{accept(p.copy(request).put("slot",rig.get("slot")))}.isFailure)
        assertTrue(runCatching{accept(request,p.copy(prior).put("issuer",p.digest("different")))}.isFailure)

        val store=NexusControlGrants(folder.root){1000L}
        val key=p.digest("receipt")
        val manifest=NexusControlSources.Pin(p.digest("take"),service.MANIFEST,1234,key,"application/json","receipt",p.digest("slot"),key)
        val clip=manifest.copy(type=NexusControlRigClip.TYPE,mime=NexusAnimationRigClip.MIME,sha256=p.digest("motion"))
        assertEquals(clip,NexusControlSources.parse(clip.json()))
        assertTrue(runCatching{clip.copy(mime="video/quicktime")}.isFailure)
        fun grant(vararg pins:NexusControlSources.Pin)=store.issueRead(who,pins.map{
            ControlItem(it.itemId,it.revision,it.sha256,it.bytes,it.type,it.json().toString())
        },2000)
        assertThrows(ControlDenied::class.java){grant(clip)}
        assertThrows(ControlDenied::class.java){grant(manifest,clip.copy(anchor=p.digest("different")))}
        val token=grant(manifest,clip)
        assertEquals(2,store.list(who,token).size)
        assertThrows(ControlDenied::class.java){store.requireWrite(who,token)}
    }

    @Test fun projectExportIsDomainSeparatedFromGeneration(){
        val service=NexusControlAssets
        val asset=body().apply{
            for(key in listOf("sequence","seed","fps","recall","shots","knowledge"))remove(key)
            put("schema",service.REQUEST);put("authorization","request-owner-selected-export-only")
            put("action","deliver");put("profile","E07");put("slot","15b8def4-3711-41f4-aa98-a41893f33706")
            put("name","opening");put("direction","Opening note");put("license","owner approved");put("provenance","owner")
            put("constraints",JSONObject().put("format","text/plain").put("encoding","UTF-8")
                .put("locale","unverified").put("markup","plain"))
        }
        val parsed=service.parse(who,sign(asset,service.SIGN))
        assertEquals("E07",parsed.profile)
        val edition=p.digest("edition")
        val pin=NexusPrivateReviewSource.Binding("integrated",edition,"a3fea864-b5d0-4fd7-8768-c7bd57c52c53",
            "E07",p.digest("revision"),edition,512)
        fun note(local:String,producer:NexusPrivateReviewSource.Binding=pin)=
            p.digest(NexusControlAssetWork.binding(parsed,local,producer))
        assertNotEquals(note("local-a"),note("local-b"))
        assertNotEquals(note("local-a"),note("local-a",pin.copy(revision=p.digest("another"))))
        assertTrue(runCatching{note("local-a",pin.copy(profile="E04"))}.isFailure)
        val unsupported=p.copy(asset)
        unsupported.getJSONObject("constraints").put("automatic",true)
        assertTrue(runCatching{service.parse(who,sign(unsupported,service.SIGN))}.isFailure)
        assertTrue(runCatching{service.parse(who,sign(asset,api.SIGN))}.isFailure)
        assertTrue(runCatching{service.parse(who,sign(asset.put("path","file"),service.SIGN))}.isFailure)
        asset.remove("path")
        assertTrue(runCatching{service.parse(who,sign(asset.put("profile","E09"),service.SIGN))}.isFailure)
    }
    @Test fun exactCanvasProfileRejectsTruncationBadCrcAndWrongDimensions(){
        val codec=NexusAnimationFrames(6,8,1,24)
        val file=folder.newFile()
        val digest=codec.write(file){it.frame(ByteArray(codec.stride){i->i.toByte()})}
        var image=byteArrayOf()
        codec.open(file,digest).use{r->r.next{image=it};r.finish()}
        fun inspect(bytes:ByteArray,width:Int=6){
            java.io.DataInputStream(bytes.inputStream()).use{input->
                NexusCreativeMedia.png(input,width,8){}
                assertEquals(-1,input.read())
            }
        }
        inspect(image)
        assertTrue(runCatching{inspect(image,7)}.isFailure)
        assertTrue(runCatching{inspect(image.copyOf(image.size-1))}.isFailure)
        val corrupt=image.copyOf();corrupt[corrupt.lastIndex-15]=(corrupt[corrupt.lastIndex-15].toInt() xor 1).toByte()
        assertTrue(runCatching{inspect(corrupt)}.isFailure)
    }

    @Test fun theSignedEditAndMovieAreOneReadonlyScope(){
        val store=NexusControlGrants(folder.root){1000L}
        val key=p.digest("receipt")
        val edit=NexusControlSources.Pin(p.digest("take"),api.EDIT,1234,key,"application/json","edit",p.digest("slot"),key)
        val movie=edit.copy(type=api.MOVIE,mime="image/apng",sha256=p.digest("movie"))
        fun grant(vararg pins:NexusControlSources.Pin)=store.issueRead(who,pins.map{
            ControlItem(it.itemId,it.revision,it.sha256,it.bytes,it.type,it.json().toString())
        },2000)
        assertThrows(ControlDenied::class.java){grant(edit)}
        assertThrows(ControlDenied::class.java){grant(edit,movie.copy(anchor=p.digest("other")))}
        assertThrows(ControlDenied::class.java){grant(edit,movie.copy(locator=p.digest("other")))}
        assertThrows(ControlDenied::class.java){grant(edit,movie.copy(revision=p.digest("other")))}
        val token=grant(edit,movie)
        assertEquals(2,store.list(who,token).size)
        assertThrows(ControlDenied::class.java){store.requireWrite(who,token)}
        store.revoke(token)
        assertThrows(ControlDenied::class.java){store.list(who,token)}
    }

    @Test fun cameraOnlyChoreographyHasNoImplicitAccessToAnotherAsset(){
        val key=E04CameraKey(4,listOf(0.15,0.0,1.0,0.1,0.0,10.0,62.0))
        val cut=a.copy(cameraKeys=listOf(key))
        val request=body().put("shots",JSONArray().put(cut.json()))
        assertTrue(runCatching{api.parse(who,sign(request))}.isFailure)
        request.put("schema",api.STAGED).put("assets",JSONArray()).put("placements",JSONArray())
        request.put("constraints",NexusControlStaging.parse(request,listOf(cut)).constraints())
        val accepted=api.parse(who,sign(request))
        assertEquals(cut,accepted.plan("local",null).shots.single())
        request.getJSONArray("shots").getJSONObject(0).put("focus",b.id)
        assertTrue(runCatching{api.parse(who,sign(request))}.isFailure)
    }
    @Test fun sharedMotionSelectorDistinguishesObservedClockFromOverlap(){
        fun study(name:String,bits:Int)=JSONObject().put("namespace",name).put("motionRegions",bits)
            .put("clockHz",24).put("motionFrames",25).put("motionCycle",true)
        val a=study("a",0xff);val b=study("b",0xff00)
        assertTrue(E04MotionChoice.read(a).label().contains("24 intervals"))
        assertTrue(E04MotionChoice.advice(listOf(a,b)).startsWith("Separate regions"))
        assertTrue(E04MotionChoice.advice(listOf(a,study("other",0x10))).contains("2:1"))
        assertTrue(E04MotionChoice.advice(listOf(a,study("a",0x8000))).contains("one revision"))
        assertTrue(E04MotionChoice.advice(listOf(a,b.put("motionCycle",false))).contains("clocks differ"))
        assertTrue(E04MotionChoice.advice(listOf(a,JSONObject().put("namespace","legacy"))).contains("lack timing"))
    }
    @Test fun aSharedMotionClockIsExplicitAndKeepsDistinctExactStudyPins(){
        fun study(id:String)=JSONObject().put("profile","K06").put("namespace",id)
            .put("revision",p.digest("revision/"+id)).put("sha256",p.digest("bytes/"+id))
            .put("manifestChunk",p.digest("manifest/"+id)).put("license","local")
            .put("provenance","owner").put("scope","condition-this-sequence-only")
        val motion=JSONArray().put(study(a.id)).put(study(b.id))
        val request=body().put("knowledge",motion)
        assertTrue(runCatching{api.parse(who,sign(request))}.isFailure)
        request.put("schema",api.STAGED).put("motionClock",E04Take.MOTION_CLOCK)
            .put("assets",JSONArray()).put("placements",JSONArray())
        request.put("constraints",NexusControlStaging.parse(request,listOf(a,b)).constraints())
        val accepted=api.parse(who,sign(request))
        val plan=accepted.plan("local",null)
        assertTrue(plan.shotMotion)
        assertEquals(plan,E04Take.read(plan.json()))
        accepted.verifyPins(listOf(study(a.id),study(b.id)))
        assertTrue(runCatching{accepted.verifyPins(listOf(study(a.id),study(a.id)))}.isFailure)
        motion.getJSONObject(1).put("namespace",a.id)
        assertTrue(runCatching{api.parse(who,sign(request))}.isFailure)
        request.put("knowledge",JSONArray())
        assertTrue(runCatching{api.parse(who,sign(request))}.isFailure)
    }
    @Test fun stagedBriefUsesExactApprovedSourcesNotOwnerSelectors(){
        val delivery=p.digest("manifest")
        val voice=p.digest("signed phrase")
        val request=body().put("schema",api.STAGED)
        fun source(id:String,profile:String)=JSONObject().put("delivery",id).put("profile",profile)
            .put("sha256",p.digest(profile)).put("slot",a.id).put("revision",1)
            .put("license","licensed for this cut").put("provenance","approved")
            .put("scope","condition-this-sequence-only")
        val art=source(delivery,"E01")
        val wav=source(voice,"E06").put("slot",b.id)
        val opening=JSONObject().put("delivery",delivery).put("kind","opening").put("shot",a.id)
        val parameters=JSONObject().put("id",b.id).put("role","dialogue").put("frame",24)
            .put("start",0).put("end",8000).put("gain",0.5)
        val line=JSONObject().put("delivery",voice).put("kind","cue").put("parameters",parameters)
        request.put("assets",JSONArray().put(art).put(wav)).put("placements",JSONArray().put(opening).put(line))
        request.put("constraints",NexusControlStaging.parse(request,listOf(a,b)).constraints())
        val q=api.parse(who,sign(request))
        assertTrue(q.timed)
        fun input(profile:String,bytes:Long,ext:String,format:JSONObject)=NexusControlStaging.Input(
            NexusIntegratedResults.Saved(a.id,profile,"retained",format.getString("format"),"output-0."+ext,
                bytes,p.digest(profile),7L,"local",b.id,p.digest("revision"),p.digest("producer")),format)
        val image=input("E01",500L,"png",JSONObject().put("format","image/png"))
        val sound=input("E06",24044L,"wav",JSONObject().put("format","audio/wav").put("channels",1).put("sampleRate",8000))
        val bindings=mapOf(delivery to image,voice to sound)
        val plan=q.plan("local",null,bindings)
        assertEquals(p.digest("E01"),plan.shots.first().keyIn?.sha)
        assertEquals(48000L,plan.cues.single().place(48,24,48000).first)
        assertTrue(runCatching{q.plan("local",null)}.isFailure)
        assertTrue(runCatching{q.plan("another",null,bindings)}.isFailure)
        assertTrue(runCatching{q.plan("local",null,bindings+(delivery to image.copy(
            result=image.result.copy(sha=p.digest("replaced")))))}.isFailure)
        assertTrue(runCatching{api.parse(who,sign(request.put("constraints",api.constraints())))}.isFailure)
        request.put("constraints",NexusControlStaging.parse(request,listOf(a,b)).constraints())
        parameters.put("file","local.wav")
        assertTrue(runCatching{api.parse(who,sign(request))}.isFailure)
        parameters.remove("file");opening.put("delivery",voice)
        assertTrue(runCatching{api.parse(who,sign(request))}.isFailure)
    }
    @Test fun restShapeUsesAnObservedVertexAndKeepsPrivateCoordinatesOutOfThePlan(){
        val path=folder.newFile("ordered-vertices")
        val block=java.nio.ByteBuffer.allocate(36).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for(x in listOf(-1f,0f,0f,1f,2f,3f,2f,0f,0f))block.putFloat(x)
        path.writeBytes(block.array())
        val facts=JSONObject().put("positionOffset",0).put("vertices",3)
            .put("min",JSONArray(listOf(-1,0,0))).put("max",JSONArray(listOf(2,2,3)))
        val shape=E04Sculpt(1,0.5,listOf(0.0,0.25,0.0),listOf(E04ShapeKey(4,1.0),E04ShapeKey(9,0.2)))
        val rig=E04Rig(5,p.digest("palette"),morph=shape)
        assertEquals(0.15625,shape.sample(1,true),0.0)
        assertEquals(0.2,checkNotNull(rig.carry().morph).sample(0,true),0.0)
        val selected=shape.placement(path,facts)
        assertEquals(3.0,selected.getDouble("span"),0.0)
        assertEquals(1.0,selected.getJSONArray("rest").getDouble(0),0.0)
        assertFalse(rig.json().getJSONObject("morph").has("rest"))
        assertEquals(rig,E04Rig.read(rig.json()))
        assertTrue(runCatching{E04Rig.read(rig.json().put("schema","e04.pivot-poses/1"))}.isFailure)
        assertTrue(runCatching{E04Sculpt.read(selected)}.isFailure)
        assertTrue(runCatching{shape.check(9)}.isFailure)
        assertTrue(runCatching{shape.copy(vertex=3).placement(path,facts)}.isFailure)
        assertTrue(runCatching{shape.copy(offset=listOf(0.4,0.4,0.0))}.isFailure)
        assertTrue(runCatching{shape.copy(radius=1.0)}.isFailure)
        assertTrue(runCatching{shape.copy(keys=shape.keys.reversed())}.isFailure)
    }

    @Test fun skinnedPlacementRequiresTheExactIssuedPaletteAndSampleClock(){
        val source=p.digest("rig")
        val key=p.digest("signed rig")
        val palette=p.digest("actual rest transforms")
        val rig=E04Rig(5,palette).set(4,4,listOf(90.0,0.0,0.0)).set(0,2,listOf(0.0,25.0,0.0))
        assertEquals(45.0,rig.at(4,2)[0],0.0)
        assertEquals(rig.at(0,23),rig.carry().at(0,0))
        assertEquals(rig,E04Rig.read(rig.json()))
        assertTrue(runCatching{rig.copy(keys=rig.keys.reversed())}.isFailure)
        assertTrue(runCatching{rig.set(5,0,listOf(0.0,0.0,0.0))}.isFailure)
        val asset=JSONObject().put("delivery",key).put("profile","E03").put("sha256",source)
            .put("slot",b.id).put("revision",1).put("license","approved").put("provenance","local")
            .put("scope","condition-this-sequence-only")
        val params=JSONObject().put("id",b.id).put("from",JSONArray(E04Surface.neutral))
            .put("to",JSONArray(E04Surface.neutral)).put("ease",true).put("skin",rig.json()).put("followVertex",2)
        val use=JSONObject().put("delivery",key).put("kind","surface").put("shot",a.id).put("parameters",params)
        val request=body().put("schema",api.STAGED).put("placements",JSONArray().put(use)).put("assets",JSONArray().put(asset))
        request.put("constraints",NexusControlStaging.parse(request,listOf(a,b)).constraints())
        val q=api.parse(who,sign(request))
        assertEquals(E04Rig.PROJECTION,q.staging?.projection)
        val shape=NexusCreativeMedia.format("E03",JSONObject().put("skin",true).put("joints",5)
            .put("textureWidth",512).put("textureHeight",512))
        val pin=NexusIntegratedResults.Saved(b.id,"E03","rig","model/gltf-binary","output-0.glb",4096L,source,1L,
            "local",a.id,p.digest("producer revision"),p.digest("edition"))
        val input=NexusControlStaging.Input(pin,shape,paletteSha256=palette)
        val model=checkNotNull(q.plan("local",null,mapOf(key to input)).shots.first().surface)
        assertEquals(rig,model.skin)
        assertEquals(2,model.followVertex)
        assertEquals(model,E04Surface.read(model.json()))
        assertTrue(model.sameSource(model.copy(skin=rig.carry(),followVertex=null)))
        assertFalse(model.sameSource(model.copy(skin=null,followVertex=null)))
        assertTrue(runCatching{model.copy(skin=null)}.isFailure)
        assertTrue(runCatching{model.copy(followVertex=-1)}.isFailure)
        assertTrue(runCatching{a.copy(surface=model,focus=b.id).check()}.isFailure)
        assertTrue(runCatching{model.check(4,1.0)}.isFailure)
        assertTrue(runCatching{q.plan("local",null,mapOf(key to input.copy(paletteSha256=p.digest("other"))))}.isFailure)
        assertTrue(runCatching{q.plan("local",null,mapOf(key to input.copy(result=pin.copy(sha=p.digest("other")))))}.isFailure)
        assertTrue(runCatching{q.plan("local",null,mapOf(key to input.copy(technical=p.copy(shape).put("skin",false))))}.isFailure)
    }
    @Test fun localSurfaceEvidenceNeverEscapesInTheEditableReceipt(){
        val id="138c3367-2749-4266-9692-813185ee4871"
        val model=E04Surface(id,"output-0.glb",4096L,p.digest("private"),id,p.digest("producer"),p.digest("revision"))
        val cut=a.copy(surface=model)
        val take=E04Take("local",name="Pinned surface",shots=listOf(cut))
        val geometry=JSONObject().put("vertexSha256",p.digest("vertex")).put("indexSha256",p.digest("index"))
            .put("pngSha256",p.digest("texture")).put("private","secret")
        val surface=JSONObject().put("id",model.id).put("sha256",model.sha).put("sampled",37L)
            .put("unblocked",6L).put("texturePlate",p.digest("sample")).put("depthWindowsDigest",p.digest("depth"))
            .put("geometry",geometry)
        val row=JSONObject().put("id",a.id).put("frames",a.frames).put("coverageGaps",2L)
            .put("rgbaSha256",p.digest("pixels")).put("plateSha256",p.digest("plate"))
            .put("surface",surface).put("futurePrivateField","secret")
        val record=JSONObject().put("shotEvidence",JSONArray().put(row))
        val clean=NexusControlAnimation.publicEvidence(record,take)
        assertEquals(p.digest("index"),clean.getJSONObject(0).getJSONObject("surface").getString("indexSha256"))
        for(secret in listOf("secret",model.sha,id))assertFalse(clean.toString().contains(secret))
        surface.put("unblocked",38L)
        assertTrue(runCatching{NexusControlAnimation.publicEvidence(record,take)}.isFailure)
    }
}
