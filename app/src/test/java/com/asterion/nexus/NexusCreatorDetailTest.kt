package com.asterion.nexus
import com.asterion.nexus.NexusCreatorPersonalLesson.Basis
import com.asterion.nexus.NexusCreatorPersonalLesson.Point
import com.asterion.nexus.NexusCreatorPersonalLesson.Recipe
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
class NexusCreatorDetailTest {
    @Test fun exactNewObservationWindowsAndHistoricalMediaAreBoundToTheirOwnGraph(){
        val p=NexusCorpusProtocol;val graph=NexusCreatorIntake.Graph.DETAIL
        val r=Recipe(List(5){p.digest("detail-address-$it")},List(5){p.digest("detail-root-$it")},p.digest("detail-reserve"),
            graph.side,graph.side,listOf(Point(11,11),Point(12,11),Point(13,11),Point(14,11)),24,0,8000,Basis.START,
            "marker","Track marker","Exact colored marker","Measured stereo tone","One pixel right each frame",123456,1L shl 30,p.digest("detail-origin"))
        val frames=List(4){i->IntArray(graph.side*graph.side){j->if(j%graph.side in (11+i)..(15+i)&&j/graph.side in 11..15)0xff62aa44.toInt() else 0xff000000.toInt()}}
        val audio=ByteArray(NexusCreatorIntake.bytes(1,graph))
        val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val owner=NexusCreatorIntake.hash(keys.public.encoded)
        val lesson=NexusCreatorPersonalLesson.prepare(r,frames,audio,owner,true,graph=graph)
        val signature=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(p.utf8(lesson.signed));sign()}
        val auth=NexusCreatorApproval.read(lesson.envelope(keys.public.encoded,signature),owner,r.start,1 shl 20)
        assertEquals(graph,auth.graph)
        val pin=NexusCreatorIntake.inspect(lesson.media,auth)
        val root=listOf(java.io.File("src/main/assets"),java.io.File("app/src/main/assets")).first{it.isDirectory}
        val asset=java.io.File(root,graph.asset).readBytes()
        val request=NexusCreatorIntake.request(asset,lesson.media,auth,pin)
        val samples=request.getJSONArray("samples")
        for(i in 0..2)assertEquals(NexusCreatorIntake.bytes(i,graph)/4,samples.getJSONObject(i+2).getJSONObject("fields").getJSONObject("media").getJSONArray("values").length())
        assertEquals(65536,NexusCreatorIntake.bytes(0,graph))
        assertEquals(262144,NexusCreatorIntake.bytes(2,graph))
        assertEquals(1024,NexusCreatorIntake.bytes(0))
        assertTrue(runCatching{NexusCreatorIntake.inspect(lesson.media.mapIndexed{i,s->if(i==0)s.copy(raw=s.raw.copyOf(1024)) else s},auth)}.isFailure)
        assertEquals(graph.id,request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getJSONObject("creatorProfile").getString("id"))
    }
}
