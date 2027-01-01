package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusCreativeSurfaceTest {
    @get:Rule val folder=TemporaryFolder()
    private val view=NexusCreativeSurface
    private val p=NexusCorpusProtocol
    private val note="private-camera-note"
    private val record=JSONObject().put("schema","nexus.rectified-surface/2")
        .put("fullWidth",32).put("fullHeight",32).put("vertices",3).put("triangles",1)
        .put("camera",note).put("hiddenGeometryConstructed",false)
    private fun digest(file:File)=NexusAnimationSequence.sha(file.readBytes())

    private fun source(index:Int=2,more:(JSONObject)->Unit={}):File{
        val codec=NexusAnimationFrames(32,32,1,24)
        val frames=folder.newFile()
        val sha=codec.write(frames){it.frame(ByteArray(codec.stride){i->i.toByte()})}
        var image=byteArrayOf()
        codec.open(frames,sha).use{r->r.next{image=it};r.finish()}
        val header=view.shape(3,1,image.size.toLong(),JSONArray("[0,0,-1]"),JSONArray("[1,1,-1]"))
        header.getJSONObject("asset").put("extras",record)
        more(header)
        // Span the Control block boundary with a legal padded JSON region.
        val document=header.toString().padEnd(65568,' ').toByteArray()
        val bin=(72+image.size+3)/4*4
        val bytes=ByteBuffer.allocate(28+document.size+bin).order(ByteOrder.LITTLE_ENDIAN)
        bytes.putInt(0x46546c67).putInt(2).putInt(bytes.capacity()).putInt(document.size)
            .putInt(0x4e4f534a).put(document).putInt(bin).putInt(0x004e4942)
        for((x,y) in listOf(0f to 0f,1f to 0f,0f to 1f))
            bytes.putFloat(x).putFloat(y).putFloat(-1f).putFloat(x).putFloat(y)
        bytes.putInt(0).putInt(1).putInt(index).put(image)
        return folder.newFile().also{it.writeBytes(bytes.array())}
    }
    @Test fun projectedRangesRetainTheBinAndNeverExposePrivateExtras(){
        val file=source()
        val raw=file.readBytes()
        val checked=view.inspect(file,digest(file),record){}
        assertEquals(checked.digest(file){},view.inspect(file,digest(file),record,Long.MAX_VALUE){}.digest(file){})
        assertTrue(runCatching{view.inspect(file,digest(file),record,file.length()-1){}}.isFailure)
        val pin=NexusControlSources.Pin(p.digest("r"),"asset.E03",file.length(),checked.digest(file){},
            "model/gltf-binary","Surface",p.digest("slot"),p.digest("receipt"))
        assertTrue(runCatching{NexusControlSources.Session.open(file.inputStream(),pin,{}){}}.isFailure)
        NexusControlSources.Session.sealAsset(file.inputStream(),pin,{},checked){}.use{session->
            val first=session.read(0,65536)
            val second=session.read(65536,raw.size-65536)
            val public=first+second
            assertArrayEquals(session.read(65530,28),public.copyOfRange(65530,65558))
            assertNotEquals(pin.sha256,digest(file))
            assertEquals(pin.sha256,NexusAnimationSequence.sha(public))
            val header=String(public,20,65568,Charsets.UTF_8)
            assertFalse(header.contains(note))
            assertFalse(JSONObject(header).getJSONObject("asset").has("extras"))
            assertArrayEquals(raw.copyOfRange(65588,raw.size),public.copyOfRange(65588,raw.size))
            RandomAccessFile(file,"rw").use{it.seek(21);it.write(0)}
            assertTrue(runCatching{session.read(0,24)}.isFailure)
        }
    }
    @Test fun noFallbackToUnverifiedGeometryOrExternalImages(){
        val bad=source(3)
        assertTrue(runCatching{view.inspect(bad,digest(bad),record){}}.isFailure)
        val external=source{it.getJSONArray("images").getJSONObject(0).put("uri","external.png")}
        assertTrue(runCatching{view.inspect(external,digest(external),record){}}.isFailure)
    }
}
