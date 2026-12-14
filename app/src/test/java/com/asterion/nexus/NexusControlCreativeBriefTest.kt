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
}
